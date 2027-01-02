package com.focusguard.app.guardian

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 主软件卸载前通知守护端停止（签名权限保护，仅同签名主软件可发送）。 */
class GuardianControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_STOP) return
        runCatching { GuardianSilentAudio.setActive(false) }
        runCatching { GuardianWakeLock.release() }
        runCatching { GuardianService.stop(context) }
    }

    companion object {
        const val ACTION_STOP = "com.focusguard.app.guardian.action.STOP"
        const val PERMISSION = "com.focusguard.app.guardian.permission.CONTROL"
    }
}
