# AADisplay (Clenix fork)

An Xposed / LSPosed module that mirrors almost any app onto the Android Auto screen via a VirtualDisplay.

Fork of [Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay), based on the archived
[koalaauto/AADisplay-Beta](https://github.com/koalaauto/AADisplay-Beta) 0.26#16.7+beta tree,
with Android Auto 18.2 compatibility fixes by **Clenix / Kahraman**.

## Supported Android Auto versions

| Android Auto | Status |
|---|---|
| 16.x | Supported (upstream base) |
| 18.2 | Fix prepared — pending device verification |

> Rows marked "pending device verification" are **not confirmed working yet**.

## Requirements

- Android 12+ (SDK 31+)
- Rooted device with **LSPosed** (scope: System Framework + Android Auto)
- Working Android Auto (`com.google.android.projection.gearhead`)

## Usage

1. Enable the module in **LSPosed** and scope it to **System Framework** + **Android Auto**.
2. Set your launcher package name in the module settings.
3. Optional: tune DPI for the car screen, or inject Android Auto properties.

Root is only used for user-configured shell commands — deny it if you don't need that.

## Changes

See [`CHANGES.md`](CHANGES.md).

## License

GPL-3.0 — same as upstream. Original work by [@Nitsuya](https://github.com/Nitsuya);
beta continuation by [koalaauto](https://github.com/koalaauto).
