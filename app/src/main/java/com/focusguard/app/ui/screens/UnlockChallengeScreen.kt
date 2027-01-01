package com.focusguard.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.clickable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.BackHandler
import com.focusguard.app.ui.kit.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.challenge.ChallengeGenerator
import kotlinx.coroutines.launch

/**
 * 解锁挑战答题界面（纯本地题库，零网络依赖）。
 *
 * 关键设计：
 * 1. 题目全部由 [ChallengeGenerator] 本地即时生成，进入界面立刻可答，
 *    不再有"AI 正在出题中…"的等待与失败风险。
 * 2. 难度随目标题数自动提升：单题解锁用中等难度，
 *    连对 5 题模式用困难难度，避免"5 道简单题"形同虚设。
 * 3. 判分走归一化比对，容忍千分位、全角标点、单位后缀。
 */
@Composable
fun UnlockChallengeScreen(
    onUnlocked: () -> Unit,
    requiredCorrect: Int = 2
) {
    val context = LocalContext.current
    val generator = remember { ChallengeGenerator(context) }
    val scope = rememberCoroutineScope()
    // 答题页为沉浸深色界面，跟随主题但浅色回退深色·墨（见 DESIGN.md §3.2）
    val palette = remember(context, AppUiState.kit) {
        com.focusguard.app.ui.theme.FocusColors.paletteForLockScreen(
            com.focusguard.app.data.Settings(context).themeMode,
            context
        )
    }

    val targetCorrectCount = remember { requiredCorrect.coerceAtLeast(1) }
    // 题数越多，单题难度越高：1 题=中等，>=3 题=困难
    // 难度：手动设置为准（可调低）；未设置时按解锁强度自动（连对 5 题 = 3，其余 = 2）
    val difficulty = remember {
        val manual = runCatching {
            com.focusguard.app.data.Settings(context).challengeDifficulty
        }.getOrDefault(0)
        if (manual in 1..3) manual else if (targetCorrectCount >= 3) 3 else 2
    }

    // 换题计数持久化在 LockState：退出答题页重进不重置（锁机结束才归零）
    val lockState = remember { com.focusguard.app.data.LockState(context) }

    // 当前题目与「已答对几题」持久化在 LockState：退出答题页（甚至进程被杀）后重进，
    // 仍是同一道题、进度继续累计（用户反馈：退出重进会换题、连对进度会丢）
    // 记录是不是从存档恢复来的：恢复的题已经校验过一次，
    // 退出重进不该再跑一遍 AI 筛选（用户反馈：退出再进会重新筛选）
    val restoredQuestion = remember { lockState.restoreChallengeQuestion() }
    var currentQuestion by remember {
        mutableStateOf(
            restoredQuestion ?: generator.generate(difficulty).also {
                lockState.saveChallengeQuestion(it)
            }
        )
    }
    var userAnswer by remember { mutableStateOf(lockState.challengeInput) }
    var currentCorrectCount by remember { mutableIntStateOf(lockState.challengeCorrectCount) }
    var refreshCount by remember { mutableIntStateOf(lockState.challengeRefreshCount) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    /** AI 生成的解析：独立保存，不被错误提醒/换题清掉，用户可以慢慢看。 */
    var aiExplanation by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var showScratchpad by remember { mutableStateOf(false) }
    val scratchpadState = com.focusguard.app.ui.components.rememberScratchpadState()
    // 通用版没有学段概念，显示模式名而不是兜底的学段
    val gradeLabel = remember {
        if (com.focusguard.app.challenge.ChallengeMode.needsGrade())
            com.focusguard.app.data.GradeStore(context).effective.label
        else "通用题库"
    }
    // 作答时限：每题独立计时，超时算错并换题
    var secondsLeft by remember { mutableIntStateOf(currentQuestion.timeLimitSec) }
    // 答错冷却：免费次数用完后每次答错需等待 5 分钟（单调时钟，退出重进不重置）
    var cooldownSec by remember { mutableIntStateOf(((lockState.cooldownRemainingMs + 999) / 1000).toInt()) }
    var freeWrongLeft by remember { mutableIntStateOf(lockState.freeWrongLeft) }
    val cooling = cooldownSec > 0

    // ── 自勉句（答题前）与倒计时确认 ─────────────────────
    var selfTalk by remember {
        mutableStateOf(
            runCatching {
                val s = com.focusguard.app.data.Settings(context)
                // 每轮锁机只出现一次：退出重进不再反复弹（之前只放在 remember 里，关掉就重置）
                if (s.selfTalkEnabled && !lockState.selfTalkShown) {
                    com.focusguard.app.data.SelfTalkStore(context).random()?.also {
                        lockState.selfTalkShown = true
                    }
                } else null
            }.getOrNull()
        )
    }
    var selfTalkLeft by remember { mutableIntStateOf(selfTalk?.waitSeconds ?: 0) }
    LaunchedEffect(selfTalk) {
        var left = selfTalk?.waitSeconds ?: 0
        selfTalkLeft = left
        while (left > 0) {
            kotlinx.coroutines.delay(1000L)
            left--
            selfTalkLeft = left
        }
    }
    if (selfTalk != null) {
        com.focusguard.app.ui.kit.AlertDialog(
            onDismissRequest = { },
            title = { Text("先对自己说一句", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(selfTalk!!.text, fontSize = 15.sp)
            },
            confirmButton = {
                TextButton(
                    onClick = { selfTalk = null },
                    enabled = selfTalkLeft <= 0
                ) {
                    Text(
                        if (selfTalkLeft > 0) "等 $selfTalkLeft 秒" else "开始做题",
                        fontSize = 14.sp
                    )
                }
            }
        )
    }
    // 输入内容随改随存：退出重进时用户已选的选项/输入不丢
    LaunchedEffect(userAnswer) { lockState.challengeInput = userAnswer }
    // 出题后用已配置的 AI 校验难度/学段：不通过就重筛（最多 3 次），之后一律放行（不卡答题）
    var validating by remember { mutableStateOf(true) }
    LaunchedEffect(currentQuestion) {
        // 存档恢复的题直接放行，不再重新筛选
        if (restoredQuestion != null && currentQuestion == restoredQuestion) {
            secondsLeft = currentQuestion.timeLimitSec
            validating = false
            return@LaunchedEffect
        }
        validating = true
        var q = currentQuestion
        var tries = 0
        while (tries < 3 && !com.focusguard.app.data.AiQuestionCheck.check(context, q.question, q.options)) {
            tries++
            q = generator.generate(difficulty)
        }
        if (q !== currentQuestion) {
            currentQuestion = q
            lockState.saveChallengeQuestion(q)
            lockState.challengeInput = ""
            userAnswer = ""
        }
        secondsLeft = currentQuestion.timeLimitSec
        validating = false
    }

    fun nextQuestion() {
        // 换题就翻篇：清掉上一题的草稿，避免串题
        com.focusguard.app.ui.components.ScratchpadHolder.state?.let {
            com.focusguard.app.ui.components.clearScratchpad(it)
        }
        userAnswer = ""
        feedbackMessage = null
        currentQuestion = generator.generate(difficulty)
        secondsLeft = currentQuestion.timeLimitSec
        lockState.saveChallengeQuestion(currentQuestion)
        lockState.challengeInput = ""
    }

    /** 答错 / 超时统一处理：计数，次数用完则进入冷却。 */
    fun onWrong(msg: String) {
        generator.easeDifficulty = true
        // 记错题（三位数加法验证题不在此处，不会进来）
        runCatching {
            com.focusguard.app.data.MistakeStore(context).add(
                com.focusguard.app.data.MistakeRecord(
                    question = currentQuestion.question,
                    options = currentQuestion.options,
                    answer = currentQuestion.answer,
                    myAnswer = userAnswer,
                    explanation = currentQuestion.explanation.ifBlank { aiExplanation.orEmpty() },
                    subject = currentQuestion.subject,
                    kind = currentQuestion.kind
                )
            )
        }
        val enteredCooldown = lockState.recordWrongAnswer()
        freeWrongLeft = lockState.freeWrongLeft
        feedbackMessage = msg
        isError = true
        switching = true
        scope.launch {
            kotlinx.coroutines.delay(2800L)
            if (enteredCooldown) {
                cooldownSec = ((lockState.cooldownRemainingMs + 999) / 1000).toInt()
            } else {
                nextQuestion()
            }
            switching = false
        }
    }

    // 冷却倒计时：结束后换一道新题
    LaunchedEffect(cooldownSec > 0) {
        if (cooldownSec <= 0) return@LaunchedEffect
        while (true) {
            cooldownSec = ((lockState.cooldownRemainingMs + 999) / 1000).toInt()
            if (cooldownSec <= 0) break
            feedbackMessage = "连续答错（${com.focusguard.app.data.LockState.FREE_WRONG_ANSWERS} 次），请等待 %d:%02d 后继续答题"
                .format(cooldownSec / 60, cooldownSec % 60)
            isError = true
            kotlinx.coroutines.delay(1000L)
        }
        nextQuestion()
    }

    LaunchedEffect(currentQuestion, cooling, validating) {
        // 正在用 AI 筛选题目时不计时（否则会"筛选即超时"）
        if (cooling || validating) return@LaunchedEffect
        secondsLeft = currentQuestion.timeLimitSec
        while (secondsLeft > 0) {
            kotlinx.coroutines.delay(1000L)
            if (!switching) secondsLeft--
        }
        if (!switching) onWrong("超时，算作答错。正确答案：${currentQuestion.answer}")
    }

    fun submit() {
        if (switching || cooling || lockState.isInCooldown) return
        aiExplanation = null          // 上一题的解析清掉，避免和本次混淆
        val question = currentQuestion
        val correct = generator.isAnswerCorrect(userAnswer, question.answer)
        if (correct) {
            lockState.recordCorrectAnswer()
            generator.easeDifficulty = false
            freeWrongLeft = lockState.freeWrongLeft
            currentCorrectCount += 1
            lockState.challengeCorrectCount = currentCorrectCount
            if (currentCorrectCount >= targetCorrectCount) {
                onUnlocked()
            } else {
                feedbackMessage = "回答正确！还需 ${targetCorrectCount - currentCorrectCount} 题"
                isError = false
                switching = true
                scope.launch {
                    kotlinx.coroutines.delay(900L)
                    nextQuestion()
                    switching = false
                }
            }
        } else {
            val head = "回答错误。正确答案：${question.answer}"
            onWrong(
                head + if (question.explanation.isNotBlank())
                    "\n解析：${question.explanation}" else ""
            )
            if (question.explanation.isBlank()) {
                // 无解析（如 CMMLU）：AI 生成后放进**独立区块**。
                // 注意：这里不能再用 onWrong 回填——那样会多记一次答错，而且换题时消息会被清掉，
                // 用户根本来不及看解析（用户实测反馈）。
                aiExplanation = "正在用 AI 生成解析…"
                val askQ = question
                scope.launch {
                    val ai = com.focusguard.app.data.AiExplanation.get(
                        context, askQ.question, askQ.options, askQ.answer, askQ.subject
                    )
                    aiExplanation = if (ai != null) "解析（AI 生成）：$ai" else "（本题暂无解析）"
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ── 标题与进度 ────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Psychology,
                        contentDescription = null,
                        tint = palette.accent
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "解锁挑战",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.accent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.55f)),
                        modifier = Modifier.clickable { showScratchpad = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "草稿纸",
                                tint = palette.accent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                "草稿纸",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent
                            )
                        }
                    }
                    Text(
                        "进度 $currentCorrectCount / $targetCorrectCount",
                        color = palette.success,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }

            LinearProgressIndicator(
                progress = { currentCorrectCount.toFloat() / targetCorrectCount },
                modifier = Modifier.fillMaxWidth(),
                color = palette.success,
                trackColor = palette.line.copy(alpha = 0.5f)
            )

            Text(
                text = "答对 $targetCorrectCount 题即可解锁。答错会给出答案与解析并自动换题，进度不清零。",
                fontSize = 12.sp,
                color = palette.haze
            )

            // ── 题目卡片 ──────────────────────────────
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp), border = BorderStroke(1.dp, palette.line.copy(alpha = 0.6f)), colors = CardDefaults.cardColors(containerColor = palette.card)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "题目",
                            fontSize = 13.sp,
                            color = palette.accent,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (cooling) "冷却 %d:%02d".format(cooldownSec / 60, cooldownSec % 60)
                                else "$gradeLabel · ${secondsLeft}s · 可错 $freeWrongLeft",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (secondsLeft <= 15) palette.error else palette.haze
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (validating) "正在筛选题目…" else currentQuestion.question,
                        fontSize = 18.sp,
                        color = if (validating) palette.faint else palette.text,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 26.sp
                    )
                }
            }

            // ── AI 解析（仅当本题没有解析时才出现；不随换题消失） ──
            aiExplanation?.let { text ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = palette.surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, palette.line)
                ) {
                    Text(
                        text = text,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = palette.text,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // ── 答案显示区（自绘键盘） ──────────────────
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = palette.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, palette.line)
            ) {
                Box(
                    modifier = Modifier.padding(14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = userAnswer.ifEmpty {
                            if (currentQuestion.options.isNotEmpty()) "请选择下方选项" else "请点击下方键盘输入答案"
                        },
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (userAnswer.isEmpty()) palette.faint else palette.text
                    )
                }
            }

            // ── 自绘键盘 ──────────────────────────────
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 选择题：把选项文字完整列出来（整行可点）。此前只画 A/B/C/D 字母键，
                // 而题库题干不含选项，等于让用户盲猜。
                if (currentQuestion.options.isNotEmpty()) {
                    val multi = currentQuestion.answer.uppercase().toSet().count { it in 'A'..'H' } >= 2
                    com.focusguard.app.ui.components.OptionList(
                        options = currentQuestion.options,
                        selected = userAnswer,
                        multi = multi,
                        enabled = !switching && !cooling,
                        containerColor = palette.card,
                        contentColor = palette.text,
                        selectedColor = palette.accent,
                        selectedContentColor = palette.bg
                    ) { letter ->
                        if (!switching && !cooling) {
                            if (multi) {
                                userAnswer = if (letter in userAnswer) userAnswer.replace(letter, "")
                                else (userAnswer + letter).toCharArray().sorted().joinToString("")
                            } else {
                                userAnswer = letter
                                submit()
                            }
                        }
                    }
                    if (multi) {
                        Button(
                            onClick = { if (!switching && !cooling) submit() },
                            enabled = !switching && !cooling && userAnswer.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent, contentColor = palette.bg
                            )
                        ) { Text("提交答案", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                val numRows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("-", "0", ".")
                )
                numRows.forEach { rowKeys ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowKeys.forEach { key ->
                            Button(
                                onClick = {
                                    if (!switching && !cooling && userAnswer.length < 24) {
                                        userAnswer += key
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.surface,
                                    contentColor = palette.text
                                )
                            ) {
                                Text(key, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // 功能行：清空、退格
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            if (!switching) userAnswer = ""
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.surface,
                            contentColor = palette.text
                        )
                    ) {
                        Text("清空", fontSize = 14.sp)
                    }
                    Button(
                        onClick = {
                            if (!switching && userAnswer.isNotEmpty()) {
                                userAnswer = userAnswer.dropLast(1)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.surface,
                            contentColor = palette.text
                        )
                    ) {
                        Text("⌫", fontSize = 18.sp)
                    }
                }
            }

            // ── 反馈 ──────────────────────────────────
            feedbackMessage?.let { msg ->
                Surface(
                    color = (if (isError) palette.error else palette.success).copy(alpha = 0.18f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            if (isError) Icons.Default.Close else Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = if (isError) palette.error else palette.success,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            msg,
                            color = palette.text,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    }
                }
            }

            // ── 操作按钮 ──────────────────────────────
            Button(
                onClick = { submit() },
                enabled = userAnswer.isNotBlank() && !switching && !cooling,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.bg,
                    disabledContainerColor = palette.surface,
                    disabledContentColor = palette.faint
                )
            ) {
                Text(if (switching) "准备下一题…" else "提交答案", fontSize = 17.sp)
            }

            OutlinedButton(
                onClick = {
                    if (refreshCount < 5) {
                        refreshCount++
                        // 持久化：退出答题页重进不重置
                        lockState.recordChallengeRefresh()
                        nextQuestion()
                    }
                },
                enabled = !switching && !cooling && refreshCount < 5,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (refreshCount >= 5) "已达换题上限(5/5)" else "换一题 (${refreshCount}/5)",
                    color = if (refreshCount >= 5) palette.faint else palette.haze,
                    fontSize = 14.sp
                )
            }

            Spacer(Modifier.height(24.dp))
        }

        // 草稿纸打开时拦截返回键：先收起草稿纸，不会直接退回锁机页丢失进度
        BackHandler(enabled = showScratchpad) {
            showScratchpad = false
        }

        com.focusguard.app.ui.components.ScratchpadOverlay(
            visible = showScratchpad,
            state = scratchpadState,
            questionText = if (validating) null else currentQuestion.question,
            onClose = { showScratchpad = false },
            palette = palette
        )
    }
}
