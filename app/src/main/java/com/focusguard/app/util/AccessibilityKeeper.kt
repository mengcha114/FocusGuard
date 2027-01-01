package com.focusguard.app.util

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.focusguard.app.access.GuardAccessibilityService

/**
 * 无障碍服务被系统关闭后的自动写回。
 *
 * 华为/荣耀等 ROM 在清理后台进程后会把该应用的无障碍开关一起关掉（服务从
 * enabled_accessibility_services 移除或总开关被置 0）。普通应用没有权限改回去；
 * 参考 DSH Go 的 A11yKeeper，只要持有 WRITE_SECURE_SETTINGS（一次性
 * `adb shell pm grant com.focusguard.app android.permission.WRITE_SECURE_SETTINGS`，
 * 或 Shizuku 授权后由 ShizukuEnhancer 自动 pm grant），就能在守护中/锁机中自动写回。
 *
 * 只追加/保留自己的服务项，不动其它无障碍服务与顺序；带 5s→10s→…→10min 退避，
 * 避免和系统或用户手动开关打架。
 */
object AccessibilityKeeper {

    private const val TAG = "AccessibilityKeeper"
    private const val PREFS = "focus_guard_a11y_keeper"
    private const val KEY_NEXT_AT = "next_at_elapsed"
    private const val KEY_WRITES = "writes"
    private const val KEY_CONNECTED_SINCE = "connected_since_elapsed"

    private const val FIRST_WAIT_MS = 5_000L
    private const val MAX_WAIT_MS = 10 * 60_000L
    private const val STABLE_MS = 60_000L

    /** 返回本次是否真的写回了无障碍设置。 */
    @Synchronized
    fun ensure(context: Context): Boolean {
        val app = context.applicationContext
        val want = runCatching {
            com.focusguard.app.data.Settings(app).guardEnabled ||
                com.focusguard.app.data.LockState(app).isLocked
        }.getOrDefault(false)
        if (!want) return false

        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 用墙上时钟而不是 elapsedRealtime：后者重启后归零，持久化的 nextAt 会远大于
        // 当前开机时间，导致重启后长期跳过写回（白桦复核指出的问题）。
        val now = System.currentTimeMillis()

        // 已连接：稳定 60 秒后清零退避，下次掉线重新从 5 秒开始
        if (GuardAccessibilityService.instance != null) {
            val since = prefs.getLong(KEY_CONNECTED_SINCE, 0L)
            if (since == 0L || since > now) {
                prefs.edit().putLong(KEY_CONNECTED_SINCE, now).apply()
            } else if (now - since >= STABLE_MS && prefs.getInt(KEY_WRITES, 0) != 0) {
                prefs.edit().putInt(KEY_WRITES, 0).remove(KEY_NEXT_AT).apply()
            }
            return false
        }
        prefs.edit().remove(KEY_CONNECTED_SINCE).apply()

        val granted = app.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return false

        // 系统时间被大幅回拨时，不让旧的 nextAt 把写回卡死超过一个最大退避周期
        val nextAt = prefs.getLong(KEY_NEXT_AT, 0L)
        if (nextAt - now > MAX_WAIT_MS) {
            prefs.edit().remove(KEY_NEXT_AT).apply()
        } else if (now < nextAt) {
            return false
        }

        val component = ComponentName(app, GuardAccessibilityService::class.java)
        val names = setOf(component.flattenToString(), component.flattenToShortString())
        val current = runCatching {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        val entries = current.split(':').map { it.trim() }.filter { it.isNotEmpty() }
        val listed = entries.any { e -> names.any { it.equals(e, true) } }

        val ok = runCatching {
            if (!listed) {
                val updated = (entries + component.flattenToShortString()).joinToString(":")
                Settings.Secure.putString(
                    app.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    updated
                )
            }
            // 系统清理进程时也可能只把总开关置 0（列表里还在），这里一并恢复
            Settings.Secure.putInt(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            val after = Settings.Secure.getString(
                app.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            after.split(':').any { e -> names.any { it.equals(e.trim(), true) } }
        }.onFailure { Log.w(TAG, "无障碍写回异常：${it.message}") }.getOrDefault(false)

        val writes = (prefs.getInt(KEY_WRITES, 0) + 1).coerceAtMost(8)
        val wait = minOf(FIRST_WAIT_MS shl (writes - 1).coerceIn(0, 7), MAX_WAIT_MS)
        prefs.edit().putInt(KEY_WRITES, writes).putLong(KEY_NEXT_AT, now + wait).apply()
        Log.w(
            TAG,
            if (ok) "无障碍已被系统关闭，已写回并等待重绑（第 $writes 次，${wait / 1000}s 后再试）"
            else "无障碍写回未确认（第 $writes 次，${wait / 1000}s 后再试）"
        )
        return ok
    }
}
