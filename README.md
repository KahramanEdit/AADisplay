<h1 align="center">AADisplay</h1>

<p align="center">
  <strong>Mirror any app onto the Android Auto screen through a VirtualDisplay, without a car screen.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Module-LSPosed-8b5cf6?style=for-the-badge&labelColor=1e1e2e" alt="LSPosed" />
  <img src="https://img.shields.io/badge/Version-0.26--fix29%20(versionCode%203030)-10b981?style=for-the-badge&labelColor=1e1e2e" alt="Version 0.26-fix29" />
  <img src="https://img.shields.io/badge/Android-12%2B%20(minSdk%2031)-3ddc84?style=for-the-badge&labelColor=1e1e2e&logo=android&logoColor=white" alt="Android 12+" />
  <img src="https://img.shields.io/badge/Tested%20on-RedMagic%2011%20Pro%20(NX809J)-e11d48?style=for-the-badge&labelColor=1e1e2e" alt="RedMagic 11 Pro" />
  <img src="https://img.shields.io/badge/Android%20Auto-18.2-4285f4?style=for-the-badge&labelColor=1e1e2e" alt="Android Auto 18.2" />
  <img src="https://img.shields.io/badge/License-GPL--3.0-3b82f6?style=for-the-badge&labelColor=1e1e2e" alt="GPL-3.0" />
</p>

<p align="center">
  <a href="#why">Why</a> &bull;
  <a href="#screenshots">Screenshots</a> &bull;
  <a href="#supported-android-auto-versions">AA versions</a> &bull;
  <a href="#how-it-works">How it works</a> &bull;
  <a href="#installation">Installation</a> &bull;
  <a href="#settings">Settings</a> &bull;
  <a href="#logs">Logs</a> &bull;
  <a href="#known-limits">Known limits</a> &bull;
  <a href="#disclaimer">Disclaimer</a> &bull;
  <a href="#building">Building</a> &bull;
  <a href="#changelog">Changelog</a> &bull;
  <a href="#credits">Credits</a>
</p>

---

## Why

Android Auto only shows apps that opted in. AADisplay fakes a VirtualDisplay, puts a
mirrored copy of your phone screen on it and hands it to Android Auto — so **any app**
ends up on the car display.

Fork of [Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay), rebuilt on the archived
[koalaauto/AADisplay-Beta](https://github.com/koalaauto/AADisplay-Beta) `0.26#16.7+beta` tree,
with Android Auto 18.2 fixes and a few additions — maintained by **Clenix/Kahraman**.

---

## Screenshots

<table>
<tr>
<td align="center"><img src="https://raw.githubusercontent.com/KahramanEdit/AADisplay/main/Photos/IMG_20261229_220737.jpg" width="440" /><br/><sub><b>Panel hidden</b> — round floating button on the left edge</sub></td>
<td align="center"><img src="https://raw.githubusercontent.com/KahramanEdit/AADisplay/main/Photos/IMG_20261229_220740.jpg" width="440" /><br/><sub><b>Panel open</b> — tap the button, hides again after 6 s</sub></td>
</tr>
</table>

---

## Supported Android Auto versions

The main screen shows your installed Android Auto version with a check (supported) or a
warning (may not work).

| Android Auto | Status |
|---|---|
| 16.1 | Supported |
| 16.7 | Supported (upstream base) |
| **18.2** | **Supported — verified on device** (RedMagic 11 Pro, Android 16) |
| anything else | Untested — the app warns "may not work" |

---

## How it works

Scope (`xposed_scope`): `android` (System Framework) + `com.google.android.projection.gearhead`
(Android Auto), plus the launcher packages you configure.

**`system_server` → `AndroidHook`**
- `ServiceManager.addService` → injects `CoreManagerService` (the Binder bridge to the app)
- `ActivityTaskSupervisor.isCallerAllowedToLaunchOnDisplay` → lets our app launch onto the virtual display
- `PhoneWindowManager.powerPress` → Screen-off-only mode (`(JIZ)` and `(JII)` signatures)
- `ActivityTaskManagerService.startProcessAsync` / `IApplicationThread.bindApplication` → app context fix

**`com.google.android.projection.gearhead` → `AndroidAuoHook`**
- `AaSignatureHook` — signature check bypass (DexKit string: "Package has more than one signature.")
- `AaDpiHook` — injects `AndroidAutoDpi` into `DisplayParams` / `CarDisplay` constructors
- `AaUiHook` — rewrites the AA layout (`LayoutInfo`), injects the `aa_facet_bar` control bar,
  squares off the projected corners (`ProjectionWindowDecorationParams`), and opens AADisplay
  automatically when the AA display shows up (`AutoOpen` via `DisplayManager.DisplayListener`)
- `AaBtnEventHook` — physical AA key events; long-press runs `VoiceAssistShell`
- `AaPropsHook` — injects extra Android Auto / Play Services Car properties
- `AaBasicsHook` — install-source spoof (reports `com.android.vending`)

**App side**
- `AaVirtualDisplayAdapter` — creates the virtual display, mirrors apps, handles tasks
- `DisplayWindow` — floating controller on the phone screen (exit, screen-off, mirror, recent tasks)
- `ShellManagerService` — runs your `CreateVirtualDisplayBefore` / `DestroyVirtualDisplayAfter` shell commands

Log tag: `AAD_` (for example `AAD_AaUiHook`)

---

## Installation

1. **Install the APK** (see [Releases](https://github.com/KahramanEdit/AADisplay/releases/latest)).
2. Enable the module in **LSPosed**.
3. Make sure the scope includes **System Framework (android)** and **Android Auto**
   (`com.google.android.projection.gearhead`).
4. Reboot (or restart the Android Auto processes) once so the hooks load.
5. Open the app → it should show **Activated**; check **Android Auto Version** has a green check.

> Root is only used for the shell commands you configure yourself. Deny it if you don't need that.

Quick check after installing:

```bash
su -c "logcat -d -v time | grep AAD_"
```

---

## Settings

| Setting | What it does |
|---|---|
| Auto Open | Start AADisplay by itself when Android Auto connects |
| Default Launch Package | App to launch when the virtual display is created (default `com.autonavi.amapauto`) |
| Home Package | App for the Home key on the virtual display |
| Android Auto DPI | DPI injected into Android Auto (0 = default) |
| Mirrored Display DPI | DPI of the mirrored display (0 = default) |
| Keep Display Alive After Exit | Seconds to keep the display after leaving (default 180) |
| Screen Off Only | Power key only turns the phone screen off |
| Block AA Split Screen | Hide AA's dashboard/split screen so the mirrored app gets the full screen |
| Force Right Angle | Square off the projected screen corners |
| Keyboard (IME) Display | Which display the keyboard shows on |
| Voice Assistant Shell | Root shell command run on long-press of the assistant key |
| Execute Before Creating / After Destroying Virtual Display | Your shell commands around the display lifetime |
| Advanced (optional) | Extra `name=value` system properties injected into Android Auto |

---

## Known limits

- Requires **Android 12+** and LSPosed (or a compatible Xposed environment).
- Some ROMs are unstable or may crash — **use at your own risk**.
- Theoretically could work on Android 10+, but there is no device support and no maintenance for it.
  Pull requests are welcome.
- Auto Open depends on the AA display appearing (`CarVirtualDeviceActivityVD`), so give it
  a few seconds after Android Auto connects.
- Tested only on the RedMagic 11 Pro (NX809J · Android 16 · Android Auto 18.2).

---

## Disclaimer

- Using this module means you accept all consequences — including, but not limited to,
  **device damage or traffic accidents**. Do not operate the mirrored screen while driving.
- The project is not liable for anything derived from it.
- Keep it open source — issues and pull requests are welcome, but **do not add features meant
  for illegal purposes**.
- Issues unrelated to this project (Magisk/LSPosed setup, "Android Auto does not connect",
  etc.) will be closed.
- The maintainer may **stop updating or delete the project at any time**.

---

## Building

Requirements: Termux `openjdk-17`, Android platform 36, build-tools; Gradle 8.14.3 + AGP 8.11.2
fetch the rest on first run.

```bash
export JAVA_HOME=/data/data/com.termux/files/usr/lib/jvm/java-21-openjdk
./gradlew assembleDebug
```

> On aarch64 Termux the build-tools binaries (aapt2, d8, zipalign, apksigner) must be the
> Termux ones — the x86_64 ones from the SDK do not run there.

---

## Changelog

| Version | versionCode | Notes |
|---|---|---|
| 0.26#16.7+beta | 3004 | Archive base (koalaauto/AADisplay-Beta) |
| 0.26-fix1 | 3004 | **AA 18.2 compatibility**: `powerPress (JII)`, `ProjectionWindowDecorationParams` ≥9 params, start via GhostActivity |
| 0.26-fix2 | 3005 | Exit teardown hardening (off main thread, guarded steps, async shell) |
| 0.26-fix2b | 3006 | Exit button restored (UI on main thread), disk log moved to `/data/system` |
| 0.26-fix3 | 3007 | Links point at this fork; Android Auto version row on the main screen |
| 0.26-fix4 | 3008 | Auto Open works without the facet bar (`DisplayListener`) |
| 0.26-fix5 | 3009 | Root Privilege row gets a status icon |
| 0.26-fix6 … fix14 | 3010–3018 | Auto-hide edge-swipe panel, 6 s timeout, auto-open via `ProjectionContext`, exit-button fixes, AA 18.2 display watcher |
| 0.26-fix15 … fix22 | 3019–3026 | Exit button on disconnect, fullscreen (content margins, rail kept 114 px), Soft/Normal Reboot split, AA version row |
| **0.26-fix29** | **3030** | **Round floating button opens the panel** (floating button in the facet bar, panel shift `(barW−railW)/2`, 6 s auto-collapse) |

Detailed notes: [CHANGES.md](CHANGES.md)

---

## Credits

Forked from [Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay) · beta tree by
[koalaauto/AADisplay-Beta](https://github.com/koalaauto/AADisplay-Beta).

Libraries: AOSP · YAMF · DexKit · Hide-My-Applist · HiddenApi · LSPosed · xposed · Material · QAuxiliary · ViewBindingUtil

---

## License

[GPL-3.0](LICENSE) — original work by [@Nitsuya](https://github.com/Nitsuya); maintained by **Clenix/Kahraman**
