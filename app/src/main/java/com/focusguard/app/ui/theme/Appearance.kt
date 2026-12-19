package com.focusguard.app.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * 个性化外观设置（背景、光晕、卡片、圆角、字体、动画）。
 *
 * 全部存在独立的 prefs 文件里，并通过 [AppearanceState] 以 Compose 状态暴露：
 * 设置页一改，所有页面（含锁机页）立即重绘。旧实现每个组件各自 `remember`
 * 一次 Settings 读取，开关改了也不会生效——「流光背景开启不起作用」的根因。
 */
data class Appearance(
    /** 背景类型：纯色 / 渐变 / 网格光斑 / 自定义图片。 */
    val background: Int = BG_GRADIENT,
    /** 自定义背景图在应用私有目录中的文件名（[BG_IMAGE] 时使用）。 */
    val imageFile: String = "",
    /** 背景图模糊半径（dp，仅 Android 12+ 生效）。 */
    val imageBlur: Int = 12,
    /** 背景图上方的遮罩不透明度（0–90，保证文字可读）。 */
    val imageDim: Int = 45,
    /** 流光光晕开关。 */
    val glow: Boolean = true,
    /** 背景渐变配色预设：0 跟随主题，1 极光，2 暖砂，3 深海，4 森野，5 紫雾，6 灰阶。 */
    val gradientStyle: Int = 0,
    /** 卡片描边强度（0–100，0 为无描边）。 */
    val cardBorder: Int = 40,
    /** 液态玻璃折射高度（dp，8–40）。 */
    val liquidRefractionHeight: Int = 18,
    /** 液态玻璃折射强度（0–100，影响边缘弯折幅度）。 */
    val liquidRefraction: Int = 80,
    /** 液态玻璃模糊半径（0–24dp，柔化后方文字避免叠字）。 */
    val liquidBlur: Int = 14,
    /** 底栏选中胶囊饱满度（85–105%）。 */
    val liquidLensSize: Int = 100,
    /** 液态底栏不透明度（40–100，独立于卡片）。 */
    val barOpacity: Int = 84,
    /** 液态玻璃高光强度（0–100，边缘亮线/顶部反光）。 */
    val liquidHighlight: Int = 60,
    /** 立体感：外阴影 + 内阴影 + 顶亮底暗（0–100）。 */
    val liquidDepth: Int = 35,
    /** 折射景深效果（边缘厚度感，Android 13+）。 */
    val liquidDepthEffect: Boolean = true,
    /** 边缘色散（彩虹边，Android 13+）。 */
    val liquidDispersion: Boolean = false,
    /** 采样背景饱和度（80–160%）。 */
    val liquidSaturation: Int = 135,
    /** 采样背景亮度（-30–30%）。 */
    val liquidBrightness: Int = 0,
    /** 光晕强度（10–100）。 */
    val glowIntensity: Int = 60,
    /** 光晕缓慢漂移动画。 */
    val glowMotion: Boolean = true,
    /** 卡片风格：玻璃 / 实色 / 描边。 */
    val cardStyle: Int = CARD_GLASS,
    /** 卡片不透明度（40–100，玻璃风格下生效）。 */
    val cardOpacity: Int = 84,
    /** 旧版圆角档位（保留用于迁移，新设置请用 [cornerDp]）。 */
    val corner: Int = CORNER_MEDIUM,
    /** 卡片圆角（dp，6–40）。滑动可调，默认 18。 */
    val cornerDp: Int = 18,
    /** 全局字号缩放（85–125 %）。 */
    val fontScale: Int = 100,
    /** 锁机页倒计时字体：衬线 / 无衬线 / 等宽。 */
    val lockFont: Int = FONT_SERIF,
    /** 锁机页显示箴言。 */
    val showMotto: Boolean = true,
    /** 锁机页显示顶部时钟日期。 */
    val showClock: Boolean = true,
    /** 界面动画（入场、按压回弹、数字滚动）。 */
    val motion: Boolean = true
) {
    companion object {
        const val BG_SOLID = 0
        const val BG_GRADIENT = 1
        const val BG_MESH = 2
        const val BG_IMAGE = 3

        const val CARD_GLASS = 0
        const val CARD_SOLID = 1
        const val CARD_OUTLINE = 2
        /** 液态玻璃：高光渐变边框 + 折射亮带，参考 AndroidLiquidGlass 的观感。 */
        const val CARD_LIQUID = 3

        const val CORNER_SMALL = 0
        const val CORNER_MEDIUM = 1
        const val CORNER_LARGE = 2

        const val FONT_SERIF = 0
        const val FONT_SANS = 1
        const val FONT_MONO = 2

        /** 渐变配色预设：三色从顶到底。0 表示跟随主题，返回 null。 */
        fun gradientPreset(style: Int, light: Boolean): List<Color>? = when (style) {
            1 -> if (light) listOf(Color(0xFFEAF4FF), Color(0xFFD9E9FF), Color(0xFFF6F2FF))
            else listOf(Color(0xFF0A1024), Color(0xFF12294A), Color(0xFF0B1526))
            2 -> if (light) listOf(Color(0xFFFFF7EC), Color(0xFFFCEAD2), Color(0xFFF7E2C6))
            else listOf(Color(0xFF1A1410), Color(0xFF251A11), Color(0xFF120E0A))
            3 -> if (light) listOf(Color(0xFFEAF7FF), Color(0xFFD5ECFA), Color(0xFFEAF6FF))
            else listOf(Color(0xFF05111E), Color(0xFF0B2238), Color(0xFF05121F))
            4 -> if (light) listOf(Color(0xFFF1FBF3), Color(0xFFDFF4E5), Color(0xFFF4FBF0))
            else listOf(Color(0xFF0A130F), Color(0xFF13251A), Color(0xFF09110C))
            5 -> if (light) listOf(Color(0xFFF6F1FF), Color(0xFFEBE1FF), Color(0xFFFAF3FF))
            else listOf(Color(0xFF120E20), Color(0xFF21183E), Color(0xFF110D1C))
            6 -> if (light) listOf(Color(0xFFF7F8FA), Color(0xFFECEFF4), Color(0xFFF7F8FA))
            else listOf(Color(0xFF0F1114), Color(0xFF181C21), Color(0xFF0B0D0F))
            else -> null
        }

        /** 与渐变预设配套的光晕双色；0 表示跟随主题。 */
        fun presetGlow(style: Int, light: Boolean): Pair<Color, Color>? = when (style) {
            1 -> Color(0xFF5EEAD4) to Color(0xFFA78BFA)
            2 -> Color(0xFFF59E0B) to Color(0xFFFB7185)
            3 -> Color(0xFF38BDF8) to Color(0xFF6366F1)
            4 -> Color(0xFF34D399) to Color(0xFF84CC16)
            5 -> Color(0xFFA78BFA) to Color(0xFFF472B6)
            6 -> Color(0xFF94A3B8) to Color(0xFFE2E8F0)
            else -> null
        }

        /** 预设名称（与 [gradientPreset] 下标对应）。 */
        val gradientNames: List<String> = listOf("跟随主题", "极光", "暖砂", "深海", "森野", "紫雾", "灰阶")

        private const val PREFS = "focus_guard_appearance"

        fun load(context: Context): Appearance {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val legacy = context.getSharedPreferences("focus_guard_settings", Context.MODE_PRIVATE)
            // 液态玻璃 v2 配方（2026-12）：旧默认偏"果冻"且太透，一次性切到更克制的推荐值；
            // 用户之后仍可用滑杆自行调回。
            if (!p.getBoolean("liquid_v2", false)) {
                p.edit()
                    .putInt("card_border", 30)
                    .putInt("liquid_refraction_height", 14)
                    .putInt("liquid_refraction", 40)
                    .putInt("liquid_blur", 12)
                    .putInt("card_opacity", 88)
                    .putInt("bar_opacity", 86)
                    .putInt("liquid_highlight", 35)
                    .putInt("liquid_depth", 20)
                    .putBoolean("liquid_depth_effect", false)
                    .putBoolean("liquid_dispersion", false)
                    .putInt("liquid_saturation", 105)
                    .putBoolean("liquid_v2", true)
                    .apply()
            }
            // 液态玻璃 v3：按官方比例（lens 2×高度、高光/阴影可见）+ Android 10 软件磨砂
            if (!p.getBoolean("liquid_v3", false)) {
                p.edit()
                    .putInt("card_border", 40)
                    .putInt("liquid_refraction_height", 18)
                    .putInt("liquid_refraction", 80)
                    .putInt("liquid_blur", 14)
                    .putInt("card_opacity", 84)
                    .putInt("bar_opacity", 84)
                    .putInt("liquid_highlight", 60)
                    .putInt("liquid_depth", 35)
                    .putBoolean("liquid_depth_effect", true)
                    .putInt("liquid_saturation", 135)
                    .putBoolean("liquid_v3", true)
                    .apply()
            }
            val d = Appearance()
            return Appearance(
                background = p.getInt("background", d.background),
                imageFile = p.getString("image_file", "") ?: "",
                imageBlur = p.getInt("image_blur", d.imageBlur),
                imageDim = p.getInt("image_dim", d.imageDim),
                // 迁移旧开关：bg_blur_enabled → glow
                glow = p.getBoolean("glow", legacy.getBoolean("bg_blur_enabled", true)),
                gradientStyle = p.getInt("gradient_style", d.gradientStyle),
                cardBorder = p.getInt("card_border", d.cardBorder),
                // 折射高度范围后来收窄到 8..28（原 8..40），旧存档可能越界，
                // 读入时夹紧，否则滑块会显示 40dp 但实际只生效 28dp
                liquidRefractionHeight = p.getInt(
                    "liquid_refraction_height", d.liquidRefractionHeight
                ).coerceIn(8, 28),
                liquidRefraction = p.getInt("liquid_refraction", d.liquidRefraction),
                liquidBlur = p.getInt("liquid_blur", d.liquidBlur),
                // 旧版曾存过 34–54 的圆形透镜 dp，平滑迁移回 85–105% 胶囊饱满度
                barOpacity = p.getInt("bar_opacity", d.barOpacity),
                liquidLensSize = p.getInt("liquid_lens_size", d.liquidLensSize).let { raw ->
                    if (raw < 80) 100 else raw.coerceIn(85, 105)
                },
                liquidHighlight = p.getInt("liquid_highlight", d.liquidHighlight),
                liquidDepth = p.getInt("liquid_depth", d.liquidDepth),
                liquidDepthEffect = p.getBoolean(
                    "liquid_depth_effect", d.liquidDepthEffect
                ),
                liquidDispersion = p.getBoolean(
                    "liquid_dispersion", d.liquidDispersion
                ),
                liquidSaturation = p.getInt("liquid_saturation", d.liquidSaturation),
                liquidBrightness = p.getInt("liquid_brightness", d.liquidBrightness),
                glowIntensity = p.getInt("glow_intensity", d.glowIntensity),
                glowMotion = p.getBoolean("glow_motion", d.glowMotion),
                cardStyle = p.getInt("card_style", d.cardStyle),
                cardOpacity = p.getInt("card_opacity", d.cardOpacity),
                corner = p.getInt("corner", d.corner),
                cornerDp = p.getInt(
                    "corner_dp",
                    when (p.getInt("corner", d.corner)) {
                        CORNER_SMALL -> 10
                        CORNER_LARGE -> 26
                        else -> 18
                    }
                ).coerceIn(6, 40),
                fontScale = p.getInt("font_scale", d.fontScale),
                // 迁移旧开关：lock_font_serif → lockFont
                lockFont = p.getInt(
                    "lock_font",
                    if (legacy.getBoolean("lock_font_serif", true)) FONT_SERIF else FONT_SANS
                ),
                showMotto = p.getBoolean("show_motto", d.showMotto),
                showClock = p.getBoolean("show_clock", d.showClock),
                motion = p.getBoolean("motion", d.motion)
            )
        }

        fun save(context: Context, a: Appearance) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("background", a.background)
                .putString("image_file", a.imageFile)
                .putInt("image_blur", a.imageBlur)
                .putInt("image_dim", a.imageDim)
                .putBoolean("glow", a.glow)
                .putInt("gradient_style", a.gradientStyle)
                .putInt("card_border", a.cardBorder)
                .putInt("liquid_refraction_height", a.liquidRefractionHeight)
                .putInt("liquid_refraction", a.liquidRefraction)
                .putInt("liquid_blur", a.liquidBlur)
                .putInt("liquid_lens_size", a.liquidLensSize)
                .putInt("bar_opacity", a.barOpacity)
                .putInt("liquid_highlight", a.liquidHighlight)
                .putInt("liquid_depth", a.liquidDepth)
                .putBoolean("liquid_depth_effect", a.liquidDepthEffect)
                .putBoolean("liquid_dispersion", a.liquidDispersion)
                .putInt("liquid_saturation", a.liquidSaturation)
                .putInt("liquid_brightness", a.liquidBrightness)
                .putInt("glow_intensity", a.glowIntensity)
                .putBoolean("glow_motion", a.glowMotion)
                .putInt("card_style", a.cardStyle)
                .putInt("card_opacity", a.cardOpacity)
                .putInt("corner", a.corner)
                .putInt("corner_dp", a.cornerDp)
                .putInt("font_scale", a.fontScale)
                .putInt("lock_font", a.lockFont)
                .putBoolean("show_motto", a.showMotto)
                .putBoolean("show_clock", a.showClock)
                .putBoolean("motion", a.motion)
                .apply()
        }
    }

    /** 卡片圆角（dp）：直接用滑动值，旧档位仅作迁移来源。 */
    val cardCorner: Int get() = cornerDp.coerceIn(6, 40)
}

/** 全局外观状态：任何页面读取 [value] 都会在设置修改后自动重组。 */
object AppearanceState {
    var value by mutableStateOf(Appearance())
        private set
    private var loaded = false

    private const val PICKER_PREFS = "focus_guard_picker"
    private const val KEY_PICKER_AT = "picker_opened_at"

    /**
     * 记录「刚打开过图片选择器」。
     *
     * 用途只有一个：如果进程在选图期间被系统杀掉，下次启动时
     * [com.focusguard.app.util.ExitDiagnostics] 能判断出"退出时正在选图"，
     * 而不是把那次退出当成普通崩溃。写入的是时间戳，返回后清除。
     */
    fun markPickerOpened(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PICKER_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_PICKER_AT, System.currentTimeMillis()).apply()
        }
    }

    fun clearPickerOpened(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PICKER_PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_PICKER_AT).apply()
        }
    }

    fun pickerOpenedAt(context: Context): Long = runCatching {
        context.applicationContext.getSharedPreferences(PICKER_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_PICKER_AT, 0L)
    }.getOrDefault(0L)

    fun get(context: Context): Appearance {
        if (!loaded) {
            value = Appearance.load(context.applicationContext)
            loaded = true
        }
        return value
    }

    /** 仅更新内存状态用于滑块拖动实时预览，不写磁盘。 */
    fun preview(transform: (Appearance) -> Appearance) {
        value = transform(value)
    }

    fun update(context: Context, transform: (Appearance) -> Appearance) {
        get(context)
        val next = transform(value)
        value = next
        Appearance.save(context.applicationContext, next)
    }

    /** 自定义背景图文件。 */
    fun imageFile(context: Context, a: Appearance = get(context)): java.io.File? {
        if (a.imageFile.isBlank()) return null
        val f = java.io.File(context.filesDir, a.imageFile)
        return f.takeIf { it.exists() }
    }

    /**
     * 导入用户选择的图片：等比缩放到长边 ≤ 2560px 后存入私有目录
     * （不保留原图，也不需要存储权限）。返回新文件名，失败返回 null。
     *
     * 注意：解码/缩放/压缩都很重，**调用方必须放到 IO 线程**，
     * 以前在主线程同步调用，大图会把应用卡到被系统杀掉（表现成"选图闪退"）。
     *
     * 画质优先：长边 2560 + PNG 无损保存（超大图才退回 JPEG 100），解码用 ARGB_8888，
     * 内存不足时才退回 RGB_565 重试，异常统一兜底。
     */
    fun importImage(context: Context, uri: android.net.Uri): String? = try {
        val resolver = context.contentResolver
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, bounds)
        }
        val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
        if (longEdge <= 0) {
            null
        } else {
            var sample = 1
            while (longEdge / sample > 2560) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            var bmp: android.graphics.Bitmap? = null
            try {
                bmp = try {
                    resolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, opts)
                    }
                } catch (oom: OutOfMemoryError) {
                    // 低内存设备：退回 RGB_565 再解一次，宁可损失色深也别导入失败
                    opts.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    resolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, opts)
                    }
                }
                if (bmp == null) {
                    null
                } else {
                    // 优先 PNG 无损保存：JPEG 即使 96 也会在渐变/文字边缘留下压缩痕迹，
                    // 用户反复反馈「传原图还是糊」多半来自这里。
                    // 超过 20MB（极少数高噪点大图）才退回 JPEG 100。
                    val stamp = System.currentTimeMillis()
                    val pngFile = java.io.File(context.filesDir, "custom_bg_$stamp.png")
                    val okPng = try {
                        java.io.FileOutputStream(pngFile).use {
                            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                        }
                    } catch (e: Throwable) {
                        false
                    }
                    var name = "custom_bg_$stamp.png"
                    var dest = pngFile
                    if (!okPng || pngFile.length() == 0L ||
                        pngFile.length() > 20L * 1024 * 1024
                    ) {
                        pngFile.delete()
                        name = "custom_bg_$stamp.jpg"
                        dest = java.io.File(context.filesDir, name)
                        val okJpg = try {
                            java.io.FileOutputStream(dest).use {
                                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 100, it)
                            }
                        } catch (e: Throwable) {
                            false
                        }
                        if (!okJpg) {
                            dest.delete()
                        }
                    }
                    // 先写新图再删旧图：写失败时保留原背景，不会出现"换图失败后背景全空"
                    if (dest.length() == 0L) {
                        dest.delete()
                        null
                    } else {
                        // 文件名带时间戳以让 Compose 重新解码
                        context.filesDir.listFiles { f ->
                            f.name.startsWith("custom_bg_") && f.name != name
                        }?.forEach { it.delete() }
                        name
                    }
                }
            } finally {
                bmp?.recycle()
            }
        }
    } catch (e: Throwable) {
        // 解码失败 / 图片损坏 / OOM 一律当作导入失败，绝不把异常抛到 UI 线程
        android.util.Log.w("Appearance", "导入背景图失败：${e.javaClass.simpleName} ${e.message}")
        null
    }
}
