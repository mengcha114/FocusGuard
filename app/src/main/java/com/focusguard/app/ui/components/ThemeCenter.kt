package com.focusguard.app.ui.components

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.ui.kit.AlertDialog
import com.focusguard.app.ui.kit.AppTheme
import com.focusguard.app.ui.kit.AppUiKit
import com.focusguard.app.ui.kit.AppUiState
import com.focusguard.app.ui.kit.FilterChip
import com.focusguard.app.ui.kit.HorizontalDivider
import com.focusguard.app.ui.kit.Slider
import com.focusguard.app.ui.kit.Text
import com.focusguard.app.ui.kit.TextButton
import com.focusguard.app.ui.kit.UI_KIT_SWITCH_VISIBLE
import kotlinx.collections.immutable.toPersistentList
import top.yukonga.miuix.kmp.extra.SuperSwitch
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListPickerRow
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSliderRow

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
        MochiListSliderRow(
            value = AppUiState.mochiFontScale.toFloat(),
            onValueChange = { AppUiState.updateMochi(context, fontScale = it.toInt()) },
            title = "字体大小",
            valueText = "${AppUiState.mochiFontScale}%",
            valueRange = 85f..125f,
            steps = 7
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
            MiuixChoiceRow(
                title = "界面组件库",
                options = KitOptions,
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
        MiuixChoiceRow(
            title = "外观",
            options = AppearanceLabels,
            selectedIndex = appearanceIndex(AppUiState.miuixAppearance),
            onSelect = { index ->
                AppUiState.updateMiuix(context, appearance = appearanceValue(index))
            }
        )
        SuperSwitch(
            title = "Monet 动态取色",
            summary = "开启后从系统壁纸或自定义主题色取色",
            checked = AppUiState.miuixMonet,
            onCheckedChange = { AppUiState.updateMiuix(context, monet = it) }
        )
        if (AppUiState.miuixMonet) {
            val seeds = seedOptions("跟随系统壁纸")
            MiuixChoiceRow(
                title = "主题色",
                options = seeds.map { it.label },
                selectedIndex = seeds.indexOfFirst { it.seed == AppUiState.miuixSeed }.coerceAtLeast(0),
                onSelect = { index ->
                    AppUiState.updateMiuix(
                        context,
                        seed = seeds.getOrElse(index) { SeedOption("", 0) }.seed
                    )
                }
            )
            MiuixChoiceRow(
                title = "配色风格",
                options = MiuixPaletteStyles,
                selectedIndex = MiuixPaletteStyles.indexOf(AppUiState.miuixPalette).coerceAtLeast(0),
                onSelect = { index ->
                    AppUiState.updateMiuix(
                        context,
                        palette = MiuixPaletteStyles.getOrElse(index) { "TonalSpot" }
                    )
                }
            )
            MiuixChoiceRow(
                title = "颜色规格",
                options = MiuixSpecs,
                selectedIndex = MiuixSpecs.indexOf(AppUiState.miuixSpec).coerceAtLeast(0),
                onSelect = { index ->
                    AppUiState.updateMiuix(context, spec = MiuixSpecs.getOrElse(index) { "Spec2021" })
                }
            )
        }
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("字体大小", fontSize = 15.sp, color = AppTheme.colors.onBackground)
                Text(
                    text = "${AppUiState.miuixFontScale}%",
                    fontSize = 13.sp,
                    color = AppTheme.colors.onSurfaceVariant
                )
            }
            Slider(
                value = AppUiState.miuixFontScale.toFloat(),
                onValueChange = { AppUiState.updateMiuix(context, fontScale = it.toInt()) },
                valueRange = 85f..125f,
                steps = 7,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Miuix 的选择行：仅使用 SuperArrow + 普通 Dialog 承载选项。
 * 不使用 SuperSpinner：它的弹层依赖 NavHost 内的 NavigationEventDispatcher，
 * 在主题根里会抛 No NavigationEventDispatcherOwner 导致闪退。
 */
@Composable
private fun MiuixChoiceRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    summary: String? = null,
) {
    var show by remember { mutableStateOf(false) }
    val selected = options.getOrElse(selectedIndex) { "" }
    top.yukonga.miuix.kmp.extra.SuperArrow(
        title = title,
        summary = summary,
        endActions = {
            Text(
                text = selected,
                fontSize = 14.sp,
                color = AppTheme.colors.onSurfaceVariant,
                maxLines = 1
            )
        },
        onClick = { show = true }
    )
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text(title) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    options.forEachIndexed { index, label ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelect(index)
                                    show = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            top.yukonga.miuix.kmp.basic.RadioButton(
                                selected = index == selectedIndex,
                                onClick = null
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { show = false }) { Text("关闭") }
            }
        )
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
