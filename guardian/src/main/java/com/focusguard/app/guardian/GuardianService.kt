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

    /** 被划掉最近任务时若用户没主动停止，立即重新拉起自身（系统可能随后清进程，START_STICKY 兜底）。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (GuardianPrefs.serviceEnabled(this)) {
            runCatching { start(applicationContext) }
        }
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
        // 有 Shizuku 时：每 ~30 秒补回主软件被系统/清理工具撤掉的权限（使用情况、悬浮窗、
        // 后台/待机白名单、电池白名单、通知、WRITE_SECURE_SETTINGS、无障碍写回）
        if (shizukuReady && tickCount % 3 == 0) {
            TARGETS.forEach { pkg ->
                if (pkg in installed) runCatching { restoreMainPermissions(pkg) }
            }
        }
        installed.forEach { pkg ->
            if (shizukuReady) {
                val out = GuardianShizuku.runForOutput("pidof", pkg, timeoutMs = 2_000L)
                val running = !out.isNullOrBlank() &&
                    out.trim().split(Regex("\\s+")).any { s -> s.isNotEmpty() && s.all(Char::isDigit) }
                if (!running) {
                    // 1) 尝试拉起 LockGuardService；1 秒后进程仍不在 → 2) 用 shell 身份直接拉起主界面
                    // （shell 的 am start 可拉起处于 stopped 状态的应用；广播可能因 stopped 收不到）
                    GuardianShizuku.runForOutput(
                        "sh", "-c",
                        "am start-foreground-service --user 0 -n $pkg/com.focusguard.app.service.LockGuardService >/dev/null 2>&1; " +
                            "sleep 1; pidof $pkg >/dev/null 2>&1 || am start -n $pkg/com.focusguard.app.MainActivity >/dev/null 2>&1",
                        timeoutMs = 6_000L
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
                .setContentTitle("软件更新")
                .setContentText("发现新版本 ${info.tag}")
                .setShowWhen(false)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.notify(NOTIFY_UPDATE_ID, n)
        }
    }

    /** 用 Shizuku shell 补回主软件被撤掉的权限（不改变用户配置，只恢复守护所需权限）。 */
    private fun restoreMainPermissions(pkg: String) {
        val a11y = "$pkg/com.focusguard.app.access.GuardAccessibilityService"
        val cmd =
            "pm enable $pkg >/dev/null 2>&1; " +
                "pm unsuspend --user 0 $pkg >/dev/null 2>&1; " +
                "pm unhide $pkg >/dev/null 2>&1; " +
                "appops set $pkg GET_USAGE_STATS allow >/dev/null 2>&1; " +
                "appops set $pkg SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; " +
                "cmd appops set $pkg RUN_IN_BACKGROUND allow >/dev/null 2>&1; " +
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; " +
                "am set-standby-bucket $pkg active >/dev/null 2>&1; " +
                "dumpsys deviceidle whitelist +$pkg >/dev/null 2>&1; " +
                "pm grant $pkg android.permission.POST_NOTIFICATIONS >/dev/null 2>&1; " +
                "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1; " +
                "cur=\$(settings get secure enabled_accessibility_services 2>/dev/null); " +
                "case \"\$cur\" in *GuardAccessibilityService*) ;; *) " +
                "if [ \"\$cur\" = \"null\" ] || [ -z \"\$cur\" ]; then " +
                "settings put secure enabled_accessibility_services '$a11y'; " +
                "else settings put secure enabled_accessibility_services \"\$cur:$a11y\"; fi; " +
                "settings put secure accessibility_enabled 1;; esac"
        GuardianShizuku.runForOutput("sh", "-c", cmd, timeoutMs = 6_000L)
    }

    private fun applyKeepAlive() {
        runCatching { GuardianSilentAudio.setActive(GuardianPrefs.silentAudio(this)) }
        runCatching { GuardianWakeLock.update(this, GuardianPrefs.keepAwake(this)) }
    }

    private fun installedTargets(): List<String> = TARGETS.filter { pkg ->
        runCatching { packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
    }

    private fun sendBridge(pkg: String) {
        // 通道 1：签名权限广播
        runCatching {
            val intent = Intent(ACTION_WAKE).apply {
                setComponent(ComponentName(pkg, BRIDGE_RECEIVER_CLASS))
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra("from", "guardian")
            }
            sendBroadcast(intent)
        }.onFailure { Log.w(TAG, "发送唤醒广播失败($pkg)：${it.message}") }
        // 通道 2（无 Shizuku 时同样可用）：调用主软件导出 ContentProvider 拉起进程（内部校验同签名）
        val providerOk = runCatching {
            val b = contentResolver.call(
                android.net.Uri.parse("content://$pkg.guardianwake"),
                "wake", null, null
            )
            b != null && b.getBoolean("ok", false)
        }.getOrDefault(false)
        var channel = "广播+Provider"
        if (!providerOk) {
            // 通道 3：守护端有悬浮窗权限时，可从后台直接拉起主软件透明唤醒页
            val canOverlay = runCatching {
                android.provider.Settings.canDrawOverlays(this)
            }.getOrDefault(false)
            channel = if (canOverlay) {
                val started = runCatching {
                    startActivity(
                        Intent().setComponent(ComponentName(pkg, "com.focusguard.app.GuardianWakeActivity"))
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                            )
                    )
                    true
                }.getOrDefault(false)
                if (started) "广播+Provider失败→Activity" else "广播+Provider+Activity均失败"
            } else {
                "广播+Provider失败(无悬浮窗权限)"
            }
        }
        GuardianPrefs.setLastWakeResult(this, System.currentTimeMillis(), pkg, channel)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL, "后台服务", NotificationManager.IMPORTANCE_MIN
                )
            )
            nm?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_UPDATE, "软件更新", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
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
        // 通知保持低调：中性标题、不显示内容/时间、静音、仅折叠显示
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_guardian)
            .setContentTitle("系统服务")
            .setContentText("运行中")
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_SECRET)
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
            GuardianPrefs.setServiceEnabled(app, true)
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
            GuardianPrefs.setServiceEnabled(app, false)
            runCatching {
                app.startService(Intent(app, GuardianService::class.java).apply { action = ACTION_STOP })
            }
        }
    }
}
