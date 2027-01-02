package com.focusguard.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import com.focusguard.app.ui.kit.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.focusguard.app.data.Settings
import com.focusguard.app.util.PermissionChecker

data class PermissionItem(
    val key: String,
    val title: String,
    val description: String,
    val icon: ImageVector,
    val isGranted: Boolean,
    val isRequired: Boolean = true,
    val actionLabel: String = "授权"
)

@Composable
fun PermissionSetupScreen(
    onFinish: () -> Unit,
    onRequestPermission: (String) -> Unit
) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // 每次回到前台都重新查询系统真实权限状态
    var refreshKey by remember { mutableIntStateOf(0) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshKey++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissions = remember(refreshKey) {
        // listOfNotNull：精确闹钟只有 Android 12+ 才有，低版本不显示（不做假开关）
        listOfNotNull(
            PermissionItem(
                key = "usage_stats",
                title = "应用使用情况（必需）",
                description = "识别前台应用与统计使用时长，请在列表中找到「专注卫士」并开启",
                icon = Icons.Default.QueryStats,
                isGranted = PermissionChecker.isUsageStatsGranted(context)
            ),
            PermissionItem(
                key = "overlay",
                title = "悬浮窗（普通模式锁机需要）",
                description = "全屏锁机界面、**应用封锁遮盖**与警告提示都依赖它。没有它，被锁应用只能" +
                    "退回「踢回桌面 + 封锁页」，会有明显的强制退出感",
                icon = Icons.Default.Layers,
                isGranted = PermissionChecker.canDrawOverlays(context),
                isRequired = false
            ),
            PermissionItem(
                key = "accessibility",
                title = "无障碍服务（强烈建议）",
                description = "锁机顶回、拦截通知栏、屏幕文字预过滤省 token。未开启时锁机仍有效，但防破解能力减弱。\n" +
                    "**有 Shizuku 授权时，点这一项可直接自动开启**，不必进系统设置；" +
                    "没有 Shizuku 时才跳系统设置。\n" +
                    "注意：清理后台或重启后，系统可能把它自动关闭（华为/小米/OPPO 常见），" +
                    "请在系统设置里同时允许本应用「自启动 / 允许后台活动」；关闭后守监会发通知提醒你重开",
                icon = Icons.Default.Accessibility,
                isGranted = PermissionChecker.isAccessibilityEnabled(context),
                isRequired = false
            ),
            PermissionItem(
                key = "screen_capture",
                title = "屏幕录制",
                description = "AI 视觉识别的基础。点击「开始守护」时会弹出系统授权框",
                icon = Icons.Default.Screenshot,
                isGranted = settings.screenCaptureGranted,
                isRequired = false
            ),
            PermissionItem(
                key = "notification",
                title = "通知",
                description = "显示守护状态与检测结果",
                icon = Icons.Default.Notifications,
                isGranted = PermissionChecker.isNotificationGranted(context),
                isRequired = false
            ),
            PermissionItem(
                key = "notification_listener",
                title = "通知使用权（重启辅助）",
                description = "系统会绑定已开启的通知监听服务；主软件进程被清理后，系统可借此重建进程并恢复守护。免 Shizuku 的补充入口，按需开启",
                icon = Icons.Default.Notifications,
                isGranted = androidx.core.app.NotificationManagerCompat
                    .getEnabledListenerPackages(context).contains(context.packageName),
                isRequired = false,
                actionLabel = "去设置"
            ),
            PermissionItem(
                key = "battery",
                title = "忽略电池优化",
                description = "避免后台服务被系统杀掉",
                icon = Icons.Default.BatteryChargingFull,
                isGranted = PermissionChecker.isBatteryOptimizationIgnored(context),
                isRequired = false
            ),
            // 国产 ROM 的「自启动 / 关联启动 / 后台活动」不是 Android 运行时权限，
            // 无法从应用内申请或检测；这里只给出系统入口和路径，样式沿用同一张权限卡片。
            PermissionItem(
                key = "background_keepalive",
                title = "后台运行与保活（系统设置）",
                description = "华为/荣耀：手机管家 → 应用启动管理 → 专注卫士 → 关闭「自动管理」，" +
                    "允许自启动、关联启动、后台活动；再到电池 → 忽略电池优化设为「不限制」，" +
                    "并在权限管理里允许「后台弹出界面」「悬浮窗」。其他品牌在电池/后台管理里设置。" +
                    "本应用「隐藏最近任务」默认开启（守护时离开即移除任务，防止被划掉）；" +
                    "如关闭它保留卡片，请在最近任务里锁定卡片防清理。此项需手动设置，App 无法自动检测。",
                icon = Icons.Default.BatteryChargingFull,
                isGranted = false,
                isRequired = false,
                actionLabel = "去设置"
            ),
            // ── 系统自带的设备管理员（免 root / 免 Shizuku，人人可用） ──
            PermissionItem(
                key = "device_admin",
                title = "设备管理员（系统自带·推荐）",
                description = "系统设置 → 安全 → 设备管理器应用里的那个，不需要 root 与 Shizuku。" +
                    "激活后可用：执法瞬间立即锁屏、锁机期间禁用相机；" +
                    "另外**激活期间系统会禁止卸载本应用**（多一层防破解）。随时可在系统设置里撤销",
                icon = Icons.Default.AdminPanelSettings,
                isGranted = com.focusguard.app.enhance.AdminEnhancer.isActive(context),
                isRequired = false
            ),

            // ── 高级增强（可选，Shizuku/Dhizuku） ──
            PermissionItem(
                key = "shizuku",
                title = "Shizuku 权限自愈（可选）",
                description = "免 Root 提权。授权后自动开启「使用情况访问」与电池优化白名单，权限被 ROM 重置也能自愈",
                icon = Icons.Default.Bolt,
                isGranted = com.focusguard.app.enhance.ShizukuEnhancer.isReady(),
                isRequired = false
            ),
            PermissionItem(
                key = "dhizuku",
                title = "Dhizuku 防退出（可选）",
                description = "授权后锁机进入系统 Lock Task 模式：Home/上滑/最近任务全部被系统禁用，任何手势都无法退出",
                icon = Icons.Default.Security,
                // autoCheck：每次刷新时主动连接 Dhizuku 并检查授权状态（不拉起界面），
                // 授权后回到本页立即显示为已授权
                isGranted = com.focusguard.app.enhance.DhizukuEnhancer.autoCheck(context),
                isRequired = false
            ),
            // ── Android 12+：守护被杀后靠它秒级拉回（14+ 新装默认关闭） ──
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                PermissionItem(
                    key = "exact_alarm",
                    title = "闹钟和提醒（Android 12+）",
                    description = "守护被系统杀掉后靠它秒级拉回、待办到期也能准时提醒。" +
                        "Android 14 起这项默认关闭：不开也能用，但被杀后恢复会慢很多",
                    icon = Icons.Default.Schedule,
                    isGranted = PermissionChecker.canScheduleExactAlarms(context),
                    isRequired = false
                )
            } else null
        )
    }

    val defense = remember(refreshKey) {
        com.focusguard.app.enhance.DefenseStatusReader.evaluate(context)
    }
    var showPreset by remember { mutableStateOf(false) }

    val required = permissions.filter { it.isRequired }
    val grantedCount = required.count { it.isGranted }
    val allGranted = required.all { it.isGranted }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppTheme.colors.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "专注卫士",
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.onBackground
            )
            Text(
                text = "完成必需权限后即可开始守护",
                fontSize = 15.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.65f)
            )

            Spacer(modifier = Modifier.height(4.dp))

            LinearProgressIndicator(
                progress = { if (required.isEmpty()) 1f else grantedCount.toFloat() / required.size },
                modifier = Modifier.fillMaxWidth(),
                color = AppTheme.colors.primary,
                trackColor = AppTheme.colors.onBackground.copy(alpha = 0.08f)
            )
            Text(
                text = "已完成 $grantedCount / ${required.size} 项必需权限",
                fontSize = 12.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
            )

            Spacer(modifier = Modifier.height(8.dp))

            val firstAdvancedIndex = permissions.indexOfFirst {
                it.key == "shizuku" || it.key == "dhizuku"
            }
            permissions.forEachIndexed { index, perm ->
                if (index == firstAdvancedIndex) {
                    Text(
                        text = "以下权限为非必须权限，仅供有需要的用户使用，有一定风险，请谨慎授权",
                        fontSize = 11.sp,
                        color = AppTheme.colors.error.copy(alpha = 0.85f),
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp)
                    )
                }
                PermissionCard(item = perm, onRequest = {
                    // 无障碍：有 Shizuku 授权时直接用 shell 写 secure settings 打开，
                    // 省掉用户去系统设置里手动找服务（失败再退回跳设置流程）
                    if (perm.key == "accessibility") {
                        Toast.makeText(context, "正在用 Shizuku 尝试开启无障碍…", Toast.LENGTH_SHORT).show()
                        Thread {
                            // isReady() 在主线程只读缓存（可能还是冷缓存 false），必须在后台同步刷新
                            val ready = runCatching {
                                com.focusguard.app.enhance.ShizukuEnhancer.isReady()
                            }.getOrDefault(false)
                            if (!ready) {
                                // Shizuku 在跑但还没授权本应用 → 先拉起 Shizuku 授权；
                                // 授权成功后 MainActivity 会自动开启无障碍，不需要再点一次
                                val available = runCatching {
                                    com.focusguard.app.enhance.ShizukuEnhancer.isAvailable()
                                }.getOrDefault(false)
                                mainHandler.post {
                                    if (available) {
                                        Toast.makeText(
                                            context, "先授权 Shizuku，授权后会自动开启无障碍",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        onRequestPermission("shizuku")
                                    } else {
                                        onRequestPermission(perm.key)
                                    }
                                }
                                return@Thread
                            }
                            val ok = runCatching {
                                com.focusguard.app.enhance.ShizukuEnhancer.ensureAccessibility(context)
                            }.getOrDefault(false)
                            mainHandler.postDelayed({
                                refreshKey++
                                if (ok || PermissionChecker.isAccessibilityEnabled(context)) {
                                    Toast.makeText(
                                        context, "已用 Shizuku 开启无障碍",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        context, "Shizuku 写入未生效，转去系统设置",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    onRequestPermission(perm.key)
                                }
                            }, 1200)
                        }.start()
                    } else {
                        onRequestPermission(perm.key)
                    }
                })
            }

            com.focusguard.app.ui.components.AntiCrackStatusCard(
                status = defense,
                onEnable = { showPreset = true }
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = onFinish,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = allGranted,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AppTheme.colors.primaryContainer,
                    disabledContainerColor = AppTheme.colors.surfaceVariant
                )
            ) {
                Text(
                    text = if (allGranted) "完成设置" else "请先完成必需权限",
                    fontSize = 17.sp,
                    color = if (allGranted) {
                        AppTheme.colors.onPrimaryContainer
                    } else {
                        AppTheme.colors.onBackground.copy(alpha = 0.4f)
                    }
                )
            }

            TextButton(
                onClick = onFinish,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("稍后设置，先进入应用", color = AppTheme.colors.onBackground.copy(alpha = 0.5f), fontSize = 13.sp)
            }

            if (showPreset) {
                com.focusguard.app.ui.components.DefensePresetDialog(
                    onDismiss = { showPreset = false },
                    onApplied = {
                        showPreset = false
                        refreshKey++
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(item: PermissionItem, onRequest: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp), border = BorderStroke(1.dp, AppTheme.colors.outline.copy(alpha = 0.6f)), colors = CardDefaults.cardColors(
            containerColor = if (item.isGranted) {
                AppTheme.colors.tertiary.copy(alpha = 0.18f)
            } else {
                AppTheme.colors.surfaceVariant
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(
                            color = if (item.isGranted) AppTheme.colors.tertiary else AppTheme.colors.surfaceVariant,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (item.isGranted) Icons.Default.Check else item.icon,
                        contentDescription = null,
                        tint = AppTheme.colors.onBackground,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AppTheme.colors.onBackground
                        )
                        if (item.isRequired) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "必需",
                                fontSize = 10.sp,
                                color = AppTheme.colors.error
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.description,
                        fontSize = 12.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.55f)
                    )
                }
            }
            if (!item.isGranted) {
                TextButton(onClick = onRequest) {
                    Text(item.actionLabel, color = AppTheme.colors.primary)
                }
            }
        }
    }
}
