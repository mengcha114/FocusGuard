package com.focusguard.app.ui.components

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.challenge.ChallengeGenerator
import com.focusguard.app.challenge.ChallengeQuestion
import com.focusguard.app.data.AttemptGuard
import com.focusguard.app.data.GuardStatsStore
import com.focusguard.app.data.LockState
import com.focusguard.app.data.Settings
import com.focusguard.app.enhance.AdminEnhancer
import com.focusguard.app.enhance.LockPolicies
import com.focusguard.app.enhance.UninstallGuard
import com.focusguard.app.ui.kit.AppTheme
import com.focusguard.app.ui.theme.dialogGlassColor
import com.focusguard.app.ui.theme.liquidPanel
import kotlinx.coroutines.delay

/**
 * 设置页最下方的低调卸载入口 + 4 个层层递进的挽留弹窗 + 5 道本地客观题。
 *
 * 流程：
 * - 锁机中：直接提示「锁机中不能卸载」；
 * - 守护中：提示先回主页停止守护（停止守护后卸载保护仍保留，系统入口会被顶回，
 *   必须从本入口走完流程）；
 * - 未守护：4 个挽留弹窗 → 5 道题全部答对 → 清理阻止卸载措施/解冻应用/通知守护端停止
 *   → 打开系统卸载窗口；中途取消则关闭弹窗，不做任何破坏。
 */
@Composable
fun UninstallSection() {
    val context = LocalContext.current
    var stage by remember { mutableIntStateOf(0) } // 0 无；1..4 挽留弹窗
    var showStopGuardHint by remember { mutableStateOf(false) }
    var showQuiz by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 低调的小按钮：字号小、颜色浅，但保持 48dp 可点高度与可读对比度
        TextButton(
            onClick = {
                val lock = LockState(context)
                if (lock.isLocked && lock.shouldBlockNow) {
                    Toast.makeText(context, "锁机中不能卸载", Toast.LENGTH_SHORT).show()
                } else if (Settings(context).guardEnabled) {
                    showStopGuardHint = true
                } else {
                    stage = 1
                }
            },
            modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            colors = ButtonDefaults.textButtonColors(
                contentColor = AppTheme.colors.onBackground.copy(alpha = 0.38f)
            )
        ) {
            Text("卸载专注卫士", fontSize = 12.sp)
        }
    }

    if (showStopGuardHint) {
        AlertDialog(
            onDismissRequest = { showStopGuardHint = false },
            title = { Text("先停止守护") },
            text = {
                Text(
                    "当前还在守护中。请先回到主页停止守护，再回来点击「卸载专注卫士」完成确认流程。",
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { showStopGuardHint = false }) { Text("知道了") }
            },
            modifier = Modifier.liquidPanel(RoundedCornerShape(20.dp), AppTheme.colors.surface),
            containerColor = dialogGlassColor(AppTheme.colors.surface),
            shape = RoundedCornerShape(20.dp)
        )
    }

    if (stage in 1..4) {
        val stats = remember(stage) { GuardStatsStore.snapshot(context) }
        RetentionDialog(
            stage = stage,
            sessions = stats.sessions,
            durationText = GuardStatsStore.formatDuration(stats.seconds),
            onNext = {
                if (stage >= 4) {
                    stage = 0
                    showQuiz = true
                } else {
                    stage += 1
                }
            },
            onCancel = { stage = 0 }
        )
    }

    if (showQuiz) {
        UninstallQuizDialog(
            onPassed = {
                showQuiz = false
                performUninstall(context)
            },
            onCancel = { showQuiz = false }
        )
    }
}

@Composable
private fun RetentionDialog(
    stage: Int,
    sessions: Int,
    durationText: String,
    onNext: () -> Unit,
    onCancel: () -> Unit,
) {
    val title: String
    val body: String
    val nextLabel: String
    when (stage) {
        1 -> {
            title = "真的要卸载吗？"
            body = "停止守护之后，专注卫士不会再提醒你，也不会再帮你挡住分心的应用。"
            nextLabel = "仍要卸载"
        }
        2 -> {
            title = "想想你最初选择下载专注卫士的目的"
            body = "是为了更专注地学习、工作或备考，还是只是再给手机多装一个 App？"
            nextLabel = "我想好了，继续"
        }
        3 -> {
            title = "专注卫士一共帮你守护了 $sessions 次"
            body = "陪伴了你 $durationText，真的要卸载吗？( ´•︵•` )"
            nextLabel = "仍要卸载"
        }
        else -> {
            title = "（最后一次挽留）是否确定卸载？"
            body = "点击「确定卸载」后还需要答对 5 道题，全部答对才会打开系统卸载窗口。"
            nextLabel = "确定卸载"
        }
    }
    AlertDialog(
        onDismissRequest = { onCancel() },
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = { Text(body, fontSize = 14.sp, lineHeight = 21.sp) },
        confirmButton = {
            Button(onClick = onNext, shape = RoundedCornerShape(12.dp)) { Text(nextLabel) }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消", color = AppTheme.colors.onSurfaceVariant)
            }
        },
        modifier = Modifier.liquidPanel(RoundedCornerShape(20.dp), AppTheme.colors.surface),
        containerColor = dialogGlassColor(AppTheme.colors.surface),
        shape = RoundedCornerShape(20.dp)
    )
}

@Composable
private fun UninstallQuizDialog(
    onPassed: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val generator = remember { ChallengeGenerator(context) }
    val guard = remember { AttemptGuard(context, "uninstall_quiz") }

    fun newQuestions(): List<ChallengeQuestion> = List(5) { generator.generate(2) }

    var questions by remember { mutableStateOf(newQuestions()) }
    var index by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    var answer by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf(false) }
    var cooldownSec by remember { mutableIntStateOf(guard.cooldownSeconds) }
    var passed by remember { mutableStateOf(false) }
    val cooling = cooldownSec > 0
    val question = questions.getOrNull(index)

    fun letter(index: Int): String = ('A'.code + index).toChar().toString()

    LaunchedEffect(cooling) {
        if (!cooling) return@LaunchedEffect
        while (true) {
            cooldownSec = guard.cooldownSeconds
            if (cooldownSec <= 0) break
            delay(1000L)
        }
        feedback = null
        feedbackError = false
        questions = newQuestions()
        index = 0
        selected = emptySet()
        answer = ""
    }

    fun submit(value: String) {
        if (passed || cooling || question == null) return
        if (generator.isAnswerCorrect(value, question.answer)) {
            guard.recordCorrect()
            if (index >= 4) {
                passed = true
                guard.resetSession()
                onPassed()
                return
            }
            index += 1
            selected = emptySet()
            answer = ""
            feedback = null
            feedbackError = false
        } else {
            guard.recordWrong()
            cooldownSec = guard.cooldownSeconds
            feedbackError = true
            feedback = buildString {
                append("答错了，5 道题需全部答对，已重新从第 1 题开始。")
                if (question.answer.isNotBlank()) append("上题答案：${question.answer}。")
                if (question.explanation.isNotBlank()) append("\n解析：${question.explanation}")
                append("\n再错 ${guard.wrongLeft} 次需冷却 1 分钟。")
            }
            selected = emptySet()
            answer = ""
            questions = newQuestions()
            index = 0
        }
    }

    AlertDialog(
        onDismissRequest = { if (!passed) onCancel() },
        title = { Text(if (cooling) "卸载确认 · 冷却中" else "卸载确认 · 第 ${index + 1}/5 题") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "既然你诚心诚意地要卸载，我们精心地为你准备了 5 道题，全部答对后就可以卸载。",
                    fontSize = 13.sp,
                    color = AppTheme.colors.onSurfaceVariant
                )
                if (cooling) {
                    Text(
                        "答错次数过多，冷却中 ${guard.cooldownText()}，结束后自动重新出题。",
                        fontSize = 13.sp,
                        color = AppTheme.colors.error
                    )
                } else if (question != null) {
                    Text(
                        question.question,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Medium,
                        color = AppTheme.colors.onSurface
                    )
                    if (question.options.isNotEmpty()) {
                        val multi = question.answer.length > 1
                        OptionList(
                            options = question.options,
                            selected = selected.sorted().joinToString("") { letter(it) },
                            multi = multi,
                            enabled = !cooling,
                            onSelect = { picked ->
                                val idx = (picked.firstOrNull() ?: return@OptionList) - 'A'
                                if (idx !in 0..7) return@OptionList
                                if (multi) {
                                    selected = if (idx in selected) selected - idx else selected + idx
                                } else {
                                    submit(picked)
                                }
                            }
                        )
                        if (multi) {
                            Button(
                                onClick = {
                                    submit(selected.sorted().joinToString("") { letter(it) })
                                },
                                enabled = !cooling && selected.isNotEmpty(),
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
                        lineHeight = 17.sp,
                        color = if (feedbackError) AppTheme.colors.error else AppTheme.colors.primary
                    )
                }
            }
        },
        confirmButton = {
            if (!cooling && question != null && question.options.isEmpty()) {
                Button(
                    onClick = { submit(answer) },
                    enabled = answer.isNotBlank(),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("提交答案") }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消", color = AppTheme.colors.onSurfaceVariant)
            }
        },
        modifier = Modifier.liquidPanel(RoundedCornerShape(20.dp), AppTheme.colors.surface),
        containerColor = dialogGlassColor(AppTheme.colors.surface),
        shape = RoundedCornerShape(20.dp)
    )
}

/** 5 题全部答对后的清理：停守护/通知守护端停止/撤卸载锁/解冻恢复应用/撤设备管理员 → 打开系统卸载窗口。 */
private fun performUninstall(context: Context) {
    val app = context.applicationContext
    Thread {
        runCatching {
            runCatching { Settings(app).guardEnabled = false }
            runCatching { Settings(app).serviceRunning = false }
            runCatching { com.focusguard.app.service.MonitorService.stopService(app) }
            runCatching { com.focusguard.app.service.LockGuardService.stop(app) }
            runCatching { com.focusguard.app.service.KeeperService.stop(app) }
            runCatching { com.focusguard.app.service.LockGuardAlarm.cancel(app) }
            runCatching { com.focusguard.app.util.SilentAudioKeepAlive.setActive(false) }
            runCatching { com.focusguard.app.util.GuardWakeLock.release() }
            runCatching { com.focusguard.app.util.GuardShellWatchdog.stop(app) }
            // 通知守护端停止（仅同签名可送达；未安装则忽略）
            runCatching {
                val i = Intent("com.focusguard.app.guardian.action.STOP").apply {
                    setComponent(
                        ComponentName(
                            "com.focusguard.app.guardian",
                            "com.focusguard.app.guardian.GuardianControlReceiver"
                        )
                    )
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                }
                app.sendBroadcast(i)
            }
            // 解除阻止卸载的措施
            runCatching { UninstallGuard.releaseForUninstall(app) }
            // 恢复被冻结/隐藏的应用、清理锁机残留限制
            runCatching { LockPolicies.forceUnfreezeAllSuspended(app) }
            runCatching { LockPolicies.onLockEnd(app) }
            runCatching { AdminEnhancer.deactivate(app) }
        }
        Handler(Looper.getMainLooper()).post {
            runCatching {
                app.startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                Toast.makeText(
                    app, "无法打开系统卸载窗口，请到系统设置 → 应用里卸载", Toast.LENGTH_LONG
                ).show()
            }
        }
    }.start()
}
