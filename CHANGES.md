# AADisplay v0.26#16.7+beta — AA 18.2 uyum düzeltmeleri (v0.26-fix1)

Kaynak: koalaauto/AADisplay-Beta (main). Cihaz: Android Auto 18.2.664664, Android 16.

Değişen dosyalar:
- aa-display/src/main/java/io/github/nitsuya/aa/display/xposed/hook/AndroidHook.kt
  * Power.powerPress matcher: (JIZ) veya (JII) kabul edilir.
  * (JII) için `beganFromNonInteractive` argümanı anlamsız (caller'lar hep 1 veriyor) ->
    PowerManager.isInteractive üzerinden gerçek ekran durumu kullanılır.
    Okunamazsa hook hiçbir şey yapmaz (ekran kapalı kalmasın).
- aa-display/src/main/java/io/github/nitsuya/aa/display/xposed/hook/aa/AaUiHook.kt
  * hookRadius: ProjectionWindowDecorationParams ctor matcher `parameterCount >= 9`
    (18.2: 12 param -> IIIIIIIZZI + DropShadowParams + DragParams; index 5 hâlâ cornerRadius).
  * startAaDisplay() eklendi: eski CarSystemUiControllerService.a(Intent) yoksa (AA 18+)
    GhostActivity + "CarActivityServiceComponentName" + setLaunchDisplayId ile başlatır.
  * findProjectionDisplayId(): default display ve "AADisplay-*" hariç, adı Android Auto /
    CarVirtual / Projection olan display'i seçer; logcat'e `AaUiHook: displays=` yazar.

Yanlış alarm: LayoutInfo ctor (11 param, 18.2 Lowd;) aslında kodun fallback'iyle uyumlu
(a=resId, j=layoutType, d=isRhd, e=hasVerticalRail). Değişiklik yok.

DOĞRULANMADI: derleme/cihaz testi yapılmadı. GhostActivity yolu cihazda test edilince
logcat'teki `AaUiHook: displays=` satırı ile display seçimi düzeltilebilir.

## 0.26-fix2 — exit crash hardening

Reported: after mirroring, tapping the in-app exit button made the screen go black
and system_server restarted (SYSTEM_RESTART dropbox entry, no ANR, empty tombstone).

Root-cause suspects found in the teardown path (all in system_server):
- `CoreManagerService.onDestroyDisplay()` ran on the main thread.
- `AaVirtualDisplayAdapter.onDestroy()` had 7 unguarded steps; the first failure
  skipped the rest (display left half-released) and nothing was logged to disk.
- `ShellManagerService.destroyVirtualDisplayAfter()` (root shell) was called
  synchronously and can block.
- `removeMirror()` could not match its map key (SurfaceControl has no equals
  override) so entries leaked and got released again in onDestroy.

Changes:
- Teardown moved off the main thread (`runIO`), every step wrapped individually.
- Root shell command now runs on its own coroutine.
- `removeMirror()` matches the map entry by identity, and releases are guarded.
- `close()` in DisplayWindow guarded step by step.
- New `logDisk()` helper writes to `/data/local/tmp/aad_exit.log` so the crash
  path survives the logcat wipe on restart.
- versionCode 3005, versionName 0.26#16.7+beta-fix2.
