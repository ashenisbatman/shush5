# HUSH 3.2 changes

- Reworked pointer transport to flush from a dedicated event-driven sender thread instead of a fixed 2 ms polling timer.
- Coalesces pending pointer/scroll deltas only while a packet is in flight.
- Removed the initial touch-slop movement dead zone; tap classification still uses touch slop.
- Added high-priority Wi-Fi sender thread and optional low-delay traffic-class hint.
- Added actual key-down/key-up behavior for the full QWERTY keyboard, function keys, navigation keys, modifiers, system keys, and key-repeat while held.
- The typing preview is only an echo; Backspace and shortcuts act in the focused Windows application.
- Split the function and navigation rows so special keys are easier to tap in landscape.
- Added left/right mouse hold controls in Gaming Mode; retained one-finger left click, two-finger right click, three-finger middle click, and double-tap/hold drag.
- Wispr gestures: tap for hands-free, double tap for double-PTT, hold for push-to-talk; configured shortcuts are editable.
- Increased double-tap detection to align with Wispr's documented sub-500 ms double-PTT gesture.
- Reset pointer setting with a moderate 0.62 default and 0.20–1.20 calibration range.
- Corrected Android manifest to valid XML and declared internet/Wi-Fi permissions.
- App version: 3.2.0 (versionCode 5).
