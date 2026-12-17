package com.hush.app

import android.os.Handler
import android.os.Looper
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency LAN transport.
 * - Reliable WebSocket messages carry clicks, key transitions, text and shortcuts.
 * - Relative pointer/scroll deltas use compact UDP packets.
 * - Motion is flushed immediately from a dedicated thread; there is no 2 ms timer
 *   adding an artificial wait to every touch movement.
 */
class SocketLink {
    private var socket: WebSocketClient? = null
    private val connected = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())

    private val controlSender: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HUSH-control-sender").apply { priority = Thread.NORM_PRIORITY }
    }
    private val motionSender: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HUSH-pointer-sender").apply { priority = Thread.NORM_PRIORITY + 2 }
    }

    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var udpToken: Long = 0L
    private val movementLock = Any()
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var pendingScrollX = 0f
    private var pendingScrollY = 0f
    private var motionFlushQueued = false

    @Volatile private var status = "Disconnected"
    var statusListener: ((String) -> Unit)? = null

    fun currentStatus(): String = status
    fun isConnected(): Boolean = connected.get()

    fun connect(host: String, pin: String) {
        disconnect(false)
        val cleanHost = host.trim().removePrefix("ws://").removeSuffix("/").substringBefore(":")
        val cleanPin = pin.trim()
        if (cleanHost.isBlank() || cleanPin.length != 6 || !cleanPin.all { it.isDigit() }) {
            postStatus("Invalid address or code")
            return
        }
        val uri = try { URI("ws://$cleanHost:8765") } catch (_: Exception) {
            postStatus("Invalid address")
            return
        }
        postStatus("Connecting")
        val client = object : WebSocketClient(uri) {
            override fun onOpen(handshakedata: ServerHandshake?) {
                try {
                    send(JSONObject().put("type", "hello").put("pin", cleanPin).put("protocol", 3).toString())
                } catch (_: Exception) {
                    postStatus("Connection error")
                }
            }

            override fun onMessage(message: String?) {
                if (message.isNullOrBlank()) return
                try {
                    val obj = JSONObject(message)
                    when (obj.optString("type")) {
                        "paired" -> {
                            val token = obj.optString("udp_token", "").toULongOrNull(16)?.toLong()
                            val port = obj.optInt("udp_port", 8766)
                            if (token == null || port !in 1024..65535) {
                                postStatus("Connection protocol mismatch")
                                return
                            }
                            try {
                                val address = InetAddress.getByName(cleanHost)
                                val datagram = DatagramSocket()
                                datagram.connect(address, port)
                                datagram.sendBufferSize = 64 * 1024
                                try { datagram.trafficClass = 0x10 } catch (_: Exception) { /* optional low-delay hint */ }
                                synchronized(movementLock) {
                                    pendingDx = 0f
                                    pendingDy = 0f
                                    pendingScrollX = 0f
                                    pendingScrollY = 0f
                                }
                                udpToken = token
                                udpSocket?.close()
                                udpSocket = datagram
                                connected.set(true)
                                postStatus("Connected")
                            } catch (_: Exception) {
                                postStatus("UDP setup failed")
                            }
                        }
                        "error" -> {
                            connected.set(false)
                            postStatus(obj.optString("message", "Connection rejected"))
                        }
                        "pong" -> Unit
                    }
                } catch (_: Exception) {
                    // Ignore malformed server replies without blocking input callbacks.
                }
            }

            override fun onClose(code: Int, reason: String?, remote: Boolean) {
                connected.set(false)
                closeUdp()
                postStatus("Disconnected")
            }

            override fun onError(ex: Exception?) {
                connected.set(false)
                closeUdp()
                postStatus("Connection error")
            }
        }
        socket = client
        client.connectionLostTimeout = 15
        try { client.connect() } catch (_: Exception) { postStatus("Could not connect") }
    }

    fun move(dx: Float, dy: Float) {
        if (!connected.get() || (dx == 0f && dy == 0f)) return
        queueMotion(dx, dy, 0f, 0f)
    }

    fun scroll(x: Float, y: Float) {
        if (!connected.get() || (x == 0f && y == 0f)) return
        queueMotion(0f, 0f, x, y)
    }

    private fun queueMotion(dx: Float, dy: Float, sx: Float, sy: Float) {
        val enqueue = synchronized(movementLock) {
            pendingDx = (pendingDx + dx).coerceIn(-12000f, 12000f)
            pendingDy = (pendingDy + dy).coerceIn(-12000f, 12000f)
            pendingScrollX = (pendingScrollX + sx).coerceIn(-100f, 100f)
            pendingScrollY = (pendingScrollY + sy).coerceIn(-100f, 100f)
            if (motionFlushQueued) false else {
                motionFlushQueued = true
                true
            }
        }
        if (enqueue) {
            try {
                motionSender.execute { flushMovement() }
            } catch (_: Exception) {
                synchronized(movementLock) { motionFlushQueued = false }
            }
        }
    }

    private fun flushMovement() {
        while (true) {
            val datagram = udpSocket
            if (datagram == null || !connected.get()) {
                synchronized(movementLock) {
                    pendingDx = 0f
                    pendingDy = 0f
                    pendingScrollX = 0f
                    pendingScrollY = 0f
                    motionFlushQueued = false
                }
                return
            }

            val values = synchronized(movementLock) {
                val hasData = pendingDx != 0f || pendingDy != 0f || pendingScrollX != 0f || pendingScrollY != 0f
                if (!hasData) {
                    motionFlushQueued = false
                    null
                } else {
                    val packet = floatArrayOf(pendingDx, pendingDy, pendingScrollX, pendingScrollY)
                    pendingDx = 0f
                    pendingDy = 0f
                    pendingScrollX = 0f
                    pendingScrollY = 0f
                    packet
                }
            } ?: return

            try {
                val bytes = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
                    .putLong(udpToken)
                    .putFloat(values[0]).putFloat(values[1])
                    .putFloat(values[2]).putFloat(values[3])
                    .array()
                datagram.send(DatagramPacket(bytes, bytes.size))
            } catch (_: Exception) {
                connected.set(false)
                closeUdp()
                synchronized(movementLock) { motionFlushQueued = false }
                postStatus("Connection interrupted")
                return
            }
        }
    }

    fun send(type: String, vararg values: Pair<String, Any>) {
        if (!connected.get()) return
        val obj = JSONObject().put("type", type)
        values.forEach { (key, value) -> obj.put(key, value) }

        // A click or button transition should follow any pointer delta already
        // produced by the finger. Queue the reliable control message behind the
        // motion sender so the click is less likely to land at the previous cursor
        // position when UDP and TCP packets are scheduled differently.
        val dispatch = {
            try {
                controlSender.execute {
                    try {
                        if (connected.get()) socket?.send(obj.toString())
                    } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        if (type == "mouse_click" || type == "mouse_down" || type == "mouse_up") {
            try {
                motionSender.execute {
                    flushMovement()
                    dispatch()
                }
            } catch (_: Exception) {
                dispatch()
            }
        } else {
            dispatch()
        }
    }

    fun disconnect(post: Boolean = true) {
        connected.set(false)
        closeUdp()
        synchronized(movementLock) {
            pendingDx = 0f
            pendingDy = 0f
            pendingScrollX = 0f
            pendingScrollY = 0f
            motionFlushQueued = false
        }
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        if (post) postStatus("Disconnected")
    }

    private fun closeUdp() {
        try { udpSocket?.close() } catch (_: Exception) { }
        udpSocket = null
        udpToken = 0L
    }

    fun close() {
        disconnect()
        motionSender.shutdownNow()
        controlSender.shutdownNow()
    }

    private fun postStatus(value: String) {
        status = value
        main.post { statusListener?.invoke(value) }
    }
}
