package com.focusguard.app.enhance

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.focusguard.app.data.DetectionLog
import com.focusguard.app.data.LogStore

/**
 * 防破解专项：识别并处置「能用来破解锁机」的工具。
 *
 * 对手与对策（详见计划文档）：
 * - 第三方「守护/冻结」类工具（冰箱、小黑屋、Island、黑阈、绿色守护…）：靠 Shizuku/root
 *   调 `am force-stop` / `pm suspend` 掐掉我们的进程 → **锁机期间先把它们冻结/隐藏**；
 * - 自动化/脚本（Auto.js、自动点击器、按键精灵、Tasker、MacroDroid）：自动答题或自动点解锁
 *   → 同样冻结/隐藏；
 * - 多开/分身/虚拟机（应用分身、VirtualApp、VMOS…）：在容器里用娱乐应用绕过前台检测 → 冻/隐；
 * - 远程控制（TeamViewer、向日葵、AnyDesk、AirDroid）：让同伙远程操作 → 冻/隐；
 * - 特权工具（Magisk、Xposed/LSPosed、幸运破解器、游戏/时间修改器）→ 冻/隐；
 * - root / Xposed / 调试器本身 → DPM 挡不住，**只留痕提示**，不拒绝解锁（避免误伤）。
 *
 * 安全边界：绝不冻结/隐藏 系统应用、系统更新过的应用、Shizuku、Dhizuku、以及本应用自己。
 */
object CrackGuard {

    private const val TAG = "CrackGuard"
    private const val PREFS = "focus_guard_crack"
    private const val KEY_HIDDEN = "hidden_pkgs"
    private const val KEY_REPORTED_LOCK = "reported_lock"
    private const val KEY_USER_TOKENS = "user_tokens"

    /** 绝不能碰的包：我们依赖它们，或属于系统底座。 */
    private val PROTECTED = setOf(
        "moe.shizuku.privileged.api",     // Shizuku 本体（我们依赖）
        "com.rosan.dhizuku",              // Dhizuku 本体（我们依赖）
        "com.android.shell", "com.android.systemui"
    )

    /** 包名特征（足够特异，避免误伤）。 */
    private val PKG_TOKENS = listOf(
        "catchingnow.icebox", "oasisfeng.island", "thanox", "brevent", "greenify",
        "autojs", "autox.js", "macrodroid", "net.dinglisch.android.taskerm",
        "parallel.space", "virtualapp", "vmos", "dualspace", "multiapp", "lbe.parallel",
        "xposed", "magisk", "lsposed", "lucky.patcher", "chelpus",
        "teamviewer", "anydesk", "airdroid", "sunlogin", "oray.sunlogin", "todesk", "rustdesk",
        "omarea", "ice.box", "freezeyou", "kernelsu", "apatch", "virtualxposed", "vphonegaga",
        "youlong", "yltool",
        // 游龙安全护盾（实测样本 v9.2.9，包名 com.youlong.hd）：内置 Stellar——
        // Shizuku 兼容层 + libadb 无线调试配对，不装 Shizuku 也能自己拿 shell
        "com.youlong.hd", "com.youlong.tool", "com.youlong.tools", "com.yltool",
        // 同类「免 Shizuku 拿 shell」的实现（Stellar / 自带 adb 配对）
        "stellar",
        // 实测样本：Sd tool（com.secureguard.toolbox）与 LA 工具箱（com.latools.app），
        // 都带守护服务/无障碍/开机自启，可用 Shizuku 或 Dhizuku 停别人的应用
        "secureguard", "com.secureguard.toolbox", "latools", "com.latools.app",
        // 同类锁机 App（澪栀）：自带无线 ADB + 无障碍抢层级 + 清掉别的 App 守护
        "mio.lock", "miozhi", "miozhi_ball", "mio_lock"
    )

    /** 应用名特征（中文工具基本靠这个命中）。 */
    private val LABEL_TOKENS = listOf(
        "冰箱", "小黑屋", "黑阈", "黑域", "绿色守护", "空调狗", "冰冻", "冻结大师", "应用冻结",
        "autojs", "auto.js", "自动点击器", "自动脚本", "按键精灵", "触动精灵", "按键宏", "auto clicker",
        "tasker", "macrodroid", "快捷指令自动化",
        "多开", "分身", "双开", "虚拟大师", "虚拟机", "vmos", "光速虚拟机", "炼妖壶", "island",
        "xposed", "magisk", "lsposed", "面具", "幸运破解", "lucky patcher", "烧饼", "游戏修改",
        "gg修改器", "gameguardian", "时间修改", "改机",
        "teamviewer", "向日葵", "anydesk", "airdroid", "远程控制", "远程协助",
        "scene", "微霸", "thanox", "黑盒",
        // 进程守护 / 「安全护盾」类：会拦截其它应用的操作（能掐掉我们的守护进程）
        "游龙", "游龙工具", "安全护盾", "进程守护",
        // 自动化 / 宏
        "自动精灵", "一触即发", "易点", "超级点击器", "脚本精灵", "auto js",
        // 多开 / 沙箱 / 云手机（只留明确的产品名，避免误伤普通应用）
        "多开助手", "双开助手", "红手指", "gaga", "虚拟大师",
        // 远程控制
        "todesk", "rustdesk", "网易uu远程", "uu远程",
        // 特权 / 改机 / 冻结
        "kernelsu", "apatch", "太极", "应用变量", "冰箱pro", "hibernator", "servicely",
        "greenify", "superfreezz", "nap time", "naptime",
        // 实测样本的应用名（改包名后仍能命中）
        "sd tool", "sd工具", "sd 工具", "la 工具箱", "la工具箱", "la-tools", "la tools",
        "澪栀", "miozhi", "mio lock"
    )

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 用户自定义特征（逗号/分号/顿号/换行分隔，供特殊工具补充）。 */
    fun userTokens(c: Context): String = prefs(c).getString(KEY_USER_TOKENS, "").orEmpty()

    fun setUserTokens(c: Context, value: String) =
        prefs(c).edit().putString(KEY_USER_TOKENS, value).apply()

    /**
     * 扫描已安装应用，返回命中「破解/自动化工具」特征的包名。
     * 已排除系统应用、系统更新过的应用、Shizuku/Dhizuku 与本应用。
     */
    fun matched(context: Context): Set<String> {
        val app = context.applicationContext
        val apps = runCatching { app.packageManager.getInstalledApplications(0) }
            .getOrDefault(emptyList())
        return apps.filter { isCrackPackage(app, it.packageName) }
            .map { it.packageName }
            .toSet()
    }

    /**
     * 单个包是否命中「破解/自动化工具」特征。
     *
     * 与 [matched] 同一套特征和豁免规则，供守护巡检在**运行中**判定：
     * 破解工具如果是锁机开始后才被打开（甚至锁机开始后才装好），
     * 也能在它露头的第一拍被处置，而不是等锁机结束才「下次生效」。
     */
    fun isCrackPackage(context: Context, pkg: String): Boolean {
        val app = context.applicationContext
        if (pkg.isBlank() || pkg == app.packageName || pkg in PROTECTED) return false
        val pm = app.packageManager
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return false
        val sys = (info.flags and (
            android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            )) != 0
        if (sys) return false
        val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault("")
        if (exempted(app, pkg, label)) return false
        // 申请了 Shizuku/Dhizuku 接口 = 有能力拿到 shell 或设备所有者权限的工具。
        // 这类工具的包名、应用名都可以随手改，但这条权限声明改不掉；命中即处置。
        val requestsShell = runCatching {
            pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_PERMISSIONS)
                ?.requestedPermissions
        }.getOrNull()?.any {
            it.contains("shizuku", ignoreCase = true) || it.contains("dhizuku", ignoreCase = true)
        } == true
        if (requestsShell) return true
        // 第二类特征：请求 WRITE_SECURE_SETTINGS，同时还要看进程/杀后台。
        // 这是「系统级工具箱」的典型组合（游龙、黑阈、Scene 一类）：
        // 能改安全设置、能杀别人进程，就能改无障碍开关、强停锁机守护。
        // 普通应用不会同时申请这两项，白名单仍可豁免。
        val perms = runCatching {
            pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_PERMISSIONS)
                ?.requestedPermissions?.toSet()
        }.getOrNull().orEmpty()
        if ("android.permission.WRITE_SECURE_SETTINGS" in perms &&
            ("android.permission.KILL_BACKGROUND_PROCESSES" in perms ||
                "android.permission.PACKAGE_USAGE_STATS" in perms)
        ) return true
        val haystack = (pkg + " " + label).lowercase()
        val extras = userTokens(app)
            .split(',', '，', ';', '；', '、', '\n')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        return PKG_TOKENS.any { haystack.contains(it) } ||
            LABEL_TOKENS.any { haystack.contains(it.lowercase()) } ||
            extras.any { haystack.contains(it) }
    }

    /** 用户白名单 / 已被判为学习办公的应用一律豁免：宁可漏冻，也不能误冻正常应用。 */
    private fun exempted(context: Context, pkg: String, label: String): Boolean {
        val white = com.focusguard.app.data.Settings(context).whitelist
            .split(',', '，', ';', '；', '、', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (white.any { w -> label.contains(w, true) || pkg.contains(w, true) }) return true
        val categoryStore = com.focusguard.app.detection.AppCategoryStore.shared(context)
        val study = com.focusguard.app.detection.AppCategory.STUDY
        return categoryStore.getUserOverride(pkg) == study ||
            categoryStore.getLearned(pkg) == study
    }

    /** release 签名证书 SHA-256（CI 稳定签名）；用于识别被二次打包/改签的安装包。 */
    private const val EXPECTED_CERT_SHA256 =
        "9df339b574ea3fdf4d8f1eea89a81c7126c1a279791ec7ce2121e9499aefd4b3"

    /**
     * 校验当前安装包的签名证书是否与 release 证书一致。
     * 只做留痕/提示（改签包多半是二次打包）；**不**自动把用户锁死，避免误伤 debug/测试。
     */
    fun verifyInstallSignature(context: Context): Boolean = runCatching {
        val app = context.applicationContext
        val pm = app.packageManager
        @Suppress("DEPRECATION")
        val signers: Array<android.content.pm.Signature>? =
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                pm.getPackageInfo(
                    app.packageName,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                ).signingInfo?.apkContentsSigners
            } else {
                pm.getPackageInfo(
                    app.packageName,
                    android.content.pm.PackageManager.GET_SIGNATURES
                ).signatures
            }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val actual = signers?.map { sig ->
            digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.orEmpty()
        val ok = actual.any { it == EXPECTED_CERT_SHA256 }
        if (!ok) Log.w(TAG, "安装包签名与 release 证书不一致（可能是二次打包）：$actual")
        ok
    }.getOrDefault(false)

    /** 写一条防破解处置记录（锁机日志里可查，失败也留痕）。 */
    fun report(context: Context, pkg: String, reason: String) {
        runCatching {
            val label = runCatching {
                context.packageManager
                    .getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0))
                    .toString()
            }.getOrDefault(pkg)
            Log.w(TAG, "锁机防护：$label（$pkg）$reason")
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

    private const val KEY_A11Y_REMOVED = "a11y_removed_entries"

    /**
     * 锁机期间：把**名单内**干扰工具的无障碍组件从 enabled_accessibility_services 里移除。
     * 只删它们自己的组件（保留其他服务与顺序），记录原值，锁机结束由
     * [restoreCrackAccessibility] 加回。需要 Shizuku（settings put）。
     */
    fun suppressCrackAccessibility(context: Context): Int {
        if (!ShizukuEnhancer.isReady()) return 0
        val app = context.applicationContext
        val cur = ShizukuEnhancer.runForOutput(
            "settings", "get", "secure", "enabled_accessibility_services"
        )?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return 0
        val entries = cur.split(':').map { it.trim() }.filter { it.isNotEmpty() }
        val removeEntries = entries.filter { e ->
            val pkg = e.substringBefore('/')
            pkg.isNotEmpty() && isCrackPackage(app, pkg)
        }
        if (removeEntries.isEmpty()) return 0
        val kept = entries.filterNot { removeEntries.contains(it) }
        val ok = ShizukuEnhancer.runCommand(
            "settings", "put", "secure", "enabled_accessibility_services",
            kept.joinToString(":").ifEmpty { "null" }
        )
        if (ok) {
            val p = prefs(app)
            val old = p.getStringSet(KEY_A11Y_REMOVED, emptySet()).orEmpty()
            p.edit().putStringSet(KEY_A11Y_REMOVED, old + removeEntries).apply()
            Log.d(TAG, "锁机期间移除 ${removeEntries.size} 个干扰工具的无障碍组件")
        }
        return if (ok) removeEntries.size else 0
    }

    /** 是否还有锁机期间摘掉、但尚未恢复的干扰工具无障碍组件。 */
    fun hasRemovedAccessibility(context: Context): Boolean =
        prefs(context.applicationContext).getStringSet(KEY_A11Y_REMOVED, emptySet()).orEmpty().isNotEmpty()

    /** 锁机结束：把之前移除的干扰工具无障碍组件加回（追加到末尾，不动其他服务）。 */
    fun restoreCrackAccessibility(context: Context) {
        val app = context.applicationContext
        val p = prefs(app)
        val removed = p.getStringSet(KEY_A11Y_REMOVED, emptySet()).orEmpty()
        if (removed.isEmpty()) return
        if (!ShizukuEnhancer.isReady()) return   // 保留记录，下轮再试
        val cur = ShizukuEnhancer.runForOutput(
            "settings", "get", "secure", "enabled_accessibility_services"
        )?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: ""
        val curEntries = cur.split(':').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        var added = 0
        removed.forEach { if (it !in curEntries) { curEntries.add(it); added++ } }
        if (added > 0) {
            ShizukuEnhancer.runCommand(
                "settings", "put", "secure", "enabled_accessibility_services",
                curEntries.joinToString(":")
            )
            ShizukuEnhancer.runCommand("settings", "put", "secure", "accessibility_enabled", "1")
        }
        p.edit().remove(KEY_A11Y_REMOVED).apply()
    }

    /** 锁机期间隐藏命中工具（比冻结更彻底），逐包验证后记录，锁机结束恢复。 */
    fun applyHide(context: Context): Boolean {
        val app = context.applicationContext
        val targets = matched(app)
        if (targets.isEmpty()) return true
        val ok = DhizukuEnhancer.setApplicationHidden(app, targets, true)
        if (ok) {
            prefs(app).edit().putStringSet(KEY_HIDDEN, targets).apply()
            Log.d(TAG, "锁机期间隐藏 ${targets.size} 个破解/自动化工具")
        } else {
            Log.w(TAG, "隐藏破解工具未全部成功，下轮重试")
        }
        return ok
    }

    /** 恢复被隐藏的工具；逐包验证，未恢复的保留记录下次再试。 */
    fun revertHide(context: Context) {
        val app = context.applicationContext
        val hidden = prefs(app).getStringSet(KEY_HIDDEN, emptySet()).orEmpty()
        if (hidden.isEmpty()) return
        // Dhizuku 不可用时无法验证是否真的恢复；此时保留记录，等恢复权限后重试。
        // 之前直接按 isApplicationHidden 的结果清记录，而该函数在 Dhizuku 未就绪时
        // 恒返回 false，会把仍隐藏的应用从记录里抹掉，导致“一键解冻”再也找不到它们。
        if (!DhizukuEnhancer.ensureReady(app)) {
            Log.w(TAG, "隐藏应用恢复跳过：Dhizuku 未就绪，保留 ${hidden.size} 个记录")
            return
        }
        DhizukuEnhancer.setApplicationHidden(app, hidden, false)
        val left = hidden.filter { pkg ->
            runCatching { DhizukuEnhancer.isApplicationHidden(app, pkg) }.getOrDefault(true)
        }.toSet()
        prefs(app).edit().putStringSet(KEY_HIDDEN, left).apply()
        Log.d(TAG, if (left.isEmpty()) "已恢复全部隐藏的破解工具" else "仍有 ${left.size} 个未恢复，稍后重试")
    }

    /** 当前仍被隐藏的工具数（设置页展示）。 */
    fun hiddenCount(context: Context): Int =
        prefs(context).getStringSet(KEY_HIDDEN, emptySet()).orEmpty().size

    /**
     * 锁机期间检测「破解环境」（root / Xposed / 调试器）并留痕。
     * 每次锁机只记一条日志；**不拒绝解锁**（避免误伤与不可解释的卡死）。
     */
    fun reportIfNeeded(context: Context) {
        val app = context.applicationContext
        val p = prefs(app)
        val lockTag = runCatching {
            com.focusguard.app.data.LockState(app).lockUntil.toString()
        }.getOrDefault("")
        if (lockTag.isNotBlank() && p.getString(KEY_REPORTED_LOCK, "") == lockTag) return

        val findings = mutableListOf<String>()
        if (isRooted()) findings += "设备已 root"
        if (isXposed()) findings += "检测到 Xposed/LSPosed"
        if (isDebuggerAttached()) findings += "检测到调试器连接"
        if (findings.isEmpty()) {
            if (lockTag.isNotBlank()) p.edit().putString(KEY_REPORTED_LOCK, lockTag).apply()
            return
        }
        p.edit().putString(KEY_REPORTED_LOCK, lockTag).apply()
        val text = findings.joinToString("、")
        Log.w(TAG, "锁机期间检测到破解环境：$text")
        runCatching {
            LogStore(app).addLog(
                DetectionLog(
                    classification = "NEUTRAL",
                    confidence = 1f,
                    reason = "检测到破解环境：$text（已记录；DPM 无法阻止 root/Xposed 改内存）",
                    action = "NONE",
                    source = "APP_CATEGORY",
                    appLabel = ""
                )
            )
        }
    }

    private fun isRooted(): Boolean {
        val paths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/system/app/Superuser.apk", "/data/adb/magisk"
        )
        return paths.any { runCatching { java.io.File(it).exists() }.getOrDefault(false) }
    }

    private fun isXposed(): Boolean = runCatching {
        Class.forName("de.robv.android.xposed.XposedBridge")
        true
    }.getOrDefault(false)

    private fun isDebuggerAttached(): Boolean =
        runCatching { android.os.Debug.isDebuggerConnected() }.getOrDefault(false)
}
