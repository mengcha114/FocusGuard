package com.focusguard.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.MistakeRecord
import com.focusguard.app.data.MistakeStore

/**
 * 错题本：样式参照备忘录（卡片列表 + 展开看解析）。
 */
@Composable
fun MistakeBookScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MistakeStore(context) }
    var items by remember { mutableStateOf(store.all()) }
    var open by remember { mutableStateOf(-1) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "错题本",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.weight(1f))
            if (items.isNotEmpty()) {
                TextButton(onClick = { store.clear(); items = emptyList(); open = -1 }) {
                    Text("清空", fontSize = 13.sp)
                }
            }
            TextButton(onClick = onBack) { Text("返回", fontSize = 13.sp) }
        }

        if (items.isEmpty()) {
            Text(
                "还没有错题。做题答错时会自动记在这里（三位数加法验证题不记）。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Column
        }

        items.forEachIndexed { i, r ->
            val expanded = open == i
            Surface(
                shape = com.focusguard.app.ui.theme.appCardShape(),
                color = com.focusguard.app.ui.theme.cardContainer(),
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { open = if (expanded) -1 else i }
                        .padding(14.dp)
                ) {
                    Text(
                        r.question,
                        fontSize = 14.sp,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        r.options.forEach { o ->
                            Text(o, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "答案：${r.answer}    我的：${r.myAnswer.ifBlank { "（未作答）" }}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                        if (r.explanation.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "解析：${r.explanation}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
