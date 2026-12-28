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
