package com.focusguard.app

import android.app.Activity
import android.os.Bundle

/**
 * 无 Shizuku 时由守护端（需悬浮窗权限，可从后台启动 Activity）拉起的透明唤醒页：
 * 只触发 [GuardianBridgeReceiver.handleWake] 后立即结束，不显示界面。
 * 只有主软件仍处于守护/锁机状态时才会恢复守护，不会产生可见界面。
 */
class GuardianWakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { GuardianBridgeReceiver.handleWake(applicationContext, "guardian-activity") }
        finish()
    }
}
