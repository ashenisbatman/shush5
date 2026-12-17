# HUSH 4.2 — Responsive Controls + Game Profiles

HUSH turns a Samsung Galaxy J6 (Android 10+) into a minimalist, landscape laptop controller for Windows 10/11. The phone and laptop communicate over the same trusted private Wi-Fi network. Runtime control uses a local WebSocket channel for clicks/keys and UDP for pointer motion; there is no Bluetooth, Arduino, browser, or cloud relay.

## Home screen

- Full-screen black trackpad.
- Tiny, low-contrast `HUSH` mark in the top-left, a tiny `cursor` mark in the centre, and a small connection dot in the top-right.
- A very thin bottom divider with five larger, more widely spaced icon-only controls: Wispr, Gaming, Typing, Volume, Settings. The artwork remains restrained; no labels or oversized cards.
- Triple-tap the invisible top-left corner to reveal a narrow side rail. The rail contains the connection/settings entry; it stays hidden otherwise.

## Wispr Flow interaction

Configure Wispr Flow on Windows to use **Right Alt** as its push-to-talk key. HUSH defaults to `RALT` and the companion maps that to Windows `VK_RMENU` (`0xA5`).

- **Single tap:** starts push-to-talk by holding Right Alt. A second single tap releases Right Alt and stops push-to-talk. The first tap waits briefly to see whether it is part of a double tap.
- **Double tap:** sends two quick Right Alt presses, using Wispr's double-tap gesture to toggle hands-free mode.
- Leaving HUSH releases a latched push-to-talk key to avoid a stuck modifier.

The Wispr icon subtly brightens while HUSH believes PTT or hands-free mode is active. HUSH sends keyboard input to the laptop; it does not stream the phone microphone. Wispr Flow must be installed, running, signed in, and allowed to use the laptop microphone. If Wispr is configured to a different shortcut, change the single key in HUSH Settings to the same key name.

## Trackpad gestures

- One-finger movement: move the Windows cursor.
- One-finger tap: left click.
- Two-finger tap: right click.
- Two-finger long-hold, then move: right-button drag on both X and Y axes. Releasing the fingers sends only right-button-up; it does not send Escape or leave fullscreen.
- Three-finger tap: middle click.
- Double-tap, then hold and move: left-button drag.
- Two-finger movement before the long-hold threshold: vertical and horizontal scrolling.
- Two-finger pinch: Ctrl+wheel zoom.
- ACTION_CANCEL / app pause releases any held mouse button to avoid stuck input.

Default pointer sensitivity is 0.42×. Settings provides a 0.08×–2.00× range with 0.01× steps. A logarithmic-style calibration is not assumed; start low and adjust against your laptop touchpad. The value is deliberately conservative and still needs personal calibration on the actual phone/laptop pair; software cannot guarantee a perfect match with every physical laptop trackpad.

## Other dock modes

- **Gaming:** profile selector provides Slow Roads, Roblox and Generic PC layouts. The joystick independently sends W/A/S/D key-down/key-up events and supports diagonals. The right look pad begins a right-button drag only after movement passes touch slop, then sends relative mouse deltas; releasing it always releases the right mouse button. A focus button clicks the game window before controls are used.
- **Slow Roads profile:** joystick up/down = W/S (accelerate/brake or reverse), left/right = A/D (steer); hold Boost = Left Shift; hold Handbrake = Space; Camera = C; Auto = F; Reset = R; UI = U; Lights = H; Weather = Q/E. These match the reported keyboard bindings for the browser game; the exact response of its mouse/look mode depends on the game's own settings.
- **Typing:** landscape laptop-style keyboard with letters, numbers, punctuation, Esc, F1–F12, navigation keys, modifiers, arrows, Backspace, Enter and Space. It sends actual Windows key-down/key-up events to the currently focused app, not just text into a local box. The top line is only a local preview.
- **Volume:** tap the speaker icon for Volume Up; long-press for Volume Down.
- **Settings:** connect/disconnect, saved laptop address and six-digit code, pointer sensitivity, Wispr Right Alt key and Escape/cancel.

## Windows companion

The companion is a GUI app packaged without a console window. It displays the laptop LAN address and a six-digit pairing code, can minimise to the Windows system tray, and optionally starts when the user signs in. It must remain running in the tray/background while HUSH controls the laptop; no terminal window needs to stay open.

- TCP/WebSocket `8765`: pairing, clicks, key transitions, typing and Wispr commands.
- UDP `8766`: low-latency pointer and scroll deltas.

Connect the phone and laptop to the same trusted private Wi-Fi network. If Windows Firewall prompts, allow HUSH on **Private networks only**. Do not port-forward or expose these ports to the internet. The pairing code is stored in `%LOCALAPPDATA%\\HUSH\\settings.json`; logs are stored in `%LOCALAPPDATA%\\HUSH\\hush.log`.

## GitHub cloud build

The workflow must be placed at this exact path:

```text
.github/workflows/build.yml
```

On a push to `main`, GitHub Actions builds two downloadable artifacts:

- `HUSH-Android-APK` — Android debug APK.
- `HUSH-Windows-Companion` — standalone Windows GUI executable.

If Windows hides `.github`, enable File Explorer → View → Show → Hidden items. A duplicate copy of the workflow is provided in `GITHUB_WORKFLOW.txt` for manually creating the file on GitHub.

## Build configuration

- Android minimum SDK: 29 (Android 10).
- Compile/target SDK: 35.
- JDK: 17; Gradle: 8.9.
- Windows companion: Python 3.11; packaged with PyInstaller.

## Validation status

Static checks in this package include Python syntax, XML parsing, workflow-path presence, key-map checks, and ZIP integrity. A full Android compile and physical Samsung J6/Windows 11 test have not been performed in this environment. A successful GitHub build proves compilation, not end-to-end pointer latency or Wispr behavior; those must be checked on the actual devices.


## HUSH 4.2 changes

- Bottom dock icons are larger and have more horizontal spacing.
- Sensitivity now ranges from 0.08× to 2.00×; default is 0.42×.
- A two-finger long-hold followed by movement performs a right-button drag. It always sends a matching right-button-up on release/cancel; it does not send Escape.
- Gaming defaults to a Slow Roads profile with throttle/brake/steering joystick axes and dedicated Boost, Handbrake, Camera, Auto, Reset, UI, Lights and Weather controls. For Slow Roads, choose **Keyboard** input on the game start screen: HUSH sends W/A/S/D and keyboard shortcuts, not an analog gamepad signal. Move the laptop cursor over the game canvas and use FOCUS before driving. Roblox and Generic profiles remain available.
- Gaming joystick uses pointer IDs and releases held keys on touch cancel.
- Camera/look pad performs right-button drag only after a real drag begins, avoiding an accidental context click on a simple tap.
- Windows pointer server coalesces motion into one pending delta to avoid a stale unbounded packet backlog.
