HUSH 4.2 — QUICK START

1. Upload the contents of this folder to a new/private GitHub repository, preserving every folder.
2. The required GitHub Actions file path is exactly: .github/workflows/build.yml
   Windows may hide .github. Enable File Explorer > View > Show > Hidden items. If needed, create the file manually on GitHub and copy the contents of GITHUB_WORKFLOW.txt.
3. Commit to main and open the repository's Actions tab.
4. After success, download HUSH-Android-APK and HUSH-Windows-Companion artifacts.
5. Extract both ZIPs. Install app-debug.apk on the Samsung J6 and run HUSH-Companion.exe on Windows.
6. Keep phone and laptop on the same trusted private Wi-Fi network. Allow the companion through Windows Firewall on Private networks only.
7. On first use, open HUSH > triple-tap top-left > Settings. Enter the laptop IP and six-digit code. HUSH remembers them and reconnects automatically when possible.
8. Wispr: configure Wispr Flow's push-to-talk shortcut to Right Alt. Single tap on the Wispr icon latches push-to-talk; a second single tap releases it; double-tap sends two quick Right Alt presses for hands-free toggle.

HOME: black landscape trackpad with a tiny cursor label and a larger, more spaced five-icon bottom dock (Wispr, Gaming, Typing, Volume, Settings). Triple-tap the top-left corner for the narrow hidden settings rail.

TRACKPAD: one-finger move; one-finger tap left click; two-finger tap right click; three-finger tap middle click; two-finger long-hold then move = right-button drag in both axes; double-tap/hold/move = left-button drag; two-finger scroll; pinch zoom. Right-drag release sends only right-button-up, never Escape.

GAMING: tap the profile name to cycle Slow Roads, Roblox and Generic. Slow Roads defaults: joystick up/down W/S, left/right A/D, hold BOOST (Left Shift), hold HANDBRAKE (Space), CAMERA C, AUTO F, RESET R, UI U, LIGHTS H, WEATHER Q/E. Choose Keyboard input in Slow Roads before starting. HUSH sends W/A/S/D key-down/up events, not analog gamepad values. Place the laptop cursor over the game canvas and tap FOCUS so the game receives keyboard input. The right look pad performs right-button drag when the finger moves.

SENSITIVITY: Settings ranges from 0.08x to 2.00x in 0.01x steps; default 0.42x. Start low and tune to your laptop.

The Windows companion is a GUI/tray app, not a terminal script. It must remain running in the tray/background while HUSH controls the laptop. Enable Start with Windows in companion settings if desired.

Ports: TCP/WebSocket 8765 and UDP 8766. Never expose them to the public internet.

Static checks have been run. A full Android compile and physical Samsung J6/Windows 11 test still need GitHub Actions and on-device verification. If Android refuses an update signed with a different debug key, uninstall the older debug APK before installing the new one.
