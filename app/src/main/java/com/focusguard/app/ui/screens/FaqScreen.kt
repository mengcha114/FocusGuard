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

/** 常见问题页面（可折叠条目）。 */
@Composable
fun FaqScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(0) }
    var unfreezeResult by remember { mutableStateOf<String?>(null) }
    val advanced = remember {
        runCatching {
            com.focusguard.app.enhance.ShizukuEnhancer.isReady() ||
                com.focusguard.app.enhance.DhizukuEnhancer.isReady()
        }.getOrDefault(false)
    }

    val entries = buildList {
        add("如果软件未解冻怎么办" to "")
        if (advanced) add("应用被误冻结了怎么办" to "")
        add("锁机没生效 / 被悬浮窗盖住" to "确认「悬浮窗」权限已开、无障碍服务已连接；锁机时尽量不要开带悬浮窗的应用。")
        add("权限要开哪些" to "设置右上角「权限设置」里逐项看：悬浮窗、无障碍、使用情况、通知是必需项。")
        add("答题时想打草稿" to "答题页底部有个「✎」按钮，点开就是草稿纸；草稿纸也可以双指缩放、换页，底部有橡皮和尺寸。")
        add("API 使用教程" to "到「设置 → AI 检测 → API 设置」里填三项：\n1) API 地址：OpenAI 兼容接口，例 https://api.openai.com/v1\n2) API Key：服务商给你的密钥\n3) 模型名称：例 gpt-4o-mini 或 deepseek-chat\n填完保存，用它下面的「测试连接」确认能通。页面里还有「清空聊天」等开关，按需开。")
        add("答题难度调不到更低" to "设置 → 答题年级 → 答题难度 里选「简单」；它只影响锁机答题，设置类的验证题本来就是三位数加法。")
        add("更新与数据" to "数据都在本机；卸载应用会清掉全部记录与题库进度。")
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
                "常见问题",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onBack) { Text("返回", fontSize = 13.sp) }
        }

        entries.forEachIndexed { i, (title, body) ->
            Surface(
                shape = com.focusguard.app.ui.theme.appCardShape(),
                color = com.focusguard.app.ui.theme.cardContainer(),
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { open = if (open == i) -1 else i }
                        .padding(14.dp)
                ) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    if (open == i) {
                        Spacer(Modifier.height(8.dp))
                        when {
                            title == "如果软件未解冻怎么办" -> {
                                Text(
                                    "锁机结束后，被冻结的应用会自动解冻。如果还有应用打不开，点下面按钮一次性解开全部。",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = {
                                    Thread {
                                        val (freed, left) = runCatching {
                                            com.focusguard.app.enhance.LockPolicies
                                                .forceUnfreezeAllSuspended(context.applicationContext)
                                        }.getOrDefault(0 to 0)
                                        unfreezeResult = "已解开 $freed 个，仍剩 $left 个"
                                    }.start()
                                }) { Text("一键解冻全部", fontSize = 13.sp) }
                                unfreezeResult?.let {
                                    Spacer(Modifier.height(6.dp))
                                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
                                }
                            }
                            title == "应用被误冻结了怎么办" -> {
                                Text(
                                    "到「应用管控」里找到该应用 → 打开「冻结豁免」→ 保存（需答题）。也可以在设置里「冻结豁免」里加。",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            else -> {
                                Text(body, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
