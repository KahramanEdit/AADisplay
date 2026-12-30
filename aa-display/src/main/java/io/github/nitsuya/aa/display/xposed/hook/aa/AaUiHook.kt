package io.github.nitsuya.aa.display.xposed.hook.aa

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.hardware.display.DisplayManager
import android.support.car.Car
import android.support.car.CarConnectionCallback
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.github.kyuubiran.ezxhelper.init.InitFields
import com.github.kyuubiran.ezxhelper.utils.argTypes
import com.github.kyuubiran.ezxhelper.utils.findConstructor
import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.getIdByName
import com.github.kyuubiran.ezxhelper.utils.getObjectOrNull
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import com.github.kyuubiran.ezxhelper.utils.hookBefore
import com.github.kyuubiran.ezxhelper.utils.loadClass
import com.github.kyuubiran.ezxhelper.utils.staticMethod
import de.robv.android.xposed.callbacks.XC_LoadPackage
import de.robv.android.xposed.callbacks.XCallback
import io.github.nitsuya.aa.display.BuildConfig
import io.github.nitsuya.aa.display.R
import io.github.nitsuya.aa.display.service.AaActivityService
import io.github.nitsuya.aa.display.util.AABroadcastConst
import io.github.nitsuya.aa.display.util.AADisplayConfig
import io.github.nitsuya.aa.display.util.getGmsCarFirstPartyManager
import io.github.nitsuya.aa.display.util.startCarAaDisplay
import io.github.nitsuya.aa.display.xposed.hook.AaHook
import io.github.nitsuya.aa.display.xposed.hook.abortMethod
import io.github.nitsuya.aa.display.xposed.log
import io.github.nitsuya.aa.display.xposed.logDisk
import io.github.nitsuya.template.bases.runMain
import io.github.qauxv.ui.CommonContextWrapper
import kotlinx.coroutines.delay
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Constructor
import java.lang.reflect.Method

object AaUiHook: AaHook() {
    override val tagName: String = "AAD_AaUiHook"

    private var layoutInfoConstructor: Constructor<*>? = null
    private var startMethod: Method? = null

    private var resLayoutLeftResourceId: Int = 0
    private var resLayoutRightResourceId: Int = 0

    // AA 16.7 引入 cielo 布局体系：竖排栏运行时改走 sys_ui_cielo_layout_canonical_vertical_rail_*，
    // 旧 sys_ui_layout_canonical_vertical_rail_* 资源保留但不再被运行时选用。
    // 同时 LayoutInfo 构造器 layoutType 参数由 int 变成混淆枚举（16.7=Lyoi;）。
    // 该枚举 toString() 被重写为返回 ordinal 数字串（所以 logcat 里 "layoutType=10" 是数字，
    // 真实身份是 ordinal/q==10 的常量 PORTRAIT_STANDARD），但 Enum.name() 反射仍返回
    // 可读常量名（构造时 Enum.<init>(String,int) 传的就是 "PORTRAIT_STANDARD" 等）。
    // 因此按 Enum.name() 反查比按 ordinal/混淆类名稳。
    private const val ENUM_VERTICAL_RAIL_LHD = "STANDARD_VERTICAL_RAIL"
    private const val ENUM_VERTICAL_RAIL_RHD = "STANDARD_VERTICAL_RAIL_RTL"
    // 竖屏底栏走 single-pane 的 PORTRAIT_SHORT（对应 sys_ui_layout_short_portrait）。
    // 不用 PORTRAIT_STANDARD：那是双拼布局（上半地图 widget + 下半 app），
    // 会让镜像内容只占下半屏、上半被 AA 默认 Google Maps 占（实机已证）。
    private const val ENUM_PORTRAIT_SHORT = "PORTRAIT_SHORT"

    // 不改写的 layoutType（按 Enum.name() 前缀/全名判断，跨版本稳定）：
    // CLUSTER_* = 仪表盘独立物理屏，AUXILIARY_* = 副屏，UNKNOWN_LAYOUT = 未定，
    // 这些不是我们要投的主内容屏，强行塞竖排栏会错位。其余（STANDARD* / WIDESCREEN* /
    // PORTRAIT_* / SEMI_WIDESCREEN* / SHORT_CANONICAL* 等内容屏）一律改成竖排栏。
    // 这复刻了 16.1 旧 int 逻辑"除 cluster/auxiliary 外都转竖排栏"的设计意图。
    private fun shouldKeepLayoutTypeByName(name: String): Boolean {
        return name == "UNKNOWN_LAYOUT" ||
            name.startsWith("CLUSTER") ||
            name.startsWith("AUXILIARY")
    }

    // 16.7 的 cielo 竖排栏资源，仅作兜底：resolveVerticalRailResId 是 legacy 优先，
    // 只有 legacy 资源不存在（更老/未来版本）才回退到这两个 cielo 资源。
    // 注意：覆写成 cielo 会让 content 不让位被遮挡（实证），别反过来 cielo 优先。
    private var resLayoutLeftCieloResourceId: Int = 0
    private var resLayoutRightCieloResourceId: Int = 0

    // 竖屏车机：操作栏放底部。AA 自带 portrait 布局（sys_ui_layout_portrait /
    // sys_ui_layout_short_portrait）天然把 facet bar slot 放在底边满宽矮横条、
    // content 容器 Bottom_toTopOf 黑底栏 → content 向上让位、不被遮挡（实证 res/j5H.xml）。
    // 与竖排栏同样 legacy 优先（cielo portrait 仅作 legacy 不存在时的兜底；沿用 16.7
    // 已证根因原则：cielo content 不让位）。portrait 布局无 lhd/rhd 之分（单资源）。
    private var resLayoutPortraitResourceId: Int = 0
    private var resLayoutShortPortraitResourceId: Int = 0
    private var resLayoutPortraitCieloResourceId: Int = 0
    private var resLayoutShortPortraitCieloResourceId: Int = 0

    // hookLayout 决策出的"本次是否底栏模式"（竖屏 portrait=true / 横屏竖排栏=false）。
    // hookFacetBar 据此选横向(底栏)/竖向(左栏)排布。默认 false=维持现状竖排栏，
    // 万一 facet bar 先于任何 LayoutInfo 构造 inflate 也不会 regression。
    // 已评估的弱一致性取舍：写在 LayoutInfo 构造 hookBefore、读在 LayoutInflater.inflate
    // hookAfter，跨帧共享单例可变状态。@Volatile 只保证可见性，不保证 inflate 读到的是
    // "本轮布局那次"写入——横竖屏切换瞬间极端交错可能让 facet bar 方向错一帧，但下次
    // inflate 即自愈、全程在 try/catch 内不崩、车机横竖切换低频，故接受不另加锁/配对。
    @Volatile private var bottomBarMode = false
    private var mainRailRoot: java.lang.ref.WeakReference<View>? = null
    private var projectionCtxClass: String? = null
    @Volatile private var panelVisible = false
    private var railSpacerRef: java.lang.ref.WeakReference<View>? = null
    private var railViewRef: java.lang.ref.WeakReference<View>? = null
    private var origRailWidthPx = 0
    @Volatile private var carUiEntry: Any? = null

    // 16.1 旧竖排栏 inflate gh_coolwalk_vertical_facet_bar；16.7 cielo 竖排栏运行时
    // inflate 横版 gh_coolwalk_facet_bar(LHD)/gh_coolwalk_facet_bar_rhd(RHD)。三者任一
    // 被 inflate 都注入自定义 facet bar；旧版只命中 vertical 那个，自然兼容。
    private val resLayoutFacetBarIds = LinkedHashSet<Int>()
    private var resIdStatusBarId: Int = 0
    private var resIdAssistantIconContainerId: Int = 0
    private var resIdAssistantIconId: Int = 0
    private var resIdLauncherAndDashboardIconContainerId: Int = 0
    private var resIdLauncherAndDashboardIconId: Int = 0

    override fun isSupportProcess(processName: String): Boolean {
        return processProjection == processName
    }

    override fun loadDexClass(bridge: DexKitBridge, lpparam: XC_LoadPackage.LoadPackageParam) {
        val classes = bridge.findClass {
            searchPackages = listOf("")
            matcher {
                usingStrings {
                    add(
                        "LayoutInfo{layoutResourceId=",
                        StringMatchType.StartsWith,
                        false
                    )
                }
            }
        }
        if (classes.isEmpty() || classes.size > 1) {
            // dexkit 字符串特征命中异常：只记录，不抛——抛出会中断 AndroidAuoHook 的
            // hooks.forEach{loadDexClass}，连带 hook() 全不执行（竖排栏/自动打开全失效）。
            log(tagName, "AaUiHook: not found LayoutInfo class：${classes.size}")
            return
        }
        // 构造器签名解析失败也只记录不抛，理由同上；后续 hookLayout 会因 ctor==null 自动跳过。
        layoutInfoConstructor = runCatching {
            resolveLayoutInfoConstructor(classes[0].name)
        }.onFailure { e ->
            log(tagName, "AaUiHook: resolveLayoutInfoConstructor failed for ${classes[0].name}", e)
        }.getOrNull()

        try{
            startMethod = loadClass("com.google.android.projection.gearhead.service.CarSystemUiControllerService").staticMethod("a", null, argTypes(Intent::class.java))
        } catch (e: Throwable){
            log(tagName,  "AaUiHook: not found CarSystemUiControllerService.a static method", e)
        }

        // GH.ProjectionContext (Lnsk): AA 18.2 projeksiyon bağlamı. static a() -> instance,
        // i(Intent) -> AADisplay gibi CarActivityService'leri başlatır (uygulama listesi yolu).
        try {
            val pc = bridge.findClass {
                searchPackages = listOf("")
                matcher {
                    usingStrings {
                        add("GH.ProjectionContext", StringMatchType.Equals, false)
                    }
                }
            }
            projectionCtxClass = pc.firstOrNull()?.name
            log(tagName, "AaUiHook: projectionCtxClass=$projectionCtxClass (${pc.size})")
        } catch (t: Throwable) {
            log(tagName, "AaUiHook: projectionCtxClass lookup failed", t)
        }

        resLayoutFacetBarIds.clear()
        for (fbn in arrayOf("gh_coolwalk_vertical_facet_bar", "gh_coolwalk_facet_bar", "gh_coolwalk_facet_bar_rhd")) {
            val fbid = InitFields.appContext.resources.getIdentifier(fbn, "layout", InitFields.appContext.packageName)
            if (fbid != 0) resLayoutFacetBarIds.add(fbid) else log(tagName, "AaUiHook: facet bar layout '$fbn' not found, skip")
        }
        log(tagName, "AaUiHook: facet bar layout ids resolved=$resLayoutFacetBarIds")
        resIdStatusBarId = getIdByName("status_bar")//android.support.p001v4.app.FragmentContainerView
        resIdAssistantIconContainerId = getIdByName("assistant_icon_container")//com.google.android.apps.auto.components.coolwalk.focusring.FocusInterceptor
        resIdAssistantIconId = getIdByName("assistant_icon")//com.google.android.apps.auto.components.coolwalk.button.CoolwalkButton
        resIdLauncherAndDashboardIconContainerId = getIdByName("launcher_and_dashboard_icon_container")//com.google.android.apps.auto.components.coolwalk.focusring.FocusInterceptor
        resIdLauncherAndDashboardIconId = getIdByName("launcher_and_dashboard_icon")//com.google.android.apps.auto.components.coolwalk.button.CoolwalkButton

        resLayoutLeftResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_layout_canonical_vertical_rail_lhd", "layout", InitFields.appContext.packageName)
        resLayoutRightResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_layout_canonical_vertical_rail_rhd", "layout", InitFields.appContext.packageName)

        // AA 16.7+ cielo 竖排栏资源（旧版本 getIdentifier 返回 0，自然回退到旧资源）
        resLayoutLeftCieloResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_cielo_layout_canonical_vertical_rail_lhd", "layout", InitFields.appContext.packageName)
        resLayoutRightCieloResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_cielo_layout_canonical_vertical_rail_rhd", "layout", InitFields.appContext.packageName)

        // 竖屏底栏：AA 自带 portrait 布局（legacy 优先，cielo 兜底；无 lhd/rhd）
        resLayoutPortraitResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_layout_portrait", "layout", InitFields.appContext.packageName)
        resLayoutShortPortraitResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_layout_short_portrait", "layout", InitFields.appContext.packageName)
        resLayoutPortraitCieloResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_cielo_layout_portrait", "layout", InitFields.appContext.packageName)
        resLayoutShortPortraitCieloResourceId = InitFields.appContext.resources.getIdentifier("sys_ui_cielo_layout_short_portrait", "layout", InitFields.appContext.packageName)
        log(tagName, "AaUiHook: portrait res legacy(std=$resLayoutPortraitResourceId,short=$resLayoutShortPortraitResourceId) cielo(std=$resLayoutPortraitCieloResourceId,short=$resLayoutShortPortraitCieloResourceId)")

        assert(resLayoutFacetBarIds.isNotEmpty()) { "no facet bar layout id resolved" }
        assert(resIdStatusBarId != 0) { "resIdStatusBarId not fund" }
        assert(resIdAssistantIconContainerId != 0) { "resIdAssistantIconContainerId not fund" }
        assert(resIdAssistantIconId != 0) { "resIdAssistantIconId not fund" }
        assert(resIdLauncherAndDashboardIconContainerId != 0) { "resIdLauncherAndDashboardIconContainerId not fund" }
        assert(resIdLauncherAndDashboardIconId != 0) { "resIdLauncherAndDashboardIconId not fund" }

        // 至少要有一套竖排栏资源可用（cielo 新版 或 legacy 旧版），全 0 才是真异常
        assert(resLayoutLeftResourceId != 0 || resLayoutLeftCieloResourceId != 0) { "vertical rail (lhd) resource not fund" }
        assert(resLayoutRightResourceId != 0 || resLayoutRightCieloResourceId != 0) { "vertical rail (rhd) resource not fund" }
        log(tagName, "AaUiHook: rail res legacy(l=$resLayoutLeftResourceId,r=$resLayoutRightResourceId) cielo(l=$resLayoutLeftCieloResourceId,r=$resLayoutRightCieloResourceId)")


    }

    override fun hook(config: SharedPreferences, lpparam: XC_LoadPackage.LoadPackageParam) {
        log(tagName,  "AaUiHook: ~~~~~~~~~~~~~~~~~~~~~~~~~~~")
        hookBaseClick()
        hookLayout()
        hookFacetBar(config)
        hookRadius(config)
        overlayConfig = config
        hookAutoStart(config)
        hookCarUiEntry()
    }

    private fun printBundle(extras: Bundle, index: Int): String{
        val keys = extras.keySet()
        return keys.joinToString { it } + " \r\n " + keys.mapNotNull { key ->
            val value = extras.get(key)
            if (value == null) "$key -> null"
            if (value is Bundle) {
                "$key -> Type:Bundle, ${printBundle(value, index + 1)}"
            } else {
                "$key -> ${value.toString()}, Type:${value!!::class.java.name}"
            }
        }.joinToString(separator = "\r\n", prefix = "    ".repeat(index)) { it }
    }

    // 竖排栏资源解析：legacy 优先（与升级前 16.1 一致），cielo 仅作兜底。
    private fun resolveVerticalRailResId(isRightHandDrive: Boolean): Int {
        // 升级前(16.1)正常：覆写成旧 legacy 竖排栏布局，其 content 自动让位 + 窄黑 rail
        // (旧 coolwalk 行为)。16.7 该 legacy 资源仍保留，继续用它即与升级前一致。
        // cielo 布局 content 不让位(实证 contentInset_left begin=0 → 遮挡)，只当 legacy
        // 资源不存在(更老/未来版本)才回退 cielo。—— legacy 优先，纠正 R2 的 cielo 优先。
        val legacy = if (isRightHandDrive) resLayoutRightResourceId else resLayoutLeftResourceId
        val cielo = if (isRightHandDrive) resLayoutRightCieloResourceId else resLayoutLeftCieloResourceId
        val use = if (legacy != 0) legacy else cielo
        log(tagName, "AaUiHook: vertical rail resId -> ${if (use == legacy && legacy != 0) "legacy" else "cielo"}=$use (rhd=$isRightHandDrive, legacy=$legacy cielo=$cielo)")
        return use
    }

    // 竖屏底栏资源解析：**必须用 single-pane 的 short_portrait**。
    // sys_ui_layout_portrait 是双拼(content 容器内 50% guideline：上半地图 widget +
    // 下半 app)，会让镜像内容只占下半屏、上半被 AA 默认 Google Maps 占（实机已证）；
    // sys_ui_layout_short_portrait 无 50% 分屏，content 区直接 Bottom_toTopOf 底栏 →
    // 镜像内容全屏。优先级：legacy-short > cielo-short > legacy-std > cielo-std
    // （legacy 优先沿用 16.7 已证根因：cielo content 不让位；std 双拼仅极端兜底）。
    // 返回 0 表示无可用资源 → 调用方回退竖排栏（无 regression）。
    private fun resolvePortraitResId(): Int {
        val candidates = linkedMapOf(
            "legacy-short" to resLayoutShortPortraitResourceId,
            "cielo-short" to resLayoutShortPortraitCieloResourceId,
            "legacy-std" to resLayoutPortraitResourceId,
            "cielo-std" to resLayoutPortraitCieloResourceId,
        )
        val pick = candidates.entries.firstOrNull { it.value != 0 }
        log(tagName, "AaUiHook: portrait resId -> ${pick?.key ?: "none"}=${pick?.value ?: 0} (candidates=$candidates)")
        return pick?.value ?: 0
    }

    // 按 Enum.name() 在该枚举类里反查目标常量（AA 16.7 layoutType 是混淆枚举，
    // 类名不稳但常量名 STANDARD_VERTICAL_RAIL[_RTL] 跨版本稳定）。
    private fun findEnumConstantByName(enumClass: Class<*>, targetName: String): Any? {
        return runCatching {
            enumClass.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == targetName }
        }.getOrNull()
    }

    // 一次性诊断打点：hookBefore 每帧都会调用，不能每次都 log（会刷屏），
    // 但首次命中各分支时各打一条，便于实机 grep 确认改写真的发生。
    @Volatile private var loggedIntDecision = false
    @Volatile private var loggedEnumDecision = false
    @Volatile private var loggedSkipDecision = false
    @Volatile private var loggedPortraitDecision = false

    private fun hookLayout() {
        val ctor = layoutInfoConstructor
        if (ctor == null) {
            log(tagName, "AaUiHook: layoutInfoConstructor unresolved, skip hookLayout")
            return
        }
        ctor.hookAfter { param -> log(tagName, param.thisObject.toString()) }
        ctor.hookBefore { param ->
            try {
                if (param.args.size < 5) return@hookBefore
                val layoutTypeArg = param.args[3]

                when (layoutTypeArg) {
                    // 16.1 及更早：layoutType 是 int，3=左舵竖排栏 4=右舵竖排栏，8/9/10=cluster/auxiliary 跳过
                    is Int -> {
                        when (layoutTypeArg) {
                            8, 9, 10 -> return@hookBefore
                        }
                        val isRightHandDrive = param.args[4] as Boolean
                        bottomBarMode = false // int 路径=旧 AA(≤16.1)，竖排栏；竖屏底栏只走 16.7 enum 路径
                        param.args[0] = resolveVerticalRailResId(isRightHandDrive)
                        param.args[3] = if (isRightHandDrive) 4 else 3 // layoutType left:3 right:4
                        if (param.args.size > 5 && param.args[5] is Boolean) {
                            param.args[5] = true // hasVerticalRail
                        }
                        if (!loggedIntDecision) {
                            loggedIntDecision = true
                            log(tagName, "AaUiHook: layout rewrite(int) -> verticalRail rhd=$isRightHandDrive resId=${param.args[0]}")
                        }
                    }
                    // 16.7 cielo：layoutType 是混淆枚举，按 Enum.name() 换成 STANDARD_VERTICAL_RAIL[_RTL]。
                    // 之前误用 name.startsWith("STANDARD") 把 PORTRAIT_STANDARD(=ordinal 10) 这种
                    // 内容屏排除掉了，导致竖屏 DHU 拿不到竖排栏 —— 改为按 keep 名单反向判断。
                    is Enum<*> -> {
                        val name = layoutTypeArg.name
                        if (shouldKeepLayoutTypeByName(name)) {
                            if (!loggedSkipDecision) {
                                loggedSkipDecision = true
                                log(tagName, "AaUiHook: layout keep(enum) name=$name (cluster/auxiliary/unknown)")
                            }
                            return@hookBefore
                        }
                        // 竖屏车机：AA 自己判定为 PORTRAIT*（实测竖屏车机传 PORTRAIT_STANDARD，
                        // ordinal 10）。不改写成竖排栏，而是 enum+resId 一起改成 single-pane
                        // 的 PORTRAIT_SHORT + sys_ui_layout_short_portrait（content 向上让位 +
                        // 底部黑横条、镜像内容全屏）。**必须 enum 也改**：复刻竖排栏"enum 与
                        // resId 一起改"的成例——否则 AA 仍按双拼 PORTRAIT_STANDARD 分配出
                        // 第二个内容面塞默认 Google Maps（实机已证：只改 resId 时上半是 Maps）。
                        // portrait 资源不可用（更老 AA）才落到下面竖排栏逻辑（无 regression）。
                        // 横屏 AA 传 WIDESCREEN/CANONICAL 等，不进此分支 → 自动维持现状左竖
                        // 排栏（满足"横屏后期=左侧"）。
                        if (name.startsWith("PORTRAIT")) {
                            val portraitResId = resolvePortraitResId()
                            if (portraitResId != 0) {
                                param.args[0] = portraitResId
                                val shortEnum = findEnumConstantByName(layoutTypeArg.javaClass, ENUM_PORTRAIT_SHORT)
                                if (shortEnum != null) param.args[3] = shortEnum
                                bottomBarMode = true
                                if (!loggedPortraitDecision) {
                                    loggedPortraitDecision = true
                                    log(tagName, "AaUiHook: layout portrait(enum) $name -> ${if (shortEnum != null) ENUM_PORTRAIT_SHORT else "$name(keep,enum miss)"}, resId=$portraitResId (bottom bar, single-pane)")
                                }
                                return@hookBefore
                            }
                            log(tagName, "AaUiHook: portrait resId unavailable for $name, fallback to vertical rail")
                        }
                        val isRightHandDrive = param.args[4] as Boolean
                        val targetEnumName = if (isRightHandDrive) ENUM_VERTICAL_RAIL_RHD else ENUM_VERTICAL_RAIL_LHD
                        val targetEnum = findEnumConstantByName(layoutTypeArg.javaClass, targetEnumName)
                        if (targetEnum == null) {
                            log(tagName, "AaUiHook: enum $targetEnumName not found in ${layoutTypeArg.javaClass.name}, keep original (was $name)")
                            return@hookBefore
                        }
                        bottomBarMode = false // 横屏内容屏：竖排栏，facet bar 竖向排布
                        param.args[0] = resolveVerticalRailResId(isRightHandDrive)
                        param.args[3] = targetEnum
                        if (param.args.size > 5 && param.args[5] is Boolean) {
                            param.args[5] = true // hasVerticalRail
                        }
                        if (!loggedEnumDecision) {
                            loggedEnumDecision = true
                            log(tagName, "AaUiHook: layout rewrite(enum) $name -> $targetEnumName rhd=$isRightHandDrive resId=${param.args[0]}")
                        }
                    }
                    else -> {
                        log(tagName, "AaUiHook: unexpected layoutType arg type=${layoutTypeArg?.javaClass?.name}, skip")
                        return@hookBefore
                    }
                }
            } catch (e: Throwable) {
                log(tagName, "AaUiHook: hookLayout error", e)
            }
        }
    }

    private fun resolveLayoutInfoConstructor(className: String): Constructor<*> {
        // New AA versions frequently change obfuscated ctor tails; keep only stable prefix checks.
        log(tagName, "AaUiHook: resolveLayoutInfoConstructor for $className")

        // strict A — AA 16.7 cielo：(int,int,int, <layoutType enum 非基本类型>, bool, bool,
        //            <carDisplayUiInfo 非基本类型>, bool, bool, bool) 共 10 参
        val strictMatch167 = runCatching {
            findConstructor(className) {
                parameterCount == 10
                    && parameterTypes[0] == Int::class.javaPrimitiveType
                    && parameterTypes[1] == Int::class.javaPrimitiveType
                    && parameterTypes[2] == Int::class.javaPrimitiveType
                    && !parameterTypes[3].isPrimitive            // layoutType: enum
                    && parameterTypes[4] == Boolean::class.javaPrimitiveType
                    && parameterTypes[5] == Boolean::class.javaPrimitiveType
                    && !parameterTypes[6].isPrimitive            // carDisplayUiInfo
                    && parameterTypes[7] == Boolean::class.javaPrimitiveType
                    && parameterTypes[8] == Boolean::class.javaPrimitiveType
                    && parameterTypes[9] == Boolean::class.javaPrimitiveType
            }
        }.getOrNull()
        if (strictMatch167 != null) {
            log(tagName, "AaUiHook: strict 16.7 ctor selected, paramCount=10")
            return strictMatch167
        }

        // strict B — AA 16.1 及更早：(int,int,int,int, bool, bool, ?, bool) 共 8 参
        val strictMatch161 = runCatching {
            findConstructor(className) {
                parameterCount == 8
                    && parameterTypes[0] == Int::class.javaPrimitiveType
                    && parameterTypes[1] == Int::class.javaPrimitiveType
                    && parameterTypes[2] == Int::class.javaPrimitiveType
                    && parameterTypes[3] == Int::class.javaPrimitiveType
                    && parameterTypes[4] == Boolean::class.javaPrimitiveType
                    && parameterTypes[5] == Boolean::class.javaPrimitiveType
                    && parameterTypes[7] == Boolean::class.javaPrimitiveType
            }
        }.getOrNull()
        if (strictMatch161 != null) {
            log(tagName, "AaUiHook: strict 16.1 ctor selected, paramCount=8")
            return strictMatch161
        }

        // fallback — 仅锁定最稳定的前缀 (int,int,int, layoutType, isRightHandDrive:bool)，
        // 不再要求 layoutType 是 int（16.7 已变 enum），挑参数最多的那个有参构造器。
        val clazz = loadClass(className)
        val fallback = clazz.declaredConstructors
            .filter { ctor ->
                val p = ctor.parameterTypes
                p.size >= 5
                    && p[0] == Int::class.javaPrimitiveType
                    && p[1] == Int::class.javaPrimitiveType
                    && p[2] == Int::class.javaPrimitiveType
                    && p[4] == Boolean::class.javaPrimitiveType
            }
            .maxByOrNull { it.parameterCount }
            ?: throw NoSuchMethodException("AaUiHook: not found compatible LayoutInfo constructor for $className")

        fallback.isAccessible = true
        log(tagName, "AaUiHook: fallback constructor selected, paramCount=${fallback.parameterCount}, arg3=${fallback.parameterTypes[3].name}")
        return fallback
    }

    private fun hookFacetBar(config: SharedPreferences) {
        // VoiceAssistShell 为空 = 用 AA 默认助手；非空 = 操作栏助手图标点击改跑用户 root shell
        val enableDefVoiceAssist = AADisplayConfig.VoiceAssistShell.get(config).isNullOrBlank()
        val closeLauncherDashboard = AADisplayConfig.CloseLauncherDashboard.get(config)
        val autoOpen = AADisplayConfig.AutoOpen.get(config)
        findMethod(LayoutInflater::class.java) {
            name == "inflate"
            && parameterCount == 3
            && parameterTypes[0] == Int::class.javaPrimitiveType // resource
            && parameterTypes[1] == ViewGroup::class.java // root
            && parameterTypes[2] == Boolean::class.javaPrimitiveType // attachToRoot
        }.hookAfter { param ->
            val inflateId = param.args[0] as Int
            // Auto-Hide Panel: ana AA layout'unda rail_spacer (Space) + rail (View) şeridini
            // sıfırla -> içerik solda tam ekran (siyah şerit kalmaz). Panel ayrı pencerede
            // üstte acilir; gizliyken alpha 0.
            if (inflateId == resLayoutLeftResourceId || inflateId == resLayoutRightResourceId ||
                inflateId == resLayoutLeftCieloResourceId || inflateId == resLayoutRightCieloResourceId) {
                // Sadece kaydet: sıfırlamayı facet bar inflate olduktan SONRA yap (inflate anında
                // rail'i 0 yapınca AA facet bar'ı hiç inflate etmiyor -> panel kayboluyordu).
                mainRailRoot = java.lang.ref.WeakReference(param.result as View)
                log(tagName, "AaUiHook: main rail layout recorded (layout=$inflateId)")
                // Her inflate'te (AA layout'u yeniden kurdukça) spacer'i tekrar 0'a çek.
                // post: inflate döndükten sonra -> AA facet bar inflate'i engellenmez.
                try {
                    val r = param.result as View
                    installRailZeroer(r)
                    try { installOverlayPanel(r.context) } catch (t: Throwable) { log(tagName, "overlayPanel err", t) }
                    val h = android.os.Handler(android.os.Looper.getMainLooper())
                    h.postDelayed({ try { installRailZeroer(r, logIt = false) } catch (t: Throwable) {} }, 600)
                    h.postDelayed({ try { installRailZeroer(r, logIt = false) } catch (t: Throwable) {} }, 1500)
                    h.postDelayed({ try { installRailZeroer(r, logIt = false) } catch (t: Throwable) {} }, 3000)
                } catch (t: Throwable) { log(tagName, "rainZero install err", t) }
                return@hookAfter
            }
            if (inflateId !in resLayoutFacetBarIds) {
                return@hookAfter
            }
            log(tagName, "AaUiHook: facet bar inflate hit id=${param.args[0]}, injecting aa_facet_bar")
            try {
            val resultViewGroup = param.result as ViewGroup? ?: return@hookAfter //androidx.constraintlayout.widget.ConstraintLayout
            val ctx = (param.thisObject as LayoutInflater).context
            val ctx2 = CommonContextWrapper.createAppCompatContext(ctx)
            val layoutInflater = LayoutInflater.from(ctx2)
            val resultViewGroupParent = (resultViewGroup.parent as ViewGroup?)?.apply {
                removeView(resultViewGroup)
            }
            if(closeLauncherDashboard){
                resultViewGroup.findViewById<View>(resIdLauncherAndDashboardIconId)?.apply {
                    setOnClickFinallyListener {
                        performLongClick()
                    }
                }
            }
            val aaFacetBar = layoutInflater.inflate(R.layout.aa_facet_bar, resultViewGroupParent, false) as ConstraintLayout
            // 不强设 aaFacetBar 宽度：让它 match_parent 填满 AA legacy facet slot（窄黑 rail），
            // 图标按 ConstraintSet 在窄 slot 内正常排布（与升级前 16.1 一致）。R4 曾用主屏
            // 密度算的 px 强设宽度，与投屏 display 密度不符，把图标布局撑坏，已移除。
            if(autoOpen){
                aaFacetBar.post {
                    runMain {
                        delay(1000)
                        startAaDisplay()
                    }
                }
            }
            val createBtn: (resId: Int, block: View.() -> Unit) -> Int = { resId, block ->
                val btn = ImageView(ctx).apply {
                    id = View.generateViewId()
                    layoutParams = ConstraintLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    // 统一缩放：所有图标在各自 44dp 盒内 FIT_CENTER，视觉尺寸一致。
                    // 不硬设 px（遵守 16.7 教训：投屏 display 密度≠主屏）；图标统一用
                    // 标准 Material Icons（24dp 网格、字重一致），盒同 + glyph 同 → 看齐。
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageResource(resId)
                }
                block(btn)
                aaFacetBar.addView(btn)
                btn.id
            }
            val topIds = arrayListOf(
                resIdStatusBarId,
                resIdLauncherAndDashboardIconContainerId,
                resIdAssistantIconContainerId
            )
            val bottomIds = arrayListOf(
                createBtn(R.drawable.ic_sysbar_home){
                    val intentClick = Intent().apply {
                        action = AABroadcastConst.ACTION_SCREEN_CONTROL
                        putExtra(AABroadcastConst.EXTRA_ACTION, KeyEvent.KEYCODE_HOME)
                    }
                    setOnClickListener {
                        ctx.sendBroadcast(intentClick)
                    }
                    setPadding(0, 5, 0, 5)
                },
                createBtn(R.drawable.ic_sysbar_recent){
                    val intentClick = Intent().apply {
                        action = AABroadcastConst.ACTION_SCREEN_CONTROL
                        putExtra(AABroadcastConst.EXTRA_ACTION, KeyEvent.KEYCODE_APP_SWITCH)
                    }
                    setOnClickListener {
                        ctx.sendBroadcast(intentClick)
                    }
                    setPadding(0, 5, 0, 5)
                },
                createBtn(R.drawable.ic_sysbar_back){
                    val intentClick = Intent().apply {
                        action = AABroadcastConst.ACTION_SCREEN_CONTROL
                        putExtra(AABroadcastConst.EXTRA_ACTION, KeyEvent.KEYCODE_BACK)
                    }
                    setOnClickListener {
                        ctx.sendBroadcast(intentClick)
                    }
                    setPadding(0, 5, 0, 5)
                },
            )
            val movedTopIds = ArrayList<Int>()
            topIds.forEach { vId ->
                val view = resultViewGroup.findViewById<View>(vId) ?: run {
                    log(tagName, "AaUiHook: container id=$vId not in this facet bar variant, skip")
                    return@forEach
                }
                (view.parent as ViewGroup?)?.apply {
                    removeView(view)
                }
                aaFacetBar.addView(view)
                // 重新启用操作栏语音助手软图标：VoiceAssistShell 已设 → 点击改发
                // KEYCODE_SEARCH（→ AaMainFragment.startVoiceAssist 跑用户自定义 root
                // shell）；未设 → 不覆盖，保留 AA 默认 Google 助手行为。
                if (vId == resIdAssistantIconContainerId && !enableDefVoiceAssist) {
                    view.findViewById<View>(resIdAssistantIconId)?.setOnClickFinallyListener {
                        ctx.sendBroadcast(Intent().apply {
                            action = AABroadcastConst.ACTION_SCREEN_CONTROL
                            putExtra(AABroadcastConst.EXTRA_ACTION, KeyEvent.KEYCODE_SEARCH)
                        })
                    }
                }
                movedTopIds.add(vId)
            }
//            val statusBarOverlayId = View(ctx).run {
//                id = View.generateViewId()
//                layoutParams = ConstraintLayout.LayoutParams(0, 0)
//                val intentClick = Intent().apply {
//                    action = AABroadcastConst.ACTION_SCREEN_CONTROL
//                    putExtra(AABroadcastConst.EXTRA_ACTION, KeyEvent.KEYCODE_POWER)
//                }
//                setOnClickListener {
//                    ctx.sendBroadcast(intentClick)
//                }
//                val statusBar = aaFacetBar.findViewById<ViewGroup>(resIdStatusBarId)
//                setOnLongClickListener {
//                    if(statusBar.childCount > 0){
//                        statusBar.getChildAt(0).performClick()
//                    }
//                    true
//                }
//                aaFacetBar.addView(this)
//                id
//            }
            val set = ConstraintSet()
            set.clone(aaFacetBar)
            // 间距按**投屏 ctx 密度**算 px（非 appContext，不违反 16.7 教训）。竖屏底栏
            // 分三档（用户调校结果）：左 3 图标间距 gapLeft；右侧 AA 控件间距 gapRight
            // （AA 控件自带内边距、显疏，故小于左）；两侧贴边 edgePx（= 原间距的一半）。
            val density = ctx.resources.displayMetrics.density
            val gapLeft = (40 * density).toInt()    // 左 home/recent/back 之间（用户认可）
            val gapRight = (20 * density).toInt()   // 右 status/launcher/assistant 之间（用户嫌太远→收紧）
            val edgePx = (20 * density).toInt()     // 最左/最右图标距屏幕边（原 40 ÷2）
            if (bottomBarMode) {
                // 竖屏底栏：横向行排布。最左=主页，最右=通知/时间：
                // bottomIds(home/recent/back) 锚**左端**、向右生长（index0 贴 parent START）；
                // movedTopIds(status/launcher) 锚**右端**、向左生长（index0 贴 parent END）；
                // TOP+BOTTOM 拉 parent 垂直居中。
                bottomIds.forEachIndexed { index, vId ->
                    set.connect(vId, ConstraintSet.START, if(index == 0) ConstraintSet.PARENT_ID else bottomIds[index-1], if(index == 0) ConstraintSet.START else ConstraintSet.END, if(index == 0) edgePx else gapLeft)
                    set.connect(vId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, 0)
                    set.connect(vId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, 0)
                }
                movedTopIds.forEachIndexed { index, vId ->
                    set.connect(vId, ConstraintSet.END, if(index == 0) ConstraintSet.PARENT_ID else topIds[index-1], if(index == 0) ConstraintSet.END else ConstraintSet.START, if(index == 0) edgePx else gapRight)
                    set.connect(vId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, 0)
                    set.connect(vId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, 0)
                }
            } else {
                // 横屏左竖排栏（与升级前 16.1 一致）。仅给**底部 3 图标**留白：距底边
                // railGapPx + 三者等距 railGapPx（用户只要调这组）。**顶部 status/launcher
                // 维持原样 margin=0，不动**。此分支与上面竖屏底栏分支物理隔离 → 不影响竖屏。
                // 底边距 == 图标间距（同一 railGapPx），按用户要求加大
                val railGapPx = (16 * density).toInt()
                bottomIds.forEachIndexed { index, vId ->
                    set.connect(vId, ConstraintSet.BOTTOM, if(index == 0) ConstraintSet.PARENT_ID else bottomIds[index-1], if(index == 0) ConstraintSet.BOTTOM else ConstraintSet.TOP, railGapPx)
                    set.connect(vId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, 0)
                    set.connect(vId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
                }
                movedTopIds.forEachIndexed { index, vId ->
                    set.connect(vId, ConstraintSet.TOP, if(index == 0) ConstraintSet.PARENT_ID else topIds[index-1], if(index == 0) ConstraintSet.TOP else ConstraintSet.BOTTOM, 0)
                    set.connect(vId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, 0)
                    set.connect(vId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
                }
            }
//            set.connect(statusBarOverlayId, ConstraintSet.BOTTOM, resIdStatusBarId, ConstraintSet.BOTTOM, 0)
//            set.connect(statusBarOverlayId, ConstraintSet.TOP, resIdStatusBarId, ConstraintSet.TOP, 0)
//            set.connect(statusBarOverlayId, ConstraintSet.END, resIdStatusBarId, ConstraintSet.END, 0)
//            set.connect(statusBarOverlayId, ConstraintSet.START, resIdStatusBarId, ConstraintSet.START, 0)
            set.applyTo(aaFacetBar)
            resultViewGroup.visibility = View.GONE
            aaFacetBar.addView(resultViewGroup)
            param.result = aaFacetBar
            if (AADisplayConfig.AutoHidePanel.get(config) && !bottomBarMode) {
                installAutoHidePanel(aaFacetBar, ctx)
            }
            log(tagName, "AaUiHook: aa_facet_bar injected ok (mode=${if (bottomBarMode) "bottom" else "vertical"}, topIds=${movedTopIds.size})")
            } catch (e: Throwable) {
                log(tagName, "AaUiHook: aa_facet_bar inject failed for id=${param.args[0]}, keep original", e)
            }
        }
    }

    private fun hookBaseClick() {
        try {
            findMethod(View::class.java) {
                name == "setOnLongClickListener"
                && parameterCount == 1
                && parameterTypes[0] == View.OnLongClickListener::class.java
            }.hookBefore(XCallback.PRIORITY_LOWEST) {
                if (it.args[0] is FinallyListener) return@hookBefore
                val view = it.thisObject as View
                if (!view.hasOnLongClickListeners() || (view.getObjectOrNull("mListenerInfo")?.getObjectOrNull("mOnLongClickListener") is FinallyListener).not()) {
                    return@hookBefore
                }
                view.setOnOriLongClickListener(it.args[0] as View.OnLongClickListener)
                it.abortMethod()
            }
        } catch (e: Throwable) {
            log(tagName, "hook View.setOnLongClickListener", e)
        }
        try {
            findMethod(View::class.java) {
                name == "setOnClickListener"
                && parameterCount == 1
                && parameterTypes[0] == View.OnClickListener::class.java
            }.hookBefore(XCallback.PRIORITY_LOWEST) {
                if (it.args[0] is FinallyListener) return@hookBefore
                val view = it.thisObject as View
                if (!view.hasOnClickListeners() || (view.getObjectOrNull("mListenerInfo")?.getObjectOrNull("mOnClickListener") is FinallyListener).not()) {
                    return@hookBefore
                }
                view.setOnOriClickListener(it.args[0] as View.OnClickListener)
                it.abortMethod()
            }
        } catch (e: Throwable) {
            log(tagName, "hook View.setOnClickListener", e)
        }
    }

    // ---------------------------------------------------------------------
    // AA 18.2+: "com.google.android.projection.gearhead.service.CarSystemUiControllerService"
    // sınıfı tamamen kaldırıldı (5 dex'te de yok) -> eski startMethod null kalıyordu.
    // AA 18.2 aynı işi GhostActivity ile yapıyor (AA'nın kendi kodu: jnp ctor):
    //   component = gearhead/com.google.android.apps.auto.client.activity.ghost.GhostActivity
    //   extra "CarActivityServiceComponentName" = ComponentName(pkg, CarActivityService)
    //   extra "DisplayDebugContent" = false
    //   flags = NEW_TASK | MULTIPLE_TASK | EXCLUDE_FROM_RECENTS
    //   ActivityOptions.makeBasic().setLaunchDisplayId(<AA projeksiyon display id>)
    // GhostActivity AA projeksiyon display'i dışında başlatılırsa kendini kapatır,
    // bu yüzden doğru display id şart (18.2 AA: "Finishing GhostActivity cold started ...").
    // ---------------------------------------------------------------------
    private fun startAaDisplay() {
        val svcComponent = ComponentName(BuildConfig.APPLICATION_ID, AaActivityService::class.java.name)
        try {
            val old = startMethod
            if (old != null) {   // AA <= 17: eski yol
                old.invoke(null, Intent().apply {
                    component = svcComponent
                    putExtra("android.intent.extra.PACKAGE_NAME", BuildConfig.APPLICATION_ID)
                })
                return
            }
            val ctx = InitFields.appContext

            // AA 18.2 :projection bağlamı: GH.ProjectionContext.i(Intent) — uygulama listesindeki
            // tıklamanın yaptığı işin aynısını yapar (CarActivityService başlatır).
            val pcName = projectionCtxClass
            if (pcName != null) {
                try {
                    val cls = com.github.kyuubiran.ezxhelper.utils.loadClass(pcName)
                    val inst = cls.getMethod("a").invoke(null)
                    val m = cls.getMethod("i", Intent::class.java)
                    m.invoke(inst, Intent().apply {
                        component = svcComponent
                        putExtra("android.intent.extra.PACKAGE_NAME", BuildConfig.APPLICATION_ID)
                    })
                    log(tagName, "AaUiHook: autoStart via ProjectionContext.i()")
                    return
                } catch (t: Throwable) {
                    log(tagName, "AaUiHook: ProjectionContext start failed", t)
                }
            } else {
                log(tagName, "AaUiHook: projectionCtxClass null")
            }

            // En iyi yol: AA'nın uygulama listesi nesnesi (CarUiEntry.startCarActivity) —
            // manuel tıklamanın birebir aynısı.
            val ui = carUiEntry
            if (ui != null) {
                try {
                    val m = ui.javaClass.getMethod("startCarActivity", Intent::class.java)
                    val launch = Intent().apply {
                        component = svcComponent
                        putExtra("android.intent.extra.PACKAGE_NAME", BuildConfig.APPLICATION_ID)
                        putExtra("ANDROID_AUTO_APP_LAUNCHER_INTENT", true)
                    }
                    m.invoke(ui, launch)
                    log(tagName, "AaUiHook: autoStart via CarUiEntry.startCarActivity")
                    return
                } catch (t: Throwable) {
                    log(tagName, "AaUiHook: carUiEntry start error", t)
                }
            } else {
                log(tagName, "AaUiHook: carUiEntry null, fallback createCar")
            }

            // AA 18.2: uygulama listesine tıklamakla aynı yol -> CarFirstPartyManager.startCarActivity.
            // (GhostActivity sadece boş bir yer tutucu açıyor, servisi AA bağlamıyor.)
            val connected = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                Car.createCar(ctx, object : CarConnectionCallback() {
                    override fun onConnected(car: Car) {
                        connected.set(true)
                        try {
                            val mgr = car.getGmsCarFirstPartyManager()
                            log(tagName, "AaUiHook: autoStart CarFirstPartyManager=$mgr")
                            mgr?.startCarAaDisplay()
                            log(tagName, "AaUiHook: autoStart startCarActivity invoked")
                        } catch (t: Throwable) {
                            log(tagName, "AaUiHook: autoStart CarFirstParty error", t)
                        }
                    }
                    override fun onDisconnected(car: Car) {}
                }, handler)
                log(tagName, "AaUiHook: autoStart createCar returned, waiting callback")
                // 2.5 sn içinde onConnected gelmezse sessizce takılma -> ghost yedeği
                handler.postDelayed({
                    if (!connected.get()) {
                        log(tagName, "AaUiHook: autoStart createCar callback timeout -> ghost fallback")
                        try { startGhostAaDisplay(ctx, svcComponent) } catch (t: Throwable) {
                            log(tagName, "AaUiHook: ghost fallback error", t)
                        }
                    }
                }, 8000)
                return
            } catch (t: Throwable) {
                log(tagName, "AaUiHook: autoStart Car.createCar failed, fallback ghost", t)
            }

            startGhostAaDisplay(ctx, svcComponent)
        } catch (e: Throwable) {
            log(tagName, "AaUiHook: ghost start failed", e)
        }
    }

    private fun startGhostAaDisplay(ctx: android.content.Context, svcComponent: ComponentName) {
            val ghost = ComponentName(ctx.packageName, "com.google.android.apps.auto.client.activity.ghost.GhostActivity")
            val intent = Intent().apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                component = ghost
                putExtra("CarActivityServiceComponentName", svcComponent)
                putExtra("DisplayDebugContent", false)
            }
            val dm = ctx.getSystemService(DisplayManager::class.java)
            log(tagName, "AaUiHook: displays=" + dm?.displays?.map { "${it.displayId}:${it.name}" })
            val displayId = findProjectionDisplayId(dm)
            val options = if (displayId != null) ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle() else null
            if (options != null) ctx.startActivity(intent, options) else ctx.startActivity(intent)
            log(tagName, "AaUiHook: ghost start invoked displayId=$displayId")
    }

    // AA projeksiyon display'ini bul: default display ve kendi sanal ekranımız ("AADisplay-*") hariç,
    // adı AA'ya benzeyen ilk ekran (check: logcat'te displays= satırına bakılır).
    private fun findProjectionDisplayId(dm: DisplayManager?): Int? {
        val displays = dm?.displays ?: return null
        val candidates = displays.filter { d ->
            d.displayId != Display.DEFAULT_DISPLAY && !(d.name ?: "").startsWith("AADisplay-")
        }
        val preferred = candidates.firstOrNull { d ->
            val n = d.name ?: ""
            n.contains("Android Auto", true) || n.contains("CarVirtual", true) || n.contains("Projection", true)
        }
        return (preferred ?: candidates.firstOrNull())?.displayId
    }

    // ---------------------------------------------------------------------
    // Auto-hiding edge-swipe panel:
    // Soldaki kontrol barı normalde ekran dışına kaydırılmış (görünmez); ekranın
    // sol kenarından içeri çekince 10 sn görünür, sonra yine gizlenir.
    // ---------------------------------------------------------------------
    private fun installAutoHidePanel(bar: View, ctx: android.content.Context) {
        try {
            val density = ctx.resources.displayMetrics.density
            val edgePx = (28 * density).toInt()
            val hideDelayMs = 6_000L

            bar.post {
                try {
                    // Panel ANA PENCERESİNİN genişliğine sığdır: bar 227px ölçülüyordu ama
                    // pencere daha dar (facet bar penceresi ~114px) -> sağ yarısı kesiliyordu
                    // ("yarıda kalıyor" görünümü). bar genişliğini pencere genişliğine çek.
                    val rootW = (bar.rootView as? View)?.width ?: 0
                    val winW = if (rootW > 0) rootW else bar.width
                    if (winW > 0 && bar.layoutParams.width != winW) {
                        bar.layoutParams.width = winW
                        bar.requestLayout()
                    }
                    val w = winW
                    // Görünür alan ray genişliği (114) -> bar 227 genişliğin ortası (113) kırpma
                    // sınırında kalıyor, ikonlar yarısı kesiliyordu. Paneli görünür alanın ortasına
                    // taşımak için sağa (w - railW)/2 kadar kaydır.
                    val dimId3 = ctx.resources.getIdentifier("coolwalk_vertical_rail_width", "dimen", ctx.packageName)
                    val railW = if (dimId3 != 0) ctx.resources.getDimensionPixelSize(dimId3) else 114
                    val shiftPx = ((w - railW) / 2).coerceAtLeast(0)
                    log(tagName, "autoHide: winW=$rootW barW=${bar.width} kullanilan=$w railW=$railW shift=$shiftPx")
                    if (w <= 0) {
                        log(tagName, "autoHide: bar width=0, skip")
                        return@post
                    }
                    bar.translationX = (-w).toFloat()
                    bar.alpha = 0f

                    panelVisible = false
                    applyRailWidth("autoHideInit")

                    var hideRunnable: Runnable? = null

                    // Yüzen buton: 3 sn dokunulmazsa GÖRÜNMEZ (alpha 0) olur; buton yerinde
                    // kalır (tıklanabilir). Panel kapanınca 3 sn sonra gizlenir.
                    var btnView: android.widget.ImageView? = null
                    var btnHideRunnable: Runnable? = null
                    fun cancelBtnHide() { btnHideRunnable?.let { bar.removeCallbacks(it) }; btnHideRunnable = null }
                    fun scheduleBtnHide() {
                        cancelBtnHide()
                        val b = btnView ?: return
                        val r = Runnable {
                            if (!panelVisible) {
                                b.animate().alpha(0f).setDuration(200).start()
                                log(tagName, "floatingBtn: hidden (3s)")
                            }
                        }
                        btnHideRunnable = r
                        bar.postDelayed(r, 3000L)
                    }
                    fun wakeBtn() {
                        val b = btnView ?: return
                        if (b.alpha < 1f) b.animate().alpha(1f).setDuration(150).start()
                        if (!panelVisible) scheduleBtnHide()
                    }

                    fun hide() {
                        panelVisible = false
                        applyRailWidth("hide")
                        bar.animate().translationX((-w).toFloat()).alpha(0f).setDuration(200).start()
                        scheduleBtnHide()
                    }
                    fun scheduleHide() {
                        hideRunnable?.let { bar.removeCallbacks(it) }
                        val r = Runnable { hide() }
                        hideRunnable = r
                        bar.postDelayed(r, hideDelayMs)
                    }
                    fun show() {
                        panelVisible = true
                        applyRailWidth("show")
                        cancelBtnHide()
                        btnView?.alpha = 1f
                        bar.animate().translationX(shiftPx.toFloat()).alpha(1f).setDuration(200).start()
                        scheduleHide()
                    }

                    // Panel içine her dokunuşta süre sıfırla (tıklamayı engellemeden)
                    fun resetOnTouch(v: View) {
                        v.setOnTouchListener { _, _ -> scheduleHide(); false }
                        if (v is ViewGroup) {
                            for (i in 0 until v.childCount) resetOnTouch(v.getChildAt(i))
                        }
                    }
                    resetOnTouch(bar)

                    // Sol kenarda görünmez yakalayıcı şerit
                    val root = bar.rootView as? ViewGroup ?: run {
                        log(tagName, "autoHide: rootView is not ViewGroup, skip")
                        return@post
                    }
                    val strip = View(ctx)
                    strip.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    val lp = android.widget.FrameLayout.LayoutParams(edgePx, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    lp.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                    strip.setOnTouchListener { _, ev ->
                        when (ev.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> { strip.tag = ev.rawX; true }
                            android.view.MotionEvent.ACTION_MOVE -> {
                                val startX = (strip.tag as? Float) ?: return@setOnTouchListener true
                                if (ev.rawX - startX > edgePx / 2f) { show(); true } else true
                            }
                            else -> true
                        }
                    }
                    root.addView(strip, lp)

                    // Ana AA layout'una da geniş (24dp) görünmez çekme şeridi: facet bar
                    // penceresi 3 px olduğunda dokunmak imkânsız kalıyordu.
                    try {
                        val mainRoot = mainRailRoot?.get() as? ViewGroup
                        if (mainRoot != null) {
                            val s2 = View(ctx)
                            s2.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            val sw = (24 * density).toInt()
                            val lp2 = if (mainRoot is androidx.constraintlayout.widget.ConstraintLayout) {
                                androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(sw, android.view.ViewGroup.LayoutParams.MATCH_PARENT).apply {
                                    startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                                    topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                                    bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                                }
                            } else {
                                android.view.ViewGroup.LayoutParams(sw, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                            }
                            s2.setOnTouchListener { _, ev ->
                                when (ev.actionMasked) {
                                    android.view.MotionEvent.ACTION_DOWN -> { s2.tag = ev.rawX; true }
                                    android.view.MotionEvent.ACTION_MOVE -> {
                                        val sx = (s2.tag as? Float) ?: return@setOnTouchListener true
                                        if (ev.rawX - sx > sw / 3f) { show(); true } else true
                                    }
                                    else -> true
                                }
                            }
                            mainRoot.addView(s2, lp2)
                            log(tagName, "autoHide: main swipe strip added (${sw}px)")
                        }
                    } catch (t: Throwable) { log(tagName, "autoHide: main strip error", t) }

                    // YÜZEN YUVARLAK BUTON: bar penceresinin root'una eklenir (bar kaydırılsa da
                    // yerinde kalır). Tıklayınca panel (bar) gelir; 6 sn sonra hide() tekrar kapatır.
                    try {
                        val btnPx = (46 * density).toInt()
                        val rctx = root.context
                        val btn = android.widget.ImageView(rctx).apply {
                            try {
                                val resMod = rctx.createPackageContext(BuildConfig.APPLICATION_ID, 0).resources
                                setImageDrawable(resMod.getDrawable(R.drawable.ic_fullscreen_24, null))
                                setColorFilter(0xFFFFFFFF.toInt())
                            } catch (t: Throwable) {}
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            val pad = (btnPx * 0.25f).toInt()
                            setPadding(pad, pad, pad, pad)
                            background = android.graphics.drawable.GradientDrawable().apply {
                                shape = android.graphics.drawable.GradientDrawable.OVAL
                                setColor(0xCC202020.toInt())
                                setStroke((1.5f * density).toInt(), 0x66FFFFFF)
                            }
                            setOnClickListener {
                                try { wakeBtn(); show() } catch (t: Throwable) {}
                            }
                        }
                        btnView = btn
                        btn.setOnTouchListener { _, _ -> try { wakeBtn() } catch (t: Throwable) {}; false }
                        val blp = android.widget.FrameLayout.LayoutParams(btnPx, btnPx)
                        blp.gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                        root.addView(btn, blp)
                        log(tagName, "floatingBtn: added to facetbar root ($btnPx px)")
                        scheduleBtnHide()   // ilk 3 sn sonra görünmez olur
                    } catch (t: Throwable) {
                        log(tagName, "floatingBtn: add error", t)
                    }

                    log(tagName, "autoHide: installed (w=$w edge=${edgePx}px)")
                } catch (t: Throwable) {
                    log(tagName, "autoHide: install error", t)
                }
            }
        } catch (t: Throwable) {
            log(tagName, "autoHide: setup error", t)
        }
    }

    // Siyah şerit (ana AA layout'undaki rail_spacer + rail View) -> 0.
    // Sadece inflate anında bir kez sıfırlamak yetmiyor: AA sonradan tekrar genişlik
    // verebiliyor. GlobalLayoutListener her layout'ta kontrol edip geri 0'a çekiyor.
    // ---------------------------------------------------------------------
    // AYRİ PENCERE PANELİ (overlay): AA facet bar'ından bağımsız kendi
    // WindowManager penceresinde, AA display'i (CarVirtualDeviceActivityVD)
    // üzerinde. Solda 22dp görünmez tutamaç; içeri çekince 56dp panel açılır,
    // 6 sn sonra kapanır. AA facet bar'ı 3 px'e inse bile panel normal kalır.
    // ---------------------------------------------------------------------
    private var overlayPanelAdded = false
    private var overlayWm: android.view.WindowManager? = null
    private var overlayRoot: View? = null
    private var overlayPanel: View? = null
    private var overlayBtn: View? = null
    private var overlayDisplayId = -1
    private var overlayConfig: SharedPreferences? = null
    private val overlayHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var overlayHideRunnable: Runnable? = null

    private fun installOverlayPanel(ctx: android.content.Context) {
        try {
            val cfg = overlayConfig ?: return
            if (!AADisplayConfig.AutoHidePanel.get(cfg)) return
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return
            val display = dm.displays.firstOrNull { (it.name ?: "").contains("CarVirtual", true) } ?: return
            if (overlayPanelAdded && display.displayId == overlayDisplayId) return

            if (overlayPanelAdded && overlayRoot != null) {
                try { overlayWm?.removeView(overlayRoot) } catch (t: Throwable) {}
                overlayPanelAdded = false
            }

            val dc = ctx.createDisplayContext(display)
            val wc = dc.createWindowContext(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val wm = wc.getSystemService(android.view.WindowManager::class.java) ?: return
            val density = dc.resources.displayMetrics.density
            val btnPx = (46 * density).toInt()
            val panelPx = (56 * density).toInt()
            val btnH = (50 * density).toInt()
            val gap = (8 * density).toInt()

            val modCtx = try { ctx.createPackageContext(BuildConfig.APPLICATION_ID, 0) } catch (t: Throwable) { ctx }
            val res = modCtx.resources

            // Kök: dikey LinearLayout — [yüzen yuvarlak buton] + [panel (gizli)]
            val root = android.widget.LinearLayout(wc).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            }

            // Panel (3 buton: home / recents / back) — başlangıçta GONE
            val panel = android.widget.LinearLayout(wc).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                visibility = View.GONE
                setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 16 * density
                    setColor(0xDD101010.toInt())
                }
            }

            fun addBtn(resId: Int, keyCode: Int) {
                val b = android.widget.ImageButton(wc)
                try { b.setImageDrawable(res.getDrawable(resId, null)); b.setColorFilter(0xFFFFFFFF.toInt()) } catch (t: Throwable) {}
                b.setBackgroundColor(0)
                b.layoutParams = android.widget.LinearLayout.LayoutParams(panelPx, btnH)
                b.setOnClickListener {
                    try {
                        wc.sendBroadcast(Intent(AABroadcastConst.ACTION_SCREEN_CONTROL).putExtra(AABroadcastConst.EXTRA_ACTION, keyCode))
                    } catch (t: Throwable) { log(tagName, "overlayPanel broadcast err", t) }
                    overlayScheduleHide()
                }
                panel.addView(b)
            }
            addBtn(R.drawable.ic_sysbar_home, android.view.KeyEvent.KEYCODE_HOME)
            addBtn(R.drawable.ic_sysbar_recent, android.view.KeyEvent.KEYCODE_APP_SWITCH)
            addBtn(R.drawable.ic_sysbar_back, android.view.KeyEvent.KEYCODE_BACK)

            // Yüzen yuvarlak buton
            val btn = android.widget.ImageView(wc).apply {
                try { setImageDrawable(res.getDrawable(R.drawable.ic_fullscreen_24, null)); setColorFilter(0xFFFFFFFF.toInt()) } catch (t: Throwable) {}
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setPadding((btnPx * 0.25f).toInt(), (btnPx * 0.25f).toInt(), (btnPx * 0.25f).toInt(), (btnPx * 0.25f).toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0xCC202020.toInt())
                    setStroke((1.5f * density).toInt(), 0x66FFFFFF)
                }
            }
            btn.setOnClickListener {
                val vis = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                panel.visibility = vis
                if (vis == View.VISIBLE) overlayScheduleHide() else overlayHideRunnable?.let { overlayHandler.removeCallbacks(it) }
            }
            panel.setOnTouchListener { _, _ -> overlayScheduleHide(); false }

            root.addView(panel, android.widget.LinearLayout.LayoutParams(panelPx + gap, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(btn, android.widget.LinearLayout.LayoutParams(btnPx, btnPx))

            val lp = android.view.WindowManager.LayoutParams().apply {
                type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = android.graphics.PixelFormat.TRANSLUCENT
                flags = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                x = (6 * density).toInt()
            }

            wm.addView(root, lp)
            overlayWm = wm; overlayRoot = root; overlayPanel = panel; overlayBtn = btn
            overlayDisplayId = display.displayId
            overlayPanelAdded = true
            log(tagName, "floatingButton: added displayId=${display.displayId} btn=$btnPx panel=$panelPx")
        } catch (t: Throwable) {
            log(tagName, "floatingButton: add failed", t)
        }
    }

    private fun overlayScheduleHide() {
        overlayHideRunnable?.let { overlayHandler.removeCallbacks(it) }
        val r = Runnable {
            try {
                overlayPanel?.visibility = View.GONE
                log(tagName, "floatingButton: collapsed (6s)")
            } catch (t: Throwable) {}
        }
        overlayHideRunnable = r
        overlayHandler.postDelayed(r, 6000L)
    }

    // Tam ekran: rail_spacer GENİŞLİĞİNE DOKUNMA (facet bar display'i de bu genişlikte:
    // 3 px yapınca panel 3 px kalıyor, 0 yapınca AA "Virtual display width must be positive"
    // crash'i veriyor). Bunun yerine rail view'ı görünmez yap ve stable_content_area
    // içindeki içerik view'larını reflection ile parent-start'a bağla -> içerik rail alanının
    // altına yayılır, panel (aa_facet_bar) normal 114 px genişliğinde kalır.
    private fun installRailZeroer(root: View, logIt: Boolean = true) {
        try {
            val pkg = root.context.packageName
            val res = root.resources
            val spacerId = res.getIdentifier("rail_spacer", "id", pkg)
            val railId = res.getIdentifier("rail", "id", pkg)
            val demandRailId = res.getIdentifier("demand_rail", "id", pkg)
            val scaId = res.getIdentifier("stable_content_area", "id", pkg)
            val sp: View? = if (spacerId != 0) root.findViewById(spacerId) else null
            val rv: View? = if (railId != 0) root.findViewById(railId) else null

            // siyah rail görünümlerini gizle
            try {
                if (railId != 0) root.findViewById<View>(railId)?.let { it.alpha = 0f; it.setBackgroundColor(0) }
                if (demandRailId != 0) root.findViewById<View>(demandRailId)?.let { it.alpha = 0f; it.setBackgroundColor(0) }
            } catch (t: Throwable) { log(tagName, "railHide err", t) }

            // stable_content_area: ConstraintLayout; cast ETME (gearhead'in classloader'ındaki
            // tip bizimkinden farklı) -> findViewByid + reflection
            if (scaId == 0) { if (logIt) log(tagName, "fullscreen: stable_content_area id yok"); return }
            val sca = root.findViewById<View>(scaId) ?: run {
                if (logIt) log(tagName, "fullscreen: stable_content_area bulunamadı"); return
            }
            val vg = sca as? ViewGroup ?: return
            // Rail genişliği: LAYOUT BEKLEME -> dimen kaynağından oku (her zaman hazır).
            // (sp.width layout pass'e kadar 0 oluyordu -> "railW=0, henüz layout yok" logu)
            val dimId = res.getIdentifier("coolwalk_vertical_rail_width", "dimen", pkg)
            var railW = try { if (dimId != 0) res.getDimensionPixelSize(dimId) else 0 } catch (t: Throwable) { 0 }
            if (railW == 0) railW = try { (sp ?: rv)?.width?.takeIf { it > 0 } ?: 114 } catch (t: Throwable) { 114 }
            // rail solda mı sağda mı? (root genişliği henüz 0 ise solda varsay)
            val rootW = root.width
            val railOnLeft = try {
                if (rootW > 0) ((sp ?: rv)?.x ?: 0f) < rootW / 2f else true
            } catch (t: Throwable) { true }

            // Bir sınıfın tüm int alanları (public olmasın — R8 private yapmış olabilir)
            fun allIntFields(cls: Class<*>): List<java.lang.reflect.Field> {
                val out = ArrayList<java.lang.reflect.Field>()
                var c: Class<*>? = cls
                while (c != null && c != java.lang.Object::class.java) {
                    for (f in c.declaredFields) {
                        if (f.type == Int::class.javaPrimitiveType) {
                            try { f.isAccessible = true } catch (t: Throwable) {}
                            out.add(f)
                        }
                    }
                    c = c.superclass
                }
                return out
            }

            var n = 0
            var dumped = 0
            for (i in 0 until vg.childCount) {
                val c = vg.getChildAt(i)
                val lp = c.layoutParams ?: continue
                var linkedToSpacer = false
                for (f in allIntFields(lp.javaClass)) {
                    val nm = f.name
                    if (nm == "leftMargin" || nm == "rightMargin" || nm == "startMargin" || nm == "endMargin") continue
                    val v = try { f.getInt(lp) } catch (t: Throwable) { continue }
                    if (v == spacerId) {
                        linkedToSpacer = true
                        if (logIt && dumped < 8) { dumped++; log(tagName, "fullscreen: child=${c.id} lp=${lp.javaClass.name} field=$nm=$v") }
                        break
                    }
                }
                if (!linkedToSpacer) continue
                try {
                    val mlp = lp as? android.view.ViewGroup.MarginLayoutParams
                    if (mlp == null) { if (logIt && n == 0) log(tagName, "fullscreen: lp MarginLayoutParams degil (${lp.javaClass.name})"); continue }
                    if (railOnLeft) {
                        if (mlp.leftMargin != -railW) { mlp.leftMargin = -railW; try { mlp.setMarginStart(-railW) } catch (t: Throwable) {} }
                    } else {
                        if (mlp.rightMargin != -railW) { mlp.rightMargin = -railW; try { mlp.setMarginEnd(-railW) } catch (t: Throwable) {} }
                    }
                    c.requestLayout(); n++
                } catch (t: Throwable) { log(tagName, "margin set err child=${c.id}", t) }
            }
            try { sca.requestLayout() } catch (t: Throwable) {}

            log(tagName, "fullscreen: $n child margin (railW=$railW left=$railOnLeft) sca=${sca.javaClass.name} children=${vg.childCount}")
        } catch (t: Throwable) {
            log(tagName, "installRailZeroer error", t)
        }
    }

    private fun applyRailWidth(tag: String) { /* no-op: rail genişliği artık değiştirilmiyor */ }

    // AA'nın uygulama listesi tıklaması: CarUiEntry.startCarActivity(Intent).
    // Constructor'ı hook'layıp örneği saklıyoruz; auto-open doğrudan onu çağıracak.
    private fun hookCarUiEntry() {
        try {
            findConstructor("com.google.android.gearhead.appdecor.CarUiEntry") { parameterCount >= 3 }
                .hookAfter { param ->
                    carUiEntry = param.thisObject
                    log(tagName, "AaUiHook: CarUiEntry captured")
                }
            log(tagName, "AaUiHook: CarUiEntry ctor hooked")
        } catch (t: Throwable) {
            log(tagName, "AaUiHook: CarUiEntry hook failed", t)
        }
    }

    // ---------------------------------------------------------------------
    // Otomatik başlatma (AutoOpen) — facet bar enjekte olmadan da çalışsın.
    // AA bağlanınca "CarVirtualDeviceActivityVD" display'i oluşur; DisplayManager
    // listener ile bunu yakalayıp GhostActivity yolundan AADisplay'i açarız.
    // (Önceki tek yol, facet bar inflate hook'una bağlıydı -> bazen hiç tetiklenmiyordu.)
    // ---------------------------------------------------------------------
    private var autoStartLastAt = 0L
    private var autoStartAttempts = 0

    private fun hookAutoStart(config: SharedPreferences) {
        // Sadece ana gearhead sürecinde çalış (her alt süreçte tekrar tetikleniyordu)
        val procName = try {
            java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
        } catch (t: Throwable) { "" }
        if (procName != "com.google.android.projection.gearhead") {
            return
        }
        if (!AADisplayConfig.AutoOpen.get(config)) {
            log(tagName, "AaUiHook: autoStart disabled (AutoOpen=false)")
            return
        }
        try {
            val ctx = InitFields.appContext
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return

            fun tryAutoStart(reason: String) {
                val id = findProjectionDisplayId(dm)
                if (id == null) {
                    log(tagName, "AaUiHook: autoStart ($reason) no projection display yet")
                    return
                }
                // dedup: 15 sn cooldown + en fazla 3 deneme (eskiden set bir kez eklenince
                // tekrar denemiyordu -> auto-open tamamen çalışmıyordu)
                val now = System.currentTimeMillis()
                if (now - autoStartLastAt < 15_000) return
                if (autoStartAttempts >= 3 && now - autoStartLastAt < 60_000) return
                if (now - autoStartLastAt > 60_000) autoStartAttempts = 0
                autoStartAttempts++
                autoStartLastAt = now
                log(tagName, "AaUiHook: autoStart ($reason) displayId=$id")
                runMain {
                    delay(1200)
                    startAaDisplay()
                }
            }

            // Zaten bağlıysa (hook geç yüklendiyse) hemen dene
            tryAutoStart("existing")

            dm.registerDisplayListener(object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {
                    log(tagName, "AaUiHook: display added id=$displayId name=" + dm.getDisplay(displayId)?.name)
                    tryAutoStart("displayAdded:$displayId")
                }
                override fun onDisplayRemoved(displayId: Int) {}
                override fun onDisplayChanged(displayId: Int) {}
            }, Handler(Looper.getMainLooper()))
            log(tagName, "AaUiHook: autoStart display listener registered")
        } catch (t: Throwable) {
            log(tagName, "AaUiHook: autoStart hook error", t)
        }
    }

    private fun hookRadius(config: SharedPreferences) {
        if(!AADisplayConfig.ForceRightAngle.get(config)){
            return
        }
        try{
            findConstructor("com.google.android.gms.car.ProjectionWindowDecorationParams"){
                // AA 16.x: 9 param (IIIIIIIZZ)
                // AA 18.2: 12 param (IIIIIIIZZI + DropShadowParams + ProjectionWindowDragParams)
                // -> ilk 9'u aynı; `f` alanı hâlâ cornerRadius (index 5) => args[5]=0 doğru.
                parameterCount >= 9
                && parameterTypes[0] == Int::class.javaPrimitiveType //outlineLeft
                && parameterTypes[1] == Int::class.javaPrimitiveType //outlineTop
                && parameterTypes[2] == Int::class.javaPrimitiveType //outlineRight
                && parameterTypes[3] == Int::class.javaPrimitiveType //outlineBottom
                && parameterTypes[4] == Int::class.javaPrimitiveType //corners
                && parameterTypes[5] == Int::class.javaPrimitiveType //cornerRadius
                && parameterTypes[6] == Int::class.javaPrimitiveType //antiAliasingType
                && parameterTypes[7] == Boolean::class.javaPrimitiveType //showOutlinesOnlyWhenInset
                && parameterTypes[8] == Boolean::class.javaPrimitiveType //showRoundedCornersOnlyWhenInset
            }.hookBefore { param ->
                param.args[5] = 0
            }
        } catch (e: Throwable) {
            log(tagName, "ProjectionWindowDecorationParams", e)
        }
    }

    interface FinallyListener
    private fun interface OnClickFinallyListener: View.OnClickListener, FinallyListener
    private fun interface OnLongClickFinallyListener: View.OnLongClickListener, FinallyListener
    private fun View.setOnClickFinallyListener(l: OnClickFinallyListener) = this.setOnClickListener(l)
    private fun View.setOnLongClickFinallyListener(l: OnLongClickFinallyListener) = this.setOnLongClickListener(l)
    private fun View.setOnOriClickListener(l: View.OnClickListener) = this.setTag(R.id.ori_click_listener, l)
    private fun View.setOnOriLongClickListener(l: View.OnLongClickListener) = this.setTag(R.id.ori_long_click_listener, l)
    private fun View.performOriClick() {
        val clickListener = this.getTag(R.id.ori_click_listener) as View.OnClickListener? ?: return
        clickListener.onClick(this)
    }
    private fun View.performOriLongClick(): Boolean {
        val clickListener = this.getTag(R.id.ori_long_click_listener) as View.OnLongClickListener? ?: return false
        return clickListener.onLongClick(this)
    }
}
