package com.focusguard.app.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
