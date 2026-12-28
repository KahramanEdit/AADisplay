package io.github.nitsuya.aa.display.xposed.hook.aa

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import com.github.kyuubiran.ezxhelper.init.InitFields
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.github.kyuubiran.ezxhelper.utils.findConstructor
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import io.github.nitsuya.aa.display.BuildConfig
import io.github.nitsuya.aa.display.service.AaActivityService
import io.github.nitsuya.aa.display.util.AADisplayConfig
import io.github.nitsuya.aa.display.xposed.hook.AaHook
import io.github.nitsuya.aa.display.xposed.log
import org.luckypray.dexkit.DexKitBridge

/**
 * Otomatik başlatma (AutoOpen) — ana gearhead sürecinde.
 *
 * AA'nın uygulama listesi nesnesi CarUiEntry ana süreçte oluşuyor (:projection
 * sürecinde değil — loglarda ctor hook'u hiç tetiklenmiyordu). Ctor'u yakalayıp
 * AA projeksiyon ekranı gelince startCarActivity(Intent) çağırıyoruz; bu,
 * uygulama listesinde AADisplay'e tıklamanın birebir aynısı.
 */
object AaAutoStartHook : AaHook() {
    override val tagName: String = "AAD_AaAutoStartHook"

    private var entry: java.lang.ref.WeakReference<Any>? = null
    private var displayListenerRegistered = false
    private var launched = false

    override fun isSupportProcess(processName: String): Boolean = processName == processMain

    override fun loadDexClass(bridge: DexKitBridge, lpparam: XC_LoadPackage.LoadPackageParam) {}

    override fun hook(config: SharedPreferences, lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!AADisplayConfig.AutoOpen.get(config)) {
            log(tagName, "AutoOpen=false, skip")
            return
        }
        try {
            findConstructor("com.google.android.gearhead.appdecor.CarUiEntry") { parameterCount >= 3 }
                .hookAfter { param ->
                    entry = java.lang.ref.WeakReference(param.thisObject)
                    log(tagName, "CarUiEntry captured")
                    waitForProjectionDisplay()
                }
            log(tagName, "CarUiEntry ctor hook installed (main process)")
        } catch (t: Throwable) {
            log(tagName, "CarUiEntry hook failed", t)
        }
    }

    private fun waitForProjectionDisplay() {
        if (displayListenerRegistered) return
        displayListenerRegistered = true
        val handler = Handler(Looper.getMainLooper())
        val dm = InitFields.appContext.getSystemService(DisplayManager::class.java) ?: return

        fun projectionDisplay(): Int? = dm.displays.firstOrNull { d ->
            val n = d.name ?: ""
            d.displayId != 0 && (n.contains("CarVirtual", true) || n.contains("Projection", true))
        }?.displayId

        fun tryLaunch(reason: String) {
            if (launched) return
            val id = projectionDisplay() ?: run {
                log(tagName, "wait ($reason): projection display yok")
                return
            }
            launched = true
            log(tagName, "wait ($reason): displayId=$id -> launch scheduled")
            handler.postDelayed({
                try {
                    val ui = entry?.get()
                    if (ui == null) { launched = false; log(tagName, "entry gone"); return@postDelayed }
                    val m = ui.javaClass.getMethod("startCarActivity", Intent::class.java)
                    val launch = Intent().apply {
                        component = ComponentName(BuildConfig.APPLICATION_ID, AaActivityService::class.java.name)
                        putExtra("android.intent.extra.PACKAGE_NAME", BuildConfig.APPLICATION_ID)
                        putExtra("ANDROID_AUTO_APP_LAUNCHER_INTENT", true)
                    }
                    m.invoke(ui, launch)
                    log(tagName, "startCarActivity invoked (auto-open)")
                } catch (t: Throwable) {
                    launched = false
                    log(tagName, "startCarActivity error", t)
                }
            }, 1500)
        }

        tryLaunch("existing")
        dm.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                val n = dm.getDisplay(displayId)?.name ?: ""
                log(tagName, "displayAdded $displayId $n")
                if (n.contains("CarVirtual", true)) tryLaunch("displayAdded")
            }
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {}
        }, handler)
        log(tagName, "display listener registered")
    }
}
