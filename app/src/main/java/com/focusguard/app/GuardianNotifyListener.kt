package com.focusguard.app

import android.content.ComponentName
import android.service.notification.NotificationListenerService

/**
 * 通知使用权监听服务：系统会绑定已启用的监听服务；进程被杀后系统通常会重建进程并回调
 * onListenerConnected，借此调用 handleWake 恢复守护（与无障碍服务互补的免 Shizuku 重启入口）。
 */
class GuardianNotifyListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            GuardianBridgeReceiver.handleWake(applicationContext, "notify-listener")
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        runCatching {
            requestRebind(ComponentName(this, GuardianNotifyListener::class.java))
        }
    }
}
