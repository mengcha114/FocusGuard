package com.focusguard.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.MainActivity
import com.focusguard.app.R
import com.focusguard.app.data.LockState
import com.focusguard.app.enforce.AppBlockActivity
import com.focusguard.app.enforce.LockOverlayManager
import com.focusguard.app.enforce.LockScreenActivity
import com.focusguard.app.enforce.UnlockChallengeActivity
import com.focusguard.app.usage.UsageRuleStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 锁机守护前台服务 —— 整个防破解体系的核心。
 *
 * ## 为什么需要它
 * 用户反复反馈"无障碍退出后锁机失效""切出去就破解了"。根因是早期实现
 * 把守护逻辑放在 Activity 和无障碍服务里，而这两者都不可靠：
 * - Activity 会被最近任务划掉、被内存回收
 * - 无障碍服务会被各家 ROM 的省电策略随时关闭
 *
 * 前台服务是 Android 上唯一"官方认可的长时运行"方式，被杀概率最低，
 * 且只依赖「使用情况访问」权限即可探测前台应用（见 [ForegroundAppDetector]）。
 *
 * ## 三层保活
 * 1. `startForeground` + 常驻通知（系统几乎不回收）
 * 2. `START_STICKY` + `onDestroy` 自重启 + `onTaskRemoved` 自恢复
 * 3. [GuardWatchdogWorker] 每 15 分钟兜底重启（进程被杀也能复活）
 *
 * ## 两个守护职责
 * A. 锁机中 → 前台必须是锁机页/答题页，否则立即拉回
 * B. 任何时候 → 前台应用若已超硬限额，立即拉起封锁页
 */
class LockGuardService : Service() {

    companion object {
        private const val TAG = "LockGuardService"
        /**
         * 通知位与检测服务共用（FocusGuardApp.NOTIFICATION_ID）。
         * 两个前台服务各发一条通知会在通知栏看到两条，共用后只显示一条。
         */
        private const val NOTIFICATION_ID = FocusGuardApp.NOTIFICATION_ID
        private const val ACTION_START = "com.focusguard.app.LOCK_GUARD_START"
        private const val ACTION_STOP = "com.focusguard.app.LOCK_GUARD_STOP"

        /** 前台巡检间隔。300ms：上滑后覆盖层出现得更快，破解窗口更小。 */
        private const val CHECK_INTERVAL_MS = 300L

        /** 拉起界面的最短间隔，避免刷屏与动画抖动。 */
        private const val REASSERT_COOLDOWN_MS = 1000L

        /** 通知刷新间隔（每 10 次巡检刷一次，约 6 秒）。 */
        private const val NOTIFY_EVERY_N_TICKS = 10

        /** 「无障碍被系统关闭」提醒的通知位（避开常驻通知与其他告警位）。 */
        private const val A11Y_LOST_NOTIFICATION_ID = 1014

        /** 同一轮掉线最多每 12 小时提醒一次（持久化节流，进程重启也算数）。 */
        private const val A11Y_LOST_REMIND_INTERVAL_MS = 12 * 60 * 60 * 1000L

        @Volatile
        var isRunning: Boolean = false
            private set

        /** 启动守护服务。重复调用安全。 */
        fun start(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, LockGuardService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            } catch (e: Exception) {
                // Android 12+ 从后台启动前台服务会被限制
                // （ForegroundServiceStartNotAllowedException）。未授予「悬浮窗」权限时
                // 这条几乎必现——静默失败会让用户以为守护还开着（最危险的状态）。
                Log.w(TAG, "启动锁机守护失败：${e.message}")
                AlertNotifier.alert(
                    app,
                    "守护未能自动启动",
                    "系统限制了后台启动（常见于未授予「悬浮窗」权限时）。点开应用即可恢复守护。",
                    id = 1011
                )
            }
            // 自愈闹钟：进程被杀后由系统闹钟在 5 秒内拉活守护并恢复锁机
            // （华为/荣耀 ROM 的 START_STICKY 重启延迟 5-10 秒——破解窗口）。
            // 闹钟是自续环：锁机结束/暂停后 Receiver 不再续，自然停止。
            try {
                LockGuardAlarm.schedule(app, LockGuardAlarm.RECOVERY_INTERVAL_MS)
            } catch (e: Exception) {
                Log.w(TAG, "注册自愈闹钟失败：${e.message}")
            }
        }

        /** 若未运行则启动（幂等入口，供各处随手调用）。 */
        fun ensureRunning(context: Context) {
            if (!isRunning) start(context)
        }

        /** 停止守护服务（仅在解锁且无封锁规则时调用）。 */
        fun stop(context: Context) {
            val app = context.applicationContext
            try {
                app.startService(
                    Intent(app, LockGuardService::class.java).apply { action = ACTION_STOP }
                )
            } catch (e: Exception) {
                Log.w(TAG, "停止锁机守护失败：${e.message}")
            }
        }
    }

    private lateinit var lockState: LockState
    private lateinit var usageRuleStore: UsageRuleStore

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var guardJob: Job? = null

    /** 卸载阻止开关状态（与 Dhizuku setUninstallBlocked 同步）。 */
    private var uninstallBlocked = false

    /** 上一次「禁卸载/禁强停」只成功了一半（需要下个巡检继续补齐）。 */
    private var uninstallPartial = false

    /** 锁机加固（用户限制 / 冻结娱乐应用）是否已施加。 */
    private var policiesApplied = false

    /** 媒体键抢占开关状态（与 AudioManager 注册同步）。 */
    private var mediaButtonRegistered = false

    /** 绑定 :keeper 的连接状态；绑定后 :keeper 获得 BIND_IMPORTANT 的 OOM 优先级。 */
    @Volatile private var keeperBinding: ServiceConnection? = null
    @Volatile private var keeperBindRequested = false
    @Volatile private var keeperBound = false

    /** 心跳存储（SharedPreferences 同步写，进程重建后仍可读）。 */
    private val heartbeatPrefs by lazy {
        getSharedPreferences("focus_guard_heartbeat", Context.MODE_PRIVATE)
    }

    /** 强停判定阈值：心跳陈旧超过此值（毫秒）即视为被强行停止。 */
    private val forceStopThresholdMs = 10_000L

    /** 写心跳 + 剩余时长快照（每 ~3s 一次，单调时钟节流，apply 异步落盘）。 */
    private var lastHeartbeatAt = 0L
    private fun beatHeartbeat() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastHeartbeatAt < 3_000L) return
        lastHeartbeatAt = now
        heartbeatPrefs.edit().putLong("last_beat", System.currentTimeMillis()).apply()
        lockState.writeSnapshot()
    }

    /**
     * 服务复活时检测守护是否曾被清后台 / 强行停止：
     * 按设备清醒时间计算中断时长并补回锁机（被杀换不来自由时间）。
     */
    private fun checkForceStopped() {
        try {
            val compensated = lockState.compensateGuardGap()
            if (compensated > 0L && lockState.isLocked) {
                Log.w(TAG, "检测到锁机期间守护曾中断（被杀 / 关机 / 安全模式），已补回 ${compensated / 1000}s")
                val notification = android.app.Notification.Builder(
                    this, com.focusguard.app.FocusGuardApp.CHANNEL_ID
                )
                    .setSmallIcon(com.focusguard.app.R.drawable.ic_shield)
                    .setContentTitle("守护曾被强制停止，现已恢复")
                    .setContentText("被停止的 ${compensated / 60_000 + 1} 分钟已补回锁机时长")
                    .setAutoCancel(true)
                    .build()
                getSystemService(NotificationManager::class.java).notify(1007, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "强停检测失败：${e.message}")
        }
    }

    private var lastLockReassertAt = 0L
    private var lastBlockReassertAt = 0L

    /** 外来覆盖层「持续存在」计时：包名 → 首次看到的时刻（消失即清）。 */
    private val foreignOverlaySince = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 每个外来包上一次交给顶置守卫的时刻（避免每 300ms 刷一次 strike）。 */
    private val foreignOverlayHandledAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private var lastForeignOverlayScanAt = 0L

    /** 外来覆盖层要持续存在这么久才升级处置（避开一闪而过的 toast）。 */
    // 锁机期间不该有任何东西能弹出来：检测到就立刻处理（原来 10s 空窗太容易被分心）
    private val foreignOverlayEscalateMs = 1_500L
    private val foreignOverlayRetryMs = 3_000L

    /**
     * 非焦点型外来悬浮窗的「持续存在」检测。
     *
     * 加速球 / 聊天气泡 / 语音助手常驻条这类 TYPE_APPLICATION_OVERLAY 窗口
     * **不会拿到焦点**，只看焦点窗口（[com.focusguard.app.enforce.LockTopGuard.focusedWindowPackage]）
     * 永远发现不了；而锁机页由 Activity 承载时（Dhizuku + LockTask），也没有
     * 悬浮窗看门狗在扫描。这里补上这条链路：用无障碍的窗口清单找出外来覆盖层，
     * 同一个包**连续存在 10 秒**才交给顶置守卫升级处置（toast 只有 2~3 秒，不会误伤）。
     */
    private fun scanSustainedForeignOverlays() {
        // 悬浮窗自己承载锁机时由 LockOverlayManager 的看门狗处理，避免重复计数
        if (LockOverlayManager.isShowing) {
            foreignOverlaySince.clear()
            return
        }
        // 答题 / 朋友验证期间不能动手：输入法也是系统类窗口，误冻结会让人答不了题
        if (LockOverlayManager.isChallengeMode ||
            LockScreenActivity.friendUnlockActive ||
            UnlockChallengeActivity.active
        ) {
            foreignOverlaySince.clear()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastForeignOverlayScanAt < 1_000L) return
        lastForeignOverlayScanAt = now
        val pkgs = com.focusguard.app.access.GuardAccessibilityService.instance
            ?.foreignOverlayPackages().orEmpty()
        val alive = pkgs.toSet()
        foreignOverlaySince.keys.retainAll(alive)
        foreignOverlayHandledAt.keys.retainAll(alive)
        pkgs.forEach { pkg ->
            val since = foreignOverlaySince.getOrPut(pkg) { now }
            if (now - since < foreignOverlayEscalateMs) return@forEach
            if (now - (foreignOverlayHandledAt[pkg] ?: 0L) < foreignOverlayRetryMs) return@forEach
            foreignOverlayHandledAt[pkg] = now
            Log.d(TAG, "外来覆盖层 $pkg 已持续 ${(now - since) / 1000}s，交给顶置守卫处置")
            com.focusguard.app.enforce.LockTopGuard.onForeignAboveLock(this, pkg)
        }
    }

    /** 封锁页节流：比锁机置顶的 1 秒短得多——「打开即挡」等不起 1 秒。 */
    private val blockReassertCooldownMs = 250L
    private var tickCount = 0

    /** 是否被用户主动停止（主动停止时 onDestroy 不自重启）。 */
    private var stoppedByUser = false

    /** 使用情况权限失权告警是否已发过（恢复后复位，避免每 30 秒刷一条通知）。 */
    private var usageStatsWarned = false

    /** 无障碍掉线告警是否已发过（恢复后复位；跨进程的节流另有持久化时间戳）。 */
    private var a11yWarned = false

    /** 连续判定"无障碍不在线"的次数：开机绑定、应用升级重绑会有几十秒空窗，连续 2 次（约 60 秒）才算真掉线。 */
    private var a11yMissCount = 0

    /** 破解工具即时处置：上次判定的前台组合与时刻（避免每 300ms 都做包名查询）。 */
    private var lastCrackKey: String = ""
    private var lastA11ySuppressAt = 0L
    private var lastCrackCheckAt = 0L

    override fun onCreate() {
        super.onCreate()
        lockState = LockState(this)
        usageRuleStore = UsageRuleStore.shared(this)
        Log.d(TAG, "锁机守护服务已创建")
        // 若之前记录过「守护中断」，这里补一条「已恢复 + 耗时」诊断日志
        runCatching {
            com.focusguard.app.util.LockRecoveryDiagnostics.onGuardUp(applicationContext, "守护服务重建")
        }

        // ── 强制停止检测：服务每次复活都比对上次心跳 ──
        // 正常重启（划后台自恢复等）间隔 <2s；被「强行停止」后闹钟/看门狗
        // 全部失效，只有用户重新打开应用才会走到这里，心跳必然陈旧。
        checkForceStopped()

        // Shizuku 权限自愈（可选增强，静默失败）：
        // 服务每次启动时尝试自动授权使用情况访问 + 电池优化白名单
        Thread {
            try {
                com.focusguard.app.enhance.ShizukuEnhancer.selfHeal(applicationContext)
                com.focusguard.app.enhance.LockPolicies.cleanupResidue(applicationContext, LockState(applicationContext).isLocked)
                // 服务被拉起时若仍在守护态但监控没跑（进程被杀后）：无障碍优先恢复
                com.focusguard.app.service.MonitorService.ensureMonitoring(applicationContext, "lockguard-create")
            } catch (e: Throwable) {
                Log.w(TAG, "Shizuku 自愈失败（可忽略）：${e.message}")
            }
        }.start()

        // Dhizuku 预热：服务创建时一次性完成 Binder 绑定与 DPM 包装构造。
        // 必须放在独立线程且只做一次——guardTick 运行在后台协程里，
        // 若在 tick 中调用 ensureReady 触发首次 Binder 初始化，会与
        // 锁机页 Activity 的 onResume（主线程）争抢 Dhizuku 服务，
        // 表现为「第一次开启锁机白屏无响应」。预热后 guardTick 只读缓存。
        com.focusguard.app.enhance.DhizukuEnhancer.warmUpAsync(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 仍有硬封锁规则时不能真的停：封锁需要持续守护
            val hasBlockRule = usageRuleStore.allRules().any { it.hardBlockMinutes != null }
            if (!lockState.isLocked && !hasBlockRule) {
                Log.d(TAG, "无锁机也无封锁规则，停止守护")
                stoppedByUser = true
                // 不在这里停静音保活：解锁回到「守护中」时 guardEnabled 仍为 true，
                // 由 onDestroy 按 stillGuarding/destroyLocked 决定是否保留。
                // 通知位是共用的：检测服务还在跑时用 DETACH 把通知留给它，
                // 否则它会变成「前台服务但没有通知」，很快被系统回收
                if (MonitorService.isRunning) {
                    stopForeground(STOP_FOREGROUND_DETACH)
                }
                stopSelf()
                return START_NOT_STICKY
            }
            Log.d(TAG, "仍有封锁规则或锁机中，忽略停止请求")
        }

        // ACTION_START、系统重建（intent=null）、被忽略的 STOP 都进入守护
        stoppedByUser = false
        startForegroundSafely()
        startGuardLoop()
        // 静音音频保活（同 DSH Go 的思路）：守护中/锁机中循环播放 1 秒静音，
        // 让国产 ROM 把本进程当作活跃音频进程，划掉最近任务时更不容易被杀。
        runCatching {
            val guarding = lockState.isLocked ||
                com.focusguard.app.data.Settings(applicationContext).guardEnabled
            com.focusguard.app.util.SilentAudioKeepAlive.setActive(guarding)
        }

        // 系统重建（START_STICKY，intent=null）不会走 start()，闹钟与看门狗可能在
        // 「强行停止 / 清数据」时被系统一并清空——不补注册就只剩服务这一条命，
        // 再被冻结一次就彻底回不来。锁机期间每次服务启动都补齐。
        if (lockState.isLocked) {
            runCatching {
                LockGuardAlarm.schedule(applicationContext, LockGuardAlarm.RECOVERY_INTERVAL_MS)
            }
            GuardWatchdogWorker.schedule(applicationContext)
        }

        // START_STICKY：被杀后系统会重建，守护自动恢复
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely() {
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
            isRunning = true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground 失败：${e.message}")
            // 这里必须如实报告「没跑起来」：ensureRunning / 看门狗据此判断是否需要
            // 重新拉起。此前失败也置 true，两条保活路径同时失效、永不重试。
            isRunning = false
            // 本服务是用 startForegroundService 拉起的：前台化失败若不 stopSelf，
            // 系统 5 秒后会按 ForegroundServiceDidNotStartInTime 杀掉整个进程
            //（用户眼里就是"没有日志的闪退"）。
            runCatching { stopSelf() }
        }
    }

    private fun buildNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            3,
            Intent(this, MainActivity::class.java).apply {
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 状态行
        val statusLine = when {
            lockState.isPaused ->
                "暂停中 · 剩余 ${lockState.pauseRemainingSeconds / 60 + 1} 分钟"
            lockState.isLocked ->
                "锁机中 · 剩余 ${lockState.remainingSeconds / 60 + 1} 分钟"
            else ->
                "应用时长守护运行中"
        }

        // 检测行：显示最近一次检测结果（reason 即模型按角色口吻写的提醒语）
        val detectLine = buildString {
            val outcome = MonitorService.lastOutcome
            if (outcome == null) {
                append("等待首次检测…")
            } else {
                val label = when (outcome.classification) {
                    "ENTERTAINMENT" -> "娱乐"
                    "STUDY_WORK" -> "学习/工作"
                    else -> "中性"
                }
                append(label)
                append("（${(outcome.confidence * 100).toInt()}%）")
                if (outcome.appLabel.isNotBlank()) {
                    append(" · ")
                    append(outcome.appLabel)
                }
                if (outcome.reason.isNotBlank()) {
                    append(" · ")
                    append(outcome.reason.replace('\n', ' ').take(60))
                }
            }
        }

        // 锁机中收紧通知内容：不向锁屏/旁人泄露「剩余分钟 + 刚检测到什么」，
        // 只暴露「守护运行中」这一必要事实（防窥探，DESIGN.md 安全项）。
        val lockActive = lockState.isLocked && lockState.shouldBlockNow
        val body = if (lockActive) "专注守护运行中" else detectLine
        val full = if (lockActive) "锁机进行中 · 专注守护运行中" else "$statusLine\n$detectLine"
        return Notification.Builder(this, FocusGuardApp.CHANNEL_ID)
            .setContentTitle("专注卫士 · 守护")
            .setContentText(body)
            .setStyle(android.app.Notification.BigTextStyle().bigText(full))
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun refreshNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            // 通知刷新失败不影响守护主流程
        }
    }

    /**
     * 定时锁机检查（每 300ms 巡检里调用，靠 [Settings.scheduledLastFired] 防重复）。
     *
     * 防漏洞要点：
     * - 触发窗口只有 2 分钟 ⇒ 服务被杀/休眠几小时后恢复不会补一堆锁；
     * - 上次触发 < 30 分钟直接跳过 ⇒ 轮询不会重复上锁、时钟回拨也不会连环锁；
     * - 已锁机时 `startLock` 只延长/加码 ⇒ 定时锁不会把更长的锁变短。
     */
    private fun checkScheduledLocks() {
        // 注意：这里不能用局部变量名 settings —— 会和服务的 settings 属性重名，
        // 且 Settings 类在本文件没有显式 import，所以统一用全限定名。
        val schedSettings = com.focusguard.app.data.Settings(this)
        val rules = schedSettings.scheduledLocks.filter { it.enabled }
        if (rules.isEmpty()) return
        val now = System.currentTimeMillis()
        rules.forEach { rule ->
            val last = schedSettings.scheduledLastFired(rule.id)
            if (now - last < com.focusguard.app.data.ScheduledLock.MIN_GAP_MS) return@forEach
            if (!com.focusguard.app.data.ScheduledLock.isDue(now, rule)) return@forEach
            schedSettings.markScheduledFired(rule.id, now)
            lockState.startLock(rule.minutes, "SCHEDULE", rule.strength)
            Log.w(TAG, "定时锁机触发：${rule.hour}:${rule.minute} 锁 ${rule.minutes} 分钟")
            runCatching {
                com.focusguard.app.service.AlertNotifier.alert(
                    this, "定时锁机开始",
                    "已按计划锁机 ${rule.minutes} 分钟（答题可提前解锁）", id = 1013
                )
            }
            com.focusguard.app.enforce.LockScreenActivity.reassert(this)
        }
    }

    /** 时间篡改警告：通知用户倒计时不受改时间影响，并已追加惩罚时长。 */
    private fun notifyTimeTamper(tamperMs: Long) {        try {
            val notification = android.app.Notification.Builder(
                this, com.focusguard.app.FocusGuardApp.CHANNEL_ID
            )
                .setSmallIcon(com.focusguard.app.R.drawable.ic_shield)
                .setContentTitle("检测到系统时间被修改")
                .setTimeoutAfter(120_000L)
                .setContentText(
                    "时间偏差约 ${tamperMs / 1000}s：锁机倒计时以设备运行时间为准，并已追加惩罚时长，改时间无法提前解锁"
                )
                .setAutoCancel(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(1006, notification)
        } catch (e: Exception) {
            Log.w(TAG, "时间篡改通知失败：${e.message}")
        }
    }

    /** 番茄钟阶段切换提醒（专注结束 → 休息；休息结束 → 专注 / 全部完成）。 */
    private fun notifyPomodoroPhase() {
        try {
            val (title, text) = when {
                !lockState.isLocked -> "番茄钟全部完成" to "今日已完成 ${lockState.pomodoroCompletedToday} 个番茄"
                lockState.pomodoroIsWorkPhase -> "休息结束" to "进入专注阶段，${lockState.pomodoroWorkMinutes} 分钟"
                else -> "专注完成" to "休息 ${lockState.pomodoroBreakMinutes} 分钟，可以自由使用手机"
            }
            val notification = android.app.Notification.Builder(
                this, com.focusguard.app.FocusGuardApp.CHANNEL_ID
            )
                .setSmallIcon(com.focusguard.app.R.drawable.ic_shield)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(1008, notification)
        } catch (e: Exception) {
            Log.w(TAG, "番茄钟提醒失败：${e.message}")
        }
    }

    /** 锁机中抢占媒体键：蓝牙/线控长按（唤醒语音助手的物理入口）在广播层被吞掉。 */
    private fun registerMediaButtonBlocker() {
        try {
            val am = getSystemService(android.media.AudioManager::class.java)
            @Suppress("DEPRECATION")
            am.registerMediaButtonEventReceiver(
                android.content.ComponentName(this, MediaButtonBlocker::class.java)
            )
            Log.d(TAG, "媒体键抢占已注册")
        } catch (e: Exception) {
            Log.w(TAG, "媒体键抢占注册失败（忽略）：${e.message}")
        }
    }

    private fun unregisterMediaButtonBlocker() {
        try {
            val am = getSystemService(android.media.AudioManager::class.java)
            @Suppress("DEPRECATION")
            am.unregisterMediaButtonEventReceiver(
                android.content.ComponentName(this, MediaButtonBlocker::class.java)
            )
            Log.d(TAG, "媒体键抢占已注销")
        } catch (e: Exception) {
            Log.w(TAG, "媒体键抢占注销失败（忽略）：${e.message}")
        }
    }

    private fun startGuardLoop() {
        if (guardJob?.isActive == true) return
        guardJob = scope.launch {
            Log.d(TAG, "守护循环启动，巡检间隔 ${CHECK_INTERVAL_MS}ms")
            var firstTick = true
            while (isActive) {
                // 首拍立即执行：开机/被杀拉活后不必再等 300ms 才第一次补防线
                if (firstTick) firstTick = false else delay(CHECK_INTERVAL_MS)
                if (!isActive) break
                try {
                    guardTick()
                    tickCount++
                    if (tickCount % NOTIFY_EVERY_N_TICKS == 0) refreshNotification()
                } catch (e: Exception) {
                    Log.w(TAG, "守护巡检异常：${e.message}")
                }
            }
        }
    }

    /**
     * 确保覆盖层在锁机期间可见。
     * - 有 SYSTEM_ALERT_WINDOW 权限：显示 TYPE_APPLICATION_OVERLAY 覆盖，盖住小窗
     * - 无权限：静默跳过，Activity + 无障碍防线仍有效
     */
    private fun ensureOverlay() {
        if (LockOverlayManager.isShowing) return
        try {
            LockOverlayManager.show(
                context = applicationContext,
                lockState = lockState,
                force = true, // 锁机主体显示：不走冷却，确保立即覆盖
                onStartChallenge = {
                    // 覆盖层按钮：按解锁强度直接进入解锁流程
                    // （强度 1/2 直接开答题页——若绕道锁机页，guardTick 可能在
                    //  锁机页显示前重新盖住覆盖层，表现为"点了没反应"）
                    com.focusguard.app.enforce.LockScreenActivity.startChallengeFromOverlay(
                        applicationContext,
                        lockState
                    )
                },
                onRequestPause = {
                    // 「暂停（答题）」：进锁机页触发答题换取暂停（悬浮窗让位给输入法）
                    com.focusguard.app.enforce.LockScreenActivity.showForPause(
                        applicationContext
                    )
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "启动覆盖层失败（权限未授权或已有实例）：${e.message}")
        }
    }

    /**
     * 复查两项「静默失效」的权限。
     *
     * ① 使用情况访问：失权后 `UsageStatsManager.queryEvents` **返回空表而不抛异常**，
     *    守护会「正常跑、什么都没做」——本应用最危险的失败方式，检测日志 + 通知 +
     *    首页 [MonitorService.healthText] 三处都写。
     * ② 通知：API 33+ 未授权时 `notify()` 静默丢弃，提醒彻底消失。这里每 30 秒同步
     *    一次状态（用户可能在系统设置里改回来），首页提示才不会一直挂着。
     */
    private fun recheckPermissions() {
        // 无障碍掉线监控放在最前：下面两项的早退（都正常时直接 return）会把它跳过。
        watchAccessibility()
        val granted = com.focusguard.app.util.PermissionChecker.isUsageStatsGranted(this)
        MonitorService.usageStatsLost = !granted
        MonitorService.notificationsBlocked = !runCatching {
            getSystemService(android.app.NotificationManager::class.java)
                ?.areNotificationsEnabled() ?: true
        }.getOrDefault(true)
        if (granted) {
            usageStatsWarned = false
            return
        }
        Log.w(TAG, "「使用情况访问」权限已失效：前台判定退化（无障碍可用时仍能兜住）")
        if (usageStatsWarned) return
        usageStatsWarned = true
        runCatching {
            com.focusguard.app.data.LogStore(this).addLog(
                com.focusguard.app.data.DetectionLog(
                    classification = "NEUTRAL",
                    confidence = 0f,
                    reason = "「使用情况访问」权限已关闭：锁机置顶与应用封锁的判断会失效，请到设置里重新授权",
                    action = "NONE",
                    source = "ERROR",
                    appLabel = "权限"
                )
            )
        }
        AlertNotifier.alert(
            this,
            "防线已降级",
            "「使用情况访问」权限被关闭，锁机与应用封锁可能失效。点开应用重新授权。",
            id = 1010
        )
    }

    /**
     * 无障碍掉线监控 + 自愈（每 30 秒随 [recheckPermissions] 跑一次）。
     *
     * 背景：华为/小米/OPPO 等 ROM 在「清理后台 / 重启」后会把第三方应用进程清掉，
     * 无障碍服务随之解绑，系统设置里的开关就显示为关闭（华为官方文档已确认）。
     * 应用侧无法阻止这种清理，能做的只有两件事：
     * 1. 有 Shizuku/Device Owner 时把 `enabled_accessibility_services` 写回（真自愈）；
     * 2. 没有时发一条可直达系统设置的通知，让用户一键重开（否则用户完全无感知）。
     *
     * 只在「用户曾经开通过」时告警：从没开过的用户还在走权限引导，不该被骚扰。
     */
    private fun watchAccessibility() {
        val on = com.focusguard.app.util.PermissionChecker.isAccessibilityEnabled(this)
        val s = com.focusguard.app.data.Settings(this)
        if (on) {
            // 记住「开通过」：进程被杀重建后仍能判断这是一次掉线，而不是从没开过
            if (!s.accessibilityGranted) s.accessibilityGranted = true
            a11yMissCount = 0
            if (a11yWarned) {
                a11yWarned = false
                runCatching {
                    getSystemService(NotificationManager::class.java)
                        ?.cancel(A11Y_LOST_NOTIFICATION_ID)
                }
            }
            return
        }
        if (!s.accessibilityGranted) return
        // 开机时服务绑定、应用升级后重绑都会有几十秒空窗，连续两次（约 60 秒）才当真掉线，
        // 否则每次重启都会误报「被系统关闭」。
        a11yMissCount++
        if (a11yMissCount < 2) return
        a11yWarned = true

        // ① 有 Shizuku 就直接写回（不限锁机期）。
        //    锁机期间另有一条每 ~10 秒的写回路径（见 guardTick），这里不重复调用。
        //    「锁机期间挂起 Shizuku」是我们自己的策略，此时写回必然失败，跳过。
        if (!lockState.isLocked &&
            com.focusguard.app.enhance.ShizukuEnhancer.isReady() &&
            !com.focusguard.app.enhance.LockPolicies.isShizukuSuspendedByUs(this)
        ) {
            Thread {
                runCatching {
                    com.focusguard.app.enhance.ShizukuEnhancer.ensureAccessibility(applicationContext)
                }
            }.start()
        }

        // ② 提醒用户。跨进程重启节流：时间戳存在 Settings 里，重启后不会重复弹。
        val now = System.currentTimeMillis()
        if (now - s.accessibilityLostNotifiedAt < A11Y_LOST_REMIND_INTERVAL_MS) return
        s.accessibilityLostNotifiedAt = now
        notifyAccessibilityLost()
    }

    /** 无障碍被系统关闭时的提醒：点击直达系统无障碍设置页。 */
    private fun notifyAccessibilityLost() {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (!nm.areNotificationsEnabled()) {
                Log.w(TAG, "无障碍已关闭，但通知被禁用，无法提醒用户")
                return
            }
            val pi = PendingIntent.getActivity(
                this,
                A11Y_LOST_NOTIFICATION_ID,
                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val full = "锁机顶回与通知栏拦截已降级。点这里进入系统设置重新开启。\n\n" +
                "原因：清理后台或重启后，系统清掉了应用进程，无障碍服务随之解绑，" +
                "开关就显示为关闭（华为/小米/OPPO 等机型常见）。\n\n" +
                "建议同时在系统设置里允许本应用「自启动 / 允许后台活动」，减少再次被关闭。"
            val n = Notification.Builder(this, FocusGuardApp.ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle("无障碍服务被系统关闭")
                .setContentText("锁机顶回能力已降级：点这里重新开启")
                .setStyle(Notification.BigTextStyle().bigText(full))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_ERROR)
                .setPriority(Notification.PRIORITY_HIGH)
                .setTimeoutAfter(A11Y_LOST_REMIND_INTERVAL_MS)
                .build()
            nm.notify(A11Y_LOST_NOTIFICATION_ID, n)
            Log.w(TAG, "无障碍已被系统关闭，已发送恢复提醒")
        } catch (e: Exception) {
            Log.w(TAG, "无障碍掉线提醒发送失败：${e.message}")
        }
    }

    /** 单次守护巡检。 */
    private fun guardTick() {
        val now = System.currentTimeMillis()
        // 主进程心跳（每 ~3 秒）：:keeper 靠它判断主进程是否被杀
        // 保活开关：锁机中，或仍处于守护态（不只是锁机）
        val keepAliveActive = lockState.isLocked ||
            com.focusguard.app.data.Settings(this).guardEnabled
        // 亮屏时 CPU 可能进入 Doze，协程 delay 与 300ms 巡检会被推迟；
        // 守护/锁机期间且屏幕亮着才持短时 PARTIAL_WAKE_LOCK（熄屏检测本来按
        // SmartScheduler.OFF_SECONDS 暂停，整夜持锁只会白耗电）。停止守护或
        // 锁机结束/熄屏后下一拍即释放。
        val screenOn = com.focusguard.app.util.ScreenState.isInteractive(this)
        runCatching { com.focusguard.app.util.GuardWakeLock.update(this, keepAliveActive && screenOn) }
        if (!keepAliveActive) releaseKeeperBinding()
        // 主进程心跳（每 ~3 秒）：:keeper 靠它判断主进程被杀
        if (tickCount % 10 == 0) com.focusguard.app.util.Heartbeat.touch(this, keepAliveActive)
                // 守护态下每 ~10s 看一次监控服务是否还需要恢复
                if (tickCount % 33 == 0 && keepAliveActive) {
                    Thread {
                        runCatching {
                            com.focusguard.app.service.MonitorService.ensureMonitoring(applicationContext, "lockguard-tick")
                        }
                        runCatching {
                            com.focusguard.app.util.AccessibilityKeeper.ensure(applicationContext)
                        }
                    }.start()
                }
        // 双向互拉 & 看门狗自愈：只在锁机中启动/重建，避免解锁后反复拉起又被自停（竞态）
        if (tickCount % 100 == 0) {
            val guardOn = com.focusguard.app.data.Settings(this).guardEnabled
            Thread {
                // 卸载保护重试（守护中/停止守护后都保持）+ 真实守护统计累加
                runCatching { com.focusguard.app.enhance.UninstallGuard.onGuardTick(applicationContext, guardOn) }
                runCatching { com.focusguard.app.data.GuardStatsStore.tick(applicationContext, guardOn) }
                // 守护中：绑定/唤醒守护端（守护端掉了由系统为绑定重建其进程）
                if (guardOn) runCatching { com.focusguard.app.GuardianKeeper.ensure(applicationContext) }
            }.start()
            if (keepAliveActive) {
                com.focusguard.app.service.KeeperService.start(this)
                ensureKeeperBound()
                // Shizuku/Root 命令等 IPC 不能放主线程（会卡住 300ms 巡检甚至 ANR）
                Thread {
                    runCatching { com.focusguard.app.util.GuardShellWatchdog.ensure(this) }
                    // 守护态下若监控服务不在（进程被杀/服务停了），先恢复无障碍检测
                    runCatching {
                        com.focusguard.app.service.MonitorService.ensureMonitoring(applicationContext, "lockguard-watchdog")
                    }
                }.start()
            } else if (com.focusguard.app.enhance.LockPolicies.hasPendingCleanup(this)) {
                // 未锁机：把上次没做完的收尾账本继续清掉（同样放后台）
                Thread {
                    runCatching {
                        com.focusguard.app.enhance.LockPolicies.reconcileLockCleanup(this)
                    }
                }.start()
            }
        }
        val foreground = ForegroundAppDetector.current(this)

        // ── 权限静默失效：使用情况访问被撤 ⇒ queryEvents **返回空表而不抛异常**，
        //    前台判定失效（锁机置顶 / 应用封锁都不再触发）；通知权限被关 ⇒
        //    notify() 静默丢弃。两者都是「看起来在守、实际守不住」。
        //    每 30 秒复查一次（300ms × 100），失权时明确告警，恢复后提示自动消失。
        if (tickCount % 100 == 0) recheckPermissions()

        // ── 定时锁机：规则命中就上锁（已锁机时 startLock 只会延长/加码，不会被短锁覆盖）──
        runCatching { checkScheduledLocks() }

        // 状态栏物理拦截条双保险：无障碍存活时随锁机状态挂载/移除
        // （事件驱动之外，锁机到期/解除也能及时摘掉拦截条）
        com.focusguard.app.access.GuardAccessibilityService.instance?.ensureStatusBarBlock()

        // ── 时间篡改检测：整段锁机（含暂停 / 番茄钟休息）都检测 ──
        // 旧实现只在 shouldBlockNow 分支检测，暂停期间回拨时间即可无限暂停。
        if (lockState.isLocked) {
            val tamper = lockState.detectTimeTamper()
            if (tamper > LockState.TIME_TAMPER_THRESHOLD_MS) {
                Log.w(TAG, "检测到系统时间被篡改（偏差 ${tamper / 1000}s），追加锁定时长")
                lockState.applyTamperPenalty(tamper)
                notifyTimeTamper(tamper)
            }
        }

        // ── 重启后降级：持续探测 Dhizuku，就绪即升级回系统级 ──
        // 必须放在所有分支之前：Dhizuku 优先分支会以 return 结束（Activity 在前台时正是
        // 需要重试的场景），放在其后等于永不执行——上一版补丁失效的原因。
        if (lockState.isLocked && com.focusguard.app.enhance.DhizukuUpgrade.pending) {
            com.focusguard.app.enhance.DhizukuUpgrade.tick(applicationContext) {
                Log.d(TAG, "Dhizuku 已就绪，升级回系统级锁机")
                // 重启后 Dhizuku 未就绪的这段空窗里「禁止卸载」是空的，就绪后立刻补上，
                // 堵住「进安全模式卸载应用」的窗口期
                com.focusguard.app.enhance.DhizukuEnhancer.setUninstallBlocked(applicationContext, true)
                com.focusguard.app.enhance.DhizukuEnhancer.setUserControlDisabled(applicationContext, true)
                uninstallBlocked = true
                LockScreenActivity.show(applicationContext, forceActivity = true)
            }
        }
        // ── 锁机中（非暂停）：Shizuku 写回无障碍与自动时间（低频，约每 10 秒） ──
        // 开了「锁机期间挂起 Shizuku」时不能用它：Shizuku 已按防线挂起，这里再调用
        // 既是无效操作，也会把「主动挂起」误判成「掉线」。
        if (lockState.isLocked && lockState.shouldBlockNow && tickCount % 33 == 0 &&
            com.focusguard.app.enhance.ShizukuEnhancer.isReady() &&
            !com.focusguard.app.enhance.LockPolicies.isShizukuSuspendedByUs(this)
        ) {
            val app = applicationContext
            Thread {
                com.focusguard.app.enhance.ShizukuEnhancer.ensureAccessibility(app)
                com.focusguard.app.enhance.ShizukuEnhancer.ensureAutoTime()
            }.start()
        }

        // 番茄钟阶段推进统一在守护里做：悬浮窗路径（无 Dhizuku）也能正常切换阶段
        if (lockState.tickPomodoro()) {
            Log.d(TAG, "番茄钟阶段切换：专注=${lockState.pomodoroIsWorkPhase}")
            notifyPomodoroPhase()
        }

        // 心跳 + 剩余时长快照（强停补回 / 重启恢复数据源）
        beatHeartbeat()

        // 常驻通知自愈：检测服务与守护共用同一个通知位（NOTIFICATION_ID），
        // 任一方 stopForeground 都可能把它撤掉，这里每 ~30 秒补刷一次，
        // 既保证只有一条，也避免守护「没有前台通知」被系统回收。
        if (tickCount % 100 == 0) refreshNotification()

        // 卸载阻止 + 禁止强行停止/清除数据，随锁机状态切换（Dhizuku Device Owner 能力）。
        // 整段锁机（含暂停）都保持，否则暂停期间去设置里清数据即可绕过。
        val blockingNow = lockState.isLocked && lockState.shouldBlockNow
        val lockedNow = lockState.isLocked
        // 锁机开始 / 结束：施加或撤销系统级加固（后台线程，避免巡检中做 Binder 初始化）
        if (lockedNow != policiesApplied) {
            policiesApplied = lockedNow
            val app = applicationContext
            Thread {
                if (lockedNow) com.focusguard.app.enhance.LockPolicies.onLockStart(app)
                else com.focusguard.app.enhance.LockPolicies.onLockEnd(app)
            }.start()
        }
        if (lockedNow != uninstallBlocked || uninstallPartial) {
            // 只读缓存门槛：未就绪（无 Dhizuku）直接跳过，避免后台线程
            // 触发 HiddenApiBypass/Dhizuku.init Binder 初始化（死锁/ANR 隐患）
            if (com.focusguard.app.enhance.DhizukuEnhancer.isReadyCached()) {
                val b = com.focusguard.app.enhance.DhizukuEnhancer.setUninstallBlocked(
                    applicationContext, lockedNow
                )
                val u = com.focusguard.app.enhance.DhizukuEnhancer.setUserControlDisabled(
                    applicationContext, lockedNow
                )
                // 成功才记账：此前先置位再调用，一次失败后整轮锁机不再重试，
                // 「禁止卸载 / 禁止强停」可能全程空窗（正是安全模式卸载的窗口）。
                // 任一成功就记账：此前要求两个都成功，只成功一个时锁机结束既不撤销
                // 也不再重试，「禁止卸载/禁强停」会一直留着（用户可能永远卸不掉本应用）。
                if (b || u) uninstallBlocked = lockedNow
                uninstallPartial = !(b && u)
                if (uninstallPartial) Log.w(TAG, "禁卸载/禁用户控制仅部分生效（b=$b u=$u），下个巡检补齐")
            }
        }

        // 封锁结束的挂起回收：应用封锁期间「用户离开就停掉它」会留下挂起记录，
        // 封锁到期/答题解封后必须放掉，否则应用会一直被冻着（~10 秒一次，低频）
        if (tickCount % 33 == 0) {
            Thread {
                runCatching {
                    val pkg = com.focusguard.app.data.AppBlockStore(applicationContext)
                    com.focusguard.app.enhance.LockPolicies.blockFrozen(applicationContext).forEach { frozen ->
                        val rule = usageRuleStore.getRule(frozen)
                        val overLimit = rule?.hardBlockMinutes?.let {
                            (usageRuleStore.getTodaySeconds(frozen) / 60).toInt() >= it
                        } ?: false
                        if (pkg.blockedUntil(frozen) <= 0L && !overLimit) {
                            com.focusguard.app.enhance.LockPolicies.releaseBlock(applicationContext, frozen)
                        }
                    }
                }
            }.start()
        }

        // 锁机中的定期补设：加固/限制上次没设置成功的这里重试（~20 秒一次，后台线程）
        if (lockedNow && tickCount % 66 == 33) {
            Thread {
                runCatching { com.focusguard.app.enhance.LockPolicies.reassertWhileLocked(applicationContext) }
            }.start()
        }

        // 未锁机时的残留冻结重试：解冻失败（Dhizuku/Shizuku 未就绪）此前只等
        // 下次服务启动，而前台服务常年活着 ⇒ 用户看到「到点了应用还冻着」。
        // 每 ~20 秒重试一次，直到 PackageManager 验证确认解开。
        if (!lockedNow && tickCount % 66 == 0) {
            val adoptHidden = tickCount % 1980 == 0
            Thread {
                // 陌生人守卫的隐藏记录以前只在内存；每 ~10 分钟做一次孤儿找回，
                // 每 ~20 秒重试恢复，包括 Dhizuku 晚就绪的场景。
                if (adoptHidden) {
                    runCatching {
                        com.focusguard.app.enforce.LockTopGuard
                            .adoptOrphanHidden(applicationContext)
                    }
                }
                if (!com.focusguard.app.data.LockState(applicationContext).isLocked) {
                    runCatching {
                        com.focusguard.app.enforce.LockTopGuard.releaseAll(applicationContext)
                    }
                }
                runCatching { com.focusguard.app.enhance.LockPolicies.retryUnfreeze(applicationContext) }
            }.start()
        }

        // 媒体键抢占随锁机状态切换（蓝牙/线控长按语音助手在源头失效）
        if (blockingNow != mediaButtonRegistered) {
            mediaButtonRegistered = blockingNow
            if (blockingNow) {
                registerMediaButtonBlocker()
            } else {
                unregisterMediaButtonBlocker()
            }
        }

        // ── 防破解即时处置：破解工具一露头就冻结 ─────────────
        // 只靠锁机开始时扫一遍会漏：工具可能是锁机中途才被打开的（游龙第一次打开
        // 就能直接破锁）。这里每拍看前台/焦点窗口，命中特征就立刻挂起它的进程，
        // 不等陌生人守卫的 2 次 strikes，也不等下一轮加固。
        if (blockingNow) {
            val suspects = listOfNotNull(
                foreground,
                com.focusguard.app.enforce.LockTopGuard.focusedWindowPackage()
            ).filter { it.isNotBlank() && it != packageName }.distinct()
            val key = suspects.joinToString("|")
            // 前台组合变了或已过 2 秒才做一次包名特征匹配（包名查询不适合每 300ms 跑）
            // 每 10 秒复查：干扰工具是否又把无障碍塞回去
            if (now - lastA11ySuppressAt > 10_000L) {
                lastA11ySuppressAt = now
                Thread {
                    runCatching {
                        com.focusguard.app.enhance.CrackGuard
                            .suppressCrackAccessibility(applicationContext)
                    }
                }.start()
            }
            if (key != lastCrackKey || now - lastCrackCheckAt > 2_000L) {
                lastCrackKey = key
                lastCrackCheckAt = now
                val crack = suspects.firstOrNull {
                    com.focusguard.app.enhance.CrackGuard.isCrackPackage(this, it)
                }
                if (crack != null) {
                    val app = applicationContext
                    // 冻结要走 Dhizuku/Shizuku 的 Binder，不能在巡检协程里阻塞
                    Thread {
                        runCatching {
                            com.focusguard.app.enhance.LockPolicies.freezeCrackNow(app, crack)
                        }
                    }.start()
                }
            }
        }

        // ── A. 锁机守护 ─────────────────────────────
        if (lockState.isLocked && lockState.shouldBlockNow) {
            // 屏幕已息屏（用户按电源键/自动息屏）：尊重用户，不做任何拉起动作。
            // 否则拉起覆盖层会重新点亮屏幕——"锁机后无法息屏"的根因。
            val pm = getSystemService(android.os.PowerManager::class.java)
            if (pm != null && !pm.isInteractive) {
                return
            }


            // 陌生人守卫（兜底）：焦点窗口不是我们 → 有人盖在锁机页上方。
            // 无障碍事件是快路径，这里每 300ms 再兜一次，防事件丢失。
            runCatching {
                val above = com.focusguard.app.enforce.LockTopGuard.focusedWindowPackage()
                if (!above.isNullOrBlank() && above != packageName) {
                    com.focusguard.app.enforce.LockTopGuard.onForeignAboveLock(this, above)
                }
            }

            // 非焦点型悬浮窗（加速球/气泡/助手常驻条）不会抢焦点，上面那条只覆盖
            // 「抢走焦点」的情况；这里再补一次窗口清单扫描（Activity / LockTask
            // 承载锁机时尤其需要，那条路径没有悬浮窗看门狗）。
            runCatching { scanSustainedForeignOverlays() }

            // ── 悬浮窗内答题模式：完全放行（v3.0.0） ────────
            // 答题 UI 就画在悬浮窗里，窗口本身即防线。此时不做任何
            // 拉起/隐藏动作，只在窗口被 ROM 回收时重建（重建保留进度）。
            if (LockOverlayManager.isChallengeMode) {
                LockOverlayManager.verifyAttached(applicationContext, lockState)
                // 空内容自愈：界面构建异常被清空时重建（防锁死空白）
                LockOverlayManager.rebuildIfEmpty()
                return
            }

            // 强度 3 的朋友密码正在锁机 Activity 内输入；此 Activity 本身即防线，
            // 不补挂悬浮窗、不重新路由锁机页，否则会盖住输入界面。
            // 看门狗：若 startActivity 被 ROM 静默吞掉（实例始终未创建且超过
            // 启动窗口），收回让位标志，防止守护永久放行造成空窗。
            if (LockScreenActivity.friendUnlockActive) {
                val stale = LockScreenActivity.instance == null &&
                    now - LockScreenActivity.friendUnlockActiveSince > 4_000L
                if (stale) {
                    Log.w(TAG, "朋友解锁会话超时未创建实例，收回让位标志")
                    LockScreenActivity.clearFriendUnlockActive()
                } else {
                    return
                }
            }

            // 答题页让位规则（无缝接替架构）：
            // 点击答题后悬浮窗**保持显示**（目标页面在悬浮窗下方创建并绘制，
            // 其 onResume 就绪后自行撤下悬浮窗——桌面 0 毫秒暴露）。
            // 因此这里**不再 hide 悬浮窗**（过早隐藏 = 露桌死穴）：
            // - foreground（答题页在前台）→ 悬浮窗已由答题页 onResume 撤下，放行
            // - active 且尚未 created / created 但 <1.5s（启动窗口期）→ 放行，
            //   悬浮窗保持遮挡，不重复拉起也不提前隐藏
            // - created 且超过 1.5s 且被切走（foreground=false）→ 不满足让位，
            //   走下方覆盖层拉起逻辑锁屏（堵住"切走答题页 = 自由使用"）
            val challengeForeground = UnlockChallengeActivity.foreground
            val challengeLaunching = UnlockChallengeActivity.active &&
                !UnlockChallengeActivity.isCreated
            val challengeJustCreated = UnlockChallengeActivity.isCreated &&
                UnlockChallengeActivity.instanceCreatedAt > 0 &&
                now - UnlockChallengeActivity.instanceCreatedAt < 1_500L
            // 锁机页启动窗口（悬浮窗「暂停」/强度3 路径）
            val lockScreenLaunching = LockScreenActivity.launching
            if (challengeForeground || challengeLaunching || challengeJustCreated ||
                lockScreenLaunching
            ) {
                return
            }

            // 冷启动尚无可信 Dhizuku 探测结果：等待后台预热后再选页面，避免
            // 已授权用户先闪悬浮窗，也避免无 Dhizuku 用户先闪 Activity。
            if (com.focusguard.app.enhance.DhizukuEnhancer
                    .isReadinessUnknown(applicationContext)
            ) {
                com.focusguard.app.enhance.DhizukuEnhancer.warmUpAsync(applicationContext)
                // 未知态立即用 Activity 建立可见防线；后台探测失败后 Activity
                // 自身会降级悬浮窗，等待期间绝不留空窗。
                LockScreenActivity.show(applicationContext, forceActivity = true)
                return
            }

            // ── Dhizuku 优先：系统级 Lock Task 方案 ──────────
            // Lock Task 生效后系统禁用 Home/上滑/最近任务，锁机页**无法被任何
            // 手势退出**——这是最强的锁死（比悬浮窗更彻底，且 UI 用回完整好看的
            // Compose 锁机页）。启动 LockScreenActivity，其 onResume 会自动
            // enter Lock Task（见 LockScreenActivity.onResume）。
            //
            // 注意：v2.0.0 起锁机主体一度改为悬浮窗，导致 LockScreenActivity
            // 从不启动、LockTaskEnhancer.enter 从未执行——用户"配置了 Dhizuku
            // 依然非常容易退出"的根因。
            // ── Dhizuku 优先：系统级 Lock Task 方案 ──────────
            // 当 Dhizuku 已连接且已授权时，优先启动 LockScreenActivity 并进入系统级 Lock Task 模式！
            // 此模式下系统在底层彻底禁用 Home / 上滑 / 最近任务 / 通知栏下拉 / 状态栏展开，
            // 这是最强的系统级锁死。
            if (com.focusguard.app.enhance.DhizukuEnhancer.isReadyCached() ||
                com.focusguard.app.enhance.DhizukuEnhancer
                    .shouldPreferActivity(applicationContext)
            ) {
                val lockTaskOn = com.focusguard.app.enhance.LockTaskEnhancer.lockTaskActive

                // ── Lock Task 已生效：系统级锁死，撤下悬浮窗（消除双页交错） ──
                if (lockTaskOn) {
                    if (LockOverlayManager.isShowing) LockOverlayManager.hideNow()
                    if (LockScreenActivity.foreground) return
                    // 极端情况：LockTask 标记为真但 Activity 掉出前台 → 置顶
                    if (now - lastLockReassertAt < REASSERT_COOLDOWN_MS) return
                    lastLockReassertAt = now
                    Log.d(TAG, "LockTask 生效但锁机页掉出前台，置顶")
                    LockScreenActivity.show(applicationContext, forceActivity = true)
                    return
                }

                // ── Lock Task 尚未生效：立即拉起 Activity ─────────────
                // Dhizuku 已就绪时绝不再抢先挂旧悬浮窗，否则首次必然出现
                // “悬浮窗 → Activity”切换。Activity 本身是可见防线，并负责
                // startLockTask 三次重试；明确失败后才由 Activity 降级悬浮窗。
                if (LockScreenActivity.instance == null || !LockScreenActivity.foreground) {
                    if (now - lastLockReassertAt < REASSERT_COOLDOWN_MS) return
                    lastLockReassertAt = now
                    Log.d(TAG, "Dhizuku 模式下 LockTask 尚未生效，拉起 Activity 等待续锁")
                    LockScreenActivity.show(applicationContext, forceActivity = true)
                }
                return
            }

            // ── 无 Dhizuku：全屏悬浮窗常驻（主防线） ──────────
            // 悬浮窗不属于任何 Task：上滑手势、最近任务、清后台都动不了它，
            // z-order 也高于普通 Activity 与小窗。只要权限在手就让它一直挂着，
            // 不再等"锁机页掉出前台"才补位——那个间隙正是破解窗口。
            if (LockOverlayManager.canShow(applicationContext)) {
                if (LockOverlayManager.isShowing) {
                    // 已显示：校验窗口是否真的还挂着（ROM 清理/进程重建会掉）
                    LockOverlayManager.verifyAttached(applicationContext, lockState)
                } else {
                    ensureOverlay()
                }
                // 悬浮窗本身已是完整锁机界面，不必再拉 Activity 到前台：
                // 少一次 startActivity 就少一次闪烁和被手势销毁的机会。
                return
            }

            // ── 兜底：无悬浮窗权限时退回 Activity 方案 ─────
            if (LockScreenActivity.foreground) return
            if (now - lastLockReassertAt < REASSERT_COOLDOWN_MS) return
            lastLockReassertAt = now
            Log.d(TAG, "无悬浮窗权限，改用锁机页兜底（前台=$foreground）")
            LockScreenActivity.show(applicationContext)
            return
        }

        // 锁机结束 → 不再需要升级
        if (!lockState.isLocked) com.focusguard.app.enhance.DhizukuUpgrade.clear()

        // 锁机结束或暂停 → 撤销覆盖层
        if (LockOverlayManager.isShowing) {
            LockOverlayManager.hide()
            // 会话状态复位：防止第二次锁机复现旧答题界面（白屏/旧题）
            LockOverlayManager.resetChallengeState()
        }

        // ── B. 应用硬封锁守护 ───────────────────────
        // 锁机结束后仍要守护应用限额，因此不 return。
        // 息屏时一律不拉起界面：封锁页带 setTurnScreenOn，反复拉起会把屏幕点亮。
        val powerManager = getSystemService(android.os.PowerManager::class.java)
        if (powerManager != null && !powerManager.isInteractive) return
        // 候选 = 实时事件流（foreground）+ 无障碍当前窗口：后者在使用情况权限
        // 被撤、事件窗口瞬时为空时兜底。此前 `foreground == null` 就整段 return，
        // 第二候选写了也用不上。
        val windowPkg = com.focusguard.app.access.GuardAccessibilityService.instance
            ?.liveWindowPackage()
        val targets = listOfNotNull(foreground, windowPkg)
            .filter { it.isNotBlank() && it != packageName }
            .distinct()
        if (targets.isEmpty()) return
        for (target in targets) {
            if (enforceAppBlockFor(target)) return
        }
    }

    /**
     * 绑定 :keeper（BIND_AUTO_CREATE|BIND_IMPORTANT），让 :keeper 作为客户端绑定获得
     * 更高的 OOM 优先级、减少被 LMK 先清掉。绑定失败不影响原有启动/心跳逻辑。
     */
    private fun ensureKeeperBound() {
        // 上一次绑定已死亡（onBindingDied）时先清掉旧连接，再允许重新绑定。
        if (!keeperBindRequested && keeperBinding != null) {
            val old: ServiceConnection? = keeperBinding
            keeperBinding = null
            if (old != null) runCatching { unbindService(old) }
        }
        if (keeperBound || keeperBindRequested) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                keeperBound = true
                keeperBindRequested = false
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                keeperBound = false
            }

            override fun onBindingDied(name: ComponentName?) {
                keeperBound = false
                // 绑定已经死了，下次巡检允许重新 bind；旧连接在 ensureKeeperBound 里清掉。
                keeperBindRequested = false
            }
        }
        keeperBinding = conn
        keeperBindRequested = true
        val ok = runCatching {
            bindService(
                Intent(this, KeeperService::class.java),
                conn,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            )
        }.getOrDefault(false)
        if (!ok) {
            keeperBinding = null
            keeperBindRequested = false
        }
    }

    /** 停止守护时解除对 :keeper 的绑定，否则 BIND_AUTO_CREATE 会让它连同通知一直活着。 */
    private fun releaseKeeperBinding() {
        val conn = keeperBinding
        keeperBinding = null
        keeperBindRequested = false
        keeperBound = false
        if (conn != null) runCatching { unbindService(conn) }
    }

    /**
     * 对某个候选前台应用执行硬封锁判定，命中并拉起封锁页时返回 true。
     *
     * B1.「仅锁该软件」临时封锁（AI 执法下发）：打开即挡，直到截止时间；
     * B2. 每日使用时长上限（用户配置的长期规则）。
     */
    private fun enforceAppBlockFor(target: String): Boolean {
        val now = System.currentTimeMillis()
        val label = runCatching {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(target, 0)
            ).toString()
        }.getOrDefault(target)

        // B1. 「仅锁该软件」临时封锁：打开即挡，直到截止时间
        val blockUntil = com.focusguard.app.data.AppBlockStore(applicationContext)
            .blockedUntil(target)
        if (blockUntil > 0L) {
            if (now - lastBlockReassertAt > blockReassertCooldownMs) {
                lastBlockReassertAt = now
                Log.d(TAG, "$label 处于临时封锁期，用悬浮窗遮盖")
                if (com.focusguard.app.enforce.AppBlockOverlay.show(
                        context = applicationContext,
                        pkg = target,
                        label = label,
                        usedMinutes = 0,
                        limitMinutes = 0,
                        blockUntil = blockUntil
                    )
                ) {
                    return true
                }
                AppBlockActivity.show(
                    context = applicationContext,
                    packageName = target,
                    appLabel = label,
                    usedMinutes = 0,
                    limitMinutes = 0,
                    blockUntil = blockUntil
                )
            }
            return true
        }

        // B2. 每日使用时长硬封锁（用户配置的长期规则）
        val limit = usageRuleStore.getRule(target)?.hardBlockMinutes ?: return false
        val usedMinutes = (usageRuleStore.getTodaySeconds(target) / 60).toInt()
        if (usedMinutes < limit) return false
        if (now - lastBlockReassertAt <= blockReassertCooldownMs) return true
        lastBlockReassertAt = now

        Log.d(TAG, "$label 今日已用 $usedMinutes 分钟，超过上限 $limit 分钟，用悬浮窗遮盖")
        if (com.focusguard.app.enforce.AppBlockOverlay.show(
                context = applicationContext,
                pkg = target,
                label = label,
                usedMinutes = usedMinutes,
                limitMinutes = limit,
                blockUntil = 0L
            )
        ) {
            return true
        }
        AppBlockActivity.show(
            context = applicationContext,
            packageName = target,
            appLabel = label,
            usedMinutes = usedMinutes,
            limitMinutes = limit
        )
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        // 非用户主动停止且仍处于守护/锁机：记录中断诊断（恢复时在 onCreate 补耗时）
        runCatching {
            if (!stoppedByUser && (lockState.isLocked ||
                    com.focusguard.app.data.Settings(applicationContext).guardEnabled)) {
                com.focusguard.app.util.LockRecoveryDiagnostics.onGuardDown(
                    applicationContext, "守护服务被销毁（非用户停止）"
                )
            }
        }
        // 解除 :keeper 绑定；不解除会在服务销毁后留下 ServiceConnection。
        releaseKeeperBinding()
        // 服务销毁时回收锁机限制与冻结（含用户主动「停止守护」的场景），
        // 避免限制残留到下次启动才清理。
        // 必须放后台线程：收尾会走 Dhizuku/Shizuku Binder IPC，在 onDestroy 主线程同步做会卡 ANR
        val destroyApp = applicationContext
        val destroyLocked = lockState.isLocked
        Thread {
            runCatching {
                com.focusguard.app.enhance.LockPolicies
                    .cleanupResidue(destroyApp, destroyLocked)
            }
        }.start()
        // 守护态仍在（例如答题解锁后回到「守护中」）时不能取消闹钟：
        // 它是守护态被划掉后台后唯一的跨进程自愈入口，Receiver 会继续续环。
        val stillGuarding = runCatching {
            com.focusguard.app.data.Settings(applicationContext).guardEnabled
        }.getOrDefault(false)
        if (!stillGuarding && !destroyLocked) {
            runCatching { com.focusguard.app.util.SilentAudioKeepAlive.setActive(false) }
            runCatching { com.focusguard.app.util.GuardWakeLock.release() }
            try {
                LockGuardAlarm.cancel(applicationContext)
            } catch (e: Exception) {
                Log.w(TAG, "取消自愈闹钟失败：${e.message}")
            }
        }
        // 锁机已结束才解除卸载阻止 / 强停限制（否则用户永远无法卸载应用）；
        // 锁机中被销毁则保持限制，服务会自重启。
        if (uninstallBlocked && !lockState.isLocked) {
            uninstallBlocked = false
            com.focusguard.app.enhance.DhizukuEnhancer.setUninstallBlocked(applicationContext, false)
            com.focusguard.app.enhance.DhizukuEnhancer.setUserControlDisabled(applicationContext, false)
        }
        isRunning = false
        guardJob?.cancel()
        scope.cancel()
        // 服务销毁时撤销覆盖层，避免残留
        try { LockOverlayManager.hide() } catch (_: Exception) {}
        Log.d(TAG, "锁机守护被销毁（用户主动停止=$stoppedByUser）")

        if (stoppedByUser) return

        // 非主动停止 → 自重启。锁机中或有封锁规则时尤其重要。
        val needGuard = try {
            val settings = com.focusguard.app.data.Settings(applicationContext)
            settings.serviceRunning ||
                settings.guardEnabled ||
                lockState.isLocked ||
                usageRuleStore.allRules().any { it.hardBlockMinutes != null } ||
                usageRuleStore.allRules().any {
                    com.focusguard.app.data.AppBlockStore(applicationContext).isBlocked(it.packageName)
                }
        } catch (e: Exception) {
            false
        }
        if (needGuard) {
            try {
                start(applicationContext)
                Log.d(TAG, "守护被意外销毁，已尝试自重启")
            } catch (e: Exception) {
                Log.w(TAG, "自重启失败：${e.message}")
            }
        }
    }

    /** 用户在最近任务里滑掉应用 → 自恢复守护并拉回锁机页。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "应用任务被移除，尝试自恢复")

        // 清后台 = 进程被杀。只要用户曾开启过守护/锁机/封锁规则，
        // 就立即重启守护（前台服务通知马上回来），并注册看门狗兜底。
        val shouldRevive = try {
            val settings = com.focusguard.app.data.Settings(applicationContext)
            settings.serviceRunning ||
                settings.guardEnabled ||
                lockState.isLocked ||
                usageRuleStore.allRules().any { it.hardBlockMinutes != null } ||
                com.focusguard.app.data.AppBlockStore(applicationContext)
                    .let { store ->
                        usageRuleStore.allRules().any { store.isBlocked(it.packageName) }
                    }
        } catch (e: Exception) {
            false
        }

        try {
            if (shouldRevive) {
                start(applicationContext)
                GuardWatchdogWorker.schedule(applicationContext)
                Log.d(TAG, "任务被移除，守护已重启")

                // 锁机中 → 立即拉回锁机页（朋友密码会话期间让位：会话页被划掉
                // 会走 onDestroy 恢复悬浮窗，无需在此抢跑）
                if (lockState.isLocked && lockState.shouldBlockNow &&
                    !com.focusguard.app.enforce.LockScreenActivity.friendUnlockActive
                ) {
                    LockScreenActivity.reassert(applicationContext)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "任务移除后恢复失败：${e.message}")
        }
    }
}
