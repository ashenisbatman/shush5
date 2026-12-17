package com.hush.app

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * HUSH: deliberately quiet UI. The trackpad is the home screen; the drawer is
 * opened only by a three-tap gesture in the top-left corner.
 */
class MainActivity : Activity() {
    private val link = SocketLink()
    private val prefs by lazy { getSharedPreferences("hush", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private var sensitivity = 0.42f
    private var wifiLock: WifiManager.WifiLock? = null
    private var drawerOpen = false
    private var drawer: View? = null
    private var scrim: View? = null
    private var connectionDot: View? = null
    private var wisprDockIcon: ImageView? = null
    private var wisprPttActive = false
    private var wisprHandsFreeActive = false
    private var wisprLastTapAt = 0L
    private var wisprPendingSingle: Runnable? = null
    private var currentPage = Page.TRACKPAD
    private var gameProfile = "SLOW_ROADS"

    private enum class Page { TRACKPAD, GAMING, TYPING, SETTINGS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
        // A fresh setting key resets old test values. Cursor speed is deliberately
        // moderate; latency is handled separately by the motion transport.
        sensitivity = prefs.getFloat("pointer_sensitivity_v42", 0.42f).coerceIn(0.08f, 2.00f)
        gameProfile = (prefs.getString("game_profile_v42", "SLOW_ROADS") ?: "SLOW_ROADS").uppercase()
        link.statusListener = { status ->
            updateConnectionDot(status)
            updateWifiLock(status == "Connected")
        }
        showTrackpad()

        val host = prefs.getString("host", "") ?: ""
        val pin = prefs.getString("pin", "") ?: ""
        if (host.isNotBlank() && pin.isNotBlank()) link.connect(host, pin)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onPause() {
        releaseWisprPttIfNeeded()
        releaseGameInputs()
        super.onPause()
    }

    private fun releaseWisprPttIfNeeded() {
        wisprPendingSingle?.let { handler.removeCallbacks(it) }
        wisprPendingSingle = null
        wisprLastTapAt = 0L
        if (wisprPttActive) {
            link.send("wispr_ptt_up", "keys" to wisprKey())
            wisprPttActive = false
            updateWisprIcon()
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()
    private fun dp(value: Int): Int = dp(value.toFloat())

    private fun makeText(value: String, size: Float, color: Int = Color.WHITE, medium: Boolean = false): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            includeFontPadding = false
            typeface = if (medium) Typeface.create("sans-serif-medium", Typeface.NORMAL)
            else Typeface.create("sans-serif", Typeface.NORMAL)
        }
    }

    private fun makeBackground(color: Int, radiusDp: Float = 12f, stroke: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }
    }

    private fun quietButton(label: String, onClick: () -> Unit): TextView {
        return makeText(label, 12f, Color.rgb(218, 218, 218), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(11), dp(13), dp(11))
            background = makeBackground(Color.rgb(19, 19, 19), 11f, Color.rgb(39, 39, 39))
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    private fun showTrackpad() {
        try { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(window.decorView.windowToken, 0) } catch (_: Exception) { }
        currentPage = Page.TRACKPAD
        drawerOpen = false
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(TrackpadSurface(this), FrameLayout.LayoutParams(-1, -1))

        // Restrained status marks: HUSH in the corner, cursor centered, connection dot opposite.
        frame.addView(makeText("HUSH", 6.5f, Color.rgb(49, 49, 49), true).apply {
            letterSpacing = 0.08f
            setPadding(dp(9), dp(7), dp(12), dp(10))
            isClickable = false
            isFocusable = false
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        frame.addView(makeText("cursor", 6f, Color.rgb(35, 35, 35)).apply {
            letterSpacing = 0.07f
            isClickable = false
            isFocusable = false
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        val dot = View(this).apply { background = makeBackground(Color.rgb(75, 75, 75), 8f) }
        connectionDot = dot
        frame.addView(dot, FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10); rightMargin = dp(10)
        })

        // A thin, icon-only bottom dock. Touch targets are larger than the glyphs,
        // but the visible controls stay deliberately tiny and understated.
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, 0, 0, dp(2))
        }
        dock.addView(View(this).apply { setBackgroundColor(Color.rgb(27, 27, 27)) },
            LinearLayout.LayoutParams(-1, dp(1)))
        val icons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        fun addDockIcon(view: ImageView) {
            view.setPadding(dp(10), dp(10), dp(10), dp(10))
            icons.addView(view, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                leftMargin = dp(9)
                rightMargin = dp(9)
            })
        }

        val wispr = iconButton(R.drawable.ic_wispr, "Wispr Flow")
        attachWisprGestures(wispr)
        wisprDockIcon = wispr
        addDockIcon(wispr)

        val gaming = iconButton(R.drawable.ic_gamepad, "Gaming mode") {
            releaseWisprPttIfNeeded(); showGaming()
        }
        addDockIcon(gaming)

        val keyboard = iconButton(R.drawable.ic_keyboard, "Typing") {
            releaseWisprPttIfNeeded(); showTyping()
        }
        addDockIcon(keyboard)

        val volume = iconButton(R.drawable.ic_volume_up, "Volume up; hold for volume down") {
            link.send("key_tap", "key" to "VOLUME_UP")
        }
        volume.setOnLongClickListener { link.send("key_tap", "key" to "VOLUME_DOWN"); true }
        addDockIcon(volume)

        val settings = iconButton(R.drawable.ic_settings, "Settings") {
            releaseWisprPttIfNeeded(); showSettings()
        }
        addDockIcon(settings)
        dock.addView(icons, LinearLayout.LayoutParams(-1, dp(52)))
        frame.addView(dock, FrameLayout.LayoutParams(-1, dp(54), Gravity.BOTTOM))

        val shade = View(this).apply {
            setBackgroundColor(Color.argb(155, 0, 0, 0))
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { closeDrawer() }
        }
        frame.addView(shade, FrameLayout.LayoutParams(-1, -1))

        val menu = buildDrawer()
        menu.visibility = View.GONE
        menu.translationX = -dp(50).toFloat()
        frame.addView(menu, FrameLayout.LayoutParams(dp(40), -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(7) })

        scrim = shade
        drawer = menu
        setContentView(frame)
        updateConnectionDot(link.currentStatus())
        updateWisprIcon()
    }

    private fun openDrawer() {
        val panel = drawer ?: return
        val shade = scrim ?: return
        if (drawerOpen) return
        drawerOpen = true
        shade.visibility = View.VISIBLE
        panel.visibility = View.VISIBLE
        shade.animate().alpha(0.32f).setDuration(150).setInterpolator(DecelerateInterpolator()).start()
        panel.animate().translationX(0f).setDuration(210).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun closeDrawer() {
        val panel = drawer ?: return
        val shade = scrim ?: return
        if (!drawerOpen) return
        drawerOpen = false
        shade.animate().alpha(0f).setDuration(170).withEndAction { shade.visibility = View.GONE }.start()
        panel.animate().translationX(-dp(58).toFloat()).setDuration(170)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!drawerOpen) panel.visibility = View.GONE }
            .start()
    }

    private fun buildDrawer(): View {
        // Triple-tap-only panel: connection status and a single route to advanced settings.
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(7), dp(3), dp(7))
            background = makeBackground(Color.rgb(8, 8, 8), 17f, Color.rgb(31, 31, 31))
            elevation = dp(12).toFloat()
        }
        val dot = View(this).apply { background = makeBackground(Color.rgb(75, 75, 75), 8f) }
        rail.addView(dot, LinearLayout.LayoutParams(dp(5), dp(5)).apply { bottomMargin = dp(8) })

        val settings = iconButton(R.drawable.ic_settings, "Connection and settings") {
            closeDrawer(); showSettings()
        }
        settings.setPadding(dp(8), dp(8), dp(8), dp(8))
        rail.addView(settings, LinearLayout.LayoutParams(dp(32), dp(32)))
        updateConnectionDot(link.currentStatus())
        return rail
    }

    private fun iconButton(resource: Int, description: String, action: (() -> Unit)? = null): ImageView {
        return ImageView(this).apply {
            setImageResource(resource)
            imageTintList = ColorStateList.valueOf(Color.rgb(174, 174, 174))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = null
            contentDescription = description
            isClickable = true
            isFocusable = true
            if (action != null) setOnClickListener { action() }
        }
    }

    private fun showSettings() {
        currentPage = Page.SETTINGS
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
            setBackgroundColor(Color.BLACK)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(makeText("‹", 25f, Color.rgb(130, 130, 130)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { showTrackpad() }
        }, LinearLayout.LayoutParams(dp(34), dp(36)))
        header.addView(makeText("settings", 10f, Color.rgb(105, 105, 105), true))
        page.addView(header, itemParams(15))

        page.addView(makeText("connection", 9f, Color.rgb(112, 112, 112), true), itemParams(5))
        val host = editField("Laptop IP address", "host", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI)
        val pin = editField("6-digit code", "pin", android.text.InputType.TYPE_CLASS_NUMBER)
        page.addView(host, itemParams(7))
        page.addView(pin, itemParams(9))
        page.addView(quietButton("connect") {
            val address = host.text.toString().trim()
            val code = pin.text.toString().trim()
            prefs.edit().putString("host", address).putString("pin", code).apply()
            link.connect(address, code)
        }, itemParams(6))
        page.addView(quietButton("disconnect") { link.disconnect() }, itemParams(16))

        page.addView(makeText("pointer sensitivity", 9f, Color.rgb(112, 112, 112), true), itemParams(4))
        val sensitivityValue = makeText(String.format(java.util.Locale.US, "%.2f×", sensitivity), 9f, Color.rgb(150, 150, 150))
        page.addView(sensitivityValue, itemParams(3))
        val slider = SeekBar(this).apply {
            max = 192
            progress = ((sensitivity - 0.08f) * 100f).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    sensitivity = (0.08f + progress / 100f).coerceIn(0.08f, 2.00f)
                    prefs.edit().putFloat("pointer_sensitivity_v42", sensitivity).apply()
                    sensitivityValue.text = String.format(java.util.Locale.US, "%.2f×", sensitivity)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        page.addView(slider, itemParams(14))

        page.addView(makeText("Wispr Flow", 9f, Color.rgb(112, 112, 112), true), itemParams(4))
        page.addView(makeText("Set Wispr's push-to-talk shortcut to the same key below. Double-tap in HUSH sends that key twice for hands-free mode.", 8f, Color.rgb(88, 88, 88)), itemParams(6))
        val wisprKey = editField("Push-to-talk key: RALT", "wispr_key_v40", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        if (wisprKey.text.isNullOrBlank()) wisprKey.setText("RALT")
        page.addView(wisprKey, itemParams(7))
        page.addView(quietButton("save Wispr key") {
            val key = wisprKey.text.toString().uppercase().replace(" ", "")
            prefs.edit().putString("wispr_key_v40", key.ifBlank { "RALT" }).apply()
        }, itemParams(7))
        page.addView(quietButton("cancel dictation · ESC") { link.send("wispr_cancel") }, itemParams(0))
        val scroller = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.BLACK)
            addView(page)
        }
        setContentView(scroller)
    }

    private fun editField(hintText: String, key: String, inputTypeValue: Int): EditText {
        return EditText(this).apply {
            hint = hintText
            textSize = 11f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(83, 83, 83))
            inputType = inputTypeValue
            setSingleLine(true)
            setPadding(dp(11), dp(9), dp(11), dp(9))
            background = makeBackground(Color.rgb(15, 15, 15), 9f, Color.rgb(37, 37, 37))
            setText(prefs.getString(key, "") ?: "")
        }
    }

    private fun itemParams(bottom: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) }

    // The parameter is deliberately named marginRight to avoid shadowing LayoutParams.rightMargin.
    private fun weightParams(weight: Float, marginRight: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, -2, weight).apply { rightMargin = dp(marginRight) }

    @Suppress("DEPRECATION")
    private fun updateWifiLock(connected: Boolean) {
        if (connected) {
            val current = wifiLock
            if (current != null && current.isHeld) return
            try {
                val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val lock = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "HUSH:PointerLowLatency")
                lock.setReferenceCounted(false)
                lock.acquire()
                wifiLock = lock
            } catch (_: Exception) {
                wifiLock = null
            }
        } else {
            try { wifiLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
            wifiLock = null
        }
    }

    private fun updateConnectionDot(status: String) {
        val color = when (status) {
            "Connected" -> Color.rgb(126, 183, 146)
            "Connecting" -> Color.rgb(190, 160, 92)
            else -> Color.rgb(75, 75, 75)
        }
        connectionDot?.background = makeBackground(color, 8f)
    }

    private fun wisprKey(): String = prefs.getString("wispr_key_v40", "RALT")?.takeIf { it.isNotBlank() } ?: "RALT"

    private fun updateWisprIcon() {
        wisprDockIcon?.imageTintList = ColorStateList.valueOf(
            if (wisprPttActive || wisprHandsFreeActive) Color.rgb(218, 218, 218) else Color.rgb(112, 112, 112)
        )
    }

    private fun handleWisprSingleTap() {
        if (wisprPttActive) {
            link.send("wispr_ptt_up", "keys" to wisprKey())
            wisprPttActive = false
        } else {
            link.send("wispr_ptt_down", "keys" to wisprKey())
            wisprPttActive = true
        }
        updateWisprIcon()
    }

    private fun handleWisprDoubleTap() {
        // If a single-tap PTT latch was active, release it before sending the
        // double key tap that Wispr Flow uses to toggle hands-free mode.
        releaseWisprPttIfNeeded()
        link.send("wispr_double", "keys" to wisprKey())
        wisprHandsFreeActive = !wisprHandsFreeActive
        updateWisprIcon()
    }

    private fun attachWisprGestures(view: View) {
        // Single tap toggles a held Right-Alt PTT key; tap again releases it.
        // Double tap sends two quick Right-Alt presses to toggle Wispr hands-free.
        val doubleTapWindow = min(ViewConfiguration.getDoubleTapTimeout().toLong(), 280L)
        var downAt = 0L
        var secondTapCandidate = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = event.eventTime
                    secondTapCandidate = wisprPendingSingle != null && wisprLastTapAt > 0L &&
                        event.eventTime - wisprLastTapAt <= doubleTapWindow
                    if (secondTapCandidate) {
                        wisprPendingSingle?.let { handler.removeCallbacks(it) }
                        wisprPendingSingle = null
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (event.eventTime - downAt > 600L) {
                        // Long press is intentionally left unused; one tap and two taps
                        // are the only Wispr gestures in the agreed interaction model.
                        secondTapCandidate = false
                        true
                    } else {
                        val now = event.eventTime
                        if (secondTapCandidate) {
                            wisprLastTapAt = 0L
                            secondTapCandidate = false
                            handleWisprDoubleTap()
                        } else {
                            wisprLastTapAt = now
                            val single = Runnable {
                                if (wisprLastTapAt == now) {
                                    wisprPendingSingle = null
                                    wisprLastTapAt = 0L
                                    handleWisprSingleTap()
                                }
                            }
                            wisprPendingSingle?.let { handler.removeCallbacks(it) }
                            wisprPendingSingle = single
                            handler.postDelayed(single, doubleTapWindow + 40L)
                        }
                        v.performClick()
                        true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    secondTapCandidate = false
                    if (wisprPendingSingle == null && wisprLastTapAt > 0L) {
                        wisprLastTapAt = 0L
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun showGaming() {
        currentPage = Page.GAMING
        val page = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        header.addView(iconButton(R.drawable.ic_gamepad, "Gaming mode"), LinearLayout.LayoutParams(dp(25), dp(25)))
        val profileLabel = makeText("${gameProfile.replace('_', ' ')}  ↻", 9f, Color.rgb(132, 132, 132), true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), 0, dp(8), 0)
            setOnClickListener {
                releaseGameInputs()
                gameProfile = when (gameProfile) {
                    "SLOW_ROADS" -> "ROBLOX"
                    "ROBLOX" -> "GENERIC"
                    else -> "SLOW_ROADS"
                }
                prefs.edit().putString("game_profile_v42", gameProfile).apply()
                showGaming()
            }
        }
        header.addView(profileLabel, LinearLayout.LayoutParams(0, dp(32), 1f))
        header.addView(makeText("‹", 24f, Color.rgb(125, 125, 125)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { releaseGameInputs(); showTrackpad() }
        }, LinearLayout.LayoutParams(dp(36), dp(34)))
        page.addView(header, FrameLayout.LayoutParams(-1, dp(42), Gravity.TOP))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(44), dp(11), dp(8))
        }
        body.addView(JoystickView(this), LinearLayout.LayoutParams(dp(174), dp(174)).apply {
            rightMargin = dp(10)
        })
        body.addView(LookPadView(this), LinearLayout.LayoutParams(0, -1, 1f).apply {
            leftMargin = dp(5)
            rightMargin = dp(10)
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        fun gameTap(label: String, key: String): View = quietButton(label) {
            link.send("key_tap", "key" to key)
        }.apply {
            textSize = 9f
            setPadding(dp(3), dp(6), dp(3), dp(6))
        }
        fun gameHold(label: String, key: String): View = holdButton(label, key).apply {
            (this as? TextView)?.apply { textSize = 9f; setPadding(dp(3), dp(6), dp(3), dp(6)) }
        }
        fun gameMouse(label: String, button: String): View = mouseHoldButton(label, button).apply {
            (this as? TextView)?.apply { textSize = 9f; setPadding(dp(3), dp(6), dp(3), dp(6)) }
        }
        fun focusButton(): View = quietButton("FOCUS") {
            link.send("mouse_click", "button" to "left")
        }.apply { textSize = 9f; setPadding(dp(3), dp(6), dp(3), dp(6)) }

        val actionFactories: List<() -> View> = when (gameProfile) {
            "SLOW_ROADS" -> listOf(
                { gameHold("BOOST", "SHIFT") },
                { gameHold("HANDBRAKE", "SPACE") },
                { gameTap("CAMERA", "C") },
                { gameTap("AUTO", "F") },
                { gameTap("RESET", "R") },
                { gameTap("UI", "U") },
                { gameTap("LIGHTS", "H") },
                { gameTap("WEATHER +", "E") },
                { gameTap("WEATHER −", "Q") },
                { focusButton() }
            )
            "ROBLOX" -> listOf(
                { gameTap("JUMP", "SPACE") },
                { gameHold("SPRINT", "SHIFT") },
                { gameTap("INTERACT", "E") },
                { gameMouse("LEFT", "left") },
                { gameMouse("RIGHT", "right") },
                { gameTap("RESET", "R") },
                { focusButton() },
                { gameTap("ESC", "ESCAPE") }
            )
            else -> listOf(
                { gameTap("JUMP", "SPACE") },
                { gameHold("SPRINT", "SHIFT") },
                { gameTap("INTERACT", "E") },
                { gameMouse("LEFT", "left") },
                { gameMouse("RIGHT", "right") },
                { focusButton() },
                { gameTap("ESC", "ESCAPE") },
                { gameTap("TAB", "TAB") }
            )
        }

        for (group in actionFactories.chunked(2)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            group.forEach { factory ->
                val button = factory()
                row.addView(button, LinearLayout.LayoutParams(0, dp(43), 1f).apply {
                    leftMargin = dp(3)
                    rightMargin = dp(3)
                    bottomMargin = dp(6)
                })
            }
            if (group.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, dp(43), 1f))
            actions.addView(row, LinearLayout.LayoutParams(-1, dp(49)))
        }
        body.addView(actions, LinearLayout.LayoutParams(dp(190), -1))
        page.addView(body, FrameLayout.LayoutParams(-1, -1))
        setContentView(page)
    }

    private fun releaseGameInputs() {
        link.send("release_all")
    }

    private fun mouseHoldButton(label: String, button: String): View {
        return quietButton(label) {}.apply {
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> link.send("mouse_down", "button" to button)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        link.send("mouse_up", "button" to button)
                        if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                    }
                }
                true
            }
        }
    }

    private fun holdButton(label: String, key: String): View {
        return quietButton(label) {}.apply {
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> link.send("key_down", "key" to key)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> link.send("key_up", "key" to key)
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                true
            }
        }
    }

    private fun showTyping() {
        currentPage = Page.TYPING
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(5), dp(4), dp(5), dp(3))
        }

        // This is only a local echo of recent key presses. Every key below is sent
        // to Windows as an actual virtual-key down/up event, so Backspace, Ctrl+A,
        // arrows, function keys, etc. operate in the focused laptop application.
        val previewBuffer = StringBuilder()
        val modifiers = linkedSetOf<String>()
        val modifierViews = linkedMapOf<String, MutableList<TextView>>()
        var capsLock = false

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(makeText("‹", 21f, Color.rgb(100, 100, 100)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { showTrackpad() }
        }, LinearLayout.LayoutParams(dp(28), dp(25)))
        val preview = makeText("", 9f, Color.rgb(150, 150, 150)).apply {
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(8), 0, dp(8), 0)
            background = makeBackground(Color.rgb(7, 7, 7), 5f)
        }
        header.addView(preview, LinearLayout.LayoutParams(0, dp(25), 1f))
        page.addView(header, itemParams(4))

        fun refreshPreview() {
            preview.text = previewBuffer.takeLast(90).toString()
        }

        fun refreshModifierKeys() {
            modifierViews.forEach { (code, buttons) ->
                val selected = code in modifiers || (code == "CAPSLOCK" && capsLock)
                buttons.forEach { button ->
                    button.background = makeBackground(
                        if (selected) Color.rgb(48, 48, 48) else Color.rgb(15, 15, 15),
                        5f,
                        if (selected) Color.rgb(112, 112, 112) else Color.rgb(35, 35, 35)
                    )
                    button.setTextColor(if (selected) Color.WHITE else Color.rgb(178, 178, 178))
                }
            }
        }

        data class KeySpec(
            val label: String,
            val code: String,
            val weight: Float = 1f,
            val plain: String? = null,
            val shifted: String? = null,
            val modifier: Boolean = false
        )

        fun updatePreviewForKey(spec: KeySpec, shiftActive: Boolean, controlCombo: Boolean) {
            if (controlCombo) return
            when (spec.code) {
                "BACKSPACE" -> if (previewBuffer.isNotEmpty()) previewBuffer.deleteCharAt(previewBuffer.length - 1)
                "ENTER" -> previewBuffer.append('\n')
                "SPACE" -> previewBuffer.append(' ')
                "TAB" -> previewBuffer.append("    ")
                else -> if (spec.plain != null) {
                    val text = when {
                        spec.plain.length == 1 && spec.plain[0].isLetter() -> {
                            if (capsLock.xor(shiftActive)) spec.plain.uppercase() else spec.plain.lowercase()
                        }
                        shiftActive && spec.shifted != null -> spec.shifted
                        else -> spec.plain
                    }
                    previewBuffer.append(text)
                }
            }
            refreshPreview()
        }

        fun keyButton(spec: KeySpec, fontSize: Float = 8.5f): TextView {
            val view = makeText(spec.label, fontSize, Color.rgb(178, 178, 178), true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(1), dp(1), dp(1), dp(1))
                background = makeBackground(Color.rgb(15, 15, 15), 5f, Color.rgb(35, 35, 35))
                isClickable = true
                isFocusable = true
            }
            if (spec.modifier || spec.code == "CAPSLOCK") {
                modifierViews.getOrPut(spec.code) { mutableListOf() }.add(view)
            }
            var heldThisKey: String? = null
            var repeatThisKey: Runnable? = null

            view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (spec.modifier) {
                            if (!modifiers.add(spec.code)) modifiers.remove(spec.code)
                            refreshModifierKeys()
                            return@setOnTouchListener true
                        }
                        if (spec.code == "CAPSLOCK") {
                            capsLock = !capsLock
                            link.send("key_tap", "key" to "CAPSLOCK")
                            refreshModifierKeys()
                            return@setOnTouchListener true
                        }

                        val shiftActive = "SHIFT" in modifiers
                        val controlCombo = "CTRL" in modifiers || "ALT" in modifiers || "WIN" in modifiers
                        if (modifiers.isNotEmpty()) {
                            val chord = modifiers.toList() + spec.code
                            link.send("key_combo", "keys" to chord.joinToString("+"))
                            updatePreviewForKey(spec, shiftActive, controlCombo)
                            modifiers.clear()
                            refreshModifierKeys()
                        } else {
                            // Holding a key holds the real Windows key down. Windows
                            // handles normal key repeat for Backspace, arrows, Space, etc.
                            heldThisKey = spec.code
                            link.send("key_down", "key" to spec.code)
                            updatePreviewForKey(spec, shiftActive = false, controlCombo = false)

                            if (spec.code == "BACKSPACE") {
                                val repeat = object : Runnable {
                                    override fun run() {
                                        if (heldThisKey == "BACKSPACE") {
                                            if (previewBuffer.isNotEmpty()) previewBuffer.deleteCharAt(previewBuffer.length - 1)
                                            refreshPreview()
                                            handler.postDelayed(this, 75L)
                                        }
                                    }
                                }
                                repeatThisKey = repeat
                                handler.postDelayed(repeat, 430L)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        heldThisKey?.let { link.send("key_up", "key" to it) }
                        heldThisKey = null
                        repeatThisKey?.let { handler.removeCallbacks(it) }
                        repeatThisKey = null
                        v.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        heldThisKey?.let { link.send("key_up", "key" to it) }
                        heldThisKey = null
                        repeatThisKey?.let { handler.removeCallbacks(it) }
                        repeatThisKey = null
                        true
                    }
                    else -> true
                }
            }
            return view
        }

        fun addRow(keys: List<KeySpec>, height: Int, fontSize: Float = 8.5f) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            keys.forEach { spec ->
                val key = keyButton(spec, if (spec.label.length >= 5) min(fontSize, 7f) else fontSize)
                row.addView(key, LinearLayout.LayoutParams(0, dp(height), spec.weight).apply {
                    leftMargin = dp(1)
                    rightMargin = dp(1)
                })
            }
            page.addView(row, itemParams(3))
        }

        // Compact function row: Esc + all F1–F12 keys.
        val functionKeys = mutableListOf(KeySpec("ESC", "ESCAPE", 1.15f))
        for (i in 1..12) functionKeys.add(KeySpec("F$i", "F$i", 1f))
        addRow(functionKeys, 24, 8f)

        // Laptop navigation/system keys are a separate row, so they remain usable.
        addRow(listOf(
            KeySpec("PRT", "PRINTSCREEN"), KeySpec("INS", "INSERT"), KeySpec("DEL", "DELETE"),
            KeySpec("HOME", "HOME"), KeySpec("END", "END"), KeySpec("PG↑", "PAGEUP"),
            KeySpec("PG↓", "PAGEDOWN"), KeySpec("NUM", "NUMLOCK"), KeySpec("SCR", "SCROLLLOCK"),
            KeySpec("PAUSE", "PAUSE")
        ), 23, 7.6f)

        addRow(listOf(
            KeySpec("~", "GRAVE", 1f, "`", "~"),
            KeySpec("1", "1", plain = "1", shifted = "!"), KeySpec("2", "2", plain = "2", shifted = "@"),
            KeySpec("3", "3", plain = "3", shifted = "#"), KeySpec("4", "4", plain = "4", shifted = "\$"),
            KeySpec("5", "5", plain = "5", shifted = "%"), KeySpec("6", "6", plain = "6", shifted = "^"),
            KeySpec("7", "7", plain = "7", shifted = "&"), KeySpec("8", "8", plain = "8", shifted = "*"),
            KeySpec("9", "9", plain = "9", shifted = "("), KeySpec("0", "0", plain = "0", shifted = ")"),
            KeySpec("-", "MINUS", plain = "-", shifted = "_"), KeySpec("=", "EQUALS", plain = "=", shifted = "+"),
            KeySpec("⌫", "BACKSPACE", 1.65f)
        ), 34, 8.2f)

        addRow(listOf(
            KeySpec("TAB", "TAB", 1.25f),
            KeySpec("Q", "Q", plain = "q", shifted = "Q"), KeySpec("W", "W", plain = "w", shifted = "W"),
            KeySpec("E", "E", plain = "e", shifted = "E"), KeySpec("R", "R", plain = "r", shifted = "R"),
            KeySpec("T", "T", plain = "t", shifted = "T"), KeySpec("Y", "Y", plain = "y", shifted = "Y"),
            KeySpec("U", "U", plain = "u", shifted = "U"), KeySpec("I", "I", plain = "i", shifted = "I"),
            KeySpec("O", "O", plain = "o", shifted = "O"), KeySpec("P", "P", plain = "p", shifted = "P"),
            KeySpec("[", "LBRACKET", plain = "[", shifted = "{"), KeySpec("]", "RBRACKET", plain = "]", shifted = "}"),
            KeySpec("\\", "BACKSLASH", plain = "\\", shifted = "|"),
        ), 35)

        addRow(listOf(
            KeySpec("CAPS", "CAPSLOCK", 1.45f),
            KeySpec("A", "A", plain = "a", shifted = "A"), KeySpec("S", "S", plain = "s", shifted = "S"),
            KeySpec("D", "D", plain = "d", shifted = "D"), KeySpec("F", "F", plain = "f", shifted = "F"),
            KeySpec("G", "G", plain = "g", shifted = "G"), KeySpec("H", "H", plain = "h", shifted = "H"),
            KeySpec("J", "J", plain = "j", shifted = "J"), KeySpec("K", "K", plain = "k", shifted = "K"),
            KeySpec("L", "L", plain = "l", shifted = "L"), KeySpec(";", "SEMICOLON", plain = ";", shifted = ":"),
            KeySpec("'", "APOSTROPHE", plain = "'", shifted = "\""), KeySpec("ENTER", "ENTER", 1.55f)
        ), 35)

        addRow(listOf(
            KeySpec("SHIFT", "SHIFT", 1.7f, modifier = true),
            KeySpec("Z", "Z", plain = "z", shifted = "Z"), KeySpec("X", "X", plain = "x", shifted = "X"),
            KeySpec("C", "C", plain = "c", shifted = "C"), KeySpec("V", "V", plain = "v", shifted = "V"),
            KeySpec("B", "B", plain = "b", shifted = "B"), KeySpec("N", "N", plain = "n", shifted = "N"),
            KeySpec("M", "M", plain = "m", shifted = "M"), KeySpec(",", "COMMA", plain = ",", shifted = "<"),
            KeySpec(".", "PERIOD", plain = ".", shifted = ">"), KeySpec("/", "SLASH", plain = "/", shifted = "?"),
            KeySpec("SHIFT", "SHIFT", 1.7f, modifier = true)
        ), 35)

        addRow(listOf(
            KeySpec("CTRL", "CTRL", 1.15f, modifier = true),
            KeySpec("WIN", "WIN", 1.0f, modifier = true),
            KeySpec("ALT", "ALT", 1.0f, modifier = true),
            KeySpec("SPACE", "SPACE", 5.0f, plain = " "),
            KeySpec("ALT", "ALT", 1.0f, modifier = true),
            KeySpec("MENU", "MENU", 0.9f),
            KeySpec("CTRL", "CTRL", 1.15f, modifier = true),
            KeySpec("←", "LEFT"), KeySpec("↓", "DOWN"), KeySpec("↑", "UP"), KeySpec("→", "RIGHT")
        ), 39, 8f)

        setContentView(page)
    }

    inner class TrackpadSurface(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var moved = false
        private var twoFinger = false
        private var twoMoved = false
        private var threeFinger = false
        private var threeMoved = false
        private var twoLastX = 0f
        private var twoLastY = 0f
        private var lastSpan = 0f
        private var pinchRemainder = 0f
        private var threeStartX = 0f
        private var threeStartY = 0f
        private var downAt = 0L
        private var lastSampleAt = 0L
        private var twoDownAt = 0L
        private var threeDownAt = 0L
        private var dragging = false
        private var rightDragActive = false
        private var rightDragCompleted = false
        private var rightHoldRunnable: Runnable? = null
        private var lastSingleTapAt = 0L
        private var cornerTapCount = 0
        private var cornerLastTap = 0L
        private var cornerGesture = false
        private var zooming = false

        private fun cancelRightHoldTimer() {
            rightHoldRunnable?.let { handler.removeCallbacks(it) }
            rightHoldRunnable = null
        }

        private fun releaseRightDrag() {
            cancelRightHoldTimer()
            if (rightDragActive) link.send("mouse_up", "button" to "right")
            if (rightDragActive) rightDragCompleted = true
            rightDragActive = false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                    moved = false
                    twoFinger = false
                    twoMoved = false
                    threeFinger = false
                    threeMoved = false
                    rightDragActive = false
                    rightDragCompleted = false
                    zooming = false
                    pinchRemainder = 0f
                    downAt = event.eventTime
                    lastSampleAt = event.eventTime
                    cornerGesture = event.x <= dp(46) && event.y <= dp(46)
                    dragging = !cornerGesture && lastSingleTapAt > 0L && event.eventTime - lastSingleTapAt in 1..340L
                    if (dragging) {
                        lastSingleTapAt = 0L
                        link.send("mouse_down", "button" to "left")
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        if (dragging) {
                            link.send("mouse_up", "button" to "left")
                            dragging = false
                        }
                        twoFinger = true
                        twoMoved = false
                        rightDragCompleted = false
                        twoDownAt = event.eventTime
                        twoLastX = (event.getX(0) + event.getX(1)) * 0.5f
                        twoLastY = (event.getY(0) + event.getY(1)) * 0.5f
                        lastSpan = distance(event)
                        zooming = false
                        cancelRightHoldTimer()
                        val longHold = Runnable {
                            if (twoFinger && !twoMoved && !zooming && !rightDragActive) {
                                rightDragActive = true
                                link.send("mouse_down", "button" to "right")
                            }
                        }
                        rightHoldRunnable = longHold
                        handler.postDelayed(longHold, ViewConfiguration.getLongPressTimeout().toLong())
                    } else if (event.pointerCount >= 3) {
                        cancelRightHoldTimer()
                        releaseRightDrag()
                        threeFinger = true
                        threeDownAt = event.eventTime
                        threeMoved = false
                        twoFinger = false
                        threeStartX = (event.getX(0) + event.getX(1) + event.getX(2)) / 3f
                        threeStartY = (event.getY(0) + event.getY(1) + event.getY(2)) / 3f
                        if (dragging) {
                            link.send("mouse_up", "button" to "left")
                            dragging = false
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (cornerGesture) {
                        if (hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > touchSlop) moved = true
                        return true
                    }
                    if (threeFinger && event.pointerCount >= 3) {
                        val cx = (event.getX(0) + event.getX(1) + event.getX(2)) / 3f
                        val cy = (event.getY(0) + event.getY(1) + event.getY(2)) / 3f
                        if (hypot((cx - threeStartX).toDouble(), (cy - threeStartY).toDouble()) > touchSlop) threeMoved = true
                        return true
                    }
                    if (twoFinger && event.pointerCount >= 2) {
                        val centerX = (event.getX(0) + event.getX(1)) * 0.5f
                        val centerY = (event.getY(0) + event.getY(1)) * 0.5f
                        val dx = centerX - twoLastX
                        val dy = centerY - twoLastY
                        val span = distance(event)
                        val pinchDelta = span - lastSpan
                        pinchRemainder += pinchDelta
                        if (rightDragActive) {
                            val density = resources.displayMetrics.density.coerceAtLeast(1f)
                            if (abs(dx) >= 0.1f || abs(dy) >= 0.1f) {
                                link.move(dx * sensitivity / density, dy * sensitivity / density)
                                twoMoved = true
                            }
                        } else {
                            if (hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                                twoMoved = true
                                cancelRightHoldTimer()
                            }
                            val pinchStep = dp(18).toFloat()
                            if (abs(pinchRemainder) >= pinchStep && abs(pinchRemainder) > abs(dy) * 0.7f) {
                                zooming = true
                                val steps = if (pinchRemainder > 0f) 1 else -1
                                link.send("zoom", "steps" to steps)
                                pinchRemainder -= pinchStep * steps
                                cancelRightHoldTimer()
                            } else if (!zooming) {
                                link.scroll(-dx / dp(18f), -dy / dp(18f))
                            }
                        }
                        twoLastX = centerX
                        twoLastY = centerY
                        lastSpan = span
                        return true
                    }
                    if (!twoFinger && event.pointerCount == 1) {
                        val density = resources.displayMetrics.density.coerceAtLeast(1f)
                        for (h in 0 until event.historySize) {
                            processPointerSample(event.getHistoricalX(0, h), event.getHistoricalY(0, h), event.getHistoricalEventTime(h), density)
                        }
                        processPointerSample(event.x, event.y, event.eventTime, density)
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    cancelRightHoldTimer()
                    if (rightDragActive) releaseRightDrag()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    cancelRightHoldTimer()
                    if (rightDragActive) releaseRightDrag()
                    val duration = event.eventTime - downAt
                    when {
                        cornerGesture -> {
                            if (!moved && duration < 330L) {
                                if (event.eventTime - cornerLastTap > 760L) cornerTapCount = 0
                                cornerTapCount += 1
                                cornerLastTap = event.eventTime
                                if (cornerTapCount >= 3) {
                                    cornerTapCount = 0
                                    openDrawer()
                                }
                            } else {
                                cornerTapCount = 0
                            }
                        }
                        threeFinger -> {
                            if (!threeMoved && event.eventTime - threeDownAt < 360L) link.send("mouse_click", "button" to "middle")
                            lastSingleTapAt = 0L
                        }
                        twoFinger -> {
                            if (!rightDragCompleted && !twoMoved && !zooming && event.eventTime - twoDownAt < 360L) {
                                link.send("mouse_click", "button" to "right")
                            }
                            lastSingleTapAt = 0L
                        }
                        dragging -> {
                            link.send("mouse_up", "button" to "left")
                            dragging = false
                            lastSingleTapAt = 0L
                        }
                        !moved && duration < 300L -> {
                            link.send("mouse_click", "button" to "left")
                            lastSingleTapAt = event.eventTime
                        }
                        else -> lastSingleTapAt = 0L
                    }
                    if (!cornerGesture) cornerTapCount = 0
                    twoFinger = false
                    threeFinger = false
                    zooming = false
                    cornerGesture = false
                    rightDragCompleted = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelRightHoldTimer()
                    if (dragging) link.send("mouse_up", "button" to "left")
                    if (rightDragActive) link.send("mouse_up", "button" to "right")
                    dragging = false
                    rightDragActive = false
                    rightDragCompleted = false
                    twoFinger = false
                    threeFinger = false
                    cornerGesture = false
                    cornerTapCount = 0
                    lastSingleTapAt = 0L
                    return true
                }
            }
            return true
        }

        private fun processPointerSample(x: Float, y: Float, eventTime: Long, density: Float) {
            if (hypot((x - downX).toDouble(), (y - downY).toDouble()) > touchSlop) moved = true
            val dx = x - lastX
            val dy = y - lastY
            if (abs(dx) >= 0.10f || abs(dy) >= 0.10f) {
                val dtMs = (eventTime - lastSampleAt).coerceIn(1L, 50L).toFloat()
                val speedDpPerMs = hypot(dx.toDouble(), dy.toDouble()).toFloat() / density / dtMs
                val acceleration = (0.96f + speedDpPerMs * 0.035f).coerceIn(0.96f, 1.16f)
                val gain = sensitivity * acceleration
                link.move(dx * gain / density, dy * gain / density)
            }
            lastSampleAt = eventTime
            lastX = x
            lastY = y
        }

        private fun distance(e: MotionEvent): Float {
            if (e.pointerCount < 2) return 0f
            val dx = e.getX(0) - e.getX(1)
            val dy = e.getY(0) - e.getY(1)
            return hypot(dx.toDouble(), dy.toDouble()).toFloat()
        }
    }

    inner class JoystickView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var centerX = 0f
        private var centerY = 0f
        private var radius = 0f
        private var knobX = 0f
        private var knobY = 0f
        private var activePointerId = -1
        private val active = mutableSetOf<String>()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            centerX = w / 2f
            centerY = h / 2f
            radius = min(w, h) * 0.39f
            knobX = centerX
            knobY = centerY
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(14, 14, 14)
            canvas.drawCircle(centerX, centerY, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.rgb(43, 43, 43)
            canvas.drawCircle(centerX, centerY, radius, paint)
            canvas.drawLine(centerX - radius * 0.65f, centerY, centerX + radius * 0.65f, centerY, paint)
            canvas.drawLine(centerX, centerY - radius * 0.65f, centerX, centerY + radius * 0.65f, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(82, 82, 82)
            canvas.drawCircle(knobX, knobY, radius * 0.34f, paint)
        }

        private fun updateFromPoint(x: Float, y: Float) {
            val dx = x - centerX
            val dy = y - centerY
            val distance = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
            val factor = min(1f, radius / distance)
            knobX = centerX + dx * factor
            knobY = centerY + dy * factor
            val nx = (knobX - centerX) / radius
            val ny = (knobY - centerY) / radius
            val next = mutableSetOf<String>()
            // Separate axes; up/down are throttle/brake, left/right are steering.
            if (ny < -0.25f) next.add("W")
            if (ny > 0.25f) next.add("S")
            if (nx < -0.25f) next.add("A")
            if (nx > 0.25f) next.add("D")
            (active - next).forEach { link.send("key_up", "key" to it) }
            (next - active).forEach { link.send("key_down", "key" to it) }
            active.clear()
            active.addAll(next)
            invalidate()
        }

        private fun release() {
            active.forEach { link.send("key_up", "key" to it) }
            active.clear()
            activePointerId = -1
            knobX = centerX
            knobY = centerY
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    updateFromPoint(event.x, event.y)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(activePointerId)
                    if (index >= 0) updateFromPoint(event.getX(index), event.getY(index))
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointerId) release()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    release()
                    return true
                }
            }
            return true
        }
    }

    inner class LookPadView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var rightHeld = false

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(5, 5, 5)
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dp(13).toFloat(), dp(13).toFloat(), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.rgb(30, 30, 30)
            canvas.drawRoundRect(1f, 1f, width - 1f, height - 1f, dp(13).toFloat(), dp(13).toFloat(), paint)
            if (!rightHeld) {
                paint.style = Paint.Style.FILL
                paint.textSize = dp(8).toFloat()
                paint.textAlign = Paint.Align.CENTER
                paint.color = Color.rgb(45, 45, 45)
                canvas.drawText("LOOK · DRAG", width / 2f, height / 2f, paint)
            }
        }

        private fun moveSample(x: Float, y: Float) {
            val dx = x - lastX
            val dy = y - lastY
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            if (abs(dx) >= 0.1f || abs(dy) >= 0.1f) {
                link.move(dx * sensitivity * 1.15f / density, dy * sensitivity * 1.15f / density)
            }
            lastX = x
            lastY = y
        }

        private fun releaseLook() {
            if (rightHeld) link.send("mouse_up", "button" to "right")
            rightHeld = false
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                    rightHeld = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    for (h in 0 until event.historySize) {
                        val hx = event.getHistoricalX(0, h)
                        val hy = event.getHistoricalY(0, h)
                        if (!rightHeld && hypot((hx - downX).toDouble(), (hy - downY).toDouble()) > touchSlop) {
                            rightHeld = true
                            link.send("mouse_down", "button" to "right")
                            invalidate()
                        }
                        if (rightHeld) moveSample(hx, hy) else { lastX = hx; lastY = hy }
                    }
                    if (!rightHeld && hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > touchSlop) {
                        rightHeld = true
                        link.send("mouse_down", "button" to "right")
                        invalidate()
                    }
                    if (rightHeld) moveSample(event.x, event.y) else { lastX = event.x; lastY = event.y }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    releaseLook()
                    return true
                }
            }
            return true
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            drawerOpen -> closeDrawer()
            currentPage != Page.TRACKPAD -> { releaseGameInputs(); showTrackpad() }
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        updateWifiLock(false)
        link.close()
        super.onDestroy()
    }
}
