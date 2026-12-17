# HUSH 4.1

- Added a five-icon, tiny bottom dock matching the supplied landscape reference: Wispr, Gaming, Typing, Volume, Settings.
- Kept the main screen almost entirely black, with tiny corner branding, a faint central cursor marker and a small connection indicator.
- Kept the triple-tap top-left gesture for the narrow hidden side rail.
- Changed Wispr interaction to single tap = latched Right-Alt push-to-talk; a second single tap releases it. Double tap = two quick Right-Alt presses to toggle hands-free.
- Added a short tap-recognition window so a double tap does not trigger a single-tap PTT first.
- Added correct Windows Right Alt mapping (VK_RMENU / 0xA5) to the companion.
- Changed dock glyphs to thinner, less visually heavy vector icons.
- Added lifecycle cleanup so a latched PTT key is released if HUSH backgrounds.
- Added a fresh sensitivity preference key with a conservative 0.28 default and 0.06–0.70 range.
- Bumped Android version to 4.1.0.
