package com.focusguard.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Security
import com.focusguard.app.ui.kit.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.enhance.DefenseStatus
import com.focusguard.app.enhance.DefenseStatusReader
import com.focusguard.app.enhance.DhizukuEnhancer
import com.focusguard.app.enhance.LockPolicies
import com.focusguard.app.enhance.ShizukuEnhancer
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.extra.SuperSwitch
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListRow

/**
 * 设置页的加固 / 增强 / 关于卡片。
 *
 * 方向规则：**打开**这些开关是收紧限制 ⇒ 直接保存；**关闭**是放宽限制 ⇒
 * 需要答题（复用 VerifyDialog / AttemptGuard 的同一套规则），锁机期间一律拒绝关闭。
 */
@Composable
fun LockHardeningCard() {
    val context = LocalContext.current
    var freeze by remember { mutableStateOf(LockPolicies.isFreezeEnabled(context)) }
    var blockReset by remember { mutableStateOf(LockPolicies.isBlockResetEnabled(context)) }
    // 回到前台时重新判断可用性：去 Shizuku/Dhizuku 授权完回来，这里要立刻反映出来
    var refreshKey by remember { mutableIntStateOf(0) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refreshKey++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val dzReady = remember(refreshKey) { DhizukuEnhancer.isReady() }
    val adminActive = remember(refreshKey) {
        com.focusguard.app.enhance.AdminEnhancer.isActive(context)
    }
    val shizukuReady = remember(refreshKey) { ShizukuEnhancer.isReady() }
    val canFreeze = dzReady || shizukuReady
    val defense = remember(refreshKey) { DefenseStatusReader.evaluate(context) }
    var showPreset by remember { mutableStateOf(false) }

    // 待答题才能执行的"关闭防破解开关"动作（答对才落地，取消则开关状态与磁盘都不变）
    var pendingSecurityOff by remember { mutableStateOf<(() -> Unit)?>(null) }

    /**
     * 返回 true = 已处理（要么弹了答题、要么锁机期拒绝），调用方不要再直接 apply。
     */
    fun guardedSecurityOff(currentlyOn: Boolean, next: Boolean, apply: () -> Unit): Boolean {
        if (!com.focusguard.app.data.SecurityToggles.isSecuritySwitchOff(currentlyOn, next)) {
            return false
        }
        if (com.focusguard.app.data.LockState(context).shouldBlockNow) {
            android.widget.Toast.makeText(
                context, "锁机期间不能关闭防破解开关", android.widget.Toast.LENGTH_LONG
            ).show()
            return true
        }
        pendingSecurityOff = apply
        return true
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AntiCrackStatusCard(status = defense, onEnable = { showPreset = true })
        GuardianCompanionCard()

        SwitchRow(
            title = "锁机期间冻结娱乐应用",
            hint = if (canFreeze) {
                "锁机时冻结游戏、视频、社交类应用，解锁自动解冻"
            } else {
                "需要 Dhizuku 或 Shizuku 授权后才能使用"
            },
            checked = freeze && canFreeze,
            enabled = canFreeze
        ) { value ->
            val apply = {
                freeze = value
                LockPolicies.setFreezeEnabled(context, value)
                android.widget.Toast.makeText(
                    context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(freeze, value, apply)) apply()
        }

        SwitchRow(
            title = "锁机期间禁止恢复出厂设置",
            hint = if (dzReady) "需 Dhizuku，仅锁机期间生效" else "需要 Dhizuku 授权",
            checked = blockReset && dzReady,
            enabled = dzReady
        ) { value ->
            val apply = {
                blockReset = value
                LockPolicies.setBlockResetEnabled(context, value)
                android.widget.Toast.makeText(
                    context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(blockReset, value, apply)) apply()
        }

        HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))

        val settings = remember { com.focusguard.app.data.Settings(context) }

        // 不在最近任务里显示（与其它设置项同款开关）
        var hideRecents by remember { mutableStateOf(settings.hideFromRecents) }
        SwitchRow(
            title = "隐藏最近任务",
            hint = "默认关闭：保留最近任务卡片，方便在系统里锁定卡片防止被一键清理；开启后离开应用即从最近任务移除",
            checked = hideRecents,
            enabled = true
        ) { value ->
            hideRecents = value
            settings.hideFromRecents = value
            android.widget.Toast.makeText(
                context, "已自动保存", android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        // 没有 Shizuku/Dhizuku 的用户：用系统「强行停止」把被锁应用真正停掉
        var forceStop by remember { mutableStateOf(settings.forceStopUnlocked) }
        SwitchRow(
            title = "无授权时用「强行停止」停掉被锁应用",
            hint = "没有授权时，由无障碍代你「强行停止」被锁应用",
            checked = forceStop,
            enabled = true
        ) { value ->
            val apply = {
                forceStop = value
                settings.forceStopUnlocked = value
                android.widget.Toast.makeText(
                    context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(forceStop, value, apply)) apply()
        }

        // 重启后不必手动授权录屏：由无障碍替用户点掉系统授权弹窗
        var autoGrant by remember { mutableStateOf(settings.autoGrantProjection) }
        SwitchRow(
            title = "重启后自动授权屏幕录制",
            hint = "替你点掉录屏授权弹窗，不用手动确认",
            checked = autoGrant,
            enabled = true
        ) { value ->
            autoGrant = value
            settings.autoGrantProjection = value
            android.widget.Toast.makeText(
                context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        // 防「截屏后交给外部 AI 识别」：主界面也禁止截屏/录屏（锁机/答题/封锁页强制）
        var blockShot by remember { mutableStateOf(settings.blockScreenshots) }
        SwitchRow(
            title = "禁止截屏与录屏",
            hint = "锁机时禁止截图录屏（此开关只影响主界面）",
            checked = blockShot,
            enabled = true
        ) { value ->
            val apply = {
                blockShot = value
                settings.blockScreenshots = value
                android.widget.Toast.makeText(
                    context, "已自动保存（返回主界面立即生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(blockShot, value, apply)) apply()
        }

        // 锁机页「屏幕固定」（系统自带能力，不需要 Shizuku/Dhizuku）
        var pinning by remember { mutableStateOf(settings.pinningLock) }
        SwitchRow(
            title = "锁机时固定锁机页",
            hint = "用系统「屏幕固定」钉住锁机页，Home/最近任务/通知栏都按不动",
            checked = pinning,
            enabled = true
        ) { value ->
            val apply = {
                pinning = value
                settings.pinningLock = value
                android.widget.Toast.makeText(
                    context, "已自动保存（下次锁机生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(pinning, value, apply)) apply()
        }

        // 拦住系统「退出屏幕固定」确认框（默认关：保留逃生手势）
        var blockUnpin by remember { mutableStateOf(settings.blockPinningEscape) }
        SwitchRow(
            title = "拦住\"退出屏幕固定\"确认框",
            hint = "拦住系统的退出屏幕固定手势（忘密码时只能长按电源键重启）",
            checked = blockUnpin,
            enabled = true
        ) { value ->
            val apply = {
                blockUnpin = value
                settings.blockPinningEscape = value
                android.widget.Toast.makeText(
                    context, "已自动保存（下次锁机生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(blockUnpin, value, apply)) apply()
        }

        // 锁机期间收起电源菜单（关机/重启）
        var blockPower by remember { mutableStateOf(settings.blockPowerMenu) }
        SwitchRow(
            title = "锁机时拦住关机/重启菜单",
            hint = "收起关机/重启菜单；长按电源键 10 秒仍可硬重启",
            checked = blockPower,
            enabled = true
        ) { value ->
            val apply = {
                blockPower = value
                settings.blockPowerMenu = value
                android.widget.Toast.makeText(
                    context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(blockPower, value, apply)) apply()
        }

        // 陌生人/语音助手守卫
        var stranger by remember { mutableStateOf(settings.strangerGuard) }
        SwitchRow(
            title = "锁机时阻拦悬浮窗/语音助手",
            hint = "锁机期间盖住锁机页的悬浮窗、语音助手等先顶回，反复出现就冻结；关闭后允许它们盖在锁机页上",
            checked = stranger,
            enabled = true
        ) { value ->
            val apply = {
                stranger = value
                settings.strangerGuard = value
                android.widget.Toast.makeText(
                    context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            if (!guardedSecurityOff(stranger, value, apply)) apply()
        }

        // 开机后自动恢复守护（默认开）：拉起应用并在界面就绪后自动请求录屏授权
        var autoResume by remember { mutableStateOf(settings.autoResumeGuardOnBoot) }
        SwitchRow(
            title = "开机后自动恢复守护",
            hint = "开机后自动恢复守护并点掉录屏授权",
            checked = autoResume,
            enabled = true
        ) { value ->
            autoResume = value
            settings.autoResumeGuardOnBoot = value
            android.widget.Toast.makeText(
                context, "已自动保存（下次开机生效）", android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        Text(
            "锁机期间的系统加固（逐项即时保存、**不需要答题**；只在锁机期间生效，锁机结束自动撤销）",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = AppTheme.colors.onBackground.copy(alpha = 0.7f)
        )
        Text(
            "默认开启",
            fontSize = 11.sp,
            color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
        )
        // 只列出"当前权限下能真正生效"的项：未授权 Dhizuku/Shizuku/设备管理员时，
        // 高级加固一律不显示（用户要求：没授权只显示一般设置），授权后自动出现。
        // 冻结可走 Shizuku，隐藏目前只走 Dhizuku；检测不需要特权。
        fun hardeningUsable(i: LockPolicies.Hardening) = when (i) {
            LockPolicies.Hardening.CRACK_FREEZE -> canFreeze
            LockPolicies.Hardening.CRACK_HIDE -> dzReady
            LockPolicies.Hardening.CRACK_DETECT -> true
            else -> dzReady || (i.adminCapable && adminActive)
        }
        val hiddenHardening = LockPolicies.Hardening.entries.count { !hardeningUsable(it) }
        LockPolicies.Hardening.entries.filter { it.defaultOn && hardeningUsable(it) }.forEach { item ->
            var on by remember(item.key) {
                mutableStateOf(LockPolicies.isHardeningEnabled(context, item))
            }
            val usable = dzReady || (item.adminCapable && adminActive)
            SwitchRow(
                title = item.label,
                hint = if (usable) item.hint else item.hint + "（需要 Dhizuku 就绪，当前不生效）",
                checked = on,
                enabled = true
            ) { value ->
                val apply = {
                    on = value
                    LockPolicies.setHardeningEnabled(context, item, value)
                    android.widget.Toast.makeText(
                        context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                // 打开（收紧）直接生效；关闭（放宽）需要答题
                if (!guardedSecurityOff(on, value, apply)) apply()
            }
        }
        Text(
            "可选加固（默认关闭，按需打开）",
            fontSize = 11.sp,
            color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
        )
        LockPolicies.Hardening.entries.filterNot { it.defaultOn }.filter { hardeningUsable(it) }.forEach { item ->
            var on by remember(item.key) {
                mutableStateOf(LockPolicies.isHardeningEnabled(context, item))
            }
            val usable = dzReady || (item.adminCapable && adminActive)
            SwitchRow(
                title = item.label,
                hint = if (usable) item.hint else item.hint + "（需要 Dhizuku 就绪，当前不生效）",
                checked = on,
                enabled = true
            ) { value ->
                val apply = {
                    on = value
                    LockPolicies.setHardeningEnabled(context, item, value)
                    android.widget.Toast.makeText(
                        context, "已自动保存（锁机期间生效）", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                // 打开（收紧）直接生效；关闭（放宽）需要答题
                if (!guardedSecurityOff(on, value, apply)) apply()
            }
        }

        if (hiddenHardening > 0) {
            Text(
                "另有 $hiddenHardening 项高级加固需要 Dhizuku 授权或开启系统设备管理员，授权后会自动出现在这里",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
            )
        }

        // 关闭防破解/硬化开关：先答题（与设置页"放宽限制"同一套 AttemptGuard 规则）
        pendingSecurityOff?.let { apply ->
            com.focusguard.app.ui.components.VerifyDialog(
                title = "关闭防破解开关需要先答题",
                    hard = true,
                description = "这些开关是锁机期间的防线，关闭属于放宽限制。本题由应用本地题库按你的年级" +
                    "出题，与 AI 无关；答错立即换题，错 5 次要等 1 分钟。",
                confirmText = "验证并关闭",
                onPassed = {
                    val action = pendingSecurityOff
                    pendingSecurityOff = null
                    action?.invoke()
                },
                onCancel = { pendingSecurityOff = null }
            )
        }

        if (showPreset) {
            DefensePresetDialog(
                onDismiss = { showPreset = false },
                onApplied = {
                    showPreset = false
                    freeze = LockPolicies.isFreezeEnabled(context)
                    blockReset = LockPolicies.isBlockResetEnabled(context)
                    refreshKey++
                }
            )
        }
    }
}

/** 防破解的事实状态卡：只报已开启/未开启与具体缺口，不做「最强」评级。 */
@Composable
fun AntiCrackStatusCard(status: DefenseStatus, onEnable: () -> Unit) {
    val active = status.antiCrackRequested && status.antiCrackEffective
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, AppTheme.colors.outline.copy(alpha = 0.6f)),
        colors = CardDefaults.cardColors(
            containerColor = if (active) {
                AppTheme.colors.tertiary.copy(alpha = 0.18f)
            } else {
                AppTheme.colors.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "防破解",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = AppTheme.colors.onSurface
            )
            Text(
                status.antiCrackLabel,
                fontSize = 13.sp,
                color = if (active) AppTheme.colors.primary else AppTheme.colors.onSurfaceVariant
            )
            Text(
                "锁机方式：${status.lockPath}",
                fontSize = 11.sp,
                color = AppTheme.colors.onSurfaceVariant
            )
            if (status.gaps.isNotEmpty()) {
                Text(
                    status.gaps.take(4).joinToString("\n"),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = AppTheme.colors.onSurfaceVariant
                )
                if (status.gaps.size > 4) {
                    Text(
                        "另有 ${status.gaps.size - 4} 项缺口，见权限设置",
                        fontSize = 11.sp,
                        color = AppTheme.colors.onSurfaceVariant
                    )
                }
            }
            Button(
                onClick = onEnable,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (status.antiCrackRequested) "重新应用推荐组合" else "一键开启推荐防破解")
            }
        }
    }
}

/**
 * 开启推荐防破解组合的确认框。收紧限制不可撤销式误触，沿用项目里的 3 秒确认。
 */
@Composable
fun DefensePresetDialog(onDismiss: () -> Unit, onApplied: () -> Unit) {
    val context = LocalContext.current
    var countdown by remember { mutableIntStateOf(3) }
    LaunchedEffect(Unit) {
        while (countdown > 0) {
            delay(1000)
            countdown--
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Security, null, tint = AppTheme.colors.primary) },
        title = { Text("开启防破解") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("将打开以下推荐项（只收紧，不会放宽任何现有设置）：")
                Text("· 锁机时冻结/隐藏破解与自动化工具")
                Text("· 禁止强停/清数据、禁安装、禁卸载、禁 USB、禁调试、禁止恢复出厂、强制自动时间")
                Text("需要 Shizuku 或 Dhizuku 的项，会在授权后自动生效；没授权的项会在状态卡里显示为缺口，不会假装已生效。")
                Text("已开启的项可在本页逐项关闭（关闭需要答题）。")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    LockPolicies.enableRecommendedDefense(context)
                    android.widget.Toast.makeText(
                        context, "已保存；需要授权的项会在授权后自动生效", android.widget.Toast.LENGTH_LONG
                    ).show()
                    onApplied()
                },
                enabled = countdown == 0,
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (countdown > 0) "确认（$countdown）" else "确认开启")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
internal fun SwitchRow(
    title: String,
    hint: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    if (LocalAppUiKit.current == AppUiKit.MIUIX) {
        SuperSwitch(
            title = title,
            summary = hint,
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled
        )
        return
    }
    if (LocalAppUiKit.current == AppUiKit.MOCHI) {
        MochiListRow(
            title = title,
            subtitle = hint,
            enabled = enabled,
            trailing = {
                MochiSwitch(
                    checked = checked,
                    onCheckedChange = onChange,
                    enabled = enabled
                )
            }
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) AppTheme.colors.onSurface
                else AppTheme.colors.onSurface.copy(alpha = 0.45f)
            )
            if (hint != null) {
                Text(hint, fontSize = 11.sp, lineHeight = 16.sp,
                    color = AppTheme.colors.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Shizuku / Dhizuku 增强状态：逐项显示是否生效，附一键修复。 */
@Composable
fun ShizukuStatusCard() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val online = remember(tick) { ShizukuEnhancer.isAvailable() }
    val granted = remember(tick) { ShizukuEnhancer.isPermissionGranted() }
    val dzReady = remember(tick) { DhizukuEnhancer.isReady() }
    val a11y = remember(tick) { com.focusguard.app.util.PermissionChecker.isAccessibilityEnabled(context) }
    val usage = remember(tick) { com.focusguard.app.util.PermissionChecker.isUsageStatsGranted(context) }
    // 锁机期冻结 + AI 对话手动冻结一起显示。
    // 枚举已安装应用、取应用标签都是 IO，放到后台线程算，避免卡住设置页组合线程。
    var frozenCount by remember { mutableIntStateOf(0) }
    var suspendedList by remember { mutableStateOf<List<String>>(emptyList()) }
    var crackCount by remember { mutableIntStateOf(0) }
    var crackNames by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(tick) {
        val app = context.applicationContext
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val matched = com.focusguard.app.enhance.CrackGuard.matched(app)
            val pm = app.packageManager
            Triple(
                LockPolicies.allFrozen(app).size,
                LockPolicies.suspendedOnDevice(app),
                matched.map { pkg ->
                    runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    }.getOrDefault(pkg)
                }.sorted()
            )
        }
        frozenCount = result.first
        suspendedList = result.second
        crackCount = result.third.size
        crackNames = result.third
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusRow("Shizuku 服务", online, if (online) "已连接" else "未安装或未启动")
        StatusRow("Shizuku 授权", granted, if (granted) "已授权本应用" else "未授权")
        StatusRow("Dhizuku（系统级锁机）", dzReady, DhizukuEnhancer.lastError.ifBlank { "已就绪" })
        StatusRow("无障碍服务", a11y, if (a11y) "已开启" else "未开启（锁机拦截失效）")
        StatusRow("使用情况访问", usage, if (usage) "已授权" else "未授权（无法识别前台应用）")
        // 系统自带设备管理员：免 Dhizuku 的「立即锁屏 / 禁相机 / 密码解锁」，激活期间系统还会禁止卸载本应用
        val overlayOk = remember(tick) { android.provider.Settings.canDrawOverlays(context) }
        StatusRow(
            "悬浮窗权限",
            overlayOk,
            if (overlayOk) "已授权" else "未授权（应用封锁只能退回「踢回桌面 + 封锁页」）"
        )
        val adminActive = remember(tick) { com.focusguard.app.enhance.AdminEnhancer.isActive(context) }
        StatusRow(
            "系统设备管理员",
            adminActive,
            if (adminActive) "已激活（期间系统禁止卸载本应用）" else "未激活"
        )
        if (!adminActive) {
            OutlinedButton(onClick = {
                if (com.focusguard.app.enhance.AdminEnhancer.isActive(context)) {
                    android.widget.Toast.makeText(
                        context, "已经是设备管理员了", android.widget.Toast.LENGTH_SHORT
                    ).show()
                    return@OutlinedButton
                }
                com.focusguard.app.util.LeaveGuard.markLeaving()
                val ok = runCatching {
                    context.startActivity(
                        com.focusguard.app.enhance.AdminEnhancer
                            .activationIntent(context)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }.getOrDefault(false)
                if (!ok) {
                    // 有些 ROM 不响应 ACTION_ADD_DEVICE_ADMIN，退回系统「设备管理器应用」页
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    android.widget.Toast.makeText(
                        context,
                        "系统未响应激活请求，已跳到安全设置，请手动进入「设备管理器应用」",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }) { Text("申请设备管理员") }
        }
        if (crackCount > 0) {
            Text(
                "识别到 $crackCount 个破解/自动化工具（锁机期间按加固开关冻结或隐藏）：" +
                    crackNames.joinToString("、").take(80),
                fontSize = 11.sp, color = AppTheme.colors.error
            )
        }
        Text(
            "锁机加固：已启用 ${LockPolicies.enabledHardeningCount(context)} 项" +
                "（在「加固」卡里逐项开关；需要 Dhizuku，未就绪时会在就绪后自动生效）",
            fontSize = 11.sp, color = AppTheme.colors.onSurfaceVariant
        )
        // AI 对话下达的冻结属于「放宽需答题」的范围：设置页解冻同样要先答题，
        // 否则这里的「强制解冻 / 全部解冻」就成了绕过答题的后门。
        fun needsQuiz(): Boolean = runCatching {
            LockPolicies.hasPersistentFreeze(context.applicationContext)
        }.getOrDefault(false)
        var pendingUnfreezeAction by remember { mutableStateOf<(() -> Unit)?>(null) }
        fun guardedUnfreeze(action: () -> Unit) {
            if (needsQuiz()) pendingUnfreezeAction = action else action()
        }

        // 强制解冻：由用户选路径。挂起是按施加者记录的，选对了才解得开。
        fun runUnfreeze(by: String?) {
            guardedUnfreeze {
                Thread {
                    val ok = LockPolicies.forceUnfreeze(context.applicationContext, by)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(
                            context,
                            if (ok) "已解冻" else "仍未解开：请确认 Dhizuku 已就绪 / Shizuku 已启动，再试一次",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        tick++
                    }
                }.start()
            }
        }
        var showUnfreezeDialog by remember { mutableStateOf(false) }
        if (frozenCount > 0) {
            Text(
                "冻结中：$frozenCount 个应用。正常应在锁机结束后自动解冻；" +
                    "若一直没解开，点下面「强制解冻」并选择路径",
                fontSize = 11.sp, color = AppTheme.colors.error
            )
            OutlinedButton(onClick = { showUnfreezeDialog = true }) { Text("强制解冻") }
            if (showUnfreezeDialog) {
                AlertDialog(
                    onDismissRequest = { showUnfreezeDialog = false },
                    title = { Text("强制解冻 $frozenCount 个应用") },
                    text = {
                        Text(
                            "挂起状态是按「施加者」记录的：当初用 Dhizuku 冻结的，就得用 Dhizuku 解" +
                                "（Shizuku 的 pm unsuspend 会返回成功但解不开）。不确定就选「两条都试」。"
                        )
                    },
                    confirmButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                showUnfreezeDialog = false; runUnfreeze("dhizuku")
                            }) { Text("用 Dhizuku") }
                            TextButton(onClick = {
                                showUnfreezeDialog = false; runUnfreeze("shizuku")
                            }) { Text("用 Shizuku") }
                            TextButton(onClick = {
                                showUnfreezeDialog = false; runUnfreeze(null)
                            }) { Text("两条都试") }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showUnfreezeDialog = false }) {
                            Text("取消", color = AppTheme.colors.onSurfaceVariant)
                        }
                    },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
                )
            }
        }
        // 记录之外的兜底：系统里真正处于挂起状态的应用（旧版本可能把记录清掉了）
        if (suspendedList.isNotEmpty()) {
            Text(
                "检测到 ${suspendedList.size} 个应用仍处于系统挂起状态（冻结记录可能已丢失）。" +
                    "点「全部解冻」一次性解开",
                fontSize = 11.sp, color = AppTheme.colors.error
            )
            OutlinedButton(onClick = {
                guardedUnfreeze {
                    Thread {
                        val (freed, left) = LockPolicies.forceUnfreezeAllSuspended(context.applicationContext)
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            android.widget.Toast.makeText(
                                context,
                                if (left == 0) "已解冻 $freed 个应用"
                                else "解开 $freed 个，仍有 $left 个：请确认 Dhizuku / Shizuku 可用后重试",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            tick++
                        }
                    }.start()
                }
            }) { Text("全部解冻") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    Thread { ShizukuEnhancer.selfHeal(context.applicationContext) }.start()
                    tick++
                },
                enabled = granted
            ) { Text("一键修复权限") }
            OutlinedButton(onClick = { tick++ }) { Text("刷新状态") }
        }

        // AI 对话下达的冻结：解除必须先答题（与设置里「放宽限制」同一套规则）
        pendingUnfreezeAction?.let { action ->
            com.focusguard.app.ui.components.VerifyDialog(
                title = "解冻需要先答题",
                description = "冻结是 AI 对话下达的（或你手动标过），解除需要先答对一道题。" +
                    "本题由应用本地题库按你的年级「" +
                    com.focusguard.app.data.GradeStore(context).effective.label +
                    "」出题，与 AI 无关；答错立即换题，错 5 次要等 1 分钟。",
                confirmText = "验证并解冻",
                onPassed = {
                    pendingUnfreezeAction = null
                    action()
                },
                onCancel = { pendingUnfreezeAction = null }
            )
        }
    }
}

@Composable
private fun StatusRow(title: String, ok: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(
            imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Close,
            contentDescription = null,
            tint = if (ok) AppTheme.colors.tertiary else AppTheme.colors.error,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(title, fontSize = 13.sp, color = AppTheme.colors.onSurface,
            modifier = Modifier.weight(1f))
        Text(detail, fontSize = 11.sp, color = AppTheme.colors.onSurfaceVariant)
    }
}

private const val GUARDIAN_PACKAGE = "com.focusguard.app.guardian"
private const val GUARDIAN_ASSET_NAME = "guardian-release.apk"
private const val GUARDIAN_DOWNLOAD_URL =
    "https://github.com/mengcha114/FocusGuard/releases/download/ci-latest/guardian-release.apk"

private fun isGuardianInstalled(context: android.content.Context): Boolean =
    runCatching { context.packageManager.getPackageInfo(GUARDIAN_PACKAGE, 0); true }
        .getOrDefault(false)

private fun openGuardianApp(context: android.content.Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(GUARDIAN_PACKAGE)
    if (intent != null) {
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            android.widget.Toast.makeText(context, "无法打开守护端", android.widget.Toast.LENGTH_SHORT).show()
        }
    } else {
        android.widget.Toast.makeText(
            context, "未找到守护端启动入口，请重新安装", android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}

private fun downloadGuardianApk(context: android.content.Context) {
    val uri = android.net.Uri.parse(GUARDIAN_DOWNLOAD_URL)
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
    if (!ok) {
        runCatching {
            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as? android.content.ClipboardManager
            cm?.setPrimaryClip(
                android.content.ClipData.newPlainText("守护端下载链接", GUARDIAN_DOWNLOAD_URL)
            )
        }
        android.widget.Toast.makeText(
            context, "无法打开浏览器，已复制下载链接", android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

/**
 * 从内置 assets/guardian-release.apk 离线安装守护端：
 * 1) 未授予「安装未知应用」→ 跳系统授权页；2) 复制到 cache/guardian/；
 * 3) FileProvider + ACTION_VIEW 调系统安装器；asset 缺失或调不起安装器时退回 GitHub 直链。
 */
private fun installGuardianFromAssets(context: android.content.Context) {
    // Android 8+ 需要「安装未知应用」授权
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
        !context.packageManager.canRequestPackageInstalls()
    ) {
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            android.widget.Toast.makeText(
                context, "请在系统设置里允许本应用安装未知应用后重试", android.widget.Toast.LENGTH_LONG
            ).show()
        }
        return
    }

    val apkFile = java.io.File(context.cacheDir, "guardian/$GUARDIAN_ASSET_NAME")
    val copied = runCatching {
        apkFile.parentFile?.mkdirs()
        context.assets.open(GUARDIAN_ASSET_NAME).use { input ->
            apkFile.outputStream().use { output -> input.copyTo(output) }
        }
        apkFile.length() > 0L
    }.getOrDefault(false)
    if (!copied) {
        // 内置 asset 缺失（例如非标准构建）：退回 GitHub 直链
        android.widget.Toast.makeText(
            context, "未找到内置安装包，改为打开下载链接", android.widget.Toast.LENGTH_SHORT
        ).show()
        downloadGuardianApk(context)
        return
    }

    val launched = runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apkFile
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
    if (!launched) {
        android.widget.Toast.makeText(
            context, "无法调起系统安装器，改为打开下载链接", android.widget.Toast.LENGTH_SHORT
        ).show()
        downloadGuardianApk(context)
    }
}

/**
 * 守护端（测试版）入口卡片：未安装时下载 GitHub ci-latest 的 guardian-release.apk，
 * 已安装时点击打开守护端配置；从系统/浏览器返回后自动刷新安装状态。
 * 沿用现有卡片边框/圆角/配色与按钮风格。
 */
@Composable
private fun GuardianCompanionCard() {
    val context = LocalContext.current
    var installed by remember { mutableStateOf(isGuardianInstalled(context)) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                installed = isGuardianInstalled(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // 兜底定时刷新（装完/卸载后无需回到本页也能更新）
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000L)
            installed = isGuardianInstalled(context)
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, AppTheme.colors.outline.copy(alpha = 0.6f)),
        colors = CardDefaults.cardColors(containerColor = AppTheme.colors.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "守护端（测试版）",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = AppTheme.colors.onSurface
            )
            Text(
                if (installed) "已安装：独立守护端 APK" else "未安装：内置离线安装（测试版，普通用户慎用）",
                fontSize = 13.sp,
                color = if (installed) AppTheme.colors.primary else AppTheme.colors.onSurfaceVariant
            )
            Text(
                "独立安装的辅助守护应用：通过 Dhizuku 解除主软件被冻结/隐藏，通过 Shizuku 拉起主软件守护服务，" +
                    "并用签名权限广播唤醒主软件。测试功能，普通用户慎用；安装包已内置在本应用中，可离线安装 " +
                    "（需允许「安装未知应用」）；无法安装时回退到 GitHub 下载。需要与主软件使用同一签名来源，" +
                    "并自行授予 Dhizuku/Shizuku 权限。Android 10 上被强行停止的软件无法自动拉起。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = AppTheme.colors.onSurfaceVariant
            )
            Button(
                onClick = {
                    if (installed) openGuardianApp(context) else installGuardianFromAssets(context)
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (installed) "配置" else "安装守护端")
            }
        }
    }
}
