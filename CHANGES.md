# Changelog

## 0.26-fix29 — panel shift (working)

- The floating panel no longer shifts / clips after the projected window is resized.
- Verified on device: RedMagic 11 Pro, Android 16, Android Auto 18.2.

## 0.26-fix23 — floating button panel

- New `aa_facet_bar` panel with an auto-hiding edge-swipe button (hides again after 6 s).
- Added the screenshot pair in the README.

## 0.26#16.7+beta — AA 18.2 compatibility fixes

- Android Auto 18.2 compatibility work: the display start path and the projected-window layout
  values were adjusted for the 18.2 build.
- Not fully verified at this point (build / device test pending at the time).

## 0.26-fix2 — exit crash hardening

- The teardown path after exiting the mirrored session was rebuilt: every step is now isolated,
  slow work moved off the main thread, and the virtual display release is guarded so a single
  failure no longer leaves a half-released display behind.
- Exit-path logging is written to a file on the device so it survives a logcat wipe.
