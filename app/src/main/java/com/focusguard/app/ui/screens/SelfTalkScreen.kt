package com.focusguard.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.SelfTalkItem
import com.focusguard.app.data.SelfTalkStore

/** 自勉句设置：增删改句子 + 每句的确认等待秒数。 */
@Composable
fun SelfTalkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { SelfTalkStore(context) }
    var items by remember { mutableStateOf(store.list()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var editText by remember { mutableStateOf("") }
    var editWait by remember { mutableIntStateOf(5) }

    fun persist(list: List<SelfTalkItem>) {
        items = list
        store.save(list)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "自勉句",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onBack) { Text("返回", fontSize = 13.sp) }
        }
        Text(
            "答题前会随机显示一句；每句的确认按钮会等它自己的秒数才可点。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        items.forEachIndexed { i, item ->
            Surface(
                shape = com.focusguard.app.ui.theme.appCardShape(),
                color = com.focusguard.app.ui.theme.cardContainer(),
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth().clickable {
                    editing = i
                    editText = item.text
                    editWait = item.waitSeconds
                }
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(item.text, fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "确认前等待 ${item.waitSeconds} 秒",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                editing = -1            // -1 = 新增
                editText = ""
                editWait = 5
            }) { Text("添加一句", fontSize = 13.sp) }
        }
    }

    if (editing != null) {
        val idx = editing!!
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (idx >= 0) "编辑自勉句" else "添加自勉句", fontSize = 16.sp) },
            text = {
                Column {
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        label = { Text("想对自己说的话") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("确认前等待：$editWait 秒", fontSize = 12.sp)
                    Slider(
                        value = editWait.toFloat(),
                        onValueChange = { editWait = it.toInt().coerceIn(0, 30) },
                        valueRange = 0f..30f,
                        steps = 29
                    )
                    if (idx >= 0) {
                        TextButton(onClick = {
                            persist(items.filterIndexed { i, _ -> i != idx })
                            editing = null
                        }) { Text("删除这句", fontSize = 13.sp) }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val text = editText.trim()
                        if (text.isNotEmpty()) {
                            val item = SelfTalkItem(text, editWait.coerceIn(0, 30))
                            val next = items.toMutableList()
                            if (idx >= 0) next[idx] = item else next.add(item)
                            persist(next)
                        }
                        editing = null
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text("取消") }
            }
        )
    }
}
