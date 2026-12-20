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

    @JvmStatic
    fun onEntry(context: Context, reason: String) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastAt < 1500L) return
        lastAt = now
        runCatching {
            val lock = com.focusguard.app.data.LockState(app)
            val locked = lock.isLocked && lock.shouldBlockNow
            Heartbeat.touch(app, locked)
            // 锁机结束但收尾没做完（进程中途被杀 / Shizuku 暂时不可用）→ 按账本继续清理
            runCatching { com.focusguard.app.enhance.LockPolicies.reconcileLockCleanup(app) }
            if (locked) {
                // 双进程守护：锁机期间让独立 :keeper 进程盯主进程心跳
                com.focusguard.app.service.KeeperService.start(app)
                if (!com.focusguard.app.service.LockGuardService.isRunning) {
                    com.focusguard.app.service.LockGuardService.start(app)
                }
                com.focusguard.app.service.LockGuardAlarm.schedule(
                    app, com.focusguard.app.service.LockGuardAlarm.RECOVERY_INTERVAL_MS
                )
                if (com.focusguard.app.enhance.ShizukuEnhancer.isReady()) {
                    runCatching {
                        com.focusguard.app.enhance.ShizukuEnhancer.ensureAccessibility(app)
                    }
                    // 外置看门狗：被删/被杀后能重建
                    runCatching {
                        com.focusguard.app.util.GuardShellWatchdog.ensure(app)
                    }
                }
                Log.d(TAG, "自愈($reason)：锁机中 → 拉起 LockGuardService / 补无障碍")
            }
            com.focusguard.app.service.GuardWatchdogWorker.schedule(app)
        }.onFailure { Log.w(TAG, "自愈失败($reason)：${it.message}") }
    }
}
