package com.focusguard.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.focusguard.app.data.LockState

/**
 * 锁机自愈闹钟（AlarmManager 自续环）。
 *
 * ## 为什么需要它
 * 用户"杀后台"（最近任务划掉）后进程被杀，锁机恢复依赖系统的
 * START_STICKY 服务重启——华为/荣耀 ROM 上这一般要 5~10 秒
 * （用户实测约 7 秒），这期间就是破解窗口。
 *
 * AlarmManager 闹钟**不受杀后台影响**（只有"强行停止"才失效）：
 * 锁机激活期间持续注册精确闹钟，进程被杀后 ≤5 秒强制重启守护服务，
 * 服务立刻重新挂起全屏悬浮窗。
 *
 * ## 自适应间隔（省电与速度兼顾）
 * - 一切健康（服务在跑 + 悬浮窗在/锁机页在前台）→ 30 秒探测一次
 * - 检测到异常（进程死了 / 悬浮窗丢了）→ 5 秒快速恢复
 *
 * ## 自续环
 * Receiver 每次触发后重新 schedule 下一个闹钟；锁机结束/暂停时
 * Receiver 检查 `shouldBlockNow` 为 false → 不再续环，自然停止。
 */
object LockGuardAlarm {

    private const val TAG = "LockGuardAlarm"
    private const val ACTION = "com.focusguard.app.action.LOCK_GUARD_ALARM"
    private const val REQUEST_CODE = 10086

    /** 健康探测间隔（服务在跑 + 防线在位）：省电。 */
    private const val HEALTHY_INTERVAL_MS = 30_000L

    /** 异常恢复间隔（进程被杀/防线丢失）：快速拉活。供服务启动时注册首个闹钟。 */
    const val RECOVERY_INTERVAL_MS = 2_000L

    /**
     * 守护态（未锁机）检测异常时的自愈间隔。
     * 比锁机 5 秒慢一点：守护态等待用户点录屏授权时，不该每 2 秒唤醒一次 CPU。
     */
    private const val GUARD_RECOVERY_INTERVAL_MS = 10_000L

    /** 守护态连续失败计数（SharedPreferences，跨进程重启保留）。 */
    private const val PREFS = "focus_guard_alarm"
    private const val KEY_GUARD_FAIL_STREAK = "guard_fail_streak"

    /** 注册下一个闹钟。用单调时钟（ELAPSED_REALTIME_WAKEUP）防时间篡改；重启后由 BootReceiver 重新注册。 */
    fun schedule(context: Context, intervalMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(context)
        val triggerAt = android.os.SystemClock.elapsedRealtime() + intervalMs
        // Android 12+ 精确闹钟需要 SCHEDULE_EXACT_ALARM 授权（14+ 新装默认拒绝）⇒
        // 没权限时直接走 setAndAllowWhileIdle，别等 setExact 抛异常再降级
        val canExact = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
            runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        if (!canExact) {
            runCatching { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi) }
                .onFailure { Log.w(TAG, "注册非精确闹钟失败：${it.message}") }
            return
        }
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
        } catch (e: Exception) {
            // 个别 ROM 限制 setExactAndAllowWhileIdle → 退回普通 set
            try {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } catch (e2: Exception) {
                Log.w(TAG, "注册闹钟失败：${e2.message}")
            }
        }
    }

    /** 取消闹钟（服务停止/锁机结束时调用）。 */
    fun cancel(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            am.cancel(pendingIntent(context))
        } catch (e: Exception) {
            Log.w(TAG, "取消闹钟失败：${e.message}")
        }
    }

    /**
     * 仅在没有已注册闹钟时注册一个，已有闹钟时不动。
     * 供各个自愈入口随手调用；避免重复 schedule 把下次触发时间不断往后推。
     */
    fun ensureScheduled(context: Context, intervalMs: Long = RECOVERY_INTERVAL_MS) {
        runCatching {
            val existing = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                Intent(context, LockGuardAlarmReceiver::class.java).setAction(ACTION),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (existing == null) schedule(context, intervalMs)
        }.onFailure { Log.w(TAG, "ensureScheduled 失败：${it.message}") }
    }

    /**
     * 守护态（未锁机）恢复：拉起保活服务，并交给统一入口恢复检测。
     * 无障碍截图可用时会直接恢复；共享屏幕模式才重新申请录屏授权。
     */
    private fun reviveMonitorGuard(app: Context) {
        runCatching { LockGuardService.ensureRunning(app) }
        runCatching { KeeperService.start(app) }
        runCatching { com.focusguard.app.util.Heartbeat.touch(app, true) }

        runCatching { com.focusguard.app.service.MonitorService.ensureMonitoring(app, "guard-alarm") }
    }

    /** 读取并更新守护态连续失败次数；reset=true 时清零并返回 0。 */
    private fun guardFailStreak(app: Context, reset: Boolean): Int {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (reset) {
            if (prefs.getInt(KEY_GUARD_FAIL_STREAK, 0) != 0) {
                prefs.edit().putInt(KEY_GUARD_FAIL_STREAK, 0).apply()
            }
            return 0
        }
        val n = prefs.getInt(KEY_GUARD_FAIL_STREAK, 0) + 1
        prefs.edit().putInt(KEY_GUARD_FAIL_STREAK, n).apply()
        return n
    }

    /** 守护态恢复退避：10s → 30s → 60s → 5min 封顶；恢复健康后的下一拍立即清零。 */
    private fun guardBackoffMs(streak: Int): Long = when {
        streak <= 1 -> GUARD_RECOVERY_INTERVAL_MS
        streak == 2 -> 30_000L
        streak <= 4 -> 60_000L
        else -> 300_000L
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, LockGuardAlarmReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** 闹钟广播接收器：进程被杀后由系统拉活，重启守护并续环。 */
    class LockGuardAlarmReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            try {
                val appCtx = context.applicationContext
                val lockState = LockState(appCtx)
                val guardOn = com.focusguard.app.data.Settings(appCtx).guardEnabled

                // 锁机与守护都已结束 → 停止自续环（下次由服务重新注册）
                if (!lockState.isLocked && !guardOn) {
                    guardFailStreak(appCtx, reset = true)
                    runCatching { com.focusguard.app.util.SilentAudioKeepAlive.setActive(false) }
                    Log.d(TAG, "锁机与守护均已结束，自愈闹钟停止续环")
                    return
                }

                // 无障碍被 ROM 关闭后自动写回（需 WRITE_SECURE_SETTINGS；无权限时静默跳过）
                runCatching { com.focusguard.app.util.AccessibilityKeeper.ensure(appCtx) }

                // 闹钟发现守护服务不在（进程/服务被清理）：记一条中断诊断，恢复时在 onCreate 补耗时。
                // 只在本机已有心跳记录（说明之前确实在守护）时记，避免开机首拍误报。
                if (!LockGuardService.isRunning &&
                    com.focusguard.app.util.Heartbeat.read(appCtx) != null
                ) {
                    runCatching {
                        com.focusguard.app.util.LockRecoveryDiagnostics.onGuardDown(
                            appCtx, "自愈闹钟发现守护服务未运行"
                        )
                    }
                }

                // 守护中但未锁机：进程被划掉后由闹钟把检测链路拉回来。
                // 此前这里直接 return，守护态只剩同生共死的 :keeper 进程和 15 分钟一次的
                // WorkManager，划掉最近任务后监视会直接停掉。
                if (!lockState.isLocked) {
                    val healthy = com.focusguard.app.service.MonitorService.isRunning &&
                        com.focusguard.app.service.MonitorService.isLoopAlive()
                    if (healthy) {
                        // 健康时只续环：不重复拉起服务/恢复流程，避免每 30 秒白做一次
                        // startForegroundService 和权限检查；但要确保 LockGuardService
                        // 仍在——它负责计划锁机和应用封锁，丢了不能等 15 分钟的 WorkManager。
                        guardFailStreak(appCtx, reset = true)
                        runCatching { LockGuardService.ensureRunning(appCtx) }
                        schedule(appCtx, HEALTHY_INTERVAL_MS)
                    } else {
                        // 不健康时拉活；连续失败按 10s→30s→60s→5min 退避，
                        // 避免长期恢复不了（如用户一直不点录屏授权）时永久 10 秒唤醒。
                        val streak = guardFailStreak(appCtx, reset = false)
                        reviveMonitorGuard(appCtx)
                        schedule(appCtx, guardBackoffMs(streak))
                    }
                    return
                }
                // 暂停 / 番茄休息：不执法，但**必须继续续环**。
                // 此前这里直接 return，而暂停结束后没人再注册闹钟 ⇒ 本次锁机
                // 剩余时间彻底没有兜底（进程被杀就再也回不来）。
                if (!lockState.shouldBlockNow) {
                    LockGuardService.ensureRunning(appCtx)
                    schedule(appCtx, HEALTHY_INTERVAL_MS)
                    return
                }

                // 锁机仍在 → 确保守护服务活着（进程被杀后由闹钟拉活）
                LockGuardService.ensureRunning(appCtx)

                // 屏幕已熄灭：只保活不补防线。补防线会重建窗口、把屏幕点亮
                //（用户实测「息屏后自动亮屏」的根因之一）。亮屏后 guardTick /
                // 下一次巡检会重新把锁机页置顶。
                if (!com.focusguard.app.util.ScreenState.isInteractive(appCtx)) {
                    schedule(appCtx, HEALTHY_INTERVAL_MS)
                    return
                }

                // 防线在位性检查：悬浮窗丢了直接补挂（进程活着但窗口被系统清理）
                val overlayOk = com.focusguard.app.enforce.LockOverlayManager.isShowing
                val activityOk = com.focusguard.app.enforce.LockScreenActivity.foreground
                val challengeActive =
                    com.focusguard.app.enforce.UnlockChallengeActivity.active
                val friendUnlockActive =
                    com.focusguard.app.enforce.LockScreenActivity.friendUnlockActive
                val preferActivity =
                    com.focusguard.app.enhance.DhizukuEnhancer.isReadinessUnknown(appCtx) ||
                        com.focusguard.app.enhance.DhizukuEnhancer.shouldPreferActivity(appCtx)
                // LockTask 真正生效时防线是 Activity（系统锁死），不挂悬浮窗；
                // 未生效则必须悬浮窗兜底。
                val lockTaskOn = com.focusguard.app.enhance.LockTaskEnhancer.lockTaskActive
                if ((lockTaskOn || preferActivity) && !activityOk &&
                    !challengeActive && !friendUnlockActive
                ) {
                    if (preferActivity) {
                        com.focusguard.app.enhance.DhizukuEnhancer.warmUpAsync(appCtx)
                    }
                    Log.w(TAG, "自愈闹钟：Dhizuku/LockTask 路径防线丢失，拉起锁机 Activity")
                    com.focusguard.app.enforce.LockScreenActivity
                        .reassert(appCtx, forceActivity = true)
                } else if (!lockTaskOn && !preferActivity && !overlayOk && !activityOk &&
                    com.focusguard.app.enforce.LockOverlayManager.canShow(appCtx) &&
                    !challengeActive && !friendUnlockActive
                ) {
                    Log.w(TAG, "自愈闹钟：检测到防线丢失，立即补挂悬浮窗")
                    com.focusguard.app.enforce.LockOverlayManager.show(
                        context = appCtx,
                        lockState = lockState,
                        force = true,
                        onStartChallenge = {
                            com.focusguard.app.enforce.LockScreenActivity
                                .startChallengeFromOverlay(appCtx, LockState(appCtx))
                        },
                        onRequestPause = {
                            com.focusguard.app.enforce.LockScreenActivity
                                .showForPause(appCtx)
                        }
                    )
                }

                // 自适应间隔续环：健康 30s 探测，异常 5s 快速恢复
                val healthy = LockGuardService.isRunning && (overlayOk || activityOk)
                schedule(appCtx, if (healthy) HEALTHY_INTERVAL_MS else RECOVERY_INTERVAL_MS)
            } catch (e: Exception) {
                Log.w(TAG, "自愈闹钟处理异常：${e.message}")
            }
        }
    }
}
