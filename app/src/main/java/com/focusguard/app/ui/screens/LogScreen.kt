package com.focusguard.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Inbox
import com.focusguard.app.ui.kit.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.DetectionLog
import com.focusguard.app.data.LogStore
import com.focusguard.app.ui.theme.glassSurface

/**
 * 检测日志界面。
 *
 * 修复要点：日志正文此前被折行截断（仅显示两行）。
 * 现在默认显示 3 行摘要，点击任意条目**完整展开**，
 * 展开态下正文不限行数、可长按复制，并额外显示
 * 来源、应用名、置信度等完整字段。
 */
@Composable
fun LogScreen(embedded: Boolean = false) {
    val context = LocalContext.current
    val logStore = remember { LogStore(context) }
    val settings = remember { com.focusguard.app.data.Settings(context) }
    var logs by remember { mutableStateOf(logStore.getAllLogs()) }
    var showDiagnostics by remember { mutableStateOf(false) }
    // 隐藏耗时明细（耗时 / 取图 / AI 分段用时），用户可选，持久保存
    var hideCostDetail by remember { mutableStateOf(settings.logHideCostDetail) }
    // 刷新计数：点「刷新」后重新读日志 + 崩溃记录（此前进页面后只能退出去再进来才更新）
    var refreshTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(refreshTick) {
        logs = logStore.getAllLogs()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                if (!embedded) {
                    Text(
                        text = "检测日志 · v" + com.focusguard.app.BuildConfig.VERSION_NAME,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = AppTheme.colors.onBackground
                    )
                }
                Text(
                    text = "共 ${logs.size} 条 · 点击条目展开完整信息",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.4f)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { refreshTick++ }) {
                    Text(
                        "刷新",
                        color = AppTheme.colors.primary,
                        fontSize = 13.sp
                    )
                }
                TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
                    Text(
                        if (showDiagnostics) "隐藏诊断" else "AI 诊断",
                        color = AppTheme.colors.primary,
                        fontSize = 13.sp
                    )
                }
                TextButton(
                    onClick = {
                        logStore.clearLogs()
                        logs = emptyList()
                    }
                ) {
                    Text("清空", color = AppTheme.colors.error, fontSize = 13.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ── 展示选项：隐藏耗时/取图/AI 分段用时 ──
        if (LocalAppUiKit.current == AppUiKit.FOCUS) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = hideCostDetail,
                    onClick = {
                        hideCostDetail = !hideCostDetail
                        settings.logHideCostDetail = hideCostDetail
                    },
                    label = { Text("隐藏耗时明细", fontSize = 12.sp) }
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "耗时 / 取图 / AI 分段用时",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.4f)
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("隐藏耗时明细", fontSize = 14.sp, color = AppTheme.colors.onBackground)
                    Text(
                        text = "耗时 / 取图 / AI 分段用时",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
                    )
                }
                Switch(
                    checked = hideCostDetail,
                    onCheckedChange = {
                        hideCostDetail = it
                        settings.logHideCostDetail = it
                    }
                )
            }
        }

        // 诊断文本只算一次并限长：内容过大（带图片 base64）会让渲染直接崩
        val diagText = remember(showDiagnostics) {
            runCatching { com.focusguard.app.ai.AiClient.exportDiagnostics() }
                .getOrElse { "诊断信息读取失败：${it.message}" }
                .take(8000)
        }

        // ── AI 调用诊断（原始请求/响应，排查问题用） ──
        AnimatedVisibility(
            visible = showDiagnostics,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .glassSurface(
                        shape = RoundedCornerShape(12.dp),
                        tint = AppTheme.colors.surfaceVariant,
                        surfaceAlpha = 0.30f
                    ),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                border = if (com.focusguard.app.ui.theme.isGlassActive()) null else BorderStroke(
                    1.dp,
                    AppTheme.colors.outline.copy(alpha = 0.6f)
                ),
                colors = CardDefaults.cardColors(
                    containerColor = if (com.focusguard.app.ui.theme.isGlassActive()) Color.Transparent
                    else com.focusguard.app.ui.theme.cardContainer()
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "AI 调用诊断（最近 40 次）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AppTheme.colors.primary
                        )
                        IconButton(
                            onClick = {
                                copyToClipboard(
                                    context,
                                    diagText
                                )
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "复制",
                                tint = AppTheme.colors.primary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = diagText,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AppTheme.colors.onBackground.copy(alpha = 0.75f),
                            lineHeight = 15.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // ── 崩溃日志（闪退排查用，有记录才显示；默认折叠，点标题展开） ──
        val crashLog = remember(refreshTick) { com.focusguard.app.FocusGuardApp.readCrashLog(context) }
        var crashExpanded by remember { mutableStateOf(false) }
        if (crashLog.isNotBlank()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp), border = BorderStroke(1.dp, AppTheme.colors.outline.copy(alpha = 0.6f)), colors = CardDefaults.cardColors(
                    containerColor = AppTheme.colors.error.copy(alpha = 0.12f)
                )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { crashExpanded = !crashExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (crashExpanded) Icons.Default.ExpandLess
                                else Icons.Default.ExpandMore,
                                contentDescription = if (crashExpanded) "收起" else "展开",
                                tint = AppTheme.colors.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "崩溃日志（最近 ${
                                    crashLog.split("===== ").size - 1
                                } 次闪退）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AppTheme.colors.error
                            )
                        }
                        IconButton(
                            onClick = { copyToClipboard(context, crashLog.take(50_000)) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "复制",
                                tint = AppTheme.colors.error,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    // 折叠时只显示第一行摘要，避免一大段堆栈占满屏幕
                    if (!crashExpanded) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = crashLog.lineSequence()
                                .firstOrNull { it.isNotBlank() }
                                ?.take(60)
                                .orEmpty() + " ……（点击标题展开）",
                            fontSize = 10.sp,
                            color = AppTheme.colors.onBackground.copy(alpha = 0.6f)
                        )
                    }
                    AnimatedVisibility(visible = crashExpanded) {
                        Column {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = crashLog.take(20_000),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = AppTheme.colors.onBackground.copy(alpha = 0.8f),
                                lineHeight = 15.sp,
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // 只影响展示：耗时明细由 AI 判定时追加在原因末尾，可按需隐藏
        val displayLogs = if (hideCostDetail) {
            logs.map { it.copy(reason = stripCostDetail(it.reason)) }
        } else logs

        if (logs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.Inbox,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = AppTheme.colors.onBackground.copy(alpha = 0.3f)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "暂无检测记录",
                        color = AppTheme.colors.onBackground.copy(alpha = 0.5f),
                        fontSize = 16.sp
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    bottom = 12.dp + com.focusguard.app.ui.theme.LocalLiquidBottomBarPadding.current
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // key 里带上序号：日志是同毫秒批量写入的，只用 timestamp 会重复，
                // LazyColumn 遇到重复 key 会抛「Key was already used」直接崩溃
                itemsIndexed(displayLogs, key = { i, log -> "${log.timestamp}#$i" }) { _, log ->
                    LogEntryItem(log = log, context = context)
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun LogEntryItem(log: DetectionLog, context: Context) {
    var expanded by remember { mutableStateOf(false) }

    val color = when (log.classification) {
        "STUDY_WORK" -> AppTheme.colors.tertiary
        "ENTERTAINMENT" -> AppTheme.colors.error
        else -> AppTheme.colors.onSurfaceVariant
    }
    val label = when (log.classification) {
        "STUDY_WORK" -> "学习/工作"
        "ENTERTAINMENT" -> "娱乐"
        else -> "中性"
    }
    val actionLabel = when (log.action) {
        "LOCK" -> "锁机"
        "EXIT" -> "退出"
        "WARN" -> "警告"
        "APP_BLOCK" -> "应用封锁"
        else -> "无"
    }
    val actionColor = when (log.action) {
        "LOCK" -> AppTheme.colors.error
        "EXIT" -> AppTheme.colors.tertiary
        "WARN" -> AppTheme.colors.primary
        "APP_BLOCK" -> AppTheme.colors.error
        else -> AppTheme.colors.onSurfaceVariant
    }
    val sourceLabel = when (log.source) {
        "WHITELIST" -> "白名单"
        "APP_CATEGORY" -> "应用分类"
        "SCREEN_TEXT" -> "屏幕文字"
        "SCREEN_UNCHANGED" -> "画面未变"
        "CACHE_HIT" -> "缓存命中"
        "BLANK_SCREEN" -> "空白画面"
        "BUDGET_EXCEEDED" -> "配额用尽"
        "AI_VISION" -> "AI 视觉"
        "PRIVACY_SKIP" -> "隐私保护"
        "ERROR" -> "错误"
        else -> log.source
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .glassSurface(
                shape = RoundedCornerShape(12.dp),
                tint = AppTheme.colors.surfaceVariant,
                surfaceAlpha = 0.30f
            ),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = if (com.focusguard.app.ui.theme.isGlassActive()) null else BorderStroke(
            1.dp,
            AppTheme.colors.outline.copy(alpha = 0.6f)
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (com.focusguard.app.ui.theme.isGlassActive()) Color.Transparent
            else com.focusguard.app.ui.theme.cardContainer()
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            // ── 头部：时间 + 分类 + 置信度 ──────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = log.getTimeFormatted(),
                        fontSize = 12.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.55f)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = log.getDateFormatted(),
                        fontSize = 11.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.3f)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = color
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${(log.confidence * 100).toInt()}%",
                        fontSize = 11.sp,
                        color = color.copy(alpha = 0.7f)
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess
                        else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = AppTheme.colors.onBackground.copy(alpha = 0.35f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // ── 正文：折叠 3 行 / 展开完整 ──────────────
            Text(
                text = log.reason.ifBlank { "（无说明）" },
                fontSize = 13.sp,
                color = AppTheme.colors.onBackground,
                lineHeight = 19.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 3
            )

            // ── 展开区：完整字段 ──────────────────────
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
                    Spacer(Modifier.height(10.dp))

                    // 崩溃堆栈很长，列表里看全了也没法选中复制，给一个复制按钮
                    TextButton(
                        onClick = {
                            runCatching {
                                val cm = context.getSystemService(
                                    android.content.ClipboardManager::class.java
                                )
                                cm.setPrimaryClip(
                                    android.content.ClipData.newPlainText(
                                        "focusguard_log",
                                        buildString {
                                            append("时间：").append(log.getTimeFormatted()).append('\n')
                                            append("判定：").append(label).append('\n')
                                            append("置信度：").append((log.confidence * 100).toInt()).append("%\n")
                                            append("来源：").append(log.source).append('\n')
                                            append("动作：").append(log.action).append('\n')
                                            append("应用：").append(log.appLabel).append('\n')
                                            append("原因：\n").append(log.reason)
                                        }
                                    )
                                )
                                android.widget.Toast.makeText(
                                    context, "已复制到剪贴板", android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                    ) { Text("复制完整内容", fontSize = 12.sp) }

                    DetailRow("判定来源", sourceLabel)
                    if (log.appLabel.isNotBlank()) {
                        DetailRow("应用", log.appLabel)
                    }
                    DetailRow("执法动作", actionLabel, actionColor)
                    DetailRow("置信度", "${(log.confidence * 100).toInt()}%")
                    DetailRow("完整时间", "${log.getDateFormatted()} ${log.getTimeFormatted()}")

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            copyToClipboard(
                                context,
                                buildString {
                                    append("[${log.getDateFormatted()} ${log.getTimeFormatted()}] ")
                                    append("$label ${(log.confidence * 100).toInt()}% ")
                                    append("来源=$sourceLabel 动作=$actionLabel ")
                                    append("应用=${log.appLabel.ifBlank { "-" }}\n")
                                    append("原因：${log.reason}")
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("复制这条日志", fontSize = 12.sp)
                    }
                }
            }

            // 折叠态下若有执法动作，仍显示一个小标记
            if (!expanded && log.action != "NONE" && log.action.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "执法：",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                    )
                    Text(
                        text = actionLabel,
                        fontSize = 11.sp,
                        color = actionColor,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "来源：$sourceLabel",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String, valueColor: Color = AppTheme.colors.onBackground) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
        )
        Text(
            text = value,
            fontSize = 12.sp,
            color = valueColor.copy(alpha = 0.9f),
            fontWeight = FontWeight.Medium
        )
    }
}

/** AI 判定尾部追加的「〔耗时 1.2 秒：取图 300ms · AI 800ms〕」。 */
private val COST_DETAIL_REGEX = Regex("""\s*〔耗时[^〕]*〕""")

private fun stripCostDetail(text: String): String =
    text.replace(COST_DETAIL_REGEX, "").trim()

private fun copyToClipboard(context: Context, text: String) {
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FocusGuard 日志", text))
        android.widget.Toast.makeText(context, "已复制到剪贴板", android.widget.Toast.LENGTH_SHORT)
            .show()
    } catch (e: Exception) {
        android.widget.Toast.makeText(context, "复制失败：${e.message}", android.widget.Toast.LENGTH_SHORT)
            .show()
    }
}
