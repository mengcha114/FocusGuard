package com.focusguard.app.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.focusguard.app.MainActivity
import com.focusguard.app.access.GuardAccessibilityService
import com.focusguard.app.data.DetectionLog
import com.focusguard.app.data.LockState
import com.focusguard.app.data.LogStore
import com.focusguard.app.data.Settings
import com.focusguard.app.service.AlertNotifier
import com.focusguard.app.service.MonitorService

/**
 * 录屏授权恢复：进程被杀 / 服务重建后 MediaProjection 授权必然丢失，
 * 需要重新走一次系统授权框（无障碍可代点「立即开始」）。
 *
 * 分两条路：
 * 1. Android 11+ 且开启「截屏识别」、无障碍实例在线：根本不需要录屏，
 *    直接 [MonitorService.startWithoutProjection] 恢复监测，不弹录屏授权；
 * 2. 其余情况（主要是 Android 10）：后台拉起 MainActivity 重新申请录屏授权，
 *    开启「自动点允许」时由无障碍代点。
 *
 * 公共前提：用户仍想守护（guardEnabled）、有 API Key、不在锁机中、
 * 当前没有监控服务在跑。旧路线另有节流：20 秒一次、每小时最多 3 次；
 * 成功恢复后清零。
 */
object ProjectionRecovery {

    private const val TAG = "ProjectionRecovery"

    private const val RESTORE_MIN_INTERVAL_MS = 20_000L
    private const val RESTORE_WINDOW_MS = 60 * 60 * 1000L
    private const val RESTORE_MAX_PER_WINDOW = 3

    /** 失败上报去重：同一原因 30 分钟内只写一次检测日志、发一次通知，避免自愈重试把日志刷满。 */
    private const val FAILURE_PREF = "projection_recovery_failure"
    private const val FAILURE_REPORT_INTERVAL_MS = 30 * 60 * 1000L
    private const val FAILURE_NOTIFICATION_ID = 1015

    private enum class FailureReason(val label: String) {
        NO_OVERLAY("无悬浮窗"),
        BACKGROUND_START_BLOCKED("被后台启动限制"),
        HOURLY_LIMIT("超过 3 次"),
    }

    /**
     * 尝试恢复监测；返回是否真的发起了某种恢复动作。
     *
     * 加锁：守护服务巡检、自愈闹钟、MonitorService 回调可能并发调用，
     * 不加锁会重复下发恢复动作并把 3 次/小时 的计数算乱。
     */
    @Synchronized
    fun maybeRestore(context: Context): Boolean {
        val app = context.applicationContext
        val s = Settings(app)
        if (!s.guardEnabled) return false
        if (s.apiKey.isBlank()) return false

        // 已经恢复成功：把 20 秒节流、小时窗口和次数全部清零。
        // Android 10 路线要等 MainActivity 弹窗、用户/无障碍点允许后才真正恢复，
        // 由 watchRestoreSuccess 在 20 秒窗口内看到 isRunning 时清；
        // Android 11+ 无录屏路线在下面立即清。
        if (MonitorService.isRunning) {
            resetRestoreCounters(s)
            return false
        }
        if (LockState(app).isLocked) {
            Log.w(TAG, "锁机中不自动拉起录屏授权框")
            return false
        }

        // Android 11+：开了「截屏识别」且无障碍实例在线 → 不需要 MediaProjection，
        // 直接以不申请录屏的方式启动监测服务，不弹系统授权框。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            s.screenshotDetection &&
            GuardAccessibilityService.instance != null
        ) {
            val started = runCatching {
                MonitorService.startWithoutProjection(app)
                true
            }.onFailure {
                Log.w(TAG, "无录屏启动监测失败：${it.message}")
            }.getOrDefault(false)
            if (started) {
                resetRestoreCounters(s)
                Log.i(TAG, "无障碍截图在线，已直接恢复监测（不申请录屏）")
                return true
            }
            reportFailure(
                app,
                FailureReason.BACKGROUND_START_BLOCKED,
                "已满足无障碍截图条件，但启动监测服务被系统拒绝"
            )
            return false
        }

        // 以下为需要 MediaProjection 的路线（Android 10 及以下，或高版本但未启用无障碍截图）
        if (!s.autoGrantProjection) {
            Log.w(TAG, "未开启「自动点允许」，不主动拉起录屏授权")
            return false
        }
        val canOverlay = PermissionChecker.canDrawOverlays(app)
        val shizukuReady = runCatching {
            com.focusguard.app.enhance.ShizukuEnhancer.isReady()
        }.getOrDefault(false)
        if (!canOverlay && !shizukuReady) {
            reportFailure(
                app,
                FailureReason.NO_OVERLAY,
                "缺少悬浮窗权限且 Shizuku 不可用，无法从后台拉起录屏授权界面"
            )
            return false
        }

        val now = System.currentTimeMillis()
        if (now - s.projectionRestoreAt < RESTORE_MIN_INTERVAL_MS) {
            // 冷却期内跳过是正常等待，不算失败：不写日志、不发高优先级通知
            Log.d(TAG, "距上次自动恢复尝试不足 20 秒，本次跳过")
            return false
        }
        if (now - s.projectionRestoreWindow > RESTORE_WINDOW_MS) {
            s.projectionRestoreWindow = now
            s.projectionRestoreCount = 0
        }
        if (s.projectionRestoreCount >= RESTORE_MAX_PER_WINDOW) {
            reportFailure(
                app,
                FailureReason.HOURLY_LIMIT,
                "一小时内已自动恢复 $RESTORE_MAX_PER_WINDOW 次，本次跳过，待窗口刷新后再试"
            )
            return false
        }

        s.projectionRestoreAt = now
        s.projectionRestoreCount += 1
        Log.w(TAG, "录屏授权丢失，尝试自动恢复（本小时第 ${s.projectionRestoreCount} 次）")

        var launched = false
        var launchError = ""
        if (canOverlay) {
            // Android 10：有悬浮窗权限即可从后台拉起 Activity
            launched = runCatching {
                app.startActivity(
                    Intent(app, MainActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                        putExtra(MainActivity.EXTRA_RESTORE_PROJECTION, true)
                    }
                )
                true
            }.onFailure {
                launchError = it.message ?: it.javaClass.simpleName
                Log.w(TAG, "拉起录屏授权界面失败：$launchError")
            }.getOrDefault(false)
        }
        if (!launched && shizukuReady) {
            // 没有悬浮窗权限：借助 Shizuku 的 shell 身份 am start（shell 不受后台启动限制）
            val mainComp = ComponentName(app, MainActivity::class.java).flattenToString()
            launched = runCatching {
                Thread {
                    runCatching {
                        val out = com.focusguard.app.enhance.ShizukuEnhancer.runForOutput(
                            "am", "start", "-n", mainComp, timeoutMs = 5_000L
                        )
                        if (looksLikeAmStartFailure(out)) {
                            reportFailure(
                                app,
                                FailureReason.BACKGROUND_START_BLOCKED,
                                "Shizuku am start 未成功拉起录屏授权界面：" +
                                    out?.trim().orEmpty().ifBlank { "无输出" }.take(200)
                            )
                        }
                    }
                }.start()
                true
            }.onFailure {
                launchError = it.message ?: it.javaClass.simpleName
                Log.w(TAG, "启动 Shizuku 恢复线程失败：$launchError")
            }.getOrDefault(false)
        }
        if (!launched) {
            val overlayText = if (canOverlay) "有悬浮窗权限" else "无悬浮窗权限"
            val shizukuText = if (shizukuReady) "Shizuku 可用" else "Shizuku 不可用"
            reportFailure(
                app,
                FailureReason.BACKGROUND_START_BLOCKED,
                buildString {
                    append("无法从后台拉起录屏授权界面（")
                    append(overlayText)
                    append("，")
                    append(shizukuText)
                    if (launchError.isNotBlank()) {
                        append("，错误：").append(launchError.take(80))
                    }
                    append("）")
                }
            )
        } else {
            // Android 10 的恢复要等 MainActivity + 无障碍点允许后才真正生效。
            // 在 20 秒节流窗口内值守一下：一旦监测真的跑起来就清零计数，
            // 避免刚恢复成功又因旧时间戳被「节流」挡住下一轮自愈。
            watchRestoreSuccess(app)
        }
        return launched
    }

    /** 在 20 秒节流窗口内观察监测是否成功恢复，成功则清零计数器。 */
    private fun watchRestoreSuccess(app: Context) {
        Thread {
            val deadline = System.currentTimeMillis() + RESTORE_MIN_INTERVAL_MS
            while (System.currentTimeMillis() < deadline) {
                if (MonitorService.isRunning) {
                    runCatching {
                        resetRestoreCounters(Settings(app))
                        Log.i(TAG, "监测已恢复，录屏恢复节流计数已清零")
                    }
                    return@Thread
                }
                try {
                    Thread.sleep(2_000L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** 成功恢复后清空 20 秒节流、小时窗口与次数。 */
    private fun resetRestoreCounters(s: Settings) {
        if (s.projectionRestoreCount != 0) s.projectionRestoreCount = 0
        if (s.projectionRestoreAt != 0L) s.projectionRestoreAt = 0L
        if (s.projectionRestoreWindow != 0L) s.projectionRestoreWindow = 0L
    }

    /**
     * 把失败原因写进 LogStore 检测日志，并发一条高优先级通知。
     * 同一原因 30 分钟内只报一次：守护态自愈约 10 秒调用一次，
     * 不节流的话「超过 3 次」「无悬浮窗」会反复通知并刷满检测日志。
     */
    @Synchronized
    private fun reportFailure(app: Context, reason: FailureReason, detail: String) {
        Log.w(TAG, "录屏授权自动恢复失败（${reason.label}）：$detail")
        val now = System.currentTimeMillis()
        val prefs = app.getSharedPreferences(FAILURE_PREF, Context.MODE_PRIVATE)
        val key = "last_report_${reason.name}"
        if (now - prefs.getLong(key, 0L) < FAILURE_REPORT_INTERVAL_MS) return
        prefs.edit().putLong(key, now).apply()

        val reasonText = "${reason.label}：$detail"
        runCatching {
            LogStore(app).addLog(
                DetectionLog(
                    classification = "NEUTRAL",
                    confidence = 0f,
                    reason = "录屏授权自动恢复失败（$reasonText）",
                    action = "NONE",
                    source = "ERROR",
                    appLabel = "录屏恢复"
                )
            )
        }.onFailure { Log.w(TAG, "写入检测日志失败：${it.message}") }

        runCatching {
            // ALERT_CHANNEL_ID 是 IMPORTANCE_HIGH 渠道，会以横幅+提示音弹出
            AlertNotifier.alert(
                app,
                "录屏授权自动恢复失败",
                "原因：$reasonText。若持续失败，请点开 FocusGuard 手动开始守护。",
                id = FAILURE_NOTIFICATION_ID
            )
        }.onFailure { Log.w(TAG, "发送恢复失败通知失败：${it.message}") }
    }

    /**
     * Shizuku 执行 `am start` 的输出是否明确表示拉起失败。
     * 成功时通常输出 `Starting: Intent { ... }`；空输出也视为失败（拿不到成功回执）。
     */
    private fun looksLikeAmStartFailure(output: String?): Boolean {
        val text = output?.trim()?.lowercase().orEmpty()
        if (text.isBlank()) return true
        val failureHints = listOf(
            "error",
            "permission denial",
            "securityexception",
            "not allowed",
            "blocked",
            "unable to resolve",
            "does not exist",
            "exception"
        )
        return failureHints.any { text.contains(it) }
    }
}
