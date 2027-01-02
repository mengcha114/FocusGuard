package com.focusguard.app.guardian

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 主软件控制守护端启动/停止（签名权限保护，仅同签名主软件可发送）。 */
class GuardianControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_START -> {
                if (GuardianPrefs.serviceEnabled(context)) {
                    runCatching { GuardianService.start(context) }
                }
            }
            ACTION_STOP -> {
                runCatching { GuardianSilentAudio.setActive(false) }
                runCatching { GuardianWakeLock.release() }
                runCatching { GuardianService.stop(context) }
            }
        }
    }

    companion object {
        const val ACTION_START = "com.focusguard.app.guardian.action.START"
        const val ACTION_STOP = "com.focusguard.app.guardian.action.STOP"
        const val PERMISSION = "com.focusguard.app.guardian.permission.CONTROL"
    }
}
