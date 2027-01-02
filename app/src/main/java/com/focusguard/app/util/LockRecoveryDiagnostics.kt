package com.focusguard.app.util

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.focusguard.app.data.DetectionLog
import com.focusguard.app.data.LockState
import com.focusguard.app.data.LogStore
import com.focusguard.app.data.Settings
import com.focusguard.app.service.ForegroundAppDetector

/**
 * 锁机守护「被中断 → 恢复」诊断留痕。
 *
 * 用途：判断锁机守护进程是被系统省电/一键清理杀了，还是用户当时正停在手机管家等
 * 安全清理界面；记录中断时间段与恢复耗时，写入检测日志（只记包名/状态/耗时，不记用户内容）。
 *
 * 触发点：
 * - [onGuardDown]：LockGuardService 非主动销毁；或自愈闹钟发现守护服务不在；
 * - [onGuardUp]：LockGuardService 重建（onCreate）。
 */
object LockRecoveryDiagnostics {

    private const val TAG = "LockRecoveryDiag"
    private const val PREFS = "focus_guard_lock_recovery_diag"
    private const val K_DOWN_ELAPSED = "down_elapsed"
    private const val K_REASON = "reason"
    private const val K_FG = "fg"
    private const val K_A11Y = "a11y"
    private const val K_LOCKED = "locked"

    /** 超过这个时长视为不是同一次中断（避免很久以前的残留记录算到这次头上）。 */
    private const val MAX_EPISODE_MS = 30 * 60 * 1000L

    /** 命中这些包名特征时标注「疑似手机管家/安全清理」，仅用于日志说明。 */
    private val CLEANER_HINTS = listOf(
        "systemmanager", "securitycenter", "safecenter", "permissionmanager",
        "iqoo.secure", "oppoguard", "cleaner", "cleanmaster", "lool",
        "qqpim", "qihoo", "kingsoft", "mobilesafe"
    )

    @Synchronized
    fun onGuardDown(context: Context, reason: String) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nowElapsed = SystemClock.elapsedRealtime()
        val old = prefs.getLong(K_DOWN_ELAPSED, 0L)
        // 同一次中断只记一次（保留最早的起点，恢复耗时更准确）
        if (old != 0L && nowElapsed >= old && nowElapsed - old <= MAX_EPISODE_MS) return

        val locked = runCatching { LockState(app).isLocked }.getOrDefault(false)
        val guarding = runCatching { Settings(app).guardEnabled }.getOrDefault(false)
        if (!locked && !guarding) return

        // 进程被直接杀掉时 onDestroy 不会执行：用心跳年龄反推大致中断起点
        val hbAge = runCatching { Heartbeat.read(app)?.let { Heartbeat.ageMs(it) } }.getOrNull()
        val downElapsed = if (hbAge != null && hbAge in 0..MAX_EPISODE_MS) {
            nowElapsed - hbAge
        } else {
            nowElapsed
        }
        val a11yOnline = com.focusguard.app.access.GuardAccessibilityService.instance != null

        prefs.edit()
            .putLong(K_DOWN_ELAPSED, downElapsed)
            .putString(K_REASON, reason)
            .putBoolean(K_A11Y, a11yOnline)
            .putBoolean(K_LOCKED, locked)
            .remove(K_FG)
            .apply()

        Thread {
            runCatching {
                val fg = ForegroundAppDetector.current(app).orEmpty()
                prefs.edit().putString(K_FG, fg).apply()
                val state = if (locked) "锁机中" else "守护中"
                val fgNote = when {
                    fg.isBlank() -> "无前台记录（疑似系统省电/一键清理）"
                    looksLikeCleaner(fg) -> "前台 $fg（疑似手机管家/安全清理）"
                    else -> "前台 $fg"
                }
                addLog(
                    app,
                    "锁机守护中断：$reason（$state，$fgNote，无障碍${if (a11yOnline) "在线" else "离线"}）"
                )
            }
        }.apply { isDaemon = true }.start()
    }

    @Synchronized
    fun onGuardUp(context: Context, source: String) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val downElapsed = prefs.getLong(K_DOWN_ELAPSED, 0L)
        if (downElapsed == 0L) return
        val now = SystemClock.elapsedRealtime()
        val gapMs = if (now >= downElapsed) now - downElapsed else 0L
        val reason = prefs.getString(K_REASON, "").orEmpty()
        val fg = prefs.getString(K_FG, "").orEmpty()
        val locked = prefs.getBoolean(K_LOCKED, false)
        prefs.edit().clear().apply()
        if (gapMs > MAX_EPISODE_MS) return

        val secs = (gapMs + 500L) / 1000L
        Thread {
            runCatching {
                val fgNote = when {
                    fg.isBlank() -> ""
                    looksLikeCleaner(fg) -> "，中断时前台 $fg（疑似手机管家/安全清理）"
                    else -> "，中断时前台 $fg"
                }
                addLog(
                    app,
                    "锁机守护已恢复：中断约 ${secs} 秒后由${source}拉起（原因：$reason$fgNote，${if (locked) "锁机中" else "守护中"}）"
                )
            }
        }.apply { isDaemon = true }.start()
    }

    private fun looksLikeCleaner(pkg: String): Boolean {
        val p = pkg.lowercase()
        return CLEANER_HINTS.any { p.contains(it) }
    }

    private fun addLog(app: Context, reason: String) {
        runCatching {
            LogStore(app).addLog(
                DetectionLog(
                    classification = "NEUTRAL",
                    confidence = 0f,
                    reason = reason,
                    action = "NONE",
                    source = "ERROR",
                    appLabel = "锁机守护"
                )
            )
        }.onFailure { Log.w(TAG, "写诊断日志失败：${it.message}") }
    }
}
