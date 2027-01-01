package com.focusguard.app.ui.kit

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon as M3Icon
import androidx.compose.material3.LocalContentColor as M3LocalContentColor
import androidx.compose.material3.LocalTextStyle as M3LocalTextStyle
import androidx.compose.material3.Text as M3Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.LocalContentColor as MiuixLocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.LocalContentColor as MochiLocalContentColor
import ui.feice.mochi.theme.LocalTextStyle as MochiLocalTextStyle

/**
 * 统一文本组件：原生走 Material3，Mochi/Miuix 走各自库的 Text。
 * 页面只 import 这里，不直接依赖某个库的文本实现。
 */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    style: TextStyle? = null,
) {
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> {
            val base = style ?: M3LocalTextStyle.current
            M3Text(
                text = text, modifier = modifier, color = color, fontSize = fontSize,
                fontStyle = fontStyle, fontWeight = fontWeight, fontFamily = fontFamily,
                letterSpacing = letterSpacing, textDecoration = textDecoration,
                textAlign = textAlign, lineHeight = lineHeight, overflow = overflow,
                softWrap = softWrap, maxLines = maxLines, minLines = minLines,
                onTextLayout = onTextLayout, style = base
            )
        }

        AppUiKit.MOCHI -> {
            val base = style ?: MochiLocalTextStyle.current
            var merged = base
            if (fontSize != TextUnit.Unspecified) merged = merged.copy(fontSize = fontSize)
            if (fontStyle != null) merged = merged.copy(fontStyle = fontStyle)
            if (fontWeight != null) merged = merged.copy(fontWeight = fontWeight)
            if (fontFamily != null) merged = merged.copy(fontFamily = fontFamily)
            if (letterSpacing != TextUnit.Unspecified) merged = merged.copy(letterSpacing = letterSpacing)
            if (textDecoration != null) merged = merged.copy(textDecoration = textDecoration)
            if (textAlign != null) merged = merged.copy(textAlign = textAlign)
            if (lineHeight != TextUnit.Unspecified) merged = merged.copy(lineHeight = lineHeight)
            MochiText(
                text = text, modifier = modifier, color = color, style = merged,
                maxLines = maxLines, overflow = overflow, softWrap = softWrap
            )
        }

        AppUiKit.MIUIX -> {
            val base = style ?: MiuixTheme.textStyles.main
            MiuixText(
                text = text, modifier = modifier, color = color, fontSize = fontSize,
                fontStyle = fontStyle, fontWeight = fontWeight, fontFamily = fontFamily,
                letterSpacing = letterSpacing, textDecoration = textDecoration,
                textAlign = textAlign, lineHeight = lineHeight, overflow = overflow,
                softWrap = softWrap, maxLines = maxLines, minLines = minLines,
                onTextLayout = onTextLayout, style = base
            )
        }
    }
}

/** 图标沿用现有矢量图标（Material Icons），默认颜色跟随当前组件库的 LocalContentColor。 */
@Composable
fun Icon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
) {
    val resolved = if (tint == Color.Unspecified) {
        when (LocalAppUiKit.current) {
            AppUiKit.FOCUS -> M3LocalContentColor.current
            AppUiKit.MOCHI -> MochiLocalContentColor.current
            AppUiKit.MIUIX -> MiuixLocalContentColor.current
        }
    } else tint
    M3Icon(imageVector = imageVector, contentDescription = contentDescription, modifier = modifier, tint = resolved)
}

@Composable
fun Icon(
    painter: Painter,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
) {
    val resolved = if (tint == Color.Unspecified) {
        when (LocalAppUiKit.current) {
            AppUiKit.FOCUS -> M3LocalContentColor.current
            AppUiKit.MOCHI -> MochiLocalContentColor.current
            AppUiKit.MIUIX -> MiuixLocalContentColor.current
        }
    } else tint
    M3Icon(painter = painter, contentDescription = contentDescription, modifier = modifier, tint = resolved)
}
