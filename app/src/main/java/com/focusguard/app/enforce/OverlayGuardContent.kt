package com.focusguard.app.enforce

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.challenge.ChallengeQuestion
import com.focusguard.app.data.LockState
import com.focusguard.app.data.MemoItem
import com.focusguard.app.data.MemoStore
import com.focusguard.app.data.Settings
import com.focusguard.app.ui.kit.*
import com.focusguard.app.ui.theme.AppBackground
import kotlinx.coroutines.delay

/**
 * 悬浮窗内答题会话状态。
 *
 * 字段用 Compose 快照状态承载：作答页只更新对应状态，不再整屏增删 View；
 * 窗口被 ROM 回收重建 / 旋转时，状态还在，界面可以原样恢复。
 */
internal class OverlayChallengeSession(
    initialQuestion: ChallengeQuestion?,
    val requiredCorrect: Int,
    val forPause: Boolean,
    initialRefreshCount: Int = 0
) {
    var question by mutableStateOf(
        initialQuestion ?: ChallengeQuestion(
            question = "正在准备题目…",
            answer = "",
            explanation = "",
            timeLimitSec = 120
        )
    )
    /** 题目仍在后台生成中（首帧先画界面，题目就绪后自动填充）。 */
    var preparing by mutableStateOf(initialQuestion == null)
    var input by mutableStateOf("")
    var correctCount by mutableIntStateOf(0)
    var feedback by mutableStateOf("")
    var feedbackIsError by mutableStateOf(false)
    /** 反馈展示/换题中，禁用输入。 */
    var switching by mutableStateOf(false)
    /** 答错次数用完后的冷却中。 */
    var cooling by mutableStateOf(false)
    var startedAt: Long = android.os.SystemClock.elapsedRealtime()
    var secondsLeft by mutableIntStateOf(initialQuestion?.timeLimitSec ?: 120)
    var cooldownSec by mutableIntStateOf(0)
    var freeWrongLeft by mutableIntStateOf(0)
    var refreshCount by mutableIntStateOf(initialRefreshCount)
    /** 答错后下一题降一档难度（答对后复位）。 */
    var easeNext by mutableStateOf(false)
}

private val OVERLAY_MOTTOS = listOf(
    "把手机放下，把时间还给自己。",
    "专注不是天赋，是每天的选择。",
    "现在做的事，正在塑造未来的你。",
    "一次只做一件事，做完再做下一件。",
    "自律给我自由。",
    "别让短视频偷走你的梦想。",
    "深度工作，才是真正的生产力。",
    "坚持一下，你会感谢现在的自己。"
)

private fun overlayMotto(context: android.content.Context): String {
    val custom = runCatching { Settings(context).customMottos }.getOrDefault("")
    val list = custom.lines().map { it.trim() }.filter { it.isNotBlank() }
    return if (list.isNotEmpty()) list.random() else OVERLAY_MOTTOS.random()
}

private fun formatCountdown(secs: Int): String {
    val s = secs.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%02d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/**
 * 普通模式悬浮窗锁机主页（Compose + 全局主题组件库）。
 *
 * 与整机 Activity 锁机页共用 AppThemeRoot(overlay = true)，因此原生 / Mochi / Miuix
 * 三套控件、配色、圆角、字重会随全局设置一起切换；悬浮窗不再使用那套写死的旧 View 界面。
 */
@Composable
fun OverlayLockContent(
    lockState: LockState,
    modeLabel: String,
    onStartChallenge: () -> Unit,
    onRequestPause: (() -> Unit)?
) {
    val c = AppTheme.colors
    val context = LocalContext.current
    val isPomodoro = lockState.lockSource == LockState.SOURCE_POMODORO
    val unlockStrength = lockState.unlockStrength
    val pauseEnabled = lockState.pauseEnabled
    val pauseQuota = lockState.pauseQuota
    val pauseUsed = lockState.pauseUsed
    val pauseMinutes = lockState.pauseMinutes

    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var remainingEvent by remember { mutableIntStateOf(lockState.remainingSeconds) }
    var pomodoroEvent by remember { mutableIntStateOf(lockState.pomodoroRemainingSeconds) }
    var pauseEvent by remember { mutableIntStateOf(lockState.pauseRemainingSeconds) }
    var isPaused by remember { mutableStateOf(lockState.isPaused) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            remainingEvent = lockState.remainingSeconds
            pomodoroEvent = lockState.pomodoroRemainingSeconds
            pauseEvent = lockState.pauseRemainingSeconds
            isPaused = lockState.isPaused
            delay(1000L)
        }
    }

    val isRelaxed = isPaused
    val accent = if (isRelaxed) c.tertiary else c.primary
    val onAccent = if (isRelaxed) c.onTertiary else c.onPrimary

    val shownSeconds = when {
        isPaused -> pauseEvent
        isPomodoro -> pomodoroEvent
        else -> remainingEvent
    }
    val totalSeconds = remember {
        if (isPomodoro) lockState.pomodoroPhaseTotalSeconds.coerceAtLeast(1)
        else lockState.remainingSeconds.coerceAtLeast(1)
    }
    val progress = (shownSeconds.toFloat() / totalSeconds).coerceIn(0f, 1f)

    val timeFormat = remember { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()) }
    val dateFormat = remember { java.text.SimpleDateFormat("M月d日 EEEE", java.util.Locale.CHINA) }
    val clockText = timeFormat.format(java.util.Date(nowMillis))
    val dateText = dateFormat.format(java.util.Date(nowMillis))

    val statusText = when {
        isPaused -> "暂停中 · 可自由使用"
        isPomodoro && lockState.pomodoroIsWorkPhase -> "番茄钟 · 专注阶段"
        isPomodoro -> "番茄钟 · 休息阶段"
        lockState.lockSource == "AI" -> "AI 检测到娱乐 · 已锁定"
        else -> "设备已锁定"
    }
    val remainingLabel = when {
        isPaused -> "暂停剩余"
        isPomodoro && !lockState.pomodoroIsWorkPhase -> "休息剩余"
        else -> "锁定剩余"
    }

    val pending = remember {
        runCatching { MemoStore(context).getPending() }.getOrDefault(emptyList())
    }
    val motto = remember { overlayMotto(context) }

    Box(modifier = Modifier.fillMaxSize()) {
        AppBackground(
            modifier = Modifier.fillMaxSize(),
            accent = accent,
            secondary = c.tertiary,
            base = c.background,
            surface = c.surface
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(top = 54.dp, bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ── 守护模式胶囊（只读，不可点） ────────────────────
            Surface(
                shape = RoundedCornerShape(50),
                color = accent.copy(alpha = 0.12f),
                contentColor = accent,
                border = BorderStroke(1.dp, accent.copy(alpha = 0.32f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = accent
                    )
                    Text(
                        text = modeLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // ── 时钟与日期 ──────────────────────────────────
            Text(
                text = clockText,
                fontSize = 54.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.sp,
                color = c.onBackground
            )
            Text(
                text = dateText,
                fontSize = 13.sp,
                letterSpacing = 1.sp,
                color = c.onSurfaceVariant
            )

            Spacer(Modifier.height(20.dp))

            // ── 锁定状态主卡 ────────────────────────────────
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isRelaxed) Icons.Default.LockOpen else Icons.Default.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(26.dp),
                            tint = accent
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (isRelaxed) "暂停中" else "专注锁定中",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = statusText,
                        fontSize = 13.sp,
                        color = c.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = formatCountdown(shownSeconds),
                        fontSize = 50.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        fontFamily = FontFamily.SansSerif
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(c.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress.coerceIn(0f, 1f))
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(accent)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = remainingLabel, fontSize = 11.sp, color = c.onSurfaceVariant)
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            fontSize = 11.sp,
                            color = c.onSurfaceVariant
                        )
                    }
                }
            }

            // ── 待办清单 ────────────────────────────────────
            if (pending.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                OverlayMemoCard(pending = pending)
            }

            // ── 今日箴言 ────────────────────────────────────
            Spacer(Modifier.height(14.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        text = "今日箴言",
                        fontSize = 11.sp,
                        letterSpacing = 2.sp,
                        fontWeight = FontWeight.Medium,
                        color = c.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = motto,
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = c.onSurface.copy(alpha = 0.92f)
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // ── 解锁操作区 ──────────────────────────────────
            if (!isPaused) {
                when {
                    unlockStrength == 4 -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = c.errorContainer,
                            contentColor = c.onErrorContainer
                        ) {
                            Text(
                                text = "本次锁机不可提前解锁，请等待时间结束",
                                fontSize = 13.sp,
                                color = c.onErrorContainer,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                            )
                        }
                    }
                    else -> {
                        Text(
                            text = when (unlockStrength) {
                                2 -> "需连续答对 5 道题目才能解锁"
                                3 -> "输入朋友提供的密码即可解锁"
                                else -> "答对 1 道题目即可提前解锁"
                            },
                            fontSize = 12.sp,
                            color = c.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = onStartChallenge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accent,
                                contentColor = onAccent
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Psychology,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = onAccent
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = when (unlockStrength) {
                                    2 -> "开始挑战 · 5 题"
                                    3 -> "朋友辅助解锁"
                                    else -> "答题解锁"
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = onAccent
                            )
                        }
                    }
                }

                if (pauseEnabled) {
                    Spacer(Modifier.height(10.dp))
                    if (pauseQuota > pauseUsed && onRequestPause != null) {
                        OutlinedButton(
                            onClick = onRequestPause,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text(
                                text = "答题申请暂停（剩 ${pauseQuota - pauseUsed} 次 · 每次 $pauseMinutes 分钟）",
                                fontSize = 12.sp,
                                color = c.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            text = "暂停次数已用完（共 $pauseQuota 次）",
                            fontSize = 11.sp,
                            color = c.outline
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayMemoCard(pending: List<MemoItem>) {
    val c = AppTheme.colors
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "待办清单",
                    fontSize = 12.sp,
                    letterSpacing = 1.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.onSurfaceVariant
                )
                Text(
                    text = "${pending.size} 项",
                    fontSize = 11.sp,
                    color = c.outline
                )
            }
            Spacer(Modifier.height(6.dp))
            pending.take(4).forEach { item ->
                val tag = when {
                    item.overdue -> "逾期"
                    item.priority == 2 -> "紧急"
                    item.priority == 1 -> "重要"
                    else -> ""
                }
                val tagColor = when {
                    item.overdue || item.priority == 2 -> c.error
                    item.priority == 1 -> c.primary
                    else -> c.onSurfaceVariant
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(tagColor)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = item.text,
                        fontSize = 14.sp,
                        color = c.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (tag.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = tagColor.copy(alpha = 0.14f),
                            contentColor = tagColor
                        ) {
                            Text(
                                text = tag,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = tagColor,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            if (pending.size > 4) {
                Text(
                    text = "还有 ${pending.size - 4} 项…",
                    fontSize = 11.sp,
                    color = c.outline,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

/**
 * 悬浮窗内作答页（Compose + 全局主题组件库）。
 *
 * 状态全部来自 [OverlayChallengeSession]，按键/选项只改状态触发局部重组，
 * 不再整屏 removeAllViews 重建；题目由后台线程生成，点击「答题解锁」零等待。
 */
@Composable
internal fun OverlayChallengeContent(
    session: OverlayChallengeSession,
    letterPage: Boolean,
    onOption: (String) -> Unit,
    onKey: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
    onRefresh: () -> Unit,
    onToggleLetterPage: () -> Unit,
    onOpenScratchpad: () -> Unit,
    onBackToLock: () -> Unit
) {
    val c = AppTheme.colors
    val options = session.question.options
    val multi = session.question.answer.uppercase().toSet().count { it in 'A'..'H' } >= 2
    val locked = session.switching || session.cooling
    val canSubmit = !session.preparing && !locked && session.input.isNotBlank() &&
        (options.isEmpty() || multi)
    val refreshLeft = (5 - session.refreshCount).coerceAtLeast(0)
    val accent = c.primary

    Box(modifier = Modifier.fillMaxSize()) {
        AppBackground(
            modifier = Modifier.fillMaxSize(),
            accent = accent,
            secondary = c.tertiary,
            base = c.background,
            surface = c.surface
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 54.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ── 标题 + 进度（非交互，避开顶部触摸拦截区） ─────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Psychology,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (session.forPause) "申请暂停" else "答题解锁",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.onBackground
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = accent.copy(alpha = 0.12f),
                    contentColor = accent
                ) {
                    Text(
                        text = "${session.correctCount} / ${session.requiredCorrect}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.outlineVariant.copy(alpha = 0.5f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(
                            (session.correctCount.toFloat() / session.requiredCorrect.coerceAtLeast(1))
                                .coerceIn(0f, 1f)
                        )
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.tertiary)
                )
            }

            Text(
                text = if (session.forPause) {
                    "答对 ${session.requiredCorrect} 题即可换取一次暂停；答错会给出解析并换题"
                } else {
                    "答对 ${session.requiredCorrect} 题即可解锁；答错会给出解析并换题，进度不清零"
                },
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = c.onSurfaceVariant
            )

            // ── 题目卡 ──────────────────────────────────────
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "题目",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                        Text(
                            text = when {
                                session.cooling -> "冷却 %d:%02d".format(session.cooldownSec / 60, session.cooldownSec % 60)
                                session.preparing -> "出题中…"
                                session.switching -> "换题中…"
                                else -> "${session.secondsLeft.coerceAtLeast(0)}s · 可错 ${session.freeWrongLeft}"
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (session.secondsLeft <= 15 && !session.cooling) c.error else c.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (session.preparing) "正在准备题目…" else session.question.question,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 26.sp,
                        color = if (session.preparing) c.onSurfaceVariant else c.onSurface
                    )
                }
            }

            // ── 反馈 / 解析 ──────────────────────────────────
            if (session.feedback.isNotBlank()) {
                val feedbackColor = if (session.feedbackIsError) c.error else c.tertiary
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = feedbackColor.copy(alpha = 0.12f),
                    contentColor = feedbackColor
                ) {
                    Text(
                        text = session.feedback,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = c.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    )
                }
            }

            // ── 选择题选项 ──────────────────────────────────
            if (!session.preparing && options.isNotEmpty()) {
                options.forEachIndexed { index, raw ->
                    val letter = ('A' + index).toString()
                    val picked = multi && letter in session.input
                    val label = if (raw.trimStart().startsWith(letter)) raw.trim() else "$letter. $raw"
                    Surface(
                        onClick = { if (!locked) onOption(letter) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = if (picked) accent else c.surfaceContainerLow,
                        contentColor = if (picked) c.onPrimary else c.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (picked) accent else c.outlineVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Text(
                            text = label,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = if (picked) c.onPrimary else c.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        )
                    }
                }
            }

            // ── 填空题：答案显示 + 自绘键盘 ─────────────────────
            if (!session.preparing && options.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = c.surface,
                    contentColor = c.onSurface,
                    border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = 0.6f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = session.input.ifEmpty { "用下方键盘输入答案" },
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (session.input.isEmpty()) c.outline else c.onSurface,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                val rows: List<List<String>> = if (letterPage) {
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        row.forEach { key ->
                            OverlayKeyButton(
                                label = key,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp),
                                onClick = {
                                    if (!locked) {
                                        when (key) {
                                            "⌫" -> onBackspace()
                                            else -> onKey(key)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OverlayKeyButton(
                        label = if (letterPage) "123" else "ABC",
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        onClick = onToggleLetterPage
                    )
                    if (!letterPage) {
                        OverlayKeyButton(
                            label = "⌫",
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            onClick = { if (!locked) onBackspace() }
                        )
                    }
                    OverlayKeyButton(
                        label = "清空",
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        onClick = { if (!locked) onClear() }
                    )
                }
            }

            // ── 底部操作区（拇指区，远离顶部拦截区） ───────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onOpenScratchpad,
                    modifier = Modifier
                        .width(52.dp)
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "草稿纸",
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (options.isEmpty() || multi) {
                    Button(
                        onClick = onSubmit,
                        enabled = canSubmit,
                        modifier = Modifier
                            .weight(1.5f)
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = c.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = when {
                                session.preparing -> "出题中…"
                                session.switching -> "准备下一题…"
                                else -> "提交答案"
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (canSubmit) c.onPrimary else c.onSurface.copy(alpha = 0.38f)
                        )
                    }
                }
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !locked && !session.preparing && refreshLeft > 0,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = if (!locked && refreshLeft > 0) accent else c.outline,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (refreshLeft <= 0) "换题已满" else "换一题(${session.refreshCount}/5)",
                        fontSize = 12.sp,
                        color = if (!locked && refreshLeft > 0) c.onSurface else c.outline
                    )
                }
            }

            TextButton(
                onClick = onBackToLock,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "返回锁机界面",
                    fontSize = 13.sp,
                    color = c.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OverlayKeyButton(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = AppTheme.colors
    Button(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = c.surfaceContainerLow,
            contentColor = c.onSurface
        ),
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(
            text = label,
            fontSize = if (label.length > 1) 13.sp else 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.onSurface
        )
    }
}

/**
 * 悬浮窗内朋友辅助解锁界面（强度 3）。
 * 与答题页同一套视觉，随全局主题组件库切换。
 */
@Composable
fun OverlayFriendUnlockContent(
    cipher: String,
    shift: Int,
    input: String,
    feedback: String,
    feedbackIsError: Boolean,
    cipherShown: Boolean,
    letterPage: Boolean,
    onToggleCipher: () -> Unit,
    onKey: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onTogglePage: () -> Unit,
    onVerify: () -> Unit,
    onBackToLock: () -> Unit
) {
    val c = AppTheme.colors
    val accent = c.primary

    Box(modifier = Modifier.fillMaxSize()) {
        AppBackground(
            modifier = Modifier.fillMaxSize(),
            accent = accent,
            secondary = c.tertiary,
            base = c.background,
            surface = c.surface
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 54.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "朋友辅助解锁",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = c.onBackground
                )
            }
            Text(
                text = "输入朋友提供的密码即可解锁",
                fontSize = 12.sp,
                color = c.onSurfaceVariant
            )

            // 密文卡（默认隐藏，点击显示）
            Surface(
                onClick = onToggleCipher,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = accent.copy(alpha = 0.10f),
                contentColor = if (cipherShown) accent else c.onSurfaceVariant,
                border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
            ) {
                Text(
                    text = if (cipherShown) {
                        "密文：$cipher\n偏移量：$shift"
                    } else {
                        "密文已隐藏\n点击显示密文与偏移量"
                    },
                    fontSize = if (cipherShown) 17.sp else 13.sp,
                    fontWeight = if (cipherShown) FontWeight.Bold else FontWeight.Normal,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 26.sp,
                    textAlign = TextAlign.Center,
                    color = if (cipherShown) accent else c.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = c.surface,
                contentColor = c.onSurface,
                border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = 0.6f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = input.ifEmpty { "请输入密码" },
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (input.isEmpty()) c.outline else c.onSurface,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (feedback.isNotBlank()) {
                val feedbackColor = if (feedbackIsError) c.error else c.tertiary
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = feedbackColor.copy(alpha = 0.12f),
                    contentColor = feedbackColor
                ) {
                    Text(
                        text = feedback,
                        fontSize = 13.sp,
                        color = c.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    )
                }
            }

            Button(
                onClick = onVerify,
                enabled = input.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = c.onPrimary
                )
            ) {
                Text(
                    text = "验证密码",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.onPrimary
                )
            }

            val rows: List<List<String>> = if (letterPage) {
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    row.forEach { key ->
                        OverlayKeyButton(
                            label = key,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                            onClick = {
                                if (key == "⌫") onBackspace() else onKey(key)
                            }
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OverlayKeyButton(
                    label = if (letterPage) "123" else "ABC",
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    onClick = onTogglePage
                )
                OverlayKeyButton(
                    label = "清空",
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    onClick = onClear
                )
            }

            TextButton(
                onClick = onBackToLock,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "返回锁机界面",
                    fontSize = 13.sp,
                    color = c.onSurfaceVariant
                )
            }
        }
    }
}

/** 答题前的「自勉句」确认界面（悬浮窗）。 */
@Composable
fun OverlaySelfTalkContent(
    text: String,
    waitSeconds: Int,
    onConfirm: () -> Unit
) {
    val c = AppTheme.colors
    var left by remember { mutableIntStateOf(waitSeconds.coerceAtLeast(0)) }
    LaunchedEffect(waitSeconds) {
        while (left > 0) {
            delay(1000L)
            left--
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background.copy(alpha = 0.96f)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "先对自己说一句",
                    fontSize = 14.sp,
                    color = c.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = text,
                    fontSize = 18.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Medium,
                    color = c.onSurface,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(22.dp))
                Button(
                    onClick = onConfirm,
                    enabled = left <= 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.primary,
                        contentColor = c.onPrimary
                    )
                ) {
                    Text(
                        text = if (left > 0) "等 $left 秒" else "开始做题",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (left <= 0) c.onPrimary else c.onSurface.copy(alpha = 0.38f)
                    )
                }
            }
        }
    }
}
