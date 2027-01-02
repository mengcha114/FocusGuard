package com.focusguard.app.guardian

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.focusguard.app.guardian.enhance.DhizukuEnhancer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 独立守护端前台服务：每约 10 秒检查主软件（学段版/通用版）：
 * 1. 有 Dhizuku 授权时解除主软件的 suspend / hide；
 * 2. 有 Shizuku 时 pidof 判活，不在则 am start-foreground-service 拉起主软件锁机守护服务；
 * 3. 无论有没有 Shizuku，都发送签名权限保护的广播，让主软件 SelfHeal/ensureMonitoring/ensureRunning。
 *
 * 注意：Android 10 上被「强行停止」的应用任何普通/守护方式都无法自动拉起（系统机制），
 * 界面与说明中已注明。
 */
class GuardianService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var tickCount = 0

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(buildNotification("守护端已启动，准备检查目标"))
        isRunning = true
        applyKeepAlive()
        ensureLoop()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        loopJob?.cancel()
        loopJob = null
        scope.cancel()
        runCatching { GuardianSilentAudio.setActive(false) }
        runCatching { GuardianWakeLock.release() }
        super.onDestroy()
    }

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            while (isActive) {
                runCatching { tick() }
                    .onFailure { Log.w(TAG, "守护循环异常：${it.message}") }
                delay(LOOP_INTERVAL_MS)
            }
        }
    }

    private fun tick() {
        tickCount++
        applyKeepAlive()

        // Dhizuku：解除主软件的 suspend / hide（不存在的包调用会返回失败，无害）
        val dzReady = if (tickCount == 1 || tickCount % 3 == 0) {
            runCatching { DhizukuEnhancer.ensureReady(this) }.getOrDefault(false)
        } else {
            DhizukuEnhancer.isReady()
        }
        if (dzReady) {
            TARGETS.forEach { pkg ->
                runCatching { DhizukuEnhancer.setPackagesSuspended(this, listOf(pkg), false) }
                runCatching { DhizukuEnhancer.setApplicationHidden(this, listOf(pkg), false) }
            }
        }

        val installed = installedTargets()
        val shizukuReady = GuardianShizuku.isReady()
        installed.forEach { pkg ->
            if (shizukuReady) {
                val out = GuardianShizuku.runForOutput("pidof", pkg, timeoutMs = 2_000L)
                val running = !out.isNullOrBlank() &&
                    out.trim().split(Regex("\\s+")).any { s -> s.isNotEmpty() && s.all(Char::isDigit) }
                if (!running) {
                    // LockGuardService 已导出且要求 DUMP 权限，shell 身份可以拉起
                    GuardianShizuku.runForOutput(
                        "am", "start-foreground-service", "--user", "0",
                        "-n", "$pkg/com.focusguard.app.service.LockGuardService",
                        timeoutMs = 3_000L
                    )
                }
            }
            sendBridge(pkg)
        }

        val names = installed.joinToString("+") { if (it.endsWith(".general")) "通用版" else "学段版" }
        val text = if (installed.isEmpty()) {
            "未检测到主软件（学段版/通用版）"
        } else {
            "守护中 · 目标：$names · 每 10 秒检查"
        }
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.notify(NOTIFY_ID, buildNotification(text))
        }

        // 每天一次静默检测更新：发现新版本只提示（通知 + 等用户打开界面弹窗），绝不自动下载/安装
        if (GuardianUpdateChecker.shouldAutoCheck(this)) {
            GuardianPrefs.setLastUpdateCheckAt(this, System.currentTimeMillis())
            runCatching { GuardianUpdateChecker.check(GuardianPrefs.betaChannel(this)) }
                .onSuccess { info ->
                    if (info != null) {
                        GuardianPrefs.savePendingUpdate(this, info.tag, info.notes, info.downloadUrl, info.pageUrl)
                        notifyUpdate(info)
                    }
                }
                .onFailure { Log.d(TAG, "静默检测更新失败：${it.message}") }
        }
    }

    private fun notifyUpdate(info: GuardianUpdateChecker.UpdateInfo) {
        runCatching {
            val pi = android.app.PendingIntent.getActivity(
                this,
                1,
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(this, CHANNEL_UPDATE)
                .setSmallIcon(R.drawable.ic_stat_guardian)
                .setContentTitle("守护端有新版本 ${info.tag}")
                .setContentText("点击查看更新说明（不会自动安装）")
                .setStyle(Notification.BigTextStyle().bigText(info.notes.ifBlank { "点击查看更新说明" }))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.notify(NOTIFY_UPDATE_ID, n)
        }
    }

    private fun applyKeepAlive() {
        runCatching { GuardianSilentAudio.setActive(GuardianPrefs.silentAudio(this)) }
        runCatching { GuardianWakeLock.update(this, GuardianPrefs.keepAwake(this)) }
    }

    private fun installedTargets(): List<String> = TARGETS.filter { pkg ->
        runCatching { packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
    }

    private fun sendBridge(pkg: String) {
        runCatching {
            val intent = Intent(ACTION_WAKE).apply {
                setComponent(ComponentName(pkg, BRIDGE_RECEIVER_CLASS))
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra("from", "guardian")
            }
            sendBroadcast(intent)
        }.onFailure { Log.w(TAG, "发送唤醒广播失败($pkg)：${it.message}") }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL, "守护端运行状态", NotificationManager.IMPORTANCE_LOW
                )
            )
            nm?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_UPDATE, "守护端更新提示", NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_guardian)
            .setContentTitle("专注卫士守护端")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFY_ID, notification)
        }
    }

    companion object {
        private const val TAG = "GuardianService"
        private const val CHANNEL = "guardian_service"
        private const val CHANNEL_UPDATE = "guardian_update"
        private const val NOTIFY_ID = 0x4744
        private const val NOTIFY_UPDATE_ID = 0x4745
        private const val LOOP_INTERVAL_MS = 10_000L

        const val ACTION_START = "com.focusguard.app.guardian.action.START"
        const val ACTION_REFRESH = "com.focusguard.app.guardian.action.REFRESH"
        const val ACTION_STOP = "com.focusguard.app.guardian.action.STOP"

        const val ACTION_WAKE = "com.focusguard.app.action.GUARDIAN_WAKE"
        const val BRIDGE_RECEIVER_CLASS = "com.focusguard.app.GuardianBridgeReceiver"

        val TARGETS = listOf("com.focusguard.app", "com.focusguard.app.general")

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val app = context.applicationContext
            val i = Intent(app, GuardianService::class.java).apply { action = ACTION_START }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(i)
                else app.startService(i)
            }
        }

        fun refresh(context: Context) {
            val app = context.applicationContext
            if (!isRunning) return
            runCatching {
                app.startService(Intent(app, GuardianService::class.java).apply { action = ACTION_REFRESH })
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching {
                app.startService(Intent(app, GuardianService::class.java).apply { action = ACTION_STOP })
            }
        }
    }
}
