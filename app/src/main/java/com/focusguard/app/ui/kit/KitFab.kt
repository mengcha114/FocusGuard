package com.focusguard.app.ui.kit

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton as M3FloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.FloatingActionButton as MiuixFloatingActionButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiFloatingActionButton

@Composable
fun FloatingActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    content: @Composable () -> Unit,
) {
    val c = AppTheme.colors
    when (LocalAppUiKit.current) {
        AppUiKit.FOCUS -> M3FloatingActionButton(
            onClick = onClick, modifier = modifier, shape = shape,
            containerColor = containerColor.appOrElse(c.primaryContainer),
            contentColor = contentColor.appOrElse(c.onPrimaryContainer),
            content = content
        )

        AppUiKit.MOCHI -> {
            val base = MochiButtonDefaults.colors(MochiButtonStyle.Filled)
            MochiFloatingActionButton(
                onClick = onClick, modifier = modifier,
                colors = base.copy(
                    container = containerColor.appOrElse(c.primary),
                    content = contentColor.appOrElse(c.onPrimary)
                ),
                content = content
            )
        }

        AppUiKit.MIUIX -> MiuixFloatingActionButton(
            onClick = onClick, modifier = modifier, shape = shape,
            containerColor = containerColor.appOrElse(c.primary),
            content = content
        )
    }
}
