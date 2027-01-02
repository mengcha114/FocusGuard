package com.focusguard.app.guardian

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/** 守护期间短时唤醒锁：10 分钟超时、每 5 分钟续期，关闭开关或服务停止立即释放。 */
object GuardianWakeLock {

    private const val TAG = "GuardianWakeLock"
    private const val WAKE_TAG = "focusguard:guardian"
    private const val TIMEOUT_MS = 10 * 60 * 1000L
    private const val RENEW_AFTER_MS = 5 * 60 * 1000L

    private var lock: PowerManager.WakeLock? = null
    private var renewAtMs: Long = 0L
    @Volatile private var held = false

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
            if (current != null) runCatching { current.release() }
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
            Log.d(TAG, "守护唤醒锁已获取")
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
        held = false
        if (current != null) runCatching { current.release() }
    }
}
