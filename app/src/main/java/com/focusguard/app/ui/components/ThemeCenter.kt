package com.focusguard.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.ui.kit.AppTheme
import com.focusguard.app.ui.kit.AppUiKit
import com.focusguard.app.ui.kit.AppUiState
import com.focusguard.app.ui.kit.FilterChip
import com.focusguard.app.ui.kit.HorizontalDivider
import com.focusguard.app.ui.kit.Switch
import com.focusguard.app.ui.kit.Text
import com.focusguard.app.ui.theme.FocusColors

/** 界面组件库选择 + 该库专属的主题设置；三套设置独立保存。 */
@Composable
fun ThemeCenter() {
    val context = LocalContext.current
    AppUiState.ensureLoaded(context)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (com.focusguard.app.ui.kit.UI_KIT_SWITCH_VISIBLE) {
            ChoiceRow(
                title = "界面组件库",
                options = listOf("原生" to (AppUiState.kit == AppUiKit.FOCUS),
                    "Mochi" to (AppUiState.kit == AppUiKit.MOCHI),
                    "Miuix" to (AppUiState.kit == AppUiKit.MIUIX)),
                onSelect = { index ->
                    AppUiState.setKit(
                        context,
                        when (index) {
                            1 -> AppUiKit.MOCHI
                            2 -> AppUiKit.MIUIX
                            else -> AppUiKit.FOCUS
                        }
                    )
                }
            )
            Text(
                "切换立即生效；三套组件库的主题设置分别保存，互不覆盖。",
                fontSize = 11.sp, color = AppTheme.colors.onSurfaceVariant.copy(alpha = 0.75f)
            )
            HorizontalDivider(color = AppTheme.colors.outline.copy(alpha = 0.25f))
        }
        when (AppUiState.kit) {
            AppUiKit.FOCUS -> FocusThemeOptions()
            AppUiKit.MOCHI -> MochiThemeOptions()
            AppUiKit.MIUIX -> MiuixThemeOptions()
        }
    }
}

@Composable
private fun MochiThemeOptions() {
    val context = LocalContext.current
    ChoiceRow(
        title = "外观",
        options = listOf(
            "跟随系统" to (AppUiState.mochiAppearance == 0),
            "浅色" to (AppUiState.mochiAppearance == 2),
            "深色" to (AppUiState.mochiAppearance == 1)
        ),
        onSelect = { index ->
            atAppearance(index, 0, 2, 1)?.let { AppUiState.updateMochi(context, appearance = it) }
        }
    )
    ChoiceRow(
        title = "外观风格",
        options = listOf(
            "Mochi" to (AppUiState.mochiLook == "mochi"),
            "Material 3" to (AppUiState.mochiLook == "material"),
            "iOS" to (AppUiState.mochiLook == "ios"),
            "Nothing" to (AppUiState.mochiLook == "nothing")
        ),
        onSelect = { index ->
            AppUiState.updateMochi(
                context,
                look = listOf("mochi", "material", "ios", "nothing")[index]
            )
        }
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label("配色")
        ColorSeedRow(
            selected = AppUiState.mochiSeed,
            followLabel = "跟随外观风格",
            onSelect = { seed -> AppUiState.updateMochi(context, seed = seed) }
        )
    }
    ChoiceRow(
        title = "液态玻璃",
        options = listOf(
            "跟随风格" to (AppUiState.mochiGlass == "follow"),
            "关闭" to (AppUiState.mochiGlass == "off"),
            "标准" to (AppUiState.mochiGlass == "regular"),
            "加厚" to (AppUiState.mochiGlass == "thick"),
            "磨砂" to (AppUiState.mochiGlass == "frosted")
        ),
        onSelect = { index ->
            AppUiState.updateMochi(
                context,
                glass = listOf("follow", "off", "regular", "thick", "frosted")[index]
            )
        }
    )
    ChoiceRow(
        title = "列表样式",
        options = listOf(
            "跟随风格" to (AppUiState.mochiList == "follow"),
            "分组" to (AppUiState.mochiList == "grouped"),
            "分开" to (AppUiState.mochiList == "separate")
        ),
        onSelect = { index ->
            AppUiState.updateMochi(
                context,
                list = listOf("follow", "grouped", "separate")[index]
            )
        }
    )
    ChoiceRow(
        title = "控件风格",
        options = listOf(
            "跟随风格" to (AppUiState.mochiControls == "follow"),
            "Mochi" to (AppUiState.mochiControls == "mochi"),
            "Material 3" to (AppUiState.mochiControls == "material")
        ),
        onSelect = { index ->
            AppUiState.updateMochi(
                context,
                controls = listOf("follow", "mochi", "material")[index]
            )
        }
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Label("纯黑暗色")
        Switch(
            checked = AppUiState.mochiPureBlack,
            onCheckedChange = { AppUiState.updateMochi(context, pureBlack = it) }
        )
    }
}

@Composable
private fun MiuixThemeOptions() {
    val context = LocalContext.current
    ChoiceRow(
        title = "外观",
        options = listOf(
            "跟随系统" to (AppUiState.miuixAppearance == 0),
            "浅色" to (AppUiState.miuixAppearance == 2),
            "深色" to (AppUiState.miuixAppearance == 1)
        ),
        onSelect = { index ->
            atAppearance(index, 0, 2, 1)?.let { AppUiState.updateMiuix(context, appearance = it) }
        }
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Label("Monet 动态取色")
            Text(
                "开启后从系统壁纸或自定义主题色取色",
                fontSize = 11.sp, color = AppTheme.colors.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
        Switch(
            checked = AppUiState.miuixMonet,
            onCheckedChange = { AppUiState.updateMiuix(context, monet = it) }
        )
    }
    if (AppUiState.miuixMonet) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label("主题色")
            ColorSeedRow(
                selected = AppUiState.miuixSeed,
                followLabel = "跟随系统壁纸",
                onSelect = { seed -> AppUiState.updateMiuix(context, seed = seed) }
            )
        }
        ChoiceRow(
            title = "配色风格",
            options = MiuixPaletteStyles.map { it to (AppUiState.miuixPalette == it) },
            onSelect = { index -> AppUiState.updateMiuix(context, palette = MiuixPaletteStyles[index]) }
        )
        ChoiceRow(
            title = "颜色规格",
            options = listOf(
                "Spec2021" to (AppUiState.miuixSpec == "Spec2021"),
                "Spec2025" to (AppUiState.miuixSpec == "Spec2025")
            ),
            onSelect = { index ->
                AppUiState.updateMiuix(context, spec = if (index == 0) "Spec2021" else "Spec2025")
            }
        )
    }
}

private val MiuixPaletteStyles = listOf(
    "TonalSpot", "Neutral", "Vibrant", "Expressive", "Rainbow",
    "FruitSalad", "Monochrome", "Fidelity", "Content"
)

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

@Composable
private fun ColorSeedRow(selected: Int, followLabel: String, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FilterChip(
            selected = selected == 0,
            onClick = { onSelect(0) },
            label = { Text(followLabel, fontSize = 12.sp) }
        )
        FocusColors.accentSwatches.forEach { color ->
            val argb = color.toArgb()
            val isSelected = selected == argb
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) AppTheme.colors.primary else AppTheme.colors.outline.copy(alpha = 0.5f),
                        shape = CircleShape
                    )
                    .clickable { onSelect(argb) }
            )
        }
    }
}

private fun atAppearance(index: Int, system: Int, light: Int, dark: Int): Int? = when (index) {
    0 -> system
    1 -> light
    2 -> dark
    else -> null
}
