package com.focusguard.app.guardian

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val connections = ConcurrentHashMap<String, ServiceConnection>()
    private val boundPkgs = ConcurrentHashMap<String, Boolean>()
    private val bindingRequested = ConcurrentHashMap<String, Boolean>()
    private val cachedServicePi = ConcurrentHashMap<String, PendingIntent>()
    private val cachedActivityPi = ConcurrentHashMap<String, PendingIntent>()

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
        runCatching {
            connections.values.forEach { conn -> runCatching { unbindService(conn) } }
            connections.clear()
            boundPkgs.clear()
            bindingRequested.clear()
        }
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
            ensureBound(pkg)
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

    /**
     * 绑定主软件的 GuardianBindService（BIND_AUTO_CREATE|BIND_IMPORTANT）：
     * 绑定存在时系统会保留/重建主软件进程，主软件被杀后系统自动拉起并回调 onCreate→handleWake。
     * 回调在主线程，必须 post 到主线程执行 bindService/unbindService。
     */
    private fun ensureBound(pkg: String) {
        mainHandler.post {
            if (boundPkgs[pkg] == true || bindingRequested[pkg] == true) return@post
            val conn = connections.getOrPut(pkg) {
                object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        boundPkgs[pkg] = true
                        bindingRequested[pkg] = false
                        Log.d(TAG, "已绑定主软件守护服务：$pkg")
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        boundPkgs[pkg] = false
                        Log.w(TAG, "主软件绑定断开（进程可能被杀）：$pkg")
                        // 系统通常会为遗留绑定自动重连；同时立即尝试其它唤醒通道
                        Thread { runCatching { sendBridge(pkg) } }.start()
                    }

                    override fun onBindingDied(name: ComponentName?) {
                        boundPkgs[pkg] = false
                        bindingRequested[pkg] = false
                        connections.remove(pkg)?.let { c -> runCatching { unbindService(c) } }
                    }

                    override fun onNullBinding(name: ComponentName?) {
                        boundPkgs[pkg] = false
                        bindingRequested[pkg] = false
                        connections.remove(pkg)
                    }
                }
            }
            bindingRequested[pkg] = true
            val ok = runCatching {
                bindService(
                    Intent().setComponent(ComponentName(pkg, BIND_SERVICE_CLASS)),
                    conn,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
                )
            }.getOrDefault(false)
            if (!ok) {
                bindingRequested[pkg] = false
                boundPkgs[pkg] = false
                connections.remove(pkg)
                Log.d(TAG, "绑定主软件失败（不可绑定/未安装）：$pkg")
            }
        }
    }

    private fun sendBridge(pkg: String) {
        val errs = StringBuilder()
        // 通道 1：签名权限广播（无法确认送达，失败仅记录异常）
        runCatching {
            val intent = Intent(ACTION_WAKE).apply {
                setComponent(ComponentName(pkg, BRIDGE_RECEIVER_CLASS))
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra("from", "guardian")
            }
            sendBroadcast(intent)
        }.onFailure { errs.append("广播:${it.javaClass.simpleName}; ") }

        // 通道 2：ContentProvider（无 Shizuku 可用；内部校验同签名），同时取回 PendingIntent 缓存
        var providerOk = false
        runCatching {
            val b = contentResolver.call(
                android.net.Uri.parse("content://$pkg.guardianwake"),
                "wake", null, null
            )
            providerOk = b != null && b.getBoolean("ok", false)
            if (b != null) {
                (b.getParcelable<PendingIntent>("servicePi"))?.let { cachedServicePi[pkg] = it }
                (b.getParcelable<PendingIntent>("activityPi"))?.let { cachedActivityPi[pkg] = it }
            }
        }.onFailure { errs.append("Provider:${it.javaClass.simpleName}:${it.message}; ") }

        var channel: String
        if (providerOk) {
            channel = "Provider成功"
        } else {
            // 通道 3：之前从主软件拿到的 PendingIntent（以主软件身份启动自己的前台服务/界面）
            var piOk = false
            cachedServicePi[pkg]?.let { pi ->
                runCatching { pi.send(); piOk = true }.onFailure {
                    errs.append("ServicePI:${it.javaClass.simpleName}; ")
                }
            }
            if (!piOk) {
                cachedActivityPi[pkg]?.let { pi ->
                    runCatching { pi.send(); piOk = true }.onFailure {
                        errs.append("ActivityPI:${it.javaClass.simpleName}; ")
                    }
                }
            }
            if (piOk) {
                channel = "PendingIntent成功"
            } else {
                // 通道 4：守护端有悬浮窗权限时从后台拉起主软件透明唤醒页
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
                    }.onFailure {
                        errs.append("Activity:${it.javaClass.simpleName}:${it.message}; ")
                    }.getOrDefault(false)
                    if (started) "Activity已拉起" else "Provider+PI+Activity失败"
                } else {
                    errs.append("Activity:无悬浮窗权限; ")
                    "Provider+PI失败无悬浮窗"
                }
            }
        }
        val bindText = if (boundPkgs[pkg] == true) "绑定已连接" else "绑定未连接"
        val detail = errs.toString().trim().take(80)
        val result = buildString {
            append(bindText).append(" · ").append(channel)
            if (detail.isNotEmpty()) append(" · ").append(detail)
        }
        GuardianPrefs.setLastWakeResult(this, System.currentTimeMillis(), pkg, result)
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
        const val BIND_SERVICE_CLASS = "com.focusguard.app.GuardianBindService"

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
