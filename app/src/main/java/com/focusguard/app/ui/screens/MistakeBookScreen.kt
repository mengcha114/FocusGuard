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
                    TextButton(onClick = { store.clear(); items = emptyList(); open = -1; selected = emptySet() }) {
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
}
