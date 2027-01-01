package com.focusguard.app.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.collections.immutable.toPersistentList
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem as MiuixNavigationBarItem
import ui.feice.mochi.basic.MochiTabBar
import ui.feice.mochi.basic.MochiTabItem

/** 底部导航标签（组件库无关的输入）。 */
data class AppTab(val route: String, val label: String, val icon: ImageVector)

/**
 * 底部导航栏：Mochi 用 MochiTabBar，Miuix 用 NavigationBar。
 * 原生模式仍由 MainActivity 的液态底部栏 / Material3 导航栏负责，不调用这里。
 */
@Composable
fun KitBottomBar(tabs: List<AppTab>, currentRoute: String?, onSelect: (String) -> Unit) {
    if (tabs.isEmpty()) return
    when (LocalAppUiKit.current) {
        AppUiKit.MOCHI -> {
            val items = tabs.map { tab ->
                MochiTabItem(label = tab.label, icon = { tint ->
                    Icon(imageVector = tab.icon, contentDescription = null, tint = tint)
                })
            }.toPersistentList()
            val selected = tabs.indexOfFirst { it.route == (currentRoute ?: tabs.first().route) }
                .coerceAtLeast(0)
            MochiTabBar(
                selectedIndex = selected,
                onSelect = { index -> tabs.getOrNull(index)?.let { onSelect(it.route) } },
                items = items
            )
        }

        AppUiKit.MIUIX -> {
            val selected = tabs.indexOfFirst { it.route == (currentRoute ?: tabs.first().route) }
            MiuixNavigationBar(
                color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.surfaceContainer
            ) {
                tabs.forEachIndexed { index, tab ->
                    MiuixNavigationBarItem(
                        selected = index == selected,
                        onClick = { onSelect(tab.route) },
                        icon = tab.icon,
                        label = tab.label
                    )
                }
            }
        }

        AppUiKit.FOCUS -> Unit
    }
}
