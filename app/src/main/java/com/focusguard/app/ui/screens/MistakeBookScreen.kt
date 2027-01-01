package com.focusguard.app.ui.screens

import com.focusguard.app.ui.kit.*

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.focusguard.app.ui.kit.Button
import com.focusguard.app.ui.kit.Checkbox
import com.focusguard.app.ui.kit.Icon
import com.focusguard.app.ui.kit.AppTheme
import com.focusguard.app.ui.kit.IconButton
import com.focusguard.app.ui.kit.OutlinedButton
import com.focusguard.app.ui.kit.OutlinedTextField
import com.focusguard.app.ui.kit.Text
import com.focusguard.app.ui.kit.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.MistakeRecord
import com.focusguard.app.data.MistakeStore
import com.focusguard.app.data.Settings
import com.focusguard.app.ui.components.ScratchpadOverlay
import com.focusguard.app.ui.components.rememberScratchpadState
import com.focusguard.app.ui.theme.FocusColors
import com.focusguard.app.ui.theme.glassSurface
import com.focusguard.app.ui.theme.isGlassActive

/** 与备忘录一致的玻璃卡片容器（圆角跟随 设置→外观）。 */
@Composable
private fun MistakeCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    if (LocalAppUiKit.current != AppUiKit.FOCUS) {
        Card(modifier = modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                content = content
            )
        }
        return
    }
    val shape = com.focusguard.app.ui.theme.appCardShape()
    val base = if (isGlassActive()) {
        Modifier.clip(shape).glassSurface(shape = shape, tint = AppTheme.colors.surfaceVariant, surfaceAlpha = 0.26f)
    } else {
        Modifier.clip(shape)
            .background(com.focusguard.app.ui.theme.cardContainer())
            .border(1.dp, AppTheme.colors.outline.copy(alpha = 0.6f), shape)
    }
    Column(
        modifier
            .fillMaxWidth()
            .then(base)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        content = content
    )
}

/** 错题本：列表（支持批量选择）+ 重做（带草稿纸）。样式照着备忘录。 */
@Composable
fun MistakeBookScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MistakeStore(context) }
    val settings = remember { Settings(context) }
    val palette = remember(settings.themeMode, AppUiState.kit) { FocusColors.paletteFor(settings.themeMode, context) }
    var items by remember { mutableStateOf(store.all()) }
    var open by remember { mutableStateOf(-1) }
    var selectMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    var redo by remember { mutableStateOf<List<MistakeRecord>?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    // 重做界面（带草稿纸）
    redo?.let { list ->
        RedoQuestions(
            records = list,
            palette = palette,
            onExit = { redo = null; items = store.all() }
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = if (selectMode) 96.dp else 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                if (selectMode) {
                    selectMode = false
                    selected = emptySet()
                } else onBack()
            }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = palette.text)
            }
            Text("错题本", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = palette.text)
            Spacer(Modifier.weight(1f))
            if (items.isNotEmpty()) {
                if (selectMode) {
                    TextButton(onClick = {
                        selected = if (selected.size == items.size) emptySet() else items.indices.toSet()
                    }) { Text(if (selected.size == items.size) "取消全选" else "全选", fontSize = 12.sp, color = palette.accent) }
                    TextButton(onClick = {
                        selectMode = false
                        selected = emptySet()
                    }) { Text("取消", fontSize = 12.sp, color = palette.haze) }
                } else {
                    TextButton(onClick = { selectMode = true }) {
                        Text("批量", fontSize = 12.sp, color = palette.accent)
                    }
                    TextButton(onClick = { showClearConfirm = true }) {
                        Text("清空", fontSize = 12.sp, color = palette.haze)
                    }
                }
            }
        }

        if (items.isEmpty()) {
            Text(
                "还没有错题。做题答错时会自动记在这里（三位数加法验证题不记）。",
                fontSize = 13.sp,
                color = palette.haze
            )
            return@Column
        }

        items.forEachIndexed { i, r ->
            val expanded = open == i
            val chosen = selected.contains(i)
            MistakeCard(modifier = Modifier.clickable {
                if (selectMode) {
                    selected = if (chosen) selected - i else selected + i
                } else {
                    open = if (expanded) -1 else i
                }
            }) {
                Row(verticalAlignment = Alignment.Top) {
                    if (selectMode) {
                        Checkbox(
                            checked = chosen,
                            onCheckedChange = { v ->
                                selected = if (v) selected + i else selected - i
                            }
                        )
                    }
                    Text(
                        text = r.question,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        maxLines = if (expanded || selectMode) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        color = palette.text,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (expanded && !selectMode) {
                    Spacer(Modifier.height(8.dp))
                    r.options.forEach { o ->
                        Text(o, fontSize = 13.sp, color = palette.haze)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "答案：${r.answer}    我的：${r.myAnswer.ifBlank { "（未作答）" }}",
                        fontSize = 13.sp,
                        color = palette.error
                    )
                    if (r.explanation.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("解析：${r.explanation}", fontSize = 13.sp, color = palette.haze)
                    }
                } else {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "答案 ${r.answer} · 我的 ${r.myAnswer.ifBlank { "未作答" }}",
                        fontSize = 11.sp,
                        color = palette.faint
                    )
                }
            }
        }


        }

        // 批量操作条固定在底部，选择过程中不需要滚到列表末尾。
        if (selectMode) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
                color = AppTheme.colors.surfaceContainer,
                shadowElevation = 8.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            selectMode = false
                            selected = emptySet()
                        }
                    ) { Text("取消", fontSize = 13.sp, color = AppTheme.colors.onBackground) }
                    OutlinedButton(
                        onClick = {
                            val chosen = items.filterIndexed { i, _ -> i in selected }
                            if (chosen.isNotEmpty()) {
                                store.remove(chosen)
                                items = store.all()
                                selected = emptySet()
                                selectMode = false
                            }
                        },
                        enabled = selected.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) { Text("删除 (${selected.size})", fontSize = 13.sp) }
                    Button(
                        onClick = {
                            val chosen = items.filterIndexed { i, _ -> i in selected }
                            if (chosen.isNotEmpty()) {
                                redo = chosen
                                selectMode = false
                                selected = emptySet()
                            }
                        },
                        enabled = selected.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) { Text("重做 (${selected.size})", fontSize = 13.sp) }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空错题本") },
            text = {
                Text(
                    "确定要清空全部错题吗？清空后无法恢复。",
                    fontSize = 14.sp,
                    color = AppTheme.colors.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    store.clear()
                    items = emptyList()
                    open = -1
                    selected = emptySet()
                    selectMode = false
                    showClearConfirm = false
                }) { Text("清空", color = AppTheme.colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            }
        )
    }
}

private fun sameAnswer(picked: String, answer: String, hasOptions: Boolean): Boolean =
    if (hasOptions) picked.uppercase().toSortedSet() == answer.uppercase().toSortedSet()
    else picked.trim() == answer.trim()

/** 重做错题：带草稿纸（复用答题页的 ScratchpadOverlay）。 */
@Composable
private fun RedoQuestions(
    records: List<MistakeRecord>,
    palette: FocusColors.Palette,
    onExit: () -> Unit
) {
    var index by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf<Boolean?>(null) }
    var correct by remember { mutableIntStateOf(0) }
    var showScratchpad by remember { mutableStateOf(false) }
    val scratchpadState = rememberScratchpadState()
    val r = records.getOrNull(index)

    BackHandler(enabled = showScratchpad) { showScratchpad = false }
    BackHandler(enabled = !showScratchpad) { onExit() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onExit) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = palette.text)
            }
            Text("重做错题", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = palette.text)
            Spacer(Modifier.weight(1f))
            Text(
                if (r == null) "" else "${index + 1} / ${records.size}",
                fontSize = 12.sp, color = palette.haze
            )
        }

        if (r == null) {
            MistakeCard {
                Text("已完成：答对 $correct / ${records.size}", fontSize = 15.sp, color = palette.text)
            }
            Button(onClick = onExit) { Text("返回错题本") }
            return@Column
        }

        MistakeCard {
            Text(r.question, fontSize = 15.sp, lineHeight = 21.sp, color = palette.text)
        }

        val hasOptions = r.options.isNotEmpty()
        if (hasOptions) {
            val multi = r.answer.length > 1
            r.options.forEachIndexed { idx, opt ->
                val letter = "ABCD"[idx].toString()
                val on = letter in picked
                MistakeCard(modifier = Modifier.clickable(enabled = submitted == null) {
                    picked = if (multi) {
                        if (on) picked.replace(letter, "") else (picked + letter).toSortedSet().joinToString("")
                    } else letter
                }) {
                    Text(
                        text = opt,
                        fontSize = 14.sp,
                        color = if (on) palette.accent else palette.text,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        } else {
            OutlinedTextField(
                value = picked,
                onValueChange = { picked = it },
                label = { Text("输入答案") },
                modifier = Modifier.fillMaxWidth(),
                enabled = submitted == null, labelText = "输入答案"
)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { showScratchpad = true }) { Text("✎ 草稿纸", fontSize = 13.sp) }
            Button(
                onClick = {
                    val ok = sameAnswer(picked, r.answer, hasOptions)
                    submitted = ok
                    if (ok) correct++
                },
                enabled = picked.isNotBlank() && submitted == null
            ) { Text("检查", fontSize = 13.sp) }
            if (submitted != null) {
                Button(onClick = {
                    index++
                    picked = ""
                    submitted = null
                }) { Text(if (index + 1 >= records.size) "完成" else "下一题", fontSize = 13.sp) }
            }
        }

        submitted?.let { ok ->
            MistakeCard {
                Text(
                    if (ok) "✓ 答对了" else "✗ 正确答案：${r.answer}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (ok) palette.success else palette.error
                )
                if (r.explanation.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("解析：${r.explanation}", fontSize = 13.sp, color = palette.haze)
                }
            }
        }
    }

    ScratchpadOverlay(
        visible = showScratchpad,
        state = scratchpadState,
        questionText = r?.question,
        onClose = { showScratchpad = false },
        palette = palette
    )
}
