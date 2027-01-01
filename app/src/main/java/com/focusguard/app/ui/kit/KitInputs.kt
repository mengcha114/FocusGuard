package com.focusguard.app.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox as M3Checkbox
import androidx.compose.material3.CircularProgressIndicator as M3CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip as M3FilterChip
import androidx.compose.material3.FilterChipDefaults as M3FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator as M3LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator as MiuixCircularProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiuixLinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults as MiuixProgressDefaults
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiProgressBar
import androidx.compose.material3.LocalTextStyle as M3LocalTextStyle
import androidx.compose.material3.OutlinedTextField as M3OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults as M3OutlinedTextFieldDefaults
import androidx.compose.material3.Slider as M3Slider
import androidx.compose.material3.Switch as M3Switch
import androidx.compose.material3.SwitchDefaults as M3SwitchDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Checkbox as MiuixCheckbox
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiSlider
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.theme.MochiTheme

@Immutable
data class AppSwitchColors(
    val checkedThumbColor: Color = Color.Unspecified,
    val checkedTrackColor: Color = Color.Unspecified,
)

object SwitchDefaults {
    fun colors(
        checkedThumbColor: Color = Color.Unspecified,
        checkedTrackColor: Color = Color.Unspecified,
    ) = AppSwitchColors(checkedThumbColor, checkedTrackColor)
}

@Composable
fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: AppSwitchColors? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> {
            if (colors == null) {
                M3Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
            } else {
                M3Switch(
                    checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
                    colors = M3SwitchDefaults.colors(
                        checkedThumbColor = colors.checkedThumbColor.appOrElse(AppTheme.colors.onBackground),
                        checkedTrackColor = colors.checkedTrackColor.appOrElse(AppTheme.colors.primaryContainer)
                    )
                )
            }
        }

        AppUiKit.MOCHI -> MochiSwitch(
            checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled
        )

        AppUiKit.MIUIX -> MiuixSwitch(
            checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled
        )
    }
}

@Composable
fun Checkbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3Checkbox(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        AppUiKit.MOCHI -> MochiCheckbox(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        AppUiKit.MIUIX -> MiuixCheckbox(
            state = ToggleableState(checked),
            onClick = onCheckedChange?.let { cb -> { cb(!checked) } },
            modifier = modifier, enabled = enabled
        )
    }
}

@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3Slider(
            value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
            valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished
        )
        AppUiKit.MOCHI -> MochiSlider(
            value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
            valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished
        )
        AppUiKit.MIUIX -> MiuixSlider(
            value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
            valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished
        )
    }
}

@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    shape: Shape? = null,
) {
    val chipShape = shape ?: RoundedCornerShape(8.dp)
    if (LocalAppUiKit.current == AppUiKit.FOCUS) {
        M3FilterChip(
            selected = selected, onClick = onClick, label = label, modifier = modifier,
            enabled = enabled, leadingIcon = leadingIcon, shape = chipShape,
            colors = M3FilterChipDefaults.filterChipColors()
        )
        return
    }
    val c = AppTheme.colors
    Surface(
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
        shape = chipShape,
        color = if (selected) c.secondaryContainer else c.surface,
        contentColor = if (selected) c.onSecondaryContainer else c.onSurface
    ) {
        Row(
            modifier = Modifier.padding(PaddingValues(horizontal = 12.dp, vertical = 6.dp)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            leadingIcon?.invoke()
            label()
        }
    }
}

@Composable
fun CircularProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    strokeWidth: Dp = 4.dp,
) {
    val resolvedColor = color.appOrElse(AppTheme.colors.primary)
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3CircularProgressIndicator(
            modifier = modifier,
            color = resolvedColor,
            strokeWidth = strokeWidth
        )
        AppUiKit.MOCHI -> MochiActivityIndicator(
            modifier = modifier,
            size = 24.dp,
            color = resolvedColor
        )
        AppUiKit.MIUIX -> MiuixCircularProgressIndicator(
            modifier = modifier,
            progress = null,
            colors = MiuixProgressDefaults.progressIndicatorColors(
                foregroundColor = resolvedColor,
                backgroundColor = Color.Transparent
            ),
            strokeWidth = strokeWidth
        )
    }
}

@Composable
fun LinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
) {
    val resolvedColor = color.appOrElse(AppTheme.colors.primary)
    val resolvedTrack = trackColor.appOrElse(AppTheme.colors.onBackground.copy(alpha = 0.08f))
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3LinearProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = resolvedColor,
            trackColor = resolvedTrack
        )
        AppUiKit.MOCHI -> MochiProgressBar(
            progress = progress(),
            modifier = modifier,
            color = resolvedColor,
            trackColor = resolvedTrack
        )
        AppUiKit.MIUIX -> MiuixLinearProgressIndicator(
            modifier = modifier,
            progress = progress(),
            colors = MiuixProgressDefaults.progressIndicatorColors(
                foregroundColor = resolvedColor,
                backgroundColor = resolvedTrack
            )
        )
    }
}

object OutlinedTextFieldDefaults {
    @Composable
    fun colors(
        focusedContainerColor: Color = Color.Unspecified,
        unfocusedContainerColor: Color = Color.Unspecified,
        focusedBorderColor: Color = Color.Unspecified,
        unfocusedBorderColor: Color = Color.Unspecified,
    ): TextFieldColors {
        val c = AppTheme.colors
        return M3OutlinedTextFieldDefaults.colors(
            focusedContainerColor = focusedContainerColor.appOrElse(c.surface),
            unfocusedContainerColor = unfocusedContainerColor.appOrElse(c.surface),
            focusedBorderColor = focusedBorderColor.appOrElse(c.primary),
            unfocusedBorderColor = unfocusedBorderColor.appOrElse(c.outline.copy(alpha = 0.5f))
        )
    }
}

/**
 * 输入框：保留 Material3 的输入行为与候选词，视觉由所选库的 MaterialTheme 兜底色板统一。
 * 两套组件库的文本框 API 与现有 value/onValueChange 调用差异较大（Miuix 需要 TextFieldState），
 * 这里作为输入基础控件保留 M3 实现，外围按钮/卡片/弹窗/文本均由所选库提供。
 */
@Composable
fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle? = null,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    /** 库模式显示用的纯文本标签/占位（Material3 模式仍用上面的可组合 label/placeholder）。 */
    labelText: String? = null,
    placeholderText: String? = null,
    /** Mochi 文本框没有内置标签：true 时把标签放在输入框上方，false 时沿用 supportingText 下方。 */
    labelAbove: Boolean = false,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape? = null,
    colors: TextFieldColors = M3OutlinedTextFieldDefaults.colors(),
) {
    when (LocalAppUiKit.current) {
        AppUiKit.MOCHI -> {
            val labelValue = labelText
            val ph = placeholderText
            val field: @Composable () -> Unit = {
                MochiTextField(
                    value = value, onValueChange = onValueChange, modifier = modifier,
                    placeholder = ph ?: "",
                    enabled = enabled, singleLine = singleLine, maxLines = maxLines,
                    keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                    shape = shape ?: ui.feice.mochi.basic.MochiTextFieldDefaults.Shape,
                    textStyle = textStyle ?: MochiTheme.textStyles.body,
                    leading = leadingIcon, trailing = trailingIcon,
                    supportingText = if (labelAbove) null else labelValue
                )
            }
            if (labelAbove && (label != null || labelText != null)) {
                Column {
                    if (labelText != null) {
                        Text(labelText, fontSize = 13.sp, color = AppTheme.colors.onSurfaceVariant)
                    } else if (label != null) {
                        label.invoke()
                    }
                    Spacer(Modifier.height(4.dp))
                    field()
                }
            } else {
                field()
            }
            return
        }
        AppUiKit.MIUIX -> {
            val label = labelText
            val ph = placeholderText
            MiuixTextField(
                value = value, onValueChange = onValueChange, modifier = modifier,
                enabled = enabled, readOnly = readOnly,
                label = label ?: ph ?: "",
                useLabelAsPlaceholder = label == null && ph != null,
                textStyle = textStyle ?: MiuixTheme.textStyles.main,
                keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                leadingIcon = leadingIcon, trailingIcon = trailingIcon,
                singleLine = singleLine, maxLines = maxLines, minLines = minLines,
                visualTransformation = visualTransformation
            )
            return
        }
        AppUiKit.FOCUS -> Unit
    }
    val style = textStyle ?: M3LocalTextStyle.current
    val m3Shape = shape ?: RoundedCornerShape(4.dp)
    M3OutlinedTextField(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        readOnly = readOnly, textStyle = style, label = label, placeholder = placeholder,
        leadingIcon = leadingIcon, trailingIcon = trailingIcon, prefix = prefix, suffix = suffix,
        supportingText = supportingText, isError = isError,
        visualTransformation = visualTransformation, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines,
        minLines = minLines, interactionSource = interactionSource, shape = m3Shape, colors = colors
    )
}
