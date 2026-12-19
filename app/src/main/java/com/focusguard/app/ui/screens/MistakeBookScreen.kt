package com.focusguard.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.MistakeStore
import com.focusguard.app.data.Settings
import com.focusguard.app.ui.theme.FocusColors
import com.focusguard.app.ui.theme.glassSurface
import com.focusguard.app.ui.theme.isGlassActive

/**
 * 错题本：样式照着备忘录（返回箭头 + 标题 + 玻璃卡片列表）。
 */
@Composable
fun MistakeBookScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MistakeStore(context) }
    val settings = remember { Settings(context) }
    val palette = remember(settings.themeMode) {
        FocusColors.paletteFor(settings.themeMode, context)
    }
    var items by remember { mutableStateOf(store.all()) }
    var open by remember { mutableStateOf(-1) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 顶栏：与备忘录一致（返回箭头 + 标题 + 右侧操作）
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = palette.text
                )
            }
            Text(
                "错题本",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text
            )
            Spacer(Modifier.weight(1f))
            if (items.isNotEmpty()) {
                TextButton(onClick = { store.clear(); items = emptyList(); open = -1 }) {
                    Text("清空", fontSize = 12.sp, color = palette.accent)
                }
            }
        }

        if (items.isEmpty()) {
            Text(
                "还没有错题。做题答错时会自动记在这里（三位数加法验证题不记）。",
                fontSize = 13.sp,
                color = palette.haze
            )
            return@Column
        }

        items.forEachIndexed { i, r ->
            val expanded = open == i
            // 圆角跟随 设置→外观 里的「圆角」滑杆（之前写死 12dp，和其它卡片不一致）
            val shape = com.focusguard.app.ui.theme.appCardShape()
            val cardModifier = if (isGlassActive()) {
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .glassSurface(shape = shape, tint = palette.card, surfaceAlpha = 0.26f)
            } else {
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(palette.card)
                    .border(1.dp, palette.line.copy(alpha = 0.7f), shape)
            }
            Column(
                cardModifier
                    .clickable { open = if (expanded) -1 else i }
                    .padding(horizontal = 12.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = r.question,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        color = palette.text,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (expanded) {
                    Spacer(Modifier.height(8.dp))
                    r.options.forEach { o ->
                        Text(o, fontSize = 13.sp, color = palette.haze)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "答案：${r.answer}    我的：${r.myAnswer.ifBlank { "（未作答）" }}",
                        fontSize = 13.sp,
                        color = palette.error
                    )
                    if (r.explanation.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("解析：${r.explanation}", fontSize = 13.sp, color = palette.haze)
                    }
                } else {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "答案 ${r.answer} · 我的 ${r.myAnswer.ifBlank { "未作答" }}",
                        fontSize = 11.sp,
                        color = palette.faint
                    )
                }
            }
        }
    }
}
