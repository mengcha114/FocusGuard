package com.focusguard.app.guardian

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focusguard.app.guardian.enhance.DhizukuEnhancer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val refreshTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 打开守护端即启动守护服务（可在界面里停止）
        runCatching { GuardianService.start(this) }
        setContent {
            GuardianTheme {
                GuardianScreen(
                    tickState = refreshTick,
                    onOpenNotificationSettings = { openNotificationSettings() },
                    onRequestBattery = { requestIgnoreBattery() },
                    onRequestOverlay = { requestOverlayPermission() },
                    onOpenBackground = { openBackgroundKeepAliveSettings() },
                    onOpenApp = { pkg -> openApp(pkg) },
                    onRequestDhizuku = {
                        Thread {
                            DhizukuEnhancer.requestPermission(applicationContext) { ok ->
                                runOnUiThread {
                                    Toast.makeText(
                                        this,
                                        if (ok) "Dhizuku 已授权" else "Dhizuku 授权未完成",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refreshTick.intValue++
                                }
                            }
                        }.start()
                    },
                    onRequestShizuku = {
                        runCatching { GuardianShizuku.requestPermission(1001) }
                        Toast.makeText(this, "请在弹出的 Shizuku 窗口里点允许", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (GuardianPrefs.hideRecents(this)) {
            runCatching { finishAndRemoveTask() }
        }
    }

    private fun openNotificationSettings() {
        runCatching {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            }
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(this, "请到系统设置 → 应用 → 通知里开启", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestIgnoreBattery() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                Toast.makeText(this, "请到系统设置 → 电池里设为不限制", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestOverlayPermission() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Toast.makeText(this, "请到系统设置 → 应用 → 悬浮窗里允许", Toast.LENGTH_LONG).show()
        }
    }

    private fun openApp(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Toast.makeText(this, "无法打开：$pkg", Toast.LENGTH_SHORT).show() }
        } else {
            Toast.makeText(this, "未安装：$pkg", Toast.LENGTH_SHORT).show()
        }
    }

    /** 打开厂商「应用启动管理 / 后台运行」入口，失败退回本应用详情页。 */
    private fun openBackgroundKeepAliveSettings() {
        val maker = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        val pages = ArrayList<Intent>()
        fun addPage(pkg: String, cls: String) {
            pages.add(Intent().setComponent(android.content.ComponentName(pkg, cls)))
        }
        when {
            maker.contains("huawei") -> {
                addPage("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                addPage("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")
                addPage("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
            }
            maker.contains("honor") || maker.contains("hihonor") -> {
                addPage("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                addPage("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
            }
            maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco") -> {
                addPage("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            }
            maker.contains("vivo") || maker.contains("iqoo") -> {
                addPage("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                addPage("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
            }
            maker.contains("oppo") || maker.contains("oneplus") || maker.contains("realme") -> {
                addPage("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                addPage("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")
            }
        }
        pages.add(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
        for (intent in pages) {
            if (runCatching {
                    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
                }.getOrDefault(false)
            ) return
        }
        Toast.makeText(this, "请到系统设置 → 应用启动管理里手动允许后台运行", Toast.LENGTH_LONG).show()
    }
}

private val GuardianColorScheme = lightColorScheme(
    primary = Color(0xFF1F7A5F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7EFE5),
    onPrimaryContainer = Color(0xFF0B3B2C),
    background = Color(0xFFF4F7F5),
    onBackground = Color(0xFF14231E),
    surface = Color.White,
    onSurface = Color(0xFF14231E),
    surfaceVariant = Color(0xFFE8F0EC),
    onSurfaceVariant = Color(0xFF5C6F68),
    outline = Color(0xFFC9D8D2),
    error = Color(0xFFB3261E),
)

@Composable
private fun GuardianTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = GuardianColorScheme, content = content)
}

private data class GuardianUiState(
    val installed: List<String> = emptyList(),
    val serviceRunning: Boolean = false,
    val dhizukuState: String = "检查中…",
    val dhizukuReady: Boolean = false,
    val dhizukuConnected: Boolean = false,
    val dhizukuGranted: Boolean = false,
    val shizukuState: String = "检查中…",
    val shizukuAvailable: Boolean = false,
    val shizukuReady: Boolean = false,
    val notifGranted: Boolean = true,
    val batteryIgnored: Boolean = false,
    val overlayGranted: Boolean = false,
)

@Composable
private fun GuardianScreen(
    tickState: androidx.compose.runtime.MutableIntState,
    onOpenNotificationSettings: () -> Unit,
    onRequestBattery: () -> Unit,
    onRequestOverlay: () -> Unit,
    onOpenBackground: () -> Unit,
    onOpenApp: (String) -> Unit,
    onRequestDhizuku: () -> Unit,
    onRequestShizuku: () -> Unit,
) {
    val context = LocalContext.current
    val tick = tickState.intValue
    var ui by remember { mutableStateOf(GuardianUiState()) }
    val scope = rememberCoroutineScope()
    var updateInfo by remember { mutableStateOf<GuardianUpdateChecker.UpdateInfo?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf("") }
    var betaChannel by remember { mutableStateOf(GuardianPrefs.betaChannel(context)) }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { tickState.intValue++ }

    // 启动时若距上次检测超过 24 小时，静默检测一次（失败不打扰）
    LaunchedEffect(Unit) {
        if (GuardianUpdateChecker.shouldAutoCheck(context)) {
            runCatching { withContext(Dispatchers.IO) { GuardianUpdateChecker.check(GuardianPrefs.betaChannel(context)) } }
                .onSuccess { info ->
                    if (info != null) updateInfo = info
                    updateStatus = if (info == null) "已是最新版本" else "发现新版本 ${info.tag}"
                }
                .onFailure { updateStatus = "自动检测失败：${it.message}" }
            GuardianPrefs.setLastUpdateCheckAt(context, System.currentTimeMillis())
        }
    }

    // 回到前台刷新（从系统设置/授权页返回）
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tickState.intValue++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // 定时刷新状态（守护状态/授权结果）
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000L)
            tickState.intValue++
        }
    }

    LaunchedEffect(tick) {
        val app = context.applicationContext
        ui = withContext(Dispatchers.IO) {
            val installed = GuardianService.TARGETS.filter { pkg ->
                runCatching { app.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
            }
            val dzReady = runCatching { DhizukuEnhancer.ensureReady(app) }.getOrDefault(false)
            val dzConnected = dzReady || runCatching { DhizukuEnhancer.connect(app) }.getOrDefault(false)
            val dzGranted = dzConnected && runCatching { DhizukuEnhancer.isPermissionGranted() }.getOrDefault(false)
            val dzErr = DhizukuEnhancer.lastError
            val dzState = when {
                dzReady -> "已就绪（设备所有者权限可用）"
                !dzConnected -> "不可用：${dzErr.ifBlank { "未安装或未激活 Dhizuku" }}"
                !dzGranted -> "已连接，尚未授权给守护端"
                else -> "不可用：${dzErr.ifBlank { "状态未知" }}"
            }
            val szAvail = runCatching { GuardianShizuku.isAvailable(force = true) }.getOrDefault(false)
            val szGranted = szAvail &&
                runCatching { GuardianShizuku.isPermissionGranted(force = true) }.getOrDefault(false)
            val szState = when {
                !szAvail -> "不可用（未安装 Shizuku 或服务未运行）"
                !szGranted -> "已连接，尚未授权给守护端"
                else -> "已授权（shell 身份可用）"
            }
            val notifOk = if (Build.VERSION.SDK_INT >= 33) {
                app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else true
            val batteryOk = runCatching {
                (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.isIgnoringBatteryOptimizations(app.packageName) == true
            }.getOrDefault(false)
            val overlayOk = runCatching { Settings.canDrawOverlays(app) }.getOrDefault(false)
            GuardianUiState(
                installed = installed,
                serviceRunning = GuardianService.isRunning,
                dhizukuState = dzState,
                dhizukuReady = dzReady,
                dhizukuConnected = dzConnected,
                dhizukuGranted = dzGranted,
                shizukuState = szState,
                shizukuAvailable = szAvail,
                shizukuReady = szGranted,
                notifGranted = notifOk,
                batteryIgnored = batteryOk,
                overlayGranted = overlayOk,
            )
        }
        // 后台每日静默检测到的新版本：回到界面时弹一次提示
        val pendingTag = GuardianPrefs.pendingUpdateTag(app)
        if (pendingTag.isNotBlank() && updateInfo == null) {
            updateInfo = GuardianUpdateChecker.UpdateInfo(
                tag = pendingTag,
                notes = GuardianPrefs.pendingUpdateNotes(app),
                downloadUrl = GuardianPrefs.pendingUpdateUrl(app),
                pageUrl = GuardianPrefs.pendingUpdatePage(app),
            )
            GuardianPrefs.clearPendingUpdate(app)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("专注卫士 · 守护端", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            "测试版 · 普通用户慎用",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            "约每 10 秒检查并拉起主软件；有 Shizuku 时自动补回主软件被撤掉的权限。被强行停止的应用无法自动拉起。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        GuardianCard {
            Text("运行状态", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(
                if (ui.serviceRunning) "守护端运行中" else "守护端未运行",
                fontSize = 13.sp,
                color = if (ui.serviceRunning) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "已检测到的主软件：" +
                    if (ui.installed.isEmpty()) "无（请先安装专注卫士学段版或通用版）"
                    else ui.installed.joinToString("、") { if (it.endsWith(".general")) "通用版" else "学段版" },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val lastWakeAt = GuardianPrefs.lastWakeAt(context)
            if (lastWakeAt > 0L) {
                val secsAgo = ((System.currentTimeMillis() - lastWakeAt) / 1000L).coerceAtLeast(0L)
                Text(
                    "上次唤醒：${GuardianPrefs.lastWakePkg(context)} · ${GuardianPrefs.lastWakeResult(context)} · ${secsAgo} 秒前",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = {
                    if (ui.serviceRunning) GuardianService.stop(context) else GuardianService.start(context)
                    tickState.intValue++
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (ui.serviceRunning) "停止守护端" else "启动守护端")
            }
        }

        GuardianCard {
            Text("检测更新", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(
                "当前版本 v${GuardianUpdateChecker.currentVersion()}",
                fontSize = 13.sp
            )
            if (updateStatus.isNotBlank()) {
                Text(
                    updateStatus,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SwitchRow(
                title = "测试版通道（CI 构建）",
                hint = "开启检测 GitHub ci-latest 测试版；关闭检测正式版（GitHub 为主，Gitee 备用）",
                checked = betaChannel
            ) { v ->
                betaChannel = v
                GuardianPrefs.setBetaChannel(context, v)
                updateStatus = ""
            }
            Button(
                onClick = {
                    if (!updateChecking) {
                        updateChecking = true
                        updateStatus = "正在检测…"
                        scope.launch {
                            val res = runCatching {
                                withContext(Dispatchers.IO) {
                                    GuardianUpdateChecker.check(GuardianPrefs.betaChannel(context))
                                }
                            }
                            GuardianPrefs.setLastUpdateCheckAt(context, System.currentTimeMillis())
                            updateChecking = false
                            res.onSuccess { info ->
                                if (info == null) {
                                    updateStatus = "已是最新版本（v${GuardianUpdateChecker.currentVersion()}）"
                                    Toast.makeText(context, updateStatus, Toast.LENGTH_SHORT).show()
                                } else {
                                    updateStatus = "发现新版本 ${info.tag}"
                                    updateInfo = info
                                }
                            }.onFailure {
                                updateStatus = "检测失败：${it.message}"
                                Toast.makeText(context, updateStatus, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                },
                enabled = !updateChecking,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (updateChecking) "检测中…" else "检测更新")
            }
            Text(
                "GitHub 为主更新源，Gitee 仅备用；每日自动检测一次，发现新版本只提示，不会自动安装。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        GuardianCard {
            Text("权限与授权", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)

            PermissionRow(
                title = "Dhizuku（解除冻结/隐藏）",
                state = ui.dhizukuState,
                ok = ui.dhizukuReady,
                actionLabel = if (!ui.dhizukuConnected) "打开" else if (!ui.dhizukuGranted) "授权" else "打开",
                onAction = {
                    if (!ui.dhizukuConnected) onOpenApp("com.rosan.dhizuku") else if (!ui.dhizukuGranted) onRequestDhizuku() else onOpenApp("com.rosan.dhizuku")
                }
            )
            PermissionRow(
                title = "Shizuku（shell 拉起主软件）",
                state = ui.shizukuState,
                ok = ui.shizukuReady,
                actionLabel = if (!ui.shizukuAvailable) "打开" else if (!ui.shizukuReady) "授权" else "打开",
                onAction = {
                    if (!ui.shizukuAvailable) onOpenApp("moe.shizuku.manager") else if (!ui.shizukuReady) onRequestShizuku() else onOpenApp("moe.shizuku.manager")
                }
            )
            PermissionRow(
                title = "通知权限（常驻通知）",
                state = if (ui.notifGranted) "已开启" else "未开启（Android 13+ 需要）",
                ok = ui.notifGranted,
                actionLabel = "去设置",
                onAction = {
                    if (Build.VERSION.SDK_INT >= 33 && !ui.notifGranted) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onOpenNotificationSettings()
                    }
                }
            )
            PermissionRow(
                title = "电池优化不限制",
                state = if (ui.batteryIgnored) "已不限制" else "仍受电池优化限制",
                ok = ui.batteryIgnored,
                actionLabel = "去设置",
                onAction = onRequestBattery
            )
            PermissionRow(
                title = "悬浮窗（无 Shizuku 时拉起主软件）",
                state = if (ui.overlayGranted) "已开启" else "未开启（无 Shizuku 时靠它拉起主软件界面）",
                ok = ui.overlayGranted,
                actionLabel = "去设置",
                onAction = onRequestOverlay
            )
            PermissionRow(
                title = "后台运行 / 自启动",
                state = "请在手机管家里把守护端设为手动管理并允许后台活动",
                ok = true,
                actionLabel = "去设置",
                onAction = onOpenBackground
            )
        }

        GuardianCard {
            Text("保活选项", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            var hideRecents by remember { mutableStateOf(GuardianPrefs.hideRecents(context)) }
            var silentAudio by remember { mutableStateOf(GuardianPrefs.silentAudio(context)) }
            var keepAwake by remember { mutableStateOf(GuardianPrefs.keepAwake(context)) }
            var bootAutostart by remember { mutableStateOf(GuardianPrefs.bootAutostart(context)) }

            SwitchRow(
                title = "后台隐藏（隐藏最近任务）",
                hint = "开启后离开界面即从最近任务移除；关闭则保留卡片便于在最近任务里锁定",
                checked = hideRecents
            ) { v ->
                hideRecents = v
                GuardianPrefs.setHideRecents(context, v)
            }
            SwitchRow(
                title = "静音音频保活",
                hint = "守护期间循环播放 1 秒静音，降低被国产 ROM 清理的概率（略增耗电）",
                checked = silentAudio
            ) { v ->
                silentAudio = v
                GuardianPrefs.setSilentAudio(context, v)
                GuardianService.refresh(context)
            }
            SwitchRow(
                title = "守护期间保持唤醒",
                hint = "持有带超时的 PARTIAL_WAKE_LOCK，保证 10 秒巡检按时执行（略增耗电）",
                checked = keepAwake
            ) { v ->
                keepAwake = v
                GuardianPrefs.setKeepAwake(context, v)
                GuardianService.refresh(context)
            }
            SwitchRow(
                title = "开机自启",
                hint = "开机后自动启动守护端前台服务",
                checked = bootAutostart
            ) { v ->
                bootAutostart = v
                GuardianPrefs.setBootAutostart(context, v)
            }
        }

        Text(
            "说明：Dhizuku 需先安装并激活为设备所有者，再在 Dhizuku 里授权给守护端；Shizuku 需安装并运行。" +
                "没有它们时守护端仍会通过签名权限广播唤醒主软件。与主软件必须来自同一签名（本仓库 CI 构建包）。",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { updateInfo = null },
            title = { Text("发现新版本 ${info.tag}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("当前版本：v${GuardianUpdateChecker.currentVersion()}")
                    Text("更新说明：", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(
                        info.notes.ifBlank { "暂无更新说明" },
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text("下载地址：${info.downloadUrl}", fontSize = 11.sp)
                    Text(
                        "不会自动安装：点「去下载」会打开浏览器/下载页（失败则复制链接），下载完成后由你确认安装。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val url = info.downloadUrl
                    updateInfo = null
                    openUpdateUrl(context, url)
                }) { Text("去下载") }
            },
            dismissButton = {
                TextButton(onClick = { updateInfo = null }) { Text("稍后") }
            }
        )
    }
}

private fun openUpdateUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
    if (!ok) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("守护端更新下载链接", url))
        }
        Toast.makeText(context, "无法打开浏览器，已复制下载链接", Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun GuardianCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) { content() }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    state: String,
    ok: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                state,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = if (ok) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(onClick = onAction, shape = RoundedCornerShape(8.dp)) {
            Text(actionLabel, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                hint,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
