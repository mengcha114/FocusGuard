package com.focusguard.app.enhance

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import rikka.shizuku.Shizuku

/**
 * Shizuku 增强（可选；无 Shizuku 或未授权时所有方法静默返回 false，功能不受影响）。
 *
 * 以 shell 身份执行系统命令：
 * - [selfHeal]：服务启动时的权限与保活自愈（使用情况访问、电池白名单、后台运行、
 *   待机分组固定为 active、悬浮窗 / 通知 / 精确闹钟授权）；
 * - [ensureAccessibility]：**仅锁机期间**，无障碍被关掉时自动写回（追加，不覆盖其他服务）；
 * - [ensureAutoTime]：锁机期间把「自动设置时间」写回开启，减少改时间的尝试；
 * - [collapseStatusBar]：收起通知栏（比无障碍方式更可靠）；
 * - [suspendPackages]：锁机期间冂结娱乐 App（`pm suspend`，见 [AppFreezer]）；
 * - [wakeDhizuku]：开机后主动拉起 Dhizuku 进程，缩短系统级锁机恢复时间。
 *
 * Shizuku 13.1.5 已移除公开的 `Shizuku.newProcess`，这里通过 [Shizuku.getBinder]
 * 反射调用服务端 AIDL `IShizukuService.newProcess`。
 */
object ShizukuEnhancer {

    private const val TAG = "ShizukuEnhancer"
    private const val DHIZUKU_PKG = "com.rosan.dhizuku"

    /** 探测结果缓存时长：Shizuku 卡死时 pingBinder 是阻塞 Binder 调用，绝不能在主线程做。 */
    private const val CACHE_MS = 2_000L

    @Volatile private var availableCache = false
    @Volatile private var availableAt = 0L
    @Volatile private var grantedCache = false
    @Volatile private var grantedAt = 0L

    /** 异步刷新去重，避免主线程每帧都开线程。 */
    private val refreshing = AtomicBoolean(false)

    private fun onMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    @Synchronized
    private fun refreshNow() {
        val a = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        availableCache = a
        availableAt = SystemClock.elapsedRealtime()
        grantedCache = if (a) {
            try {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        grantedAt = availableAt
    }

    private fun refreshAsync() {
        if (!refreshing.compareAndSet(false, true)) return
        Thread {
            try {
                refreshNow()
            } finally {
                refreshing.set(false)
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Shizuku 服务是否在线。
     *
     * 主线程调用只返回缓存并安排后台刷新：Shizuku 进程被挂起/卡住时 `pingBinder()`
     * 会阻塞在 Binder 上（实测能把主线程卡 6 秒直接 ANR），状态页每帧调用尤其危险。
     */
    fun isAvailable(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - availableAt < CACHE_MS) return availableCache
        if (onMainThread()) {
            refreshAsync()
            return availableCache
        }
        refreshNow()
        return availableCache
    }

    /** 本应用是否已被 Shizuku 授权（同样走缓存，主线程不阻塞）。 */
    fun isPermissionGranted(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - grantedAt < CACHE_MS) return grantedCache
        if (onMainThread()) {
            refreshAsync()
            return grantedCache
        }
        refreshNow()
        return grantedCache
    }

    /** Shizuku 可用且已授权。 */
    fun isReady(): Boolean = isAvailable() && isPermissionGranted()

    /** 拉起 Shizuku 授权界面（用户需在 Shizuku 管理器里点允许）。 */
    fun requestPermission(requestCode: Int = 1001) {
        try {
            if (!isAvailable()) return
            if (!isPermissionGranted()) Shizuku.requestPermission(requestCode)
        } catch (e: Throwable) {
            Log.w(TAG, "请求 Shizuku 授权失败：${e.message}")
        }
    }

    private fun newProcess(cmd: Array<String>): Process? {
        if (!isReady()) return null
        val binder = Shizuku.getBinder() ?: return null
        val serviceClass = Class.forName("moe.shizuku.server.IShizukuService")
        val stubClass = Class.forName("moe.shizuku.server.IShizukuService\$Stub")
        val service = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val remote = serviceClass.getMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).invoke(service, cmd, null, null) ?: return null
        // 服务端返回 IRemoteProcess；用 ShizukuRemoteProcess 包装成标准 Process
        val wrapper = Class.forName("rikka.shizuku.ShizukuRemoteProcess")
        val iface = Class.forName("moe.shizuku.server.IRemoteProcess")
        val ctor = wrapper.getDeclaredConstructor(iface)
        ctor.isAccessible = true
        return ctor.newInstance(remote) as Process
    }

    /**
     * 以 shell 身份执行命令（异步，不等待结果）。
     * @return 是否成功发起
     */
    fun runCommand(vararg cmd: String): Boolean = try {
        val ok = newProcess(arrayOf(*cmd)) != null
        if (ok) Log.d(TAG, "已发起命令：${cmd.joinToString(" ")}")
        ok
    } catch (e: Throwable) {
        // 包装类不可用时退回仅发起、不读输出
        Log.w(TAG, "Shizuku 命令执行失败：${e.message}")
        false
    }

    /**
     * 执行命令并读取标准输出（最多等待 [timeoutMs]）。失败返回 null。
     * 只在后台线程调用。
     */
    fun runForOutput(vararg cmd: String, timeoutMs: Long = 3_000L): String? {
        return try {
            val p = newProcess(arrayOf(*cmd)) ?: return null
            val out = StringBuilder()
            val reader = Thread {
                runCatching { out.append(p.inputStream.bufferedReader().readText()) }
            }.apply { start() }
            reader.join(timeoutMs)
            runCatching { p.destroy() }
            out.toString()
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku 读取输出失败：${e.message}")
            null
        }
    }

    /**
     * 权限与保活自愈（幂等、安全，只作用于本应用）：
     * 1. 使用情况访问（识别前台应用）
     * 2. 电池优化白名单 + 允许后台运行 + 待机分组固定为 active（防国产 ROM 冂结 / 清理）
     * 3. 悬浮窗、通知、精确闹钟授权（新用户免去逐项手动开启）
     */
    /**
     * 悬浮窗权限被系统/ROM 回收后自动补回（需要 Shizuku 就绪）。
     *
     * ROM 会在「清理」「应用长时间未使用」「系统更新」后撤销 SYSTEM_ALERT_WINDOW，
     * 而锁机完全依赖它显示界面 —— 掉了就等于锁机失效，必须能自己找回来。
     * 返回 true 表示当前已具备权限。
     */
    fun ensureOverlayPermission(context: Context): Boolean {
        if (android.provider.Settings.canDrawOverlays(context)) return true
        if (!isReady()) {
            Log.w(TAG, "悬浮窗权限缺失，Shizuku 未就绪，无法自动恢复")
            return false
        }
        Log.d(TAG, "悬浮窗权限缺失，尝试用 Shizuku 自动恢复")
        selfHeal(context)
        val ok = android.provider.Settings.canDrawOverlays(context)
        Log.d(TAG, "悬浮窗权限自动恢复结果：$ok")
        return ok
    }

    fun selfHeal(context: Context) {
        if (!isReady()) return
        val pkg = context.packageName
        // 悬浮窗 / 使用情况访问优先走 Binder：部分 ROM 的安全盾会误报并拦截
        // 含特定字母组合的 shell 命令，Binder 调用不产生可被扫描的命令行。
        grantAppOpByBinder(pkg, 24)  // OP_SYSTEM_ALERT_WINDOW
        grantAppOpByBinder(pkg, 43)  // OP_GET_USAGE_STATS
        runCommand("appops", "set", pkg, "GET_USAGE_STATS", "allow")
        runCommand("dumpsys", "deviceidle", "whitelist", "+$pkg")
        runCommand("cmd", "appops", "set", pkg, "RUN_IN_BACKGROUND", "allow")
        runCommand("cmd", "appops", "set", pkg, "RUN_ANY_IN_BACKGROUND", "allow")
        runCommand("am", "set-standby-bucket", pkg, "active")
        runCommand("appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow")
        runCommand("appops", "set", pkg, "SCHEDULE_EXACT_ALARM", "allow")
        // 允许 AccessibilityKeeper 在无障碍被 ROM 关闭后自行写回（参考 DSH Go A11yKeeper）
        runCommand("pm", "grant", pkg, "android.permission.WRITE_SECURE_SETTINGS")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            runCommand("pm", "grant", pkg, "android.permission.POST_NOTIFICATIONS")
        }
    }

    /**
     * 通过 Shizuku 直接调用系统 AppOps 服务（shell 身份），不经过 shell 命令行。
     *
     * 目的：某些 ROM 自带「安全盾」会扫描并拦截 shell 命令（甚至会因为字母组合
     * 误判），导致 `appops set ... SYSTEM_ALERT_WINDOW allow` 永远执行失败。
     * Binder 路径把调用直接转给 Shizuku 服务进程，没有可被扫描的脚本文本。
     *
     * 失败（隐藏 API 限制 / ROM 改签名）时静默返回 false，调用方继续走命令兜底。
     */
    private fun grantAppOpByBinder(pkg: String, opCode: Int): Boolean = runCatching {
        if (!isReady()) return false
        val service = rikka.shizuku.SystemServiceHelper.getSystemService("appops")
        val wrapped = rikka.shizuku.ShizukuBinderWrapper(service)
        val stub = Class.forName("com.android.internal.app.IAppOpsService\$Stub")
        val iface = stub.getMethod("asInterface", android.os.IBinder::class.java)
            .invoke(null, wrapped) ?: return false
        val setMode = iface.javaClass.getMethod(
            "setMode",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
            Int::class.javaPrimitiveType
        )
        setMode.invoke(iface, opCode, android.os.Process.myUid(), pkg, 0)
        Log.d(TAG, "Binder 授权 AppOp 成功：op=$opCode")
        true
    }.getOrElse {
        Log.d(TAG, "Binder 授权 AppOp 失败(op=$opCode)：${it.message}")
        false
    }

    /**
     * 无障碍被系统关闭 → 写回开启。
     *
     * `settings put` 是整表覆盖，这里先读出现有列表再**追加**本应用，绝不丢掉
     * 用户的其他无障碍服务（TalkBack 等）。
     * 调用场景：锁机期间每 ~10 秒一次；非锁机期发现掉线时也立即尝试一次。
     * 必须在后台线程调用（会等待命令输出）。
     */
    fun ensureAccessibility(context: Context): Boolean {
        if (!isReady()) return false
        val component = android.content.ComponentName(
            context, com.focusguard.app.access.GuardAccessibilityService::class.java
        )
        // 系统里存的可能是 flattenToString（pkg/full.Class）也可能是
        // flattenToShortString（pkg/.Class），两种都认，否则会误判为"没开"而重复追加。
        val names = setOf(component.flattenToString(), component.flattenToShortString())
        val current = runForOutput("settings", "get", "secure", "enabled_accessibility_services")
            ?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: ""
        val entries = current.split(':').map { it.trim() }.filter { it.isNotEmpty() }
        val listed = entries.any { e -> names.any { it.equals(e, true) } }
        val bound = com.focusguard.app.access.GuardAccessibilityService.instance != null
        if (listed && bound) return true

        val shortName = component.flattenToShortString()
        val fullName = component.flattenToString()
        // 逐次同步写入并读回验证：runCommand 只是「发起」命令、不等待完成，
        // 之前 UI 点一下会误报成功（其实还没写进去），用户仍得手动去系统设置。
        // 短名优先；有的 ROM 只认全名，失败再试全名。
        fun tryWrite(others: List<String>, name: String): Boolean {
            val merged = (others + name).joinToString(":")
            val quoted = "'" + merged.replace("'", "'\\''") + "'"
            val cmd = "settings put secure enabled_accessibility_services $quoted; " +
                "settings put secure accessibility_enabled 1; " +
                "settings get secure enabled_accessibility_services"
            val out = runForOutput("sh", "-c", cmd, timeoutMs = 4_000L) ?: return false
            val ok = out.contains("GuardAccessibilityService")
            if (!ok) Log.w(TAG, "无障碍写回未确认：${out.take(160)}")
            return ok
        }

        if (listed) {
            // 在列表里但没绑上（系统 Crashed / Binding 卡住）：先摘掉自己再写回，强制重绑。
            // 只动自己的 component，保留其他服务与顺序。
            val others = entries.filterNot { e -> names.any { it.equals(e, true) } }
            val base = others.joinToString(":").ifEmpty { "null" }
            val quotedBase = "'" + base.replace("'", "'\\''") + "'"
            runForOutput(
                "sh", "-c",
                "settings put secure enabled_accessibility_services $quotedBase; " +
                    "settings put secure accessibility_enabled " + (if (others.isEmpty()) "0" else "1"),
                timeoutMs = 4_000L
            )
            runCatching { Thread.sleep(200L) }
            val ok = tryWrite(others, shortName) || tryWrite(others, fullName)
            Log.d(TAG, "无障碍在列表但未绑定（Crashed/Binding），已摘掉重写强制重绑 ok=$ok")
            return ok
        }
        // 真的不在列表里 → 追加（保留其他无障碍服务）
        val ok = tryWrite(entries, shortName) || tryWrite(entries, fullName)
        Log.d(TAG, "无障碍不在列表，已用 Shizuku 写回 ok=$ok")
        return ok
    }

    /** 读取当前「自动设置时间」的值（"0"/"1"），失败返回 null。 */
    fun readAutoTime(): String? = runForOutput("settings", "get", "global", "auto_time")?.trim()

    /**
     * 锁机期间保持「自动设置时间」开启（改时间本身已有单调时钟防护，这里减少尝试）。
     * 原值由调用方在锁机开始时记录，锁机结束用 [restoreAutoTime] 还原，不擅自改用户偏好。
     */
    fun ensureAutoTime(): Boolean {
        if (!isReady()) return false
        val v = runForOutput("settings", "get", "global", "auto_time")?.trim()
        if (v == "1") return true
        return runCommand("settings", "put", "global", "auto_time", "1")
    }

    /** 还原「自动设置时间」为用户原值（"0" 时关闭；其他值不处理）。 */
    fun restoreAutoTime(original: String?): Boolean {
        if (!isReady() || original.isNullOrBlank()) return false
        return runCommand("settings", "put", "global", "auto_time", original.trim())
    }

    /** 收起通知栏 / 快捷设置面板。 */
    fun collapseStatusBar(): Boolean = isReady() && runCommand("cmd", "statusbar", "collapse")

    /** 冂结 / 解冂结指定应用（`pm suspend`）。只用于用户在应用管控中标记的娱乐 App。 */
    /**
     * 立即强停应用（shell `am force-stop`）。
     *
     * 这是「让悬浮窗当场消失」唯一可靠的通道：Dhizuku 的 setPackagesSuspended
     * 只是挂起（不可再启动），**不会杀掉已经在运行的进程**，窗口会留在屏幕上。
     */
    fun forceStop(pkg: String): Boolean {
        if (pkg.isBlank() || !isReady()) return false
        return runCommand("am", "force-stop", pkg)
    }

    /** 进程是否还在（shell `pidof`）。返回 null 表示无法判断（Shizuku 不可用）。 */
    fun isRunning(pkg: String): Boolean? {
        if (pkg.isBlank() || !isReady()) return null
        val out = runForOutput("pidof", pkg, timeoutMs = 1_500) ?: return null
        return out.trim().isNotEmpty()
    }

    fun suspendPackages(packages: Collection<String>, suspended: Boolean): Boolean {
        if (!isReady() || packages.isEmpty()) return false
        val verb = if (suspended) "suspend" else "unsuspend"
        var ok = true
        packages.forEach { ok = runCommand("pm", verb, "--user", "0", it) && ok }
        return ok
    }

    /** 开机后用 Shizuku 拉起 Dhizuku 进程（Dhizuku 未运行时 Provider 不可达）。 */
    fun wakeDhizuku(): Boolean {
        if (!isReady()) return false
        return runCommand("monkey", "-p", DHIZUKU_PKG, "-c", "android.intent.category.LAUNCHER", "1") ||
            runCommand("am", "start", "-n", "$DHIZUKU_PKG/.ui.activity.MainActivity")
    }
}
