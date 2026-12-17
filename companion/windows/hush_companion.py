#!/usr/bin/env python3
"""HUSH Windows companion: quiet tray app + WebSocket controls + low-latency UDP pointer."""
from __future__ import annotations

import asyncio
import ctypes
import json
import logging
import os
import queue
import secrets
import socket
import struct
import sys
import threading
import time
from ctypes import wintypes
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any

import tkinter as tk
from tkinter import ttk, messagebox

import websockets

try:
    import pystray
    from PIL import Image, ImageDraw
except Exception:  # The main window still works if tray support fails.
    pystray = None
    Image = None
    ImageDraw = None

WS_HOST = "0.0.0.0"
WS_PORT = 8765
UDP_HOST = "0.0.0.0"
UDP_PORT = 8766
APP_NAME = "HUSH"

# ---- Logging: file only. The release executable is built with --windowed. ----
def app_data_dir() -> Path:
    base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
    path = Path(base) / APP_NAME
    path.mkdir(parents=True, exist_ok=True)
    return path

LOG_PATH = app_data_dir() / "hush.log"
logger = logging.getLogger("hush")
logger.setLevel(logging.INFO)
_handler = RotatingFileHandler(LOG_PATH, maxBytes=512_000, backupCount=2, encoding="utf-8")
_handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
logger.addHandler(_handler)

# ---- Win32 SendInput ----
ULONG_PTR = ctypes.c_ulonglong if ctypes.sizeof(ctypes.c_void_p) == 8 else ctypes.c_ulong

class MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", wintypes.LONG), ("dy", wintypes.LONG),
        ("mouseData", wintypes.DWORD), ("dwFlags", wintypes.DWORD),
        ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR),
    ]

class KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", wintypes.WORD), ("wScan", wintypes.WORD),
        ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD),
        ("dwExtraInfo", ULONG_PTR),
    ]

class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [("uMsg", wintypes.DWORD), ("wParamL", wintypes.WORD), ("wParamH", wintypes.WORD)]

class INPUT_UNION(ctypes.Union):
    _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT)]

class INPUT(ctypes.Structure):
    _anonymous_ = ("u",)
    _fields_ = [("type", wintypes.DWORD), ("u", INPUT_UNION)]

INPUT_MOUSE = 0
INPUT_KEYBOARD = 1
KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_UNICODE = 0x0004
MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x1000

user32 = ctypes.WinDLL("user32", use_last_error=True) if sys.platform == "win32" else None
if user32 is not None:
    user32.SendInput.argtypes = (wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int)
    user32.SendInput.restype = wintypes.UINT

VK = {
    "BACKSPACE": 0x08, "TAB": 0x09, "ENTER": 0x0D, "SHIFT": 0x10,
    "CTRL": 0x11, "ALT": 0x12, "RALT": 0xA5, "PAUSE": 0x13, "CAPSLOCK": 0x14,
    "ESCAPE": 0x1B, "SPACE": 0x20, "PAGEUP": 0x21, "PAGEDOWN": 0x22,
    "END": 0x23, "HOME": 0x24, "LEFT": 0x25, "UP": 0x26,
    "RIGHT": 0x27, "DOWN": 0x28, "PRINTSCREEN": 0x2C,
    "INSERT": 0x2D, "DELETE": 0x2E, "WIN": 0x5B, "MENU": 0x5D,
    "VOLUME_MUTE": 0xAD, "VOLUME_DOWN": 0xAE, "VOLUME_UP": 0xAF,
    "MEDIA_NEXT": 0xB0, "MEDIA_PREVIOUS": 0xB1, "MEDIA_STOP": 0xB2,
    "MEDIA_PLAY_PAUSE": 0xB3, "NUMLOCK": 0x90, "SCROLLLOCK": 0x91,
    "GRAVE": 0xC0, "MINUS": 0xBD, "EQUALS": 0xBB,
    "LBRACKET": 0xDB, "RBRACKET": 0xDD, "BACKSLASH": 0xDC,
    "SEMICOLON": 0xBA, "APOSTROPHE": 0xDE, "COMMA": 0xBC,
    "PERIOD": 0xBE, "SLASH": 0xBF,
    "NUMPAD0": 0x60, "NUMPAD1": 0x61, "NUMPAD2": 0x62, "NUMPAD3": 0x63,
    "NUMPAD4": 0x64, "NUMPAD5": 0x65, "NUMPAD6": 0x66, "NUMPAD7": 0x67,
    "NUMPAD8": 0x68, "NUMPAD9": 0x69, "MULTIPLY": 0x6A, "ADD": 0x6B,
    "SEPARATOR": 0x6C, "SUBTRACT": 0x6D, "DECIMAL": 0x6E, "DIVIDE": 0x6F,
}
VK.update({f"F{i}": 0x6F + i for i in range(1, 25)})
EXTENDED_VKS = {0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C, 0x5D, 0x6F, 0x90, 0xA5}
INPUT_LOCK = threading.RLock()
MOUSE_FLAGS = {
    "left": (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
    "right": (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
    "middle": (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
}
held_keys: set[int] = set()
residual_x = 0.0
residual_y = 0.0


def send_inputs(items: list[INPUT]) -> None:
    if not items or user32 is None:
        return
    # Serialize SendInput batches. Wispr double-tap runs on its own worker thread;
    # this lock prevents its modifier events from interleaving with keyboard input.
    with INPUT_LOCK:
        array_type = INPUT * len(items)
        array = array_type(*items)
        sent = user32.SendInput(len(items), array, ctypes.sizeof(INPUT))
        if sent != len(items):
            raise ctypes.WinError(ctypes.get_last_error())


def resolve_key(name: str) -> int | None:
    key = str(name).upper()
    if key in VK:
        return VK[key]
    if len(key) == 1 and key.isalpha():
        return ord(key)
    if len(key) == 1 and key.isdigit():
        return ord(key)
    return None


def key_event(vk: int, down: bool) -> None:
    # Navigation, Windows, menu, Print Screen and Num Lock are extended keys.
    flags = KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_VKS else 0
    if not down:
        flags |= KEYEVENTF_KEYUP
    item = INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, wScan=0, dwFlags=flags, time=0, dwExtraInfo=0))
    send_inputs([item])


def key_down(name: str) -> None:
    vk = resolve_key(name)
    if vk is not None:
        with INPUT_LOCK:
            if vk not in held_keys:
                key_event(vk, True)
                held_keys.add(vk)


def key_up(name: str) -> None:
    vk = resolve_key(name)
    if vk is not None:
        with INPUT_LOCK:
            if vk in held_keys:
                key_event(vk, False)
                held_keys.discard(vk)


def tap_key(name: str) -> None:
    vk = resolve_key(name)
    if vk is not None:
        extended = KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_VKS else 0
        send_inputs([
            INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, wScan=0, dwFlags=extended, time=0, dwExtraInfo=0)),
            INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, wScan=0, dwFlags=extended | KEYEVENTF_KEYUP, time=0, dwExtraInfo=0)),
        ])


def mouse_move(dx: float, dy: float) -> None:
    global residual_x, residual_y
    residual_x += max(-10000.0, min(10000.0, dx))
    residual_y += max(-10000.0, min(10000.0, dy))
    x = int(residual_x)
    y = int(residual_y)
    residual_x -= x
    residual_y -= y
    if not x and not y:
        return
    item = INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=x, dy=y, mouseData=0, dwFlags=MOUSEEVENTF_MOVE, time=0, dwExtraInfo=0))
    send_inputs([item])


def mouse_button(button: str, down: bool) -> None:
    flags = MOUSE_FLAGS.get(button.lower())
    if not flags:
        return
    item = INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=0, dy=0, mouseData=0, dwFlags=flags[0 if down else 1], time=0, dwExtraInfo=0))
    send_inputs([item])


def mouse_click(button: str) -> None:
    flags = MOUSE_FLAGS.get(button.lower())
    if not flags:
        return
    send_inputs([
        INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=0, dy=0, mouseData=0, dwFlags=flags[0], time=0, dwExtraInfo=0)),
        INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=0, dy=0, mouseData=0, dwFlags=flags[1], time=0, dwExtraInfo=0)),
    ])


def mouse_scroll(x: float, y: float) -> None:
    items: list[INPUT] = []
    if abs(y) > 0.001:
        delta = int(max(-1200, min(1200, round(-y * 120))))
        items.append(INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=0, dy=0, mouseData=delta & 0xFFFFFFFF, dwFlags=MOUSEEVENTF_WHEEL, time=0, dwExtraInfo=0)))
    if abs(x) > 0.001:
        delta = int(max(-1200, min(1200, round(-x * 120))))
        items.append(INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=0, dy=0, mouseData=delta & 0xFFFFFFFF, dwFlags=MOUSEEVENTF_HWHEEL, time=0, dwExtraInfo=0)))
    send_inputs(items)


def type_unicode(value: str) -> None:
    # Batch UTF-16 key events into one SendInput call to avoid per-character overhead.
    text = value[:2000]
    encoded = text.encode("utf-16-le", errors="replace")
    items: list[INPUT] = []
    for index in range(0, len(encoded), 2):
        code = int.from_bytes(encoded[index:index + 2], "little")
        items.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=0, wScan=code, dwFlags=KEYEVENTF_UNICODE, time=0, dwExtraInfo=0)))
        items.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=0, wScan=code, dwFlags=KEYEVENTF_UNICODE | KEYEVENTF_KEYUP, time=0, dwExtraInfo=0)))
    # Send in modest batches; SendInput has a finite array size.
    for start in range(0, len(items), 256):
        send_inputs(items[start:start + 256])


def hotkey(*names: str) -> None:
    keys = [resolve_key(name) for name in names]
    keys = [key for key in keys if key is not None]
    if not keys:
        return
    items: list[INPUT] = []
    for key in keys:
        flags = KEYEVENTF_EXTENDEDKEY if key in EXTENDED_VKS else 0
        items.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=key, wScan=0, dwFlags=flags, time=0, dwExtraInfo=0)))
    for key in reversed(keys):
        flags = KEYEVENTF_KEYUP | (KEYEVENTF_EXTENDEDKEY if key in EXTENDED_VKS else 0)
        items.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=key, wScan=0, dwFlags=flags, time=0, dwExtraInfo=0)))
    send_inputs(items)


def release_all() -> None:
    with INPUT_LOCK:
        for key in list(held_keys):
            try:
                key_event(key, False)
            except Exception:
                pass
            held_keys.discard(key)
        for button in MOUSE_FLAGS:
            try:
                mouse_button(button, False)
            except Exception:
                pass


def parse_key_chord(value: Any, default: str) -> list[str]:
    raw = str(value or default).upper().replace(" ", "")
    names = [part for part in raw.split("+") if part]
    if not 1 <= len(names) <= 3 or any(resolve_key(name) is None for name in names):
        names = default.split("+")
    return names


def wispr_double_toggle(keys: list[str]) -> None:
    """Emulate Wispr's documented double push-to-talk tap within 500 ms."""
    try:
        hotkey(*keys)
        time.sleep(0.12)
        hotkey(*keys)
    except Exception:
        logger.exception("Wispr double-tap failed")


def process_command(message: dict[str, Any]) -> None:
    kind = message.get("type", "")
    if kind == "release_all":
        release_all()
    elif kind == "mouse_click":
        mouse_click(str(message.get("button", "left")))
    elif kind == "mouse_down":
        mouse_button(str(message.get("button", "left")), True)
    elif kind == "mouse_up":
        mouse_button(str(message.get("button", "left")), False)
    elif kind == "scroll":
        mouse_scroll(float(message.get("x", 0)), float(message.get("y", 0)))
    elif kind == "zoom":
        key_down("CTRL")
        mouse_scroll(0, -float(message.get("steps", 0)))
        key_up("CTRL")
    elif kind == "key_tap":
        tap_key(str(message.get("key", "")))
    elif kind == "key_down":
        key_down(str(message.get("key", "")))
    elif kind == "key_up":
        key_up(str(message.get("key", "")))
    elif kind == "key_combo":
        # Keys are passed as a '+'-separated list, e.g. CTRL+SHIFT+C.
        names = [part.strip().upper() for part in str(message.get("keys", "")).split("+") if part.strip()]
        if 1 < len(names) <= 5:
            hotkey(*names)
    elif kind == "type_text":
        type_unicode(str(message.get("text", "")))
    elif kind == "shortcut":
        name = str(message.get("name", ""))
        if name == "alt_tab":
            hotkey("ALT", "TAB")
        elif name == "show_desktop":
            hotkey("WIN", "D")
    elif kind == "wispr_handsfree":
        # Default is Ctrl+Win+Space; HUSH Settings can override the shortcut.
        hotkey(*parse_key_chord(message.get("keys"), "CTRL+WIN+SPACE"))
    elif kind == "wispr_double":
        # Keep the asyncio network thread free so pointer packets continue flowing.
        chord = parse_key_chord(message.get("keys"), "RALT")
        threading.Thread(target=wispr_double_toggle, args=(chord,), name="HUSH-Wispr-double", daemon=True).start()
    elif kind == "wispr_ptt_down":
        for name in parse_key_chord(message.get("keys"), "RALT"):
            key_down(name)
    elif kind == "wispr_ptt_up":
        for name in reversed(parse_key_chord(message.get("keys"), "RALT")):
            key_up(name)
    elif kind == "wispr_cancel":
        tap_key("ESCAPE")


def local_ip() -> str:
    try:
        probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        probe.connect(("192.0.2.1", 80))  # Route lookup only; no packet is sent.
        address = probe.getsockname()[0]
        probe.close()
        if not address.startswith("127."):
            return address
    except OSError:
        pass
    try:
        for address in socket.gethostbyname_ex(socket.gethostname())[2]:
            if not address.startswith("127.") and ":" not in address:
                return address
    except OSError:
        pass
    return "Connect laptop to Wi-Fi"


def config_path() -> Path:
    return app_data_dir() / "settings.json"


def load_pin() -> str:
    path = config_path()
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        pin = str(data.get("pin", ""))
        if len(pin) == 6 and pin.isdigit():
            return pin
    except Exception:
        pass
    pin = f"{secrets.randbelow(1_000_000):06d}"
    try:
        path.write_text(json.dumps({"pin": pin}, indent=2), encoding="utf-8")
    except OSError:
        pass
    return pin


class PointerDatagramProtocol(asyncio.DatagramProtocol):
    def __init__(self, server: "HushServer") -> None:
        self.server = server

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        # Packet: uint64 session token + pointer dx/dy + scroll x/y (four float32s).
        if len(data) != 24 or self.server.active_token is None:
            return
        try:
            token, dx, dy, sx, sy = struct.unpack("!Qffff", data)
        except struct.error:
            return
        if token != self.server.active_token or addr[0] != self.server.active_ip:
            return
        if any(abs(value) > 12000 for value in (dx, dy)):
            return
        self.server.enqueue_pointer(token, dx, dy, sx, sy)


class HushServer:
    def __init__(self, pin: str, notify: Any) -> None:
        self.pin = pin
        self.notify = notify
        self.active_token: int | None = None
        self.active_ip: str | None = None
        self.stop_event: asyncio.Event | None = None
        self.loop: asyncio.AbstractEventLoop | None = None
        self.thread: threading.Thread | None = None
        self.ws_server: Any = None
        self.udp_transport: Any = None
        self.pointer_condition = threading.Condition()
        self.pointer_pending: tuple[int, float, float, float, float] | None = None
        self.pointer_stopping = False
        self.pointer_thread: threading.Thread | None = None

    def start(self) -> None:
        self.pointer_thread = threading.Thread(target=self._pointer_worker, name="HUSH-pointer-input", daemon=True)
        self.pointer_thread.start()
        self.thread = threading.Thread(target=self._thread_main, name="HUSH-network", daemon=True)
        self.thread.start()

    def enqueue_pointer(self, token: int, dx: float, dy: float, sx: float, sy: float) -> None:
        # Keep only one accumulated pending delta. If Windows briefly falls behind,
        # stale per-event packets cannot build up into seconds of cursor lag.
        with self.pointer_condition:
            if self.pointer_pending is not None and self.pointer_pending[0] == token:
                old = self.pointer_pending
                self.pointer_pending = (
                    token,
                    max(-20000.0, min(20000.0, old[1] + dx)),
                    max(-20000.0, min(20000.0, old[2] + dy)),
                    max(-250.0, min(250.0, old[3] + sx)),
                    max(-250.0, min(250.0, old[4] + sy)),
                )
            else:
                self.pointer_pending = (token, dx, dy, sx, sy)
            self.pointer_condition.notify()

    def _pointer_worker(self) -> None:
        # Event-driven coalescer: no timer/polling and no unbounded motion backlog.
        while True:
            with self.pointer_condition:
                while self.pointer_pending is None and not self.pointer_stopping:
                    self.pointer_condition.wait()
                if self.pointer_stopping and self.pointer_pending is None:
                    return
                item = self.pointer_pending
                self.pointer_pending = None
            if item is None:
                continue
            token, dx, dy, sx, sy = item
            if token == self.active_token:
                try:
                    if dx or dy:
                        mouse_move(dx, dy)
                    if sx or sy:
                        mouse_scroll(sx, sy)
                except Exception:
                    logger.exception("Pointer input failed")

    def _thread_main(self) -> None:
        try:
            asyncio.run(self._serve())
        except Exception:
            logger.exception("Companion server stopped unexpectedly")
            self.notify("Server error — see HUSH log")
        finally:
            with self.pointer_condition:
                self.pointer_stopping = True
                self.pointer_condition.notify_all()
            if self.pointer_thread and self.pointer_thread.is_alive():
                self.pointer_thread.join(timeout=1.0)

    async def _serve(self) -> None:
        self.loop = asyncio.get_running_loop()
        self.stop_event = asyncio.Event()
        try:
            self.udp_transport, _ = await self.loop.create_datagram_endpoint(
                lambda: PointerDatagramProtocol(self), local_addr=(UDP_HOST, UDP_PORT)
            )
            try:
                udp_socket = self.udp_transport.get_extra_info("socket")
                if udp_socket is not None:
                    udp_socket.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 128 * 1024)
            except OSError:
                pass
            self.ws_server = await websockets.serve(
                self.handle_client, WS_HOST, WS_PORT,
                ping_interval=20, ping_timeout=20, max_size=64 * 1024,
                close_timeout=2,
            )
            self.notify("Waiting for phone")
            logger.info("HUSH server listening on TCP %s and UDP %s", WS_PORT, UDP_PORT)
            await self.stop_event.wait()
        finally:
            if self.ws_server is not None:
                self.ws_server.close()
                await self.ws_server.wait_closed()
            if self.udp_transport is not None:
                self.udp_transport.close()
            release_all()

    async def handle_client(self, websocket: Any, _path: str | None = None) -> None:
        remote = getattr(websocket, "remote_address", None)
        remote_ip = remote[0] if remote else ""
        authenticated = False
        session_token = secrets.randbits(64)
        try:
            raw = await asyncio.wait_for(websocket.recv(), timeout=15)
            hello = json.loads(raw)
            if hello.get("type") != "hello" or not secrets.compare_digest(str(hello.get("pin", "")), self.pin):
                await websocket.send(json.dumps({"type": "error", "message": "Incorrect connection code"}))
                return
            # A single phone owns the mouse at a time. A new authenticated connection replaces it.
            self.active_ip = remote_ip
            self.active_token = session_token
            authenticated = True
            await websocket.send(json.dumps({
                "type": "paired", "udp_port": UDP_PORT,
                "udp_token": f"{session_token:016x}", "protocol": 3,
            }))
            self.notify("Phone connected")
            logger.info("HUSH phone connected from %s", remote_ip)
            async for raw in websocket:
                if self.active_token != session_token:
                    break
                try:
                    message = json.loads(raw)
                    if isinstance(message, dict):
                        process_command(message)
                except (ValueError, TypeError, KeyError):
                    logger.warning("Ignored malformed command")
                except Exception:
                    logger.exception("Input command failed")
        except asyncio.TimeoutError:
            logger.info("Pairing timed out")
        except websockets.ConnectionClosed:
            pass
        except Exception:
            logger.exception("Client connection failed")
        finally:
            if authenticated and self.active_token == session_token:
                self.active_token = None
                self.active_ip = None
                release_all()
                self.notify("Waiting for phone")
                logger.info("HUSH phone disconnected")

    def stop(self) -> None:
        if self.loop and self.stop_event:
            self.loop.call_soon_threadsafe(self.stop_event.set)


class CompanionWindow:
    def __init__(self, background: bool = False) -> None:
        self.root = tk.Tk()
        self.root.title("HUSH Companion")
        self.root.geometry("420x340")
        self.root.resizable(False, False)
        self.root.configure(bg="#080808")
        self.root.protocol("WM_DELETE_WINDOW", self.hide_to_tray)
        self.pin = load_pin()
        self.ip_value = tk.StringVar(value=local_ip())
        self.status_value = tk.StringVar(value="Starting…")
        self.startup_value = tk.BooleanVar(value=self.is_startup_enabled())
        self.ui_queue: queue.Queue[str] = queue.Queue()
        self.tray: Any = None
        self.server = HushServer(self.pin, self.notify)
        self._build_ui()
        self._start_tray()
        self.server.start()
        self.root.after(180, self._drain_queue)
        self.root.after(1500, self._refresh_ip)
        if background and self.tray is not None:
            self.root.withdraw()

    def _build_ui(self) -> None:
        tk.Label(self.root, text="hush", bg="#080808", fg="#f2f2f2", font=("Segoe UI", 21, "bold")).pack(anchor="w", padx=24, pady=(20, 0))
        tk.Label(self.root, text="WINDOWS COMPANION", bg="#080808", fg="#777777", font=("Segoe UI", 8, "bold")).pack(anchor="w", padx=26, pady=(0, 18))

        status = tk.Frame(self.root, bg="#111111", highlightbackground="#262626", highlightthickness=1)
        status.pack(fill="x", padx=22, pady=(0, 15))
        self.status_dot = tk.Label(status, text="●", bg="#111111", fg="#777777", font=("Segoe UI", 10))
        self.status_dot.pack(side="left", padx=(13, 7), pady=10)
        tk.Label(status, textvariable=self.status_value, bg="#111111", fg="#dddddd", font=("Segoe UI", 10)).pack(side="left", pady=10)

        self._value_row("LAPTOP ADDRESS", self.ip_value, "Copy IP", self.copy_ip)
        self._value_row("PAIRING CODE", tk.StringVar(value=self.pin), "Copy code", self.copy_pin)

        tk.Label(self.root, text="Phone and laptop must share the same private Wi-Fi network.", bg="#080808", fg="#777777", font=("Segoe UI", 8)).pack(anchor="w", padx=24, pady=(5, 8))
        startup = tk.Checkbutton(
            self.root, text="Start HUSH when I sign in to Windows", variable=self.startup_value,
            command=self.toggle_startup, bg="#080808", fg="#aaaaaa", activebackground="#080808",
            activeforeground="#ffffff", selectcolor="#151515", font=("Segoe UI", 9),
            highlightthickness=0, borderwidth=0,
        )
        startup.pack(anchor="w", padx=21, pady=(0, 10))

        footer = tk.Frame(self.root, bg="#080808")
        footer.pack(fill="x", padx=22, pady=(0, 14))
        tk.Button(footer, text="Minimise to tray", command=self.hide_to_tray, bg="#171717", fg="#eeeeee", activebackground="#252525", activeforeground="#ffffff", relief="flat", padx=12, pady=7).pack(side="left")
        tk.Button(footer, text="Quit", command=self.quit, bg="#171717", fg="#aaaaaa", activebackground="#252525", activeforeground="#ffffff", relief="flat", padx=12, pady=7).pack(side="right")
        tk.Label(self.root, text="Close this window to keep HUSH running quietly in the system tray.", bg="#080808", fg="#555555", font=("Segoe UI", 7)).pack(anchor="w", padx=24, pady=(0, 10))

    def _value_row(self, label: str, value: tk.StringVar, button: str, callback: Any) -> None:
        row = tk.Frame(self.root, bg="#080808")
        row.pack(fill="x", padx=24, pady=4)
        tk.Label(row, text=label, bg="#080808", fg="#777777", font=("Segoe UI", 7, "bold")).pack(anchor="w")
        line = tk.Frame(row, bg="#080808")
        line.pack(fill="x", pady=(2, 0))
        tk.Label(line, textvariable=value, bg="#080808", fg="#eeeeee", font=("Consolas", 12)).pack(side="left")
        tk.Button(line, text=button, command=callback, bg="#181818", fg="#cccccc", activebackground="#252525", activeforeground="#ffffff", relief="flat", padx=8, pady=3).pack(side="right")

    def notify(self, text: str) -> None:
        try:
            self.ui_queue.put_nowait(text)
        except Exception:
            pass

    def _drain_queue(self) -> None:
        try:
            while True:
                status = self.ui_queue.get_nowait()
                self.status_value.set(status)
                self.status_dot.configure(fg="#78b58d" if status == "Phone connected" else "#777777")
                if self.tray is not None:
                    self.tray.title = f"HUSH — {status}"
        except queue.Empty:
            pass
        if self.root.winfo_exists():
            self.root.after(180, self._drain_queue)

    def _refresh_ip(self) -> None:
        if self.root.winfo_exists():
            self.ip_value.set(local_ip())
            self.root.after(5000, self._refresh_ip)

    def copy_ip(self) -> None:
        self.root.clipboard_clear(); self.root.clipboard_append(self.ip_value.get())
        self.status_value.set("Laptop address copied")

    def copy_pin(self) -> None:
        self.root.clipboard_clear(); self.root.clipboard_append(self.pin)
        self.status_value.set("Pairing code copied")

    def is_startup_enabled(self) -> bool:
        if sys.platform != "win32":
            return False
        try:
            import winreg
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run") as key:
                winreg.QueryValueEx(key, "HUSHCompanion")
                return True
        except OSError:
            return False

    def toggle_startup(self) -> None:
        if sys.platform != "win32":
            return
        try:
            import winreg
            key_path = r"Software\Microsoft\Windows\CurrentVersion\Run"
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path, 0, winreg.KEY_SET_VALUE) as key:
                if self.startup_value.get():
                    command = f'"{sys.executable}" --background'
                    winreg.SetValueEx(key, "HUSHCompanion", 0, winreg.REG_SZ, command)
                else:
                    try:
                        winreg.DeleteValue(key, "HUSHCompanion")
                    except FileNotFoundError:
                        pass
        except Exception as exc:
            self.startup_value.set(False)
            messagebox.showerror("HUSH", f"Could not update Windows startup setting:\n{exc}")

    def _make_icon(self) -> Any:
        if Image is None or ImageDraw is None:
            return None
        image = Image.new("RGBA", (64, 64), (8, 8, 8, 255))
        draw = ImageDraw.Draw(image)
        draw.rounded_rectangle((3, 3, 61, 61), radius=13, fill=(16, 16, 16, 255), outline=(65, 65, 65, 255), width=2)
        # Simple abstract H mark.
        draw.line((20, 17, 20, 47), fill=(238, 238, 238, 255), width=5)
        draw.line((44, 17, 44, 47), fill=(238, 238, 238, 255), width=5)
        draw.line((20, 32, 44, 32), fill=(238, 238, 238, 255), width=5)
        return image

    def _start_tray(self) -> None:
        if pystray is None:
            return
        try:
            menu = pystray.Menu(
                pystray.MenuItem("Open HUSH", lambda _icon, _item: self.root.after(0, self.show)),
                pystray.MenuItem("Quit", lambda _icon, _item: self.root.after(0, self.quit)),
            )
            self.tray = pystray.Icon("HUSH", self._make_icon(), "HUSH Companion", menu)
            threading.Thread(target=self.tray.run, name="HUSH-tray", daemon=True).start()
        except Exception:
            logger.exception("Could not start tray icon")
            self.tray = None

    def show(self) -> None:
        self.root.after(0, self.root.deiconify)
        self.root.after(0, self.root.lift)

    def hide_to_tray(self) -> None:
        if self.tray is not None:
            self.root.withdraw()
        else:
            self.root.iconify()

    def quit(self) -> None:
        try:
            self.server.stop()
            time.sleep(0.05)
            release_all()
            if self.tray is not None:
                self.tray.stop()
        finally:
            self.root.destroy()

    def run(self) -> None:
        self.root.mainloop()


def main() -> None:
    if sys.platform != "win32":
        raise SystemExit("HUSH Companion is for Windows 10/11.")
    background = "--background" in sys.argv
    try:
        CompanionWindow(background=background).run()
    except Exception:
        logger.exception("HUSH Companion failed to start")
        try:
            messagebox.showerror("HUSH Companion", f"HUSH could not start. Details saved to:\n{LOG_PATH}")
        except Exception:
            pass
        raise


if __name__ == "__main__":
    main()
