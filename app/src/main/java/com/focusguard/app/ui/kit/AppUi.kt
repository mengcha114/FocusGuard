package com.focusguard.app.ui.kit

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.focusguard.app.data.Settings

/** 全部 Compose 页面完成组件库迁移前，先不显示切换入口，避免只换半套界面。 */
const val UI_KIT_SWITCH_VISIBLE = true

/** 可选的界面组件库。 */
enum class AppUiKit(val key: String, val label: String) {
    FOCUS("focus", "原生"),
    MOCHI("mochi", "Mochi"),
    MIUIX("miuix", "Miuix");

    companion object {
        fun fromKey(key: String?): AppUiKit = entries.firstOrNull { it.key == key } ?: FOCUS
    }
}

/**
 * 界面组件库及其主题设置的全局可观察状态。
 * 与 ThemeState 一样是进程级单例：设置页改动后，当前界面立即重组；
 * 三套库的设置各存一份，切库不会覆盖另一套。
 */
object AppUiState {
    var loaded by mutableStateOf(false)
        private set
    var kit by mutableStateOf(AppUiKit.FOCUS)
        private set

    var mochiAppearance by mutableIntStateOf(0)
        private set
    var mochiLook by mutableStateOf("mochi")
        private set
    var mochiSeed by mutableIntStateOf(0)
        private set
    var mochiGlass by mutableStateOf("follow")
        private set
    var mochiList by mutableStateOf("follow")
        private set
    var mochiControls by mutableStateOf("follow")
        private set
    var mochiPureBlack by mutableStateOf(false)
        private set
    var mochiFontScale by mutableIntStateOf(100)
        private set

    var miuixFontScale by mutableIntStateOf(100)
        private set

    var miuixAppearance by mutableIntStateOf(0)
        private set
    var miuixMonet by mutableStateOf(false)
        private set
    var miuixSeed by mutableIntStateOf(0)
        private set
    var miuixPalette by mutableStateOf("TonalSpot")
        private set
    var miuixSpec by mutableStateOf("Spec2021")
        private set

    fun ensureLoaded(context: Context) {
        if (loaded) return
        val s = Settings(context.applicationContext)
        kit = AppUiKit.fromKey(s.uiKit)
        mochiAppearance = s.mochiAppearance.coerceIn(0, 2)
        mochiLook = s.mochiLook
        mochiSeed = s.mochiSeed
        mochiGlass = s.mochiGlass
        mochiList = s.mochiList
        mochiControls = s.mochiControls
        mochiPureBlack = s.mochiPureBlack
        mochiFontScale = s.mochiFontScale
        miuixAppearance = s.miuixAppearance.coerceIn(0, 2)
        miuixMonet = s.miuixMonet
        miuixSeed = s.miuixSeed
        miuixPalette = s.miuixPalette
        miuixSpec = s.miuixSpec
        miuixFontScale = s.miuixFontScale
        loaded = true
    }

    fun setKit(context: Context, value: AppUiKit) {
        val s = Settings(context.applicationContext)
        s.uiKit = value.key
        kit = value
    }

    fun updateMochi(
        context: Context,
        appearance: Int = mochiAppearance,
        look: String = mochiLook,
        seed: Int = mochiSeed,
        glass: String = mochiGlass,
        list: String = mochiList,
        controls: String = mochiControls,
        pureBlack: Boolean = mochiPureBlack,
        fontScale: Int = mochiFontScale,
    ) {
        val s = Settings(context.applicationContext)
        s.mochiAppearance = appearance.coerceIn(0, 2)
        s.mochiLook = look
        s.mochiSeed = seed
        s.mochiGlass = glass
        s.mochiList = list
        s.mochiControls = controls
        s.mochiPureBlack = pureBlack
        s.mochiFontScale = fontScale.coerceIn(85, 125)
        mochiAppearance = appearance.coerceIn(0, 2)
        mochiLook = look
        mochiSeed = seed
        mochiGlass = glass
        mochiList = list
        mochiControls = controls
        mochiPureBlack = pureBlack
        mochiFontScale = fontScale.coerceIn(85, 125)
    }

    fun updateMiuix(
        context: Context,
        appearance: Int = miuixAppearance,
        monet: Boolean = miuixMonet,
        seed: Int = miuixSeed,
        palette: String = miuixPalette,
        spec: String = miuixSpec,
        fontScale: Int = miuixFontScale,
    ) {
        val s = Settings(context.applicationContext)
        s.miuixAppearance = appearance.coerceIn(0, 2)
        s.miuixMonet = monet
        s.miuixSeed = seed
        s.miuixPalette = palette
        s.miuixSpec = spec
        s.miuixFontScale = fontScale.coerceIn(85, 125)
        miuixAppearance = appearance.coerceIn(0, 2)
        miuixMonet = monet
        miuixSeed = seed
        miuixPalette = palette
        miuixSpec = spec
        miuixFontScale = fontScale.coerceIn(85, 125)
    }
}
