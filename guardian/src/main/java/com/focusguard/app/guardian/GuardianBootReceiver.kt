package com.focusguard.app.guardian

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机 / 更新后按「开机自启」开关拉起守护端前台服务。 */
class GuardianBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        if (!GuardianPrefs.bootAutostart(context)) return
        if (!GuardianPrefs.serviceEnabled(context)) return
        runCatching { GuardianService.start(context) }
    }
}
