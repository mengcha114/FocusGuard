package com.focusguard.app.ui.kit

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.focusguard.app.ui.theme.FocusColors
import top.yukonga.miuix.kmp.theme.Colors as MiuixColors
import ui.feice.mochi.theme.MochiColorScheme

/** 统一处理 “未指定颜色” 的哨兵值。 */
internal fun Color.appOrElse(fallback: Color): Color = if (this == Color.Unspecified) fallback else this

/**
 * 统一语义色板：三个组件库的颜色都映射到这里。
 * 页面与自绘组件只依赖 AppTheme.colors，不直接读 MaterialTheme。
 */
@Immutable
data class AppColors(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val outlineVariant: Color,
    val error: Color,
    val onError: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
    val surfaceContainerLowest: Color,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val isLight: Boolean,
)

internal fun ColorScheme.toAppColors(): AppColors = AppColors(
    primary = primary, onPrimary = onPrimary,
    primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
    secondary = secondary, onSecondary = onSecondary,
    secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiary, onTertiary = onTertiary,
    tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
    background = background, onBackground = onBackground,
    surface = surface, onSurface = onSurface,
    surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
    outline = outline, outlineVariant = outlineVariant,
    error = error, onError = onError,
    errorContainer = errorContainer, onErrorContainer = onErrorContainer,
    surfaceContainerLowest = surfaceContainerLowest,
    surfaceContainerLow = surfaceContainerLow,
    surfaceContainer = surfaceContainer,
    surfaceContainerHigh = surfaceContainerHigh,
    surfaceContainerHighest = surfaceContainerHighest,
    isLight = background.luminance() > 0.5f,
)

internal fun MochiColorScheme.toAppColors(): AppColors = AppColors(
    primary = primary, onPrimary = onPrimary,
    primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
    secondary = secondary, onSecondary = onSecondary,
    secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiary, onTertiary = onTertiary,
    tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
    background = background, onBackground = onBackground,
    surface = surface, onSurface = onSurface,
    surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
    outline = outline, outlineVariant = outlineVariant,
    error = error, onError = onError,
    errorContainer = errorContainer, onErrorContainer = onErrorContainer,
    surfaceContainerLowest = surfaceContainerLowest,
    surfaceContainerLow = surfaceContainerLow,
    surfaceContainer = surfaceContainer,
    surfaceContainerHigh = surfaceContainerHigh,
    surfaceContainerHighest = surfaceContainerHighest,
    isLight = !isDark,
)

internal fun MiuixColors.toAppColors(): AppColors = AppColors(
    primary = primary, onPrimary = onPrimary,
    primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
    secondary = secondary, onSecondary = onSecondary,
    secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiaryContainer, onTertiary = onTertiaryContainer,
    tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
    // Miuix 的 background 是纯白，surface 才是页面灰底；卡片用 surfaceContainer（白）。
    // 页面用 background 会和白卡融在一起，所以这里把 background 映射到库的 surface。
    background = surface, onBackground = onSurface,
    surface = surface, onSurface = onSurface,
    surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariantSummary,
    outline = outline, outlineVariant = dividerLine,
    error = error, onError = onError,
    errorContainer = errorContainer, onErrorContainer = onErrorContainer,
    surfaceContainerLowest = surface,
    surfaceContainerLow = surface,
    surfaceContainer = surfaceContainer,
    surfaceContainerHigh = surfaceContainerHigh,
    surfaceContainerHighest = surfaceContainerHighest,
    isLight = surface.luminance() > 0.5f,
)

/** 用所选库的颜色生成一个 Material3 scheme，供尚未替换的 Material3 控件兜底。 */
internal fun AppColors.toMaterialScheme(): ColorScheme {
    val args = arrayOf(
        primary, onPrimary, primaryContainer, onPrimaryContainer,
        secondary, onSecondary, secondaryContainer, onSecondaryContainer,
        tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
        background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant,
        outline, outlineVariant, error, onError, errorContainer, onErrorContainer,
        surfaceContainerLowest, surfaceContainerLow, surfaceContainer, surfaceContainerHigh,
        surfaceContainerHighest
    )
    return if (isLight) lightColorScheme(
        primary = args[0], onPrimary = args[1], primaryContainer = args[2], onPrimaryContainer = args[3],
        secondary = args[4], onSecondary = args[5], secondaryContainer = args[6], onSecondaryContainer = args[7],
        tertiary = args[8], onTertiary = args[9], tertiaryContainer = args[10], onTertiaryContainer = args[11],
        background = args[12], onBackground = args[13], surface = args[14], onSurface = args[15],
        surfaceVariant = args[16], onSurfaceVariant = args[17],
        outline = args[18], outlineVariant = args[19], error = args[20], onError = args[21],
        errorContainer = args[22], onErrorContainer = args[23],
        surfaceContainerLowest = args[24], surfaceContainerLow = args[25],
        surfaceContainer = args[26], surfaceContainerHigh = args[27],
        surfaceContainerHighest = args[28]
    ) else darkColorScheme(
        primary = args[0], onPrimary = args[1], primaryContainer = args[2], onPrimaryContainer = args[3],
        secondary = args[4], onSecondary = args[5], secondaryContainer = args[6], onSecondaryContainer = args[7],
        tertiary = args[8], onTertiary = args[9], tertiaryContainer = args[10], onTertiaryContainer = args[11],
        background = args[12], onBackground = args[13], surface = args[14], onSurface = args[15],
        surfaceVariant = args[16], onSurfaceVariant = args[17],
        outline = args[18], outlineVariant = args[19], error = args[20], onError = args[21],
        errorContainer = args[22], onErrorContainer = args[23],
        surfaceContainerLowest = args[24], surfaceContainerLow = args[25],
        surfaceContainer = args[26], surfaceContainerHigh = args[27],
        surfaceContainerHighest = args[28]
    )
}

/** 把所选组件库的语义色映射成旧页面使用的 FocusColors 调色板（背景/表面/文字/强调色）。 */
internal fun AppColors.toFocusPalette(): FocusColors.Palette = FocusColors.Palette(
    bg = background,
    surface = surface,
    card = surfaceContainer,
    line = outlineVariant,
    accent = primary,
    accentDeep = primary,
    text = onBackground,
    haze = onSurfaceVariant,
    faint = onSurfaceVariant.copy(alpha = 0.6f),
    error = error,
    success = tertiary,
    isLight = isLight,
    glow = tertiary,
)
