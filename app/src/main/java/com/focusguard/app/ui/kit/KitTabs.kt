package com.focusguard.app.ui.kit

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.toPersistentList
import top.yukonga.miuix.kmp.basic.TabRow as MiuixTabRow
import ui.feice.mochi.basic.MochiTabRow

/**
 * 应用内的分段/标签切换条：Mochi 用 MochiTabRow，Miuix 用 Miuix TabRow。
 * 原生模式仍用页面里原来的 Material3 TabRow，不调用这里。
 */
@Composable
fun KitTabRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (labels.isEmpty()) return
    val safeIndex = selectedIndex.coerceIn(labels.indices)
    when (LocalAppUiKit.current) {
        AppUiKit.MOCHI -> MochiTabRow(
            tabs = labels.toPersistentList(),
            selectedIndex = safeIndex,
            onSelect = onSelect,
            modifier = modifier
        )

        AppUiKit.MIUIX -> MiuixTabRow(
            tabs = labels,
            selectedTabIndex = safeIndex,
            onTabSelected = onSelect,
            modifier = modifier
        )

        AppUiKit.FOCUS -> Unit
    }
}

/**
 * 可横向滚动的库按钮标签：用于分类较多、文案较长的筛选条。
 * Miuix 的 TabRow 对四个长标签会等分并省略号裁字，这里改用库 Button 自然宽度 + 横向滚动，
 * 保证“全部 (12) / 游戏娱乐 / 学习办公 / 需 AI 识别”能完整显示。
 */
@Composable
fun KitTabButtons(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (labels.isEmpty()) return
    val c = AppTheme.colors
    androidx.compose.foundation.layout.Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex.coerceIn(labels.indices)
            Button(
                onClick = { onSelect(index) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selected) c.primary else c.secondaryContainer,
                    contentColor = if (selected) c.onPrimary else c.onSecondaryContainer
                ),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 12.dp, vertical = 8.dp
                )
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold
                    else androidx.compose.ui.text.font.FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
