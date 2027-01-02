package com.focusguard.app

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder

/**
 * 守护端用 BIND_AUTO_CREATE | BIND_IMPORTANT 绑定的服务。
 *
 * 只要守护端进程活着并保持绑定，系统就会把本应用视为有活跃绑定客户端：
 * 划掉最近任务/进程被回收后，系统会为了绑定重建本应用进程并回调 onCreate/onBind，
 * 这里立刻调用 [GuardianBridgeReceiver.handleWake] 恢复守护服务与监测。
 * 不需要 Shizuku；签名权限保护只允许同签名守护端绑定。
 */
class GuardianBindService : Service() {

    private val binder = Binder()

    override fun onCreate() {
        super.onCreate()
        runCatching {
            GuardianBridgeReceiver.handleWake(applicationContext, "guardian-bind")
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
}
