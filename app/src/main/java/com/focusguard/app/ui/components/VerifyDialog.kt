package com.focusguard.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.AttemptGuard
import com.focusguard.app.challenge.ChallengeGenerator
import com.focusguard.app.challenge.ChallengeQuestion
import com.focusguard.app.ui.theme.dialogGlassColor
import com.focusguard.app.ui.theme.liquidPanel
import kotlinx.coroutines.delay

/**
 * 答题验证弹窗（设置放宽 / 停止守护 / 应用管控共用）。
 *
 * 规则由 [AttemptGuard]（SCOPE_VERIFY）统一：答错立即换题、连续错 5 次冷却 1 分钟、
 * 换一题最多 5 次。选择题显示 A/B/C/D 按钮，填空题显示输入框。
 * 内容区可滚动（长题干、横屏都能完整显示），按钮始终可见。
 */
@Composable
fun VerifyDialog(
    title: String,
    description: String,
    confirmText: String,
    onPassed: () -> Unit,
    onCancel: () -> Unit,
    /** true=出难题（题库）；false=三位数加法（设置/管控等轻量操作） */
    hard: Boolean = false
) {
    val context = LocalContext.current
    val generator = remember { ChallengeGenerator(context) }
    val guard = remember { AttemptGuard(context, AttemptGuard.SCOPE_VERIFY) }

    fun makeQuestion(excludeTopic: String? = null): ChallengeQuestion =
        if (hard) {
            // 尊重「设置 → 答题年级 → 答题难度」（0=默认时用 2）
            val globalDiff = runCatching {
                com.focusguard.app.data.Settings(context).challengeDifficulty
            }.getOrDefault(0).let { if (it in 1..3) it else 2 }
            generator.generate(globalDiff, excludeTopic = excludeTopic)
        } else {
            com.focusguard.app.challenge.SimpleArithmetic.next()
        }

    // 退出重进还是同一题（原来只存在 remember 里，关掉就换题）
    var question by remember {
        mutableStateOf(
            com.focusguard.app.data.VerifyQuestionStore.load(context, hard) ?: makeQuestion()
        )
    }
    // 题目变化时落盘（首次生成 / 换题 / 冷却后换题都会走到）
    LaunchedEffect(question) {
        com.focusguard.app.data.VerifyQuestionStore.save(context, hard, question)
    }
    var answer by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }
    var cooldownSec by remember { mutableIntStateOf(guard.cooldownSeconds) }
    var wrongLeft by remember { mutableIntStateOf(guard.wrongLeft) }
    var refreshLeft by remember { mutableIntStateOf(guard.refreshLeft) }
    // 作答时限：与答题页/悬浮窗一致（超时算答错）。此前验证弹窗没有计时，可以无限期停留查答案。
    var secondsLeft by remember { mutableIntStateOf(question.timeLimitSec) }
    var showScratchpad by remember { mutableStateOf(false) }
    val scratchpadState = rememberScratchpadState()
    val cooling = cooldownSec > 0

    fun nextQuestion(excludeTopic: String? = question.kind) {
        question = makeQuestion(excludeTopic)
        answer = ""
    }

    // 冷却倒计时：结束后换一道新题
    LaunchedEffect(cooling) {
        if (!cooling) return@LaunchedEffect
        while (true) {
            cooldownSec = guard.cooldownSeconds
            if (cooldownSec <= 0) break
            delay(1000)
        }
        wrongLeft = guard.wrongLeft
        feedback = null
        nextQuestion()
    }

    /** 答错 / 超时统一处理：计数、提示、立即换题。 */
    fun recordWrongAndNext(timeout: Boolean = false) {
        val enteredCooldown = guard.recordWrong()
        wrongLeft = guard.wrongLeft
        feedbackIsError = true
        feedback = when {
            timeout && enteredCooldown ->
                "超时且连续答错 ${AttemptGuard.MAX_WRONG} 次，需等待 1 分钟。正确答案：${question.answer}"
            timeout ->
                "超时，算作答错，已换一题（再错 $wrongLeft 次需等待 1 分钟）。正确答案：${question.answer}"
            enteredCooldown ->
                "连续答错 ${AttemptGuard.MAX_WRONG} 次，需等待 1 分钟。正确答案：${question.answer}"
            else ->
                "回答错误，已换一题（再错 $wrongLeft 次需等待 1 分钟）。上题答案：${question.answer}"
        }
        // 补上解析（之前只有正确答案，没有解析）
        if (question.explanation.isNotBlank()) {
            feedback = (feedback ?: "") + "\n解析：" + question.explanation
        }
        cooldownSec = guard.cooldownSeconds
        // 答错立即换题，杜绝同一道题反复试到蒙对
        nextQuestion()
    }

    // 防重入：答对后回调里可能触发重组，同一帧内再点一次会重复执行放宽动作
    var passed by remember { mutableStateOf(false) }

    fun submit(value: String) {
        if (passed || cooling || value.isBlank()) return
        if (generator.isAnswerCorrect(value, question.answer)) {
            passed = true
            guard.recordCorrect()
            guard.resetSession()
            com.focusguard.app.data.VerifyQuestionStore.clear(context, hard)
            onPassed()
            return
        }
        recordWrongAndNext()
    }

    // 作答时限：超时按答错处理
    LaunchedEffect(question, cooling) {
        if (cooling) return@LaunchedEffect
        secondsLeft = question.timeLimitSec
        while (secondsLeft > 0) {
            delay(1000L)
            secondsLeft--
        }
        if (!passed) recordWrongAndNext(timeout = true)
    }

    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.55f).dp

    AlertDialog(
        onDismissRequest = { /* 必须明确选择：验证或取消 */ },
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { showScratchpad = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("草稿纸", fontSize = 12.sp)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = maxHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(description, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = if (cooling) "冷却中 ${guard.cooldownText()} · 冷却结束后自动出新题"
                    else "可错 $wrongLeft 次 · 可换题 $refreshLeft 次 · 剩余 ${secondsLeft}s",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (cooling) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                if (!cooling) {
                    Text(
                        text = question.question,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (question.options.isNotEmpty()) {
                        // 选择题：列出选项文字（此前只显示 A/B/C/D 字母键，题干又不含选项 ⇒ 只能盲猜）
                        val multi = question.answer.length > 1
                        OptionList(
                            options = question.options,
                            selected = answer,
                            multi = multi,
                            enabled = !cooling,
                            onSelect = { letter ->
                                if (cooling) return@OptionList
                                if (multi) {
                                    answer = if (letter in answer) answer.replace(letter, "")
                                    else (answer + letter).toCharArray().sorted().joinToString("")
                                } else {
                                    answer = letter
                                    submit(letter)
                                }
                            }
                        )
                        if (multi) {
                            Button(
                                onClick = { submit(answer) },
                                enabled = !cooling && answer.isNotEmpty(),
                                shape = RoundedCornerShape(12.dp)
                            ) { Text("提交答案") }
                        }
                    } else {
                        OutlinedTextField(
                            value = answer,
                            onValueChange = { answer = it.take(24) },
                            label = { Text("你的答案") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                }
                feedback?.let {
                    Text(
                        it,
                        fontSize = 12.sp,
                        color = if (feedbackIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        if (guard.tryRefresh()) {
                            refreshLeft = guard.refreshLeft
                            feedback = null
                            nextQuestion()
                        }
                    },
                    enabled = !cooling && refreshLeft > 0
                ) { Text("换一题") }
                if (question.options.isEmpty()) {
                    Button(
                        onClick = { submit(answer) },
                        enabled = !cooling && answer.isNotBlank(),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(confirmText) }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        modifier = Modifier.liquidPanel(
            RoundedCornerShape(20.dp),
            MaterialTheme.colorScheme.surface
        ),
        containerColor = dialogGlassColor(MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp)
    )

    if (showScratchpad) {
        Dialog(
            onDismissRequest = { showScratchpad = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            ScratchpadOverlay(
                visible = true,
                state = scratchpadState,
                questionText = if (cooling) null else question.question,
                onClose = { showScratchpad = false }
            )
        }
    }
}
