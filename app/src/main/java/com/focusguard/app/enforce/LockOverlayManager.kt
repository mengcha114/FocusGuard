package com.focusguard.app.enforce

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.focusguard.app.challenge.ChallengeGenerator
import com.focusguard.app.challenge.ChallengeQuestion
import com.focusguard.app.data.LockState
import com.focusguard.app.data.MemoStore
import java.util.concurrent.Executors

/**
 * 锁机主体：TYPE_APPLICATION_OVERLAY 全屏悬浮窗（纯传统 View）。
 *
 * ## 为什么悬浮窗是主体，而不是 Activity
 * Activity 有一堆无法回避的软肋：会被上滑手势销毁、被最近任务划掉、被系统
 * 内存回收、被 ROM 清理、被小窗/分屏压在下面。任何一次"掉出前台"到"被守护
 * 拉回"之间都是破解窗口（哪怕只有 300ms）。
 *
 * TYPE_APPLICATION_OVERLAY 是应用能申请的最高 z-order 窗口：
 * - 不属于任何 Task → 上滑手势、最近任务、清后台都动不了它
 * - z-order 高于普通 Activity、小窗、分屏
 * - 只要不主动 removeView 就一直挂在屏幕上，没有"窗口期"
 *
 * 所以现在的分工是：**悬浮窗常驻显示锁机界面**，Activity 只在答题时出场。
 * 无悬浮窗权限时才退回 Activity 方案（见 [LockGuardService]）。
 *
 * ## 按键拦截（关键加固）
 * 早期版本带 `FLAG_NOT_FOCUSABLE`，窗口完全不接收按键 → 返回键/侧滑手势直接
 * 穿透到下层应用，锁机形同虚设。现在窗口是 focusable 的，并在 root 上装
 * [KeyEvent] 监听吞掉返回/菜单等键；音量键放行（不影响用户调音量）。
 *
 * ## 自愈
 * [verifyAttached] 由守护巡检每 300ms 调用：若窗口被系统回收（进程被杀后
 * 重建、ROM 清理悬浮窗），立即重建。这是"锁死"的最后一道保险。
 *
 * ## 线程模型
 * WindowManager 的 addView / removeViewImmediate **必须在主线程**。
 * 所有窗口操作统一 post 到主线程 Handler 串行执行；show/hide/verifyAttached
 * 可被任意线程调用（守护协程、Activity 回调）。
 *
 * ## 为什么不用 Compose（教训）
 * ComposeView 挂在 WindowManager 上会崩：`ViewTreeLifecycleOwner not found`
 * （Compose 的 WindowRecomposer 需要 Activity 窗口上下文）。传统 View 零依赖。
 */
object LockOverlayManager {

    private const val TAG = "LockOverlayManager"

    /**
     * hide 后拒绝重新 show 的冷却时长。
     *
     * 仅用于答题流程：hide → 答题页启动之间若被 guardTick 立即重 show，
     * 会把答题页盖住（表现为"点了没反应"）。锁机主体显示走 [show] 的
     * force 路径，不受冷却影响。
     */
    private const val HIDE_COOLDOWN_MS = 1200L

    /** 覆盖层是否当前可见（主线程维护，volatile 供任意线程读取）。 */
    @Volatile
    var isShowing: Boolean = false
        private set

    private var windowManager: WindowManager? = null
    private var overlayRoot: FrameLayout? = null

    /** 当前草稿纸窗口（独立窗口承载，看门狗重挂锁机页后要把它重新置顶）。 */
    @Volatile private var scratchWindowView: View? = null

    /**
     * 打开草稿纸的回调。
     *
     * 答题页的「提交答案/换一题」那一排在另一个函数里构建，拿不到
     * buildChallengeContent 的局部 lambda，所以用一个字段把它暴露出去。
     */
    @Volatile private var openScratchpadFn: (() -> Unit)? = null

    /**
     * 统一移除草稿纸窗口。
     *
     * 它是个独立的 WindowManager 窗口，不属于锁机窗口的视图树，
     * 所以 cleanup/旋转/重进答题都必须显式移除，否则会残留在屏幕上
     * （半透明画布盖住桌面），而且旧实例还持有全部笔迹，内存只增不减。
     */
    private fun removeScratchWindow() {
        val v = scratchWindowView ?: return
        runCatching {
            com.focusguard.app.access.GuardAccessibilityService.instance?.removeExtraOverlay(v)
        }
        runCatching {
            lastContext?.getSystemService(android.view.WindowManager::class.java)
                ?.removeViewImmediate(v)
        }
        scratchWindowView = null
        scratchpadView = null
        Log.d(TAG, "草稿纸窗口已移除")
    }

    /** 销毁当前承载的所有 Compose 宿主（切换界面/隐藏窗口前必须调用，避免 Lifecycle 泄漏）。 */
    private fun destroyComposeViews() {
        lockComposeView?.let { runCatching { destroyOverlayCompose(it) } }
        lockComposeView = null
        challengeComposeView?.let { runCatching { destroyOverlayCompose(it) } }
        challengeComposeView = null
        friendComposeView?.let { runCatching { destroyOverlayCompose(it) } }
        friendComposeView = null
        selfTalkComposeView?.let { runCatching { destroyOverlayCompose(it) } }
        selfTalkComposeView = null
    }

    /** 清空悬浮窗内容并销毁旧的 Compose 宿主。 */
    private fun clearRootContent(root: ViewGroup) {
        root.removeAllViews()
        destroyComposeViews()
    }

    /** 统一构建带全局主题（原生 / Mochi / Miuix）的悬浮窗 Compose 视图。 */
    private fun buildOverlayComposeView(
        context: Context,
        content: @Composable () -> Unit
    ): ComposeView {
        val view = overlayComposeView(context) {
            com.focusguard.app.ui.kit.AppThemeRoot(overlay = true) { content() }
        }
        view.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        return view
    }

    /** 首次解析题库可能耗时数百毫秒：提前在后台加载，避免第一次点「答题解锁」卡主线程。 */
    private fun prewarmQuestionBank(context: Context) {
        overlayBgExecutor.execute {
            runCatching { ChallengeGenerator.prewarm(context.applicationContext) }
        }
    }

    /** 悬浮窗展示/回到锁机页时，后台预生成下一道题，点击答题即可立即显示。 */
    private fun prefetchChallenge(context: Context, lockState: LockState) {
        val appCtx = context.applicationContext
        val want = if (lockState.unlockStrength == 2) 5 else 1
        val cur = prefetchedQuestion
        if (cur != null && cur.requiredCorrect == want && !cur.forPause &&
            System.currentTimeMillis() - cur.at < 10 * 60_000L
        ) return
        val difficulty = if (want >= 3) 3 else 2
        overlayBgExecutor.execute {
            runCatching {
                val q = ChallengeGenerator(appCtx).generate(difficulty = difficulty)
                prefetchedQuestion = PrefetchedQuestion(q, want, false, System.currentTimeMillis())
            }.onFailure { Log.w(TAG, "预生成题目失败：${it.message}") }
        }
    }

    /** 新建答题会话：有预生成题直接复用；否则先显示界面，后台生成后再填充（不阻塞点击）。 */
    private fun createChallengeSession(
        context: Context,
        lockState: LockState,
        requiredCorrect: Int,
        forPause: Boolean
    ): OverlayChallengeSession {
        val want = requiredCorrect.coerceAtLeast(1)
        val pre = prefetchedQuestion
        val usable = pre != null && pre.requiredCorrect == want && pre.forPause == forPause &&
            System.currentTimeMillis() - pre.at < 10 * 60_000L
        if (usable && pre != null) {
            prefetchedQuestion = null
            return OverlayChallengeSession(
                initialQuestion = pre.q,
                requiredCorrect = want,
                forPause = forPause,
                initialRefreshCount = lockState.challengeRefreshCount
            )
        }
        val session = OverlayChallengeSession(
            initialQuestion = null,
            requiredCorrect = want,
            forPause = forPause,
            initialRefreshCount = lockState.challengeRefreshCount
        )
        val appCtx = context.applicationContext
        overlayBgExecutor.execute {
            runCatching {
                val q = ChallengeGenerator(appCtx).generate(difficulty = if (want >= 3) 3 else 2)
                uiHandler.post {
                    if (challengeSession !== session || !isShowing) return@post
                    session.question = q
                    session.preparing = false
                    session.startedAt = android.os.SystemClock.elapsedRealtime()
                    session.secondsLeft = q.timeLimitSec.coerceAtLeast(30)
                    if (isChallengeMode) {
                        startQuestionTimer(appCtx, lockState, session)
                    }
                }
            }.onFailure { e ->
                Log.e(TAG, "生成题目失败：${e.message}", e)
                uiHandler.post {
                    if (challengeSession !== session) return@post
                    session.preparing = false
                    session.question = ChallengeQuestion(
                        question = "题目生成失败，请点击「换一题」重试",
                        answer = "",
                        explanation = "",
                        timeLimitSec = 120
                    )
                    session.secondsLeft = 120
                }
            }
        }
        return session
    }

    /** 打开草稿纸浮层（答题页 Compose 版与原生版共用）。 */
    private fun openScratchpadFor(context: Context, session: OverlayChallengeSession) {
        val p = palette(context)
        var view = scratchpadView
        if (view == null) {
            val created = ScratchpadOverlayView(
                context = context,
                palette = p,
                questionProvider = {
                    challengeSession?.question?.question ?: session.question.question
                },
                onClose = { removeScratchWindow() }
            )
            scratchpadView = created
            val wm = context.getSystemService(android.view.WindowManager::class.java)
            val lp = scratchWindowParams()
            scratchWindowView = created
            val a11y = com.focusguard.app.access.GuardAccessibilityService.instance
            val viaA11y = a11y?.attachExtraOverlay(created, lp) == true
            var added = viaA11y
            if (!added) {
                added = runCatching { wm?.addView(created, lp); true }.getOrDefault(false)
            }
            Log.d(TAG, "草稿纸窗口挂载：$added（通道=${if (viaA11y) "31层无障碍" else "12层应用悬浮窗"}）")
            if (!added) {
                Log.w(TAG, "草稿纸两种通道都挂载失败（31 层与 12 层）")
                scratchWindowView = null
                scratchpadView = null
                return
            }
            view = created
        } else {
            view.visibility = View.VISIBLE
            view.bringToFront()
        }
        val current = view ?: return
        current.refreshQuestionBanner()
        runCatching { current.resetViewport() }
    }

    /**
     * 锁机页卡片圆角：跟随「外观 → 卡片 → 圆角」的滑动值（6–40dp）。
     * 之前这里写死 12/20dp，用户在设置里调圆角对锁机页完全无效。
     */
    private fun cardRadiusPx(context: Context): Float {
        val dp = when (com.focusguard.app.ui.kit.AppUiState.kit) {
            com.focusguard.app.ui.kit.AppUiKit.MOCHI -> 26f
            com.focusguard.app.ui.kit.AppUiKit.MIUIX -> 16f
            else -> com.focusguard.app.ui.theme.AppearanceState.get(context).cardCorner.toFloat()
        }
        return dp * context.resources.displayMetrics.density
    }

    private fun scratchWindowParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            },
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
    /** 本次是否由无障碍覆盖层承载（决定用哪种方式移除）。 */
    @Volatile private var attachedViaA11y = false

    /**
     * 上次尝试挂无障碍覆盖层时的服务实例。
     *
     * 只在「无障碍服务换了一次连接」（新的 onServiceConnected）时重试一次升级：
     * 同一个实例挂不上就是挂不上，反复 remove + addView 只会让锁机页不停闪烁。
     */
    private var a11yTriedInstance: Any? = null

    /** 锁机页顶部模式胶囊的文本视图：让用户/客服一眼看出当前用哪种窗口承载锁机。 */
    private var modeBadgeText: TextView? = null

    /** 上次把锁机层重新提到最前的时刻（节流，避免频繁重建窗口抢焦点）。 */
    private var lastBumpAt = 0L

    /** 上一次扫描到的外来悬浮窗包集合（只在集合变化时重建窗口，避免固定 1.5s 一次闪烁）。 */
    private var lastForeignKey = ""

    /**
     * 外来悬浮窗看门狗。
     *
     * 国产 ROM 对 TYPE_ACCESSIBILITY_OVERLAY / TYPE_APPLICATION_OVERLAY 的层级处理
     * 各不相同，单靠窗口类型压不住所有悬浮窗（语音助手、加速球、聊天小气泡）。
     * 这里每 1.5s 检查一次：确认有别的应用覆盖层窗口时，优先把锁机窗口
     * **升级/重挂到无障碍覆盖层**（层级 31 > 应用悬浮窗 12），必要时再
     * remove + re-add 一次抢回同一层级里的最前位置。
     */
    private val overlayWatchdog = object : Runnable {
        override fun run() {
            try {
                if (isShowing) checkForeignOverlays()
            } catch (e: Exception) {
                Log.w(TAG, "外来悬浮窗检测失败：${e.message}")
            }
            // 无条件续约：被 hide / 答题模式吃掉一次也不能让看门狗永久停摆
            uiHandler.postDelayed(this, 1_500L)
        }
    }

    /** 探一次外来覆盖层；确认有东西盖在锁机页上方时才动手。 */
    private fun checkForeignOverlays() {
        val a11y = com.focusguard.app.access.GuardAccessibilityService.instance
        // 遮盖补丁：不依赖谁抢到 z-order，直接把外来悬浮窗那块盖掉
        // 只有当锁机主体还不是无障碍覆盖层时才需要补丁：
        // 我们已经在 31 层时本来就压着应用悬浮窗(12 层)，再多盖一层只会
        // 误伤系统窗口、在屏幕边缘留下色块（用户看到的白边就是它）。
        runCatching { a11y?.syncForeignPatches(isShowing && !attachedViaA11y) }
        val foreign = a11y?.foreignOverlayPackages().orEmpty()
        if (foreign.isEmpty()) {
            lastForeignKey = ""
            return
        }
        val key = foreign.sorted().joinToString(",")
        val now = System.currentTimeMillis()
        // 重建窗口会让锁机页闪一下，所以只在「包集合变了」或「同一批包已顶过 30s
        // 仍然压着」时才动手。真正的长期对手交给顶置守卫（冻结/强行停止）解决。
        if (key == lastForeignKey && now - lastBumpAt < 30_000L) return
        lastForeignKey = key
        lastBumpAt = now
        bumpToTop(foreign)
    }

    /** 把锁机窗口重新加入窗口管理器，抢回最前层级；顺带交给顶置守卫处理来源应用。 */
    private fun bumpToTop(foreign: List<String>) {
        uiHandler.post {
            try {
                val root = overlayRoot ?: return@post
                val wm = windowManager ?: return@post
                if (!attachedViaA11y && upgradeToA11yIfPossible(root)) {
                    // 已升级为无障碍覆盖层：它的层级本身就高于应用悬浮窗
                    Log.d(TAG, "检测到外来悬浮窗 $foreign，锁机层已升级为无障碍覆盖层")
                } else if (attachedViaA11y) {
                    // 无障碍覆盖层承载：只能用无障碍服务自己的 WindowManager 重挂
                    val a11y = com.focusguard.app.access.GuardAccessibilityService.instance
                    if (a11y != null && a11y.hasTopOverlay) {
                        attachedViaA11y = a11y.attachTopOverlay(root, buildLayoutParams())
                        if (!attachedViaA11y) {
                            // 重挂失败 = 锁机页此刻不在屏幕上（露桌），立刻用普通悬浮窗兜底
                            runCatching { wm.addView(root, buildLayoutParams()) }
                        }
                        Log.d(TAG, "检测到外来悬浮窗 $foreign，无障碍覆盖层已重挂（成功=$attachedViaA11y）")
                    }
                } else {
                    wm.removeViewImmediate(root)
                    wm.addView(root, buildLayoutParams())
                    Log.d(TAG, "检测到外来悬浮窗 $foreign，已把锁机层重新置顶（普通悬浮窗）")
                }
                refreshModeBadge()
                // 锁机窗口刚被 remove+add 过，草稿纸会被压回下面；重新置顶
                runCatching {
                    val ctx2 = lastContext ?: return@runCatching
                    scratchWindowView?.let { sv ->
                        if (sv.isAttachedToWindow) {
                            val wm2 = ctx2.getSystemService(android.view.WindowManager::class.java)
                            runCatching { wm2?.removeViewImmediate(sv) }
                            val a11y2 = com.focusguard.app.access.GuardAccessibilityService.instance
                            val lp2 = scratchWindowParams()
                            val ok = a11y2?.attachExtraOverlay(sv, lp2) == true ||
                                runCatching { wm2?.addView(sv, lp2); true }.getOrDefault(false)
                            Log.d(TAG, "看门狗重挂后草稿纸重新置顶：$ok")
                        }
                    }
                }
                root.requestFocus()
            } catch (e: Exception) {
                Log.w(TAG, "锁机层重新置顶失败：${e.message}")
            }
            // 交给既有顶置守卫：连续出现的会升级为冻结 / 强行停止
            try {
                val ctx = lastContext ?: return@post
                foreign.forEach { pkg ->
                    com.focusguard.app.enforce.LockTopGuard
                        .onForeignAboveLock(ctx, pkg)
                }
            } catch (e: Exception) {
                Log.w(TAG, "顶置守卫处理失败：${e.message}")
            }
        }
    }

    /**
     * 把当前用 TYPE_APPLICATION_OVERLAY 承载的锁机窗口升级为无障碍覆盖层（主线程）。
     *
     * 无障碍服务可能在锁机开始**之后**才连上（被 ROM 杀掉后重启、用户刚授权、
     * 首次锁机时服务尚未 onServiceConnected）。此前这种情况会一直停留在低层级的
     * 普通悬浮窗上，直到下一次重建窗口——这正是"改了无障碍覆盖层却没效果"的
     * 一个真实成因：窗口根本不在无障碍层。
     *
     * 每个服务实例只尝试一次：同实例挂不上再试也没用，反复重建只会闪烁。
     */
    private fun upgradeToA11yIfPossible(root: View): Boolean {
        if (attachedViaA11y) return false
        val a11y = com.focusguard.app.access.GuardAccessibilityService.instance ?: return false
        if (a11y === a11yTriedInstance) return false
        a11yTriedInstance = a11y
        val wm = windowManager ?: return false
        Log.i(TAG, "无障碍服务已连接，尝试把锁机窗口升级到无障碍覆盖层")
        return try {
            wm.removeViewImmediate(root)
            attachedViaA11y = a11y.attachTopOverlay(root, buildLayoutParams())
            if (!attachedViaA11y) {
                // 升级失败时必须立刻兜底，否则这段时间锁机页是空的（露桌）
                wm.addView(root, buildLayoutParams())
                Log.w(TAG, "升级无障碍覆盖层失败，已回退普通悬浮窗")
            } else {
                Log.i(TAG, "锁机窗口已升级为无障碍覆盖层（层级高于所有应用悬浮窗）")
            }
            refreshModeBadge()
            attachedViaA11y
        } catch (e: Exception) {
            Log.w(TAG, "升级无障碍覆盖层异常：${e.message}")
            if (!root.isAttachedToWindow) {
                runCatching { wm.addView(root, buildLayoutParams()) }
            }
            attachedViaA11y
        }
    }
    private var timeText: TextView? = null
    private var statusText: TextView? = null
    private var currentLockState: LockState? = null
    private var lastChallengeCallback: (() -> Unit)? = null
    private var lastPauseCallback: (() -> Unit)? = null
    private var lastContext: Context? = null

    /** Compose 锁机页：是否首帧已绘制 / 是否已判定不可用（连续超时两次才回退 View 版）。 */
    @Volatile private var composeFirstFrame = false
    @Volatile private var composeLockDisabled = false
    @Volatile private var composeTimeoutCount = 0
    private var lockComposeView: ComposeView? = null
    private var challengeComposeView: ComposeView? = null
    private var friendComposeView: ComposeView? = null
    private var selfTalkComposeView: ComposeView? = null
    private var overlayComposeOwner: OverlayComposeOwner? = null
    /** 模式胶囊文案的 Compose 可观察版本。 */
    private val modeLabelState = mutableStateOf("普通模式守护")

    // ── 题目预加载/后台生成 ─────────────────────────────
    private data class PrefetchedQuestion(
        val q: ChallengeQuestion,
        val requiredCorrect: Int,
        val forPause: Boolean,
        val at: Long
    )
    @Volatile private var prefetchedQuestion: PrefetchedQuestion? = null
    private val overlayBgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fg-overlay-bg").apply { isDaemon = true }
    }
    private var scratchpadView: ScratchpadOverlayView? = null

    /** Compose 锁机页的熔断记录：上次尝试是否崩在首帧之前。 */
    private fun composePrefs(context: Context) =
        context.getSharedPreferences("lock_overlay_compose", Context.MODE_PRIVATE)

    private val uiHandler = Handler(Looper.getMainLooper())
    private var clockRunnable: Runnable? = null
    private var lastHideAt = 0L

    // ── 悬浮窗内答题模式（防手势退出的核心） ────────────
    // 答题 UI 直接画在同一个 TYPE_APPLICATION_OVERLAY 窗口里：
    // 悬浮窗不属于任何 Task，系统手势（底部上滑/侧滑返回/最近任务）
    // 物理上无法作用于它——这是 Activity 方案永远做不到的。
    // 切换只是 root 的子 View 替换，没有任何窗口生命周期，零露桌。

    /** 当前是否处于答题模式（守护巡检据此完全放行，不打断答题）。 */
    @Volatile
    var isChallengeMode: Boolean = false
        private set

    /**
     * 当前是否处于朋友密码验证模式（强度 3）。
     * 与 [isChallengeMode] 同时置位：守护巡检/窗口重建让位自动覆盖。
     */
    @Volatile
    var isFriendUnlockMode: Boolean = false
        private set

    /** 答题会话状态（object 级字段：窗口被 ROM 回收重建后进度不丢）。 */
    private var challengeSession: OverlayChallengeSession? = null

    /** 答题通过回调：参数为 forPause（true=换取暂停，false=解锁）。 */
    private var challengePassedCallback: ((Boolean) -> Unit)? = null

    private var generatorRef: com.focusguard.app.challenge.ChallengeGenerator? = null

    /** 题目生成器：读取用户年级与去重记录，需要 Context。 */
    private fun generator(context: Context): com.focusguard.app.challenge.ChallengeGenerator =
        generatorRef ?: com.focusguard.app.challenge.ChallengeGenerator(context.applicationContext).also { generatorRef = it }

    // 锁机界面的时钟视图（每秒刷新）
    private var wallClockText: TextView? = null
    private var wallDateText: TextView? = null

    // 答题界面的可变视图引用（按键只更新文本，不整屏重建）
    private var challengeAnswerText: TextView? = null
    private var challengeFeedbackText: TextView? = null
    private var challengeProgressText: TextView? = null
    private var challengeQuestionText: TextView? = null
    private var challengeRefreshButton: Button? = null
    private var challengeKeyboardBox: LinearLayout? = null

    /** 键盘是否显示字母页（默认数字页）。 */
    private var challengeLetterPage by mutableStateOf(false)

    // ── 朋友密码验证模式（强度 3；与答题模式互斥，共用视图引用） ──
    private var friendUnlockInput by mutableStateOf("")
    private var friendUnlockFeedback by mutableStateOf("")
    private var friendUnlockCipherShown by mutableStateOf(false)

    /** 失焦抢焦节流/熔断（防与系统窗口拉锯致 ANR）：上次抢焦时间、失焦计数、窗口起点。 */
    private var lastFocusLossAt = 0L
    private var focusLossCount = 0
    private var focusLossWindowStart = 0L
    private var friendUnlockFeedbackIsError by mutableStateOf(false)
    /** 朋友密码明文多为字母，默认字母页。 */
    private var friendUnlockLetterPage by mutableStateOf(true)
    private var friendUnlockPassedCallback: (() -> Unit)? = null

    /** 当前界面的设计令牌（窗口重建/无 context 的刷新函数共用）。 */
    private var overlayPalette: com.focusguard.app.ui.theme.FocusColors.Palette? = null

    /** 答错 / 超时统一处理：计数，必要时进入冷却，否则显示解析后换题。 */
    private fun onWrong(context: Context, lockState: LockState, session: OverlayChallengeSession, msg: String) {
        generator(context).easeDifficulty = true
        session.easeNext = true
        // 记错题（悬浮窗解题是主路径，必须也记）：写存储放到后台线程，避免提交时卡主线程
        val wrongQuestion = session.question
        val wrongInput = session.input
        overlayBgExecutor.execute {
            runCatching {
                com.focusguard.app.data.MistakeStore(context.applicationContext).add(
                    com.focusguard.app.data.MistakeRecord(
                        question = wrongQuestion.question,
                        options = wrongQuestion.options,
                        answer = wrongQuestion.answer,
                        myAnswer = wrongInput,
                        explanation = wrongQuestion.explanation,
                        subject = wrongQuestion.subject,
                        kind = wrongQuestion.kind
                    )
                )
            }
        }
        val cooldown = lockState.recordWrongAnswer()
        session.freeWrongLeft = lockState.freeWrongLeft
        showFeedback(session, msg, isError = true)
        session.switching = true
        if (cooldown) {
            // 冷却由计时器接管显示与恢复
            session.cooling = true
            uiHandler.postDelayed({ session.switching = false }, 2800L)
            return
        }
        uiHandler.postDelayed({
            session.switching = false
            nextQuestion(context, lockState, session)
        }, 2800L)
    }

    /** 作答时限计时（每秒刷新进度行，超时算错并换题）。 */
    private var questionTimer: Runnable? = null

    private fun startQuestionTimer(context: Context, lockState: LockState, session: OverlayChallengeSession) {
        questionTimer?.let { uiHandler.removeCallbacks(it) }
        val tick = object : Runnable {
            override fun run() {
                if (challengeSession !== session) return
                val cooldown = lockState.cooldownRemainingMs
                if (cooldown > 0) {
                    // 答错次数用完：冷却中禁止作答，本题计时顺延
                    session.cooling = true
                    session.startedAt = android.os.SystemClock.elapsedRealtime()
                    val sec = ((cooldown + 999) / 1000).toInt()
                    session.cooldownSec = sec
                    challengeProgressText?.text = "冷却 %d:%02d".format(sec / 60, sec % 60)
                    showFeedback(
                        session,
                        "连续答错（${LockState.FREE_WRONG_ANSWERS} 次），请等待 %d:%02d 后继续答题".format(sec / 60, sec % 60),
                        isError = true
                    )
                    uiHandler.postDelayed(this, 1000L)
                    return
                }
                if (session.cooling) {
                    session.cooling = false
                    session.cooldownSec = 0
                    nextQuestion(context, lockState, session)
                    uiHandler.postDelayed(this, 1000L)
                    return
                }
                session.freeWrongLeft = lockState.freeWrongLeft
                if (session.preparing) {
                    session.secondsLeft = session.question.timeLimitSec.coerceAtLeast(30)
                    uiHandler.postDelayed(this, 1000L)
                    return
                }
                val limit = session.question.timeLimitSec.coerceAtLeast(30)
                val left = limit - ((android.os.SystemClock.elapsedRealtime() - session.startedAt) / 1000).toInt()
                session.secondsLeft = left.coerceAtLeast(0)
                val free = lockState.freeWrongLeft
                challengeProgressText?.text =
                    "${session.correctCount} / ${session.requiredCorrect} · ${left.coerceAtLeast(0)}s · 可错 $free"
                if (left <= 0 && !session.switching && !session.preparing) {
                    onWrong(context, lockState, session, "超时，算作答错。正确答案：${session.question.answer}")
                }
                uiHandler.postDelayed(this, 1000L)
            }
        }
        questionTimer = tick
        uiHandler.post(tick)
    }

    /** 是否具备悬浮窗权限——决定锁机走"悬浮窗主体"还是"Activity 兜底"。 */
    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * 答题 Activity 打开期间压制悬浮窗。
     *
     * 悬浮窗是 TYPE_ACCESSIBILITY_OVERLAY(31 层)，一旦重新显示就会盖住
     * 答题 Activity，用户既看不到题也点不到草稿纸（实测：有悬浮窗权限时
     * 草稿纸完全没法用）。所以答题期间宁可短暂"露桌"，也不能让悬浮窗回来。
     */
    @Volatile private var suppressUntilMs = 0L

    fun beginActivityChallenge() {
        suppressUntilMs = System.currentTimeMillis() + 15 * 60_000L
    }

    fun endActivityChallenge() {
        suppressUntilMs = 0L
    }

    fun isActivityChallengeActive(): Boolean =
        System.currentTimeMillis() < suppressUntilMs

    /**
     * 显示覆盖层（幂等）。任意线程可调用；窗口操作在内部切到主线程执行。
     *
     * @param force true 时忽略 hide 冷却（锁机主体显示用）。
     *              答题流程结束后的补位显示应传 false，避免盖住答题页。
     */
    fun show(
        context: Context,
        lockState: LockState,
        force: Boolean = false,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)? = null
    ) {
        // 答题 Activity 打开时不要重新显示悬浮窗，否则会把它盖住
        if (isActivityChallengeActive()) {
            Log.d(TAG, "答题进行中，跳过悬浮窗显示")
            return
        }
        if (isShowing) return
        if (!force) {
            val now = System.currentTimeMillis()
            if (now - lastHideAt < HIDE_COOLDOWN_MS) {
                Log.d(TAG, "覆盖层冷却中，跳过本次显示")
                return
            }
        }
        if (!canShow(context)) {
            Log.w(TAG, "缺少 SYSTEM_ALERT_WINDOW 权限，覆盖层不可用（走 Activity 兜底）")
            return
        }
        // 记住参数：窗口被系统回收后 verifyAttached 用它原样重建
        lastContext = context.applicationContext
        lastChallengeCallback = onStartChallenge
        lastPauseCallback = onRequestPause

        uiHandler.post {
            if (isShowing) return@post
            attachWindow(context, lockState, onStartChallenge, onRequestPause)
        }
    }

    /**
     * 同步显示覆盖层（仅主线程）。
     *
     * 用途：答题页被切走的瞬间（onPause 在主线程执行）**同步**挂载全屏
     * 覆盖层——不走 Handler 异步，画面刚切走就已被覆盖（<10ms），
     * 不给"切走 → 覆盖层出现"之间的空窗期做任何操作（防破解加固）。
     *
     * addView 无 InputDispatcher 竞态（竞态只存在于"removeView 后立即
     * startActivity"的组合），在生命周期回调中同步 addView 是安全的。
     */
    fun showNow(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)? = null
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "showNow 必须在主线程调用，已退回异步 show")
            show(
                context, lockState,
                force = true,
                onStartChallenge = onStartChallenge,
                onRequestPause = onRequestPause
            )
            return
        }
        if (isShowing) return
        if (!canShow(context)) {
            Log.w(TAG, "缺少 SYSTEM_ALERT_WINDOW 权限，覆盖层不可用（走 Activity 兜底）")
            return
        }
        lastContext = context.applicationContext
        lastChallengeCallback = onStartChallenge
        lastPauseCallback = onRequestPause
        attachWindow(context, lockState, onStartChallenge, onRequestPause)
    }

    /**
     * 窗口挂载主逻辑（必须在主线程调用）。
     * 由异步 [show] 与同步 [showNow] 共用，避免两份窗口构建代码漂移。
     */
    private fun attachWindow(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ) {
        if (isShowing) return
        if (UnlockChallengeActivity.active) {
            Log.d(TAG, "答题流程进行中，拒绝挂载悬浮窗")
            return
        }
        try {
            val appContext = context.applicationContext
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

            val root = object : FrameLayout(appContext) {
                /**
                 * 吞掉返回键：这是侧滑返回手势最终落到的按键事件。
                 * dispatchKeyEvent 比 OnKeyListener 更靠前，ROM 手势也走这里。
                 */
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    return when (event.keyCode) {
                        // 音量键放行：锁机不该妨碍用户调音量
                        KeyEvent.KEYCODE_VOLUME_UP,
                        KeyEvent.KEYCODE_VOLUME_DOWN,
                        KeyEvent.KEYCODE_VOLUME_MUTE -> super.dispatchKeyEvent(event)
                        // 其余全部吞掉（返回、菜单、搜索、多任务…）
                        else -> true
                    }
                }

                /**
                 * 捕获窗口外触摸（配合 FLAG_WATCH_OUTSIDE_TOUCH）。
                 * 任何窗口外/边缘触摸都触发系统栏重新隐藏与通知栏收起。
                 */
                override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
                    if (event.action == android.view.MotionEvent.ACTION_OUTSIDE) {
                        // 手指落在悬浮窗之外（含状态栏区域）：立即收起，不等待节流
                        hideSystemBars(this)
                        com.focusguard.app.access.GuardAccessibilityService.instance
                            ?.dismissNotificationShadeImmediate()
                    } else if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                        hideSystemBars(this)
                        notifyShadeDismiss()
                    }
                    return super.onTouchEvent(event)
                }

                /**
                 * 全屏按压/滑动事件预拦截：
                 * 顶部 90dp 区域内的触摸（DOWN/MOVE）全部阻断并收起通知栏。
                 * 固定绝对高度（替代 height*35%）：横屏时 height=短边，百分比覆盖不足。
                 */
                override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                    if (event.rawY < dp(appContext, 90)) {
                        hideSystemBars(this)
                        com.focusguard.app.access.GuardAccessibilityService.instance
                            ?.dismissNotificationShadeImmediate()
                        if (event.action == android.view.MotionEvent.ACTION_DOWN ||
                            event.action == android.view.MotionEvent.ACTION_MOVE
                        ) {
                            return true
                        }
                    }
                    return super.dispatchTouchEvent(event)
                }

                /** 旋转/横竖切换：重建当前界面为对应布局（进度由字段保留）。 */
                override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
                    super.onConfigurationChanged(newConfig)
                    val cur = currentLockState ?: return
                    showCurrentContent(this, appContext, cur, reveal = false)
                    hideSystemBars(this)
                }

                /**
                 * 失焦监听：被更高 z-order 的系统窗口（ANR 对话框/低电量/SIM 提示）
                 * 抢走焦点时，夺回焦点并重新隐藏系统栏。系统窗口盖顶期间
                 * isAttachedToWindow 仍为 true，verifyAttached 检测不到，只能靠这里。
                 *
                 * 节流 500ms + 熔断：与系统窗口高频拉锯会塞满主线程导致 ANR/被杀，
                 * 连续失焦 3 次后暂停抢焦 2s，只保留系统栏压制。
                 */
                override fun onWindowFocusChanged(hasFocus: Boolean) {
                    super.onWindowFocusChanged(hasFocus)
                    if (!hasFocus) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - focusLossWindowStart > 5_000L) {
                            // 5s 无失焦：重置计数窗口
                            focusLossCount = 0
                            focusLossWindowStart = now
                        }
                        focusLossCount++
                        hideSystemBars(this)
                        notifyShadeDismiss()
                        // 节流：500ms 内不重复抢焦；连续 3 次失焦 → 熔断（等窗口归零）
                        if (now - lastFocusLossAt >= 500L && focusLossCount < 3) {
                            lastFocusLossAt = now
                            requestFocus()
                        }
                    }
                }
            }.apply {
                background = buildBackground(appContext)
                isFocusableInTouchMode = true
                isFocusable = true
            }
            // Compose 在 onAttachedToWindow 里是从**窗口根**找三件套 owner 的：
            // 必须在把 root 挂进 WindowManager、添加任何 ComposeView 之前就设置好，
            // 否则会抛 ViewTreeLifecycleOwner not found 或崩溃熔断后回退旧 View 界面。
            runCatching { overlayComposeOwner = attachOverlayOwners(root) }
            // 窗口重建时若处于答题/朋友验证模式 → 恢复对应界面（进度保留）
            val session = challengeSession
            if (isChallengeMode && isFriendUnlockMode) {
                root.addView(buildFriendView(appContext, lockState))
            } else if (isChallengeMode && session != null) {
                root.addView(buildChallengeView(appContext, lockState, session))
            } else {
                root.addView(buildContent(appContext, lockState, onStartChallenge, onRequestPause))
            }
            // 优先挂到无障碍覆盖层：层级高于其它应用悬浮窗（AOSP 里 31 > 12）。
            // 必须把「成功 / 失败回退 / 服务未连接」三种情况分别记下来：
            // 失败回退时锁机页就只是普通悬浮窗，任何后加的应用悬浮窗都能盖住它。
            val a11y = com.focusguard.app.access.GuardAccessibilityService.instance
            if (a11y == null) {
                attachedViaA11y = false
                Log.i(
                    TAG,
                    "无障碍服务未连接：锁机窗口用 TYPE_APPLICATION_OVERLAY 承载，" +
                        "其它应用后加的悬浮窗可以盖在它上面"
                )
            } else {
                a11yTriedInstance = a11y
                attachedViaA11y = a11y.attachTopOverlay(root, buildLayoutParams())
                if (!attachedViaA11y) {
                    Log.w(
                        TAG,
                        "无障碍覆盖层挂载失败，回退 TYPE_APPLICATION_OVERLAY" +
                            "（外来悬浮窗可能盖住锁机页）"
                    )
                }
            }
            if (!attachedViaA11y) {
                wm.addView(root, buildLayoutParams())
            }
            root.requestFocus()
            hideSystemBars(root)

            windowManager = wm
            overlayRoot = root
            currentLockState = lockState
            isShowing = true
            startClock()
            refreshModeBadge()
            afterOverlayAttached()
            prefetchChallenge(appContext, lockState)
            Log.d(
                TAG,
                "锁机覆盖层已显示（悬浮窗主体，承载=" +
                    (if (attachedViaA11y) "accessibility-overlay" else "application-overlay") + "）"
            )
        } catch (e: Exception) {
            Log.e(TAG, "显示覆盖层失败：${e.message}")
            cleanupOnMain()
        }
    }

    /**
     * 校验窗口仍挂在屏幕上；被系统回收则原样重建。
     *
     * 守护巡检每 tick 调用。这是"进程被杀后重建 / ROM 清理悬浮窗"
     * 之后能自动恢复锁机的关键。
     */
    /**
     * 校验窗口仍挂在屏幕上；被系统回收则原样重建。
     * 由守护巡检每 tick 调用。
     */
    fun verifyAttached(
        context: Context? = lastContext,
        lockState: LockState? = currentLockState
    ) {
        if (!isShowing) return
        uiHandler.post {
            val root = overlayRoot ?: return@post
            if (root.isAttachedToWindow) {
                // 顺手把系统栏重新隐藏：部分 ROM 会在切换应用后重置
                hideSystemBars(root)
                // 无障碍服务可能在锁机中途才连上（被 ROM 重启 / 用户刚授权）：
                // 窗口还挂着时补一次升级，否则会一直停在低层级的普通悬浮窗上。
                upgradeToA11yIfPossible(root)
                return@post
            }
            Log.w(TAG, "覆盖层已被系统回收，立即重建")
            val ctx = lastContext
            val ls = currentLockState
            val cb = lastChallengeCallback
            val cbPause = lastPauseCallback
            cleanupOnMain()
            if (ctx != null && ls != null && cb != null) {
                show(ctx, ls, force = true, onStartChallenge = cb, onRequestPause = cbPause)
            } else if (context != null && lockState != null) {
                val savedCb = cb ?: {}
                show(context, lockState, force = true, onStartChallenge = savedCb, onRequestPause = cbPause)
            }
        }
    }

    /** 锁机结束：清空挑战会话与模式标志（防止第二次锁机复现旧答题界面）。 */
    fun resetChallengeState() {
        challengeSession = null
        isChallengeMode = false
        isFriendUnlockMode = false
    }

    /**
     * 空内容自愈：窗口还挂着但没有任何子 View（界面构建异常/被清空的兜底）
     * → 按当前模式重建内容。守护巡检调用，防止用户被锁死在空白里。
     */
    fun rebuildIfEmpty() {        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post { rebuildIfEmpty() }
            return
        }
        val root = overlayRoot ?: return
        if (root.childCount > 0) return
        val ctx = lastContext ?: return
        val state = currentLockState ?: return
        Log.w(TAG, "检测到空内容悬浮窗，按当前模式重建")
        showCurrentContent(root, ctx.applicationContext, state, reveal = false)
    }

    /**
     * 同步隐藏：仅允许主线程调用。
     *
     * 悬浮窗按钮点击后要立刻启动答题页——如果走异步 [hide]，
     * 答题页 onCreate 时悬浮窗可能还挂着，把答题页盖住
     * （用户看到的"点了没反应/闪一下"）。
     */
    fun hideNow() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "hideNow 必须在主线程调用，已退回异步 hide")
            hide()
            return
        }
        if (!isShowing) return
        lastHideAt = System.currentTimeMillis()
        cleanupOnMain()
        Log.d(TAG, "覆盖层已同步隐藏")
    }

    /** 隐藏并销毁覆盖层。任意线程可调用。 */
    fun hide() {
        uiHandler.post {
            if (!isShowing) return@post
            lastHideAt = System.currentTimeMillis()
            cleanupOnMain()
            Log.d(TAG, "覆盖层已隐藏")
        }
    }

    // ── 内容构建（纯传统 View） ──────────────────────────────

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** 系统「动画时长缩放」为 0 时跳过全部装饰动画（无障碍偏好，DESIGN.md §3.5）。 */
    private fun animationsOn(context: Context): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
    }.getOrDefault(true)

    /** 界面切换揭示：新界面淡入 + 12dp 上移（≤200ms）。 */
    private fun attachWithReveal(root: ViewGroup, view: View) {
        root.addView(view)
        if (!animationsOn(root.context)) return
        view.alpha = 0f
        view.translationY = dp(root.context, 12).toFloat()
        view.animate().alpha(1f).translationY(0f).setDuration(180L)
            .withEndAction {
                // 动画可能被窗口重建/旋转打断：结束态强制可见，杜绝 alpha 卡 0 白屏
                view.alpha = 1f
                view.translationY = 0f
            }
            .start()
        // 兜底：300ms 后无论动画状态如何都强制可见
        view.postDelayed({
            if (view.isAttachedToWindow) {
                view.alpha = 1f
                view.translationY = 0f
            }
        }, 300L)
    }

    /** 提交失败反馈：横向轻晃提示（仅装饰，不影响文字说明）。 */
    private fun shake(view: View) {
        if (!animationsOn(view.context)) return
        val d = dp(view.context, 6).toFloat()
        android.animation.ObjectAnimator.ofFloat(
            view, "translationX", 0f, -d, d, -d, d, 0f
        ).apply { duration = 260L }.start()
    }

    /** 深色渐变背景：比纯黑更有质感，也和锁机页视觉统一。 */
    private fun palette(context: Context): com.focusguard.app.ui.theme.FocusColors.Palette =
        com.focusguard.app.ui.theme.FocusColors.paletteForLockScreen(
            com.focusguard.app.data.Settings(context).themeMode,
            context
        )

    /** 传统 View 侧：令牌颜色 + 透明度的 `#AARRGGBB` 字符串。 */
    private fun tint(
        c: androidx.compose.ui.graphics.Color,
        alpha: Int
    ): String = String.format(
        "#%02X%s",
        alpha,
        com.focusguard.app.ui.theme.FocusColors.hex(c).substring(1)
    )

    /**
     * 悬浮窗背景：与 Compose 锁机页同源（[com.focusguard.app.ui.theme.AppearanceState]）。
     * 自定义图片 → 居中裁切 + 主题色遮罩；其余 → 主题渐变 + 角落光晕。
     */
    private fun buildBackground(context: Context): android.graphics.drawable.Drawable {
        val p = palette(context)
        // Mochi/Miuix 下不使用原生外观的背景图/渐变/光晕，避免原生设置泄漏到悬浮窗。
        if (com.focusguard.app.ui.kit.AppUiState.kit != com.focusguard.app.ui.kit.AppUiKit.FOCUS) {
            return GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.bg)))
            }
        }
        val a = com.focusguard.app.ui.theme.AppearanceState.get(context)
        val bg = android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.bg))
        val surface = android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.surface))
        val base: android.graphics.drawable.Drawable =
            if (a.background == com.focusguard.app.ui.theme.Appearance.BG_SOLID) {
                GradientDrawable().apply { setColor(bg) }
            } else {
                GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(surface, bg, bg))
            }
        val layers = mutableListOf(base)
        if (a.background == com.focusguard.app.ui.theme.Appearance.BG_IMAGE) {
            com.focusguard.app.ui.theme.AppearanceState.imageFile(context, a)?.let { f ->
                // 锁机浮现层也要画背景图：这里不能整图 ARGB_8888 解码，
                // 否则低内存机型在"锁机 + 选图后"容易 OOM（无 Java 栈的闪退）。
                runCatching {
                    val opts = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = 2
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                    android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
                }.getOrNull()?.let { bmp ->
                    layers += CenterCropDrawable(bmp)
                    layers += GradientDrawable().apply {
                        setColor(android.graphics.Color.parseColor(tint(p.bg, (a.imageDim.coerceIn(0, 90) * 255 / 100))))
                    }
                }
            }
        }
        if (a.glow) {
            val alpha = (0x66 * a.glowIntensity.coerceIn(10, 100) / 100)
            layers += GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = context.resources.displayMetrics.widthPixels * 0.85f
                setGradientCenter(0.85f, 0.08f)
                colors = intArrayOf(
                    android.graphics.Color.parseColor(tint(p.accent, alpha)),
                    android.graphics.Color.TRANSPARENT
                )
            }
            layers += GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = context.resources.displayMetrics.widthPixels * 0.8f
                setGradientCenter(0.1f, 0.8f)
                colors = intArrayOf(
                    android.graphics.Color.parseColor(tint(p.glow, alpha * 4 / 5)),
                    android.graphics.Color.TRANSPARENT
                )
            }
        }
        return android.graphics.drawable.LayerDrawable(layers.toTypedArray())
    }

    /** 居中裁切的位图 Drawable（悬浮窗自定义背景图用）。 */
    private class CenterCropDrawable(private val bmp: android.graphics.Bitmap) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val matrix = android.graphics.Matrix()
        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val scale = maxOf(b.width() / bmp.width.toFloat(), b.height() / bmp.height.toFloat())
            matrix.setScale(scale, scale)
            matrix.postTranslate(
                b.left + (b.width() - bmp.width * scale) / 2f,
                b.top + (b.height() - bmp.height * scale) / 2f
            )
            canvas.drawBitmap(bmp, matrix, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
    }

    /** 倒计时字体：与 Compose 锁机页一致（衬线 / 无衬线 / 等宽）。 */
    private fun lockTypeface(context: Context): Typeface =
        if (com.focusguard.app.ui.kit.AppUiState.kit != com.focusguard.app.ui.kit.AppUiKit.FOCUS) {
            Typeface.create("sans-serif", Typeface.BOLD)
        } else {
            when (com.focusguard.app.ui.theme.AppearanceState.get(context).lockFont) {
                com.focusguard.app.ui.theme.Appearance.FONT_SANS -> Typeface.create("sans-serif", Typeface.BOLD)
                com.focusguard.app.ui.theme.Appearance.FONT_MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                else -> Typeface.create("serif", Typeface.BOLD)
            }
        }

    private fun buildContent(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ): View {
        val landscape = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // 优先用 Compose 版锁机界面（随全局主题：原生 / Mochi / Miuix）；异常或首帧超时回退旧 View 版。
        // 熔断只针对「同版本 24 小时内确实崩在首帧前」的情况：
        // 之前 attempting 标记在进程被普通杀掉/超时后也会被误判成崩溃，导致永久回退到简陋的旧界面。
        val prefs = composePrefs(context)
        val crashedVersion = prefs.getInt("crashed_version", -1)
        val crashedAt = prefs.getLong("crashed_at", 0L)
        val crashedRecently = prefs.getBoolean("crashed_before_first_frame", false) &&
            crashedVersion == com.focusguard.app.BuildConfig.VERSION_CODE &&
            System.currentTimeMillis() - crashedAt < 24 * 60 * 60_000L
        if (!composeLockDisabled && crashedRecently) {
            Log.w(TAG, "检测到本版本 Compose 锁机页曾首帧崩溃，本次回退 View 版")
            composeLockDisabled = true
        }
        if (!composeLockDisabled) {
            buildComposeLockContent(context, lockState, onStartChallenge, onRequestPause)?.let { return it }
        }
        return if (landscape) {
            buildLandscapeContent(context, lockState, onStartChallenge, onRequestPause)
        } else {
            buildPortraitContent(context, lockState, onStartChallenge, onRequestPause)
        }
    }

    /**
     * Compose 版锁机页（普通模式悬浮窗）。
     *
     * 使用 [OverlayLockContent]：与全局 AppThemeRoot 同一套主题组件库，
     * 切换原生 / Mochi / Miuix 会一起改变配色、控件与圆角。
     * 首帧 4 秒内没画出来 → 本次回退旧 View 版；连续两次超时才在进程内停用 Compose。
     */
    private fun buildComposeLockContent(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ): View? = try {
        composeFirstFrame = false
        // 先记"正在尝试"：若进程在首帧前崩溃，下次启动据此熔断
        runCatching {
            composePrefs(context).edit()
                .putBoolean("attempting", true)
                .putLong("attempting_at", System.currentTimeMillis())
                .apply()
        }
        prefetchChallenge(context, lockState)
        val view = buildOverlayComposeView(context) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned {
                        composeFirstFrame = true
                        composeTimeoutCount = 0
                        runCatching {
                            composePrefs(context).edit()
                                .putBoolean("attempting", false)
                                .putBoolean("crashed_before_first_frame", false)
                                .remove("crashed_version")
                                .remove("crashed_at")
                                .apply()
                        }
                    }
            ) {
                OverlayLockContent(
                    lockState = lockState,
                    modeLabel = modeLabelState.value,
                    onStartChallenge = { onStartChallenge() },
                    onRequestPause = onRequestPause
                )
            }
        }
        lockComposeView = view
        view.postDelayed({
            if (!composeFirstFrame && !isChallengeMode && !composeLockDisabled) {
                Log.w(TAG, "Compose 锁机页 3s 未绘制，本次回退 View 版（下次仍优先尝试 Compose）")
                composeTimeoutCount++
                runCatching {
                    composePrefs(context).edit().putBoolean("attempting", false).apply()
                }
                val ctx = lastContext
                val st = currentLockState
                if (ctx != null && st != null) {
                    runCatching { rootAddFallback(ctx, st) }
                }
            }
        }, 3_000L)
        view
    } catch (e: Throwable) {
        Log.w(TAG, "Compose 锁机页构建失败，回退 View 版：${e.javaClass.simpleName}: ${e.message}")
        runCatching { composePrefs(context).edit().putBoolean("attempting", false).apply() }
        composeTimeoutCount++
        if (composeTimeoutCount >= 2) composeLockDisabled = true
        null
    }

    /** 锁机 Compose 首帧超时后，把当前窗口内容替换为旧 View 版（不重挂窗口，避免闪烁）。 */
    private fun rootAddFallback(context: Context, lockState: LockState) {
        val root = overlayRoot ?: return
        val cb = lastChallengeCallback ?: {}
        val pause = lastPauseCallback
        destroyComposeViews()
        root.removeAllViews()
        val view = if (context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) buildLandscapeContent(context, lockState, cb, pause)
        else buildPortraitContent(context, lockState, cb, pause)
        root.addView(view)
        root.requestFocus()
        hideSystemBars(root)
    }

    /** 竖屏锁机主页。 */
    private fun buildPortraitContent(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ): View {
        val p = palette(context)
        overlayPalette = p
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // 高度撑满：底部弹性占位才能把操作区推到屏幕下部
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
            // 顶部留出状态栏高度，内容不被刘海/挖孔压住（窗口本身已铺满全屏）
            setPadding(
                dp(context, 26),
                dp(context, 48),
                dp(context, 26),
                dp(context, 34)
            )
        }

        // ── 顶部：真实时钟 + 日期（像系统锁屏一样） ──────────
        val wallClock = TextView(context).apply {
            text = "--:--"
            textSize = 58f
            setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
            letterSpacing = 0.02f
        }
        wallClockText = wallClock
        container.addView(wallClock, matchWrap())

        val wallDate = TextView(context).apply {
            text = ""
            textSize = 14f
            setTextColor(Color.parseColor(tint(p.text, 0xD0)))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
            setPadding(0, dp(context, 4), 0, 0)
        }
        wallDateText = wallDate
        container.addView(wallDate, matchWrap())

        // ── 细节区分标识：悬浮窗专属模式胶囊 ─────────────────
        // 文案直接暴露「当前锁机窗口挂在哪一层」：真机排查时不用连 logcat
        // 就能看出无障碍覆盖层是否真的生效（普通悬浮窗会被外来悬浮窗盖住）。
        val badgeLabel = TextView(context).apply {
            text = guardModeLabel()
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
            letterSpacing = 0.05f
        }
        modeBadgeText = badgeLabel
        val overlayBadge = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 16).toFloat()
                setColor(Color.parseColor(tint(p.accent, 0x22)))
                setStroke(dp(context, 1), Color.parseColor(tint(p.accent, 0x66)))
            }
            setPadding(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6))
            addView(badgeLabel)
        }
        container.addView(
            overlayBadge,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 10) }
        )

        // ── 中部：锁定状态卡（细边框卡片 + 锁标 + 倒计时） ──────
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = cardRadiusPx(context)
                setColor(android.graphics.Color.parseColor(tint(p.card, 0xD9)))
                setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xE6)))
            }
            setPadding(dp(context, 24), dp(context, 24), dp(context, 24), dp(context, 24))
        }

        // 应用名与锁定标语
        card.addView(
            TextView(context).apply {
                text = "专注卫士 · 专注锁定中"
                textSize = 15f
                setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.05f
                gravity = Gravity.CENTER
            },
            matchWrap()
        )

        // 状态行（锁定中 / 番茄钟专注 / 暂停中，每秒刷新）
        val status = TextView(context).apply {
            text = "设备已锁定"
            textSize = 12f
            setTextColor(Color.parseColor(tint(p.haze, 0xFF)))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
            setPadding(0, dp(context, 8), 0, 0)
        }
        statusText = status
        card.addView(status, matchWrap())

        // 大号剩余时长（衬线数字，与 Compose 锁机页签名一致）
        val time = TextView(context).apply {
            text = "--:--"
            textSize = 50f
            setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
            typeface = lockTypeface(context)
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 6), 0, 0)
        }
        timeText = time
        card.addView(time, matchWrap())

        card.addView(
            TextView(context).apply {
                text = "分 秒"
                textSize = 11f
                setTextColor(Color.parseColor(tint(p.faint, 0xFF)))
                gravity = Gravity.CENTER
                letterSpacing = 0.2f
                setPadding(0, dp(context, 2), 0, 0)
            },
            matchWrap()
        )

        container.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 22) }
        )

        // 弹性占位：把按钮压到屏幕下部，消除底部大片空白
        container.addView(
            View(context),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        // ── 操作区：待办/箴言/解锁按钮 ───────────────────
        container.addView(
            buildActionStack(context, lockState, onStartChallenge, onRequestPause),
            matchWrap()
        )

        return container
    }

    /**
     * 横屏沉浸式锁机主页：左栏核心计时（时钟/日期/状态卡），
     * 右栏操作区（待办/箴言/解锁，可滚动）。DESIGN.md §3.6。
     */
    private fun buildLandscapeContent(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ): View {
        val p = palette(context)
        overlayPalette = p
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding(dp(context, 36), dp(context, 20), dp(context, 36), dp(context, 20))
        }

        // ── 左栏：真实时钟 + 日期 + 锁定状态卡 ──────────────
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { marginEnd = dp(context, 16) }
        }
        val wallClock = TextView(context).apply {
            text = "--:--"
            textSize = 40f
            setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
            letterSpacing = 0.02f
        }
        wallClockText = wallClock
        left.addView(wallClock, matchWrap())

        val wallDate = TextView(context).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.parseColor(tint(p.haze, 0x8F)))
            gravity = Gravity.CENTER
            letterSpacing = 0.06f
            setPadding(0, dp(context, 2), 0, 0)
        }
        wallDateText = wallDate
        left.addView(wallDate, matchWrap())

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = cardRadiusPx(context)
                setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xB3)))
            }
            setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 16))
        }
        card.addView(
            TextView(context).apply {
                text = "专注卫士"
                textSize = 12f
                setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.1f
                gravity = Gravity.CENTER
            },
            matchWrap()
        )
        val status = TextView(context).apply {
            text = "设备已锁定"
            textSize = 10f
            setTextColor(Color.parseColor(tint(p.haze, 0xE6)))
            gravity = Gravity.CENTER
            letterSpacing = 0.08f
            setPadding(0, dp(context, 8), 0, 0)
        }
        statusText = status
        card.addView(status, matchWrap())
        val time = TextView(context).apply {
            text = "--:--"
            textSize = 34f
            setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
            typeface = lockTypeface(context)
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 4), 0, 0)
        }
        timeText = time
        card.addView(time, matchWrap())
        card.addView(
            TextView(context).apply {
                text = "剩余锁定时间"
                textSize = 9f
                setTextColor(Color.parseColor(tint(p.faint, 0xFF)))
                gravity = Gravity.CENTER
                letterSpacing = 0.14f
            },
            matchWrap()
        )
        left.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 18) }
        )
        root.addView(left)

        // ── 右栏：操作区（可滚动防溢出） ──────────────────
        val scroll = android.widget.ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.22f)
                .apply { marginStart = dp(context, 16) }
        }
        scroll.addView(buildActionStack(context, lockState, onStartChallenge, onRequestPause))
        root.addView(scroll)

        return root
    }

    /** 操作区组件（待办卡 + 箴言卡 + 解锁区），竖屏底部与横屏右栏共用。 */
    private fun buildActionStack(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ): LinearLayout {
        val p = palette(context)
        val stack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        // ── 待办清单卡片（带边框，左对齐，逾期/紧急高亮） ──────
        val pending = runCatching { MemoStore(context).getPending() }.getOrDefault(emptyList())
        if (pending.isNotEmpty()) {
            val memoCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 12).toFloat()
                    setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xB3)))
                }
                setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 14))
            }
            // 卡片标题行：小圆点 + 标题 + 数量
            memoCard.addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(
                        TextView(context).apply {
                            text = "待办清单"
                            textSize = 11f
                            letterSpacing = 0.16f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(Color.parseColor(tint(p.haze, 0xE6)))
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    )
                    addView(
                        TextView(context).apply {
                            text = "${pending.size} 项"
                            textSize = 10f
                            setTextColor(Color.parseColor(tint(p.faint, 0xFF)))
                        },
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                    )
                },
                matchWrap()
            )
            pending.take(4).forEach { item ->
                val tagText = when {
                    item.overdue -> "逾期"
                    item.priority == 2 -> "紧急"
                    item.priority == 1 -> "重要"
                    else -> ""
                }
                val tagColor = when {
                    item.overdue || item.priority == 2 -> com.focusguard.app.ui.theme.FocusColors.hex(p.error)
                    item.priority == 1 -> com.focusguard.app.ui.theme.FocusColors.hex(p.accent)
                    else -> tint(p.faint, 0xFF)
                }
                memoCard.addView(
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(context, 5), 0, dp(context, 5))
                        // 左侧竖条：按优先级着色
                        addView(
                            View(context).apply {
                                background = GradientDrawable().apply {
                                    cornerRadius = dp(context, 2).toFloat()
                                    setColor(Color.parseColor(tagColor))
                                }
                            },
                            LinearLayout.LayoutParams(dp(context, 3), dp(context, 14)).apply {
                                marginEnd = dp(context, 10)
                            }
                        )
                        addView(
                            TextView(context).apply {
                                text = item.text
                                textSize = 12f
                                setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            },
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        )
                        if (tagText.isNotEmpty()) {
                            addView(
                                TextView(context).apply {
                                    text = tagText
                                    textSize = 9f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(Color.parseColor(tagColor))
                                    background = GradientDrawable().apply {
                                        cornerRadius = dp(context, 6).toFloat()
                                        setColor(android.graphics.Color.parseColor(tint(p.line, 0x40)))
                                    }
                                    setPadding(
                                        dp(context, 6), dp(context, 2),
                                        dp(context, 6), dp(context, 2)
                                    )
                                },
                                LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { marginStart = dp(context, 8) }
                            )
                        }
                    },
                    matchWrap()
                )
            }
            if (pending.size > 4) {
                memoCard.addView(
                    TextView(context).apply {
                        text = "还有 ${pending.size - 4} 项…"
                        textSize = 10f
                        setTextColor(Color.parseColor(tint(p.faint, 0xFF)))
                        setPadding(dp(context, 13), dp(context, 3), 0, 0)
                    },
                    matchWrap()
                )
            }
            stack.addView(
                memoCard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 16) }
            )
        }

        // ── 箴言卡片（带左侧竖线的引用样式） ──────────────────
        stack.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 12).toFloat()
                    setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xB3)))
                }
                setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
                addView(
                    View(context).apply {
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 2).toFloat()
                            setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
                        }
                    },
                    LinearLayout.LayoutParams(dp(context, 3), LinearLayout.LayoutParams.MATCH_PARENT)
                        .apply { marginEnd = dp(context, 12) }
                )
                addView(
                    TextView(context).apply {
                        text = pickMotto(context)
                        textSize = 13f
                        setLineSpacing(dp(context, 3).toFloat(), 1f)
                        setTextColor(Color.parseColor(tint(p.haze, 0xE6)))
                        maxLines = 3
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 14) }
        )

        // ── 底部操作区：全宽按钮（贴近拇指区域，视觉更稳） ──────
        if (lockState.unlockStrength < 4) {
            stack.addView(
                Button(context).apply {
                    text = if (lockState.unlockStrength == 3) "去解锁" else "答题解锁"
                    textSize = 15f
                    setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.bg)))
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 10).toFloat()
                        setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
                    }
                    setOnClickListener {
                        try {
                            onStartChallenge()
                        } catch (e: Exception) {
                            Log.e(TAG, "解锁按钮回调异常：${e.message}")
                        }
                    }
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(context, 52)
                ).apply { topMargin = dp(context, 8) }
            )
            // 暂停按钮：设置了"允许中途暂停"且有剩余配额时显示
            if (lockState.canPause && onRequestPause != null) {
                stack.addView(
                    Button(context).apply {
                        text = "暂停（答题换取 ${lockState.pauseMinutes} 分钟）"
                        textSize = 13f
                        setTextColor(Color.parseColor(tint(p.haze, 0xE6)))
                        isAllCaps = false
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 10).toFloat()
                            setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                            setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                        }
                        setOnClickListener {
                            try {
                                onRequestPause()
                            } catch (e: Exception) {
                                Log.e(TAG, "暂停按钮回调异常：${e.message}")
                            }
                        }
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(context, 44)
                    ).apply { topMargin = dp(context, 10) }
                )
            }
        } else {
            stack.addView(
                TextView(context).apply {
                    text = "本次锁机不可提前解锁，请等待时间结束"
                    textSize = 12f
                    setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.error)))
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 12).toFloat()
                        setColor(android.graphics.Color.parseColor(tint(p.error, 0x14)))
                    }
                    setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 8) }
            )
        }

        return stack
    }
    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

    /** 顶部模式胶囊文案：直接反映锁机窗口挂在哪一层（真机排查用）。 */
    private fun guardModeLabel(): String =
        if (attachedViaA11y) "🔒 无障碍守护 · 系统级置顶" else "🔒 普通模式守护"

    /** 承载方式变化后刷新胶囊文案（窗口已挂载但视图可能还没创建）。 */
    private fun refreshModeBadge() {
        try {
            val label = guardModeLabel()
            modeBadgeText?.text = label
            modeLabelState.value = label.removePrefix("🔒 ").trim()
        } catch (e: Exception) {
            Log.w(TAG, "刷新模式胶囊失败：${e.message}")
        }
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            // 注意这里**故意不加** FLAG_NOT_FOCUSABLE：
            // 窗口必须能接收按键，才能吞掉返回键/侧滑手势。
            // 这正是此前"侧滑轻易破解"的根因。
            //
            // LAYOUT_IN_SCREEN | LAYOUT_NO_LIMITS：铺满状态栏/导航栏区域
            //   （去掉 FLAG_FULLSCREEN——它会让窗口避开状态栏区域，
            //    表现为顶部缺一条；改用 NO_LIMITS + 全屏 insets 隐藏，
            //    窗口真正铺到屏幕最顶端，视觉上无缺口）
            // FLAG_WATCH_OUTSIDE_TOUCH：捕获窗口外触摸（下拉通知栏的起手动作）
            // 不加 TURN_SCREEN_ON / KEEP_SCREEN_ON——否则息屏会被强行点亮
            // FLAG_SECURE：锁机悬浮窗（含悬浮窗内答题 UI）禁止截屏与第三方录屏
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                com.focusguard.app.util.ScreenCapturePolicy.secureFlag,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            // 铺到刘海/挖孔区域，顶部彻底无缺口
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    /**
     * 隐藏系统栏（沉浸式）+ 持续阻止下拉通知栏。
     *
     * 关键点：
     * 1. `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` 会允许"滑动临时显示"——
     *    用户借这一下就能把通知栏拉出来。改用 `BEHAVIOR_DEFAULT`
     *    （不允许滑动唤出），配合下面的 insets 监听持续压制。
     * 2. 部分 ROM 会在切换/焦点变化后重置系统栏状态 → 注册
     *    `OnApplyWindowInsetsListener`，一旦发现状态栏可见立即再隐藏，
     *    通知栏动画被反复中断，无法完整展开。
     * 3. 布局层面不再用 FLAG_FULLSCREEN（会让窗口避开状态栏留下缺口），
     *    改为 NO_LIMITS + cutout SHORT_EDGES，窗口铺满到屏幕最顶端。
     */
    private fun hideSystemBars(root: View) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                root.windowInsetsController?.let { controller ->
                    controller.hide(
                        android.view.WindowInsets.Type.statusBars() or
                            android.view.WindowInsets.Type.navigationBars()
                    )
                    // 不允许"滑动临时显示系统栏"——否则用户能借此拉出通知栏
                    controller.systemBarsBehavior =
                        android.view.WindowInsetsController.BEHAVIOR_DEFAULT
                }
                // 持续压制：系统栏一旦重新可见（下拉动作），立即再隐藏
                root.setOnApplyWindowInsetsListener { v, insets ->
                    try {
                        val statusVisible =
                            insets.isVisible(android.view.WindowInsets.Type.statusBars())
                        if (statusVisible) {
                            v.windowInsetsController?.hide(
                                android.view.WindowInsets.Type.statusBars() or
                                    android.view.WindowInsets.Type.navigationBars()
                            )
                            notifyShadeDismiss()
                        }
                    } catch (e: Exception) {
                        // 忽略，不影响窗口
                    }
                    insets
                }
            } else {
                @Suppress("DEPRECATION")
                root.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                @Suppress("DEPRECATION")
                root.setOnSystemUiVisibilityChangeListener { visibility ->
                    @Suppress("DEPRECATION")
                    if ((visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                        @Suppress("DEPRECATION")
                        root.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                            View.SYSTEM_UI_FLAG_FULLSCREEN or
                            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        notifyShadeDismiss()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "隐藏系统栏失败：${e.message}")
        }
    }

    /** 借无障碍服务收起已展开的通知栏（有权限时的补充防线）。 */
    private fun notifyShadeDismiss() {
        try {
            com.focusguard.app.access.GuardAccessibilityService.instance
                ?.dismissNotificationShade()
        } catch (e: Exception) {
            // 无障碍未开启时忽略
        }
    }

    // ── 倒计时刷新（主线程 Handler，每秒） ────────────────────

    private fun startClock() {
        val runnable = object : Runnable {
            override fun run() {
                // ── 真实时钟与日期（像系统锁屏） ──────────────
                try {
                    val now = java.util.Date()
                    wallClockText?.text = java.text.SimpleDateFormat(
                        "HH:mm", java.util.Locale.getDefault()
                    ).format(now)
                    wallDateText?.text = java.text.SimpleDateFormat(
                        "M月d日 EEEE", java.util.Locale.CHINA
                    ).format(now)
                } catch (e: Exception) {
                    // 时间格式化失败不影响其他刷新
                }

                val ls = currentLockState ?: run {
                    // 答题模式下 currentLockState 可能为空，但时钟仍需继续走
                    uiHandler.postDelayed(this, 1000L)
                    return
                }
                val secs = when {
                    ls.isPaused -> ls.pauseRemainingSeconds
                    ls.lockSource == com.focusguard.app.data.LockState.SOURCE_POMODORO -> ls.pomodoroRemainingSeconds
                    else -> ls.remainingSeconds
                }
                val h = secs / 3600
                val m = (secs % 3600) / 60
                val s = secs % 60
                timeText?.text = if (h > 0) "%02d:%02d:%02d".format(h, m, s)
                else "%02d:%02d".format(m, s)

                statusText?.text = when {
                    ls.isPaused -> "暂停中 · 可自由使用"
                    ls.lockSource == com.focusguard.app.data.LockState.SOURCE_POMODORO && ls.pomodoroIsWorkPhase -> "番茄钟专注阶段"
                    ls.lockSource == com.focusguard.app.data.LockState.SOURCE_POMODORO -> "番茄钟休息阶段"
                    else -> "设备已锁定"
                }
                // 配色随阶段切换：专注=强调色，暂停/休息=成功色（与 Compose 锁机页同令牌）
                val relaxed = ls.isPaused ||
                    (ls.lockSource == com.focusguard.app.data.LockState.SOURCE_POMODORO && !ls.pomodoroIsWorkPhase)
                val p = lastContext?.let { palette(it) }
                if (p != null) {
                    val accentColor = android.graphics.Color.parseColor(
                        com.focusguard.app.ui.theme.FocusColors.hex(
                            if (relaxed) p.success else p.accent
                        )
                    )
                    timeText?.setTextColor(accentColor)
                    statusText?.setTextColor(
                        Color.parseColor(
                            tint(if (relaxed) p.success else p.haze, 0xE6)
                        )
                    )
                }
                uiHandler.postDelayed(this, 1000L)
            }
        }
        clockRunnable = runnable
        uiHandler.post(runnable)
    }

    /**
     * 窗口刚挂载/重建完成后的收尾（原来误放在 startClock 里，导致每次 startClock
     * 都把刚创建的 Compose 锁机页销毁 → 永远回退到旧 View 界面）。
     */
    private fun afterOverlayAttached() {
        uiHandler.removeCallbacks(overlayWatchdog)
        removeScratchWindow()
        openScratchpadFn = null
        runCatching {
            com.focusguard.app.access.GuardAccessibilityService.instance?.syncForeignPatches(false)
        }
        uiHandler.postDelayed(overlayWatchdog, 1_000L)
    }

    // ══════════════════════════════════════════════════════
    // 悬浮窗内答题模式
    // ══════════════════════════════════════════════════════

    /**
     * 进入悬浮窗内答题模式（必须主线程；非主线程自动 post）。
     *
     * 与 Activity 方案的本质区别：**不启动任何 Activity**，
     * 答题 UI 就画在当前悬浮窗里。悬浮窗不属于任何 Task →
     * 底部上滑、侧滑返回、最近任务都无法把它移走，
     * 手势退出在物理上不可能发生。
     *
     * @param requiredCorrect 需连续答对的题数（强度 1 → 1，强度 2 → 5）
     * @param forPause true=答对后换取暂停；false=答对后解锁
     * @param onPassed 答题通过回调（在主线程调用）
     */
    fun enterChallengeMode(
        context: Context,
        lockState: LockState,
        requiredCorrect: Int,
        forPause: Boolean,
        onPassed: (Boolean) -> Unit
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post { enterChallengeMode(context, lockState, requiredCorrect, forPause, onPassed) }
            return
        }
        // 窗口未挂载 → 先挂载（force：绕过 hide 冷却）
        if (!isShowing) {
            showNow(
                context = context,
                lockState = lockState,
                onStartChallenge = {},
                onRequestPause = null
            )
        }
        val root = overlayRoot
        if (root == null) {
            Log.w(TAG, "悬浮窗不可用，无法进入答题模式")
            return
        }

        // ── 答题前的「自勉句」（悬浮窗锁机页也要有）：每轮锁机只出现一次 ──
        if (!lockState.selfTalkShown) {
            val talkEnabled = runCatching {
                com.focusguard.app.data.Settings(context).selfTalkEnabled
            }.getOrDefault(false)
            val item = if (talkEnabled) runCatching {
                com.focusguard.app.data.SelfTalkStore(context).random()
            }.getOrNull() else null
            if (item != null) {
                lockState.selfTalkShown = true
                // 自勉句期间不显示倒计时
                clockRunnable?.let { uiHandler.removeCallbacks(it) }
                clockRunnable = null
                uiHandler.removeCallbacks(overlayWatchdog)
                questionTimer?.let { uiHandler.removeCallbacks(it) }
                questionTimer = null
                timeText = null
                statusText = null
                wallClockText = null
                wallDateText = null
                modeBadgeText = null
                isChallengeMode = true
                val appCtx = context.applicationContext
                // 先清空旧界面（销毁旧的 Compose 宿主），再创建自勉句界面
                clearRootContent(root)
                val talkView = buildSelfTalkViewCompat(appCtx, item) {
                    // 确认后重新进入答题流程（此时 selfTalkShown=true，不会再弹）
                    enterChallengeMode(context, lockState, requiredCorrect, forPause, onPassed)
                }
                attachWithReveal(root, talkView)
                root.requestFocus()
                hideSystemBars(root)
                return
            }
        }

        challengePassedCallback = onPassed
        challengeLetterPage = false
        // 互斥：进入答题模式即复位朋友验证标志。
        isFriendUnlockMode = false
        // 已有未完成的答题会话（用户点「返回锁机界面」再进）→ 恢复同一题，
        // 防止用"退出重进"绕过「换一题」5 次限制反复刷题。
        // 但**用途/所需题数不同必须重建**：此前只判 null，于是「解锁答题」后
        // 返回锁机页再点「暂停答题」会复用解锁会话 —— 答对后整段解锁（想暂停反而解了锁）。
        val wantCorrect = requiredCorrect.coerceAtLeast(1)
        val existing = challengeSession
        if (existing == null || existing.forPause != forPause || existing.requiredCorrect != wantCorrect) {
            challengeSession = createChallengeSession(
                context.applicationContext, lockState, wantCorrect, forPause
            )
        } else {
            // 同用途复用：计时重新起算。否则在锁机页停留超过题目时限后再进来，
            // 首帧 left<=0 会被直接判「超时」，白记一次答错甚至推进冷却。
            existing.startedAt = android.os.SystemClock.elapsedRealtime()
        }
        // 锁机时钟停掉（答题界面没有倒计时视图）
        clockRunnable?.let { uiHandler.removeCallbacks(it) }
        clockRunnable = null
        uiHandler.removeCallbacks(overlayWatchdog)
        timeText = null
        statusText = null
        wallClockText = null
        wallDateText = null
        modeBadgeText = null

        isChallengeMode = true
        val session = challengeSession ?: return
        // 重建前先清掉上一轮可能残留的草稿纸窗口（独立窗口不会随 root 一起移除）
        removeScratchWindow()
        clearRootContent(root)
        // 防御：构建失败（异常）时回退锁机主界面，绝不把用户锁死在空白里
        val challengeView = try {
            buildChallengeView(context.applicationContext, lockState, session)
        } catch (e: Throwable) {
            Log.e(TAG, "答题界面构建失败，回退锁机主界面：${e.message}", e)
            isChallengeMode = false
            attachWithReveal(
                root,
                buildContent(
                    context.applicationContext, lockState,
                    lastChallengeCallback ?: {},
                    lastPauseCallback
                )
            )
            root.requestFocus()
            hideSystemBars(root)
            return
        }
        attachWithReveal(root, challengeView)
        root.requestFocus()
        hideSystemBars(root)
        // Compose 答题页自己不带视图计时器；仅原生回退版在 buildChallengeContent 内启动。
        if (challengeComposeView != null) {
            startQuestionTimer(context.applicationContext, lockState, session)
        }
        Log.d(TAG, "已进入悬浮窗内答题模式（需答对 ${session.requiredCorrect} 题）")
    }

    /** 退出答题模式，恢复锁机主界面（必须主线程；非主线程自动 post）。 */
    fun exitChallengeMode(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post {
                exitChallengeMode(context, lockState, onStartChallenge, onRequestPause)
            }
            return
        }
        isChallengeMode = false
        isFriendUnlockMode = false
        // 注意：challengeSession 故意**不清空**——「返回锁机界面」只是暂停答题，
        // 再进时恢复同一题（enterChallengeMode 会复用），防止退出重进换题绕过限制。
        // 会话只在答题通过（onSubmitAnswer → challengeSession = null）或
        // 锁机结束（cleanupOnMain）时清空。
        challengePassedCallback = null
        clearChallengeViewRefs()

        val root = overlayRoot ?: return
        lastChallengeCallback = onStartChallenge
        lastPauseCallback = onRequestPause
        currentLockState = lockState
        clearRootContent(root)
        attachWithReveal(
            root,
            buildContent(context.applicationContext, lockState, onStartChallenge, onRequestPause)
        )
        root.requestFocus()
        hideSystemBars(root)
        startClock()
        afterOverlayAttached()
        prefetchChallenge(context.applicationContext, lockState)
        Log.d(TAG, "已退出答题模式，恢复锁机界面")
    }

    /**
     * 进入朋友密码验证模式（强度 3，悬浮窗形态）。
     *
     * 与答题模式同构：验证 UI 直接画在悬浮窗里，不启动 Activity。
     * 悬浮窗不属于任何 Task → 手势退出物理上不可能；根视图自带的
     * 吞键/下拉拦截/焦点抢占全部生效。
     */
    fun enterFriendUnlockMode(
        context: Context,
        lockState: LockState,
        onPassed: () -> Unit
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post { enterFriendUnlockMode(context, lockState, onPassed) }
            return
        }
        if (!isShowing) {
            showNow(
                context = context,
                lockState = lockState,
                onStartChallenge = {},
                onRequestPause = null
            )
        }
        val root = overlayRoot
        if (root == null) {
            Log.w(TAG, "悬浮窗不可用，无法进入朋友密码验证")
            return
        }

        friendUnlockPassedCallback = onPassed
        friendUnlockInput = ""
        friendUnlockFeedback = ""
        friendUnlockFeedbackIsError = false
        friendUnlockLetterPage = true
        // 互斥：进入朋友验证即放弃未完成的答题会话（两种入口不同时存在于
        // 同一锁机实例），避免回收重建时错渲染成暂停答题界面。
        challengeSession = null
        // 锁机时钟停掉（验证界面没有倒计时视图）
        clockRunnable?.let { uiHandler.removeCallbacks(it) }
        clockRunnable = null
        timeText = null
        statusText = null
        wallClockText = null
        wallDateText = null

        isFriendUnlockMode = true
        isChallengeMode = true
        clearChallengeViewRefs()
        clearRootContent(root)
        attachWithReveal(root, buildFriendView(context.applicationContext, lockState))
        root.requestFocus()
        hideSystemBars(root)
        Log.d(TAG, "已进入悬浮窗内朋友密码验证模式")
    }

    /** 退出朋友密码验证模式，恢复锁机主界面（必须主线程；非主线程自动 post）。 */
    fun exitFriendUnlockMode(
        context: Context,
        lockState: LockState,
        onStartChallenge: () -> Unit,
        onRequestPause: (() -> Unit)?
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post {
                exitFriendUnlockMode(context, lockState, onStartChallenge, onRequestPause)
            }
            return
        }
        isFriendUnlockMode = false
        isChallengeMode = false
        friendUnlockPassedCallback = null
        friendUnlockInput = ""
        friendUnlockFeedback = ""
        clearChallengeViewRefs()

        val root = overlayRoot ?: return
        lastChallengeCallback = onStartChallenge
        lastPauseCallback = onRequestPause
        currentLockState = lockState
        clearRootContent(root)
        attachWithReveal(
            root,
            buildContent(context.applicationContext, lockState, onStartChallenge, onRequestPause)
        )
        root.requestFocus()
        hideSystemBars(root)
        startClock()
        afterOverlayAttached()
        prefetchChallenge(context.applicationContext, lockState)
        Log.d(TAG, "已退出朋友密码验证模式，恢复锁机界面")
    }

    private fun clearChallengeViewRefs() {
        questionTimer?.let { uiHandler.removeCallbacks(it) }
        questionTimer = null
        challengeAnswerText = null
        challengeFeedbackText = null
        challengeProgressText = null
        challengeQuestionText = null
        challengeRefreshButton = null
        challengeKeyboardBox = null
    }

    /** 按当前模式重建窗口内容（旋转 / 空窗自愈共用）；会正确销毁旧 Compose 宿主。 */
    private fun showCurrentContent(
        root: ViewGroup,
        context: Context,
        lockState: LockState,
        reveal: Boolean
    ) {
        clearRootContent(root)
        val session = challengeSession
        val view: View = when {
            isChallengeMode && isFriendUnlockMode -> buildFriendView(context, lockState)
            isChallengeMode && session != null -> buildChallengeView(context, lockState, session)
            else -> buildContent(
                context, lockState,
                lastChallengeCallback ?: {},
                lastPauseCallback
            )
        }
        if (reveal) attachWithReveal(root, view) else root.addView(view)
    }

    /** Compose 版答题页（主题组件库）；构建失败时退回原生 View 版。 */
    private fun buildChallengeView(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession
    ): View {
        return try {
            val view = buildOverlayComposeView(context) {
                OverlayChallengeContent(
                    session = session,
                    letterPage = challengeLetterPage,
                    onOption = { letter -> onOptionSelected(context, lockState, session, letter) },
                    onKey = { key -> onKeyInput(session, key) },
                    onBackspace = { onKeyBackspace(session) },
                    onClear = { if (!session.switching) session.input = "" },
                    onSubmit = { onSubmitAnswer(context, lockState, session) },
                    onRefresh = { requestRefresh(context, lockState, session) },
                    onToggleLetterPage = { challengeLetterPage = !challengeLetterPage },
                    onOpenScratchpad = { openScratchpadFor(context, session) },
                    onBackToLock = {
                        exitChallengeMode(
                            context, lockState,
                            onStartChallenge = lastChallengeCallback ?: {},
                            onRequestPause = lastPauseCallback
                        )
                    }
                )
            }
            challengeComposeView = view
            view
        } catch (e: Throwable) {
            Log.w(TAG, "Compose 答题页构建失败，回退原生：${e.javaClass.simpleName}: ${e.message}")
            openScratchpadFn = { openScratchpadFor(context, session) }
            buildChallengeContent(context, lockState, session)
        }
    }

    /** Compose 版朋友辅助解锁页（主题组件库）；构建失败时退回原生 View 版。 */
    private fun buildFriendView(context: Context, lockState: LockState): View {
        return try {
            val view = buildOverlayComposeView(context) {
                OverlayFriendUnlockContent(
                    cipher = lockState.friendCipher,
                    shift = lockState.friendShift,
                    input = friendUnlockInput,
                    feedback = friendUnlockFeedback,
                    feedbackIsError = friendUnlockFeedbackIsError,
                    cipherShown = friendUnlockCipherShown,
                    letterPage = friendUnlockLetterPage,
                    onToggleCipher = { friendUnlockCipherShown = !friendUnlockCipherShown },
                    onKey = { onFriendKeyInput(it) },
                    onBackspace = { onFriendKeyBackspace() },
                    onClear = { friendUnlockInput = "" },
                    onTogglePage = { friendUnlockLetterPage = !friendUnlockLetterPage },
                    onVerify = { onSubmitFriendUnlock(context, lockState) },
                    onBackToLock = {
                        exitFriendUnlockMode(
                            context, lockState,
                            onStartChallenge = lastChallengeCallback ?: {},
                            onRequestPause = lastPauseCallback
                        )
                    }
                )
            }
            friendComposeView = view
            view
        } catch (e: Throwable) {
            Log.w(TAG, "Compose 朋友解锁页构建失败，回退原生：${e.javaClass.simpleName}: ${e.message}")
            buildFriendUnlockContent(context, lockState)
        }
    }

    /** 自勉句界面：优先 Compose 主题版，失败回退原生 View。 */
    private fun buildSelfTalkViewCompat(
        context: Context,
        item: com.focusguard.app.data.SelfTalkItem,
        onConfirm: () -> Unit
    ): View {
        return try {
            val view = buildOverlayComposeView(context) {
                OverlaySelfTalkContent(
                    text = item.text,
                    waitSeconds = item.waitSeconds,
                    onConfirm = onConfirm
                )
            }
            selfTalkComposeView = view
            view
        } catch (e: Throwable) {
            Log.w(TAG, "Compose 自勉句构建失败，回退原生：${e.javaClass.simpleName}: ${e.message}")
            buildSelfTalkView(context, item, onConfirm)
        }
    }

    /** 点选选择题选项（单选直接提交，多选切换）。 */
    private fun onOptionSelected(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession,
        letter: String
    ) {
        if (session.switching || session.cooling || session.preparing) return
        val multi = session.question.answer.uppercase().toSet().count { it in 'A'..'H' } >= 2
        if (multi) {
            session.input = if (letter in session.input) {
                session.input.replace(letter, "")
            } else {
                (session.input + letter).toCharArray().sorted().joinToString("")
            }
        } else {
            session.input = letter
            onSubmitAnswer(context, lockState, session)
        }
    }

    /** 换一题（检查冷却与次数，避免绕过换题上限/冷却）。 */
    private fun requestRefresh(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession
    ) {
        if (session.switching || session.cooling || session.preparing) return
        if (lockState.challengeRefreshCount >= 5) return
        if (lockState.isInCooldown) return
        lockState.recordChallengeRefresh()
        session.refreshCount = lockState.challengeRefreshCount
        nextQuestion(context, lockState, session)
    }

    /** 构建答题界面（纯传统 View；禁止 Compose——ComposeView 挂 WM 会崩）。 */
    /** 答题前的「自勉句」界面（悬浮窗锁机页）：确认按钮需等待该句设定的秒数。 */
    private fun buildSelfTalkView(
        context: Context,
        item: com.focusguard.app.data.SelfTalkItem,
        onConfirm: () -> Unit
    ): View {
        val p = palette(context)
        val root = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor(tint(p.bg, 0xF2)))
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(context, 24), dp(context, 28), dp(context, 24), dp(context, 24))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 20).toFloat()
                setColor(Color.parseColor(tint(p.surface, 0xE6)))
                setStroke(dp(context, 1).coerceAtLeast(1), Color.parseColor(tint(p.text, 0x33)))
            }
        }
        val title = TextView(context).apply {
            text = "先对自己说一句"
            textSize = 16f
            setTextColor(Color.parseColor(tint(p.text, 0xFF)))
            gravity = Gravity.CENTER
        }
        val body = TextView(context).apply {
            text = item.text
            textSize = 18f
            setTextColor(Color.parseColor(tint(p.text, 0xFF)))
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 16), 0, dp(context, 20))
        }
        val confirm = Button(context).apply {
            text = "等 ${item.waitSeconds} 秒"
            isEnabled = false
            textSize = 15f
            setOnClickListener { onConfirm() }
        }
        column.addView(title)
        column.addView(body)
        column.addView(
            confirm,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply { setMargins(dp(context, 24), 0, dp(context, 24), 0) }
        )
        if (item.waitSeconds <= 0) {
            confirm.text = "开始做题"
            confirm.isEnabled = true
        } else {
            var left = item.waitSeconds
            val tick = object : Runnable {
                override fun run() {
                    left--
                    if (left > 0) {
                        confirm.text = "等 $left 秒"
                        uiHandler.postDelayed(this, 1000L)
                    } else {
                        confirm.text = "开始做题"
                        confirm.isEnabled = true
                    }
                }
            }
            uiHandler.postDelayed(tick, 1000L)
        }
        return root
    }

    private fun buildChallengeContent(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession
    ): View {
        val p = palette(context)
        overlayPalette = p
        val landscape = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val scroll = android.widget.ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // 顶部留状态栏高度：窗口铺满全屏（无缺口），内容不被刘海压住（横屏降级）
            setPadding(
                dp(context, if (landscape) 16 else 20),
                dp(context, if (landscape) 20 else 52),
                dp(context, if (landscape) 16 else 20),
                dp(context, 20)
            )
        }
        // 横屏：题目区（左）与键盘（右）并排；竖屏：上下堆叠
        val host: ViewGroup = if (landscape) {
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(context, 24), dp(context, 18), dp(context, 24), dp(context, 16))
                val leftScroll = android.widget.ScrollView(context).apply {
                    isFillViewport = true
                    overScrollMode = View.OVER_SCROLL_NEVER
                    addView(container, android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                    ))
                }
                addView(
                    leftScroll,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.95f)
                        .apply { marginEnd = dp(context, 14) }
                )
            }
        } else {
            scroll.addView(container)
            scroll
        }

        val wrapper = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        // 退回原生草稿纸实现：在悬浮窗里塞 ComposeView 会崩（实测点开就闪退），
        // 之前用 ScratchpadOverlayView 是能正常用的。
        var scratchView: ScratchpadOverlayView? = null
        // 挂载锚点：用触发点击的按钮所在根视图，而不是可能已被 re-parent 的 wrapper
        var scratchAnchor: View? = null
        var scratchViaA11y = false
        val openScratchpad: () -> Unit = {
            val view = scratchView ?: ScratchpadOverlayView(
                context = context,
                palette = p,
                questionProvider = { challengeSession?.question?.question ?: session.question.question },
                onClose = {
                    val v = scratchView
                    if (v != null) {
                        // 两条通道都试一遍：只走一条时另一种挂载方式下 ✕ 会失效
                        runCatching {
                            com.focusguard.app.access.GuardAccessibilityService.instance
                                ?.removeExtraOverlay(v)
                        }
                        runCatching {
                            context.getSystemService(android.view.WindowManager::class.java)
                                ?.removeViewImmediate(v)
                        }
                        scratchView = null
                        scratchWindowView = null
                    }
                }
            ).also {
                scratchView = it
                // 独立窗口而不是加进锁机窗口的视图树：
                // 之前 addView 到 wrapper / rootView 都"点了没反应"（视图挂上去但不可见），
                // 干脆用 WindowManager 单开一层，层级关系明确、不依赖父容器是否还在树里。
                val wm = context.getSystemService(android.view.WindowManager::class.java)
                val lp = scratchWindowParams()
                scratchWindowView = it
                // 锁机主体可能已在 31 层：此时 12 层的窗口会被压在下面（看不见）
                val a11y = com.focusguard.app.access.GuardAccessibilityService.instance
                val viaA11y = a11y?.attachExtraOverlay(it, lp) == true
                var added = viaA11y
                if (!added) {
                    added = runCatching { wm?.addView(it, lp); true }.getOrDefault(false)
                }
                scratchViaA11y = viaA11y
                Log.d(TAG, "草稿纸窗口挂载：$added（通道=${if (viaA11y) "31层无障碍" else "12层应用悬浮窗"}）")
                if (!added) {
                    // 兜底失败也要留痕，别静默
                    Log.w(TAG, "草稿纸两种通道都挂载失败（31 层与 12 层）")
                }
                if (!added) {
                    // 兜底：退回加进当前根视图
                    val host = (scratchAnchor?.rootView as? android.view.ViewGroup) ?: wrapper
                    runCatching {
                        host.addView(
                            it,
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                }
            }
            view.refreshQuestionBanner()
            // 重新打开时复位缩放，否则会停在上次的放大倍数
            runCatching { view.resetViewport() }
            view.visibility = View.VISIBLE
            view.bringToFront()
        }
        // 暴露给底部操作区（另一个函数）使用
        openScratchpadFn = openScratchpad

        // ── 标题 + 草稿纸 + 进度 ──────────────────────────────
        container.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    TextView(context).apply {
                        text = "解锁挑战"
                        textSize = 19f
                        setTextColor(Color.WHITE)
                        typeface = Typeface.DEFAULT_BOLD
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(
                    TextView(context).apply {
                        text = "${session.correctCount} / ${session.requiredCorrect}"
                        textSize = 14f
                        setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.success)))
                        typeface = Typeface.DEFAULT_BOLD
                        challengeProgressText = this
                        startQuestionTimer(context, lockState, session)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            },
            matchWrap()
        )

        container.addView(
            TextView(context).apply {
                text = if (session.forPause) {
                    "答对后可换取一次暂停"
                } else {
                    "答对 ${session.requiredCorrect} 题即可解锁；答错会给出解析并换题"
                }
                textSize = 11f
                setTextColor(Color.parseColor(tint(p.haze, 0xC4)))
                setPadding(0, dp(context, 4), 0, 0)
            },
            matchWrap()
        )

        // ── 题目卡 ──────────────────────────────────
        container.addView(
            TextView(context).apply {
                text = session.question.question
                textSize = 16f
                setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
                setLineSpacing(dp(context, 5).toFloat(), 1f)
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 12).toFloat()
                    setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xB3)))
                }
                setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
                challengeQuestionText = this
            },
            matchWrap().apply { topMargin = dp(context, 14) }
        )

        // ── 答案显示区 ──────────────────────────────
        container.addView(
            TextView(context).apply {
                text = session.input.ifEmpty { "请输入答案" }
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(
                    if (session.input.isEmpty()) {
                        Color.parseColor(tint(p.faint, 0xFF))
                    } else {
                        android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text))
                    }
                )
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.surface)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                }
                setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
                challengeAnswerText = this
            },
            matchWrap().apply { topMargin = dp(context, 12) }
        )

        // ── 反馈区 ──────────────────────────────────
        container.addView(
            TextView(context).apply {
                text = session.feedback
                textSize = 12f
                setLineSpacing(dp(context, 4).toFloat(), 1f)
                setTextColor(
                    if (session.feedbackIsError) {
                        android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.error))
                    } else {
                        android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.success))
                    }
                )
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(
                        android.graphics.Color.parseColor(
                            tint(if (session.feedbackIsError) p.error else p.success, 0x18)
                        )
                    )
                }
                setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
                visibility = if (session.feedback.isBlank()) View.GONE else View.VISIBLE
                challengeFeedbackText = this
            },
            matchWrap().apply { topMargin = dp(context, 10) }
        )

        // ── 自绘键盘 ────────────────────────────────
        val keyboardBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        challengeKeyboardBox = keyboardBox
        if (landscape) {
            host.addView(
                keyboardBox,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f)
                    .apply {
                        marginStart = dp(context, 14)
                        gravity = Gravity.CENTER_VERTICAL
                    }
            )
        } else {
            container.addView(keyboardBox, matchWrap().apply { topMargin = dp(context, 12) })
        }
        renderKeyboard(context, lockState, session)

        // ── 返回锁机 ────────────────────────────────
        container.addView(
            Button(context).apply {
                text = "返回锁机界面"
                textSize = 13f
                setTextColor(Color.parseColor(tint(p.haze, 0xE6)))
                isAllCaps = false
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                }
                setPadding(dp(context, 20), dp(context, 9), dp(context, 20), dp(context, 9))
                setOnClickListener {
                    val ctx = lastContext ?: context
                    exitChallengeMode(
                        ctx, lockState,
                        onStartChallenge = lastChallengeCallback ?: {},
                        onRequestPause = lastPauseCallback
                    )
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
                topMargin = dp(context, 14)
            }
        )

        wrapper.addView(
            host,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        return wrapper
    }

    /** 构建朋友密码验证界面（纯传统 View，与答题界面同构）。 */
    private fun buildFriendUnlockContent(
        context: Context,
        lockState: LockState
    ): View {
        val p = palette(context)
        overlayPalette = p
        val landscape = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val scroll = android.widget.ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(context, if (landscape) 16 else 20),
                dp(context, if (landscape) 20 else 52),
                dp(context, if (landscape) 16 else 20),
                dp(context, 20)
            )
        }
        // 横屏：验证区（左）与键盘（右）并排；竖屏：上下堆叠
        val host: ViewGroup = if (landscape) {
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(context, 24), dp(context, 18), dp(context, 24), dp(context, 16))
                val leftScroll = android.widget.ScrollView(context).apply {
                    isFillViewport = true
                    overScrollMode = View.OVER_SCROLL_NEVER
                    addView(container, android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                    ))
                }
                addView(
                    leftScroll,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.95f)
                        .apply { marginEnd = dp(context, 14) }
                )
            }
        } else {
            scroll.addView(container)
            scroll
        }

        // ── 标题 ──────────────────────────────────────
        container.addView(
            TextView(context).apply {
                text = "朋友辅助解锁"
                textSize = 19f
                setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
                typeface = Typeface.DEFAULT_BOLD
            },
            matchWrap()
        )

        container.addView(
            TextView(context).apply {
                text = "输入朋友提供的密码即可解锁"
                textSize = 11f
                setTextColor(Color.parseColor(tint(p.haze, 0xC4)))
                setPadding(0, dp(context, 4), 0, 0)
            },
            matchWrap()
        )

        // ── 密文卡（默认折叠，点击显示——旁人看到屏幕也拿不到密文） ──
        container.addView(
            TextView(context).apply {
                var shown = false
                fun refresh() {
                    text = if (shown) {
                        "密文：${lockState.friendCipher}\n偏移量：${lockState.friendShift}"
                    } else {
                        "密文已隐藏\n点击显示密文与偏移量"
                    }
                }
                refresh()
                textSize = if (friendUnlockCipherShown) 17f else 13f
                setTextColor(
                    android.graphics.Color.parseColor(
                        com.focusguard.app.ui.theme.FocusColors.hex(
                            if (friendUnlockCipherShown) p.accent else p.haze
                        )
                    )
                )
                typeface = Typeface.create("monospace", Typeface.BOLD)
                gravity = Gravity.CENTER
                setLineSpacing(dp(context, 6).toFloat(), 1f)
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 12).toFloat()
                    setColor(android.graphics.Color.parseColor(tint(p.accent, 0x14)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                }
                setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
                setOnClickListener {
                    friendUnlockCipherShown = !friendUnlockCipherShown
                    shown = friendUnlockCipherShown
                    textSize = if (friendUnlockCipherShown) 17f else 13f
                    refresh()
                }
            },
            matchWrap().apply { topMargin = dp(context, 14) }
        )

        // ── 输入显示区 ──────────────────────────────
        container.addView(
            TextView(context).apply {
                text = if (friendUnlockInput.isEmpty()) "请输入密码" else friendUnlockInput
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(
                    if (friendUnlockInput.isEmpty()) {
                        Color.parseColor(tint(p.faint, 0xFF))
                    } else {
                        android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text))
                    }
                )
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.surface)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                }
                setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
                challengeAnswerText = this
            },
            matchWrap().apply { topMargin = dp(context, 12) }
        )

        // ── 反馈区 ──────────────────────────────────
        container.addView(
            TextView(context).apply {
                text = friendUnlockFeedback
                textSize = 12f
                setTextColor(
                    if (friendUnlockFeedbackIsError) {
                        android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.error))
                    } else {
                        android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.success))
                    }
                )
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(
                        android.graphics.Color.parseColor(
                            tint(if (friendUnlockFeedbackIsError) p.error else p.success, 0x18)
                        )
                    )
                }
                setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
                visibility = if (friendUnlockFeedback.isBlank()) View.GONE else View.VISIBLE
                challengeFeedbackText = this
            },
            matchWrap().apply { topMargin = dp(context, 10) }
        )

        // ── 确认按钮（输入区正下方固定可见，无需滚动） ──────
        container.addView(
            Button(context).apply {
                text = "验证密码"
                textSize = 15f
                setTextColor(
                    android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.bg))
                )
                isAllCaps = false
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
                }
                setOnClickListener { onSubmitFriendUnlock(context, lockState) }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(context, 50)
            ).apply { topMargin = dp(context, 12) }
        )

        // ── 自绘键盘 ────────────────────────────────
        val keyboardBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        challengeKeyboardBox = keyboardBox
        if (landscape) {
            host.addView(
                keyboardBox,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f)
                    .apply {
                        marginStart = dp(context, 14)
                        gravity = Gravity.CENTER_VERTICAL
                    }
            )
        } else {
            container.addView(keyboardBox, matchWrap().apply { topMargin = dp(context, 12) })
        }
        renderFriendKeyboard(context, lockState)

        // ── 返回锁机 ────────────────────────────────
        container.addView(
            Button(context).apply {
                text = "返回锁机界面"
                textSize = 13f
                setTextColor(Color.parseColor(tint(p.haze, 0xE6)))
                isAllCaps = false
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10).toFloat()
                    setColor(android.graphics.Color.parseColor(tint(p.card, 0xA6)))
                    setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                }
                setPadding(dp(context, 20), dp(context, 9), dp(context, 20), dp(context, 9))
                setOnClickListener {
                    val ctx = lastContext ?: context
                    exitFriendUnlockMode(
                        ctx, lockState,
                        onStartChallenge = lastChallengeCallback ?: {},
                        onRequestPause = lastPauseCallback
                    )
                }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
                topMargin = dp(context, 14)
            }
        )

        return host
    }

    /** 渲染朋友密码验证的自绘键盘（字母页 / 数字页可切换，默认字母页）。 */
    private fun renderFriendKeyboard(
        context: Context,
        lockState: LockState
    ) {
        val p = palette(context)
        val box = challengeKeyboardBox ?: return
        box.removeAllViews()

        val rows: List<List<String>> = if (friendUnlockLetterPage) {
            listOf(
                listOf("A", "B", "C", "D", "E", "F", "G"),
                listOf("H", "I", "J", "K", "L", "M", "N"),
                listOf("O", "P", "Q", "R", "S", "T", "U"),
                listOf("V", "W", "X", "Y", "Z", "⌫")
            )
        } else {
            listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("-", "0", ".")
            )
        }

        rows.forEach { row ->
            box.addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    row.forEach { key ->
                        addView(
                            buildKeyButton(context, key) {
                                when (key) {
                                    "⌫" -> onFriendKeyBackspace()
                                    else -> onFriendKeyInput(key)
                                }
                            },
                            LinearLayout.LayoutParams(
                                0, dp(context, 46), 1f
                            ).apply {
                                marginStart = dp(context, 3)
                                marginEnd = dp(context, 3)
                                topMargin = dp(context, 3)
                                bottomMargin = dp(context, 3)
                            }
                        )
                    }
                },
                matchWrap()
            )
        }

        // 功能键行：ABC/123 切换、清空、退格（数字页）
        box.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    buildKeyButton(
                        context,
                        if (friendUnlockLetterPage) "123" else "ABC"
                    ) {
                        friendUnlockLetterPage = !friendUnlockLetterPage
                        renderFriendKeyboard(context, lockState)
                    },
                    LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply {
                        marginStart = dp(context, 3); marginEnd = dp(context, 3)
                    }
                )
                if (!friendUnlockLetterPage) {
                    addView(
                        buildKeyButton(context, "⌫") { onFriendKeyBackspace() },
                        LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply {
                            marginStart = dp(context, 3); marginEnd = dp(context, 3)
                        }
                    )
                }
                addView(
                    buildKeyButton(context, "清空") {
                        friendUnlockInput = ""
                        refreshFriendAnswerText()
                    },
                    LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply {
                        marginStart = dp(context, 3); marginEnd = dp(context, 3)
                    }
                )
            },
            matchWrap()
        )
    }

    private fun onFriendKeyInput(key: String) {
        if (friendUnlockInput.length >= 24) return
        friendUnlockInput += key
        refreshFriendAnswerText()
    }

    private fun onFriendKeyBackspace() {
        if (friendUnlockInput.isNotEmpty()) {
            friendUnlockInput = friendUnlockInput.dropLast(1)
            refreshFriendAnswerText()
        }
    }

    private fun refreshFriendAnswerText() {
        val p = overlayPalette ?: com.focusguard.app.ui.theme.FocusColors.ink
        challengeAnswerText?.let { tv ->
            tv.text = if (friendUnlockInput.isEmpty()) "请输入密码" else friendUnlockInput
            tv.setTextColor(
                if (friendUnlockInput.isEmpty()) {
                    Color.parseColor(tint(p.faint, 0xFF))
                } else {
                    android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text))
                }
            )
        }
    }

    /** 提交朋友密码：验证通过 → 回调解锁；失败 → 提示并清空输入。 */
    private fun onSubmitFriendUnlock(
        context: Context,
        lockState: LockState
    ) {
        if (friendUnlockInput.isBlank()) return
        if (lockState.verifyFriendPassword(friendUnlockInput)) {
            Log.d(TAG, "悬浮窗朋友密码验证通过")
            val cb = friendUnlockPassedCallback
            isFriendUnlockMode = false
            isChallengeMode = false
            friendUnlockPassedCallback = null
            friendUnlockInput = ""
            friendUnlockFeedback = ""
            clearChallengeViewRefs()
            cb?.invoke()
        } else {
            friendUnlockFeedback = "密码不正确，请重新输入"
            friendUnlockFeedbackIsError = true
            friendUnlockInput = ""
            challengeFeedbackText?.let { tv ->
                tv.text = friendUnlockFeedback
                tv.visibility = View.VISIBLE
                tv.setTextColor(
                    android.graphics.Color.parseColor(
                        com.focusguard.app.ui.theme.FocusColors.hex(
                            (overlayPalette ?: com.focusguard.app.ui.theme.FocusColors.ink).error
                        )
                    )
                )
                shake(tv)
            }
            refreshFriendAnswerText()
        }
    }

    /**
     * 渲染自绘键盘（数字页 / 字母页可切换）。
     *
     * 为什么自绘而不用系统输入法：非 Activity 窗口挂 IME 在部分 ROM
     * （尤其华为）上不稳定，历史上导致过"打开输入法就闪退"。自绘键盘
     * 零 IME 依赖，彻底规避该类问题。
     */
    private fun renderKeyboard(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession
    ) {
        val p = palette(context)
        val box = challengeKeyboardBox ?: return
        box.removeAllViews()

        // 选择题：把选项文字完整列出来（整行可点）。
        // 此前只画 A/B/C/D 字母键，而题库的题干里不含选项 ⇒ 用户只能盲猜。
        if (session.question.options.isNotEmpty()) {
            val multi = session.question.answer.length > 1
            session.question.options.forEachIndexed { index, raw ->
                val letter = ('A' + index).toString()
                val picked = multi && letter in session.input
                // 题库选项通常自带「A. 」前缀，没有时补上，保证字母与文字一一对应
                val label = if (raw.trimStart().startsWith(letter)) raw.trim() else "$letter. $raw"
                box.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 15f
                        setTextColor(
                            android.graphics.Color.parseColor(
                                if (picked) com.focusguard.app.ui.theme.FocusColors.hex(p.bg)
                                else com.focusguard.app.ui.theme.FocusColors.hex(p.text)
                            )
                        )
                        setPadding(
                            dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12)
                        )
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 12).toFloat()
                            setColor(
                                android.graphics.Color.parseColor(
                                    if (picked) tint(p.accent, 0xE6) else tint(p.card, 0xA6)
                                )
                            )
                            setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xB3)))
                        }
                        isClickable = true
                        setOnClickListener {
                            if (session.switching || session.cooling) return@setOnClickListener
                            if (multi) {
                                // 多选：点选切换，选好后点下方「提交答案」
                                session.input = if (letter in session.input) session.input.replace(letter, "")
                                else (session.input + letter).toCharArray().sorted().joinToString("")
                                refreshAnswerText(session)
                                renderKeyboard(context, lockState, session)
                            } else {
                                session.input = letter
                                refreshAnswerText(session)
                                onSubmitAnswer(context, lockState, session)
                            }
                        }
                    },
                    matchWrap().apply { bottomMargin = dp(context, 8) }
                )
            }
        }

        val rows: List<List<String>> = if (challengeLetterPage) {
            listOf(
                listOf("A", "B", "C", "D", "E", "F", "G"),
                listOf("H", "I", "J", "K", "L", "M", "N"),
                listOf("O", "P", "Q", "R", "S", "T", "U"),
                listOf("V", "W", "X", "Y", "Z", "⌫")
            )
        } else {
            listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("-", "0", ".")
            )
        }

        rows.forEach { row ->
            box.addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    row.forEach { key ->
                        addView(
                            buildKeyButton(context, key) {
                                when (key) {
                                    "⌫" -> onKeyBackspace(session)
                                    else -> onKeyInput(session, key)
                                }
                            },
                            LinearLayout.LayoutParams(
                                0, dp(context, 46), 1f
                            ).apply {
                                marginStart = dp(context, 3)
                                marginEnd = dp(context, 3)
                                topMargin = dp(context, 3)
                                bottomMargin = dp(context, 3)
                            }
                        )
                    }
                },
                matchWrap()
            )
        }

        // 功能键行：ABC/123 切换、清空、退格（数字页）、提交
        box.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    buildKeyButton(
                        context,
                        if (challengeLetterPage) "123" else "ABC"
                    ) {
                        challengeLetterPage = !challengeLetterPage
                        renderKeyboard(context, lockState, session)
                    },
                    LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply {
                        marginStart = dp(context, 3); marginEnd = dp(context, 3)
                    }
                )
                if (!challengeLetterPage) {
                    addView(
                        buildKeyButton(context, "⌫") { onKeyBackspace(session) },
                        LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply {
                            marginStart = dp(context, 3); marginEnd = dp(context, 3)
                        }
                    )
                }
                addView(
                    buildKeyButton(context, "清空") {
                        if (!session.switching) {
                            session.input = ""
                            refreshAnswerText(session)
                        }
                    },
                    LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply {
                        marginStart = dp(context, 3); marginEnd = dp(context, 3)
                    }
                )
            },
            matchWrap()
        )

        // 提交 + 换一题 + 草稿纸
        // 草稿纸放在底部操作区：这里是拇指区、也远离顶部 90dp 触摸死区
        // （root.dispatchTouchEvent 会吞掉 rawY<90dp 的触摸，防止下拉通知栏）。
        box.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    Button(context).apply {
                        text = "✎"
                        textSize = 16f
                        isAllCaps = false
                        setTextColor(android.graphics.Color.parseColor(
                            com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 10).toFloat()
                            setColor(android.graphics.Color.parseColor(tint(p.accent, 0x26)))
                            setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.accent, 0x8C)))
                        }
                        setOnClickListener {
                            Log.d(TAG, "点击草稿纸按钮")
                            openScratchpadFn?.invoke()
                        }
                    },
                    LinearLayout.LayoutParams(dp(context, 52), dp(context, 50)).apply {
                        marginStart = dp(context, 3)
                        topMargin = dp(context, 8)
                    }
                )
                addView(
                    Button(context).apply {
                        text = "提交答案"
                        textSize = 15f
                        setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.bg)))
                        isAllCaps = false
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 10).toFloat()
                            setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.accent)))
                        }
                        setOnClickListener { onSubmitAnswer(context, lockState, session) }
                    },
                    LinearLayout.LayoutParams(0, dp(context, 50), 1.6f).apply {
                        marginStart = dp(context, 3)
                        marginEnd = dp(context, 3)
                        topMargin = dp(context, 8)
                    }
                )
                addView(
                    Button(context).apply {
                        val used = lockState.challengeRefreshCount
                        val exhausted = used >= 5
                        text = if (exhausted) "换题已满(5/5)" else "换一题($used/5)"
                        textSize = 12f
                        isAllCaps = false
                        isEnabled = !exhausted
                        setTextColor(
                            if (exhausted) Color.parseColor(tint(p.faint, 0xFF))
                            else Color.parseColor(tint(p.haze, 0xE6))
                        )
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 10).toFloat()
                            setColor(
                                if (exhausted) android.graphics.Color.parseColor(tint(p.card, 0x66))
                                else android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.card))
                            )
                            setStroke(dp(context, 1), android.graphics.Color.parseColor(tint(p.line, 0xFF)))
                        }
                        challengeRefreshButton = this
                        setOnClickListener {
                            if (session.switching) return@setOnClickListener
                            if (lockState.challengeRefreshCount >= 5) return@setOnClickListener
                            // 冷却中换题也不行，否则可以靠换题绕过等待
                            if (lockState.isInCooldown) return@setOnClickListener
                            lockState.recordChallengeRefresh()
                            session.refreshCount = lockState.challengeRefreshCount
                            nextQuestion(context, lockState, session)
                        }
                    },
                    LinearLayout.LayoutParams(0, dp(context, 50), 1f).apply {
                        marginStart = dp(context, 3)
                        marginEnd = dp(context, 3)
                        topMargin = dp(context, 8)
                    }
                )
            },
            matchWrap()
        )
    }

    /** 构建一个键盘按键。 */
    private fun buildKeyButton(
        context: Context,
        label: String,
        onClick: () -> Unit
    ): Button = Button(context).apply {
        val p = palette(context)
        text = label
        textSize = if (label.length > 1) 13f else 17f
        setTextColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text)))
        isAllCaps = false
        setPadding(0, 0, 0, 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(context, 10).toFloat()
            setColor(android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.surface)))
        }
        // 按压回弹反馈（不动点击逻辑，仅视觉）
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
            }
            false
        }
        setOnClickListener {
            try {
                onClick()
            } catch (e: Exception) {
                Log.w(TAG, "键盘按键异常：${e.message}")
            }
        }
    }

    private fun onKeyInput(session: OverlayChallengeSession, key: String) {
        if (session.switching || session.cooling || session.preparing) return
        if (session.input.length >= 24) return
        session.input += key
        refreshAnswerText(session)
    }

    private fun onKeyBackspace(session: OverlayChallengeSession) {
        if (session.switching || session.preparing) return
        if (session.input.isNotEmpty()) {
            session.input = session.input.dropLast(1)
            refreshAnswerText(session)
        }
    }

    private fun refreshAnswerText(session: OverlayChallengeSession) {
        val p = overlayPalette ?: com.focusguard.app.ui.theme.FocusColors.ink
        challengeAnswerText?.let { tv ->
            tv.text = session.input.ifEmpty { "请输入答案" }
            tv.setTextColor(
                if (session.input.isEmpty()) {
                    Color.parseColor(tint(p.faint, 0xFF))
                } else {
                    android.graphics.Color.parseColor(com.focusguard.app.ui.theme.FocusColors.hex(p.text))
                }
            )
        }
    }

    /** 提交答案：判分 → 通过则回调，否则显示解析并自动换题。 */
    private fun onSubmitAnswer(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession
    ) {
        if (session.switching || session.cooling || session.preparing || lockState.isInCooldown) return
        if (session.input.isBlank()) return

        val correct = generator(context).isAnswerCorrect(session.input, session.question.answer)
        if (correct) {
            lockState.recordCorrectAnswer()
            generator(context).easeDifficulty = false
            session.easeNext = false
            session.correctCount += 1
            challengeProgressText?.text = "${session.correctCount} / ${session.requiredCorrect}"
            if (session.correctCount >= session.requiredCorrect) {
                Log.d(TAG, "悬浮窗答题通过（forPause=${session.forPause}）")
                val cb = challengePassedCallback
                val forPause = session.forPause
                isChallengeMode = false
                challengeSession = null
                challengePassedCallback = null
                prefetchedQuestion = null
                clearChallengeViewRefs()
                cb?.invoke(forPause)
                return
            }
            showFeedback(
                session,
                "回答正确！还需 ${session.requiredCorrect - session.correctCount} 题",
                isError = false
            )
            session.switching = true
            uiHandler.postDelayed({
                session.switching = false
                nextQuestion(context, lockState, session)
            }, 900L)
        } else {
            val msg = buildString {
                append("回答错误。正确答案：${session.question.answer}")
                if (session.question.explanation.isNotBlank()) {
                    append("\n解析：${session.question.explanation}")
                }
            }
            onWrong(context, lockState, session, msg)
        }
    }

    private fun showFeedback(session: OverlayChallengeSession, msg: String, isError: Boolean) {
        val p = overlayPalette ?: com.focusguard.app.ui.theme.FocusColors.ink
        session.feedback = msg
        session.feedbackIsError = isError
        challengeFeedbackText?.let { tv ->
            tv.text = msg
            tv.visibility = View.VISIBLE
            tv.setTextColor(
                android.graphics.Color.parseColor(
                    com.focusguard.app.ui.theme.FocusColors.hex(if (isError) p.error else p.success)
                )
            )
            if (isError) shake(tv)
        }
    }

    /** 换下一题（不清空进度）：后台生成，避免在答题过程中卡主线程。 */
    private fun nextQuestion(
        context: Context,
        lockState: LockState,
        session: OverlayChallengeSession
    ) {
        if (challengeSession !== session) return
        session.preparing = true
        session.switching = true
        session.input = ""
        session.feedback = ""
        session.feedbackIsError = false
        session.refreshCount = lockState.challengeRefreshCount
        val appCtx = context.applicationContext
        val difficulty = if (session.requiredCorrect >= 3) 3 else 2
        val ease = session.easeNext
        overlayBgExecutor.execute {
            runCatching {
                val gen = ChallengeGenerator(appCtx).apply { easeDifficulty = ease }
                val q = gen.generate(difficulty = difficulty)
                uiHandler.post {
                    if (challengeSession !== session) return@post
                    session.question = q
                    session.preparing = false
                    session.switching = false
                    session.startedAt = android.os.SystemClock.elapsedRealtime()
                    session.secondsLeft = q.timeLimitSec.coerceAtLeast(30)
                    challengeQuestionText?.text = q.question
                    challengeFeedbackText?.visibility = View.GONE
                    // 原生回退版的选项区是按题目重建的
                    runCatching { renderKeyboard(appCtx, lockState, session) }
                    refreshAnswerText(session)
                    challengeRefreshButton?.let { btn ->
                        val used = lockState.challengeRefreshCount
                        val exhausted = used >= 5
                        val p = palette(appCtx)
                        btn.text = if (exhausted) "换题已满(5/5)" else "换一题($used/5)"
                        btn.isEnabled = !exhausted
                        btn.setTextColor(
                            if (exhausted) Color.parseColor(tint(p.faint, 0xFF))
                            else Color.parseColor(tint(p.haze, 0xE6))
                        )
                    }
                }
            }.onFailure { e ->
                Log.e(TAG, "换题生成失败：${e.message}", e)
                uiHandler.post {
                    if (challengeSession !== session) return@post
                    session.preparing = false
                    session.switching = false
                    session.feedback = "题目生成失败，请点击「换一题」重试"
                    session.feedbackIsError = true
                }
            }
        }
    }

    /** 取一条箴言：优先用户自定义（每行一条随机），否则内置库。 */
    private fun pickMotto(context: Context): String {
        val custom = runCatching {
            com.focusguard.app.data.Settings(context).customMottos
        }.getOrDefault("")
        val customList = custom.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return if (customList.isNotEmpty()) {
            customList.random()
        } else {
            BUILTIN_MOTTOS.random()
        }
    }

    private val BUILTIN_MOTTOS = listOf(
        "把手机放下，把时间还给自己。",
        "专注不是天赋，是每天的选择。",
        "现在做的事，正在塑造未来的你。",
        "一次只做一件事，做完再做下一件。",
        "自律给我自由。",
        "别让短视频偷走你的梦想。",
        "深度工作，才是真正的生产力。",
        "坚持一下，你会感谢现在的自己。"
    )

    /** 必须在主线程调用。 */
    private fun cleanupOnMain() {
        clockRunnable?.let { uiHandler.removeCallbacks(it) }
        clockRunnable = null
        uiHandler.removeCallbacks(overlayWatchdog)
        currentLockState = null
        lastPauseCallback = null
        try {
            val root = overlayRoot
            val wm = windowManager
            val a11y = com.focusguard.app.access.GuardAccessibilityService.instance
            if (root != null && wm != null) {
                if (attachedViaA11y && a11y != null) {
                    a11y.detachTopOverlay()
                } else if (root.isAttachedToWindow) {
                    // 已经在别处（或随无障碍服务销毁）被移除时不要再 remove，会抛
                    // "View not attached to window manager" 把后面的清理全跳过。
                    wm.removeViewImmediate(root)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "移除覆盖层视图失败：${e.message}")
        }
        attachedViaA11y = false
        a11yTriedInstance = null
        overlayRoot = null
        windowManager = null
        timeText = null
        statusText = null
        wallClockText = null
        wallDateText = null
        modeBadgeText = null
        lastForeignKey = ""
        isShowing = false
        destroyComposeViews()
        runCatching { overlayComposeOwner?.destroy() }
        overlayComposeOwner = null
        // 注意：isFriendUnlockMode / friendUnlock* 故意**不清空**——窗口被 ROM
        // 回收后 verifyAttached → show → attachWindow 靠它们恢复朋友验证界面
        // 与输入进度（与 challengeSession 的生存语义一致）；正常退出路径
        // （exitFriendUnlockMode / 验证通过）已在复位标志后才进入这里。
        clearChallengeViewRefs()
    }
}
