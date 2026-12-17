# HUSH 4.2

- Increased bottom dock icon size and spacing while keeping the quiet, icon-only appearance.
- Expanded sensitivity range to 0.08×–2.00×, default 0.42×.
- Added two-finger long-hold then move for right-button drag on both axes; release sends only right-button-up, never Escape.
- Added Slow Roads, Roblox and Generic PC gaming profiles.
- Slow Roads maps joystick up/down to W/S and left/right to A/D, with dedicated hold/tap actions for Shift, Space, C, F, R, U, H, Q and E.
- Camera pad now holds right mouse only after a real drag starts, and releases on lift/cancel.
- Added pointer-ID-aware joystick handling and key-release safety.
- Replaced the Windows companion's unbounded pointer queue with a condition-based coalescing buffer to prevent stale motion backlog.

Build validation is required through GitHub Actions. Physical responsiveness, touch behaviour, Slow Roads mouse steering, and Roblox input remain device/game dependent and must be tested on the Samsung J6 and Windows laptop.

- Clarified Slow Roads setup: select Keyboard mode in the game and use FOCUS after placing the laptop cursor over the game canvas.
