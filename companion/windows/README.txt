HUSH WINDOWS COMPANION — 4.2

Run HUSH-Companion.exe. It opens a small setup window, starts the local server, and displays the laptop address and pairing code. Minimise the setup window to keep HUSH in the Windows system tray. Enable "Start HUSH when I sign in to Windows" to run it automatically after sign-in.

The app must remain running in the background/tray while the phone controls the laptop. No terminal window needs to remain open.

Phone and laptop must share the same trusted private Wi-Fi network. HUSH uses TCP/WebSocket port 8765 for pairing, clicks, key events, typing and Wispr commands, and UDP port 8766 for pointer/scroll packets.

When Windows Firewall asks, allow HUSH on Private networks only. Do not create router port forwards or expose either port to the internet.

Wispr: configure Wispr Flow's push-to-talk shortcut to Right Alt. HUSH sends Right Alt down on the first single tap of the waveform icon and releases it on the next single tap. A double tap sends two quick Right Alt presses, which Wispr uses to toggle hands-free mode. The companion maps RALT to VK_RMENU (0xA5). Wispr must be installed, running, signed in and allowed to use the laptop microphone.

The pairing code is stored under %LOCALAPPDATA%\HUSH\settings.json. Logs are stored under %LOCALAPPDATA%\HUSH\hush.log.

Pointer updates are coalesced into a single pending delta if Windows falls behind, preventing stale motion packets from queuing into cursor lag. App pause and controller exit can request RELEASE_ALL to clear held keys and mouse buttons.
