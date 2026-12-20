package com.focusguard.app.util

import android.content.Context
import android.content.Intent
import android.util.Log
import com.focusguard.app.MainActivity
import com.focusguard.app.data.LockState
import com.focusguard.app.data.Settings
import com.focusguard.app.service.MonitorService

/**
 * 录屏授权恢复：进程被杀 / 服务重建后 MediaProjection 授权必然丢失，
 * 需要重新走一次系统授权框（无障碍可代点「立即开始」）。
 *
 * 触发条件：用户仍想守护（guardEnabled）、开启了「自动点允许」、有 API Key、
 * 不在锁机中（避免授权框浮在锁机页上）、有悬浮窗权限（后台拉起 Activity 的硬性条件）、
 * 当前没有监控服务在跑。节流：60 秒一次、每小时最多 3 次，避免反复弹框。
 */
object ProjectionRecovery {

    private const val TAG = "ProjectionRecovery"

    /** 尝试拉起 MainActivity 去重新申请录屏授权；返回是否真的发起了。 */
    fun maybeRestore(context: Context): Boolean {
        val app = context.applicationContext
        val s = Settings(app)
        if (!s.guardEnabled) return false
        if (!s.autoGrantProjection) {
            Log.w(TAG, "未开启「自动点允许」，不主动拉起录屏授权")
            return false
        }
        if (s.apiKey.isBlank()) return false
        if (LockState(app).isLocked) {
            Log.w(TAG, "锁机中不自动拉起录屏授权框")
            return false
        }
        if (MonitorService.isRunning) return false
        if (!PermissionChecker.canDrawOverlays(app)) {
            Log.w(TAG, "缺少悬浮窗权限，无法后台拉起录屏授权")
            return false
        }
        val now = System.currentTimeMillis()
        if (now - s.projectionRestoreAt < 60_000L) return false
        if (now - s.projectionRestoreWindow > 60 * 60 * 1000L) {
            s.projectionRestoreWindow = now
            s.projectionRestoreCount = 0
        }
        if (s.projectionRestoreCount >= 3) {
            Log.w(TAG, "一小时内已自动恢复 3 次，改为通知提醒")
            return false
        }
        s.projectionRestoreAt = now
        s.projectionRestoreCount += 1
        Log.w(TAG, "录屏授权丢失，尝试自动恢复（本小时第 ${s.projectionRestoreCount} 次）")
        return runCatching {
            app.startActivity(
                Intent(app, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                    putExtra(MainActivity.EXTRA_RESTORE_PROJECTION, true)
                }
            )
            true
        }.onFailure { Log.w(TAG, "拉起录屏授权界面失败：${it.message}") }.getOrDefault(false)
    }
}
