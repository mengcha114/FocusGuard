package com.focusguard.app.enhance

import android.content.Context
import android.util.Log

/**
 * 卸载保护（自控承诺机制）。
 *
 * 从「开始守护」起启用卸载保护（Dhizuku setUninstallBlocked + 设备管理员提示 +
 * 无障碍拦截系统卸载界面），停止守护后**继续保持**，直到用户在设置最下方走完
 * 4 个挽留弹窗 + 5 道题确认卸载；只有走完流程才在 [releaseForUninstall] 里
 * 释放全部阻止卸载的措施并打开系统卸载窗口。
 *
 * 注意：没有 Dhizuku/Shizuku 时 setUninstallBlocked 不可用，系统卸载只能靠
 * 设备管理员与无障碍界面拦截增加摩擦，无法做到系统级禁止。
 */
object UninstallGuard {

    private const val TAG = "UninstallGuard"
    private const val PREFS = "focus_guard_uninstall"
    private const val KEY_PROTECTED = "protected"

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isProtected(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PROTECTED, false)

    /** 开始守护时调用：开启保护并尽量立刻施加 Dhizuku 卸载锁。 */
    @Synchronized
    fun enable(context: Context): Boolean {
        val app = context.applicationContext
        prefs(app).edit().putBoolean(KEY_PROTECTED, true).apply()
        return applyDhizuku(app)
    }

    /** 施加/重试 Dhizuku 卸载锁；没有 Dhizuku 授权时返回 false（不记错误）。 */
    @Synchronized
    fun applyDhizuku(context: Context): Boolean {
        val app = context.applicationContext
        return runCatching {
            val ready = DhizukuEnhancer.isReady() || DhizukuEnhancer.ensureReady(app)
            if (!ready) return@runCatching false
            // Android 11+：禁止对本应用「强行停止 / 清除数据」（Android 10 上该 API 不可用，返回 false）
            runCatching { DhizukuEnhancer.setUserControlDisabled(app, true) }
            if (runCatching { DhizukuEnhancer.isUninstallBlocked(app, app.packageName) }.getOrDefault(false)) {
                return@runCatching true
            }
            DhizukuEnhancer.setUninstallBlocked(app, app.packageName, true)
        }.getOrDefault(false)
    }

    /** 守护巡检（约 30s）调用：守护中确保保护已开启；已开启时重试 Dhizuku 卸载锁。不解除。 */
    fun onGuardTick(context: Context, guardEnabled: Boolean) {
        val app = context.applicationContext
        if (guardEnabled && !isProtected(app)) enable(app)
        if (isProtected(app)) applyDhizuku(app)
    }

    /**
     * 用户答完 5 道题确认卸载：释放全部阻止卸载的措施。
     * 这里只撤掉「阻止卸载」相关的锁与管理员，解冻应用/清记录由调用方做完整清理。
     */
    @Synchronized
    fun releaseForUninstall(context: Context) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean(KEY_PROTECTED, false).apply()
        runCatching {
            if (DhizukuEnhancer.isReady() || DhizukuEnhancer.ensureReady(app)) {
                DhizukuEnhancer.setUninstallBlocked(app, app.packageName, false)
                DhizukuEnhancer.setUserControlDisabled(app, false)
            }
        }.onFailure { Log.w(TAG, "解除 Dhizuku 卸载锁失败：${it.message}") }
        runCatching { AdminEnhancer.deactivate(app) }
            .onFailure { Log.w(TAG, "撤销设备管理员失败：${it.message}") }
    }
}
