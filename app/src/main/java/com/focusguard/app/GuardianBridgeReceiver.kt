package com.focusguard.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 独立守护端 APK（com.focusguard.app.guardian）的唤醒入口。
 *
 * 由签名权限 `com.focusguard.app.permission.GUARDIAN_BRIDGE` 保护：只有同一签名证书
 * （本仓库 CI 构建）的守护端可以发送；其它应用无法伪造广播拉起主软件进程。
 * 只在用户仍开启守护/锁机时响应，避免用户主动停止守护后被守护端反复拉起。
 */
class GuardianBridgeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_GUARDIAN_WAKE) return
        handleWake(context.applicationContext, "guardian-bridge")
    }

    companion object {
        private const val TAG = "GuardianBridge"
        const val ACTION_GUARDIAN_WAKE = "com.focusguard.app.action.GUARDIAN_WAKE"
        const val PERMISSION_GUARDIAN_BRIDGE = "com.focusguard.app.permission.GUARDIAN_BRIDGE"

        /** 守护端唤醒主软件：恢复守护服务/监测/无障碍；只在用户仍开启守护或锁机时生效。 */
        fun handleWake(app: Context, source: String) {
            val settings = com.focusguard.app.data.Settings(app)
            val locked = com.focusguard.app.data.LockState(app).isLocked
            if (!settings.guardEnabled && !locked) {
                Log.d(TAG, "收到守护端唤醒($source)，但当前未开启守护/锁机，忽略")
                return
            }
            Log.d(TAG, "收到守护端唤醒($source)，恢复守护链路")
            runCatching { com.focusguard.app.util.SelfHeal.onEntry(app, source) }
            runCatching { com.focusguard.app.service.MonitorService.ensureMonitoring(app, source) }
            runCatching { com.focusguard.app.service.LockGuardService.ensureRunning(app) }
            runCatching { com.focusguard.app.util.AccessibilityKeeper.ensure(app) }
        }
    }
}
