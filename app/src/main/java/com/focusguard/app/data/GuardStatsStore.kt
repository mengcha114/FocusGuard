package com.focusguard.app.data

import android.content.Context
import android.os.SystemClock

/**
 * 守护累计统计（只用于卸载挽留时展示真实数字）。
 *
 * - 守护次数：从「未守护」进入「守护中」算一次；进程被杀后自动恢复不重复计数。
 * - 陪伴时长：守护中每 30 秒累加一次；单次最多计 60 秒，避免进程长时间死亡后把
 *   不在守护的空档算进去。只统计 guardEnabled 的守护，不统计锁机。
 *
 * 数据是本机 SharedPreferences，不涉及隐私内容；清数据/换机会丢。
 */
object GuardStatsStore {

    private const val PREFS = "focus_guard_stats"
    private const val K_SESSIONS = "guard_sessions"
    private const val K_SECONDS = "guard_seconds"
    private const val K_SESSION_ACTIVE = "guard_session_active"
    private const val K_LAST_ELAPSED = "guard_last_accounted_elapsed"

    /** 超过这个间隔视为上一段守护早已结束，重新记一次守护次数。 */
    private const val SESSION_GAP_MS = 10 * 60 * 1000L
    private const val MAX_TICK_ACCOUNT_MS = 60_000L

    data class Snapshot(val sessions: Int, val seconds: Long)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 守护从「未运行」变为「运行」时调用；自动恢复（session 仍 active 且间隔短）不会重复计数。 */
    @Synchronized
    fun onGuardStarted(context: Context) {
        val p = prefs(context)
        val now = SystemClock.elapsedRealtime()
        val active = p.getBoolean(K_SESSION_ACTIVE, false)
        val last = p.getLong(K_LAST_ELAPSED, 0L)
        val gap = if (last > 0L && now >= last) now - last else Long.MAX_VALUE
        val e = p.edit()
        if (!active || gap > SESSION_GAP_MS) {
            e.putInt(K_SESSIONS, p.getInt(K_SESSIONS, 0) + 1)
        }
        e.putBoolean(K_SESSION_ACTIVE, true).putLong(K_LAST_ELAPSED, now).apply()
    }

    /** 守护巡检每约 30 秒调用：累计时长；未 active 时会补记一次会话。 */
    @Synchronized
    fun tick(context: Context, guardEnabled: Boolean) {
        if (!guardEnabled) return
        val p = prefs(context)
        val now = SystemClock.elapsedRealtime()
        val active = p.getBoolean(K_SESSION_ACTIVE, false)
        val last = p.getLong(K_LAST_ELAPSED, 0L)
        val e = p.edit()
        if (!active) {
            e.putInt(K_SESSIONS, p.getInt(K_SESSIONS, 0) + 1)
                .putBoolean(K_SESSION_ACTIVE, true)
                .putLong(K_LAST_ELAPSED, now)
        } else {
            val delta = if (last > 0L && now >= last) (now - last).coerceAtMost(MAX_TICK_ACCOUNT_MS) else 0L
            e.putLong(K_SECONDS, p.getLong(K_SECONDS, 0L) + delta)
                .putLong(K_LAST_ELAPSED, now)
        }
        e.apply()
    }

    /** 真正停止守护时结算并结束当前会话。 */
    @Synchronized
    fun onGuardStopped(context: Context) {
        val p = prefs(context)
        if (!p.getBoolean(K_SESSION_ACTIVE, false)) return
        val now = SystemClock.elapsedRealtime()
        val last = p.getLong(K_LAST_ELAPSED, 0L)
        val delta = if (last > 0L && now >= last) (now - last).coerceAtMost(MAX_TICK_ACCOUNT_MS) else 0L
        p.edit()
            .putLong(K_SECONDS, p.getLong(K_SECONDS, 0L) + delta)
            .putBoolean(K_SESSION_ACTIVE, false)
            .apply()
    }

    @Synchronized
    fun snapshot(context: Context): Snapshot {
        val p = prefs(context)
        return Snapshot(
            sessions = p.getInt(K_SESSIONS, 0),
            seconds = p.getLong(K_SECONDS, 0L)
        )
    }

    fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "0 分钟"
        if (seconds < 60L) return "不到 1 分钟"
        val totalMinutes = seconds / 60L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return if (hours > 0L) {
            if (minutes > 0L) "${hours} 小时 ${minutes} 分钟" else "${hours} 小时"
        } else {
            "${minutes} 分钟"
        }
    }
}
