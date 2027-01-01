package com.focusguard.app.ui.kit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card as M3Card
import androidx.compose.material3.CardDefaults as M3CardDefaults
import androidx.compose.material3.HorizontalDivider as M3HorizontalDivider
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import top.yukonga.miuix.kmp.basic.Surface as MiuixSurface
import top.yukonga.miuix.kmp.basic.CardColors as MiuixCardColors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.MochiSurfaceDefaults

@Immutable
data class AppCardColors(
    val containerColor: Color = Color.Unspecified,
    val contentColor: Color = Color.Unspecified,
    val disabledContainerColor: Color = Color.Unspecified,
    val disabledContentColor: Color = Color.Unspecified,
)

@Immutable
data class AppCardElevation(val defaultElevation: Dp = 0.dp)

object CardDefaults {
    fun cardColors(
        containerColor: Color = Color.Unspecified,
        contentColor: Color = Color.Unspecified,
        disabledContainerColor: Color = Color.Unspecified,
        disabledContentColor: Color = Color.Unspecified,
    ) = AppCardColors(containerColor, contentColor, disabledContainerColor, disabledContentColor)

    fun cardElevation(defaultElevation: Dp = 0.dp) = AppCardElevation(defaultElevation)
}

@Composable
fun HorizontalDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = 1.dp,
    color: Color = AppTheme.colors.outlineVariant,
) {
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3HorizontalDivider(modifier = modifier, thickness = thickness, color = color)
        AppUiKit.MOCHI -> MochiHorizontalDivider(modifier = modifier, thickness = thickness, color = color)
        AppUiKit.MIUIX -> MiuixHorizontalDivider(modifier = modifier, thickness = thickness, color = color)
    }
}

@Composable
fun Card(
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    colors: AppCardColors? = null,
    elevation: AppCardElevation? = null,
    border: BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = AppTheme.colors
    val container = (colors?.containerColor ?: Color.Unspecified).appOrElse(c.surfaceContainerLow)
    val contentColor = (colors?.contentColor ?: Color.Unspecified).appOrElse(c.onSurface)
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> {
            val m3Colors = M3CardDefaults.cardColors(
                containerColor = container, contentColor = contentColor,
                disabledContainerColor = (colors?.disabledContainerColor ?: Color.Unspecified)
                    .appOrElse(c.onSurface.copy(alpha = 0.12f)),
                disabledContentColor = (colors?.disabledContentColor ?: Color.Unspecified)
                    .appOrElse(c.onSurface.copy(alpha = 0.38f)),
            )
            val m3Elevation = M3CardDefaults.cardElevation(defaultElevation = elevation?.defaultElevation ?: 0.dp)
            val m3Shape = shape ?: RoundedCornerShape(12.dp)
            if (onClick != null) {
                M3Card(
                    onClick = onClick, modifier = modifier, shape = m3Shape, colors = m3Colors,
                    elevation = m3Elevation, border = border, content = content
                )
            } else {
                M3Card(
                    modifier = modifier, shape = m3Shape, colors = m3Colors,
                    elevation = m3Elevation, border = border, content = content
                )
            }
        }

        AppUiKit.MOCHI -> {
            val mShape = shape ?: MochiSurfaceDefaults.shape()
            val mColor = MochiSurfaceDefaults.color()
            val finalContainer = if (colors?.containerColor != null && colors.containerColor != Color.Unspecified) colors.containerColor else mColor
            val finalContent = if (colors?.contentColor != null && colors.contentColor != Color.Unspecified) colors.contentColor
            else MochiSurfaceDefaults.contentColor(finalContainer)
            var m = modifier
            if (border != null) m = m.border(border, mShape)
            MochiSurface(
                modifier = m, shape = mShape, color = finalContainer,
                contentColor = finalContent, onClick = onClick
            ) {
                Column(content = content)
            }
        }

        AppUiKit.MIUIX -> {
            val mColors = if (colors?.containerColor != null && colors.containerColor != Color.Unspecified) {
                MiuixCardColors(color = container, contentColor = contentColor)
            } else {
                MiuixCardDefaults.defaultColors()
            }
            val mShape = shape ?: RoundedCornerShape(16.dp)
            val m = if (border != null) modifier.border(border, mShape) else modifier
            MiuixCard(
                modifier = m, colors = mColors,
                onClick = onClick, content = content
            )
        }
    }
}

@Composable
fun Surface(
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    color: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    border: BorderStroke? = null,
    shadowElevation: Dp = 0.dp,
    tonalElevation: Dp = 0.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val c = AppTheme.colors
    val resolved = color.appOrElse(c.surface)
    val resolvedContent = contentColor.appOrElse(c.onSurface)
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> {
            val mShape = shape ?: RectangleShape
            if (onClick != null) {
                M3Surface(
                    onClick = onClick, modifier = modifier, shape = mShape, color = resolved,
                    contentColor = resolvedContent, border = border,
                    shadowElevation = shadowElevation, tonalElevation = tonalElevation, content = content
                )
            } else {
                M3Surface(
                    modifier = modifier, shape = mShape, color = resolved,
                    contentColor = resolvedContent, border = border,
                    shadowElevation = shadowElevation, tonalElevation = tonalElevation, content = content
                )
            }
        }

        AppUiKit.MOCHI -> {
            val mShape = shape ?: MochiSurfaceDefaults.shape()
            val mColor = color.appOrElse(MochiSurfaceDefaults.color())
            val mContent = contentColor.appOrElse(MochiSurfaceDefaults.contentColor(mColor))
            val m = if (border != null) modifier.border(border, mShape) else modifier
            MochiSurface(
                modifier = m, shape = mShape, color = mColor,
                contentColor = mContent, onClick = onClick
            ) { Box { content() } }
        }

        AppUiKit.MIUIX -> {
            val mShape = shape ?: RectangleShape
            val mColor = color.appOrElse(MiuixTheme.colorScheme.surface)
            val mContent = contentColor.appOrElse(MiuixTheme.colorScheme.onSurface)
            if (onClick != null) {
                MiuixSurface(
                    onClick = onClick, modifier = modifier, shape = mShape, color = mColor,
                    contentColor = mContent, border = border, shadowElevation = shadowElevation,
                    content = content
                )
            } else {
                MiuixSurface(
                    modifier = modifier, shape = mShape, color = mColor,
                    contentColor = mContent, border = border, shadowElevation = shadowElevation,
                    content = content
                )
            }
        }
    }
}
