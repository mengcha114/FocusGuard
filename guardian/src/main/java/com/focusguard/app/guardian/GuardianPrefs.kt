package com.focusguard.app.guardian

import android.content.Context

/** 守护端自己的配置（SharedPreferences），与主软件完全隔离。 */
object GuardianPrefs {

    private const val PREFS = "guardian_prefs"

    private fun p(c: Context) =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 后台隐藏：离开界面即从最近任务移除（默认关，保留卡片便于锁定防清理）。 */
    fun hideRecents(c: Context): Boolean = p(c).getBoolean("hide_recents", false)
    fun setHideRecents(c: Context, v: Boolean) = p(c).edit().putBoolean("hide_recents", v).apply()

    /** 静音音频保活（默认开）。 */
    fun silentAudio(c: Context): Boolean = p(c).getBoolean("silent_audio", true)
    fun setSilentAudio(c: Context, v: Boolean) = p(c).edit().putBoolean("silent_audio", v).apply()

    /** 守护期间保持唤醒（PARTIAL_WAKE_LOCK，默认开）。 */
    fun keepAwake(c: Context): Boolean = p(c).getBoolean("keep_awake", true)
    fun setKeepAwake(c: Context, v: Boolean) = p(c).edit().putBoolean("keep_awake", v).apply()

    /** 开机自启（默认开）。 */
    fun bootAutostart(c: Context): Boolean = p(c).getBoolean("boot_autostart", true)
    fun setBootAutostart(c: Context, v: Boolean) = p(c).edit().putBoolean("boot_autostart", v).apply()

    /** 守护端服务是否应由系统/被划掉后自动保持运行（用户点停止时置 false）。 */
    fun serviceEnabled(c: Context): Boolean = p(c).getBoolean("service_enabled", true)
    fun setServiceEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("service_enabled", v).apply()

    /** 最近一次唤醒主软件的尝试（用于界面显示/排查）。 */
    fun lastWakeAt(c: Context): Long = p(c).getLong("last_wake_at", 0L)
    fun lastWakePkg(c: Context): String = p(c).getString("last_wake_pkg", "").orEmpty()
    fun lastWakeResult(c: Context): String = p(c).getString("last_wake_result", "").orEmpty()
    fun setLastWakeResult(c: Context, at: Long, pkg: String, result: String) {
        p(c).edit()
            .putLong("last_wake_at", at)
            .putString("last_wake_pkg", pkg)
            .putString("last_wake_result", result)
            .apply()
    }

    /** 更新通道：关闭=正式版（GitHub Release / Gitee 备用），开启=测试版（GitHub ci-latest）。 */
    fun betaChannel(c: Context): Boolean = p(c).getBoolean("beta_channel", false)
    fun setBetaChannel(c: Context, v: Boolean) = p(c).edit().putBoolean("beta_channel", v).apply()

    /** 上次检测更新的时间（墙上时钟，毫秒），用于每日一次静默检测。 */
    fun lastUpdateCheckAt(c: Context): Long = p(c).getLong("last_update_check_at", 0L)
    fun setLastUpdateCheckAt(c: Context, v: Long) = p(c).edit().putLong("last_update_check_at", v).apply()

    /** 后台静默检测到的新版本信息（等用户打开界面时弹窗提示）。 */
    fun pendingUpdateTag(c: Context): String = p(c).getString("pending_update_tag", "").orEmpty()
    fun pendingUpdateNotes(c: Context): String = p(c).getString("pending_update_notes", "").orEmpty()
    fun pendingUpdateUrl(c: Context): String = p(c).getString("pending_update_url", "").orEmpty()
    fun pendingUpdatePage(c: Context): String = p(c).getString("pending_update_page", "").orEmpty()
    fun savePendingUpdate(c: Context, tag: String, notes: String, url: String, page: String) {
        p(c).edit()
            .putString("pending_update_tag", tag)
            .putString("pending_update_notes", notes)
            .putString("pending_update_url", url)
            .putString("pending_update_page", page)
            .apply()
    }
    fun clearPendingUpdate(c: Context) {
        p(c).edit()
            .remove("pending_update_tag")
            .remove("pending_update_notes")
            .remove("pending_update_url")
            .remove("pending_update_page")
            .apply()
    }
}
