package com.focusguard.app.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.ui.theme.Appearance
import com.focusguard.app.ui.theme.AppearanceState
import com.focusguard.app.ui.theme.ImageBackground
import com.focusguard.app.ui.theme.inkCard
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 个性化外观面板：背景、配色、光晕、卡片、圆角、字号、锁机页元素、动画。
 * 所有修改立即写入 [AppearanceState]，全应用（含锁机页）即时生效。
 *
 * 顶部是实时预览：改配色/卡片/圆角/字号能当场看到效果，不用退出再进设置。
 */
@Composable
fun AppearancePanel() {
    val context = LocalContext.current
    val a = AppearanceState.get(context)
    fun set(transform: (Appearance) -> Appearance) = AppearanceState.update(context, transform)
    fun preview(transform: (Appearance) -> Appearance) = AppearanceState.preview(transform)

    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 选图结果处理：系统相册选择器与文档选择器共用同一段逻辑
    fun handlePicked(uri: android.net.Uri?) {
        com.focusguard.app.ui.theme.AppearanceState.clearPickerOpened(context)
        if (uri == null) return
        importing = true
        importError = false
        // 关键：解码 + 缩放 + 压缩整张照片必须离开主线程。
        // 原来在主线程同步 importImage：选一张 4000 万像素的图会卡住好几秒，
        // 系统判定无响应后直接把应用杀掉——用户看到的就是"选图片闪退"，
        // 而且"导入中…"根本来不及显示。
        scope.launch {
            // 任何环节失败都只当"导入失败"，绝不让异常冒到主线程（那会直接闪退）
            val name = try {
                withContext(Dispatchers.IO) {
                    AppearanceState.importImage(context.applicationContext, uri)
                }
            } catch (e: Throwable) {
                null
            }
            importing = false
            importError = name == null
            if (name != null) {
                runCatching { set { it.copy(background = Appearance.BG_IMAGE, imageFile = name) } }
            } else {
                // 失败时背景仍是原来那张（或纯色），下面的红色提示不会显示，必须弹 Toast
                Toast.makeText(context, "图片导入失败，请换一张试试", Toast.LENGTH_LONG).show()
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        handlePicked(uri)
    }
    // 兜底选择器：部分精简 ROM / 鸿蒙没有系统图片选择器，PickVisualMedia 会抛
    // ActivityNotFoundException；此时退回 SAF 的 GetContent（同样不需要存储权限）。
    val fallbackPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        handlePicked(uri)
    }
    fun launchPicker() {
        // 标记「主动离开」：主界面的 onUserLeaveHint 会 finishAndRemoveTask()，
        // 不标记的话部分 ROM 会把"打开相册"当成用户退出，直接销毁任务与回调
        com.focusguard.app.util.LeaveGuard.markLeaving()
        com.focusguard.app.ui.theme.AppearanceState.markPickerOpened(context)
        runCatching {
            picker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }.onFailure {
            runCatching { fallbackPicker.launch("image/*") }.onFailure {
                com.focusguard.app.ui.theme.AppearanceState.clearPickerOpened(context)
                Toast.makeText(context, "当前系统没有可用的图片选择器", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        AppearancePreview(a)

        // ── 背景 ──
        SectionTitle(Icons.Default.Wallpaper, "背景")
        FxOptionRow(
            options = listOf(Appearance.BG_SOLID, Appearance.BG_GRADIENT, Appearance.BG_MESH, Appearance.BG_IMAGE),
            selected = a.background,
            label = {
                when (it) {
                    Appearance.BG_SOLID -> "纯色"
                    Appearance.BG_GRADIENT -> "渐变"
                    Appearance.BG_MESH -> "网格"
                    else -> "图片"
                }
            },
            onSelect = { bg ->
                if (bg == Appearance.BG_IMAGE && AppearanceState.imageFile(context, a) == null) {
                    launchPicker()
                } else {
                    set { it.copy(background = bg) }
                }
            }
        )

        // 配色预设：渐变背景与流光光晕共用一套色板，选完不用再分别调
        Label("配色预设")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Appearance.gradientNames.indices.forEach { style ->
                GradientChip(
                    style = style,
                    selected = a.gradientStyle == style,
                    onClick = { set { it.copy(gradientStyle = style) } }
                )
            }
        }

        FxExpand(visible = a.background == Appearance.BG_IMAGE) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { launchPicker() },
                    modifier = Modifier.weight(1f),
                    enabled = !importing
                ) {
                    Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (importing) "导入中…" else "更换图片")
                }
            }
            if (importError) {
                Text("图片导入失败，请换一张试试", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            SliderRow(
                title = "遮罩",
                value = a.imageDim,
                range = 0f..90f,
                suffix = "%"
            ) { v -> set { it.copy(imageDim = v) } }
            SliderRow(
                title = "模糊",
                value = a.imageBlur,
                range = 0f..40f,
                suffix = "dp"
            ) { v -> set { it.copy(imageBlur = v) } }
        }

        // ── 流光光晕 ──
        SectionTitle(Icons.Default.AutoAwesome, "流光")
        SwitchRow(
            title = "流光光晕",
            checked = a.glow
        ) { on -> set { it.copy(glow = on) } }
        FxExpand(visible = a.glow) {
            SliderRow(title = "光晕强度", value = a.glowIntensity, range = 10f..100f, suffix = "%") { v ->
                set { it.copy(glowIntensity = v) }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        // ── 卡片 ──
        SectionTitle(Icons.Default.Layers, "卡片")
        FxOptionRow(
            options = listOf(
                Appearance.CARD_GLASS,
                Appearance.CARD_LIQUID,
                Appearance.CARD_SOLID,
                Appearance.CARD_OUTLINE
            ),
            selected = a.cardStyle,
            label = {
                when (it) {
                    Appearance.CARD_GLASS -> "玻璃"
                    Appearance.CARD_LIQUID -> "液态"
                    Appearance.CARD_SOLID -> "实色"
                    else -> "描边"
                }
            },
            onSelect = { v -> set { it.copy(cardStyle = v) } }
        )
        FxExpand(
            visible = a.cardStyle == Appearance.CARD_GLASS ||
                a.cardStyle == Appearance.CARD_LIQUID
        ) {
            SliderRow(
                title = "卡片不透明度",
                value = a.cardOpacity,
                range = 40f..100f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(cardOpacity = v) } }
            ) { v ->
                set { it.copy(cardOpacity = v) }
            }
        }
        FxExpand(visible = a.cardStyle == Appearance.CARD_LIQUID) {
            // 棋盘实时预览：折射/模糊/色散/高光/立体感的变化在这里最直观
            Text(
                "参数预览（拖动滑块实时生效）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            LiquidParamPreview(a)
            Spacer(Modifier.height(8.dp))
            SliderRow(
                title = "折射高度",
                value = a.liquidRefractionHeight,
                range = 8f..28f,
                suffix = "dp",
                onPreview = { v -> preview { it.copy(liquidRefractionHeight = v) } }
            ) { v -> set { it.copy(liquidRefractionHeight = v) } }
            SliderRow(
                title = "折射强度",
                value = a.liquidRefraction,
                range = 0f..100f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(liquidRefraction = v) } }
            ) { v -> set { it.copy(liquidRefraction = v) } }
            SliderRow(
                title = "玻璃模糊",
                value = a.liquidBlur,
                range = 0f..24f,
                suffix = "dp",
                onPreview = { v -> preview { it.copy(liquidBlur = v) } }
            ) { v -> set { it.copy(liquidBlur = v) } }
            SliderRow(
                title = "高光强度",
                value = a.liquidHighlight,
                range = 0f..100f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(liquidHighlight = v) } }
            ) { v -> set { it.copy(liquidHighlight = v) } }
            SliderRow(
                title = "立体感",
                value = a.liquidDepth,
                range = 0f..100f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(liquidDepth = v) } }
            ) { v -> set { it.copy(liquidDepth = v) } }
            SliderRow(
                title = "底栏不透明度",
                value = a.barOpacity,
                range = 40f..100f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(barOpacity = v) } }
            ) { v -> set { it.copy(barOpacity = v) } }
            SliderRow(
                title = "底栏胶囊饱满度",
                value = if (a.liquidLensSize < 80) 100 else a.liquidLensSize,
                range = 85f..105f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(liquidLensSize = v) } }
            ) { v -> set { it.copy(liquidLensSize = v) } }
            SliderRow(
                title = "背景饱和度",
                value = a.liquidSaturation,
                range = 80f..160f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(liquidSaturation = v) } }
            ) { v -> set { it.copy(liquidSaturation = v) } }
            SliderRow(
                title = "背景亮度",
                value = a.liquidBrightness,
                range = -30f..30f,
                suffix = "%",
                onPreview = { v -> preview { it.copy(liquidBrightness = v) } }
            ) { v -> set { it.copy(liquidBrightness = v) } }
            SwitchRow(
                title = "折射景深",
                checked = a.liquidDepthEffect
            ) { on -> set { it.copy(liquidDepthEffect = on) } }
            SwitchRow(
                title = "边缘色散",
                checked = a.liquidDispersion
            ) { on -> set { it.copy(liquidDispersion = on) } }
            // 参数被拉到极值时（折射量 36dp + 模糊 17dp + 不透明度 0.15）整个卡片会糊成胶状，
            // 提供一个一键回到推荐组合的入口，不用逐项猜
            TextButton(
                onClick = {
                    set {
                        it.copy(
                            liquidRefractionHeight = 14,
                            liquidRefraction = 40,
                            liquidBlur = 12,
                            liquidHighlight = 35,
                            liquidDepth = 20,
                            liquidDepthEffect = false,
                            liquidDispersion = false,
                            liquidSaturation = 105,
                            liquidBrightness = 0,
                            liquidLensSize = 100,
                            barOpacity = 86,
                            cardOpacity = 88,
                            cardBorder = 30
                        )
                    }
                },
                modifier = Modifier.align(Alignment.End)
            ) {
                Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("恢复推荐液态参数", fontSize = 12.sp)
            }
        }
        SliderRow(
            title = "描边强度",
            value = a.cardBorder,
            range = 0f..100f,
            suffix = "%",
            onPreview = { v -> preview { it.copy(cardBorder = v) } }
        ) { v -> set { it.copy(cardBorder = v) } }
        // 圆角改为滑动可调：三档（小/中/大）最大只到 26dp，用户觉得不够圆
        SliderRow(
            title = "圆角",
            value = a.cornerDp,
            range = 6f..40f,
            suffix = "dp",
            onPreview = { v -> preview { it.copy(cornerDp = v) } }
        ) { v -> set { it.copy(cornerDp = v) } }

        // ── 文字 ──
        SectionTitle(Icons.Default.TextFields, "文字")
        SliderRow(title = "字号", value = a.fontScale, range = 85f..125f, suffix = "%", steps = 7) { v ->
            set { it.copy(fontScale = v) }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        // ── 锁机页 ──
        SectionTitle(Icons.Default.Lock, "锁机页")
        Label("倒计时字体")
        FxOptionRow(
            options = listOf(Appearance.FONT_SERIF, Appearance.FONT_SANS, Appearance.FONT_MONO),
            selected = a.lockFont,
            label = {
                when (it) {
                    Appearance.FONT_SERIF -> "衬线"
                    Appearance.FONT_SANS -> "无衬线"
                    else -> "等宽"
                }
            },
            onSelect = { v -> set { it.copy(lockFont = v) } }
        )
        SwitchRow(title = "显示时钟与日期", checked = a.showClock) { on -> set { it.copy(showClock = on) } }
        SwitchRow(title = "显示箴言", checked = a.showMotto) { on -> set { it.copy(showMotto = on) } }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        SwitchRow(
            title = "界面动画",
            checked = a.motion
        ) { on -> set { it.copy(motion = on) } }

        TextButton(
            onClick = { set { Appearance(imageFile = it.imageFile) } },
            modifier = Modifier.align(Alignment.End)
        ) {
            Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("恢复默认外观")
        }
    }
}

/**
 * 实时预览：背景 + 一张真实样式的卡片 + 字号。
 *
 * 卡片用的是全局 [inkCard]，因此卡片风格/不透明度/圆角/描边都会被如实反映；
 * 背景是图片时直接复用 [ImageBackground]，不会为了预览额外引入一套解码逻辑。
 */
@Composable
private fun AppearancePreview(a: Appearance) {
    val scheme = MaterialTheme.colorScheme
    val light = scheme.background.luminance() > 0.5f
    val preset = Appearance.gradientPreset(a.gradientStyle, light)
    val brush = when {
        a.background == Appearance.BG_SOLID -> Brush.verticalGradient(listOf(scheme.background, scheme.background))
        preset != null && a.background != Appearance.BG_IMAGE -> Brush.verticalGradient(preset)
        else -> Brush.verticalGradient(
            listOf(
                lerp(scheme.background, scheme.primary, 0.14f),
                scheme.background,
                lerp(scheme.background, scheme.tertiary, 0.12f)
            )
        )
    }
    val previewBackdrop = rememberLayerBackdrop {
        drawRect(scheme.background)
        drawContent()
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(158.dp)
            .clip(RoundedCornerShape(18.dp))
    ) {
        // 预览区自带独立背景图层，确保修改背景/折射/模糊/高光时预览卡片立即产生真实折射
        Box(
            modifier = Modifier
                .matchParentSize()
                .layerBackdrop(previewBackdrop)
                .background(brush)
        ) {
            if (a.background == Appearance.BG_IMAGE) {
                ImageBackground(a, scheme.background)
            } else {
                // 柔和装饰光斑：让渐变/纯色背景下也能看出液态卡片的折射与饱和度变化
                Canvas(Modifier.matchParentSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(scheme.primary.copy(alpha = 0.28f), Color.Transparent),
                            center = Offset(size.width * 0.18f, size.height * 0.25f),
                            radius = size.width * 0.45f
                        ),
                        radius = size.width * 0.45f,
                        center = Offset(size.width * 0.18f, size.height * 0.25f)
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(scheme.tertiary.copy(alpha = 0.26f), Color.Transparent),
                            center = Offset(size.width * 0.84f, size.height * 0.78f),
                            radius = size.width * 0.48f
                        ),
                        radius = size.width * 0.48f,
                        center = Offset(size.width * 0.84f, size.height * 0.78f)
                    )
                }
            }
        }
        CompositionLocalProvider(
            com.focusguard.app.ui.theme.LocalAppBackdrop provides previewBackdrop
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .inkCard()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "今日专注",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant
                            )
                            Text(
                                "25:00",
                                fontSize = (26 * a.fontScale / 100f).sp,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(scheme.primary.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("▶", fontSize = 12.sp, color = scheme.primary)
                        }
                    }
                }
            }
        }
    }
}

/** 渐变配色小样：色块 + 名称，选中加主色描边。 */
@Composable
private fun GradientChip(style: Int, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val light = scheme.background.luminance() > 0.5f
    val colors = Appearance.gradientPreset(style, light)
    val shape = com.focusguard.app.ui.theme.appCardShape()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(64.dp)
    ) {
        Box(
            modifier = Modifier
                .size(width = 58.dp, height = 42.dp)
                .clip(shape)
                .then(
                    if (colors != null) Modifier.background(Brush.linearGradient(colors))
                    else Modifier.background(scheme.surfaceVariant)
                )
                .then(
                    if (selected) Modifier.border(2.dp, scheme.primary, shape) else Modifier
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (colors == null) {
                Icon(Icons.Default.Palette, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            Appearance.gradientNames.getOrElse(style) { "" },
            fontSize = 10.sp,
            color = if (selected) scheme.primary else scheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SectionTitle(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            if (hint != null) Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** 滑杆：拖动时实时预览内存状态且不打断浮点手势，松手才落盘写入 prefs。 */
@Composable
private fun SliderRow(
    title: String,
    value: Int,
    range: ClosedFloatingPointRange<Float>,
    suffix: String,
    hint: String? = null,
    steps: Int = 0,
    onPreview: ((Int) -> Unit)? = null,
    onCommit: (Int) -> Unit
) {
    var local by remember {
        mutableFloatStateOf(value.toFloat().coerceIn(range.start, range.endInclusive))
    }
    var dragging by remember { mutableStateOf(false) }
    var lastEmitted by remember { mutableIntStateOf(value) }
    LaunchedEffect(value) {
        if (!dragging) {
            local = value.toFloat()
            lastEmitted = value
        }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            Text("${kotlin.math.round(local).toInt()}$suffix", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = local,
            onValueChange = {
                dragging = true
                local = it
                val next = kotlin.math.round(it).toInt()
                if (next != lastEmitted) {
                    lastEmitted = next
                    onPreview?.invoke(next)
                }
            },
            onValueChangeFinished = {
                dragging = false
                val finalVal = kotlin.math.round(local).toInt()
                lastEmitted = finalVal
                onCommit(finalVal)
            },
            valueRange = range,
            steps = steps
        )
        if (hint != null) Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 液态玻璃参数实时预览。
 *
 * 棋盘背景是关键：真实页面背景通常是大面积平滑渐变或模糊图，折射/色散
 * 几乎没有可弯折的细节，滑块拉满也看不出来。棋盘有高对比边界，能直接
 * 反映折射高度、强度、模糊、色散、高光和立体感的变化。
 */
@Composable
private fun LiquidParamPreview(a: Appearance) {
    val backdrop = rememberLayerBackdrop {
        drawRect(Color.Transparent)
        drawContent()
    }
    val scheme = MaterialTheme.colorScheme
    val isLight = scheme.background.luminance() > 0.5f
    val t = com.focusguard.app.ui.theme.liquidTuning(a, isLight)
    val shape = com.focusguard.app.ui.theme.appCardShape()
    val capsuleShape = RoundedCornerShape(percent = 50)
    val cardBase = if (isLight) Color.White else scheme.surface
    val barBase = if (isLight) Color(0xFFFAFAFA) else Color(0xFF141821)

    Box(
        Modifier
            .fillMaxWidth()
            .height(112.dp)
            .clip(RoundedCornerShape(18.dp))
    ) {
        // 背景层：高对比彩色棋盘，便于同时看清折射、模糊、不透明度与色散变化
        Box(
            Modifier
                .matchParentSize()
                .layerBackdrop(backdrop)
        ) {
            Canvas(Modifier.matchParentSize()) {
                val cell = 14.dp.toPx()
                val cols = (size.width / cell).toInt() + 1
                val rows = (size.height / cell).toInt() + 1
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        val color = when {
                            (r + c) % 2 == 0 -> if (isLight) Color(0xFFDbeafe) else Color(0xFF13202E)
                            (r + c) % 4 == 1 -> scheme.primary.copy(alpha = 0.65f)
                            else -> if (isLight) Color(0xFFFFFFFF) else Color(0xFFF2F6FA)
                        }
                        drawRect(
                            color = color,
                            topLeft = Offset(c * cell, r * cell),
                            size = Size(cell, cell)
                        )
                    }
                }
            }
        }
        // 左侧：卡片液态玻璃预览；右侧：底栏选中胶囊药丸预览（所见即所得）
        Row(
            modifier = Modifier
                .matchParentSize()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            vibrancy()
                            if (t.blur > 0.dp) blur(t.blur.toPx())
                            if (t.saturation != 1f || t.brightness != 0f) {
                                colorControls(brightness = t.brightness, saturation = t.saturation)
                            }
                            if (a.liquidRefraction > 0) {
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
                                Highlight(
                                    width = (0.25f + 0.35f * t.highlight * t.borderStrength).dp,
                                    alpha = (0.16f + 0.52f * t.highlight * (0.4f + 0.6f * t.borderStrength))
                                        .coerceAtMost(0.90f)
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
                                    alpha = 0.45f * t.depth
                                )
                            }
                        },
                        onDrawSurface = {
                            drawRect(cardBase.copy(alpha = t.cardSurfaceAlpha))
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "液态卡片",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface
                )
            }

            val pillScale = t.pillScalePercent / 100f
            Box(
                Modifier
                    .width((76.dp * pillScale))
                    .height((54.dp * pillScale.coerceIn(0.90f, 1.04f)))
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { capsuleShape },
                        effects = {
                            vibrancy()
                            if (t.blur > 0.dp) blur(t.blur.toPx())
                            if (t.saturation != 1f || t.brightness != 0f) {
                                colorControls(brightness = t.brightness, saturation = t.saturation)
                            }
                            if (a.liquidRefraction > 0) {
                                lens(
                                    (t.refractionHeight * 0.5f).toPx(),
                                    (t.refractionAmount * 0.6f).toPx(),
                                    depthEffect = t.depthEffect,
                                    chromaticAberration = t.dispersion
                                )
                            }
                        },
                        highlight = if (t.highlight <= 0f || t.borderStrength <= 0f) {
                            null
                        } else {
                            {
                                Highlight(
                                    width = (0.25f + 0.30f * t.highlight * t.borderStrength).dp,
                                    alpha = (0.22f + 0.50f * t.highlight * t.borderStrength)
                                        .coerceIn(0f, 0.90f)
                                )
                            }
                        },
                        shadow = if (t.depth <= 0f) null else {
                            { Shadow(radius = (8f + 12f * t.depth).dp, alpha = 0.24f * t.depth) }
                        },
                        onDrawSurface = {
                            drawRect(barBase.copy(alpha = t.barSurfaceAlpha))
                            drawRect(
                                if (isLight) Color.White.copy(alpha = 0.50f)
                                else Color.White.copy(alpha = 0.11f)
                            )
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        "主页",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary
                    )
                }
            }
        }
    }
}
