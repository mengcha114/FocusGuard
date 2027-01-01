package com.focusguard.app.util

import android.content.Context
import android.util.Log

/**
 * 统一自愈入口：任何系统/用户入口重新拉起本进程时调用。
 *
 * 覆盖：应用冷启动、开机广播、WorkManager 看门狗、无障碍重新连接、
 * 闹钟接收器、外部看门狗拉起等。重复调用会被节流。
 *
 * 能力边界（重要）：系统「强行停止」后，闹钟/WorkManager/开机广播都不会再触发
 * （系统把应用标为 stopped），只有 Shizuku 外置看门狗能拉回；不要在这里假装能。
 */
object SelfHeal {

    private const val TAG = "SelfHeal"

    @Volatile
    private var lastAt = 0L

    /** 收尾/看门狗等重活只允许一个后台线程在做，避免多个入口同时发起 Shizuku/Dhizuku IPC。 */
    private val heavyBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    @JvmStatic
    fun onEntry(context: Context, reason: String) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastAt < 1500L) return
        lastAt = now
        runCatching {
            val lock = com.focusguard.app.data.LockState(app)
            val locked = lock.isLocked && lock.shouldBlockNow
            // 保活开关：锁机中 或 仍在守护（不再只限锁机，杀进程后也要能回来）
            val guardOn = runCatching {
                com.focusguard.app.data.Settings(app).guardEnabled
            }.getOrDefault(false)
            val active = lock.isLocked || guardOn
            Heartbeat.touch(app, active)
            if (lock.isLocked) {
                if (!com.focusguard.app.service.LockGuardService.isRunning) {
                    com.focusguard.app.service.LockGuardService.start(app)
                }
                com.focusguard.app.service.LockGuardAlarm.schedule(
                    app, com.focusguard.app.service.LockGuardAlarm.RECOVERY_INTERVAL_MS
                )
                Log.d(TAG, "自愈($reason)：锁机中 → 拉起 LockGuardService")
            }
            if (active) {
                // 双进程守护：锁机/守护期间让独立 :keeper 进程盯主进程心跳
                com.focusguard.app.service.KeeperService.start(app)
                // 跨进程自愈闹钟：进程被划掉后由 AlarmManager 拉起。
                // 守护态同样需要——否则只剩同生共死的 :keeper 和 15 分钟一次的 WorkManager。
                runCatching {
                    com.focusguard.app.service.LockGuardAlarm.ensureScheduled(
                        app, com.focusguard.app.service.LockGuardAlarm.RECOVERY_INTERVAL_MS
                    )
                }
            }
            // 重活一律放后台线程：Dhizuku/Shizuku 都是跨进程 Binder IPC，
            // 在 Application.onCreate / 广播 onReceive 主线程同步跑会卡黑屏（3.16.0 实测问题）。
            if (heavyBusy.compareAndSet(false, true)) {
                Thread {
                    try {
                        // 锁机结束但收尾没做完（进程中途被杀 / Shizuku 暂时不可用）→ 按账本继续清理
                        runCatching {
                            com.focusguard.app.enhance.LockPolicies.reconcileLockCleanup(app)
                        }.onFailure { Log.w(TAG, "收尾重试失败($reason)：${it.message}") }
                        if (active) {
                            // 无障碍被 ROM 杀掉后写回（需要 WRITE_SECURE_SETTINGS；走 Shizuku）：
                            // Shizuku 路径写回后，再兜底用 ContentResolver 直接写（DSH Go A11yKeeper 同款）
                            runCatching {
                                com.focusguard.app.enhance.ShizukuEnhancer.ensureAccessibility(app)
                            }
                            runCatching { AccessibilityKeeper.ensure(app) }
                            // 外置看门狗：被删/被杀后能重建
                            runCatching {
                                com.focusguard.app.util.GuardShellWatchdog.ensure(app)
                            }
                            // 守护态但监控服务没跑（进程被杀后）：无障碍优先恢复，录屏模式再申请授权
                            if (guardOn && !lock.isLocked) {
                                runCatching {
                                    com.focusguard.app.service.MonitorService.ensureMonitoring(app, "selfheal:$reason")
                                }
                            }
                        } else {
                            // 既没锁机也不在守护：清理残留的保活组件
                            runCatching { com.focusguard.app.util.SilentAudioKeepAlive.setActive(false) }
                            runCatching { com.focusguard.app.util.GuardShellWatchdog.stop(app) }
                            runCatching { com.focusguard.app.service.KeeperService.stop(app) }
                        }
                    } finally {
                        heavyBusy.set(false)
                    }
                }.start()
            }
            com.focusguard.app.service.GuardWatchdogWorker.schedule(app)
        }.onFailure { Log.w(TAG, "自愈失败($reason)：${it.message}") }
    }
}
