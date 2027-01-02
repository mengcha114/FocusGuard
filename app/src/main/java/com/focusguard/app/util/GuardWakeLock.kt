package com.focusguard.app.util

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * 守护期间的短时 CPU 唤醒锁。
 *
 * 前台服务只保证进程优先级，不保证 CPU 不休眠：熄屏进入 Doze 后，协程的
 * `delay()`、检测循环、300ms 巡检都会被推迟，表现为"后台检测不稳定"。
 * 这里在守护中或锁机中持一个 PARTIAL_WAKE_LOCK，让检测/巡检按计划执行；
 * **只按需持有，带超时，停止守护/退出锁机后立即释放**，不常驻整机生命周期。
 *
 * 借用 DSH Go 的 `DemandWakeLock` 思路，但 FocusGuard 的检测本身就是持续任务，
 * 因此这里按守护状态持有、每 5 分钟续期一次（超时 10 分钟），避免进程被杀后
 * 唤醒锁无限残留（进程死亡系统会自动释放；但正常停止时仍显式 release）。
 */
object GuardWakeLock {

    private const val TAG = "GuardWakeLock"
    private const val WAKE_TAG = "focusguard:guard"

    /** 单次持有上限；守护中每 5 分钟续期一次，不依赖无限 timeout。 */
    private const val TIMEOUT_MS = 10 * 60 * 1000L
    private const val RENEW_AFTER_MS = 5 * 60 * 1000L

    private var lock: PowerManager.WakeLock? = null
    private var renewAtMs: Long = 0L

    @Volatile
    private var held: Boolean = false

    fun isHeld(): Boolean = held

    /**
     * 守护巡检 / 检测启动时调用：active=true 获取或续期，false 立即释放。
     * 幂等；失败只记日志，不影响主流程。
     */
    @Synchronized
    fun update(context: Context, active: Boolean) {
        if (!active) {
            release()
            return
        }
        val now = SystemClock.elapsedRealtime()
        val current = lock
        if (current != null && current.isHeld && now < renewAtMs) return
        try {
            if (current != null) {
                // 旧锁到期前主动释放再重新获取，避免超时后静默失效。
                runCatching { current.release() }
            }
            val pm = context.applicationContext
                .getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm == null) {
                lock = null
                held = false
                return
            }
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
                setReferenceCounted(false)
            }
            wl.acquire(TIMEOUT_MS)
            lock = wl
            renewAtMs = now + RENEW_AFTER_MS
            held = true
            Log.d(TAG, "守护唤醒锁已获取（${TIMEOUT_MS / 60_000} 分钟超时，守护中自动续期）")
        } catch (t: Throwable) {
            lock = null
            held = false
            Log.w(TAG, "获取守护唤醒锁失败：${t.message}")
        }
    }

    @Synchronized
    fun release() {
        val current = lock
        lock = null
        renewAtMs = 0L
        val wasHeld = held
        held = false
        if (current != null) {
            runCatching { current.release() }
            if (wasHeld) Log.d(TAG, "守护唤醒锁已释放")
        }
    }
}
