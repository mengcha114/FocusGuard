package com.focusguard.app.ui.kit

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.focusguard.app.ui.theme.FocusColors
import com.focusguard.app.ui.theme.FocusGuardTheme
import com.focusguard.app.ui.theme.ThemeState
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import ui.feice.mochi.ios.Ios
import ui.feice.mochi.m3.M3ControlStyle
import ui.feice.mochi.m3.Material
import ui.feice.mochi.nothing.Nothing
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiGlassStyle
import ui.feice.mochi.theme.MochiListStyle
import ui.feice.mochi.theme.MochiLook
import ui.feice.mochi.theme.MochiLookColors
import ui.feice.mochi.theme.MochiLooks
import ui.feice.mochi.theme.MochiTheme

val LocalAppUiKit = staticCompositionLocalOf { AppUiKit.FOCUS }
val LocalAppColors = staticCompositionLocalOf<AppColors> { error("AppColors 未提供：请使用 AppThemeRoot 包裹界面") }

/** 页面只从这里读取当前组件库的颜色。 */
object AppTheme {
    val colors: AppColors
        @Composable @ReadOnlyComposable
        get() = LocalAppColors.current
}

/** 让状态栏/导航栏图标颜色和当前主题的深浅一致（原生主题原本未处理，Mochi 自带也会做一次）。 */
@Composable
private fun SyncSystemBarAppearance(isLight: Boolean, enabled: Boolean) {
    if (!enabled) return
    val view = LocalView.current
    val activity = findActivity(view.context) ?: return
    SideEffect {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.isAppearanceLightStatusBars = isLight
        controller.isAppearanceLightNavigationBars = isLight
    }
}

private fun findActivity(context: Context): Activity? {
    var c: Context? = context
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** 当前组件库（Composable 外不可用）。 */
val appUiKit: AppUiKit
    @Composable @ReadOnlyComposable
    get() = LocalAppUiKit.current

/**
 * 全局主题根：按用户在 设置 → 界面主题 里选择的组件库切换主题。
 * 页面内容用 movableContentOf 承载，切库时保留当前页面与滚动状态。
 */
@Composable
fun AppThemeRoot(overlay: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    AppUiState.ensureLoaded(context)
    ThemeState.ensureLoaded(context)
    val latestContent = rememberUpdatedState(content)
    val appContent = remember { movableContentOf { latestContent.value() } }

    when (AppUiState.kit) {
        AppUiKit.FOCUS -> {
            // 进入原生主题前先清掉组件库给旧视图/旧页面设的全局调色板，
            // 否则切回原生时会沿用上一次 Mochi/Miuix 的颜色。
            FocusColors.setKitPaletteOverride(null)
            FocusGuardTheme(
                themeMode = ThemeState.mode,
                accentOverride = ThemeState.accent
            ) {
                val cs = MaterialTheme.colorScheme
                val colors = remember(cs) { cs.toAppColors() }
                SyncSystemBarAppearance(colors.isLight, !overlay)
                CompositionLocalProvider(
                    LocalAppUiKit provides AppUiKit.FOCUS,
                    LocalAppColors provides colors
                ) { appContent() }
            }
        }

        AppUiKit.MOCHI -> {
            val sysDark = isSystemInDarkTheme()
            val isDark = when (AppUiState.mochiAppearance) {
                1 -> true
                2 -> false
                else -> sysDark
            }
            val look = remember(
                AppUiState.mochiLook, AppUiState.mochiSeed, AppUiState.mochiGlass,
                AppUiState.mochiList, AppUiState.mochiControls, AppUiState.mochiPureBlack
            ) { buildMochiLook() }
            MochiTheme(look = look, isDark = isDark, systemBarAppearance = !overlay) {
                val cs = MochiTheme.colorScheme
                val colors = remember(cs) { cs.toAppColors() }
                FocusColors.setKitPaletteOverride(colors.toFocusPalette())
                SyncSystemBarAppearance(colors.isLight, !overlay)
                MaterialTheme(colorScheme = colors.toMaterialScheme()) {
                    val baseDensity = LocalDensity.current
                    val fontScale = AppUiState.mochiFontScale.coerceIn(85, 125)
                    CompositionLocalProvider(
                        LocalAppUiKit provides AppUiKit.MOCHI,
                        LocalAppColors provides colors,
                        LocalDensity provides Density(
                            baseDensity.density,
                            baseDensity.fontScale * fontScale / 100f
                        )
                    ) { appContent() }
                }
            }
        }

        AppUiKit.MIUIX -> {
            val mode = miuixMode()
            val seed = AppUiState.miuixSeed
            val palette = remember(AppUiState.miuixPalette) {
                ThemePaletteStyle.entries.firstOrNull { it.name == AppUiState.miuixPalette }
                    ?: ThemePaletteStyle.TonalSpot
            }
            val spec = remember(AppUiState.miuixSpec) {
                ThemeColorSpec.entries.firstOrNull { it.name == AppUiState.miuixSpec }
                    ?: ThemeColorSpec.Spec2021
            }
            val controller = remember(mode, seed, palette, spec) {
                ThemeController(
                    colorSchemeMode = mode,
                    keyColor = if (seed != 0 && AppUiState.miuixMonet) Color(seed) else null,
                    colorSpec = spec,
                    paletteStyle = palette
                )
            }
            MiuixTheme(controller = controller) {
                val cs = MiuixTheme.colorScheme
                val colors = remember(cs) { cs.toAppColors() }
                FocusColors.setKitPaletteOverride(colors.toFocusPalette())
                SyncSystemBarAppearance(colors.isLight, !overlay)
                MaterialTheme(colorScheme = colors.toMaterialScheme()) {
                    val baseDensity = LocalDensity.current
                    val fontScale = AppUiState.miuixFontScale.coerceIn(85, 125)
                    CompositionLocalProvider(
                        LocalAppUiKit provides AppUiKit.MIUIX,
                        LocalAppColors provides colors,
                        LocalDensity provides Density(
                            baseDensity.density,
                            baseDensity.fontScale * fontScale / 100f
                        )
                    ) { appContent() }
                }
            }
        }
    }
}

/** 按设置拼出 Mochi 的整套外观（look + 玻璃/列表/控件覆盖）。 */
private fun buildMochiLook(): MochiLook {
    val base = when (AppUiState.mochiLook) {
        "material" -> MochiLooks.Material
        "ios" -> MochiLooks.Ios
        "nothing" -> MochiLooks.Nothing
        else -> MochiLooks.Mochi
    }
    val seed = AppUiState.mochiSeed
    val glass = AppUiState.mochiGlass
    val list = AppUiState.mochiList
    val controls = AppUiState.mochiControls
    val pureBlack = AppUiState.mochiPureBlack
    return base.customize {
        if (seed != 0) colors = MochiLookColors.seed(Color(seed))
        when (glass) {
            "off" -> this.glass = null
            "regular" -> this.glass = MochiGlass(style = MochiGlassStyle.Regular)
            "thick" -> this.glass = MochiGlass(style = MochiGlassStyle.Thick)
            "frosted" -> this.glass = MochiGlass(style = MochiGlassStyle.Frosted)
            // "follow"：保留外观自带的玻璃
        }
        when (list) {
            "grouped" -> lists = MochiListStyle.Grouped
            "separate" -> lists = MochiListStyle.Separate
        }
        when (controls) {
            "mochi" -> this.controls = null
            "material" -> this.controls = M3ControlStyle
        }
        if (pureBlack) pureBlackDark = true
    }
}

private fun miuixMode(): ColorSchemeMode = when (AppUiState.miuixAppearance) {
    1 -> if (AppUiState.miuixMonet) ColorSchemeMode.MonetDark else ColorSchemeMode.Dark
    2 -> if (AppUiState.miuixMonet) ColorSchemeMode.MonetLight else ColorSchemeMode.Light
    else -> if (AppUiState.miuixMonet) ColorSchemeMode.MonetSystem else ColorSchemeMode.System
}
