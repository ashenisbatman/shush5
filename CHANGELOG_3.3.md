# HUSH 3.3 — Input & Responsiveness Update

- Reaffirmed desktop trackpad gesture mapping: one-finger tap = left click; two-finger tap = right click; three-finger tap = middle click; double-tap/hold/move = left drag; release/cancel always releases the mouse button.
- Mouse click/down/up controls now queue behind pending UDP pointer motion to reduce clicks registering at the previous cursor position.
- Typing page sends real Windows virtual-key down/up events, including function/navigation keys and modifier chords; Windows handles held-key repeat.
- Wispr icon supports hands-free single tap, double push-to-talk tap, and hold-to-talk; shortcut defaults match Wispr's Windows documentation and are configurable.
- Reduced and reset the default pointer sensitivity using a new preference key; added a conservative speed-based gain curve without smoothing or a polling timer.
- Pointer sender remains event-driven; Windows pointer datagrams are handled by a dedicated worker and already-queued deltas are batched before SendInput.
- Removed the no-coalesce mouse move flag so Windows can coalesce excess motion messages under heavy input.
- Bumped Android version to 3.3.0 (versionCode 6).
