package com.focusguard.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.focusguard.app.R
import com.focusguard.app.util.Heartbeat

/**
 * 双进程守护：独立 `:keeper` 进程。
 *
 * 锁机或守护期间运行（解锁且停止守护后停止）。
 * 每 5 秒看一次主进程心跳文件：超过 6 秒没更新（主进程被杀）就发广播，
 * 让主进程的 [KeeperReviveReceiver] 把锁机守护拉回来；主进程若还活着，广播也会触发一次自愈。
 *
 * 注意：系统「强行停止」会连同本进程一起停掉（且之后不再拉起），
 * 那种情况只有 Shizuku 外部看门狗能救；本服务负责的是普通杀后台/OOM 场景。
 */
class KeeperService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    private var unlockedTicks = 0

    private val ticker = object : Runnable {
        override fun run() {
            runCatching {
                val hb = Heartbeat.read(applicationContext)
                // 心跳明确说「已不锁机」（连续 2 次）→ 自己停掉；不再读跨进程 SharedPreferences
                // （另一个进程写的值本进程可能读到旧缓存，导致永不停或乱停）。
                if (hb != null && !hb.locked) {
                    unlockedTicks++
                    if (unlockedTicks >= 2) { stopSelf(); return }
                } else {
                    unlockedTicks = 0
                }
                // 时间基准是单调钟（Heartbeat.ageMs）；主进程被杀/重启后 age 超 30s 即判过期
                if (hb == null || Heartbeat.ageMs(hb) > 6_000L) {
                    sendBroadcast(
                        Intent(ACTION_KEEPER_REVIVE).setPackage(packageName)
                    )
                }
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    /** 返回一个 Binder，让主进程能用 BIND_IMPORTANT 绑定本服务、提高 :keeper 的 OOM 优先级。 */
    private val binder = Binder()
    override fun onBind(intent: Intent?): IBinder? = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafely()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 1_000L)
        return START_STICKY
    }

    private fun startForegroundSafely() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                nm?.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL, "双进程守护", NotificationManager.IMPORTANCE_MIN
                    )
                )
            }
            val n = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle("专注卫士")
                .setContentText("双进程守护运行中")
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFY_ID, n,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFY_ID, n)
            }
        }
    }

    /** 任务卡片被划掉：先发复活广播并用闹钟兜底（本进程可能马上被清）。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        runCatching { sendBroadcast(Intent(ACTION_KEEPER_REVIVE).setPackage(packageName)) }
        runCatching { LockGuardAlarm.schedule(applicationContext, 1_000L) }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    companion object {
        const val ACTION_KEEPER_REVIVE = "com.focusguard.app.action.KEEPER_REVIVE"
        private const val CHANNEL = "focus_guard_keeper"
        private const val NOTIFY_ID = 0x0F6B

        fun start(context: Context) {
            runCatching {
                val app = context.applicationContext
                val i = Intent(app, KeeperService::class.java)
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
            }
        }

        fun stop(context: Context) {
            runCatching {
                val app = context.applicationContext
                app.stopService(Intent(app, KeeperService::class.java))
            }
        }
    }
}

/** 主进程接收 :keeper 的复活请求（广播会把被杀的主进程拉起来）。 */
class KeeperReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        runCatching {
            com.focusguard.app.util.SelfHeal.onEntry(context, "keeper-revive")
            val app = context.applicationContext
            val ls = com.focusguard.app.data.LockState(app)
            val guardOn = com.focusguard.app.data.Settings(app).guardEnabled
            // 用当前真实状态写心跳（锁机 或 守护中）；之前默认写 locked=true 会让 :keeper 误判
            com.focusguard.app.util.Heartbeat.touch(app, ls.isLocked || guardOn)
            if (ls.isLocked) {
                com.focusguard.app.service.LockGuardService.start(app)
            } else if (guardOn) {
                // 守护态被 Keeper 拉回但检测链路不健康：无障碍优先恢复，
                // 共享屏幕模式才走后台授权界面（含节流）。
                runCatching {
                    com.focusguard.app.service.MonitorService.ensureMonitoring(app, "keeper-revive")
                }
            }
        }
    }
}
