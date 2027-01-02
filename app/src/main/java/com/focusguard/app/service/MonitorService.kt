package com.focusguard.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.MainActivity
import com.focusguard.app.R
import com.focusguard.app.ai.AiClient
import com.focusguard.app.capture.ScreenCapturer
import com.focusguard.app.data.DetectionLog
import com.focusguard.app.data.LockState
import com.focusguard.app.data.LogStore
import com.focusguard.app.data.Settings
import com.focusguard.app.detection.AppCategoryStore
import com.focusguard.app.detection.AppClassifier
import com.focusguard.app.detection.DetectionOutcome
import com.focusguard.app.detection.DetectionPipeline
import com.focusguard.app.detection.DetectionSource
import com.focusguard.app.enforce.AppBlockActivity
import com.focusguard.app.enforce.Enforcer
import com.focusguard.app.token.AdaptiveScheduler
import com.focusguard.app.token.DecisionCache
import com.focusguard.app.token.TokenBudget
import com.focusguard.app.usage.UsageRuleStore
import com.focusguard.app.usage.UsageTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 前台守护服务：周期性执行三级检测，并在判定为娱乐时执法。
 */
class MonitorService : Service() {

    companion object {
        private const val TAG = "MonitorService"
        private const val ACTION_START = "com.focusguard.app.START"
        private const val ACTION_STOP = "com.focusguard.app.STOP"
        private const val ACTION_FOREGROUND = "com.focusguard.app.FOREGROUND"
        /** 前台切换后等这么久再检测：用户刚切过去可能还没打开内容，立刻检测会误判成中性。 */
        private const val FOREGROUND_QUICK_DELAY_MS = 5_500L
        private const val ACTION_TEST = "com.focusguard.app.TEST"
        private const val ACTION_RESURRECT = "com.focusguard.app.RESURRECT"

        /** 使用时长闸门的采样间隔（毫秒）。比 AI 检测间隔密得多，才能及时拦截。 */
        const val USAGE_TICK_MS = 15_000L

        /** 服务是否正在运行，UI 可据此显示真实状态。 */
        @Volatile
        var isRunning: Boolean = false
            private set

        /** 最近一次检测结果，供"测试识别"等界面读取。 */
        @Volatile
        var lastOutcome: DetectionOutcome? = null
            private set

        /**
         * 巡检循环心跳时间戳（每 15 秒更新一次）。
         *
         * 用于排查"守护显示开着但不出日志"：若 isRunning=true 却
         * lastTickAt 长时间不变，说明循环已死（协程被取消/异常吞掉），
         * 而不是 AI 接口的问题。主页会显示这个状态。
         */
        @Volatile
        var lastTickAt: Long = 0L
            private set

        /** 最近一次真正执行 AI 检测的时间戳。 */
        @Volatile
        var lastDetectionAt: Long = 0L
            private set

        /** 巡检循环是否活着（心跳在 3 个 tick 周期内）。 */
        fun isLoopAlive(): Boolean =
            lastTickAt > 0 && System.currentTimeMillis() - lastTickAt < USAGE_TICK_MS * 3

        /** 智能调度：下次检测间隔（秒）。0=未启用/未计算。 */
        @Volatile
        var smartIntervalSeconds: Long = 0L

        /** 智能调度：当前风险分（0-100）。 */
        @Volatile
        var smartRiskPercent: Int = 0

        /** 智能调度：决策依据文本（供 UI 展示）。 */
        @Volatile
        var smartReason: String = ""

        /**
         * 「使用情况访问」权限已被撤。
         *
         * 失权后 `queryEvents` **返回空表而不抛异常** ⇒ 前台判定静默失效，
         * 锁机置顶与应用封锁都不再触发，而界面仍显示"守护中"。
         * 由 `LockGuardService` 每 30 秒复查后写入，首页 [healthText] 显示。
         */
        @Volatile
        var usageStatsLost: Boolean = false

        /** 通知权限被关闭（提醒横幅发不出去）。由 [AlertNotifier] 发送时写入。 */
        @Volatile
        var notificationsBlocked: Boolean = false

        /** 诊断文本：给用户看的守护健康状态。 */
        fun healthText(): String {
            if (!isRunning) return "守护未运行"
            val now = System.currentTimeMillis()
            val tickAgo = if (lastTickAt == 0L) -1 else ((now - lastTickAt) / 1000)
            val detectAgo = if (lastDetectionAt == 0L) -1 else ((now - lastDetectionAt) / 1000)
            return buildString {
                append("巡检心跳：")
                append(if (tickAgo < 0) "尚未开始" else "${tickAgo}s 前")
                append(" · AI 检测：")
                append(if (detectAgo < 0) "尚未执行" else "${detectAgo}s 前")
                if (!isLoopAlive()) append(" ⚠️ 循环已停止")
                // 权限降级：这两条都是「看起来在守、实际守不住」的静默失败，必须显式告诉用户
                if (usageStatsLost) {
                    append("\n⚠️ 「使用情况访问」权限已关闭：锁机置顶与应用封锁可能失效，请重新授权")
                }
                if (notificationsBlocked) {
                    append("\n⚠️ 通知权限已关闭：娱乐提醒横幅不会出现（全屏提醒仍会弹）")
                }
                // 智能调度状态：下次检测倒计时 + 风险分
                if (smartIntervalSeconds > 0) {
                    append("\n智能调度：下次 ${smartIntervalSeconds}s · 风险 ${smartRiskPercent}%")
                    if (smartReason.isNotBlank()) {
                        append("\n（${smartReason}）")
                    }
                }
            }
        }

        /** 停止守护（界面切换设置后自动重启时用）。 */
        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, MonitorService::class.java).apply { action = ACTION_STOP }
                )
            }
        }

        /** 取共享屏幕授权 Intent（Android 14 起要显式指定整屏，否则只能选单个应用）。 */
        fun projectionIntent(context: Context): Intent {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as android.media.projection.MediaProjectionManager
            return if (Build.VERSION.SDK_INT >= 34) {
                runCatching {
                    mgr.createScreenCaptureIntent(
                        android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()
                    )
                }.getOrElse { mgr.createScreenCaptureIntent() }
            } else {
                mgr.createScreenCaptureIntent()
            }
        }

        /** 无障碍侧发现应用切到前台时调用：延迟一会儿触发一次检测。 */
        fun notifyForeground(context: Context, pkg: String) {
            if (!isRunning || pkg.isBlank()) return
            runCatching {
                context.startService(
                    Intent(context, MonitorService::class.java).apply {
                        action = ACTION_FOREGROUND
                        putExtra("pkg", pkg)
                    }
                )
            }
        }

        /** 不申请录屏也能启动（走无障碍截图 / 纯文字判断）。 */
        fun startWithoutProjection(context: Context) {
            val intent = Intent(context, MonitorService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startService(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, MonitorService::class.java).apply {
                action = ACTION_START
                putExtra("resultCode", resultCode)
                putExtra("data", data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            context.startService(Intent(context, MonitorService::class.java).apply {
                action = ACTION_STOP
            })
        }

        /** 立即执行一次检测，不等待下一个周期。 */
        fun requestImmediateCheck(context: Context) {
            context.startService(Intent(context, MonitorService::class.java).apply {
                action = ACTION_TEST
            })
        }

        /**
         * 复活检测循环（自愈用）。
         *
         * 主页检测到「守护开着但循环已停」（心跳停止更新）时调用：
         * 若 MediaProjection 仍有效则直接重启循环；投影已失效则走
         * 重建分支发"点击恢复"通知。
         */
        fun resurrect(context: Context) {
            context.startService(Intent(context, MonitorService::class.java).apply {
                action = ACTION_RESURRECT
            })
        }

        /**
         * 守护态自愈：优先恢复不依赖 MediaProjection 令牌的无障碍截图检测。
         *
         * 进程被系统杀掉后，MediaProjection 令牌必然失效，而 Android 14 又不允许
         * 后台静默复用；用户选择「截屏识别」且无障碍仍连接时，可以直接从
         * [GuardAccessibilityService] 继续截图，不应再去弹录屏授权框。
         *
         * 调用方：系统重建的 onStartCommand(null)、无障碍重连、闹钟/看门狗。
         */
        fun ensureMonitoring(context: Context, reason: String = "") {
            val app = context.applicationContext
            val s = Settings(app)
            if (!s.guardEnabled) return
            if (LockState(app).isLocked) return
            // 自愈链必须有独立唤醒：即使当前无法立即恢复（例如无障碍还没连上），
            // 也要保证几秒后还有下一次重试。
            runCatching {
                com.focusguard.app.service.LockGuardAlarm.ensureScheduled(
                    app, com.focusguard.app.service.LockGuardAlarm.RECOVERY_INTERVAL_MS
                )
            }
            if (isRunning && isLoopAlive()) return

            val a11yReady = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                com.focusguard.app.access.GuardAccessibilityService.instance != null

            if (isRunning) {
                // 服务实例还在但巡检循环死了：让服务自己判断是重启循环还是重新拉起
                Log.d(TAG, "自愈($reason)：监听循环已停，请求服务复活")
                runCatching { resurrect(app) }
                return
            }

            if (s.screenshotDetection && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (a11yReady) {
                    Log.d(TAG, "自愈($reason)：无障碍截图可用，重新启动监视")
                    runCatching { startWithoutProjection(app) }
                        .onFailure { Log.w(TAG, "自愈启动监视失败：${it.message}") }
                } else {
                    // 不给截图识别模式误弹录屏授权；无障碍连上后会自动再次进入这里
                    Log.d(TAG, "自愈($reason)：等待无障碍服务重新连接")
                }
            } else {
                // 用户明确选择了共享屏幕模式，走原有的系统授权恢复流程
                runCatching { com.focusguard.app.util.ProjectionRecovery.maybeRestore(app) }
            }
        }
    }

    private lateinit var settings: Settings
    private lateinit var logStore: LogStore
    private lateinit var lockState: LockState
    private lateinit var aiClient: AiClient
    private lateinit var enforcer: Enforcer
    private lateinit var categoryStore: AppCategoryStore
    private lateinit var tokenBudget: TokenBudget
    private lateinit var decisionCache: DecisionCache
    private lateinit var usageRuleStore: UsageRuleStore
    private lateinit var usageTracker: UsageTracker
    private var scheduler: AdaptiveScheduler? = null

    /** 智能调度器（风险驱动的秒级动态间隔）。 */
    private var smartScheduler: com.focusguard.app.token.SmartScheduler? = null

    /** 上次检测是否失败（智能调度的退避依据）。 */
    private var lastDetectionWasError = false

    private var screenCapturer: ScreenCapturer? = null
    /** 最近一次已触发检测的前台包名 + 待执行的前台检测任务。 */
    @Volatile private var lastForegroundPkg = ""
    private var pendingForegroundJob: kotlinx.coroutines.Job? = null
    private var mediaProjection: MediaProjection? = null
    private var pipeline: DetectionPipeline? = null
    /** 是否处于「使用时长触发」的加密检测模式。 */
    private var usageTriggeredDetection = false

    /** 最近一次已拉起封锁页的应用（边沿触发用，避免每 15 秒重建一次）。 */
    private var lastHardBlockPkg = ""

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** 高频进程心跳（2s）：让 :keeper 在进程被杀后更快发现（原来靠 15s 巡检心跳，最长等 30s）。 */
    private var heartbeatJob: Job? = null

    /** 检测单飞：同一时刻只跑一个检测（AI 慢或排队时不会在循环里越积越多）。 */
    private val detectionInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 检测完成后自增；巡检循环发现变化会重算下次检测时间（AI 结果能提前重排）。 */
    @Volatile
    private var rescheduleToken = 0

    /**
     * 异步触发一次检测：不再在 15s 巡检循环里同步等待 AI。
     * AI 被限流/超时/429 暂停时，原来的同步写法会把整个循环拖住。
     */
    private fun launchDetection(manualTest: Boolean) {
        if (!detectionInFlight.compareAndSet(false, true)) {
            if (manualTest) Log.d(TAG, "检测正在进行中，跳过本次手动检测")
            return
        }
        serviceScope.launch {
            try {
                runCatching { performDetection(isManualTest = manualTest) }
                    .onFailure { Log.w(TAG, "检测失败：${it.message}") }
            } finally {
                detectionInFlight.set(false)
                rescheduleToken++
            }
        }
    }
    private var monitorJob: Job? = null
    private var consecutiveViolations = 0
    /** 5 分钟滚动窗（按包名），替换「连续 2 次」计数；非违规不清零。 */
    private val violationWindow = com.focusguard.app.data.RollingViolationWindow()

    /** 提醒→锁机 宽限期任务（用户切回学习可免锁）。 */
    private var gracePeriodJob: Job? = null

    /** MediaProjection 被系统或用户回收时同步停止服务，避免无声空转。 */
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.w(TAG, "MediaProjection 已被系统停止")
            stopMonitoring()
            // 系统回收录音/录屏授权后自动尝试恢复（详见 maybeAutoRestoreProjection）：
            // 这一步依赖悬浮窗权限，因为 Android 10+ 只有具备该权限的应用
            // 才能从后台拉起 Activity 去弹系统授权框。
            maybeAutoRestoreProjection()
            // 提示用户恢复：打开应用会自动重新授权（后台无法自动恢复投影）
            try {
                com.focusguard.app.service.AlertNotifier.alert(
                    this@MonitorService,
                    "AI 守护已中断",
                    "屏幕录制授权被系统回收，正在尝试自动恢复；若弹窗出现请点「立即开始」",
                    id = 1007
                )
            } catch (e: Exception) {
                Log.w(TAG, "发送恢复提醒失败：${e.message}")
            }
        }
    }

    /**
     * 录屏授权被系统回收后的自动恢复。
     *
     * 为什么不能"静默续期"：Android 14 起每个 MediaProjection 令牌只能授权一次，
     * 必须由用户（或我们代点）在系统弹窗上确认。所以流程是：
     * 后台拉起 MainActivity → 它立刻拉起系统授权框 → 已开「自动点允许」时
     * 由无障碍服务代点「立即开始」。全程不需要用户找入口。
     *
     * 三个前提缺一不可，否则退回「发通知让用户手动恢复」：
     * 1. 悬浮窗权限（后台启动 Activity 的硬性条件）；
     * 2. 用户本意是要守护的（guardEnabled），不是主动点过停止；
     * 3. 节流：60 秒内不重复、每小时最多 3 次，避免用户拒绝时死循环弹框。
     */
    private fun maybeAutoRestoreProjection() {
        // 统一由 ProjectionRecovery 处理（节流/悬浮窗/锁机/自动点允许等条件）
        com.focusguard.app.util.ProjectionRecovery.maybeRestore(this)
    }

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        logStore = LogStore(this)
        lockState = LockState(this)
        aiClient = AiClient()
        enforcer = Enforcer(this)
        categoryStore = AppCategoryStore.shared(this)
        tokenBudget = TokenBudget(this).apply { dailyCallLimit = settings.dailyCallLimit }
        decisionCache = DecisionCache(this)
        usageRuleStore = UsageRuleStore.shared(this)
        usageTracker = UsageTracker(usageRuleStore)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 入口兜底：本服务由 startForegroundService 拉起时，必须在 5 秒内调用
        // startForeground，否则系统抛 RemoteServiceException
        // （Context.startForegroundService() did not then call Service.startForeground()）
        // 直接杀进程。任何 action 分支都可能提前 return，所以先在这里保底一次。
        if (!isForeground) startForegroundSafely(withProjection = false)
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra("resultCode", 0)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>("data")
                if (data != null) {
                    startMonitoring(resultCode, data)
                } else if (settings.screenshotDetection &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    com.focusguard.app.access.GuardAccessibilityService.instance != null
                ) {
                    // 不用录屏也能干活（无障碍截图 / 纯文字）⇒ 直接开跑
                    startMonitoring(resultCode, null)
                } else {
                    Log.e(TAG, "缺少 MediaProjection 授权数据，无法启动")
                    // 先成为前台服务再停：本服务是用 startForegroundService 拉起的，
                    // 直接 stopSelf 会让系统在 5 秒后按
                    // ForegroundServiceDidNotStartInTime 杀掉整个进程
                    // ——表现就是「没有任何崩溃日志的闪退」。
                    startForegroundSafely(withProjection = false)
                    stopSelf()
                }
            }
            ACTION_FOREGROUND -> scheduleForegroundCheck(intent.getStringExtra("pkg").orEmpty())
            ACTION_STOP -> {
                // 用户主动停止：清掉"想守护"的意愿，否则系统回收授权后会被自动拉起
                settings.guardEnabled = false
                stopMonitoring()
            }
            ACTION_TEST -> launchDetection(manualTest = true)
            // 自愈：检测循环意外停止但投影仍有效 → 重启循环
            ACTION_RESURRECT -> {
                Log.d(TAG, "收到复活指令（循环是否存活=${monitorJob?.isActive == true}）")
                if (pipeline != null && monitorJob?.isActive != true) {
                    startMonitoringLoop()
                    Log.d(TAG, "检测循环已复活")
                } else if (pipeline == null) {
                    val a11yReady = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        com.focusguard.app.access.GuardAccessibilityService.instance != null
                    if (settings.guardEnabled && !lockState.isLocked &&
                        settings.screenshotDetection && a11yReady
                    ) {
                        // 录屏令牌虽然丢了，但无障碍截图仍可继续工作
                        startMonitoring(0, null)
                    } else {
                        Log.w(TAG, "投影已失效，无法复活（等待重新授权）")
                        notifyNeedReauth()
                    }
                }
            }
            // 系统在资源紧张时杀掉服务后重建（START_STICKY）：
            // MediaProjection 授权无法自动重放，此时不做检测，
            // 但锁机状态仍由 LockState 持久化 + LockScreenActivity 兜底，
            // 不会被这次重建绕过。发通知提醒用户一键恢复。
            null -> {
                Log.w(TAG, "服务被系统重建（无授权数据），尝试自动恢复监视")
                startForegroundSafely(withProjection = false)
                val a11yReady = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    com.focusguard.app.access.GuardAccessibilityService.instance != null
                if (settings.guardEnabled && !lockState.isLocked &&
                    settings.screenshotDetection && a11yReady
                ) {
                    // 进程重建后 MediaProjection 授权已丢失，但无障碍仍然在线：
                    // 直接恢复检测，不等待用户重新授权录屏。
                    startMonitoring(0, null)
                } else {
                    notifyNeedReauth()
                    // 只有共享屏幕模式才自动拉起授权界面；截图识别模式等无障碍重连。
                    if (!(settings.screenshotDetection &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    ) {
                        Thread { runCatching { maybeAutoRestoreProjection() } }.start()
                    }
                }
            }
        }
        // START_STICKY：服务被杀后系统会重建。
        // 重建后虽无 MediaProjection 无法检测，但前台服务身份保持，
        // 用户重新点击"开始守护"即可恢复完整功能。
        return START_STICKY
    }

    /** 检测服务中断（无 MediaProjection）时发通知，点击通知回应用自动重新授权。 */
    private fun notifyNeedReauth() {
        try {
            val pendingIntent = PendingIntent.getActivity(
                this,
                5,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(this, FocusGuardApp.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle("AI 守护已中断")
                .setContentText("点击打开应用，重新连接无障碍或屏幕录制授权并恢复检测")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                // 自动消失：否则它会一直挂在通知栏，和常驻守护通知叠成两条
                .setTimeoutAfter(120_000L)
                .build()
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(1004, notification)
        } catch (e: Exception) {
            Log.w(TAG, "发送恢复提醒失败：${e.message}")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 前台化。API 34 起系统会按 serviceType 校验：
     * 用 mediaProjection 类型却没有投影授权会抛异常 ⇒ 分开传类型。
     */
    /**
     * 前台切换触发的一次性检测：延迟 [FOREGROUND_QUICK_DELAY_MS]，
     * 只为**新**前台应用触发（同一应用连续回调只算一次），避免频繁烧 token。
     */
    private fun scheduleForegroundCheck(pkg: String) {
        if (pkg.isBlank() || pkg == lastForegroundPkg) return
        lastForegroundPkg = pkg
        pendingForegroundJob?.cancel()
        pendingForegroundJob = serviceScope.launch {
            delay(FOREGROUND_QUICK_DELAY_MS)
            if (pipeline != null) launchDetection(manualTest = false)
        }
    }

    /**
     * 前台化。**前台服务类型必须如实申报**。
     *
     * 2 参 `startForeground()` 在 Android 14 上等价于「按清单声明的**全部**类型申报」
     * ——清单里是 `mediaProjection|dataSync`，而调用点此时可能**还没有投影授权**，
     * 这个不成立的类型声明会被系统拒绝（`SecurityException`），被 runCatching 吞掉后
     * 表现为「前台化静默失败、守护起不来」。所以 API 29+ 一律显式传类型：
     * 没有投影就只报 `dataSync`。
     */
    /** 是否已经成功前台化（避免重复申报，也用于 onStartCommand 兜底）。 */
    @Volatile private var isForeground = false

    /** 极简通知：buildNotification 失败时的兜底，保证 startForeground 一定能调成。 */
    private fun minimalNotification(): android.app.Notification =
        Notification.Builder(this, FocusGuardApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("守护服务运行中")
            .setOngoing(true)
            .build()

    private fun startForegroundSafely(withProjection: Boolean): Boolean {
        if (isForeground && !withProjection) return true
        // 通知构建本身也可能抛（渠道异常等），兜底用极简通知，
        // 绝不能让「通知没造出来」导致 startForeground 没被调用 → 5 秒后进程被杀
        val notification = runCatching { buildNotification(null) }
            .getOrElse { runCatching { minimalNotification() }.getOrNull() }
        if (notification == null) {
            Log.e(TAG, "通知构建失败，无法前台化")
            runCatching { stopSelf() }
            return false
        }
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val type = if (withProjection) {
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }
                startForeground(FocusGuardApp.NOTIFICATION_ID, notification, type)
            } else {
                startForeground(FocusGuardApp.NOTIFICATION_ID, notification)
            }
            true
        }.getOrDefault(false)
        if (ok) {
            isForeground = true
            return true
        }
        // 类型被系统拒绝时，退回「不带类型」再试一次（Android 10 上仍然可用）。
        // 这一次是保命：只要 5 秒内没调过 startForeground，系统会抛
        // RemoteServiceException 直接杀进程。
        val fallback = runCatching {
            @Suppress("DEPRECATION")
            startForeground(FocusGuardApp.NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
        if (fallback) {
            isForeground = true
            Log.w(TAG, "按类型前台化被拒，已退回无类型前台化")
            return true
        }
        Log.w(TAG, "前台化失败（类型校验或权限不足），停止服务避免 5 秒后被杀进程")
        runCatching { stopSelf() }
        return false
    }

    /** 体检：悬浮窗权限是所有锁机形态的前提，丢了要立刻让用户知道。 */
    private fun checkOverlayPermission() {
        if (android.provider.Settings.canDrawOverlays(this)) return
        // 掉了先尝试自动补回（Shizuku 通道），补不回来才提醒用户
        if (com.focusguard.app.enhance.ShizukuEnhancer.ensureOverlayPermission(this)) {
            Log.d(TAG, "悬浮窗权限已自动恢复")
            return
        }
        val a11y = com.focusguard.app.access.GuardAccessibilityService.instance != null
        if (a11y) return
        Log.e(TAG, "悬浮窗权限缺失且无障碍未连接：锁机将无法显示")
        runCatching {
            AlertNotifier.alertEntertainment(
                context = this,
                title = "⚠️ 缺少悬浮窗权限",
                message = "锁机会显示不出来。请在设置里开启「显示在其他应用上层」。"
            )
        }
    }

    private fun startMonitoring(resultCode: Int, data: Intent?) {
        checkOverlayPermission()
        // 截屏来源优先级：无障碍截图 ＞ 投影。
        // 常驻投影会让系统/部分 ROM 把通知正文隐藏（用户实测），所以只要无障碍可用就不用投影。
        // 无障碍截图是 Android 11（API 30）才有的能力；
        // 低版本只能用 MediaProjection，否则会「一轮都抓不到画面」（实测 B 站被跳过）。
        val a11yReady = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            com.focusguard.app.access.GuardAccessibilityService.instance != null
        // 语义（用户定义）：开关开 ⇒ 无障碍截图；开关关 ⇒ 共享屏幕（录屏）。
        // 低版本(<11)/无障碍没开时无障碍截图不存在，只能回落到录屏，否则一轮都抓不到画面。
        val wantProjection = data != null && (!settings.screenshotDetection || !a11yReady)

        // 前台化必须排在 getMediaProjection **之前**，而且类型要如实：
        // ① Android 10+ 规定「已有一个 mediaProjection 类型的前台服务」才允许取投影；
        // ② Android 14 又不允许在没有投影授权时申报 mediaProjection 类型。
        // 两个约束同时满足的唯一顺序 = 有授权数据就先按 mediaProjection|dataSync 前台化，再取投影。
        if (!startForegroundSafely(withProjection = wantProjection)) return

        // 复用旧会话前先回收，避免同时存在两个 MediaProjection（Android 14 每次授权都是新会话）
        if (mediaProjection != null) {
            runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
            runCatching { mediaProjection?.stop() }
            mediaProjection = null
        }

        val projection = if (!wantProjection) null else runCatching {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            manager.getMediaProjection(resultCode, data!!)
        }.onFailure { Log.e(TAG, "获取 MediaProjection 失败", it) }.getOrNull()

        if (wantProjection && projection == null) {
            // 需要投影却拿不到：保持前台服务等用户重新授权，不要静默停掉
            notifyNeedReauth()
            stopSelf()
            return
        }

        if (projection != null) {
            // Android 14 起必须在 createVirtualDisplay 之前注册回调
            projection.registerCallback(projectionCallback, null)
        } else {
            Log.d(TAG, "本轮不建立录屏会话（无障碍截图=${a11yReady}，截屏识别=${settings.screenshotDetection}）")
        }

        val capturer = ScreenCapturer(this)
        mediaProjection = projection
        screenCapturer = capturer
        pipeline = DetectionPipeline(
            context = this,
            settings = settings,
            aiClient = aiClient,
            screenCapturer = capturer,
            tokenBudget = tokenBudget,
            decisionCache = decisionCache,
            categoryStore = categoryStore
        )

        // 读取用户设置的 AI 每分钟上限（默认 6，留出 Agnes 免费 RPM 余量）
        runCatching { com.focusguard.app.ai.AiRateLimiter.configure(this) }
        settings.serviceRunning = true
        // 意愿标记：以后即使录屏授权被系统回收，也知道应该自动恢复
        settings.guardEnabled = true
        // 本轮已成功恢复检测 → 重置「自动恢复录屏」的兜底计数（否则一小时内成功恢复 3 次后，
        // 后续杀后台就不会再自动弹授权框了，表现为“有时能自动授权有时不能”）
        runCatching { settings.projectionRestoreCount = 0 }
        isRunning = true
        consecutiveViolations = 0
        // 守护开始：开启卸载保护（停止守护后仍保留，直到用户走完卸载确认流程）；
        // 同时记一次真实守护统计（用于卸载挽留展示）。
        runCatching { com.focusguard.app.enhance.UninstallGuard.enable(this) }
        runCatching { com.focusguard.app.data.GuardStatsStore.onGuardStarted(this) }
        runCatching { com.focusguard.app.GuardianKeeper.ensure(this) }
        // 守护态也开始保活：双进程心跳 + 外置看门狗（不只是锁机期间）
        runCatching { com.focusguard.app.util.Heartbeat.touch(this, true) }
        runCatching { com.focusguard.app.service.KeeperService.start(this) }
        // 静音音频保活：守护期间循环播放 1 秒静音，降低被国产 ROM 清后台的概率
        runCatching { com.focusguard.app.util.SilentAudioKeepAlive.setActive(true) }
        // 亮屏守护时短时 WakeLock；熄屏后检测会进入省电节奏，不持有（避免整夜唤醒）
        runCatching {
            com.focusguard.app.util.GuardWakeLock.update(
                this, com.focusguard.app.util.ScreenState.isInteractive(this)
            )
        }
        // 守护态也要有跨进程自愈闹钟（进程被划掉后 AlarmManager 拉起）；
        // 同时确保 LockGuardService 在位——它承载着闹钟续环和保活巡检。
        runCatching { com.focusguard.app.service.LockGuardService.ensureRunning(this) }
        runCatching {
            com.focusguard.app.service.LockGuardAlarm.ensureScheduled(
                this, com.focusguard.app.service.LockGuardAlarm.RECOVERY_INTERVAL_MS
            )
        }
        heartbeatJob?.cancel()
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                runCatching { com.focusguard.app.util.Heartbeat.touch(this@MonitorService, true) }
                delay(2_000L)
            }
        }
        Thread {
            runCatching { com.focusguard.app.util.GuardShellWatchdog.start(applicationContext) }
        }.start()
        // 滚动窗跨服务重启保留（之前只用内存字段，重启就清零）
        runCatching {
            val raw = getSharedPreferences("violation_window", MODE_PRIVATE)
                .getString("events", "").orEmpty()
            violationWindow.restore(raw)
        }
        scheduler = AdaptiveScheduler(settings.intervalMinutes)
        smartScheduler = com.focusguard.app.token.SmartScheduler(settings.intervalMinutes)

        startMonitoringLoop()
        Log.d(TAG, "守护已启动，检测间隔 ${settings.intervalMinutes} 分钟")
    }

    private fun stopMonitoring() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        monitorJob?.cancel()
        monitorJob = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
        } catch (_: Exception) {
        }
        try {
            screenCapturer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "关闭截屏器失败：${e.message}")
        }
        try {
            mediaProjection?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "停止投影失败（已停止则忽略）：${e.message}")
        }

        screenCapturer = null
        mediaProjection = null
        pipeline = null

        // 状态复位必须在 try 之外：
        // 此前 mediaProjection.stop() 在部分 ROM 上抛异常会中断本函数，
        // isRunning 保持 true、界面显示"守护中"，但检测循环已死——
        // 主页表现为"巡检心跳停在 xx 秒前"。
        settings.serviceRunning = false
        isRunning = false

        // 通知位与锁机守护共用：守护还在跑就交接（DETACH 保留通知），
        // 否则守护会变成「前台服务但没有通知」，很快被系统回收
        if (LockGuardService.isRunning) {
            stopForeground(STOP_FOREGROUND_DETACH)
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        // 用户真正停止（guardEnabled=false 且没在锁机）→ 停掉保活组件；
        // 若只是投影丢失（guardEnabled 仍为 true）或仍在锁机，保留它们继续自愈
        if (!settings.guardEnabled && !lockState.isLocked) {
            runCatching { com.focusguard.app.data.GuardStatsStore.onGuardStopped(this) }
            runCatching { com.focusguard.app.util.Heartbeat.touch(this, false) }
            runCatching { com.focusguard.app.util.SilentAudioKeepAlive.setActive(false) }
            runCatching { com.focusguard.app.util.GuardWakeLock.release() }
            runCatching { com.focusguard.app.service.KeeperService.stop(this) }
            Thread {
                runCatching { com.focusguard.app.util.GuardShellWatchdog.stop(applicationContext) }
            }.start()
        }
        stopSelf()
        Log.d(TAG, "守护已停止")
    }

    private fun startMonitoringLoop() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            // 使用时长闸门的检查频率必须比 AI 检测密得多，
            // 否则用户超限后还能继续用好几分钟才被拦下
            var msUntilNextDetection = currentDetectionDelayMs()
            var seenRescheduleToken = rescheduleToken
            var keepaliveTick = 0

            while (isActive) {
                // 整个循环体加保护：任何环节抛异常（部分 ROM 的 queryUsageStats、
                // startActivity 等）都会终止协程 → 检测永久停止 → "开启守护后
                // 卡住、不弹日志"。异常记录后继续循环。
                try {
                    delay(USAGE_TICK_MS)
                    if (!isActive) break

                    // 锁机兜底：锁机状态激活但锁机页不在前台（被最近任务/滑动销毁、
                    // 进程被杀后服务重建）时，自动重新拉起锁机页
                    enforceLockReassert()

                    // 前台切换就尽快检测一次：不依赖无障碍事件（无障碍被杀/未授权时
                    // 进入游戏可能一直等到下一个定时检测，表现为"点进游戏没拦截"）。
                    runCatching {
                        val fgNow = ForegroundAppDetector.current(this@MonitorService)
                        if (!fgNow.isNullOrBlank() && fgNow != packageName && fgNow != lastForegroundPkg) {
                            lastForegroundPkg = fgNow
                            pendingForegroundJob?.cancel()
                            pendingForegroundJob = serviceScope.launch {
                                delay(FOREGROUND_QUICK_DELAY_MS)
                                if (pipeline != null) launchDetection(manualTest = false)
                            }
                        }
                    }

                    // 每个 tick 都累计使用时长并检查是否触发闸门
                    when (val verdict = usageTick()) {
                        is UsageTracker.Verdict.ShouldHardBlock -> {
                            handleHardBlock(verdict)
                            // 已封锁，本轮不必再花 token 做 AI 检测
                            msUntilNextDetection = currentDetectionDelayMs()
                            continue
                        }
                        is UsageTracker.Verdict.ShouldDetect -> {
                            // 越过「允许使用时间」，立刻转入检测模式而不等原定周期
                            if (!usageTriggeredDetection) {
                                usageTriggeredDetection = true
                                Log.d(
                                    TAG,
                                    appLabelOf(verdict.packageName) +
                                        " 已用 ${verdict.usedMinutes} 分钟" +
                                        "（允许 ${verdict.triggerMinutes}），开始 AI 检测"
                                )
                                msUntilNextDetection = 0L
                            }
                        }
                        UsageTracker.Verdict.Idle -> {
                            usageTriggeredDetection = false
                            lastHardBlockPkg = ""
                        }
                    }

                    // 心跳：证明循环还活着（排查"守护开着但不检测"用）
                    lastTickAt = System.currentTimeMillis()
                    // 进程心跳（每 15s）：:keeper 靠它判断主进程是否被杀
                    runCatching { com.focusguard.app.util.Heartbeat.touch(this@MonitorService, true) }
                    keepaliveTick++
                    // 每 ~30s 校验一次外置看门狗（被删/被杀就重建）
                    if (keepaliveTick % 2 == 0) {
                        Thread {
                            runCatching {
                                com.focusguard.app.util.GuardShellWatchdog.ensure(applicationContext)
                            }
                        }.start()
                    }

                    // 检测（AI 结果）完成 → 立即按新风险重排下次检测，而不是等旧倒计时
                    if (rescheduleToken != seenRescheduleToken) {
                        seenRescheduleToken = rescheduleToken
                        msUntilNextDetection = currentDetectionDelayMs()
                    }

                    msUntilNextDetection -= USAGE_TICK_MS
                    if (msUntilNextDetection <= 0) {
                        launchDetection(manualTest = false)
                        lastDetectionAt = System.currentTimeMillis()
                        msUntilNextDetection = currentDetectionDelayMs()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // 真正的协程取消（服务停止）→ 正常退出循环
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "巡检循环异常（已恢复，继续检测）：${e.message}")
                }
            }
        }
    }

    /**
     * 锁机兜底：锁机状态激活、锁机页不在前台且无答题页时，
     * 重新拉起锁机页。防止用户通过最近任务/滑动销毁锁机页绕过锁机。
     */
    private fun enforceLockReassert() {
        try {
            if (!lockState.isLocked || !lockState.shouldBlockNow) return
            // 悬浮窗已是主体：只要它还挂着就算受控，无需再拉 Activity
            if (com.focusguard.app.enforce.LockOverlayManager.isShowing) return
            // 答题页启动中或已创建时均让位；只认 foreground 会在
            // startActivity→onResume 的窗口里把锁机页顶回，造成答题自动退出。
            if (com.focusguard.app.enforce.UnlockChallengeActivity.active) return
            if (com.focusguard.app.enforce.LockScreenActivity.friendUnlockActive) return
            // 锁机页在前台也算受控
            // 用 foreground 而不是 instance != null：实例只在 onDestroy 清空，
            // 锁机页被切到后台后仍非空 ⇒ 这层兜底永远不会触发。
            if (com.focusguard.app.enforce.LockScreenActivity.foreground) return

            // 屏幕已熄灭：不拉起（拉起会把屏幕点亮）。亮屏后由下一次巡检恢复。
            if (!com.focusguard.app.util.ScreenState.isInteractive(this)) return

            Log.d(TAG, "锁机状态激活但无任何防线在前台，自动重新拉起")
            com.focusguard.app.enforce.LockScreenActivity.reassert(this)
        } catch (e: Exception) {
            Log.w(TAG, "锁机兜底拉起失败：${e.message}")
        }
    }

    /** 当前应等待的检测间隔，自适应开启时由调度器决定。 */
    private fun currentDetectionDelayMs(): Long {
        // 每次都读取最新设置的间隔——用户改完设置立即生效，
        // 不需要重启守护（此前用服务启动时的旧值，改设置后仍按旧间隔检测，
        // 表现为"设了 1 分钟却 3-4 分钟才检测一次"）
        val currentInterval = settings.intervalMinutes.coerceAtLeast(1)

        // ── 智能模式（默认）：秒级动态间隔 ──────────────
        val smart = smartScheduler
        if (settings.smartScheduleEnabled && smart != null) {
            smart.updateBase(currentInterval)
            val screenOn = try {
                getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
            } catch (e: Exception) {
                true
            }
            val fgInfo = try {
                com.focusguard.app.detection.AppClassifier
                    .classifyForegroundApp(this, categoryStore)
            } catch (e: Exception) {
                null
            }
            val fg = fgInfo?.packageName
            // 让调度器学习该应用的停留时长
            smart.onForegroundApp(fg)
            val seconds = smart.nextDelaySeconds(
                screenOn = screenOn,
                foregroundPackage = fg,
                lastWasError = lastDetectionWasError,
                foregroundCategory = fgInfo?.category
            )
            // 暴露给 UI 展示
            smartIntervalSeconds = seconds
            smartRiskPercent = (smart.currentRisk() * 100).toInt()
            smartReason = smart.lastReason
            return seconds * 1000L
        }

        // ── 传统自适应（倍率）──────────────────────────
        val sched = scheduler
        if (settings.adaptiveIntervalEnabled && sched != null) {
            // 用当前倍率 × 最新基准间隔（倍率上限已温和化为 2x）
            val mult = sched.currentMultiplier().toDouble()
            val delayMs = (currentInterval * 60_000L * mult).toLong()
            return delayMs.coerceAtLeast(currentInterval * 30_000L)
        }
        return currentInterval * 60_000L
    }

    /**
     * 采样一次前台应用并累计使用时长。
     *
     * 排除自身与封锁界面：否则用户被封锁后停留在封锁页，
     * 封锁页自己的驻留时间会被算进被封应用的时长。
     */
    private fun usageTick(): UsageTracker.Verdict {
        // 计时与检测闸门必须用同一个「前台」来源：此前计时用聚合 UsageStats、
        // 闸门用「聚合 + 无障碍窗口」，只被无障碍识别到的应用会被跳过检测却从不计时。
        val pkg = ForegroundAppDetector.current(this)
            ?: AppClassifier.classifyForegroundApp(this, categoryStore)?.packageName
        val countable = pkg?.takeUnless { it == packageName }
        return usageTracker.tick(countable)
    }

    /** 触发应用硬封锁：拉起全屏封锁页，并记入日志。 */
    private fun handleHardBlock(verdict: UsageTracker.Verdict.ShouldHardBlock) {
        // 边沿触发：同一应用连续 tick 命中时不再重复拉起与记账。
        // 此前每 15 秒 rebuild 一次封锁页（onNewIntent → recreate），
        // 表现为封锁页反复闪烁 + 日志被刷屏。
        if (verdict.packageName == lastHardBlockPkg) return
        lastHardBlockPkg = verdict.packageName
        // 锁机期间由锁机页执法，不再叠加应用封锁页（两个全屏页会互相顶）
        if (lockState.isLocked) {
            Log.d(TAG, "锁机中，应用封锁交给锁机页")
            return
        }
        // 超限判定可能落在「用户刚退出该应用」的一瞬间：这时只留状态不弹页，
        // 等他下次打开该应用由拦截路径挡住（否则会盖在当前应用上，用户报告的缺陷）。
        val stillThere = ForegroundAppDetector.isForeground(this, verdict.packageName) ||
            com.focusguard.app.access.GuardAccessibilityService.instance
                ?.liveWindowPackage() == verdict.packageName
        if (!stillThere) {
            Log.d(TAG, "${verdict.packageName} 已超限但当前不在该应用，不弹页")
            return
        }
        val label = runCatching {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(verdict.packageName, 0)
            ).toString()
        }.getOrDefault(verdict.packageName)

        Log.d(
            TAG,
            "$label 已用 ${verdict.usedMinutes} 分钟，超过上限 ${verdict.limitMinutes} 分钟，执行封锁"
        )

        if (com.focusguard.app.enforce.AppBlockOverlay.show(
                context = this,
                pkg = verdict.packageName,
                label = label,
                usedMinutes = verdict.usedMinutes,
                limitMinutes = verdict.limitMinutes,
                blockUntil = 0L
            )
        ) {
            return
        }
        AppBlockActivity.show(
            context = this,
            packageName = verdict.packageName,
            appLabel = label,
            usedMinutes = verdict.usedMinutes,
            limitMinutes = verdict.limitMinutes
        )

        logStore.addLog(
            DetectionLog(
                classification = "ENTERTAINMENT",
                confidence = 1f,
                reason = "$label 使用时长 ${verdict.usedMinutes} 分钟已达上限 ${verdict.limitMinutes} 分钟",
                action = "APP_BLOCK",
                source = DetectionSource.APP_CATEGORY.name,
                appLabel = label
            )
        )
    }

    /**
     * 上传前的隐私门（与检测管线 L0 同一套判定）。
     * 返回非空表示这次不该截屏、不该上传。
     */
    private fun privacySkipReason(screenText: String?): String? {
        val candidates = listOfNotNull(
            ForegroundAppDetector.current(this),
            com.focusguard.app.access.GuardAccessibilityService.instance?.currentWindowPackage()
        ).filter { it.isNotBlank() && it != packageName }.distinct()
        for (c in candidates) {
            if (settings.aiPrivacyLearning &&
                com.focusguard.app.privacy.SensitiveLearning.isMarked(this, c)
            ) {
                return "AI 标记的敏感应用（$c）"
            }
            val label = runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(c, 0)).toString()
            }.getOrDefault(c)
            if (com.focusguard.app.privacy.PrivacyGuard.isSensitive(
                    c, label, settings.sensitiveApps, useBuiltin = settings.builtinPrivacyHints
                )
            ) {
                return "敏感应用：$label"
            }
        }
        if (settings.contentPrivacyCheck && !screenText.isNullOrBlank()) {
            com.focusguard.app.privacy.ContentPrivacy.inspect(screenText)?.let { return "内容兜底：$it" }
        }
        return null
    }

    private fun appLabelOf(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private var lastRuleSkipPkg = ""
    private var lastRuleSkipAt = 0L

    /** 时长规则跳过的日志：同一应用 10 分钟内只记一条，避免日志被刷屏。 */
    private fun noteRuleSkip(pkg: String) {
        val now = System.currentTimeMillis()
        if (pkg == lastRuleSkipPkg && now - lastRuleSkipAt < 600_000L) return
        lastRuleSkipPkg = pkg
        lastRuleSkipAt = now
        val label = appLabelOf(pkg)
        logStore.addLog(
            DetectionLog(
                classification = "NEUTRAL",
                confidence = 1f,
                reason = "$label 已设置使用时长，到点前只计时、不做 AI 检测",
                action = "NONE",
                source = DetectionSource.APP_CATEGORY.name,
                appLabel = label
            )
        )
    }

    private suspend fun performDetection(isManualTest: Boolean) {
        val activePipeline = pipeline ?: return

        // 锁机期间无需继续检测，省电也省 token
        if (!isManualTest && lockState.isLocked) {
            Log.d(TAG, "锁机中，跳过本轮检测")
            return
        }

        // 设了使用时长规则的应用：到「允许使用时间」之前不做 AI 检测，只计时。
        // 到点后由 usageTick 的 ShouldDetect 接管检测（只设「最多使用时间」的，
        // 到点直接封锁）；没设规则的应用行为完全不变。
        // （用户报告「设置了应用允许使用的时长后还会触发 AI 检测」——
        //   指的是到点之前不该触发。）
        if (!isManualTest) {
            val fgPkg = ForegroundAppDetector.bestPackage(this, categoryStore)
            val gated = fgPkg?.takeIf { pkg ->
                val rule = usageRuleStore.getRule(pkg) ?: return@takeIf false
                // 只有设了「允许使用时间」（triggerMinutes）才在到点前跳过检测；
                // 只设「最多使用时间」的应用全程正常检测（AI 判娱乐即提前封锁）。
                val startAt = rule.triggerMinutes ?: return@takeIf false
                val used = (usageRuleStore.getTodaySeconds(pkg) / 60).toInt()
                used < startAt
            }
            if (gated != null) {
                noteRuleSkip(gated)
                return
            }
        }

        val outcome = try {
            activePipeline.detect(mediaProjection)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 协程真正被取消（服务停止/被杀）→ 静默向上传播，不记录假错误。
            // 注意：判断要反过来——此前写成 isActive 时 rethrow，导致
            // 真正的取消被当成"检测异常：StandaloneCoroutine was cancelled"
            // 记入日志（误导排查）。
            if (!kotlin.coroutines.coroutineContext.isActive) throw e
            // 协程仍活跃的"假取消"（个别库抛的 TimeoutCancellationException）
            // 按普通异常记录，避免整个检测循环被误杀
            Log.e(TAG, "检测流程异常（假取消）", e)
            DetectionOutcome(
                classification = "NEUTRAL",
                confidence = 0f,
                reason = "检测异常：${e.message}",
                source = DetectionSource.ERROR
            )
        } catch (e: Exception) {
            Log.e(TAG, "检测流程异常", e)
            DetectionOutcome(
                classification = "NEUTRAL",
                confidence = 0f,
                reason = "检测异常：${e.message}",
                source = DetectionSource.ERROR
            )
        }

        lastOutcome = outcome
        Log.d(TAG, "检测结果 ${outcome.classification} ${outcome.confidence} 来源=${outcome.source}")

        // 置信分档：≥阈值 1 票；0.60~阈值 半票（只加密采样，不提醒）；<0.60 不计票
        val vote = when {
            outcome.classification != "ENTERTAINMENT" -> 0.0
            outcome.confidence >= settings.confidenceThreshold -> 1.0
            outcome.confidence >= 0.6f -> 0.5
            else -> 0.0
        }
        val needVotes = settings.consecutiveViolations.coerceAtLeast(1).toDouble()

        var action = "NONE"
        if (vote > 0.0) {
            if (vote >= 1.0) consecutiveViolations++
            val pkgKey = outcome.packageName.ifBlank { "?" }
            val hits = violationWindow.record(pkgKey, System.currentTimeMillis(), vote)
            runCatching {
                getSharedPreferences("violation_window", MODE_PRIVATE).edit()
                    .putString("events", violationWindow.serialize()).apply()
            }
            action = if (hits >= needVotes) {
                consecutiveViolations = 0
                violationWindow.clearPkg(pkgKey)
                runCatching {
                    getSharedPreferences("violation_window", MODE_PRIVATE).edit()
                        .putString("events", violationWindow.serialize()).apply()
                }
                if (isManualTest) {
                    // 手动测试只报告结果，不真的锁机
                    "WARN"
                } else {
                    enforceWithAlert(outcome)
                }
            } else if (vote >= 1.0) {
                // 未达票数：只弹提醒，不锁机（提前给用户信号）
                if (settings.aiAlertEnabled) {
                    AlertNotifier.alertEntertainment(
                        context = this,
                        title = "⚠️ 检测到娱乐行为",
                        message = outcome.reason,
                        countdownSeconds = 0
                    )
                }
                // 智能调度：每次提醒后间隔折半，尽快确认用户是否收手
                smartScheduler?.onWarned()
                "WARN"
            } else {
                // 半票：边界置信，不打扰用户，只加密采样
                smartScheduler?.onWarned()
                "SUSPECT"
            }
        } else if (outcome.source != DetectionSource.ERROR) {
            // 滚动窗：非违规不清零（原「连续计数」会被中性/隐私/错误清零，大间隔下永远凑不够）
            consecutiveViolations = 0
            // 已回到学习/中性状态：撤掉之前的提醒横幅
            AlertNotifier.cancelAlert(this)
            smartScheduler?.onCalm()
        }

        logStore.addLog(
            DetectionLog(
                classification = outcome.classification,
                confidence = outcome.confidence,
                reason = outcome.reason,
                action = action,
                source = outcome.source.name,
                appLabel = outcome.appLabel
            )
        )

        // 调度反馈：学习→逐步放宽间隔，娱乐→立刻加密
        try {
            if (outcome.source == DetectionSource.PRIVACY_SKIP) {
                // 隐私跳过不含任何行为信息：不参与风险计算，
                // 否则"打开银行 app"会被当成中性 0.35 混入 EWMA，无谓推高风险
                lastDetectionWasError = false
            } else {
                scheduler?.onResult(outcome.classification)
                // 智能调度：风险 EWMA 更新 + 错误退避标记
                lastDetectionWasError = outcome.source == DetectionSource.ERROR
                smartScheduler?.onDetectionResult(
                    outcome.classification,
                    isError = lastDetectionWasError
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "调度反馈失败：${e.message}")
        }

        updateNotification(outcome)
    }

    /**
     * 宽限期结束时真正会执行的动作，用于提醒文案。
     * 选了「仅锁该软件」就说"锁定「应用名」"，不再一律写"锁机"。
     */
    private fun pendingActionText(outcome: DetectionOutcome): String =
        when (settings.enforcementMode) {
            com.focusguard.app.data.Settings.EnforcementMode.APP_BLOCK ->
                if (outcome.appLabel.isNotBlank()) "将锁定「${outcome.appLabel}」" else "将锁定该应用"
            com.focusguard.app.data.Settings.EnforcementMode.WARN -> "只会再提醒一次"
            else -> "将自动锁机"
        }

    /**
     * 宽限期复检：用户是否已经切回学习状态。
     *
     * 三级判定，任何一级命中即视为已收手：
     * ① 前台应用是学习/办公类（换应用）；
     * ② 屏幕文字命中学习特征词（同一应用内换内容，如视频 App 的学习频道）；
     * ③ [deep] 为 true 时让 AI 看一次当前画面（仅宽限结束时做一次，受配额限制）。
     */
    private suspend fun hasSwitchedToStudy(deep: Boolean): Boolean {
        // ① 应用级（统一的实时前台判定）
        val fg = ForegroundAppDetector.bestPackage(this, categoryStore)
            ?.let { AppClassifier.classifyPackage(this, it, categoryStore) }
        if (fg != null && AppClassifier.classifyByAppInfo(fg) == "STUDY_WORK") return true

        // ② 屏幕文字（本地）
        val text = runCatching {
            com.focusguard.app.detection.ScreenTextReader.readCurrentScreenText()
        }.getOrNull()
        if (!text.isNullOrBlank()) {
            when (AppClassifier.classifyByScreenText(
                text, settings.studyKeywordList(), settings.entertainmentKeywordList()
            )) {
                "STUDY_WORK" -> {
                    Log.d(TAG, "屏幕文字命中学习特征，视为已切回学习")
                    return true
                }
                // 文字已明确是娱乐内容：不必再花一次 AI 调用
                "ENTERTAINMENT" -> {
                    Log.d(TAG, "屏幕文字仍为娱乐内容，不做深度复检")
                    return false
                }
            }
        }

        // ③ 深度：AI 看一眼当前画面
        if (deep) {
            // 隐私门：此前这里直接截屏上传，绕过了敏感应用名单、内置特征与内容兜底
            // —— 用户在被判娱乐后的宽限期内切到银行/支付页面，会把该界面截图发出去。
            if (settings.textOnlyUpload) {
                Log.d(TAG, "已开启「仅上传屏幕文字」：宽限期复检不做截图上传")
                return false
            }
            val privacyReason = if (settings.privacyProtectEnabled) privacySkipReason(text) else null
            if (privacyReason != null) {
                com.focusguard.app.privacy.PrivacyStats.recordSkip(this, "宽限期复检：$privacyReason")
                Log.d(TAG, "宽限期复检命中隐私保护（$privacyReason），不截屏、不上传")
                return false
            }
            val projection = mediaProjection
            val capturer = screenCapturer
            if (projection != null && capturer != null && tokenBudget.canCallAi()) {
                val capture = runCatching { capturer.capture(projection) }.getOrNull()
                if (capture != null) {
                    val key = settings.apiKey
                    if (key.isNotBlank()) {
                        val result = runCatching {
                            aiClient.analyzeScreen(
                                imageBytes = capture.jpegBytes,
                                baseUrl = settings.apiBaseUrl,
                                apiKey = key,
                                modelName = settings.modelName,
                                whitelist = settings.whitelist,
                                customPrompt = settings.aiCustomPrompt,
                                apiFormat = settings.apiFormat,
                                enforcementHint = settings.enforcementHint()
                            )
                        }.getOrNull()
                        capture.recycle()
                        if (result != null) {
                            // 只有真拿到结果才记账（此前调用失败也照记，虚增今日消耗），
                            // 并补记「今日已上传」（首页统计此前少算这一路）
                            tokenBudget.recordCall()
                            com.focusguard.app.privacy.PrivacyStats.recordUpload(this)
                        }
                        if (result != null &&
                            result.classification == "STUDY_WORK" &&
                            result.confidence >= settings.confidenceThreshold
                        ) {
                            Log.d(TAG, "AI 复检为学习状态，视为已切回学习")
                            return true
                        }
                    }
                }
            }
        }
        return false
    }

    /**
     * 达到执法条件时的处理：先弹横幅提醒 + 宽限期，再真正锁机。
     *
     * 宽限期内用户切回学习类应用即可免锁——由 [gracePeriodJob] 复检前台应用。
     * 关闭"提醒后锁机"或宽限秒数为 0 时立即锁机（旧行为）。
     */
    private fun enforceWithAlert(outcome: DetectionOutcome): String {
        val delaySeconds = if (settings.aiAlertEnabled) settings.aiAlertDelaySeconds else 0
        // 留痕：用户反馈「没弹窗就锁机」时，靠这行区分是「提醒被关/宽限为0」
        // 还是「走了定时锁机等不经提醒的路径」
        Log.d(
            TAG,
            "执法路径：提醒开关=${settings.aiAlertEnabled} 宽限=${delaySeconds}s " +
                "来源=${outcome.source} 判定=${outcome.classification} 原因=${outcome.reason}"
        )

        if (delaySeconds <= 0) {
            AlertNotifier.alertEntertainment(
                context = this,
                title = if (settings.enforcementMode == com.focusguard.app.data.Settings.EnforcementMode.APP_BLOCK)
                    "🔒 已锁定该应用" else "🔒 已锁机",
                message = outcome.reason
            )
            return doEnforce(outcome)
        }

        // 弹提醒 + 倒计时说明
        AlertNotifier.alertEntertainment(
            context = this,
            title = "⚠️ 检测到娱乐行为",
            message = outcome.reason,
            countdownSeconds = delaySeconds,
            actionText = pendingActionText(outcome)
        )

        // 宽限期内轮询复检 + 结束时深度复检：只要已经切回学习状态就免执法。
        // 「切回学习」不限于换应用——同一个应用内换到学习内容（例如视频 App 的
        // 游戏频道切到学习频道）同样算，因此判定分三级：
        //   ① 前台应用本身是学习/办公类 → 直接免
        //   ② 屏幕文字命中学习特征词（本地，零成本，每 2 秒轮询）→ 免
        //   ③ 到期前若干秒**提前**发起一次 AI 复检（AI 有网络延迟，等结束再问
        //      就来不及了），到点时直接用已经拿到的结果
        gracePeriodJob?.cancel()
        gracePeriodJob = serviceScope.launch {
            val totalMs = delaySeconds * 1000L
            // 提前量：最多 6 秒，窗口本身就短时取一半，保证有足够时间等 AI 返回
            val leadMs = minOf(6_000L, totalMs / 2)
            var deepVerdict: Boolean? = null
            var deepJob: Job? = null
            try {
                var waitedMs = 0L
                var switched = false
                while (waitedMs < totalMs) {
                    delay(2_000L)
                    waitedMs += 2_000L
                    // ② 本地判定：任何时刻命中学习就立即免执法
                    if (hasSwitchedToStudy(deep = false)) {
                        switched = true
                        break
                    }
                    // ③ 进入提前量窗口：只发起一次 AI 复检，结果留到到点时用
                    if (deepJob == null && waitedMs >= totalMs - leadMs) {
                        deepJob = serviceScope.launch { deepVerdict = hasSwitchedToStudy(deep = true) }
                    }
                }
                if (!switched && deepJob != null) {
                    // 到点：最多再等 3 秒收尾（正常早已返回），拿不到就按"仍在娱乐"处理
                    withTimeoutOrNull(3_000L) { deepJob?.join() }
                }
                switched = switched || deepVerdict == true

                if (switched) {
                    Log.d(TAG, "宽限期内已切回学习状态，免除本次执法")
                    AlertNotifier.cancelAlert(this@MonitorService)
                    val fgLabel = AppClassifier.classifyForegroundApp(this@MonitorService, categoryStore)
                        ?.label.orEmpty()
                    logStore.addLog(
                        DetectionLog(
                            classification = "STUDY_WORK",
                            confidence = 1f,
                            reason = if (settings.enforcementMode == com.focusguard.app.data.Settings.EnforcementMode.APP_BLOCK)
                                "宽限期内切回学习内容，免除本次应用锁定"
                            else "宽限期内切回学习内容，免除本次锁机",
                            action = "NONE",
                            source = DetectionSource.APP_CATEGORY.name,
                            appLabel = fgLabel.ifBlank { outcome.appLabel }
                        )
                    )
                    return@launch
                }

                Log.d(TAG, "宽限期结束仍在娱乐，执行执法")
                AlertNotifier.alertEntertainment(
                    context = this@MonitorService,
                    title = if (settings.enforcementMode == com.focusguard.app.data.Settings.EnforcementMode.APP_BLOCK)
                        "🔒 已锁定该应用" else "🔒 已锁机",
                    message = outcome.reason
                )
                val enforceAction = doEnforce(outcome)
                // 补记执法日志：宽限期路径在 performDetection 里记录的是"警告"，
                // 真正执法发生在这里——不补记的话用户会看到"明明锁了日志却显示警告"
                logStore.addLog(
                    DetectionLog(
                        classification = outcome.classification,
                        confidence = outcome.confidence,
                        reason = if (settings.enforcementMode == com.focusguard.app.data.Settings.EnforcementMode.APP_BLOCK)
                            "宽限期结束仍在娱乐，已锁定该应用" else "宽限期结束仍在娱乐，已执行锁机",
                        action = enforceAction, // LOCK / APP_BLOCK
                        source = outcome.source.name,
                        appLabel = outcome.appLabel
                    )
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 服务停止，正常退出
            } catch (e: Exception) {
                Log.w(TAG, "宽限期处理异常：${e.message}")
            }
        }
        return "WARN"
    }

    /** 真正执行执法动作（锁机 / 仅锁该软件 / 警告）。 */
    private fun doEnforce(outcome: DetectionOutcome): String {
        // 智能调度：执法后提醒计数归零、风险回落
        smartScheduler?.onEnforced()
        // 必须先落锁机状态、再拉起锁机页：LockScreenActivity 在 onResume 里
        // 发现「不在锁机中」会立刻 finish，先 enforce 会让锁机页只闪一下。
        if (settings.enforcementMode != Settings.EnforcementMode.WARN &&
            settings.enforcementMode != Settings.EnforcementMode.APP_BLOCK
        ) {
            // ── 安全闸门：锁机界面显示不出来时，绝不进入锁机 ──────────────
            // 悬浮窗权限被系统/ROM 关掉后，后台拉不起锁机页，但锁机状态照样会落，
            // 结果就是「冻结了一堆应用、却没有解锁入口」，用户必须手动打开本应用
            // 才能恢复 —— 实测过，这是最伤人的状态。
            com.focusguard.app.enhance.ShizukuEnhancer.ensureOverlayPermission(this)
            val hasOverlay = android.provider.Settings.canDrawOverlays(this)
            val hasA11y = com.focusguard.app.access.GuardAccessibilityService.instance != null
            if (!hasOverlay && !hasA11y) {
                Log.e(
                    TAG,
                    "无法显示锁机界面（悬浮窗权限已关闭、无障碍未连接），" +
                        "跳过本次锁机，避免冻结应用后没有解锁入口"
                )
                runCatching {
                    AlertNotifier.alertEntertainment(
                        context = this,
                        title = "⚠️ 锁机无法显示，本次未执行",
                        message = "「显示在其他应用上层」权限已被系统关闭。请到设置重新开启，否则锁机将无法生效。"
                    )
                }
                return "NEED_PERMISSION"
            }
            // 「执法瞬间锁屏」：先把屏幕灭掉，用户必须重新解锁设备才看到锁机界面
            if (com.focusguard.app.enhance.LockPolicies.isHardeningEnabled(
                    this, com.focusguard.app.enhance.LockPolicies.Hardening.LOCK_NOW
                )
            ) {
                Thread {
                    runCatching {
                        // 优先 Dhizuku（Device Owner）；没有它就退到系统「设备管理员」的 force-lock
                        if (!com.focusguard.app.enhance.DhizukuEnhancer.lockNow(applicationContext)) {
                            com.focusguard.app.enhance.AdminEnhancer.lockNow(applicationContext)
                        }
                    }
                }.start()
            }
            // 应用设置里配置的 AI 执法解锁强度；已在锁机时只加码不覆盖
            // （强度 3 的朋友密文由 startLock 内部生成）
            lockState.startLock(settings.lockMinutesOnViolation, "AI", settings.aiLockStrength)
        }
        return enforcer.enforce(
            settings.enforcementMode,
            outcome.reason,
            outcome.packageName,
            outcome.appLabel
        )
    }

    private fun updateNotification(outcome: DetectionOutcome) {
        // 所有检测结果都更新常驻通知（显示在通知栏）。
        // 该渠道为 IMPORTANCE_LOW（静默）：学习/工作时只显示、不弹出横幅、
        // 不响铃、不打扰；娱乐时的"弹出式提醒"由 AlertNotifier 独立负责。
        try {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            manager.notify(FocusGuardApp.NOTIFICATION_ID, buildNotification(outcome))
        } catch (e: Exception) {
            Log.w(TAG, "更新通知失败: ${e.message}")
        }
    }

    private fun buildNotification(outcome: DetectionOutcome?): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                // 复用已有任务，避免堆叠出第二个 MainActivity（否则返回键只关掉栈顶，
                // 任务非空 ⇒ 最近任务里继续留一张卡片）
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = when {
            outcome == null -> getString(R.string.notification_text)
            else -> buildString {
                append("判断：")
                append(
                    when (outcome.classification) {
                        "ENTERTAINMENT" -> "娱乐"
                        "STUDY_WORK" -> "学习/工作"
                        else -> "中性"
                    }
                )
                append("（${(outcome.confidence * 100).toInt()}%）")
                if (outcome.appLabel.isNotBlank()) {
                    append(" · ")
                    append(outcome.appLabel)
                }
                append("\n来源：")
                append(outcome.source.name)
                if (outcome.reason.isNotBlank()) {
                    append(" · ")
                    append(outcome.reason.replace('\n', ' ').take(80))
                }
            }
        }

        return Notification.Builder(this, FocusGuardApp.CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setStyle(
                android.app.Notification.BigTextStyle()
                    .bigText(text)
            )
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    /** 用户在最近任务里划掉应用：立刻安排自愈并用闹钟兜底（清单 stopWithTask=false）。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "应用任务被移除，安排守护自愈")
        runCatching {
            if (settings.guardEnabled || lockState.isLocked) {
                com.focusguard.app.util.Heartbeat.touch(this, true)
                com.focusguard.app.service.KeeperService.start(this)
                com.focusguard.app.service.LockGuardService.ensureRunning(this)
                // 1 秒后的闹钟独立于进程：即使本进程随即被清，也能把服务拉回来
                com.focusguard.app.service.LockGuardAlarm.schedule(this, 1_000L)
                com.focusguard.app.util.SelfHeal.onEntry(this, "monitor-task-removed")
            }
        }.onFailure { Log.w(TAG, "任务移除后安排自愈失败：${it.message}") }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 服务被系统直接销毁时也要释放投影，否则录屏会话残留到进程结束
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        serviceScope.cancel()
        settings.serviceRunning = false
        isRunning = false
        // 非用户主动停止（guardEnabled 仍为 true）时保留自愈闹钟，
        // 让 AlarmManager 把检测/授权恢复链路拉回来；主动停止时 guardEnabled 已为 false。
        if (settings.guardEnabled) {
            runCatching {
                com.focusguard.app.service.LockGuardAlarm.ensureScheduled(
                    this, com.focusguard.app.service.LockGuardAlarm.RECOVERY_INTERVAL_MS
                )
            }
        }
    }
}
