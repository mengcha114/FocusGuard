package com.focusguard.app.ui.kit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button as M3Button
import androidx.compose.material3.ButtonDefaults as M3ButtonDefaults
import androidx.compose.material3.IconButton as M3IconButton
import androidx.compose.material3.OutlinedButton as M3OutlinedButton
import androidx.compose.material3.TextButton as M3TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonColors as MiuixButtonColors
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiButtonColors as MochiButtonColors

@Immutable
data class AppButtonColors(
    val containerColor: Color = Color.Unspecified,
    val contentColor: Color = Color.Unspecified,
    val disabledContainerColor: Color = Color.Unspecified,
    val disabledContentColor: Color = Color.Unspecified,
)

object ButtonDefaults {
    val shape: Shape = RoundedCornerShape(50)
    val ContentPadding: PaddingValues = PaddingValues(horizontal = 24.dp, vertical = 8.dp)
    val TextButtonContentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

    fun buttonColors(
        containerColor: Color = Color.Unspecified,
        contentColor: Color = Color.Unspecified,
        disabledContainerColor: Color = Color.Unspecified,
        disabledContentColor: Color = Color.Unspecified,
    ) = AppButtonColors(containerColor, contentColor, disabledContainerColor, disabledContentColor)

    fun outlinedButtonColors(
        contentColor: Color = Color.Unspecified,
        containerColor: Color = Color.Unspecified,
        disabledContentColor: Color = Color.Unspecified,
        disabledContainerColor: Color = Color.Unspecified,
    ) = AppButtonColors(containerColor, contentColor, disabledContainerColor, disabledContentColor)
}

private data class ResolvedButtonColors(
    val container: Color,
    val content: Color,
    val disabledContainer: Color,
    val disabledContent: Color,
)

@Composable
private fun resolveButtonColors(colors: AppButtonColors?, filled: Boolean): ResolvedButtonColors {
    val c = AppTheme.colors
    val containerDefault = if (filled) c.primary else Color.Transparent
    val provided = colors ?: AppButtonColors()
    // 有些按钮只换了容器色（例如“导出诊断日志”用卡片底）：若内容色仍取 onPrimary，
    // 浅色卡片上会变成白字白底、整颗按钮看不见。容器色是调用方显式指定时按亮度选黑/白字。
    val customContainer = provided.containerColor != Color.Unspecified
    val contentDefault = if (filled) {
        if (customContainer) {
            if (provided.containerColor.luminance() > 0.5f) Color(0xFF1B1B1F) else Color.White
        } else {
            c.onPrimary
        }
    } else {
        c.primary
    }
    return ResolvedButtonColors(
        container = provided.containerColor.appOrElse(containerDefault),
        content = provided.contentColor.appOrElse(contentDefault),
        disabledContainer = provided.disabledContainerColor.appOrElse(
            if (filled) c.onSurface.copy(alpha = 0.12f) else Color.Transparent
        ),
        disabledContent = provided.disabledContentColor.appOrElse(c.onSurface.copy(alpha = 0.38f)),
    )
}

@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: AppButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val rc = resolveButtonColors(colors, filled = true)
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3Button(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = shape,
            colors = M3ButtonDefaults.buttonColors(
                containerColor = rc.container, contentColor = rc.content,
                disabledContainerColor = rc.disabledContainer,
                disabledContentColor = rc.disabledContent
            ),
            contentPadding = contentPadding, interactionSource = interactionSource, content = content
        )

        AppUiKit.MOCHI -> {
            val base = MochiButtonDefaults.colors(MochiButtonStyle.Filled)
            MochiButton(
                onClick = onClick, modifier = modifier, enabled = enabled,
                style = MochiButtonStyle.Filled,
                colors = base.copy(
                    container = rc.container, content = rc.content,
                    disabledContainer = rc.disabledContainer, disabledContent = rc.disabledContent
                ),
                contentPadding = contentPadding, content = content
            )
        }

        AppUiKit.MIUIX -> MiuixButton(
            onClick = onClick, modifier = modifier, enabled = enabled,
            colors = MiuixButtonColors(
                color = rc.container, disabledColor = rc.disabledContainer,
                contentColor = rc.content, disabledContentColor = rc.disabledContent
            ),
            insideMargin = contentPadding, content = content
        )
    }
}

@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: AppButtonColors? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val rc = resolveButtonColors(colors, filled = false)
    val borderColor = border ?: BorderStroke(1.dp, AppTheme.colors.outline)
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3OutlinedButton(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = shape,
            colors = M3ButtonDefaults.buttonColors(
                containerColor = rc.container, contentColor = rc.content,
                disabledContainerColor = rc.disabledContainer,
                disabledContentColor = rc.disabledContent
            ),
            border = borderColor, contentPadding = contentPadding,
            interactionSource = interactionSource, content = content
        )

        AppUiKit.MOCHI -> {
            val base = MochiButtonDefaults.colors(MochiButtonStyle.Outlined)
            MochiButton(
                onClick = onClick, modifier = modifier, enabled = enabled,
                style = MochiButtonStyle.Outlined,
                colors = base.copy(
                    container = rc.container, content = rc.content,
                    disabledContainer = rc.disabledContainer, disabledContent = rc.disabledContent
                ),
                contentPadding = contentPadding, content = content
            )
        }

        AppUiKit.MIUIX -> {
            val shapeRound = RoundedCornerShape(16.dp)
            MiuixButton(
                onClick = onClick,
                modifier = modifier.border(borderColor, shapeRound),
                enabled = enabled,
                colors = MiuixButtonColors(
                    color = rc.container, disabledColor = rc.disabledContainer,
                    contentColor = rc.content, disabledContentColor = rc.disabledContent
                ),
                insideMargin = contentPadding, content = content
            )
        }
    }
}

@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: AppButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val rc = resolveButtonColors(colors, filled = false)
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3TextButton(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = shape,
            colors = M3ButtonDefaults.buttonColors(
                containerColor = rc.container, contentColor = rc.content,
                disabledContainerColor = rc.disabledContainer,
                disabledContentColor = rc.disabledContent
            ),
            contentPadding = contentPadding, interactionSource = interactionSource, content = content
        )

        AppUiKit.MOCHI -> {
            val base = MochiButtonDefaults.colors(MochiButtonStyle.Text)
            MochiButton(
                onClick = onClick, modifier = modifier, enabled = enabled,
                style = MochiButtonStyle.Text,
                colors = base.copy(
                    container = rc.container, content = rc.content,
                    disabledContainer = rc.disabledContainer, disabledContent = rc.disabledContent
                ),
                contentPadding = contentPadding, content = content
            )
        }

        AppUiKit.MIUIX -> MiuixButton(
            onClick = onClick, modifier = modifier, enabled = enabled,
            colors = MiuixButtonColors(
                color = rc.container, disabledColor = rc.disabledContainer,
                contentColor = rc.content, disabledContentColor = rc.disabledContent
            ),
            insideMargin = contentPadding, content = content
        )
    }
}

@Composable
fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3IconButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content)
        AppUiKit.MOCHI -> MochiIconButton(
            onClick = onClick, modifier = modifier, enabled = enabled,
            style = MochiButtonStyle.Text, content = content
        )
        AppUiKit.MIUIX -> MiuixIconButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content)
    }
}
