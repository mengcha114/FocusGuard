package com.focusguard.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import com.focusguard.app.ui.kit.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.data.Settings
import com.focusguard.app.token.TokenBudget
import com.focusguard.app.ui.theme.glassSurface
import top.yukonga.miuix.kmp.extra.SuperSwitch
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListDisclosure
import ui.feice.mochi.list.MochiListRow
import androidx.compose.material3.ExperimentalMaterial3Api

@Composable
fun SettingsScreen(
    onSave: () -> Unit,
    onOpenTextKeywords: () -> Unit = {},
    onRequestPermission: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val tokenBudget = remember { TokenBudget(context) }

    // ── Shizuku / Dhizuku 授权状态（未授权时隐藏相关设置项） ──────
    // 这两个增强项对普通用户属于「高风险高阶功能」，没授权时点开只有
    // 一堆"未就绪/不生效"，既误导又容易被当成假开关，因此整块隐藏，
    // 授权后（回到本页）自动出现。
    var enhCheckKey by remember { mutableIntStateOf(0) }
    val enhLifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(enhLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) enhCheckKey++
        }
        enhLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { enhLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val shizukuReady = remember(enhCheckKey) {
        com.focusguard.app.enhance.ShizukuEnhancer.isReady()
    }
    val dhizukuReady = remember(enhCheckKey) {
        // 冷启动时内存缓存尚未初始化，用「曾经就绪」的持久标记兜底，
        // 否则已授权用户每次打开设置都看不到这块。
        com.focusguard.app.enhance.DhizukuEnhancer.isReady() ||
            com.focusguard.app.enhance.DhizukuEnhancer.shouldPreferActivity(context)
    }
    val shellEnhanced = shizukuReady || dhizukuReady

    var apiBaseUrl by remember { mutableStateOf(settings.apiBaseUrl) }
    var apiKey by remember { mutableStateOf(settings.apiKey) }
    var modelName by remember { mutableStateOf(settings.modelName) }
    var apiFormat by remember { mutableStateOf(settings.apiFormat) }
    var aiCustomPrompt by remember { mutableStateOf(settings.aiCustomPrompt) }
    var intervalMinutes by remember { mutableStateOf(settings.intervalMinutes.toString()) }
    var confidenceThreshold by remember { mutableStateOf(settings.confidenceThreshold) }
    var consecutiveViolations by remember { mutableStateOf(settings.consecutiveViolations.toString()) }
    var whitelist by remember { mutableStateOf(settings.whitelist) }
    var enforcementMode by remember { mutableStateOf(settings.enforcementMode) }
    var dailyCallLimit by remember { mutableStateOf(settings.dailyCallLimit.toString()) }

    // AI 检出娱乐后的锁机设置
    var aiLockMinutes by remember { mutableIntStateOf(settings.lockMinutesOnViolation) }
    var aiLockStrength by remember { mutableIntStateOf(settings.aiLockStrength) }
    var aiAlertEnabled by remember { mutableStateOf(settings.aiAlertEnabled) }
    var aiAlertDelaySeconds by remember { mutableIntStateOf(settings.aiAlertDelaySeconds) }

    // 智能检测模式
    var smartScheduleEnabled by remember { mutableStateOf(settings.smartScheduleEnabled) }

    // 仅锁该软件时长 / 自定义箴言
    var appBlockMinutes by remember { mutableIntStateOf(settings.appBlockMinutes) }
    var customMottos by remember { mutableStateOf(settings.customMottos) }

    // 降低限制方向修改的答题验证（增强限制无需答题）
    var showVerifyDialog by remember { mutableStateOf(false) }

    // ── API 测试与锁定 ────────────────────────────────────────────
    // 测试通过 → 锁定当前 API；锁定后输入框不可编辑，改 API 需答题。
    var apiLocked by remember { mutableStateOf(settings.apiLocked) }
    // 本次进入设置页是否已通过答题解锁（仅内存状态，退出页面即失效）
    var apiEditUnlocked by remember { mutableStateOf(false) }
    var apiTestTick by remember { mutableIntStateOf(0) }
    var apiTesting by remember { mutableStateOf(false) }
    var apiTestMessage by remember { mutableStateOf<String?>(null) }
    var apiTestOk by remember { mutableStateOf(false) }
    var showApiVerifyDialog by remember { mutableStateOf(false) }

    // Token 节约系统开关
    var tokenSavingEnabled by remember { mutableStateOf(settings.tokenSavingEnabled) }
    var screenHashDedup by remember { mutableStateOf(settings.screenHashDedupEnabled) }
    var screenTextPrefilter by remember { mutableStateOf(settings.screenTextPrefilterEnabled) }
    var decisionCacheEnabled by remember { mutableStateOf(settings.decisionCacheEnabled) }
    var adaptiveInterval by remember { mutableStateOf(settings.adaptiveIntervalEnabled) }

    // 屏幕文字特征关键词（完整词表，默认内置，可增删改）
    var studyKeywords by remember { mutableStateOf(settings.studyKeywords) }
    var entertainmentKeywords by remember { mutableStateOf(settings.entertainmentKeywords) }

    // 隐私保护（敏感应用跳过截屏/文字读取/上传）
    var privacyProtectEnabled by remember { mutableStateOf(settings.privacyProtectEnabled) }
    var contentPrivacyCheck by remember { mutableStateOf(settings.contentPrivacyCheck) }
    var aiPrivacyLearning by remember { mutableStateOf(settings.aiPrivacyLearning) }
    var browserPrivacyFirst by remember { mutableStateOf(settings.browserPrivacyFirst) }
    var textOnlyUpload by remember { mutableStateOf(settings.textOnlyUpload) }
    var redactLogs by remember { mutableStateOf(settings.redactLogs) }
    var builtinPrivacyHints by remember { mutableStateOf(settings.builtinPrivacyHints) }
    var sensitiveApps by remember { mutableStateOf(settings.sensitiveApps) }

    // 权限设置改为**内联渲染**，不再另开 Activity。
    // 之前点开就退出（疑似 Activity 启动/生命周期问题，且拿不到堆栈），
    // 内联在设置页里渲染可以完全绕开这条路径，同时天然继承当前主题。
    var showPermissions by remember { mutableStateOf(false) }
    // 三个子页面（错题本 / 自勉句 / 常见问题）沿用权限页的内联渲染方式
    var subScreen by remember { mutableStateOf("") }
    if (subScreen.isNotEmpty()) {
        when (subScreen) {
            "mistakes" -> com.focusguard.app.ui.screens.MistakeBookScreen(onBack = { subScreen = "" })
            "self_talk" -> com.focusguard.app.ui.screens.SelfTalkScreen(onBack = { subScreen = "" })
            "faq" -> com.focusguard.app.ui.screens.FaqScreen(onBack = { subScreen = "" })
        }
        return
    }
    if (showPermissions) {
        // 直接用项目**原有**的权限页：它带 ON_RESUME 自动刷新、PermissionChecker
        // 的双重判定，以及录屏/设备管理员等完整授权项。之前我另写了一份，
        // 既重复又更弱（instance != null 判无障碍、返回后状态不刷新）。
        com.focusguard.app.ui.screens.PermissionSetupScreen(
            onFinish = { showPermissions = false },
            onRequestPermission = onRequestPermission
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (LocalAppUiKit.current == AppUiKit.FOCUS) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text("设置", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AppTheme.colors.onBackground)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { showPermissions = true }) {
                    Text("权限设置", fontSize = 13.sp)
                }
            }
            // 版本号就放在标题下：排查"改了但没效果"时第一眼就能确认装的是哪一版
            Text(
                text = "专注卫士 v" + com.focusguard.app.BuildConfig.VERSION_NAME +
                    " (vc" + com.focusguard.app.BuildConfig.VERSION_CODE + ")",
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
            )
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "设置",
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    color = AppTheme.colors.onBackground
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "专注卫士 v" + com.focusguard.app.BuildConfig.VERSION_NAME +
                        " (vc" + com.focusguard.app.BuildConfig.VERSION_CODE + ")",
                    fontSize = 12.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
                )
            }
            // 库设计里“权限设置”应是一条可点击的设置行，而不是标题右侧的小按钮。
            Card(modifier = Modifier.fillMaxWidth()) {
                if (LocalAppUiKit.current == AppUiKit.MIUIX) {
                    top.yukonga.miuix.kmp.extra.SuperArrow(
                        title = "权限设置",
                        summary = "无障碍 / 悬浮窗 / 录屏等授权",
                        onClick = { showPermissions = true }
                    )
                } else {
                    MochiListRow(
                        title = "权限设置",
                        subtitle = "无障碍 / 悬浮窗 / 录屏等授权",
                        chevron = true,
                        onClick = { showPermissions = true }
                    )
                }
            }
        }

        // ═══════ 分组一：AI 检测 ═══════
        SettingsGroupHeader("AI 检测")

        // ── API 设置 ──────────────────────────────────────────────
        SettingsSection(title = "API 设置", icon = Icons.Default.Api) {
            // 锁定后四个输入框全部只读；答题解锁后本次进入页面内可编辑；
            // 测试进行中也禁止编辑，避免「测的是旧值、锁的是新值」
            val apiEditable = (!apiLocked || apiEditUnlocked) && !apiTesting

            OutlinedTextField(
                value = apiBaseUrl, onValueChange = { apiBaseUrl = it; apiTestMessage = null },
                label = { Text("API 地址") },
                placeholder = { Text("https://api.moonshot.cn/v1") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                enabled = apiEditable, labelText = "API 地址", placeholderText = "https://api.moonshot.cn/v1", labelAbove = true
)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = apiKey, onValueChange = { apiKey = it; apiTestMessage = null },
                label = { Text("API 密钥") }, placeholder = { Text("sk-...") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                enabled = apiEditable, labelText = "API 密钥", placeholderText = "sk-...", labelAbove = true
)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = modelName, onValueChange = { modelName = it; apiTestMessage = null },
                label = { Text("模型名称") },
                placeholder = { Text("moonshot-v1-8k-vision-preview") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                enabled = apiEditable, labelText = "模型名称", placeholderText = "moonshot-v1-8k-vision-preview", labelAbove = true
)
            Spacer(Modifier.height(10.dp))

            // ── 测试连接 / 锁定状态 ─────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { apiTestTick++ },
                    enabled = !apiTesting,
                    modifier = if (LocalAppUiKit.current == AppUiKit.FOCUS) Modifier.weight(1f) else Modifier,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (apiTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = AppTheme.colors.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("测试中…", fontSize = 14.sp)
                    } else {
                        Text("测试连接", fontSize = 14.sp)
                    }
                }
                if (apiLocked) {
                    OutlinedButton(
                        onClick = {
                            if (com.focusguard.app.data.LockState(context).isLocked) {
                                Toast.makeText(
                                    context,
                                    "锁机期间不能修改 API，锁机结束后再改",
                                    Toast.LENGTH_LONG
                                ).show()
                            } else {
                                showApiVerifyDialog = true
                            }
                        },
                        modifier = if (LocalAppUiKit.current == AppUiKit.FOCUS) Modifier.weight(1f) else Modifier,
                        shape = RoundedCornerShape(12.dp),
                        enabled = !apiTesting
                    ) { Text("修改 API（需答题）", fontSize = 13.sp) }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = when {
                    apiTestMessage != null -> apiTestMessage!!.let {
                        if (apiTestOk) "✓ $it" else "✗ $it"
                    }
                    apiLocked ->
                        "已锁定：该 API 已通过测试，修改需答题验证"
                    else ->
                        "未锁定：点「测试连接」，测试成功后自动锁定该 API"
                },
                fontSize = 11.sp,
                color = when {
                    apiTestMessage == null -> AppTheme.colors.onBackground.copy(alpha = 0.5f)
                    apiTestOk -> AppTheme.colors.primary
                    else -> AppTheme.colors.error
                }
            )

            Spacer(Modifier.height(8.dp))

            // ── 厂商预设一键填充 ────────────────────────
            Text(
                "厂商预设（点击自动填入地址与模型）",
                fontSize = 12.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.55f)
            )
            Spacer(Modifier.height(4.dp))
            val presets = listOf(
                "OpenAI" to Triple("openai", "https://api.openai.com/v1", "gpt-4o-mini"),
                "Kimi" to Triple("openai", "https://api.moonshot.cn/v1", "moonshot-v1-8k-vision-preview"),
                "GLM 智谱" to Triple("openai", "https://open.bigmodel.cn/api/paas/v4", "glm-4v-flash"),
                "通义千问" to Triple("openai", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-vl-max"),
                "Agnes" to Triple("openai", "https://apihub.agnes-ai.com/v1", "agnes-3.0-flash"),
                "Claude" to Triple("anthropic", "https://api.anthropic.com", "claude-3-5-sonnet-latest"),
                "Gemini" to Triple("gemini", "https://generativelanguage.googleapis.com", "gemini-3.1-flash-lite"),
                "自定义 API" to Triple("openai", "", "")
            )
            val focusUi = LocalAppUiKit.current == AppUiKit.FOCUS
            val applyPreset: (Triple<String, String, String>) -> Unit = { cfg ->
                if (cfg.second.isBlank()) {
                    // 点击「自定义 API」：清空三个输入框
                    apiFormat = "openai"
                    apiBaseUrl = ""
                    apiKey = ""
                    modelName = ""
                } else {
                    // 点击预设厂商：把预设填入输入框（API 密钥仍需自己填）
                    apiFormat = cfg.first
                    apiBaseUrl = cfg.second
                    modelName = cfg.third
                }
                // 改动配置后旧的测试结论失效
                apiTestMessage = null
            }
            if (focusUi) {
                presets.chunked(2).forEach { rowPresets ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowPresets.forEach { (name, cfg) ->
                            OutlinedButton(
                                onClick = { applyPreset(cfg) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                enabled = apiEditable
                            ) {
                                Text(name, fontSize = 11.sp)
                            }
                        }
                    }
                }
            } else {
                // 库主题下改为紧凑的横向按钮行，标签保持完整，不再堆 4 行大胶囊。
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presets.forEach { (name, cfg) ->
                        OutlinedButton(
                            onClick = { applyPreset(cfg) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            enabled = apiEditable
                        ) {
                            Text(name, fontSize = 11.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "GLM/千问/DeepSeek 为 OpenAI 兼容格式；Claude 走 /v1/messages；Gemini 走 generateContent；自定义 API 默认按 OpenAI 兼容协议发送",
                fontSize = 10.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.4f)
            )

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = aiCustomPrompt, onValueChange = { aiCustomPrompt = it },
                label = { Text("AI 提醒风格（可选）") },
                placeholder = { Text("例如：检测到娱乐时，用猫娘的口吻撒娇提醒我休息（留空则不设置风格）") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                minLines = 3, labelText = "AI 提醒风格（可选）", placeholderText = "例如：检测到娱乐时，用猫娘的口吻撒娇提醒我休息（留空则不设置风格）", labelAbove = true
)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "附加到 AI 检测提示词末尾",
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
            )
        }

        // ── 隐私保护 ──────────────────────────────────────────────
        SettingsSection(title = "隐私保护", icon = Icons.Default.VerifiedUser) {
            TokenSavingToggle(
                title = "敏感应用保护",
                subtitle = "检测到银行/支付/密码管理等敏感应用时，本轮不截屏、不读取屏幕文字、不上传任何内容",
                icon = Icons.Default.VisibilityOff,
                checked = privacyProtectEnabled,
                onCheckedChange = { privacyProtectEnabled = it },
                highlight = true
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = sensitiveApps, onValueChange = { sensitiveApps = it },
                label = { Text("自定义敏感应用（可选）") },
                placeholder = { Text("包名或应用名片段，逗号分隔，例如：notion, 密码本") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                minLines = 2, labelText = "自定义敏感应用（可选）", placeholderText = "包名或应用名片段，逗号分隔，例如：notion, 密码本", labelAbove = true
)
            Spacer(Modifier.height(10.dp))
            // ── 可选的隐私加固项（都可在设置里开关） ──
            TokenSavingToggle(
                title = "上传前内容检查",
                subtitle = "屏幕文字里识别到身份证号 / 银行卡号 / 验证码时，本轮不上传（浏览器里的网银也拦得住）",
                icon = Icons.Default.Search,
                checked = contentPrivacyCheck,
                onCheckedChange = { contentPrivacyCheck = it }
            )
            TokenSavingToggle(
                title = "仅上传屏幕文字",
                subtitle = "完全不上传截图，只把屏幕文字发给 AI；判定准确率会下降",
                icon = Icons.Default.TextFields,
                checked = textOnlyUpload,
                onCheckedChange = { textOnlyUpload = it }
            )
            TokenSavingToggle(
                title = "AI 参与隐私识别",
                subtitle = "应用类型识别时让 AI 额外标记隐私敏感画面；命中的应用此后直接本地跳过截图（第一次仍需上传）",
                icon = Icons.Default.VisibilityOff,
                checked = aiPrivacyLearning,
                onCheckedChange = { aiPrivacyLearning = it }
            )
            TokenSavingToggle(
                title = "浏览器严格隐私模式",
                subtitle = "浏览器页面读不到文字时不截图上传；会导致网页小游戏等纯图形页面无法识别（默认关，网银已由密码框/敏感词判定拦住）",
                icon = Icons.Default.Language,
                checked = browserPrivacyFirst,
                onCheckedChange = { browserPrivacyFirst = it }
            )
            TokenSavingToggle(
                title = "日志与导出脱敏",
                subtitle = "检测理由里的长数字串打码、超长截断，导出诊断信息时同样处理",
                icon = Icons.Default.Lock,
                checked = redactLogs,
                onCheckedChange = { redactLogs = it }
            )
            TokenSavingToggle(
                title = "内置敏感应用兜底",
                subtitle = "除你自己的列表外，再用内置特征识别银行 / 支付 / 证件 / 文件管理 / 云盘等",
                icon = Icons.Default.Shield,
                checked = builtinPrivacyHints,
                onCheckedChange = { builtinPrivacyHints = it }
            )
            Spacer(Modifier.height(10.dp))
            com.focusguard.app.ui.components.PrivacyStatsRow()
        }

        // ── 检测设置 ──────────────────────────────────────────────
        SettingsSection(
            title = "检测设置",
            icon = Icons.Default.Search,
            defaultExpanded = false,
            summary = "间隔 / 置信度 / 次数"
        ) {
            OutlinedTextField(
                value = intervalMinutes, onValueChange = { intervalMinutes = it },
                label = { Text("基础检测间隔（分钟）") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), labelText = "基础检测间隔（分钟）", labelAbove = true
)
            Spacer(Modifier.height(8.dp))
            Text("置信度阈值: ${(confidenceThreshold * 100).toInt()}%", color = AppTheme.colors.onBackground, fontSize = 14.sp)
            Slider(
                value = confidenceThreshold, onValueChange = { confidenceThreshold = it },
                valueRange = 0.3f..0.95f, modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = consecutiveViolations, onValueChange = { consecutiveViolations = it },
                label = { Text("连续违规触发次数") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), labelText = "连续违规触发次数", labelAbove = true
)
            Spacer(Modifier.height(8.dp))
            // 截屏识别：默认用无障碍截图（不建常驻录屏会话）
            // 切换「截屏识别」后自动重启守护；关掉时需要重新拿共享屏幕授权
            val projLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
            ) { result ->
                val data = result.data
                if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
                    com.focusguard.app.service.MonitorService.startService(context, result.resultCode, data)
                } else {
                    // 取消授权 ⇒ 共享屏幕模式下无法截屏，必须明确告知，别让用户以为守护在跑
                    android.widget.Toast.makeText(
                        context,
                        "没拿到共享屏幕授权，守护没有启动；可再次切换开关重试，或打开「截屏识别」用无障碍截图",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
            val a11yShotSupported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
            var shotDetection by remember {
                mutableStateOf(settings.screenshotDetection && a11yShotSupported)
            }
            com.focusguard.app.ui.components.SwitchRow(
                title = "截屏识别",
                hint = "打开（默认）：用无障碍能力截图识别画面 —— 不弹「共享屏幕」、也不会让系统隐藏通知栏内容（需 Android 11+ 且无障碍已授权，做不到时自动改用共享屏幕）。\n" +
                    "关掉：改用共享屏幕（录屏）识别 —— 兼容所有版本、识别更稳，但每次开始守护要授权共享屏幕，部分机型还会因此隐藏通知栏内容",
                checked = shotDetection,
                enabled = a11yShotSupported
            ) { value ->
                shotDetection = value
                settings.screenshotDetection = value
                // 自动重启守护，不用用户手动再点一次
                val wasRunning = com.focusguard.app.service.MonitorService.isRunning
                if (!wasRunning) {
                    android.widget.Toast.makeText(
                        context, "已保存；下次「开始守护」生效", android.widget.Toast.LENGTH_SHORT
                    ).show()
                } else {
                    android.widget.Toast.makeText(
                        context, "已保存，正在自动重启守护…", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (wasRunning) {
                        com.focusguard.app.service.MonitorService.stop(context)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            if (value && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                                com.focusguard.app.access.GuardAccessibilityService.instance != null
                            ) {
                                // 开着截屏识别 + 无障碍可用 ⇒ 不需要共享屏幕
                                com.focusguard.app.service.MonitorService.startWithoutProjection(context)
                            } else {
                                // 关掉截屏识别 ⇒ 走共享屏幕，并自动代点系统授权框
                                runCatching { com.focusguard.app.enforce.ProjectionConsent.arm() }
                                runCatching {
                                    projLauncher.launch(
                                        com.focusguard.app.service.MonitorService.projectionIntent(context)
                                    )
                                }
                            }
                        }, 800)
                    }
                }, 300)
            }
        }

        // ── Token 节约系统 ────────────────────────────────────────
        // ── 智能检测调度 ──────────────────────────────────────────
        SettingsSection(
            title = "智能检测调度",
            icon = Icons.Default.AutoAwesome,
            defaultExpanded = false,
            summary = "秒级动态间隔"
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("智能模式（秒级动态间隔）", fontSize = 14.sp, color = AppTheme.colors.onBackground)
                    Text(
                        text = "根据风险自动收紧/放宽检测节奏，比固定间隔更准也更省 token",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                    )
                }
                Switch(
                    checked = smartScheduleEnabled,
                    onCheckedChange = { smartScheduleEnabled = it }
                )
            }

            if (smartScheduleEnabled) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "智能模式：根据上面设置的检测时间进行智能调整",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
                )
            } else {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "已关闭：使用固定间隔（上方「检测间隔」分钟数）",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                )
            }
        }

        SettingsSection(
            title = "Token 节约",
            icon = Icons.Default.Savings,
            defaultExpanded = false,
            summary = "省 token 开关与统计"
        ) {
            // 今日统计摘要
            val callsToday = tokenBudget.callsToday
            val savedToday = tokenBudget.savedCallsToday
            val savedPct = tokenBudget.savedPercentToday()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TokenStatChip("今日调用", "$callsToday 次", AppTheme.colors.primary, Modifier.weight(1f))
                TokenStatChip("节约", "$savedToday 次", AppTheme.colors.tertiary, Modifier.weight(1f))
                TokenStatChip("节约率", "$savedPct%", AppTheme.colors.tertiary, Modifier.weight(1f))
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.1f))
            Spacer(Modifier.height(12.dp))

            // 总开关
            TokenSavingToggle(
                title = "Token 节约系统",
                subtitle = "关闭后每次检测均直接调用 AI，消耗更多 token",
                icon = Icons.Default.TrendingDown,
                checked = tokenSavingEnabled,
                highlight = true,
                onCheckedChange = {
                    tokenSavingEnabled = it
                    // 子开关跟随总开关状态同步刷新
                    if (!it) {
                        screenHashDedup = false
                        screenTextPrefilter = false
                        decisionCacheEnabled = false
                        adaptiveInterval = false
                    } else {
                        screenHashDedup = true
                        screenTextPrefilter = true
                        decisionCacheEnabled = true
                        adaptiveInterval = true
                    }
                }
            )

            Spacer(Modifier.height(4.dp))

            // 子开关（总开关关闭时置灰）
            TokenSavingToggle(
                title = "画面去重",
                subtitle = "截图相似时复用上次判定，节省约 40% 调用",
                icon = Icons.Default.Compare,
                checked = screenHashDedup,
                enabled = tokenSavingEnabled,
                onCheckedChange = { screenHashDedup = it }
            )
            TokenSavingToggle(
                title = "屏幕文字预过滤",
                subtitle = "关键词规则命中后不截图、不调 AI（需无障碍权限）",
                icon = Icons.Default.TextFields,
                checked = screenTextPrefilter,
                enabled = tokenSavingEnabled,
                onCheckedChange = { screenTextPrefilter = it }
            )
            TokenSavingToggle(
                title = "判定结果缓存",
                subtitle = "历史相似画面复用大模型结论（TTL 6 小时）",
                icon = Icons.Default.Memory,
                checked = decisionCacheEnabled,
                enabled = tokenSavingEnabled,
                onCheckedChange = { decisionCacheEnabled = it }
            )
            TokenSavingToggle(
                title = "自适应检测间隔",
                subtitle = "专注状态稳定时自动放宽间隔（最多 4×），发现娱乐立即收紧",
                icon = Icons.Default.Speed,
                checked = adaptiveInterval,
                enabled = tokenSavingEnabled,
                onCheckedChange = { adaptiveInterval = it }
            )

            Spacer(Modifier.height(4.dp))
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.1f))
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = dailyCallLimit,
                onValueChange = { dailyCallLimit = it },
                label = { Text("每日最大 AI 调用次数（0 = 不限制）") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                enabled = tokenSavingEnabled, labelText = "每日最大 AI 调用次数（0 = 不限制）", labelAbove = true
)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "达到上限后退化为本地规则判定，功能不中断",
                fontSize = 11.sp,
                color = if (tokenSavingEnabled) AppTheme.colors.onBackground.copy(alpha = 0.45f)
                        else AppTheme.colors.onBackground.copy(alpha = 0.2f)
            )
        }

        // ── 屏幕文字特征关键词（自定义） ──────────────────────────
        SettingsSection(
            title = "屏幕文字特征词",
            icon = Icons.Default.TextFields,
            defaultExpanded = false,
            summary = "学习 / 娱乐特征词"
        ) {
            Text(
                text = "「屏幕文字预过滤」命中这些词时直接判定（不截图、不调 AI）。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenTextKeywords,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = "编辑特征词（${studyKeywords.lines().count { it.isNotBlank() }} + " +
                        "${entertainmentKeywords.lines().count { it.isNotBlank() }} 个词）",
                    color = AppTheme.colors.primary,
                    fontSize = 13.sp
                )
            }
        }

        // ═══════ 分组二：执法与锁机 ═══════
        SettingsGroupHeader("执法与锁机")

        // 通用版没有学段概念，不显示年级卡片
        if (com.focusguard.app.challenge.ChallengeMode.needsGrade()) {
            SettingsSection(title = "答题年级", icon = Icons.Default.School) {
                com.focusguard.app.ui.components.GradeSettingCard()
                var challengeDiff by remember { mutableIntStateOf(settings.challengeDifficulty) }
                Spacer(Modifier.height(12.dp))
                Text(
                    "答题难度",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = AppTheme.colors.onBackground
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "默认", 1 to "简单", 2 to "中等", 3 to "较难").forEach { (v, label) ->
                        com.focusguard.app.ui.kit.FilterChip(
                            selected = challengeDiff == v,
                            onClick = {
                                challengeDiff = v
                                settings.challengeDifficulty = v
                            },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            SettingsSection(
                title = "定时锁机",
                icon = Icons.Default.Schedule,
                defaultExpanded = false,
                summary = "按周定时自动锁机"
            ) {
                com.focusguard.app.ui.components.ScheduledLockCard()
            }
        }

        SettingsSection(
            title = "锁机加固",
            icon = Icons.Default.Lock,
            defaultExpanded = false,
            summary = "加固逐项开关"
        ) {
            com.focusguard.app.ui.components.LockHardeningCard()
        }

        // ── 高级增强：Shizuku / Dhizuku ──────────────────────────
        // 以前未授权时整块隐藏，结果用户根本找不到"去哪里授权"。
        // 现在无条件显示，卡片里给出授权/修复入口。
        run {
            SettingsSection(
                title = "Shizuku / Dhizuku 增强",
                icon = Icons.Default.Security,
                defaultExpanded = false,
                summary = "状态 / 一键修复"
            ) {
                com.focusguard.app.ui.components.ShizukuStatusCard()
                if (!shizukuReady) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                // 拉起 Shizuku 授权弹窗；Shizuku 未运行时需先手动打开它
                                runCatching {
                                    com.focusguard.app.enhance.ShizukuEnhancer.requestPermission()
                                }
                                enhCheckKey++
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("授权 Shizuku", fontSize = 13.sp) }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        context.packageManager
                                            .getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                            ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                            ?: android.content.Intent(
                                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                android.net.Uri.parse("package:moe.shizuku.privileged.api")
                                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("打开 Shizuku", fontSize = 13.sp) }
                    }
                    Text(
                        "Shizuku 需要先在它自己的应用里启动（无线调试或 adb），之后回到这里点授权。Dhizuku 则在 Dhizuku 应用内授予设备所有者。",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onSurfaceVariant
                    )
                }
            }

            // ── 系统级锁机（Dhizuku Lock Task）状态 ──────────────
            SettingsSection(
                title = "系统级锁机（Lock Task）",
                icon = Icons.Default.Security,
                defaultExpanded = false,
                summary = "锁定任务模式"
            ) {
                val lockTaskOn = com.focusguard.app.enhance.LockTaskEnhancer.lockTaskActive
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                lockTaskOn -> "已生效 · 锁机期间系统级封锁"
                                dhizukuReady -> "Dhizuku 已连接 · 锁机时自动进入"
                                else -> "未启用（将使用普通模式）"
                            },
                            fontSize = 14.sp,
                            color = when {
                                lockTaskOn -> AppTheme.colors.tertiary
                                dhizukuReady -> AppTheme.colors.primary
                                else -> AppTheme.colors.onBackground.copy(alpha = 0.6f)
                            }
                        )
                        Text(
                            text = if (dhizukuReady) {
                                "Lock Task 生效后，Home / 上滑 / 最近任务全部失效，无法退出"
                            } else {
                                "安装并激活 Dhizuku 后，锁机将无法被任何手势退出。\n" +
                                    "未生效原因：${com.focusguard.app.enhance.DhizukuEnhancer.lastError.ifBlank { "未连接" }}"
                            },
                            fontSize = 11.sp,
                            color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                        )
                    }
                }
            }
        }

        // ── 执法模式 ──────────────────────────────────────────────
        SettingsSection(title = "执法模式", icon = Icons.Default.Gavel) {
            EnforcementModeSelector(selected = enforcementMode, onSelect = { enforcementMode = it })
        }

        // 这些配置只在「全局锁机」模式下有意义：选了「仅锁该软件」还让用户配锁机时长、
        // 解锁强度、锁机提醒，会让人以为锁机仍会触发（用户反馈的"选择锁应用还提示锁机"）
        if (enforcementMode == Settings.EnforcementMode.LOCK)
            SettingsSection(title = "AI 锁机设置", icon = Icons.Default.Lock) {
            Text(
                text = "AI 判定娱乐并达到连续次数后，按下面的配置自动锁机",
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
            )
            Spacer(Modifier.height(12.dp))

            // 锁机时长
            Text("锁机时长：$aiLockMinutes 分钟", fontSize = 13.sp, color = AppTheme.colors.onBackground)
            Slider(
                value = aiLockMinutes.toFloat(),
                onValueChange = { aiLockMinutes = it.toInt() },
                valueRange = 5f..120f,
                steps = 22
            )

            Spacer(Modifier.height(8.dp))

            // 解锁强度
            Text("解锁强度", fontSize = 13.sp, color = AppTheme.colors.onBackground)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                (1..4).forEach { level ->
                    FilterChip(shape = RoundedCornerShape(10.dp),
                        selected = aiLockStrength == level,
                        onClick = { aiLockStrength = level },
                        label = { Text("$level 级", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (aiLockStrength) {
                    1 -> "1 级：答对 1 道题即可解锁"
                    2 -> "2 级：需连续答对 5 道高难度题"
                    3 -> "3 级：朋友辅助——需朋友解密凯撒密文告知密码"
                    else -> "4 级：无法提前解锁，只能等时间结束"
                },
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
            )

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.1f))
            Spacer(Modifier.height(10.dp))

            // 锁机前提醒
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("锁机前弹出提醒", fontSize = 14.sp, color = AppTheme.colors.onBackground)
                }
                Switch(checked = aiAlertEnabled, onCheckedChange = { aiAlertEnabled = it })
            }

            if (aiAlertEnabled) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (aiAlertDelaySeconds == 0) {
                        "宽限时间：立即锁机"
                    } else {
                        "宽限时间：$aiAlertDelaySeconds 秒"
                    },
                    fontSize = 13.sp,
                    color = AppTheme.colors.onBackground
                )
                Slider(
                    value = aiAlertDelaySeconds.toFloat(),
                    onValueChange = { aiAlertDelaySeconds = it.toInt() },
                    valueRange = 0f..120f,
                    steps = 23
                )
                Text(
                    text = "宽限期内切回学习/工作应用即可免除本次锁机",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                )
            }
        }

        // ── 仅锁该软件时长（只在「仅锁该软件」模式下显示） ────────
        if (enforcementMode == Settings.EnforcementMode.APP_BLOCK)
        SettingsSection(
            title = "仅锁该软件时长",
            icon = Icons.Default.Block,
            defaultExpanded = false,
            summary = "临时封锁时长"
        ) {
            Text(
                text = "判定娱乐后该应用封锁 $appBlockMinutes 分钟",
                fontSize = 12.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.55f)
            )
            Spacer(Modifier.height(10.dp))
            Slider(
                value = appBlockMinutes.toFloat(),
                onValueChange = { appBlockMinutes = it.toInt() },
                valueRange = 5f..240f,
                steps = 46
            )
            Text(
                text = "封锁期内打开该应用会被全屏挡住，退出后其他应用不受影响",
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
            )
        }

        if (enforcementMode == Settings.EnforcementMode.WARN) {
            SettingsSection(
            title = "仅提醒模式",
            icon = Icons.Default.Notifications,
            defaultExpanded = false,
            summary = "提醒与延迟"
        ) {
                Text(
                    "当前只在检测到娱乐时弹一条横幅提醒，不封锁应用、不锁机。",
                    fontSize = 12.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.55f)
                )
            }
        }

        // ═══════ 分组三：外观与习惯 ═══════
        SettingsGroupHeader("外观与习惯")

        // ── 界面主题（含锁机箴言） ────────────────────────────────
        SettingsSection(title = "界面主题", icon = Icons.Default.Palette) {
            com.focusguard.app.ui.components.ThemeCenter()

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(
                color = AppTheme.colors.outline.copy(alpha = 0.25f)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "锁机箴言",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = AppTheme.colors.onBackground.copy(alpha = 0.8f)
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = customMottos,
                onValueChange = { customMottos = it },
                label = { Text("每行一条，留空使用内置箴言") },
                placeholder = { Text("例如：\n自律给我自由\n拒绝拖延，立刻行动") },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 90.dp),
                shape = RoundedCornerShape(12.dp), labelText = "每行一条，留空使用内置箴言", placeholderText = "例如：\n自律给我自由\n拒绝拖延，立刻行动", labelAbove = true
)

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = AppTheme.colors.outline.copy(alpha = 0.25f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { subScreen = "self_talk" }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("自勉句", fontSize = 14.sp, color = AppTheme.colors.onBackground)
                    Text(
                        "答题前随机一句 · 可设等待秒数",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.5f),
                        maxLines = 1
                    )
                }
                Text("管理", fontSize = 12.sp, color = AppTheme.colors.primary)
            }
        }

        // ═══════ 分组四：系统与调试 ═══════
        SettingsGroupHeader("系统与调试")


        // ── 悬浮窗豁免（白名单，修改需答题）───────────────────────
        run {
            var verifyOpen by remember { mutableStateOf(false) }
            var pickerOpen by remember { mutableStateOf(false) }
            var freezeVerifyOpen by remember { mutableStateOf(false) }
            var freezePickerOpen by remember { mutableStateOf(false) }
            var freezeCount by remember { mutableStateOf(settings.freezeWhitelist.size) }
            var count by remember { mutableStateOf(settings.overlayWhitelist.size) }
            SettingsSection(
                title = "应用豁免",
                icon = Icons.Default.Shield,
                defaultExpanded = false,
                summary = "悬浮窗 $count · 冻结 $freezeCount"
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { verifyOpen = true }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("悬浮窗豁免", fontSize = 14.sp, color = AppTheme.colors.onBackground)
                        Text(
                            "锁机时允许弹出悬浮窗 · 当前 $count 个",
                            fontSize = 11.sp,
                            color = AppTheme.colors.onBackground.copy(alpha = 0.5f),
                            maxLines = 1
                        )
                    }
                    Text("管理", fontSize = 12.sp, color = AppTheme.colors.primary)
                }
                HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { freezeVerifyOpen = true }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("冻结豁免", fontSize = 14.sp, color = AppTheme.colors.onBackground)
                        Text(
                            "锁机与 AI 执法都不冻结 · 当前 $freezeCount 个",
                            fontSize = 11.sp,
                            color = AppTheme.colors.onBackground.copy(alpha = 0.5f),
                            maxLines = 1
                        )
                    }
                    Text("管理", fontSize = 12.sp, color = AppTheme.colors.primary)
                }
            }
            if (verifyOpen) {
                com.focusguard.app.ui.components.VerifyDialog(
                    title = "修改悬浮窗豁免需要答题",
                    description = "豁免名单会让应用在锁机期间仍能弹出悬浮窗，属于放宽约束，需要先答对一道题。",
                    confirmText = "验证并修改",
                    onPassed = {
                        verifyOpen = false
                        pickerOpen = true
                    },
                    onCancel = { verifyOpen = false }
                )
            }
            if (pickerOpen) {
                com.focusguard.app.ui.components.OverlayWhitelistDialog(
                    initial = settings.overlayWhitelist,
                    onDismiss = { pickerOpen = false },
                    onConfirm = { picked ->
                        settings.setOverlayWhitelist(picked)
                        count = picked.size
                        pickerOpen = false
                    }
                )
            }

            if (freezeVerifyOpen) {
                com.focusguard.app.ui.components.VerifyDialog(
                    title = "修改冻结豁免需要答题",
                    description = "豁免名单里的应用在锁机与 AI 执法时都不会被冻结，属于放宽约束，需要先答对一道题。",
                    confirmText = "验证并修改",
                    onPassed = { freezeVerifyOpen = false; freezePickerOpen = true },
                    onCancel = { freezeVerifyOpen = false }
                )
            }
            if (freezePickerOpen) {
                com.focusguard.app.ui.components.OverlayWhitelistDialog(
                    initial = settings.freezeWhitelist,
                    title = "冻结豁免",
                    description = "勾选的应用不会被冻结（如系统「主题中心」）。",
                    onDismiss = { freezePickerOpen = false },
                    onConfirm = { picked ->
                        settings.setFreezeWhitelist(picked)
                        freezeCount = picked.size
                        freezePickerOpen = false
                    }
                )
            }
        }

        // ── 调试与导出 ────────────────────────────────────────────
        SettingsSection(
            title = "调试",
            icon = Icons.Default.BugReport,
            defaultExpanded = false,
            summary = "日志与诊断"
        ) {
            var exportMsg by remember { mutableStateOf<String?>(null) }
            Button(
                onClick = {
                    val logStore = com.focusguard.app.data.LogStore(context)
                    val sb = StringBuilder()
                    sb.append("===== 设备信息 =====\n")
                    sb.append("品牌型号：${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
                    sb.append("系统：Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n")
                    sb.append("===== 配置（密钥已脱敏） =====\n")
                    sb.append("API 地址：${settings.apiBaseUrl}\n")
                    sb.append("模型：${settings.modelName}\n")
                    sb.append("检测间隔：${settings.intervalMinutes} 分钟\n")
                    sb.append("执法模式：${settings.enforcementMode.name}\n")
                    sb.append("Token 节约：${if (settings.tokenSavingEnabled) "开" else "关"}\n")
                    sb.append("===== Token 统计 =====\n")
                    sb.append("今日调用：${tokenBudget.callsToday} 次\n")
                    sb.append("今日节约：${tokenBudget.savedCallsToday} 次\n")
                    sb.append("===== AI 调用诊断（最近 ${com.focusguard.app.ai.AiClient.exportDiagnostics().lines().count()} 条） =====\n")
                    // 诊断段落里可能含屏幕内容 / AI 回复原文，导出前同样脱敏
                    sb.append(
                        com.focusguard.app.privacy.Redactor.redact(
                            com.focusguard.app.ai.AiClient.exportDiagnostics(), 4000
                        )
                    )
                    sb.append("\n")
                    sb.append("===== 检测日志 =====\n")
                    sb.append(logStore.exportText())

                    // 写入文件并分享
                    val file = java.io.File(context.cacheDir, "focusguard_export_${System.currentTimeMillis()}.txt")
                    file.writeText(sb.toString())
                    val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, androidx.core.content.FileProvider.getUriForFile(
                            context, "${context.packageName}.fileprovider", file
                        ))
                        putExtra(android.content.Intent.EXTRA_TEXT, "专注卫士诊断信息（也可在聊天中直接复制以下内容）：\n\n${sb.toString()}")
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        val ok = com.focusguard.app.util.LeaveGuard.open(
                            context,
                            android.content.Intent.createChooser(shareIntent, "导出诊断日志")
                        )
                        if (!ok) {
                            android.widget.Toast.makeText(
                                context, "没有可分享的应用", android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                        exportMsg = "已生成诊断日志，请选择分享方式"
                    }.onFailure {
                        exportMsg = "导出失败：${it.message}"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = com.focusguard.app.ui.theme.cardContainer())
            ) {
                Icon(Icons.Default.Share, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("导出诊断日志", fontSize = 15.sp)
            }
            exportMsg?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 12.sp, color = AppTheme.colors.tertiary)
            }

            Spacer(Modifier.height(10.dp))
            Spacer(Modifier.height(4.dp))
            Text(
                text = "包含设备信息、配置（密钥脱敏）、Token 统计与检测日志，排查问题时可分享给开发者",
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
            )
        }

        // ═══════ 关于与更新 ═══════
        SettingsSection(
            title = "关于与更新",
            icon = Icons.Default.Refresh,
            defaultExpanded = false,
            summary = "版本与更新"
        ) {
            // 自动检测更新（打开应用时静默查、24 小时一次）
            var autoUpdate by remember { mutableStateOf(settings.autoCheckUpdate) }
            com.focusguard.app.ui.components.SwitchRow(
                title = "自动检测更新",
                hint = "打开应用时静默检查一次（最多 24 小时一次）；发现新版本会弹提醒，" +
                    "弹窗里选过「不再提示」会把它关掉",
                checked = autoUpdate,
                enabled = true
            ) { value ->
                autoUpdate = value
                settings.autoCheckUpdate = value
                android.widget.Toast.makeText(
                    context, "已自动保存", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            // 测试版通道：CI 构建
            var betaChannel by remember { mutableStateOf(settings.updateBetaChannel) }
            com.focusguard.app.ui.components.SwitchRow(
                title = "测试版通道（CI 构建）",
                hint = "打开后检测的是每次构建自动覆盖的测试版（不稳定、可能有问题）；" +
                    "关掉则只检测正式版。切换后会重新提醒一次",
                checked = betaChannel,
                enabled = true
            ) { value ->
                betaChannel = value
                settings.updateBetaChannel = value
                // 换通道后允许再提醒一次
                settings.updatePromptedTag = ""
                android.widget.Toast.makeText(
                    context, "已自动保存", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            Spacer(Modifier.height(6.dp))
            var updateMsg by remember { mutableStateOf<String?>(null) }
            var updateUrl by remember { mutableStateOf<String?>(null) }
            var checking by remember { mutableStateOf(false) }
            Button(
                onClick = {
                    if (checking) return@Button
                    checking = true
                    updateMsg = "正在检查…"
                    updateUrl = null
                    Thread {
                        // 手动检测同样要遵守「测试版通道」开关：
                        // 之前这里固定调用 check()，等于永远只查正式版，
                        // 所以打开测试版通道后仍然提示「已是最新」。
                        val beta = settings.updateBetaChannel
                        val installedAt = runCatching {
                            context.packageManager
                                .getPackageInfo(context.packageName, 0).lastUpdateTime
                        }.getOrDefault(0L)
                        val result = runCatching {
                            com.focusguard.app.update.UpdateChecker.check(
                                beta = beta,
                                installedAt = installedAt
                            )
                        }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            checking = false
                            settings.lastUpdateCheckAt = System.currentTimeMillis()
                            result.onSuccess { info ->
                                if (info == null) {
                                    updateMsg = "已是最新版本 v" +
                                        com.focusguard.app.update.UpdateChecker.currentVersion()
                                } else {
                                    updateMsg = "发现新版本 " + info.tag + "，点下面的按钮下载"
                                    updateUrl = info.downloadUrl
                                    // 手动查过就不必再自动弹一次提醒
                                    settings.updatePromptedTag = info.tag
                                }
                            }.onFailure { e ->
                                updateMsg = "检查更新失败：" + (e.message ?: e.javaClass.simpleName)
                            }
                        }
                    }.start()
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = com.focusguard.app.ui.theme.cardContainer()
                )
            ) {
                Text(if (checking) "检查中…" else "检测更新", fontSize = 15.sp)
            }
            updateMsg?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 12.sp, color = AppTheme.colors.tertiary)
            }
            updateUrl?.let { url ->
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        val ok = com.focusguard.app.util.LeaveGuard.open(
                            context,
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(url)
                            )
                        )
                        if (!ok) {
                            runCatching {
                                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(
                                    android.content.ClipData.newPlainText("更新链接", url)
                                )
                            }
                            android.widget.Toast.makeText(
                                context, "打不开浏览器，下载链接已复制到剪贴板",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("下载新版本", fontSize = 15.sp)
                }
            }
        }

        // ═══════ 开源软件声明 ═══════
        SettingsSection(
            title = "开源软件声明",
            icon = Icons.Default.Code,
            defaultExpanded = false,
            summary = "第三方开源组件与许可证"
        ) {
            val components = listOf(
                Triple(
                    "AndroidLiquidGlass（backdrop，含底栏交互移植）",
                    "Apache-2.0",
                    "https://github.com/Kyant0/AndroidLiquidGlass"
                ),
                Triple(
                    "Mochi Compose 0.8.8（mochi-compose / mochi-m3 / mochi-ios / mochi-nothing）",
                    "Apache-2.0",
                    "https://github.com/feice11/mochi-compose"
                ),
                Triple(
                    "Miuix 0.8.8",
                    "Apache-2.0",
                    "https://github.com/compose-miuix-ui/miuix"
                ),
                Triple(
                    "Jetpack Compose / Material3",
                    "Apache-2.0",
                    "https://developer.android.com/jetpack/compose"
                ),
                Triple("OkHttp", "Apache-2.0", "https://square.github.io/okhttp/"),
                Triple(
                    "Shizuku API",
                    "MIT",
                    "https://github.com/RikkaApps/Shizuku-API"
                ),
                Triple("Dhizuku API", "MIT", "https://github.com/iamr0s/Dhizuku-API"),
                Triple(
                    "AndroidHiddenApiBypass",
                    "Apache-2.0",
                    "https://github.com/LSPosed/AndroidHiddenApiBypass"
                ),
                Triple(
                    "compose-markdown",
                    "MIT",
                    "https://github.com/jeziellago/compose-markdown"
                ),
                Triple(
                    "Kotlin Coroutines",
                    "Apache-2.0",
                    "https://github.com/Kotlin/kotlinx.coroutines"
                ),
                Triple(
                    "完整第三方许可文本",
                    "THIRD_PARTY_NOTICES.md",
                    "https://github.com/mengcha114/FocusGuard/blob/main/THIRD_PARTY_NOTICES.md"
                ),
                Triple(
                    "题库数据许可（学段版）",
                    "各数据集条款",
                    "https://github.com/mengcha114/FocusGuard/blob/main/app/src/edu/assets/question_bank_LICENSE.txt"
                )
            )
            components.forEachIndexed { index, (name, license, url) ->
                if (index > 0) {
                    HorizontalDivider(
                        color = AppTheme.colors.onBackground.copy(alpha = 0.08f)
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            com.focusguard.app.util.LeaveGuard.open(
                                context,
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(url)
                                )
                            )
                        }
                        .padding(vertical = 10.dp)
                ) {
                    Text(
                        name,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = AppTheme.colors.onBackground
                    )
                    Text(
                        "$license · $url",
                        fontSize = 10.sp,
                        color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                    )
                }
            }
        }

        // 设置最下方的低调卸载入口（4 个挽留弹窗 + 5 道题；沿用现有弹窗/配色风格）
        com.focusguard.app.ui.components.UninstallSection()

        // 底部留白：避开悬浮底部导航（之前最后一项被导航栏压住）
        Spacer(Modifier.height(96.dp))

        // ── 自动保存 ─────────────────────────────────────────────
        // 任一设置变化即持久化，无需手动点保存（onChange 即生效）。
        fun saveAll() {
            settings.apiBaseUrl = apiBaseUrl
            settings.apiKey = apiKey
            settings.modelName = modelName
            settings.apiFormat = apiFormat
            settings.aiCustomPrompt = aiCustomPrompt
            settings.intervalMinutes = intervalMinutes.toIntOrNull() ?: 3
            settings.confidenceThreshold = confidenceThreshold
            settings.consecutiveViolations = consecutiveViolations.toIntOrNull() ?: 2
            settings.whitelist = whitelist
            settings.enforcementMode = enforcementMode
            settings.tokenSavingEnabled = tokenSavingEnabled
            settings.screenHashDedupEnabled = screenHashDedup
            settings.screenTextPrefilterEnabled = screenTextPrefilter
            settings.decisionCacheEnabled = decisionCacheEnabled
            settings.adaptiveIntervalEnabled = adaptiveInterval
            settings.dailyCallLimit = dailyCallLimit.toIntOrNull() ?: 120
            tokenBudget.dailyCallLimit = settings.dailyCallLimit
            // AI 检出娱乐后的锁机配置
            settings.lockMinutesOnViolation = aiLockMinutes.coerceIn(1, 480)
            settings.aiLockStrength = aiLockStrength
            settings.aiAlertEnabled = aiAlertEnabled
            settings.aiAlertDelaySeconds = aiAlertDelaySeconds.coerceIn(0, 120)
            // 仅锁该软件时长 + 自定义箴言
            settings.studyKeywords = studyKeywords
            settings.entertainmentKeywords = entertainmentKeywords
            settings.smartScheduleEnabled = smartScheduleEnabled
            settings.appBlockMinutes = appBlockMinutes.coerceIn(1, 480)
            settings.customMottos = customMottos
            // 隐私保护
            settings.privacyProtectEnabled = privacyProtectEnabled
            settings.contentPrivacyCheck = contentPrivacyCheck
            settings.aiPrivacyLearning = aiPrivacyLearning
            settings.browserPrivacyFirst = browserPrivacyFirst
            settings.textOnlyUpload = textOnlyUpload
            settings.redactLogs = redactLogs
            settings.builtinPrivacyHints = builtinPrivacyHints
            settings.sensitiveApps = sensitiveApps
        }

        // ── 测试连接（成功后自动锁定当前 API） ────────────────────
        // 用递增计数器触发，且**不在 effect 内回写该 key**。
        // 之前用布尔开关并在 effect 里置回 false，会导致 key 变化 →
        // effect 被取消重启 → 网络请求在第一个挂起点被取消，
        // apiTesting 永远停留在 true，界面一直显示「测试中」。
        LaunchedEffect(apiTestTick) {
            if (apiTestTick == 0) return@LaunchedEffect
            apiTesting = true
            apiTestMessage = null
            // 双保险：即便底层 HttpClient 因系统 DNS 卡死，也不会无限「测试中」
            val report = try {
                kotlinx.coroutines.withTimeout(45_000L) {
                    com.focusguard.app.ai.AiClient()
                        .testConnection(apiBaseUrl.trim(), apiKey.trim(), modelName.trim(), apiFormat)
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                com.focusguard.app.ai.ApiTestReport(
                    ok = false,
                    message = "测试超时（45 秒），请检查网络或 API 地址",
                    latencyMs = 0L
                )
            } catch (e: Exception) {
                com.focusguard.app.ai.ApiTestReport(
                    ok = false,
                    message = "测试异常：${e.message ?: e.javaClass.simpleName}",
                    latencyMs = 0L
                )
            }
            apiTesting = false
            apiTestOk = report.ok
            if (report.ok) {
                // 测试用的是 trim 后的值；落盘前先归一化，
                // 避免「测试通过但实际请求带着首尾空白而鉴权失败」
                apiBaseUrl = apiBaseUrl.trim()
                apiKey = apiKey.trim()
                modelName = modelName.trim()
                // 先保存再锁定：锁定指纹取自持久化后的真实配置
                saveAll()
                // 密钥走 Keystore 加密落盘，个别机型可能写入失败。
                // 若不校验就锁定，会出现「测试通过、检测却用空密钥」的假锁定。
                if (settings.apiKey != apiKey.trim()) {
                    apiTestOk = false
                    apiTestMessage = "密钥保存失败（系统安全存储不可用），请重启应用后重试"
                    Toast.makeText(
                        context,
                        "密钥保存失败，未锁定；请重启应用后重试",
                        Toast.LENGTH_LONG
                    ).show()
                    return@LaunchedEffect
                }
                settings.lockApi()
                apiLocked = true
                apiEditUnlocked = false
                apiTestMessage = "连接成功（${report.latencyMs}ms），已锁定当前 API"
                Toast.makeText(context, "API 测试通过，已锁定当前接口", Toast.LENGTH_SHORT).show()
            } else {
                apiTestMessage = report.message
                Toast.makeText(context, "API 测试失败：${report.message}", Toast.LENGTH_LONG).show()
            }
        }

        // ── 方向判定：修改是否在「降低对自己的限制」 ──────────────
        // 增强限制（锁得更久/更容易触发/更难解锁）→ 直接保存；
        // 降低限制（缩短锁机/更难触发/更容易解锁）→ 需答题验证（防被监管对象篡改）。
        // 判定改为「收紧白名单」：只有明确是收紧（或纯外观）的改动可直接保存，
        // 其余任何改动一律视为放宽、需答题。旧实现逐项列举放宽项，漏掉了
        // 白名单 / 敏感应用 / 置信度 / API 配置 / 提示词 / 调用上限等，
        // 改这些即可让 AI 检测失效。
        fun isLoosening(): Boolean {
            fun snap(
                lockMin: Int, appBlock: Int, violations: Int, strength: Int,
                mode: Settings.EnforcementMode, interval: Int, alertDelay: Int,
                confidence: Int, smart: Boolean, alert: Boolean,
                white: String, tokenOn: Boolean, hashOn: Boolean,
                textOn: Boolean, cacheOn: Boolean, adaptiveOn: Boolean
            ) = com.focusguard.app.data.SettingsDiff.Snapshot(
                lockMinutes = lockMin,
                appBlockMinutes = appBlock,
                consecutiveViolations = violations,
                lockStrength = strength,
                enforceRank = com.focusguard.app.data.SettingsDiff.enforceRank(mode),
                intervalMinutes = interval,
                alertDelaySeconds = alertDelay,
                confidencePercent = confidence,
                smartScheduleEnabled = smart,
                alertEnabled = alert,
                whitelist = white.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                tokenSaving = tokenOn, hashDedup = hashOn, textPrefilter = textOn,
                decisionCache = cacheOn, adaptiveInterval = adaptiveOn
            )
            val old = snap(
                settings.lockMinutesOnViolation, settings.appBlockMinutes,
                settings.consecutiveViolations, settings.aiLockStrength,
                settings.enforcementMode, settings.intervalMinutes,
                settings.aiAlertDelaySeconds, (settings.confidenceThreshold * 100).toInt(),
                settings.smartScheduleEnabled, settings.aiAlertEnabled,
                settings.whitelist, settings.tokenSavingEnabled, settings.screenHashDedupEnabled,
                settings.screenTextPrefilterEnabled, settings.decisionCacheEnabled,
                settings.adaptiveIntervalEnabled
            )
            val new = snap(
                aiLockMinutes, appBlockMinutes,
                consecutiveViolations.toIntOrNull() ?: settings.consecutiveViolations,
                aiLockStrength, enforcementMode,
                intervalMinutes.toIntOrNull() ?: settings.intervalMinutes,
                aiAlertDelaySeconds.coerceIn(0, 120), (confidenceThreshold * 100).toInt(),
                smartScheduleEnabled, aiAlertEnabled, whitelist,
                tokenSavingEnabled, screenHashDedup, screenTextPrefilter,
                decisionCacheEnabled, adaptiveInterval
            )
            return com.focusguard.app.data.SettingsDiff.isLoosening(old, new)
        }

        /**
         * 锁机期间禁止修改的「检测相关配置」。
         *
         * 这些项本身不算放宽（改提示词、换模型、调隐私开关都是正常操作，不需要答题），
         * 但它们都能让检测失效或用来绕过（例如把娱乐应用加进敏感列表就不再检测），
         * 所以只在锁机期间拒绝修改，锁机结束后随便改。
         */
        fun isBlockedDuringLock(): Boolean {
            val lines = { s: String -> s.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() }
            return apiBaseUrl != settings.apiBaseUrl ||
                apiKey != settings.apiKey ||
                modelName != settings.modelName ||
                apiFormat != settings.apiFormat ||
                aiCustomPrompt != settings.aiCustomPrompt ||
                privacyProtectEnabled != settings.privacyProtectEnabled ||
                // 配额改小 = 等于关掉 AI 检测：锁机期间禁止改（平时自由改，不答题）
                (dailyCallLimit.toIntOrNull() ?: settings.dailyCallLimit) != settings.dailyCallLimit ||
                sensitiveApps != settings.sensitiveApps ||
                lines(studyKeywords) != lines(settings.studyKeywords) ||
                lines(entertainmentKeywords) != lines(settings.entertainmentKeywords) ||
                contentPrivacyCheck != settings.contentPrivacyCheck ||
                aiPrivacyLearning != settings.aiPrivacyLearning ||
                browserPrivacyFirst != settings.browserPrivacyFirst ||
                textOnlyUpload != settings.textOnlyUpload ||
                builtinPrivacyHints != settings.builtinPrivacyHints
        }

        /** 放宽验证被取消：界面值回滚到已保存的设置（旧实现不回滚，界面显示与实际不符）。 */
        fun revertUnsaved() {
            apiBaseUrl = settings.apiBaseUrl
            apiKey = settings.apiKey
            modelName = settings.modelName
            apiFormat = settings.apiFormat
            aiCustomPrompt = settings.aiCustomPrompt
            intervalMinutes = settings.intervalMinutes.toString()
            confidenceThreshold = settings.confidenceThreshold
            consecutiveViolations = settings.consecutiveViolations.toString()
            whitelist = settings.whitelist
            enforcementMode = settings.enforcementMode
            tokenSavingEnabled = settings.tokenSavingEnabled
            screenHashDedup = settings.screenHashDedupEnabled
            screenTextPrefilter = settings.screenTextPrefilterEnabled
            decisionCacheEnabled = settings.decisionCacheEnabled
            adaptiveInterval = settings.adaptiveIntervalEnabled
            dailyCallLimit = settings.dailyCallLimit.toString()
            aiLockMinutes = settings.lockMinutesOnViolation
            aiLockStrength = settings.aiLockStrength
            aiAlertEnabled = settings.aiAlertEnabled
            aiAlertDelaySeconds = settings.aiAlertDelaySeconds
            studyKeywords = settings.studyKeywords
            entertainmentKeywords = settings.entertainmentKeywords
            smartScheduleEnabled = settings.smartScheduleEnabled
            appBlockMinutes = settings.appBlockMinutes
            privacyProtectEnabled = settings.privacyProtectEnabled
            sensitiveApps = settings.sensitiveApps
            contentPrivacyCheck = settings.contentPrivacyCheck
            aiPrivacyLearning = settings.aiPrivacyLearning
            browserPrivacyFirst = settings.browserPrivacyFirst
            textOnlyUpload = settings.textOnlyUpload
            redactLogs = settings.redactLogs
            builtinPrivacyHints = settings.builtinPrivacyHints
        }

        // ── 自动保存 ─────────────────────────────────────────────
        // 任一设置变化即持久化（onChange 即生效；含初始组合的一次写入，无害）。
        // 防抖提示：停止操作 2 秒后弹出「已自动保存」；
        // 方向为「降低限制」时不直接保存，改为弹答题验证。
        var isFirstSave by remember { mutableStateOf(true) }
        LaunchedEffect(
            apiBaseUrl, apiKey, modelName, apiFormat, aiCustomPrompt,
            intervalMinutes, confidenceThreshold, consecutiveViolations, whitelist,
            enforcementMode, tokenSavingEnabled, screenHashDedup,
            screenTextPrefilter, decisionCacheEnabled, adaptiveInterval, dailyCallLimit,
            aiLockMinutes, aiLockStrength, aiAlertEnabled, aiAlertDelaySeconds,
            appBlockMinutes, customMottos, smartScheduleEnabled,
            studyKeywords, entertainmentKeywords,
            privacyProtectEnabled, sensitiveApps,
            contentPrivacyCheck, aiPrivacyLearning, browserPrivacyFirst,
            textOnlyUpload, redactLogs, builtinPrivacyHints
        ) {
            if (isFirstSave) {
                // 首次组合：只保存不提示（避免一进页面就弹"已保存"）
                isFirstSave = false
                saveAll()
                return@LaunchedEffect
            }
            // 防抖：状态变化后等 2 秒（期间再变化会取消重启），无变化才处理
            kotlinx.coroutines.delay(2000)
            if (isBlockedDuringLock() && com.focusguard.app.data.LockState(context).isLocked) {
                revertUnsaved()
                saveAll()
                Toast.makeText(context, "锁机期间不能修改检测与隐私配置，锁机结束后再改", Toast.LENGTH_LONG).show()
            } else if (isLoosening() && com.focusguard.app.data.LockState(context).isLocked) {
                // 锁机中（含暂停）：放宽类改动一律拒绝，答题也不行
                revertUnsaved()
                saveAll()
                Toast.makeText(context, "锁机期间不能放宽限制，已恢复原设置", Toast.LENGTH_LONG).show()
            } else if (isLoosening()) {
                // 降低限制：弹答题验证（通过后才保存）
                if (!showVerifyDialog) showVerifyDialog = true
            } else {
                saveAll()
                try {
                    Toast.makeText(context, "已自动保存", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    // Toast 失败不影响
                }
            }
        }

        // ── 降低限制的答题验证对话框（答错即换题、错 5 次冷却 1 分钟、换题 5 次） ──
        if (showVerifyDialog) {
            com.focusguard.app.ui.components.VerifyDialog(
                title = "放宽限制需先答题",
                    hard = true,
                description = "你正在放宽限制，请先答对一道题。",
                confirmText = "验证并保存",
                onPassed = {
                    showVerifyDialog = false
                    saveAll()
                    Toast.makeText(context, "已自动保存", Toast.LENGTH_SHORT).show()
                },
                onCancel = {
                    showVerifyDialog = false
                    revertUnsaved()
                    Toast.makeText(context, "已恢复原设置", Toast.LENGTH_SHORT).show()
                }
            )
        }

        // ── 修改已锁定的 API 需先答题 ─────────────────────────────
        if (showApiVerifyDialog) {
            com.focusguard.app.ui.components.VerifyDialog(
                title = "修改 API 需先答题",
                description = "API 接口已锁定（已通过连接测试）。修改地址、密钥、模型或协议前，请先答对一道题。",
                confirmText = "验证并解锁",
                onPassed = {
                    showApiVerifyDialog = false
                    settings.unlockApi()
                    apiLocked = false
                    apiEditUnlocked = true
                    apiTestMessage = null
                    Toast.makeText(
                        context,
                        "已解锁，可修改 API；修改后请重新测试连接以再次锁定",
                        Toast.LENGTH_LONG
                    ).show()
                },
                onCancel = { showApiVerifyDialog = false }
            )
        }

        Text(
            text = "设置自动保存，改动即时生效",
            fontSize = 11.sp,
            color = AppTheme.colors.onBackground.copy(alpha = 0.4f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )

        Spacer(Modifier.height(16.dp + com.focusguard.app.ui.theme.LocalLiquidBottomBarPadding.current))
    }
}

/** Token 节约系统的单项开关。 */
@Composable
private fun TokenSavingToggle(
    title: String,
    subtitle: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    highlight: Boolean = false
) {
    if (LocalAppUiKit.current == AppUiKit.MIUIX) {
        SuperSwitch(
            title = title,
            summary = subtitle,
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            startAction = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (highlight) AppTheme.colors.tertiary else AppTheme.colors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        )
        return
    }
    if (LocalAppUiKit.current == AppUiKit.MOCHI) {
        MochiListRow(
            title = title,
            subtitle = subtitle,
            enabled = enabled,
            leading = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (highlight) AppTheme.colors.tertiary else AppTheme.colors.primary,
                    modifier = Modifier.size(20.dp)
                )
            },
            trailing = {
                MochiSwitch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    enabled = enabled
                )
            }
        )
        return
    }
    val contentAlpha = if (enabled) 1f else 0.35f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = (if (highlight) AppTheme.colors.tertiary else AppTheme.colors.primary)
                .copy(alpha = contentAlpha),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = if (highlight) 15.sp else 14.sp,
                fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium,
                color = AppTheme.colors.onBackground.copy(alpha = contentAlpha)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f * contentAlpha)
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AppTheme.colors.onBackground,
                checkedTrackColor = if (highlight) AppTheme.colors.tertiary else AppTheme.colors.primaryContainer
            )
        )
    }
}

/** Token 统计小卡片。 */
@Composable
private fun TokenStatChip(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.15f),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = color)
            Spacer(Modifier.height(2.dp))
            Text(text = label, fontSize = 10.sp, color = AppTheme.colors.onBackground.copy(alpha = 0.55f))
        }
    }
}

@Composable
/** 设置分组标题（分隔不同类别，让设置页更清晰）。 */
private fun SettingsGroupHeader(title: String) {
    when (LocalAppUiKit.current) {
        AppUiKit.MIUIX -> top.yukonga.miuix.kmp.basic.SmallTitle(text = title)
        AppUiKit.MOCHI -> ui.feice.mochi.list.MochiListSectionHeader(text = title)
        AppUiKit.FOCUS -> {
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.primary,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
            )
        }
    }
}

/**
 * 设置分组卡片：**可折叠**（点标题栏切换，带展开/收起动画），展开状态记在本地偏好里。
 *
 * 设置项越来越多（20 多个分组），全部平铺后要滚很久、也难找；冷门分组默认收起，
 * 收起时在标题右侧显示一行摘要，既能一眼看状态，又不占地方。
 */
@Composable
fun SettingsSection(
    title: String,
    icon: ImageVector,
    defaultExpanded: Boolean = true,
    summary: String? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val uiPrefs = remember {
        context.getSharedPreferences("focus_guard_settings_ui", android.content.Context.MODE_PRIVATE)
    }
    val prefKey = "expanded_$title"
    var expanded by remember(title) {
        mutableStateOf(uiPrefs.getBoolean(prefKey, defaultExpanded))
    }
    val arrow = animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = tween(durationMillis = 200),
        label = "settingsArrow"
    )

    val glassOn = com.focusguard.app.ui.theme.isGlassActive()
    // 圆角跟随「外观 → 圆角」设置（之前写死 12dp，改了滑杆没反应）
    val cardShape = com.focusguard.app.ui.theme.appCardShape()
    val toggleExpanded: () -> Unit = {
        expanded = !expanded
        uiPrefs.edit().putBoolean(prefKey, expanded).apply()
    }
    if (LocalAppUiKit.current == AppUiKit.MIUIX) {
        // Miuix：分组卡片内用官方 SuperArrow 作为折叠行，箭头/行高/字体均来自库。
        Card(modifier = Modifier.fillMaxWidth()) {
            top.yukonga.miuix.kmp.extra.SuperArrow(
                title = title,
                summary = summary,
                startAction = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = AppTheme.colors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                },
                onClick = toggleExpanded
            )
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(tween(120))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                ) {
                    content()
                }
            }
        }
        return
    }
    if (LocalAppUiKit.current == AppUiKit.MOCHI) {
        // Mochi：使用库自带的折叠行，展开/箭头/高度动画都由 Mochi 提供。
        Card(modifier = Modifier.fillMaxWidth()) {
            MochiListDisclosure(
                title = title,
                expanded = expanded,
                onExpandedChange = { open ->
                    expanded = open
                    uiPrefs.edit().putBoolean(prefKey, open).apply()
                },
                subtitle = summary,
                leading = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = AppTheme.colors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                },
                content = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    ) {
                        content()
                    }
                }
            )
        }
        return
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(
                shape = cardShape,
                tint = AppTheme.colors.surfaceVariant,
                surfaceAlpha = 0.30f
            ),
        shape = cardShape,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = if (glassOn) null else BorderStroke(
            1.dp,
            AppTheme.colors.outline.copy(alpha = 0.6f)
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (glassOn) Color.Transparent
            else com.focusguard.app.ui.theme.cardContainer()
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = toggleExpanded)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = AppTheme.colors.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AppTheme.colors.onBackground
                )
                Spacer(modifier = Modifier.weight(1f))
                if (!expanded && summary != null) {
                    Text(
                        text = summary,
                        fontSize = 12.sp,
                        color = AppTheme.colors.onSurfaceVariant,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = AppTheme.colors.onSurfaceVariant,
                    modifier = Modifier
                        .size(22.dp)
                        .rotate(arrow.value)
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(tween(120))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    content()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnforcementModeSelector(
    selected: Settings.EnforcementMode,
    onSelect: (Settings.EnforcementMode) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Settings.EnforcementMode.entries.forEach { mode ->
            val (label, icon) = when (mode) {
                Settings.EnforcementMode.LOCK -> "全局锁机" to Icons.Default.Lock
                Settings.EnforcementMode.APP_BLOCK -> "仅锁该软件" to Icons.Default.Block
                Settings.EnforcementMode.WARN -> "仅提醒" to Icons.Default.Notifications
            }
            val isSelected = mode == selected

            FilterChip(shape = RoundedCornerShape(10.dp),
                selected = isSelected,
                onClick = { onSelect(mode) },
                label = { Text(label, fontSize = 12.sp) },
                leadingIcon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        text = when (selected) {
            Settings.EnforcementMode.LOCK -> "检测到娱乐后全屏锁机，需答题或等时间结束才能继续使用手机"
            Settings.EnforcementMode.APP_BLOCK -> "检测到娱乐后只封锁该应用：打开即被挡住，退出后其他应用不受影响，封锁时长见下方设置"
            Settings.EnforcementMode.WARN -> "只弹横幅提醒，不锁机"
        },
        fontSize = 11.sp,
        color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
    )
}
