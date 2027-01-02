package com.focusguard.app.guardian

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder

/**
 * 主软件用 BIND_AUTO_CREATE | BIND_IMPORTANT 绑定的锚点服务（签名权限保护）。
 * 只要主软件在守护，绑定存在；守护端进程被清理后系统会重建守护端进程并回调这里，
 * 立刻启动守护端前台服务，实现「主软件拉起守护端」的相互保活。
 */
class GuardianAnchorService : Service() {
    private val binder = Binder()

    override fun onCreate() {
        super.onCreate()
        runCatching {
            if (GuardianPrefs.serviceEnabled(applicationContext)) {
                GuardianService.start(applicationContext)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
}
