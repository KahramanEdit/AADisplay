package io.github.nitsuya.aa.display.xposed

import de.robv.android.xposed.XposedBridge

fun log(tag: String, message: String) {
    XposedBridge.log("[$tag] $message")
}

fun log(tag: String, message: String, t: Throwable?) {
    XposedBridge.log("[$tag] $message")
    if(t != null){
        XposedBridge.log(t)
    }
}
// fix2: system_server çöküşlerinde logcat kaybolur -> kritik adımları diske yaz.
// (/data/system system_server tarafından yazılabilir; /data/local/tmp system_server için salt-okunur)
private val DISK_LOG = java.io.File("/data/system/aad_exit.log")

fun logDisk(tag: String, message: String) {
    log(tag, message)
    try {
        DISK_LOG.appendText("${java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())} [$tag] $message\n")
    } catch (t: Throwable) { }
}

fun logDisk(tag: String, message: String, t: Throwable?) {
    log(tag, message, t)
    try {
        DISK_LOG.appendText("${java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())} [$tag] $message: $t\n")
    } catch (tt: Throwable) { }
}
