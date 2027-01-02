package com.focusguard.app.enforce

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import com.focusguard.app.data.DetectionLog
import com.focusguard.app.data.LogStore
import com.focusguard.app.enhance.DhizukuEnhancer
import com.focusguard.app.enforce.ForceStopHelper
import com.focusguard.app.enhance.LockPolicies
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 锁机期间的「陌生人守卫」：有别的应用（尤其是语音助手）盖在锁机页上方时，
 * 先顶回，顶不掉就把这个应用限制掉。
 *
 * 分档（用户拍板「激进：连系统助手也尽量限制」）：
 * 1. 第一次看到 → 交给既有的顶回动作（无障碍 HOME + reassert）；
 * 2. 同一个包连续 [REASSERT_STRIKES] 次仍出现在上方 → 冻结它
 *    （`LockPolicies.suspendBlock`，带引用计数，锁机结束自动解冻）；
 *    系统自带的语音助手冻结常被系统拒绝 → 再试「隐藏」，仍失败就只反复顶回并记一条日志。
 *
 * 硬底线：**绝不**碰我们依赖或用户离不开的东西 —— 系统 UI/桌面/输入法/电话/相机/
 * 权限与安装界面（详见 [isProtected]）。任何一次行动的记录都会在锁机结束时还原
 * （[releaseAll] 由 LockPolicies.onLockEnd 调用）。
 */
object LockTopGuard {

    private const val TAG = "LockTopGuard"
    private const val PREFS = "lock_top_guard"
    private const val KEY_HIDDEN = "hidden_by_stranger_guard"
    /** 旧日志格式：锁机防护：<label>（<pkg>）已隐藏(Dhizuku)… */
    private val HIDDEN_LOG_RE = Regex("""（([A-Za-z0-9_.]+)）已隐藏""")

    /** 同一个包要被顶回几次才升级为冻结。 */
    // 锁机期间"什么都不让干"：盖上来第一次就处理，不再给第二次机会
    private const val REASSERT_STRIKES = 1

    /** 同一个包的动作冷却。 */
    private const val PER_PKG_COOLDOWN_MS = 3_000L

    /** 单次锁机最多冻结几个（防止系统级拉锯）。 */
    private const val MAX_FREEZE_PER_LOCK = 6

    /** 连续失败多少次开始熔断。 */
    private const val FAIL_STRIKES = 3
    private const val FAIL_COOLDOWN_MS = 60_000L

    /** 绝不能碰：我们依赖它们，或属于系统底座 / 用户正在用的东西。 */
    private val NEVER = setOf(
        "android", "com.android.systemui", "com.android.shell",
        "moe.shizuku.privileged.api", "com.rosan.dhizuku",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.settings", "com.android.keyguard",
        "com.android.phone", "com.android.dialer", "com.android.server.telecom",
        "com.android.incallui", "com.google.android.dialer",
        "com.android.camera", "com.huawei.camera", "com.android.camera2"
    )

    private val SYSTEM_UI_HINTS = listOf("systemui", "launcher", "keyguard", "telecom", "incallui")

    /** 系统语音助手（尽量限制；冻结失败时退化为顶回）。 */
    private val ASSISTANTS = setOf(
        "com.huawei.vassistant", "com.hihonor.assistant",
        "com.google.android.googlequicksearchbox", "com.google.android.apps.googlequicksearchbox",
        "com.miui.voiceassist", "com.xiaomi.voiceassist",
        "com.vivo.assistant", "com.coloros.assistantscreen",
        "com.samsung.android.bixby.agent", "com.samsung.android.bixby.voiceinput"
    )

    /**
     * 已知的系统管家 / 安全清理软件：锁机期间只顶回锁机页，**不冻结、不隐藏、不代点强行停止**。
     * 它们是系统组件/安全软件，动它们既无授权也容易误伤系统功能，而且和「不反制安全软件」的
     * 定位冲突；防止其干扰靠的是无障碍立即顶回锁机页，而不是去停掉它们。
     * 用精确包名，不用泛化关键词，避免误伤普通系统组件。
     */
    private val TOP_BACK_ONLY = setOf(
        "com.huawei.systemmanager",            // 华为手机管家
        "com.hihonor.systemmanager",           // 荣耀系统管家
        "com.miui.securitycenter",             // 小米安全中心
        "com.miui.securitycore",
        "com.lbe.security.miui",
        "com.coloros.safecenter",              // OPPO / 一加
        "com.oplus.safecenter",
        "com.coloros.oppoguardelf",
        "com.oplus.oppoguardelf",
        "com.vivo.permissionmanager",          // vivo / iQOO
        "com.iqoo.secure",
        "com.vivo.appfilter",
        "com.samsung.android.lool",            // 三星智能管理器
        "com.samsung.android.sm_cn",
        "com.tencent.qqpimsecure",             // 腾讯手机管家
        "com.tencent.qqpim",
        "com.qihoo360.mobilesafe",             // 360 手机卫士
        "com.kingsoft.shiyou.kingsoft",        // 金山手机卫士
        "com.cleanmaster.mguard_cn"            // 猎豹清理大师
    )

    private val topBackOnlyLoggedAt = ConcurrentHashMap<String, Long>()

    @Volatile private var strikes = ConcurrentHashMap<String, Int>()
    @Volatile private var lastActionAt = ConcurrentHashMap<String, Long>()
    private val frozenByUs =
        java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val hiddenByUs =
        java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    private fun hiddenPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readHidden(context: Context): Set<String> =
        hiddenPrefs(context).getStringSet(KEY_HIDDEN, emptySet()).orEmpty()

    /** 记录一个被本机制隐藏的包；进程被杀后仍能靠持久记录恢复，避免永久隐藏。 */
    private fun rememberHidden(context: Context, pkg: String) {
        synchronized(hiddenByUs) {
            hiddenByUs.add(pkg)
            hiddenPrefs(context).edit()
                .putStringSet(KEY_HIDDEN, readHidden(context) + pkg)
                // 隐藏记录必须同步落盘：锁机中进程被杀后，异步 apply 可能还没写入
                .commit()
        }
    }

    /** 当前仍由陌生人守卫隐藏、尚待恢复的应用（含跨进程记录）。 */
    fun hiddenPackages(context: Context): Set<String> =
        readHidden(context) + synchronized(hiddenByUs) { hiddenByUs.toSet() }

    fun hiddenCount(context: Context): Int = hiddenPackages(context).size

    /** 从旧版本检测日志里找被隐藏的包；旧版本只在内存记录，升级后会丢。 */
    private fun hiddenFromLogs(context: Context): Set<String> = runCatching {
        val out = LinkedHashSet<String>()
        LogStore(context.applicationContext).getAllLogs().forEach { log ->
            if (log.reason.contains("已隐藏")) {
                HIDDEN_LOG_RE.findAll(log.reason).forEach { match ->
                    val pkg = match.groupValues[1]
                    if (pkg != context.packageName) out.add(pkg)
                }
            }
        }
        out
    }.getOrDefault(emptySet())

    /**
     * 用设备所有者身份枚举当前真正被隐藏的应用。
     *
     * 旧版本把隐藏集合只放在内存里，升级/进程死亡后记录就丢了；仅靠
     * [hiddenPackages] 看不到这些“孤儿”隐藏应用。这里同时查普通列表和
     * MATCH_UNINSTALLED_PACKAGES（隐藏应用通常只出现在后者），再用 DPM 逐包确认。
     */
    private fun scanHiddenOnDevice(context: Context): Set<String> {
        if (!runCatching { DhizukuEnhancer.ensureReady(context) }.getOrDefault(false)) {
            return emptySet()
        }
        val pm = context.packageManager
        val apps = ArrayList<ApplicationInfo>()
        runCatching { pm.getInstalledApplications(0) }.getOrNull()?.let { apps.addAll(it) }
        runCatching { pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES) }
            .getOrNull()?.let { apps.addAll(it) }
        return apps.asSequence()
            .map { it.packageName }
            .filter { it != context.packageName }
            .distinct()
            .filter { pkg ->
                runCatching { DhizukuEnhancer.isApplicationHidden(context, pkg) }
                    .getOrDefault(false)
            }
            .toSet()
    }

    /**
     * 找回旧版本丢失记录的隐藏应用，合并进持久记录，供 [releaseAll] 恢复。
     * 不在这里直接恢复，避免锁机进行中误放行；锁机结束/一键解冻再统一解。
     */
    fun adoptOrphanHidden(context: Context): Set<String> {
        val app = context.applicationContext
        val ready = runCatching { DhizukuEnhancer.ensureReady(app) }.getOrDefault(false)
        val logged = hiddenFromLogs(app)
        val scanned = if (ready) scanHiddenOnDevice(app) else emptySet()
        val merged = (logged + scanned).filter { pkg ->
            if (!ready) true else runCatching {
                DhizukuEnhancer.isApplicationHidden(app, pkg)
            }.getOrDefault(true)
        }.toSet()
        if (merged.isEmpty()) return emptySet()
        synchronized(hiddenByUs) {
            hiddenByUs.addAll(merged)
            val all = readHidden(app) + merged
            hiddenPrefs(app).edit().putStringSet(KEY_HIDDEN, all).commit()
        }
        Log.d(TAG, "找回 ${merged.size} 个旧版本遗留的隐藏应用记录")
        return merged
    }

    private fun isLockActive(context: Context): Boolean = runCatching {
        val state = com.focusguard.app.data.LockState(context)
        state.isLocked && state.shouldBlockNow
    }.getOrDefault(false)

    @Volatile private var failCount = 0
    @Volatile private var failUntil = 0L
    /** 每次锁机结束递增，阻止已经排队的隐藏动作在解锁后继续生效。 */
    @Volatile private var releaseGeneration = 0

    /**
     * 冻结 / 隐藏 / 代点强行停止全是阻塞 Binder 调用（Dhizuku、Shizuku、AMS）。
     * 本函数会被无障碍回调在**主线程**调用，直接在回调里做这些事会把主线程卡到 ANR
     * （实测 6 秒 `Object.wait`）。统一丢到单线程队列里串行执行。
     */
    private val actionExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lock-top-guard").apply { isDaemon = true }
    }

    /** 白名单：这些包即使盖在锁机页上方也**绝不**动手（顶回仍由无障碍负责）。 */
    fun isProtected(context: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return true
        if (pkg == context.packageName) return true
        // 用户答题后加入的豁免名单：锁机期间允许它弹悬浮窗
        if (pkg in com.focusguard.app.data.Settings(context).overlayWhitelist) return true
        if (pkg in NEVER) return true
        if (SYSTEM_UI_HINTS.any { pkg.contains(it, ignoreCase = true) }) return true
        // 输入法：答题要用键盘，正在打字时被冻掉等于锁死解锁流程
        if (isInputMethod(context, pkg)) return true
        // 桌面：顶回动作依赖它，冻了会黑屏
        if (isLauncher(context, pkg)) return true
        return false
    }

    private fun isInputMethod(context: Context, pkg: String): Boolean = runCatching {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
        imm.inputMethodList.any { it.packageName == pkg }
    }.getOrDefault(false)

    private fun isLauncher(context: Context, pkg: String): Boolean = runCatching {
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME)
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.packageName == pkg }
    }.getOrDefault(false)

    private fun isSystemApp(context: Context, pkg: String): Boolean = runCatching {
        val ai = context.packageManager.getApplicationInfo(pkg, 0)
        (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }.getOrDefault(false)

    /**
     * 锁机期间「看到陌生窗口」时调用（无障碍窗口事件 / 守护巡检都会走这里）。
     * 返回 true = 已升级处理（调用方可跳过默认顶回），false = 交回调用方顶回。
     *
     * 计数与冷却在本线程完成（纯内存操作）；真正的冻结 / 隐藏 / 代点强行停止
     * 全部交给 [actionExecutor]，保证主线程不被 Binder 阻塞。
     */
    fun onForeignAboveLock(context: Context, pkg: String): Boolean {
        val app = context.applicationContext
        if (!com.focusguard.app.data.Settings(app).strangerGuard) return false
        // 解锁后可能还有排队的窗口事件；不能再对应用动手，否则会留下
        // “锁机结束才被隐藏”的应用。
        if (!isLockActive(app)) return false
        if (isProtected(app, pkg)) return false
        if (pkg in TOP_BACK_ONLY) {
            // 系统管家 / 安全软件：只交回调用方顶回，不进入冻结/隐藏/强停队列
            val t = System.currentTimeMillis()
            if (t - (topBackOnlyLoggedAt[pkg] ?: 0L) > 30_000L) {
                topBackOnlyLoggedAt[pkg] = t
                report(app, pkg, "锁机期间出现（系统管家/安全软件）：只顶回锁机页，不冻结、不隐藏")
            }
            return false
        }
        val now = System.currentTimeMillis()
        if (now < failUntil) return false
        if (now - (lastActionAt[pkg] ?: 0L) < PER_PKG_COOLDOWN_MS) return true
        val n = (strikes[pkg] ?: 0) + 1
        strikes[pkg] = n
        if (n < REASSERT_STRIKES) return false
        lastActionAt[pkg] = now
        if (frozenByUs.size >= MAX_FREEZE_PER_LOCK) return true

        val assistant = pkg in ASSISTANTS
        val generation = releaseGeneration
        actionExecutor.execute { upgrade(app, pkg, assistant, generation) }
        // 先让调用方立刻把锁机页顶回来，冻结在后台稍后生效
        return false
    }

    /** 后台线程：真正执行限制动作。 */
    private fun upgrade(app: Context, pkg: String, assistant: Boolean, generation: Int) {
        if (generation != releaseGeneration || !isLockActive(app)) return
        // 顺序很重要：先让「悬浮窗真正消失」，再防它复活。
        // setPackagesSuspended 只是挂起（不可再启动），不会杀已运行进程 ——
        // 只用它就会出现「日志说已冻结、画面还在」的假成功。
        // Dhizuku=Device Owner（DPM：挂起/隐藏），Shizuku=shell（am/pm/appops），两者能力不同。

        // ① Shizuku shell：am force-stop，唯一能立刻杀进程的通道
        if (com.focusguard.app.enhance.ShizukuEnhancer.forceStop(pkg)) {
            if (com.focusguard.app.enhance.ShizukuEnhancer.isRunning(pkg) == false) {
                report(app, pkg, "已强停(Shizuku)：进程结束，悬浮窗已消失")
                return
            }
            Log.w(TAG, "am force-stop 已发出但 $pkg 仍在运行，继续尝试其它通道")
        }

        // ② Dhizuku（Device Owner）：隐藏会让系统回收进程
        if (generation != releaseGeneration || !isLockActive(app)) return
        if (runCatching { DhizukuEnhancer.setApplicationHidden(app, setOf(pkg), true) }
                .getOrDefault(false)
        ) {
            // 隐藏成功就立刻记账：之前只有“进程确认不在运行”才记住，
            // 进程还活着时走后续挂起，隐藏就没记录，解锁后永远找不回来。
            if (generation != releaseGeneration || !isLockActive(app)) {
                runCatching { DhizukuEnhancer.setApplicationHidden(app, setOf(pkg), false) }
                return
            }
            rememberHidden(app, pkg)
            if (com.focusguard.app.enhance.ShizukuEnhancer.isRunning(pkg) != true) {
                report(app, pkg, "已隐藏(Dhizuku)：应用已从系统移除，锁机结束自动恢复")
                return
            }
            Log.w(TAG, "setApplicationHidden 已调用但 $pkg 仍在运行")
        }

        // ③ 挂起：只保证「不会再启动」，单独使用不再谎报「已冻结」
        if (generation != releaseGeneration || !isLockActive(app)) return
        val frozen = runCatching { LockPolicies.suspendBlock(app, pkg) }.getOrDefault(false)
        if (frozen) {
            frozenByUs.add(pkg)
            report(app, pkg, "已挂起(Dhizuku)：无法再启动；若悬浮窗仍在，交给遮盖补丁遮挡")
            return
        }
        val now = System.currentTimeMillis()
        failCount++
        if (failCount >= FAIL_STRIKES) {
            failUntil = now + FAIL_COOLDOWN_MS
            failCount = 0
        }
        // 冻结（需要 Dhizuku 设备所有者）和隐藏对系统应用基本都会失败 —— 用户实测
        // 「提示要冻结语音助手，但它还能用」。这里降级到**无障碍代点系统「强行停止」**：
        // 不依赖任何授权，是目前对系统助手最现实的“真正停掉”。覆盖层保持不撤。
        if (assistant || isSystemApp(app, pkg)) {
            runCatching { ForceStopHelper.requestStop(app, pkg) }
            report(app, pkg, "冻结/隐藏不可用（系统应用或缺少权限），已请求系统「强行停止」")
        } else {
            report(app, pkg, "无法限制（缺少冻结权限），已改为反复顶回锁机页")
        }
    }

    /** 锁机结束 / 服务销毁：把本机制加的冻结与隐藏全部还原。 */
    fun releaseAll(context: Context) {
        val app = context.applicationContext
        // 先让排队中的 upgrade 失效，再恢复；否则它可能在恢复之后才隐藏。
        releaseGeneration++
        val frozen = synchronized(frozenByUs) { frozenByUs.toList() }
        val hidden = hiddenPackages(app)
        frozen.forEach { pkg -> runCatching { LockPolicies.releaseBlock(app, pkg) } }
        if (hidden.isNotEmpty()) {
            // Dhizuku 没就绪时不能把记录当成“已恢复”——否则应用还隐藏着，记录却丢了。
            // 只有确认 Dhizuku 可用、且逐包验证已不再隐藏，才从持久记录里移除。
            val ready = runCatching { DhizukuEnhancer.ensureReady(app) }.getOrDefault(false)
            if (ready) {
                hidden.forEach { pkg ->
                    runCatching { DhizukuEnhancer.setApplicationHidden(app, setOf(pkg), false) }
                }
            }
            val left = if (!ready) hidden else hidden.filter { pkg ->
                runCatching { DhizukuEnhancer.isApplicationHidden(app, pkg) }.getOrDefault(true)
            }.toSet()
            synchronized(hiddenByUs) {
                hiddenByUs.clear()
                hiddenByUs.addAll(left)
                hiddenPrefs(app).edit().putStringSet(KEY_HIDDEN, left).commit()
            }
        }
        if (frozen.isNotEmpty() || hidden.isNotEmpty()) {
            Log.d(TAG, "已还原 ${frozen.size} 个冻结 / ${hidden.size} 个隐藏")
        }
        frozenByUs.clear()
        strikes.clear()
        lastActionAt.clear()
        topBackOnlyLoggedAt.clear()
        failCount = 0
        failUntil = 0L
    }

    /**
     * 当前焦点窗口的包名（无障碍服务在跑时可用）——用来判断"谁盖在锁机页上方"。
     *
     * 只读无障碍服务后台扫描线程的结果缓存：`AccessibilityWindowInfo.root` 是
     * 跨进程阻塞调用，这里（会被守护巡检 / 主线程调到）绝不能自己去读。
     */
    fun focusedWindowPackage(): String? =
        com.focusguard.app.access.GuardAccessibilityService.instance?.focusedWindowPackageCached()

    private fun report(context: Context, pkg: String, reason: String) {
        runCatching {
            val label = runCatching {
                context.packageManager
                    .getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0))
                    .toString()
            }.getOrDefault(pkg)
            LogStore(context).addLog(
                DetectionLog(
                    classification = "NEUTRAL",
                    confidence = 1f,
                    reason = "锁机防护：$label（$pkg）$reason",
                    action = "NONE",
                    source = "ERROR",
                    appLabel = label
                )
            )
        }
    }
}
