package com.focusguard.app.ui.components

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.ui.kit.AppTheme
import com.focusguard.app.ui.kit.AppUiKit
import com.focusguard.app.ui.kit.AppUiState
import com.focusguard.app.ui.kit.FilterChip
import com.focusguard.app.ui.kit.HorizontalDivider
import com.focusguard.app.ui.kit.Text
import com.focusguard.app.ui.kit.UI_KIT_SWITCH_VISIBLE
import kotlinx.collections.immutable.toPersistentList
import top.yukonga.miuix.kmp.basic.SpinnerEntry
import top.yukonga.miuix.kmp.extra.SuperSpinner
import top.yukonga.miuix.kmp.extra.SuperSwitch
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListPickerRow
import ui.feice.mochi.list.MochiListRow

private val KitOptions = listOf("原生", "Mochi", "Miuix")
private val AppearanceLabels = listOf("跟随系统", "浅色", "深色")
private val MochiLookKeys = listOf("mochi", "material", "ios", "nothing")
private val MochiLookLabels = listOf("Mochi", "Material 3", "iOS", "Nothing")
private val MochiGlassKeys = listOf("follow", "off", "regular", "thick", "frosted")
private val MochiGlassLabels = listOf("跟随风格", "关闭", "标准", "加厚", "磨砂")
private val MochiListKeys = listOf("follow", "grouped", "separate")
private val MochiListLabels = listOf("跟随风格", "分组", "分开")
private val MochiControlKeys = listOf("follow", "mochi", "material")
private val MochiControlLabels = listOf("跟随风格", "Mochi", "Material 3")
private val MiuixPaletteStyles = listOf(
    "TonalSpot", "Neutral", "Vibrant", "Expressive", "Rainbow",
    "FruitSalad", "Monochrome", "Fidelity", "Content"
)
private val MiuixSpecs = listOf("Spec2021", "Spec2025")

/** 组件库自己的主题色候选；不复用原生外观色板，避免两套设置互相影响。 */
private data class SeedOption(val label: String, val seed: Int)

private val SeedColors = listOf(
    "琥珀" to 0xFFE2A65D.toInt(),
    "橙色" to 0xFFFF8A5C.toInt(),
    "红色" to 0xFFE5484D.toInt(),
    "粉色" to 0xFFF29BB8.toInt(),
    "紫色" to 0xFFA78BFA.toInt(),
    "蓝色" to 0xFF6CB4FF.toInt(),
    "青色" to 0xFF5EEAD4.toInt(),
    "绿色" to 0xFF9BB894.toInt(),
    "黄色" to 0xFFFFD166.toInt(),
    "灰色" to 0xFFB0B7C3.toInt()
)

private fun seedOptions(followLabel: String): List<SeedOption> =
    listOf(SeedOption(followLabel, 0)) + SeedColors.map { SeedOption(it.first, it.second) }

private fun appearanceIndex(value: Int): Int = when (value) {
    2 -> 1
    1 -> 2
    else -> 0
}

private fun appearanceValue(index: Int): Int = when (index) {
    1 -> 2
    2 -> 1
    else -> 0
}

/** 界面组件库选择 + 该库专属的主题设置；三套设置独立保存。 */
@Composable
fun ThemeCenter() {
    val context = LocalContext.current
    AppUiState.ensureLoaded(context)
    when (AppUiState.kit) {
        AppUiKit.FOCUS -> FocusThemeCenter(context)
        AppUiKit.MOCHI -> MochiThemeCenter(context)
        AppUiKit.MIUIX -> MiuixThemeCenter(context)
    }
}

/** 原生主题沿用原来的组件库选择 + 原生外观面板。 */
@Composable
private fun FocusThemeCenter(context: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (UI_KIT_SWITCH_VISIBLE) {
            ChoiceRow(
                title = "界面组件库",
                options = KitOptions.mapIndexed { index, label ->
                    label to (AppUiState.kit.ordinal == index)
                },
                onSelect = { index ->
                    AppUiState.setKit(context, AppUiKit.entries.getOrElse(index) { AppUiKit.FOCUS })
                }
            )
            Text(
                "切换立即生效；三套组件库的主题设置分别保存，互不覆盖。",
                fontSize = 11.sp,
                color = AppTheme.colors.onSurfaceVariant.copy(alpha = 0.75f)
            )
            HorizontalDivider(color = AppTheme.colors.outline.copy(alpha = 0.25f))
        }
        FocusThemeOptions()
    }
}

@Composable
private fun MochiThemeCenter(context: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (UI_KIT_SWITCH_VISIBLE) {
            MochiListPickerRow(
                title = "界面组件库",
                options = KitOptions.toPersistentList(),
                selectedIndex = AppUiState.kit.ordinal,
                onSelect = { index ->
                    AppUiState.setKit(context, AppUiKit.entries.getOrElse(index) { AppUiKit.FOCUS })
                }
            )
            Text(
                "切换立即生效；三套组件库的主题设置分别保存，互不覆盖。",
                fontSize = 11.sp,
                color = AppTheme.colors.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        MochiListPickerRow(
            title = "外观",
            options = AppearanceLabels.toPersistentList(),
            selectedIndex = appearanceIndex(AppUiState.mochiAppearance),
            onSelect = { index ->
                AppUiState.updateMochi(context, appearance = appearanceValue(index))
            }
        )
        MochiListPickerRow(
            title = "外观风格",
            options = MochiLookLabels.toPersistentList(),
            selectedIndex = MochiLookKeys.indexOf(AppUiState.mochiLook).coerceAtLeast(0),
            onSelect = { index ->
                AppUiState.updateMochi(context, look = MochiLookKeys.getOrElse(index) { "mochi" })
            }
        )
        MochiListPickerRow(
            title = "配色",
            options = seedOptions("跟随外观风格").map { it.label }.toPersistentList(),
            selectedIndex = seedOptions("跟随外观风格").indexOfFirst { it.seed == AppUiState.mochiSeed }.coerceAtLeast(0),
            onSelect = { index ->
                AppUiState.updateMochi(
                    context,
                    seed = seedOptions("跟随外观风格").getOrElse(index) { SeedOption("", 0) }.seed
                )
            }
        )
        MochiListPickerRow(
            title = "液态玻璃",
            options = MochiGlassLabels.toPersistentList(),
            selectedIndex = MochiGlassKeys.indexOf(AppUiState.mochiGlass).coerceAtLeast(0),
            onSelect = { index ->
                AppUiState.updateMochi(context, glass = MochiGlassKeys.getOrElse(index) { "follow" })
            }
        )
        MochiListPickerRow(
            title = "列表样式",
            options = MochiListLabels.toPersistentList(),
            selectedIndex = MochiListKeys.indexOf(AppUiState.mochiList).coerceAtLeast(0),
            onSelect = { index ->
                AppUiState.updateMochi(context, list = MochiListKeys.getOrElse(index) { "follow" })
            }
        )
        MochiListPickerRow(
            title = "控件风格",
            options = MochiControlLabels.toPersistentList(),
            selectedIndex = MochiControlKeys.indexOf(AppUiState.mochiControls).coerceAtLeast(0),
            onSelect = { index ->
                AppUiState.updateMochi(context, controls = MochiControlKeys.getOrElse(index) { "follow" })
            }
        )
        MochiListRow(
            title = "纯黑暗色",
            subtitle = "开启后使用纯黑背景",
            trailing = {
                MochiSwitch(
                    checked = AppUiState.mochiPureBlack,
                    onCheckedChange = { AppUiState.updateMochi(context, pureBlack = it) }
                )
            }
        )
    }
}

@Composable
private fun MiuixThemeCenter(context: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (UI_KIT_SWITCH_VISIBLE) {
            SuperSpinner(
                title = "界面组件库",
                items = KitOptions.map { SpinnerEntry(title = it) },
                selectedIndex = AppUiState.kit.ordinal,
                onSelectedIndexChange = { index ->
                    AppUiState.setKit(context, AppUiKit.entries.getOrElse(index) { AppUiKit.FOCUS })
                },
                renderInRootScaffold = false
            )
            Text(
                "切换立即生效；三套组件库的主题设置分别保存，互不覆盖。",
                fontSize = 11.sp,
                color = AppTheme.colors.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        SuperSpinner(
            title = "外观",
            items = AppearanceLabels.map { SpinnerEntry(title = it) },
            selectedIndex = appearanceIndex(AppUiState.miuixAppearance),
            onSelectedIndexChange = { index ->
                AppUiState.updateMiuix(context, appearance = appearanceValue(index))
            },
            renderInRootScaffold = false
        )
        SuperSwitch(
            title = "Monet 动态取色",
            summary = "开启后从系统壁纸或自定义主题色取色",
            checked = AppUiState.miuixMonet,
            onCheckedChange = { AppUiState.updateMiuix(context, monet = it) }
        )
        if (AppUiState.miuixMonet) {
            SuperSpinner(
                title = "主题色",
                items = seedOptions("跟随系统壁纸").map { SpinnerEntry(title = it.label) },
                selectedIndex = seedOptions("跟随系统壁纸").indexOfFirst { it.seed == AppUiState.miuixSeed }.coerceAtLeast(0),
                onSelectedIndexChange = { index ->
                    AppUiState.updateMiuix(
                        context,
                        seed = seedOptions("跟随系统壁纸").getOrElse(index) { SeedOption("", 0) }.seed
                    )
                },
                renderInRootScaffold = false
            )
            SuperSpinner(
                title = "配色风格",
                items = MiuixPaletteStyles.map { SpinnerEntry(title = it) },
                selectedIndex = MiuixPaletteStyles.indexOf(AppUiState.miuixPalette).coerceAtLeast(0),
                onSelectedIndexChange = { index ->
                    AppUiState.updateMiuix(
                        context,
                        palette = MiuixPaletteStyles.getOrElse(index) { "TonalSpot" }
                    )
                },
                renderInRootScaffold = false
            )
            SuperSpinner(
                title = "颜色规格",
                items = MiuixSpecs.map { SpinnerEntry(title = it) },
                selectedIndex = MiuixSpecs.indexOf(AppUiState.miuixSpec).coerceAtLeast(0),
                onSelectedIndexChange = { index ->
                    AppUiState.updateMiuix(context, spec = MiuixSpecs.getOrElse(index) { "Spec2021" })
                },
                renderInRootScaffold = false
            )
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = AppTheme.colors.onSurfaceVariant
    )
}

@Composable
private fun ChoiceRow(title: String, options: List<Pair<String, Boolean>>, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(title)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEachIndexed { index, (label, selected) ->
                FilterChip(
                    selected = selected,
                    onClick = { onSelect(index) },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }
    }
}
