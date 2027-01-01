package com.focusguard.app.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import com.focusguard.app.ui.kit.AppColors
import com.focusguard.app.ui.kit.AppTheme
import com.focusguard.app.ui.kit.AppUiKit
import com.focusguard.app.ui.kit.LocalAppUiKit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.atan2
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

/**
 * 全局背景抓取器。
 *
 * 由 [MainActivity] 在根布局创建并注入：背景层用 `Modifier.layerBackdrop`
 * 把「纯色/渐变/光晕/自定义图」录进一个离屏图层，液态玻璃卡片再用
 * `drawBackdrop` 采样这块背景做真实折射。为 null 时（锁机页、全屏提醒页等
 * 独立 Activity）自动退回纯绘制的近似效果。
 */
val LocalAppBackdrop = staticCompositionLocalOf<com.kyant.backdrop.Backdrop?> { null }

/** 液态底栏悬浮在页面内容上方时，顶层页面需要的底部留白高度（非液态模式或二级页为 0.dp）。 */
val LocalLiquidBottomBarPadding = staticCompositionLocalOf { 0.dp }

/** 当前是否处于「液态卡片 + 有背景图层」状态（可直接用 glassSurface）。 */
@Composable
fun isGlassActive(): Boolean {
    if (LocalAppUiKit.current != AppUiKit.FOCUS) return false
    val a = AppearanceState.get(LocalContext.current)
    return a.cardStyle == Appearance.CARD_LIQUID && LocalAppBackdrop.current != null
}

/**
 * 液态玻璃表面：给导航栏、顶部栏这类整块区域用。
 *
 * 与卡片同一套 backdrop 采样，但参数更偏"厚玻璃"：模糊更大、边缘折射更明显。
 * 只有在「卡片风格 = 液态」且存在背景图层时才生效，否则原样返回。
 */
@Composable
fun Modifier.glassSurface(
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.ui.graphics.RectangleShape,
    tint: Color = AppTheme.colors.surface,
    surfaceAlpha: Float? = null,
    blurRadius: Dp? = null,
    refractionHeight: Dp? = null,
    refractionAmount: Dp? = null
): Modifier {
    // 非原生主题由组件库自己绘制卡片/表面；这里不再叠加一层旧描边和背景，
    // 否则会与库卡片叠出双边框，也会把原生形状漏进库主题。
    if (LocalAppUiKit.current != AppUiKit.FOCUS) return this
    val a = AppearanceState.get(LocalContext.current)
    val backdrop = LocalAppBackdrop.current
    if (a.cardStyle != Appearance.CARD_LIQUID || backdrop == null) return this
    val isLight = AppTheme.colors.background.luminance() > 0.5f
    val t = liquidTuning(a, isLight)
    val blurDp = blurRadius ?: t.blur
    val refHeight = refractionHeight ?: t.refractionHeight
    val refAmount = refractionAmount ?: t.refractionAmount
    // 统一以「卡片不透明度」设置为准，保证首页卡片与设置页预览完全一致；
    // 各页面历史上写死的 surfaceAlpha 仅作占位保留，不再覆盖用户设置。
    val effectiveAlpha = t.cardSurfaceAlpha
    val surfaceBase = if (isLight) Color(0xFFFAFAFA) else tint

    // ── Android 12 以下：库的 blur / lens / colorControls 全部被 API 门控跳过 ──
    // 只剩半透明底色会变成"白蒙版"。这里用预模糊的背景位图按位置裁剪绘制 + 亮边 + 投影，
    // 做出真正的磨砂玻璃观感（API 31/33+ 才走真正的 backdrop 效果）。
    if (android.os.Build.VERSION.SDK_INT < 31) {
        val blur = LocalGlassBlur.current
        if (blur != null) {
            var pos by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
            return this
                .onGloballyPositioned { pos = it.positionInRoot() }
                .then(
                    if (t.depth > 0f) {
                        Modifier.shadow(
                            elevation = (6f + 10f * t.depth).dp,
                            shape = shape,
                            clip = false
                        )
                    } else {
                        Modifier
                    }
                )
                .clip(shape)
                .drawBehind {
                    val sc = blur.scale
                    val iw = blur.image.width
                    val ih = blur.image.height
                    // 折射模拟：按「折射强度」把源区域向内收一点 → 卡片里的背景轻微放大（凸透镜感）
                    val zoom = 1f + (a.liquidRefraction.coerceIn(0, 100) / 100f) * 0.08f
                    val halfW = (size.width / 2f) / sc / zoom
                    val halfH = (size.height / 2f) / sc / zoom
                    val cx = (pos.x + size.width / 2f) / sc
                    val cy = (pos.y + size.height / 2f) / sc
                    val srcXf = (cx - halfW).coerceIn(0f, (iw - 1).toFloat())
                    val srcYf = (cy - halfH).coerceIn(0f, (ih - 1).toFloat())
                    val srcX = srcXf.toInt()
                    val srcY = srcYf.toInt()
                    val srcW = (halfW * 2f).toInt().coerceIn(1, (iw - srcX).coerceAtLeast(1))
                    val srcH = (halfH * 2f).toInt().coerceIn(1, (ih - srcY).coerceAtLeast(1))
                    drawImage(
                        image = blur.image,
                        srcOffset = androidx.compose.ui.unit.IntOffset(srcX, srcY),
                        srcSize = androidx.compose.ui.unit.IntSize(srcW, srcH),
                        dstOffset = androidx.compose.ui.unit.IntOffset(0, 0),
                        dstSize = androidx.compose.ui.unit.IntSize(
                            size.width.toInt().coerceAtLeast(1),
                            size.height.toInt().coerceAtLeast(1)
                        ),
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low
                    )
                    // ── 边缘折射带：边缘窄带里的背景放大并内收，模拟玻璃边缘的弯折 ──
                    val outline = shape.createOutline(size, layoutDirection, this)
                    val corner = (outline as? androidx.compose.ui.graphics.Outline.Rounded)
                        ?.roundRect?.topLeftCornerRadius?.x ?: 0f
                    val lensH = (t.refractionHeight.toPx() *
                        (0.6f + 0.8f * (a.liquidRefraction.coerceIn(0, 100) / 100f)))
                        .coerceAtMost(minOf(size.width, size.height) * 0.30f)
                        .coerceAtLeast(2f)
                    if (lensH > 2f) {
                        val outer = androidx.compose.ui.graphics.Path().apply {
                            addRoundRect(
                                androidx.compose.ui.geometry.RoundRect(
                                    0f, 0f, size.width, size.height,
                                    androidx.compose.ui.geometry.CornerRadius(corner)
                                )
                            )
                        }
                        val inner = androidx.compose.ui.graphics.Path().apply {
                            addRoundRect(
                                androidx.compose.ui.geometry.RoundRect(
                                    lensH, lensH,
                                    size.width - lensH, size.height - lensH,
                                    androidx.compose.ui.geometry.CornerRadius(
                                        (corner - lensH).coerceAtLeast(1f)
                                    )
                                )
                            )
                        }
                        val band = androidx.compose.ui.graphics.Path().apply {
                            op(
                                outer, inner,
                                androidx.compose.ui.graphics.PathOperation.Difference
                            )
                        }
                        clipPath(band) {
                            val insetX = (size.width / sc) * 0.12f
                            val insetY = (size.height / sc) * 0.12f
                            val bX = (srcXf + insetX).toInt().coerceIn(0, (iw - 1).coerceAtLeast(0))
                            val bY = (srcYf + insetY).toInt().coerceIn(0, (ih - 1).coerceAtLeast(0))
                            val bW = (srcW - insetX * 2f).toInt().coerceAtLeast(1)
                                .coerceAtMost((iw - bX).coerceAtLeast(1))
                            val bH = (srcH - insetY * 2f).toInt().coerceAtLeast(1)
                                .coerceAtMost((ih - bY).coerceAtLeast(1))
                            drawImage(
                                image = blur.image,
                                srcOffset = androidx.compose.ui.unit.IntOffset(bX, bY),
                                srcSize = androidx.compose.ui.unit.IntSize(bW, bH),
                                dstOffset = androidx.compose.ui.unit.IntOffset(0, 0),
                                dstSize = androidx.compose.ui.unit.IntSize(
                                    size.width.toInt().coerceAtLeast(1),
                                    size.height.toInt().coerceAtLeast(1)
                                ),
                                filterQuality = androidx.compose.ui.graphics.FilterQuality.Low
                            )
                        }
                    }

                    // 半透明底色（保证文字对比度）
                    drawRect(surfaceBase.copy(alpha = effectiveAlpha.coerceIn(0f, 0.82f)))
                    // 顶部到下方的高光渐变 → "玻璃厚度"
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.30f),
                                Color.White.copy(alpha = 0.06f),
                                Color.Transparent
                            )
                        )
                    )
                    // 斜向反光
                    drawRect(
                        androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = 0.16f),
                                Color.Transparent,
                                Color.White.copy(alpha = 0.05f)
                            ),
                            start = androidx.compose.ui.geometry.Offset.Zero,
                            end = androidx.compose.ui.geometry.Offset(size.width, size.height)
                        )
                    )
                    // 底部内阴影：玻璃厚度/下沉感
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.06f + 0.12f * t.depth)
                            )
                        )
                    )
                }
                .then(
                    if (t.highlight > 0f && t.borderStrength > 0f) {
                        Modifier.drawWithContent {
                            drawContent()
                            val outline = shape.createOutline(
                                size,
                                layoutDirection,
                                this
                            )
                            val path = androidx.compose.ui.graphics.Path()
                            when (outline) {
                                is androidx.compose.ui.graphics.Outline.Rounded ->
                                    path.addRoundRect(outline.roundRect)
                                is androidx.compose.ui.graphics.Outline.Rectangle ->
                                    path.addRect(outline.rect)
                                is androidx.compose.ui.graphics.Outline.Generic ->
                                    path.addPath(outline.path)
                                else -> {}
                            }
                            // 亮边（玻璃边缘）
                            drawPath(
                                path = path,
                                color = Color.White.copy(
                                    alpha = (0.35f + 0.45f * t.highlight * t.borderStrength)
                                        .coerceAtMost(0.9f)
                                ),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(
                                    width = (1.0f + 1.2f * t.highlight * t.borderStrength).dp.toPx()
                                )
                            )
                            // 内阴影（底边厚度感）
                            drawPath(
                                path = path,
                                color = Color.Black.copy(alpha = 0.10f + 0.15f * t.depth),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(
                                    width = (2.4f * t.depth + 1f).dp.toPx()
                                )
                            )
                        }
                    } else {
                        Modifier
                    }
                )
        }
        // 没有拿到模糊背景：退回半透明纯色
        return this.clip(shape).background(tint.copy(alpha = 0.55f))
    }

    return this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            if (blurDp > 0.dp) blur(blurDp.toPx())
            if (t.saturation != 1f || t.brightness != 0f) {
                colorControls(brightness = t.brightness, saturation = t.saturation)
            }
            if (a.liquidRefraction > 0) {
                lens(
                    refHeight.toPx(),
                    refAmount.toPx(),
                    depthEffect = t.depthEffect,
                    chromaticAberration = t.dispersion
                )
            }
        },
        highlight = if (t.highlight <= 0f || t.borderStrength <= 0f) {
            null
        } else {
            {
                com.kyant.backdrop.highlight.Highlight(
                    width = (1.0f + 1.4f * t.highlight * t.borderStrength).dp,
                    alpha = (0.55f + 0.35f * t.highlight * (0.4f + 0.6f * t.borderStrength))
                        .coerceAtMost(0.95f)
                )
            }
        },
        shadow = if (t.depth <= 0f) {
            null
        } else {
            {
                Shadow(
                    radius = (10f + 16f * t.depth).dp,
                    alpha = 0.12f + 0.16f * t.depth
                )
            }
        },
        innerShadow = if (t.depth <= 0f) {
            null
        } else {
            {
                InnerShadow(
                    radius = (2f + 4f * t.depth).dp,
                    alpha = 0.12f + 0.20f * t.depth
                )
            }
        },
        onDrawSurface = {
            drawRect(surfaceBase.copy(alpha = effectiveAlpha))
        }
    )
}

/** 弹窗容器色：液态模式下透明，由 [liquidPanel] 画玻璃背景。 */
@Composable
fun dialogGlassColor(fallback: Color): Color =
    if (isGlassActive()) Color.Transparent else fallback

/**
 * 弹窗用的液态玻璃面板。
 *
 * 弹窗是独立 Window，采样不到主界面背景图层；如果做成半透明，
 * 会把后面的正文文字一起透出来，直接影响阅读。所以这里只保留玻璃的
 * 「高光 + 弯折描边」质感，底色提高到接近不透明，保证文字清晰。
 */
@Composable
fun Modifier.liquidPanel(
    shape: androidx.compose.ui.graphics.Shape,
    tint: Color = AppTheme.colors.surface
): Modifier {
    if (LocalAppUiKit.current != AppUiKit.FOCUS) return this
    val a = AppearanceState.get(LocalContext.current)
    if (a.cardStyle != Appearance.CARD_LIQUID) return this
    val strength = a.cardBorder.coerceIn(0, 100) / 100f
    return this
        .clip(shape)
        .background(
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.05f).compositeOver(tint.copy(alpha = 0.985f)),
                    tint.copy(alpha = 0.985f),
                    Color.White.copy(alpha = 0.02f).compositeOver(tint.copy(alpha = 0.985f))
                )
            )
        )
        // 斜向高光：不透明底上也能看出玻璃质感
        .background(
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.10f),
                    Color.Transparent,
                    Color.White.copy(alpha = 0.03f)
                )
            )
        )
        .border(
            if (strength <= 0f) 0.dp else 0.5.dp,
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.30f * strength),
                    AppTheme.colors.outline.copy(alpha = 0.12f * strength),
                    Color.White.copy(alpha = 0.05f * strength)
                )
            ),
            shape
        )
}

/** 颜色叠加（把半透明白叠到底色上，避免弹窗透出后方文字）。 */
private fun Color.compositeOver(background: Color): Color {
    val a = alpha
    if (a >= 1f) return this
    val outA = a + background.alpha * (1f - a)
    if (outA <= 0f) return Color.Transparent
    return Color(
        red = (red * a + background.red * background.alpha * (1f - a)) / outA,
        green = (green * a + background.green * background.alpha * (1f - a)) / outA,
        blue = (blue * a + background.blue * background.alpha * (1f - a)) / outA,
        alpha = outA
    )
}

/** 液态玻璃一组可调参数（统一从外观设置换算，对齐 Kyant0 官方光学标准）。 */
internal data class LiquidTuning(
    val blur: Dp,
    val barBlur: Dp,
    val refractionHeight: Dp,
    val refractionAmount: Dp,
    val highlight: Float,
    val borderStrength: Float,
    val depth: Float,
    val saturation: Float,
    val brightness: Float,
    val depthEffect: Boolean,
    val dispersion: Boolean,
    val cardSurfaceAlpha: Float,
    val barSurfaceAlpha: Float,
    val pillScalePercent: Int
)

internal fun liquidTuning(a: Appearance, isLight: Boolean = false): LiquidTuning {
    // 折射高度必须限幅：官方 lens(24,48) 是给 68dp 窄元素用的，
    // 把 2~2.8 倍的折射量套到整页大卡片上，会连正文一起卷曲 —— 那就是「果冻」。
    // 真正的液态玻璃只有**边缘窄带**弯折，中心保持平直。
    val h = a.liquidRefractionHeight.coerceIn(8, 28).dp
    val border = a.cardBorder.coerceIn(0, 100) / 100f
    val n = (a.cardOpacity.coerceIn(40, 100) - 40f) / 60f
    // 表面厚度取官方区间（0.4~0.6 之间）：太薄会在亮背景上"消失"只剩描边，
    // 太厚又变成毛玻璃。默认 78% ≈ 0.42（浅色）/ 0.36（深色）。
    val cardAlpha = if (isLight) 0.08f + n * 0.42f else 0.06f + n * 0.36f
    // 底栏单独给更高的基底，且**独立可调**：它横跨在滚动内容上，
    // 太透会显得"糊"、字也压不住。卡片仍保持通透（边缘折射要能看见）。
    val nb = (a.barOpacity.coerceIn(40, 100) - 40f) / 60f
    val barAlpha = if (isLight) 0.34f + nb * 0.40f else 0.32f + nb * 0.40f
    return LiquidTuning(
        // 官方示例：对话框 blur 16dp(亮)/8dp(暗)、lens(24dp, 48dp=2×高度)
        blur = (a.liquidBlur.coerceIn(0, 24) * (if (isLight) 0.9f else 0.6f)).dp,
        barBlur = (a.liquidBlur.coerceIn(0, 24) * 1.00f).dp,
        refractionHeight = h,
        // 折射量按高度换算：100% ≈ 2× 高度（官方 lens(24,48)）；之前只有 0.5×，几乎看不出弯折
        refractionAmount = h * (0.8f + a.liquidRefraction.coerceIn(0, 100) / 100f * 1.2f),
        highlight = if (border <= 0f || a.liquidHighlight <= 0) {
            0f
        } else {
            a.liquidHighlight.coerceIn(0, 100) / 100f
        },
        borderStrength = border,
        depth = a.liquidDepth.coerceIn(0, 100) / 100f,
        saturation = a.liquidSaturation.coerceIn(80, 160) / 100f,
        brightness = a.liquidBrightness.coerceIn(-30, 30) / 100f + (if (isLight) 0.08f else 0f),
        depthEffect = a.liquidDepthEffect,
        dispersion = a.liquidDispersion,
        cardSurfaceAlpha = cardAlpha,
        barSurfaceAlpha = barAlpha,
        pillScalePercent = if (a.liquidLensSize < 80) 100 else a.liquidLensSize.coerceIn(85, 105)
    )
}

/**
 * 纸墨时间统一卡片样式（DESIGN.md §3.4 + 玻璃材质）：
 * 半透明容器 + 细边框（无 Material 阴影），配合页面背景光斑呈现高级材质感。
 */
/**
 * 全局卡片形状：跟随「外观 → 卡片 → 圆角」的滑动值。
 *
 * 之前各页面各自写死 RoundedCornerShape(12.dp/20.dp…)，设置里的圆角滑块
 * 只影响 inkCard 的默认值，所以用户拖了完全看不出来。
 * 卡片类容器统一改用这个函数，圆角就真的全局可调了。
 */
@Composable
fun appCardShape(): androidx.compose.ui.graphics.Shape = when (LocalAppUiKit.current) {
    // 原生主题读“外观 → 圆角”；另外两套必须用自己的圆角，不能跟着原生设置变。
    AppUiKit.FOCUS -> androidx.compose.foundation.shape.RoundedCornerShape(
        AppearanceState.get(androidx.compose.ui.platform.LocalContext.current).cardCorner.dp
    )
    AppUiKit.MOCHI -> MochiTheme.shapes.large
    AppUiKit.MIUIX -> androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
}

@Composable
fun Modifier.inkCard(
    container: Color? = null,
    corner: Dp? = null,
    borderColor: Color? = null
): Modifier {
    val scheme = AppTheme.colors
    if (LocalAppUiKit.current != AppUiKit.FOCUS) {
        val kit = LocalAppUiKit.current
        val shape = RoundedCornerShape(
            when (kit) {
                AppUiKit.MOCHI -> 26.dp
                else -> 16.dp
            }
        )
        return this
            .clip(shape)
            .background(container ?: if (kit == AppUiKit.MOCHI) MochiDefaults.groupedContainer() else scheme.surfaceContainer)
    }
    val a = AppearanceState.get(LocalContext.current)
    val shape = RoundedCornerShape(corner ?: a.cardCorner.dp)
    if (a.cardStyle == Appearance.CARD_LIQUID) {
        val backdrop = LocalAppBackdrop.current
        if (backdrop != null) {
            val isLight = scheme.background.luminance() > 0.5f
            val t = liquidTuning(a, isLight)
            val surface = container ?: if (isLight) Color(0xFFFFFFFF) else scheme.surface
            val hasRefraction = a.liquidRefraction > 0
            val m = this
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        if (t.blur > 0.dp) blur(t.blur.toPx())
                        if (t.saturation != 1f || t.brightness != 0f) {
                            colorControls(
                                brightness = t.brightness,
                                saturation = t.saturation
                            )
                        }
                        if (hasRefraction) {
                            lens(
                                t.refractionHeight.toPx(),
                                t.refractionAmount.toPx(),
                                depthEffect = t.depthEffect,
                                chromaticAberration = t.dispersion
                            )
                        }
                    },
                    highlight = if (t.highlight <= 0f || t.borderStrength <= 0f) {
                        null
                    } else {
                        {
                            com.kyant.backdrop.highlight.Highlight(
                                width = (0.4f + 0.5f * t.highlight * t.borderStrength).dp,
                                alpha = (0.30f + 0.65f * t.highlight * (0.4f + 0.6f * t.borderStrength))
                                    .coerceAtMost(0.95f)
                            )
                        }
                    },
                    shadow = if (t.depth <= 0f) {
                        null
                    } else {
                        {
                            Shadow(
                                radius = (6f + 16f * t.depth).dp,
                                offset = DpOffset(0.dp, (2f + 4f * t.depth).dp),
                                alpha = (if (isLight) 0.16f else 0.32f) * t.depth
                            )
                        }
                    },
                    innerShadow = if (t.depth <= 0f) {
                        null
                    } else {
                        {
                            InnerShadow(
                                radius = (3f + 8f * t.depth).dp,
                                color = if (isLight) {
                                    Color.White.copy(alpha = 0.45f)
                                } else {
                                    Color.Black.copy(alpha = 0.22f)
                                },
                                alpha = 0.55f * t.depth
                            )
                        }
                    },
                    onDrawSurface = {
                        drawRect(surface.copy(alpha = t.cardSurfaceAlpha))
                        if (t.depth > 0f) {
                            // 顶部亮边 + 底部暗边：在亮背景上界定玻璃轮廓，
                            // 否则白玻璃会"融进"背景只剩一圈描边
                            drawRect(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.White.copy(
                                            alpha = (if (isLight) 0.30f else 0.10f) * t.depth
                                        ),
                                        Color.Transparent
                                    ),
                                    endY = size.height * 0.38f
                                )
                            )
                            drawRect(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Transparent,
                                        Color.Black.copy(
                                            alpha = (if (isLight) 0.10f else 0.16f) * t.depth
                                        )
                                    ),
                                    startY = size.height * 0.66f
                                )
                            )
                        }
                    }
                )
            return m
        }
        return this.liquidGlass(
            shape = shape,
            scheme = scheme,
            opacity = a.cardOpacity.coerceIn(40, 100) / 100f,
            borderStrength = a.cardBorder / 100f
        )
    }
    val fill = container ?: when (a.cardStyle) {
        Appearance.CARD_SOLID -> scheme.surfaceVariant
        Appearance.CARD_OUTLINE -> Color.Transparent
        else -> scheme.surfaceVariant.copy(alpha = a.cardOpacity.coerceIn(40, 100) / 100f)
    }
    val stroke = borderColor ?: when (a.cardStyle) {
        Appearance.CARD_OUTLINE -> scheme.outline.copy(alpha = (a.cardBorder / 70f).coerceIn(0f, 1f))
        Appearance.CARD_SOLID -> scheme.outline.copy(alpha = (a.cardBorder / 100f * 0.55f).coerceIn(0f, 1f))
        else -> scheme.outline.copy(alpha = (a.cardBorder / 100f * 0.9f).coerceIn(0f, 1f))
    }
    return this.clip(shape).background(fill).border(1.dp, stroke, shape)
}

/**
 * 液态玻璃卡片：参考 AndroidLiquidGlass 的观感，用纯绘制近似实现。
 *
 * 真·折射需要把背景重绘到离屏图层再上着色器，而全屏 RenderEffect 在部分
 * Mali/Adreno 机型上会原生崩溃（见 [ImageBackground] 的注释），因此这里用
 * 稳定且零依赖的做法：高光渐变填充 + 双色渐变描边 + 左上/右下两处折射光斑。
 */
private fun Modifier.liquidGlass(
    shape: androidx.compose.ui.graphics.Shape,
    scheme: AppColors,
    opacity: Float,
    borderStrength: Float
): Modifier {
    val base = scheme.surfaceVariant
    val fill = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = 0.18f),
            base.copy(alpha = (opacity * 0.62f).coerceIn(0.18f, 0.72f)),
            Color.White.copy(alpha = 0.04f)
        )
    )
    // 上亮、下暗、再回亮的描边，模拟玻璃边缘的光线弯折
    val rim = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = 0.55f),
            scheme.outline.copy(alpha = 0.10f + borderStrength * 0.35f),
            Color.White.copy(alpha = 0.10f)
        )
    )
    return this
        .clip(shape)
        .background(fill)
        .border(1.dp, rim, shape)
        .drawWithContent {
            drawContent()
            // 左上主高光
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.16f, 0f),
                    radius = size.width * 0.8f
                )
            )
            // 右下折射亮带
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.06f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width, size.height),
                    radius = size.width
                )
            )
        }
}

/**
 * 全局背景层：按 [Appearance.background] 绘制纯色 / 渐变 / 网格光斑 / 自定义图片，
 * 再按需叠加流光光晕。光晕用 Canvas 径向渐变绘制，不依赖 RenderEffect，
 * Android 8+ 全版本都能看到（旧实现在 Android 12 以下直接 return，
 * 且开关只在首次组合时读取一次，所以「开启不起作用」）。
 */
@Composable
fun AppBackground(
    modifier: Modifier = Modifier,
    accent: Color = AppTheme.colors.primary,
    secondary: Color = AppTheme.colors.tertiary,
    base: Color = AppTheme.colors.background,
    surface: Color = AppTheme.colors.surface
) {
    if (LocalAppUiKit.current != AppUiKit.FOCUS) {
        val kit = LocalAppUiKit.current
        val pageBase = when (kit) {
            AppUiKit.MOCHI -> MochiDefaults.groupedBackground()
            else -> base
        }
        Box(modifier.fillMaxSize().background(pageBase))
        return
    }
    val context = LocalContext.current
    val a = AppearanceState.get(context)
    // 渐变/光晕配色：预设优先，否则跟随主题色。
    // 浅色主题传同一下标会拿到浅色变体，避免"换配色后白字看不清"。
    val isLight = base.luminance() > 0.5f
    val presetGradient = Appearance.gradientPreset(a.gradientStyle, isLight)
    val presetGlow = Appearance.presetGlow(a.gradientStyle, isLight)
    val glowA = presetGlow?.first ?: accent
    val glowB = presetGlow?.second ?: secondary
    Box(modifier) {
        when (a.background) {
            Appearance.BG_SOLID -> Box(Modifier.fillMaxSize().background(base))
            Appearance.BG_MESH -> MeshBackground(base, surface, accent, secondary)
            Appearance.BG_IMAGE -> ImageBackground(a, base)
            else -> Box(
                Modifier.fillMaxSize().background(
                    if (presetGradient != null) Brush.verticalGradient(presetGradient)
                    else Brush.verticalGradient(
                        listOf(lerp(base, accent, 0.06f), base, lerp(base, secondary, 0.05f))
                    )
                )
            )
        }
        if (a.glow) GlowLayer(glowA, glowB, a.glowIntensity / 100f, a.glowMotion && a.motion)
    }
}

/** 兼容旧调用名。 */
@Composable
fun AmbientGlow(
    accent: Color = AppTheme.colors.primary,
    modifier: Modifier = Modifier,
    secondary: Color = AppTheme.colors.tertiary
) = AppBackground(modifier, accent, secondary)

@Composable
private fun GlowLayer(accent: Color, secondary: Color, intensity: Float, moving: Boolean) {
    val on = moving && animationsEnabled()
    val drift = if (on) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "glow").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.tween(14_000, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                androidx.compose.animation.core.RepeatMode.Reverse
            ),
            label = "drift"
        ).value
    } else 0.5f
    val k = intensity.coerceIn(0.1f, 1f)
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        fun glow(c: Color, cx: Float, cy: Float, r: Float, alpha: Float) {
            val center = androidx.compose.ui.geometry.Offset(cx, cy)
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(c.copy(alpha = alpha), c.copy(alpha = alpha * 0.35f), Color.Transparent),
                    center = center,
                    radius = r
                ),
                radius = r,
                center = center
            )
        }
        glow(accent, w * (0.82f + 0.12f * drift), h * (0.06f + 0.08f * drift), w * 0.85f, 0.42f * k)
        glow(secondary, w * (0.10f - 0.08f * drift), h * (0.78f - 0.10f * drift), w * 0.80f, 0.34f * k)
        glow(lerp(accent, secondary, 0.5f), w * (0.5f + 0.15f * (drift - 0.5f)), h * 0.45f, w * 0.55f, 0.12f * k)
    }
}

/** 网格光斑：四角多色柔光，适合偏爱浓郁色彩的用户。 */
@Composable
private fun MeshBackground(base: Color, surface: Color, accent: Color, secondary: Color) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        drawRect(base)
        val w = size.width
        val h = size.height
        val spots = listOf(
            Triple(lerp(accent, surface, 0.35f), androidx.compose.ui.geometry.Offset(0f, 0f), 0.55f),
            Triple(lerp(secondary, surface, 0.35f), androidx.compose.ui.geometry.Offset(w, h * 0.35f), 0.50f),
            Triple(lerp(accent, secondary, 0.5f), androidx.compose.ui.geometry.Offset(w * 0.2f, h), 0.45f),
            Triple(lerp(surface, accent, 0.25f), androidx.compose.ui.geometry.Offset(w, h), 0.40f)
        )
        spots.forEach { (c, center, a) ->
            val r = maxOf(w, h) * 0.75f
            drawCircle(
                brush = Brush.radialGradient(listOf(c.copy(alpha = a), Color.Transparent), center = center, radius = r),
                radius = r,
                center = center
            )
        }
    }
}

/** 自定义图片背景：居中裁切 + 可选模糊 + 主题色遮罩（保证文字可读）。 */
@Composable
fun ImageBackground(a: Appearance, base: Color) {
    val context = LocalContext.current
    val file = AppearanceState.imageFile(context, a)
    // 关键：自定义背景图**不能在主线程整图解码**。
    // 原来在 remember 里直接 decodeFile（2160 长边 ≈ 几十 MB），低端机上会把主线程卡住，
    // 表现为「主界面打开就闪退且没有任何日志」——安全模式页不画背景图，所以它能正常打开。
    // 现在：放到 IO 线程解码 + 降采样一档，解码失败就退回纯色/渐变背景（绝不阻塞、绝不崩）。
    val bitmapState = remember(a.imageFile, a.imageBlur) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(a.imageFile, a.imageBlur) {
        bitmapState.value = null
        val f = file ?: return@LaunchedEffect
        // 模糊不再用 Modifier.blur（RenderEffect）：部分 Mali/Adreno 机型对全屏
        // RenderEffect 会直接原生崩溃（无 Java 堆栈），表现就是"设完背景图就闪退"。
        // 改为按模糊强度降采样后放大绘制：视觉接近模糊，且完全走 CPU/常规绘制。
        val blurOn = a.imageBlur > 0
        // 模糊不再靠 inSampleSize 粗粒度降采样（1/2、1/4 跳档），
        // 而是整图解码后按模糊值连续缩小再放大：
        // 模糊值只影响观感，不会把原图固定压成某个低分辨率。
        // 滑动调节时先 debounce，避免每移动 1dp 就重解码一次大图。
        if (blurOn) kotlinx.coroutines.delay(120)
        bitmapState.value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val opts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = 1
                    inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
                }
                var bmp = try {
                    android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
                } catch (oom: OutOfMemoryError) {
                    // 低内存机型：退回 RGB_565，宁可少点色深也别白屏
                    opts.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
                }
                if (bmp != null && blurOn) {
                    // 缩到约 720 宽后做三次盒式模糊，再交给 Compose 平滑放大：
                    // 这样是连续的朦胧感，不是把原图降采样后放大的马赛克方块。
                    val targetW = 720.coerceAtMost(bmp.width)
                    val targetH = (bmp.height * (targetW.toFloat() / bmp.width))
                        .toInt().coerceAtLeast(1)
                    val small = android.graphics.Bitmap.createScaledBitmap(
                        bmp, targetW, targetH, true
                    )
                    if (small !== bmp) bmp.recycle()
                    bmp = com.focusguard.app.util.FastBlur.blur(
                        small,
                        (a.imageBlur * 0.55f).toInt().coerceIn(1, 24)
                    )
                }
                bmp?.asImageBitmap()
            }.getOrNull()
        }
    }
    val bitmap = bitmapState.value
    Box(Modifier.fillMaxSize().background(base)) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                modifier = Modifier.fillMaxSize()
            )
            Box(Modifier.fillMaxSize().background(base.copy(alpha = a.imageDim.coerceIn(0, 90) / 100f)))
        }
    }
}

/** 系统「动画时长缩放」是否开启（为 0 时所有装饰动画跳过，见 DESIGN.md §3.5）。 */
@Composable
fun animationsEnabled(): Boolean {
    val context = LocalContext.current
    val systemEnabled = remember(context) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }
    if (LocalAppUiKit.current != AppUiKit.FOCUS) return systemEnabled
    if (!AppearanceState.get(context).motion) return false
    return systemEnabled
}

/**
 * 液态弹性按压：按下压扁到 [pressedScale]，松手用低阻尼弹簧回弹并轻微过冲，
 * 形成液体那种「捏一下弹回来」的手感。不消费事件，可叠加在任意 clickable/Button 上。
 */
fun Modifier.liquidPress(
    enabled: Boolean = true,
    pressedScale: Float = 0.93f
): Modifier = composed {
    val anim = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val bouncy = spring<Float>(dampingRatio = 0.32f, stiffness = Spring.StiffnessMedium)
    this
        .graphicsLayer {
            scaleX = anim.value
            scaleY = anim.value
        }
        .pointerInput(enabled, pressedScale) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                scope.launch {
                    anim.animateTo(pressedScale, spring(0.9f, 1200f))
                }
                waitForUpOrCancellation()
                scope.launch { anim.animateTo(1f, bouncy) }
            }
        }
}

/**
 * 按压回弹：按下缩到 [pressedScale]，松手弹簧回弹（低阻尼，带轻微过冲的弹性）。
 * 传入与 clickable / Button 共用的 [interactionSource] 才能感知按压。
 */
/**
 * 液态弹性按压：按住轻微压扁、松手清脆回弹。
 *
 * 刻意**不做位移与各向异性拉伸**：
 * 位移跟随（translation + 横向拉伸/纵向压扁）只适合「按钮本身就是那块玻璃」的
 * [com.focusguard.app.ui.liquid.LiquidButton]；套在普通 Material 按钮上会看到
 * 按钮整体挪位、文字重影，手感像橡皮糖。这里只做等比缩放，位置纹丝不动。
 *
 * 全程不消费触摸事件，可安全叠加在任意 Button / clickable 上。
 */
fun Modifier.liquidElastic(
    enabled: Boolean = true,
    pressedScale: Float = 0.97f
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val anim = remember { Animatable(1f) }
    val on = animationsEnabled()
    this
        .graphicsLayer {
            scaleX = anim.value
            scaleY = anim.value
        }
        .pointerInput(enabled, on) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                if (!on) return@awaitEachGesture
                // 压下要快而稳（高刚度、近临界阻尼），不能"软下去"
                scope.launch { anim.animateTo(pressedScale, spring(0.92f, 2000f)) }
                waitForUpOrCancellation()
                // 回弹允许一点点过冲（0.62），有"回正"的弹性但不摇晃
                scope.launch { anim.animateTo(1f, spring(0.62f, 900f)) }
            }
        }
}

fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.94f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val on = animationsEnabled()
    val scale by animateFloatAsState(
        targetValue = if (pressed && on) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.32f, stiffness = Spring.StiffnessMedium),
        label = "pressScale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Material Card 的统一容器色（跟随外观设置：玻璃 / 实色 / 描边 + 不透明度）。 */
@Composable
fun cardContainer(): Color {
    val scheme = AppTheme.colors
    if (LocalAppUiKit.current != AppUiKit.FOCUS) {
        return when (LocalAppUiKit.current) {
            AppUiKit.MOCHI -> MochiDefaults.groupedContainer()
            else -> scheme.surfaceContainer
        }
    }
    val a = AppearanceState.get(LocalContext.current)
    return when (a.cardStyle) {
        Appearance.CARD_SOLID -> scheme.surfaceVariant
        Appearance.CARD_OUTLINE -> scheme.surface.copy(alpha = 0.35f)
        Appearance.CARD_LIQUID -> scheme.surfaceVariant.copy(
            alpha = (a.cardOpacity.coerceIn(40, 100) / 100f) * 0.62f
        )
        else -> scheme.surfaceVariant.copy(alpha = a.cardOpacity.coerceIn(40, 100) / 100f)
    }
}
