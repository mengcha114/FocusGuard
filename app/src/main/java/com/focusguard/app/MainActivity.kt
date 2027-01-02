package com.focusguard.app

import ui.feice.mochi.effect.glass.LocalMochiBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBackdrop
import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.*
import com.focusguard.app.ui.kit.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.focusguard.app.data.Settings as AppSettings
import com.focusguard.app.ui.screens.*
import com.focusguard.app.ui.theme.FocusGuardTheme
import com.focusguard.app.ui.liquid.LiquidBottomTab
import com.focusguard.app.ui.liquid.LiquidBottomTabs
import com.focusguard.app.ui.liquid.LiquidTab
import com.kyant.backdrop.backdrops.layerBackdrop
import androidx.compose.material3.Scaffold
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem

/** 底栏顶层页面。 */
private val topLevelRoutes = setOf("home", "apps", "timer_lock", "ai_chat", "settings")

class MainActivity : ComponentActivity() {

    private lateinit var appSettings: AppSettings

    /**
     * 是否正在拉起系统界面/弹窗（录屏授权框、权限设置页…）。
     *
     * 这些弹窗会把本界面切到后台，触发 [onUserLeaveHint]；如果不加区分就
     * `finishAndRemoveTask()`，「不在最近任务里显示」会把**我们自己的界面连同
     * 授权回调一起销毁** —— 表现为「打开应用就闪退」（v3.11.0 实测）。
     */
    private var launchingSystemUi = false
    private lateinit var mediaProjectionManager: MediaProjectionManager

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // 整段兜底：授权回调里任何异常都不能让应用死掉（用户实测"不授权录屏就闪退"）
        runCatching { com.focusguard.app.enforce.ProjectionConsent.disarm() }
        // 回到"没在拉系统界面"的状态：某些 ROM 的授权框不产生 onPause/onResume，
        // 只在 onResume 复位的话这个标志会永久为 true ⇒「隐藏最近任务」从此失效。
        launchingSystemUi = false
        val ok = runCatching {
            if (result.resultCode == RESULT_OK && result.data != null) {
                appSettings.screenCaptureGranted = true
                com.focusguard.app.service.MonitorService.startService(
                    this, result.resultCode, result.data!!
                )
                serviceRunning = true
                com.focusguard.app.util.StartupTrace.mark(this, "main.reauthOk")
                true
            } else {
                false
            }
        }.getOrElse { e ->
            android.util.Log.w("MainActivity", "处理录屏授权结果失败：${e.message}")
            runCatching {
                com.focusguard.app.util.StartupTrace.mark(
                    this, "main.reauthFail " + e.javaClass.simpleName
                )
            }
            false
        }
        if (!ok) {
            com.focusguard.app.util.StartupTrace.mark(this, "main.reauthDenied")
            runCatching {
                Toast.makeText(this, "屏幕录制权限被拒绝，守护未开启", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        // Notification permission granted or denied
    }

    /**
     * 用于所有「跳系统设置页」类权限。
     * 这类权限没有回调结果，只能在返回后重新查询系统真实状态，
     * 因此统一用一个 launcher 触发 UI 刷新。
     */
    private val settingsPageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        syncPermissionFlags()
        permissionRefreshTick++
    }

    /** 权限界面刷新计数，自增即触发 Compose 重新查询权限状态。 */
    private var permissionRefreshTick by mutableIntStateOf(0)

    /** 守护服务运行状态（供 Compose 实时刷新按钮样式）。 */
    private var serviceRunning by mutableStateOf(false)

    /** 本次冷启动是否已尝试过自动恢复守护（避免重复弹授权框）。 */
    private var autoReauthAttempted = false

    /** 「守护是否真的在跑」的校正定时器：按钮只认服务的真实状态。 */
    private val serviceTickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val serviceTickRunnable = object : Runnable {
        override fun run() {
            runCatching {
                serviceRunning = com.focusguard.app.service.MonitorService.isRunning
            }
            serviceTickHandler.postDelayed(this, 3_000L)
        }
    }

    /** 停止守护前的答题验证状态（防误停/防被监管对象随意停止）。 */
    private var showStopVerify by mutableStateOf(false)

    /** 锁机页没能到前台时，是否用兜底页顶住（避免"打开就退回桌面"的体感）。 */
    private var fallbackLockPage by mutableStateOf(false)

    /** 本次启动是否为「安全模式」（上次启动没跑完 → 不再自动拉起服务与系统弹窗）。 */
    private var startupSafeMode by mutableStateOf(false)

    /** 待办提醒通知 / 第三方分享进来的「打开备忘录」请求。 */
    private var pendingMemoOpen by mutableStateOf(false)

    /** 待办到期通知要定位的备忘录 id；进入备忘录页后消费并清零。 */
    private var pendingMemoId by mutableLongStateOf(0L)

    /** 开机自动恢复守护：待界面完全就绪后再执行（只在 onResume 之后触发一次）。 */
    private var pendingAutoResumeGuard by mutableStateOf(false)

    /** 本次界面启动是否要去补录屏授权（系统回收后由守护服务拉起）。 */
    private var pendingProjectionRestore = false

    /** 本进程是否已经主动弹过一次录屏授权（防止用户拒绝后无限重弹）。 */
    private var projectionRestoreRequested = false

    /** 自动检测更新：发现的新版本（非空 ⇒ 弹提醒框）。 */
    private var pendingUpdate by mutableStateOf<com.focusguard.app.update.UpdateChecker.UpdateInfo?>(null)

    /** 本次进程是否已经自动查过更新（避免每次 onResume 都查）。 */
    private var updateCheckedThisRun = false

    companion object {
        /** 待办到期通知点击后带上的 extra：主界面直接打开备忘录页。 */
        const val EXTRA_OPEN_MEMO = "open_memo"

        /** 待办到期通知带上的备忘录 id：打开备忘录页后定位到该条。 */
        const val EXTRA_MEMO_ID = "memo_id"

        /** 开机自动恢复守护：由 BootReceiver 带上，界面就绪后再请求录屏授权。 */
        const val EXTRA_AUTO_RESUME_GUARD = "auto_resume_guard"

        /**
         * 录屏授权被系统回收后由守护服务带上：界面就绪后立即重新弹授权框。
         * 与 EXTRA_AUTO_RESUME_GUARD 分开，是因为后者还受「开机自动恢复」开关约束。
         */
        const val EXTRA_RESTORE_PROJECTION = "restore_projection"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.focusguard.app.util.StartupTrace.mark(this, "main.enter")
        appSettings = AppSettings(this)
        com.focusguard.app.util.StartupTrace.mark(this, "main.settings")
        applyScreenshotBlock()

        // 从崩溃通知点进来：直接把原因复制到剪贴板（用户只要长按粘贴发我即可）
        if (intent?.getBooleanExtra("copy_crash", false) == true) {
            runCatching {
                val text = com.focusguard.app.FocusGuardApp.readCrashLog(this)
                if (text.isNotBlank()) {
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(
                        android.content.ClipData.newPlainText("FocusGuard 崩溃原因", text.take(2000))
                    )
                    android.widget.Toast.makeText(
                        this, "崩溃原因已复制，长按粘贴即可", android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // 按钮状态必须反映**真实**情况：服务真的在跑才算"守护中"。
        // 曾用 `appSettings.serviceRunning`（持久化的意愿标记）兜底 —— 重启后服务
        // 并没有跑，界面却一直显示「停止守护」，点了也没有反应（用户实测）。
        serviceRunning = com.focusguard.app.service.MonitorService.isRunning
        // 开机自动恢复守护：BootReceiver 带标记把界面拉起来
        if (intent?.getBooleanExtra(EXTRA_AUTO_RESUME_GUARD, false) == true) {
            pendingAutoResumeGuard = true
        }
        if (intent?.getBooleanExtra(EXTRA_RESTORE_PROJECTION, false) == true) {
            pendingProjectionRestore = true
        }

        // vc63 一次性迁移：历史版本已经授权 Dhizuku 的用户不会再次触发授权
        // 回调，因此首次运行本版本时主动完成初始化并重启一次。标志在准备成功后
        // 写入，后续启动不再重启，避免循环。
        migrateExistingDhizukuAuthorizationOnce()

        // ── 上次崩溃留痕：写进检测日志，用户/开发者都能直接看到堆栈 ──
        runCatching {
            com.focusguard.app.util.CrashRecorder.takePending(this)?.let { stack ->
                com.focusguard.app.data.LogStore(this).addLog(
                    com.focusguard.app.data.DetectionLog(
                        classification = "NEUTRAL",
                        confidence = 1f,
                        reason = "上次运行时崩溃（点开看堆栈）：\n$stack",
                        action = "NONE",
                        source = "ERROR",
                        appLabel = ""
                    )
                )
            }
        }

        // ── 锁机状态检查（放在 setContent 之前）──────────
        // 用户通过切出等方式绕过锁机后再打开应用时，必须立刻回到锁机页。
        // 早期实现在这里没有任何处理，导致主界面与锁机页互相拉起 → 闪退。
        try {
            val lockState = com.focusguard.app.data.LockState(this)
            val usageRuleStore = com.focusguard.app.usage.UsageRuleStore.shared(this)
            val hasBlockRule = usageRuleStore.allRules().any { it.hardBlockMinutes != null }

            // 有锁机或封锁规则 → 确保守护服务与看门狗在位
            if (lockState.isLocked || hasBlockRule) {
                com.focusguard.app.service.LockGuardService.ensureRunning(this)
                com.focusguard.app.service.GuardWatchdogWorker.schedule(this)
            }

            // 锁机仍在生效 → 直接跳转锁机页并结束自己，不渲染主界面
            if (lockState.isLocked && lockState.shouldBlockNow) {
                // 这是**有意交接**给锁机页，不是崩溃：先写轨迹（含正常结束标记），
                // 否则下次启动会把它误判成"上次没跑完"→ 误进安全模式 + 误写崩溃日志
                com.focusguard.app.util.StartupTrace.markHealthy(this)
                com.focusguard.app.util.StartupTrace.mark(this, "main.redirectLock")
                redirectToLockWithFallback()
                return
            }
        } catch (e: Exception) {
            // 状态检查失败不能阻塞应用启动
            android.util.Log.w("MainActivity", "锁机状态检查失败：${e.message}")
        }

        // ── 备忘录入口意图处理（分享导入 / 到期通知点击）────
        // 锁机中不会走到这里；处理完再进入 setContent，冷启动直达备忘录页。
        handleMemoIntent(intent)
        applyFullScreenReminder(intent)

        // ── 待办到期提醒重排（打开应用即兜底，防系统清理闹钟）────
        runCatching { com.focusguard.app.service.MemoReminder.sync(this) }

        // ── 启动轨迹 + 安全模式 ────────────────────────
        // 若上一轮启动没跑完（进程被杀/启动期死掉，且不会产生 Java 崩溃日志），
        // 这一轮就别再自动拉起服务与系统弹窗，先保证应用能正常打开。
        val safeMode = com.focusguard.app.util.StartupTrace.lastRunCrashed(this)
        startupSafeMode = safeMode
        if (safeMode) {
            android.util.Log.w("MainActivity", "上次启动异常中断，本次以安全模式启动")
            val prevTrace = com.focusguard.app.util.StartupTrace.readPrev(this)
            val trace = com.focusguard.app.util.StartupTrace.read(this)
            runCatching {
                com.focusguard.app.data.LogStore(this).addLog(
                    com.focusguard.app.data.DetectionLog(
                        classification = "NEUTRAL",
                        confidence = 1f,
                        reason = "上次启动未跑完（可能是被杀/启动期崩溃），已用安全模式打开。" +
                            "\n上一轮轨迹（出错的这次）：\n$prevTrace\n本轮轨迹：\n$trace",
                        action = "NONE",
                        source = "ERROR",
                        appLabel = ""
                    )
                )
            }
            runCatching {
                android.widget.Toast.makeText(
                    this, "上次启动异常，已用安全模式打开（详情见「检测日志」页，可复制）",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        com.focusguard.app.util.StartupTrace.mark(this, "main.onCreate safeMode=$safeMode")

        // ── 守护中断：只提示，不再自动弹系统授权框 ──────────────
        // 用户实测：**不授权录屏就会闪退，授权了就不会** —— 之前这里会在打开应用时
        // 自动拉起屏幕录制授权弹窗，那条路径在部分 ROM 上会让应用直接死掉，而且每次
        // 打开都弹、拒了就再弹。现在改成：授权只由用户点击触发（「开始守护」按钮 /
        // 中断通知），系统弹窗只会在界面已完全就绪、用户刚点过的时刻出现。
        try {
            if (!safeMode &&
                appSettings.serviceRunning &&
                !com.focusguard.app.service.MonitorService.isRunning &&
                !autoReauthAttempted
            ) {
                autoReauthAttempted = true
                com.focusguard.app.util.StartupTrace.mark(this, "main.reauthHint")
                android.widget.Toast.makeText(
                    this,
                    "AI 守护已中断，点「开始守护」即可恢复检测",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "守护中断提示失败：${e.message}")
        }
        com.focusguard.app.util.StartupTrace.mark(this, "autoReauth done")

        com.focusguard.app.util.StartupTrace.mark(this, "setContent")
        setContent {
            com.focusguard.app.ui.theme.ThemeState.ensureLoaded(this)
            if (startupSafeMode && !fallbackLockPage) {
                // 上次启动异常：本次直接给一个极简页，不渲染主界面（重活都不做），
                // 保证一定能打开，并把轨迹/诊断交到用户手上
                com.focusguard.app.ui.kit.AppThemeRoot { SafeModeScreen(
                    onRetryNormal = {
                        runCatching { com.focusguard.app.util.StartupTrace.markHealthy(this) }
                        startupSafeMode = false
                    },
                    onCopyDiag = {
                        runCatching {
                            val diag = "版本 v" + com.focusguard.app.BuildConfig.VERSION_NAME +
                                "\n上一轮轨迹（出错的那次）：\n" +
                                com.focusguard.app.util.StartupTrace.readPrev(this) +
                                "\n本轮轨迹：\n" + com.focusguard.app.util.StartupTrace.read(this) +
                                "\n最近日志：\n" + com.focusguard.app.data.LogStore(this)
                                    .getAllLogs().takeLast(8).joinToString("\n") {
                                        it.getTimeFormatted() + " " + it.reason.take(120)
                                    }
                            val cm = getSystemService(android.content.ClipboardManager::class.java)
                            cm?.setPrimaryClip(
                                android.content.ClipData.newPlainText("FocusGuard 诊断", diag)
                            )
                            android.widget.Toast.makeText(
                                this, "诊断信息已复制", android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                ) }
                return@setContent
            }
            if (fallbackLockPage) {
                // 锁机中但锁机页没起来：显示"锁机进行中"兜底页（含自动重试与手动入口）
                com.focusguard.app.ui.kit.AppThemeRoot { LockRedirectFallback(
                    onOpenLock = {
                        runCatching {
                            com.focusguard.app.enforce.LockScreenActivity.show(
                                this, forceActivity = true
                            )
                        }
                    }
                ) }
                return@setContent
            }
            // 上次若出过错：直接把原因弹出来、可一键复制（取不到日志文件时的唯一入口）
            val crashModified = remember {
                com.focusguard.app.FocusGuardApp.crashLogModifiedAt(this)
            }
            // 只对「刚发生」的崩溃弹窗：历史记录不再弹（否则升级后又弹一次旧记录）
            val crashFresh = crashModified > 0L &&
                System.currentTimeMillis() - crashModified < 10 * 60_000L
            var crashText by remember {
                mutableStateOf(
                    if (crashFresh && com.focusguard.app.FocusGuardApp.hasUnseenCrash(this)) {
                        "版本 v" + com.focusguard.app.BuildConfig.VERSION_NAME +
                            "（记录于 " + java.text.SimpleDateFormat(
                                "MM-dd HH:mm", java.util.Locale.getDefault()
                            ).format(java.util.Date(crashModified)) + "）\n" +
                            com.focusguard.app.FocusGuardApp.readCrashLog(this)
                    } else {
                        ""
                    }
                )
            }
            if (crashText.isNotBlank()) {
                com.focusguard.app.ui.kit.AppThemeRoot {
                AlertDialog(
                    onDismissRequest = {
                        com.focusguard.app.FocusGuardApp.ackCrashLog(this, crashModified)
                        crashText = ""
                    },
                    title = { Text("上次运行出错了（原因已复制到剪贴板）") },
                    text = {
                        Text(
                            text = crashText.takeLast(1500),
                            fontSize = 12.sp,
                            modifier = Modifier.verticalScroll(rememberScrollState())
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            runCatching {
                                val cm = getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(
                                    android.content.ClipData.newPlainText("crash", crashText)
                                )
                            }
                            com.focusguard.app.FocusGuardApp.ackCrashLog(this, crashModified)
                            crashText = ""
                        }) { Text("复制原因") }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            com.focusguard.app.FocusGuardApp.ackCrashLog(this, crashModified)
                            crashText = ""
                        }) { Text("关闭") }
                    }
                )
                            }
            }
            // 自动检测到新版本：弹提醒（同一个版本只弹一次）
            pendingUpdate?.let { info ->
                com.focusguard.app.ui.kit.AppThemeRoot {
                AlertDialog(
                    onDismissRequest = {
                        appSettings.updatePromptedTag = info.tag
                        pendingUpdate = null
                    },
                    title = {
                        Text(
                            if (appSettings.updateBetaChannel) "发现新的测试版 " + info.tag
                            else "发现新版本 " + info.tag
                        )
                    },
                    text = {
                        Text(
                            text = (info.notes.ifBlank { "点「去下载」打开安装包下载页。" })
                                .take(1200),
                            fontSize = 12.sp,
                            modifier = Modifier.verticalScroll(rememberScrollState())
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            appSettings.updatePromptedTag = info.tag
                            pendingUpdate = null
                            // 关键：跳浏览器也算"我们自己拉起系统界面"，必须置这个标志，
                            // 否则浏览器一起来 onUserLeaveHint 就会 finishAndRemoveTask()，
                            // 用户看到的就是「点下载就闪退」（实测反馈）
                            launchingSystemUi = true
                            com.focusguard.app.util.LeaveGuard.markLeaving()
                            val opened = runCatching {
                                this@MainActivity.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(info.downloadUrl)
                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.isSuccess
                            if (!opened) {
                                launchingSystemUi = false
                                runCatching {
                                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                                    cm?.setPrimaryClip(
                                        android.content.ClipData.newPlainText("更新链接", info.downloadUrl)
                                    )
                                    android.widget.Toast.makeText(
                                        this@MainActivity,
                                        "打不开浏览器，下载链接已复制到剪贴板",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }) { Text("去下载") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = {
                                appSettings.updatePromptedTag = info.tag
                                pendingUpdate = null
                            }) { Text("稍后") }
                            TextButton(onClick = {
                                // 不再提示：连自动检测一起关掉（设置页里可以再打开）
                                appSettings.updatePromptedTag = info.tag
                                appSettings.autoCheckUpdate = false
                                pendingUpdate = null
                                android.widget.Toast.makeText(
                                    this@MainActivity,
                                    "已关闭自动检测更新（设置里可重新打开）",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }) { Text("不再提示") }
                        }
                    }
                )
                            }
            }
            com.focusguard.app.ui.kit.AppThemeRoot {
                val navController = rememberNavController()
                // permissionRefreshTick 变化时重新计算 allGranted
                val refreshTick = permissionRefreshTick
                // 首次启动：必须手动点击「完成设置 / 稍后设置」才进入主界面，
                // 授权完权限**不会自动跳转**（用户要求"选择完后点击进入软件"）。
                // 非首次：权限被系统撤销时才重新显示权限页，授权完自动恢复。
                var firstRun by remember { mutableStateOf(!appSettings.firstRunDone) }
                var showDisclaimer by remember { mutableStateOf(!appSettings.firstRunDone) }
                var showPermissionSetup by remember(refreshTick) {
                    mutableStateOf(firstRun || !isAllPermissionsGranted())
                }
                // 首次启动免责声明
                if (showDisclaimer) {
                    com.focusguard.app.ui.kit.AlertDialog(
                        onDismissRequest = { /* 不允许直接关闭，必须选择 */ },
                        title = { Text("免责声明与隐私说明") },
                        text = {
                            Text(
                                text = "在使用「专注卫士」前，请仔细阅读以下内容：\n\n" +
                                    "1. 本软件目前处于测试阶段，可能存在稳定性问题或误判，请理性使用。\n\n" +
                                    "2. 屏幕检测功能会定期截取屏幕画面并上传到您配置的 AI 模型服务进行识别，" +
                                    "请确保您使用的是可信的服务商，并留意画面中可能包含的个人隐私信息。" +
                                    "应用已内置敏感应用保护：银行、支付、密码管理等应用不会截屏、不会被读取内容（可在设置中调整）。\n\n" +
                                    "3. 锁机功能为自我约束工具，无法阻止物理手段（如关机、拔电池），" +
                                    "也不构成对设备的完全控制。\n\n" +
                                    "4. 本项目为开源软件（MIT 协议），按「现状」提供，不附带任何担保。" +
                                    "因使用本软件造成的任何后果，由使用者自行承担。",
                                fontSize = 13.sp,
                                lineHeight = 20.sp
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                showDisclaimer = false
                                // 同意免责声明后进入权限设置页（仍需手动点击进入主界面）
                            }) { Text("同意并继续") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                android.os.Process.killProcess(android.os.Process.myPid())
                            }) { Text("不同意，退出", color = AppTheme.colors.error) }
                        }
                    )
                }

                // 首次进入（或旧版本升级后）必须选择答题年级；选择后只能调高
                var needGrade by remember {
                    mutableStateOf(
                        com.focusguard.app.challenge.ChallengeMode.needsGrade() &&
                            !com.focusguard.app.data.GradeStore(this@MainActivity).isChosen
                    )
                }
                if (needGrade && !showDisclaimer && !showPermissionSetup) {
                    com.focusguard.app.ui.components.GradePickerDialog(
                        mandatory = true,
                        onDone = { needGrade = false }
                    )
                }

                if (showPermissionSetup) {
                    PermissionSetupScreen(
                        onFinish = {
                            // 手动点击进入：标记首次流程完成
                            appSettings.firstRunDone = true
                            firstRun = false
                            showPermissionSetup = false
                        },
                        onRequestPermission = { permission -> requestPermission(permission) }
                    )
                } else {
                    // 液态玻璃的背景抓取：把「纯色/渐变/光晕/自定义图」录进离屏图层，
                    // 卡片用 drawBackdrop 采样它做真实折射；只录背景、不录前景内容，
                    // 避免卡片采样到自身造成递归。
                    val bgColor = AppTheme.colors.background
                    val bgBackdrop = com.kyant.backdrop.backdrops.rememberLayerBackdrop {
                        drawRect(bgColor)
                        drawContent()
                    }
                    // Mochi 的玻璃底栏/浮层需要真实背景采样：仅在 Mochi 模式下创建，
                    // 并通过 LocalMochiBackdrop 提供给 MochiTabBar 等库组件。
                    val mochiBackdrop = if (AppUiState.kit == AppUiKit.MOCHI) {
                        rememberMochiBackdrop(ui.feice.mochi.theme.MochiDefaults.groupedBackground())
                    } else {
                        null
                    }
                    // 前景页面内容图层：仅由底栏采样，实现「滚动内容穿过液态底栏折射」，
                    // 卡片仍只采样 bgBackdrop，绝不产生自采样递归。
                    val contentBackdrop = com.kyant.backdrop.backdrops.rememberLayerBackdrop {
                        drawRect(Color.Transparent)
                        drawContent()
                    }
                    val barBackdrop = com.kyant.backdrop.backdrops.rememberCombinedBackdrop(
                        bgBackdrop,
                        contentBackdrop
                    )
                    val rootAppearance = com.focusguard.app.ui.theme.AppearanceState.get(
                        androidx.compose.ui.platform.LocalContext.current
                    )
                    val isLiquidMode = AppUiState.kit == AppUiKit.FOCUS &&
                        rootAppearance.cardStyle ==
                        com.focusguard.app.ui.theme.Appearance.CARD_LIQUID
                    // Android 12 以下没有 RenderEffect：把背景截成位图做 CPU 模糊，
                    // 卡片按位置裁剪它来显示"磨砂透出背景"（库里 blur/lens 在低版本会静默跳过）。
                    val bgGfxLayer = androidx.compose.ui.graphics.rememberGraphicsLayer()
                    val glassDensity = androidx.compose.ui.platform.LocalDensity.current.density
                    var softBackground by remember {
                        mutableStateOf<com.focusguard.app.ui.theme.GlassBlur?>(null)
                    }
                    val blurKey = listOf<Any>(
                        rootAppearance.background, rootAppearance.imageFile,
                        rootAppearance.imageDim, rootAppearance.imageBlur,
                        rootAppearance.glow, rootAppearance.glowIntensity,
                        rootAppearance.glowMotion, rootAppearance.gradientStyle,
                        rootAppearance.liquidBlur,
                        AppTheme.colors.background,
                        AppTheme.colors.primary,
                        AppTheme.colors.tertiary
                    )
                    LaunchedEffect(blurKey) {
                        // 等背景真的画出来（首帧可能还是空图层），最多重试 4 次
                        kotlinx.coroutines.delay(100)
                        runCatching {
                            var shot: androidx.compose.ui.graphics.ImageBitmap? = null
                            for (attempt in 0 until 4) {
                                androidx.compose.runtime.withFrameNanos { }
                                kotlinx.coroutines.delay(90L)
                                val s = runCatching { bgGfxLayer.toImageBitmap() }.getOrNull()
                                if (s != null && s.width > 0 &&
                                    !com.focusguard.app.ui.theme.GlassBlurFactory.isBlank(s)
                                ) { shot = s; break }
                            }
                            if (shot != null) {
                                softBackground = kotlinx.coroutines.withContext(
                                    kotlinx.coroutines.Dispatchers.Default
                                ) {
                                    com.focusguard.app.ui.theme.GlassBlurFactory.make(
                                        source = shot,
                                        scale = 4,
                                        // 模糊滑杆 0–24 → 低分辨率图上的模糊半径
                                        // 1/4 分辨率图上的半径：dp × 屏幕密度 ÷ 4（再稍微加强一点）
                                        radius = (rootAppearance.liquidBlur.coerceIn(0, 24) *
                                            glassDensity / 3.0f).toInt().coerceIn(2, 16),
                                        passes = 2
                                    )
                                }
                            }
                        }
                    }
                    CompositionLocalProvider(
                        com.focusguard.app.ui.theme.LocalAppBackdrop provides bgBackdrop,
                        com.focusguard.app.ui.theme.LocalGlassBlur provides softBackground,
                        LocalMochiBackdrop provides mochiBackdrop
                    ) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(AppTheme.colors.background)
                    ) {
                        // 全局背景层：纯色 / 渐变 / 网格 / 自定义图片 + 流光光晕（设置里可调）
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithContent {
                                    bgGfxLayer.record { this@drawWithContent.drawContent() }
                                    drawLayer(bgGfxLayer)
                                }
                        ) {
                            com.focusguard.app.ui.theme.AppBackground(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .layerBackdrop(bgBackdrop)
                            )
                        }
                    Scaffold(
                        bottomBar = {
                            // 动态选中：根据当前导航目的地高亮对应标签
                            // （此前 selected 写死为 true/false，点击后阴影不移动）
                            val navBackStackEntry by navController.currentBackStackEntryAsState()
                            val currentRoute = navBackStackEntry?.destination?.route
                            // 二级页（备忘录 / 关键词）不显示底栏，层级更清晰
                            androidx.compose.animation.AnimatedVisibility(
                                visible = currentRoute in topLevelRoutes,
                                enter = androidx.compose.animation.slideInVertically { it } +
                                    androidx.compose.animation.fadeIn(),
                                exit = androidx.compose.animation.slideOutVertically { it } +
                                    androidx.compose.animation.fadeOut()
                            ) {
                            // 底部导航栏：液态模式下使用官方 LiquidBottomTabs 的移植
                            // （按住整条玻璃放大、拖动选中玻璃带弹性形变、松手吸附切换）。
                            val liquidCtx = androidx.compose.ui.platform.LocalContext.current
                            val liquidAppearance =
                                com.focusguard.app.ui.theme.AppearanceState.get(liquidCtx)
                            val liquidOn = liquidAppearance.cardStyle ==
                                com.focusguard.app.ui.theme.Appearance.CARD_LIQUID
                            if (AppUiState.kit != AppUiKit.FOCUS) {
                                val tabs = listOf(
                                    AppTab("home", "主页", Icons.Default.Home),
                                    AppTab("apps", "应用管控", Icons.Default.Apps),
                                    AppTab("timer_lock", "锁机", Icons.Default.Lock),
                                    AppTab("ai_chat", "AI 对话", Icons.Default.Chat),
                                    AppTab("settings", "设置", Icons.Default.Settings)
                                )
                                KitBottomBar(
                                    tabs = tabs,
                                    currentRoute = currentRoute,
                                    onSelect = { route ->
                                        navController.navigate(route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                )
                            } else if (liquidOn) {
                                val liquidTabs = listOf(
                                    LiquidTab(
                                        "home", "主页", Icons.Default.Home
                                    ),
                                    LiquidTab(
                                        "apps", "应用管控", Icons.Default.Apps
                                    ),
                                    LiquidTab(
                                        "timer_lock", "锁机", Icons.Default.Lock
                                    ),
                                    LiquidTab(
                                        "ai_chat", "AI 对话", Icons.Default.Chat
                                    ),
                                    LiquidTab(
                                        "settings", "设置", Icons.Default.Settings
                                    )
                                )
                                fun go(route: String) {
                                    navController.navigate(route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                                val isLightBar = AppTheme.colors.background.luminance() > 0.5f
                                val barTuning = com.focusguard.app.ui.theme.liquidTuning(
                                    liquidAppearance,
                                    isLightBar
                                )
                                LiquidBottomTabs(
                                    backdrop = barBackdrop,
                                    tabs = liquidTabs,
                                    selectedIndex = liquidTabs
                                        .indexOfFirst { it.route == (currentRoute ?: "home") }
                                        .coerceAtLeast(0),
                                    onTabSelected = { index -> go(liquidTabs[index].route) },
                                    refractionHeight = barTuning.refractionHeight,
                                    refractionAmount = barTuning.refractionAmount,
                                    blurRadius = barTuning.barBlur,
                                    surfaceAlpha = barTuning.barSurfaceAlpha,
                                    highlightStrength = barTuning.highlight,
                                    depth = barTuning.depth,
                                    saturation = barTuning.saturation,
                                    brightness = barTuning.brightness,
                                    depthEffect = barTuning.depthEffect,
                                    dispersion = barTuning.dispersion,
                                    borderVisible = barTuning.borderStrength > 0f,
                                    borderStrength = barTuning.borderStrength,
                                    pillScalePercent = barTuning.pillScalePercent
                                ) {
                                    liquidTabs.forEachIndexed { index, tab ->
                                        LiquidBottomTab(
                                            index = index,
                                            onClick = { go(tab.route) }
                                        ) {
                                            Icon(
                                                tab.icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Text(
                                                tab.label,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            } else {
                            NavigationBar(
                                // 跟随「底栏不透明度」设置：40%→0.76 / 78%→0.91 / 100%→1.0
                                // 原来写死 0.92，用户调了液态底栏透明度后切到普通模式会失效
                                containerColor = AppTheme.colors.surface.copy(
                                    alpha = 0.60f + 0.40f *
                                        (liquidAppearance.barOpacity.coerceIn(40, 100) / 100f)
                                ),
                                tonalElevation = 0.dp
                            ) {
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                                    label = { Text("主页") },
                                    selected = currentRoute == "home",
                                    onClick = {
                                        navController.navigate("home") {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Apps, contentDescription = null) },
                                    label = { Text("应用管控") },
                                    selected = currentRoute == "apps",
                                    onClick = {
                                        navController.navigate("apps") {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                    label = { Text("锁机") },
                                    selected = currentRoute == "timer_lock",
                                    onClick = {
                                        navController.navigate("timer_lock") {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Chat, contentDescription = null) },
                                    label = { Text("AI 对话") },
                                    selected = currentRoute == "ai_chat",
                                    onClick = {
                                        navController.navigate("ai_chat") {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                    label = { Text("设置") },
                                    selected = currentRoute == "settings",
                                    onClick = {
                                        navController.navigate("settings") {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                )
                            }
                            }
                            }
                        },
                        containerColor = Color.Transparent
                    ) { padding ->
                        // 热路径：应用已在运行（分享/通知点击）→ 切到备忘录页。
                        // 必须在 NavHost 外（NavGraphBuilder 作用域不是 Composable）。
                        LaunchedEffect(pendingMemoOpen) {
                            if (pendingMemoOpen) {
                                val current = navController.currentDestination?.route
                                if (current != "memo") {
                                    navController.navigate("memo")
                                }
                                pendingMemoOpen = false
                            }
                        }
                        val layoutDir = androidx.compose.ui.platform.LocalLayoutDirection.current
                        val navModifier = if (isLiquidMode) {
                            Modifier
                                .fillMaxSize()
                                .padding(
                                    start = padding.calculateStartPadding(layoutDir),
                                    top = padding.calculateTopPadding(),
                                    end = padding.calculateEndPadding(layoutDir)
                                )
                                .layerBackdrop(contentBackdrop)
                        } else {
                            Modifier
                                .padding(padding)
                                .then(if (mochiBackdrop != null) Modifier.mochiBackdropSource(mochiBackdrop) else Modifier)
                        }
                        CompositionLocalProvider(
                            com.focusguard.app.ui.theme.LocalLiquidBottomBarPadding provides
                                if (isLiquidMode) padding.calculateBottomPadding() else 0.dp
                        ) {
                        NavHost(
                            navController = navController,
                            startDestination = if (pendingMemoOpen) "memo" else "home",
                            modifier = navModifier,
                            // 页面切换：顶层页之间淡入 + 轻微缩放；进入二级页横向推入
                            enterTransition = {
                                if (targetState.destination.route in topLevelRoutes &&
                                    initialState.destination.route in topLevelRoutes
                                ) {
                                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                                        androidx.compose.animation.scaleIn(
                                            androidx.compose.animation.core.tween(220), initialScale = 0.97f
                                        )
                                } else {
                                    slideIntoContainer(
                                        androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection.Start,
                                        androidx.compose.animation.core.tween(260)
                                    ) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(260))
                                }
                            },
                            exitTransition = {
                                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
                            },
                            popEnterTransition = {
                                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220))
                            },
                            popExitTransition = {
                                slideOutOfContainer(
                                    androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection.End,
                                    androidx.compose.animation.core.tween(240)
                                ) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200))
                            }
                        ) {
                            composable("home") {
                                HomeScreen(
                                    serviceRunning = serviceRunning,
                                    onStartGuard = { startGuard() },
                                    onStopGuard = { requestStopGuard() },
                                    onTestDetection = { testDetection() },
                                    onOpenMemo = { navController.navigate("memo") },
                                    onOpenFaq = { navController.navigate("faq") },
                                    onOpenMistakes = { navController.navigate("mistakes") }
                                )
                            }
                            composable("faq") {
                                com.focusguard.app.ui.screens.FaqScreen(onBack = { navController.popBackStack() })
                            }
                            composable("mistakes") {
                                com.focusguard.app.ui.screens.MistakeBookScreen(onBack = { navController.popBackStack() })
                            }
                            composable("memo") {
                                com.focusguard.app.ui.screens.MemoScreen(
                                    onBack = { navController.popBackStack() },
                                    // 从待办提醒进来时，直接定位到那条待办
                                    openMemoId = pendingMemoId,
                                    onOpenHandled = { pendingMemoId = 0L }
                                )
                            }
                            composable("apps") {
                                AppControlScreen()
                            }
                            composable("ai_chat") {
                                com.focusguard.app.ui.screens.AiChatScreen()
                            }
                            composable("settings") {
                                SettingsScreen(
                                    onSave = { /* Save handled by screen */ },
                                    onOpenTextKeywords = {
                                        navController.navigate("text_keywords")
                                    },
                                    // 复用首次引导那套权限请求分发（含录屏/设备管理员）
                                    onRequestPermission = { perm -> requestPermission(perm) }
                                )
                            }
                            composable("text_keywords") {
                                com.focusguard.app.ui.screens.TextKeywordsScreen(
                                    onBack = { navController.popBackStack() }
                                )
                            }
                            composable("timer_lock") {
                                TimerLockScreen(onBack = { navController.popBackStack() })
                            }
                        }
                        }
                    }
                    }
                    }
                }
            }

            // ── 停止守护答题验证对话框（答错即换题、错 5 次冷却 1 分钟、换题 5 次） ──
            if (showStopVerify) {
                // 这个对话框位于主界面 AppThemeRoot 之外；包一层主题根，
                // 否则里面的组件取 AppTheme.colors 会抛“AppColors 未提供”并闪退。
                com.focusguard.app.ui.kit.AppThemeRoot {
                    com.focusguard.app.ui.components.VerifyDialog(
                        title = "停止守护需先答题",
                        hard = true,
                        description = "为防止守护被随意停止，请先答对一道题。",
                        confirmText = "验证并停止",
                        onPassed = {
                            showStopVerify = false
                            stopGuard()
                        },
                        onCancel = { showStopVerify = false }
                    )
                }
            }
        }
    }

    private fun isAllPermissionsGranted(): Boolean {
        // 锁机为软件全屏覆盖，不需要设备管理员；
        // 必需权限只有：应用使用情况（识别前台）+ 无障碍（锁机拦截）
        return com.focusguard.app.util.PermissionChecker.isUsageStatsGranted(this) &&
            com.focusguard.app.util.PermissionChecker.isAccessibilityEnabled(this)
    }

    /** 应用运行中收到新 Intent（分享导入 / 到期通知点击）。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleMemoIntent(intent)
        applyFullScreenReminder(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_RESUME_GUARD, false)) {
            pendingAutoResumeGuard = true
        }
        if (intent.getBooleanExtra(EXTRA_RESTORE_PROJECTION, false)) {
            pendingProjectionRestore = true
        }
    }

    /**
     * 备忘录相关 Intent：
     * - ACTION_SEND（text/plain）：第三方备忘录/便签分享的文本 → 导入桥
     * - EXTRA_OPEN_MEMO / EXTRA_MEMO_ID：待办到期通知（含全屏提醒）→ 打开备忘录页并定位该条
     */
    private fun handleMemoIntent(intent: Intent?) {
        intent ?: return
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!text.isNullOrBlank()) {
                com.focusguard.app.ui.screens.MemoImportBridge.pendingText = text
                pendingMemoOpen = true
            }
        }
        val memoId = intent.getLongExtra(EXTRA_MEMO_ID, 0L)
        if (intent.getBooleanExtra(EXTRA_OPEN_MEMO, false) || memoId > 0L) {
            pendingMemoOpen = true
            if (memoId > 0L) pendingMemoId = memoId
        }
    }

    /**
     * 全屏提醒：被待办提醒拉起时允许越过锁屏并点亮屏幕。
     * 只对提醒意图生效，用户正常打开应用不受影响。
     */
    private fun applyFullScreenReminder(intent: Intent?) {
        intent ?: return
        val fromReminder = intent.getBooleanExtra(EXTRA_OPEN_MEMO, false) ||
            intent.getLongExtra(EXTRA_MEMO_ID, 0L) > 0L
        if (!fromReminder) return
        val prefs = com.focusguard.app.data.MemoPrefs(this)
        if (!prefs.hasReminderFlag(com.focusguard.app.data.MemoPrefs.REMINDER_FULLSCREEN)) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
        }
    }

    /**
     * 主界面是否禁止截屏/录屏（可在设置里关）。
     *
     * 锁机页 / 答题页 / 封锁页 / 两个悬浮窗是**强制**禁止的（不受开关影响）；
     * 只有主界面（设置、聊天、日志、备忘录）跟随开关——万一某台手机的输入法
     * 与 FLAG_SECURE 冲突，用户还能自己关掉。
     */
    private fun applyScreenshotBlock() {
        runCatching {
            if (appSettings.blockScreenshots &&
                !com.focusguard.app.util.ScreenCapturePolicy.allowCapture
            ) {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    /** 把系统真实权限同步回 Settings 标记（overlay、screen capture）。 */
    private fun syncPermissionFlags() {
        if (com.focusguard.app.util.PermissionChecker.canDrawOverlays(this)) {
            appSettings.overlayGranted = true
        }
        // 记住「无障碍确实开过」：退出/被清理后掉线时，守护据此判断该提醒用户，
        // 而不是把新用户（还停在权限引导页）也当成掉线。
        if (com.focusguard.app.util.PermissionChecker.isAccessibilityEnabled(this)) {
            appSettings.accessibilityGranted = true
        }
    }

    private fun requestPermission(permission: String) {
        // 要去系统界面了：这段期间别把自己当作“用户离开了应用”
        launchingSystemUi = true
        when (permission) {
            "screen_capture" -> {
                launchingSystemUi = true
                if (appSettings.autoGrantProjection) {
                    runCatching { com.focusguard.app.enforce.ProjectionConsent.arm() }
                }
                com.focusguard.app.util.StartupTrace.mark(this, "main.reauthLaunch")
                runCatching {
                    screenCaptureLauncher.launch(screenCaptureIntent())
                }
            }
            "overlay" -> {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                settingsPageLauncher.launch(intent)
            }
            "usage_stats" -> {
                val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                settingsPageLauncher.launch(intent)
            }
            "notification" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            "notification_listener" -> {
                runCatching {
                    settingsPageLauncher.launch(
                        Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                    )
                }.onFailure {
                    Toast.makeText(this, "请到系统设置 → 通知使用权里开启专注卫士", Toast.LENGTH_LONG).show()
                }
            }
            "accessibility" -> {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                settingsPageLauncher.launch(intent)
            }
            "battery" -> {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                settingsPageLauncher.launch(intent)
            }
            "background_keepalive" -> openBackgroundKeepAliveSettings()
            "exact_alarm" -> {
                // Android 12+ 才存在这个设置页；14+ 新装默认关闭，必须让用户能一键打开
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        settingsPageLauncher.launch(
                            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                data = Uri.parse("package:$packageName")
                            }
                        )
                    }
                }
            }
            "shizuku" -> {
                val enhancer = com.focusguard.app.enhance.ShizukuEnhancer
                if (!enhancer.isAvailable()) {
                    Toast.makeText(
                        this,
                        "未检测到 Shizuku。请先安装 Shizuku 并启动（https://shizuku.rikka.app），再回来授权",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                enhancer.requestPermission()
                // 授权后自动：后台轮询（主线程 isReady 只有缓存），就绪后自愈并尝试直接开启无障碍
                Thread {
                    var ready = false
                    for (i in 0 until 40) {
                        Thread.sleep(500L)
                        if (runCatching { enhancer.isReady() }.getOrDefault(false)) {
                            ready = true
                            break
                        }
                    }
                    if (!ready) return@Thread
                    runCatching { enhancer.selfHeal(applicationContext) }
                    val a11y = runCatching {
                        enhancer.ensureAccessibility(applicationContext)
                    }.getOrDefault(false)
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (a11y) "Shizuku 已连接，已自动开启无障碍"
                            else "Shizuku 已连接（无障碍可再点一次自动开启）",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }.start()
            }
            "device_admin" -> {
                // 系统「设备管理员」：免 root、免 Shizuku，用户在系统弹窗点一下即可激活
                if (com.focusguard.app.enhance.AdminEnhancer.isActive(this)) {
                    Toast.makeText(this, "设备管理员已激活（执法瞬间锁屏可用）", Toast.LENGTH_SHORT).show()
                    return
                }
                settingsPageLauncher.launch(
                    com.focusguard.app.enhance.AdminEnhancer.activationIntent(this)
                )
            }
            "dhizuku" -> {
                val enhancer = com.focusguard.app.enhance.DhizukuEnhancer
                if (!enhancer.connect(this)) {
                    Toast.makeText(
                        this,
                        "未检测到 Dhizuku（${enhancer.lastError}）：请先安装 Dhizuku 并激活为设备所有者（需 Shizuku 支持），再回来授权",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                if (enhancer.isPermissionGranted()) {
                    // 已授权：直接启用 Lock Task
                    val ok = enhancer.grantLockTask(this)
                    Toast.makeText(
                        this,
                        if (ok) {
                            "Lock Task 已启用：锁机将进入系统级防退出，任何手势都无法退出"
                        } else {
                            "启用 Lock Task 失败：${enhancer.lastError}"
                        },
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    // 未授权：拉起 Dhizuku 授权界面（连接已建立，这次一定能弹出来）
                    enhancer.requestPermission(this) { granted ->
                        if (granted) {
                            Thread {
                                // 授权阶段只初始化连接与白名单，不提前禁用系统栏/
                                // Keyguard；这些强策略只在真正锁机时由 prepare 启用。
                                val ok = enhancer.ensureReady(applicationContext) &&
                                    (enhancer.isLockTaskPermitted(packageName) ||
                                        enhancer.grantLockTask(applicationContext))
                                val restartReady = ok && markDhizukuRestartCompleted()
                                runOnUiThread {
                                    if (restartReady) {
                                        Toast.makeText(
                                            this,
                                            "Dhizuku 已授权并初始化完成",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        restartAfterDhizukuAuthorization()
                                    } else if (ok) {
                                        Toast.makeText(
                                            this,
                                            "Dhizuku 已初始化；当前锁机中，将在下次安全进入应用时完成重启",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    } else {
                                        Toast.makeText(
                                            this,
                                            "Dhizuku 已授权，但系统级锁机初始化失败：${enhancer.lastError}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }.start()
                        } else {
                            runOnUiThread {
                                Toast.makeText(
                                    this,
                                    "Dhizuku 授权被拒绝或取消",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 打开系统的「后台运行 / 应用启动管理」。
     *
     * 自启动、关联启动、后台活动不是 Android 运行时权限，无法在应用内申请或检测，
     * 只能跳到厂商设置页让用户手动打开。这里按厂商尝试常见入口，全部失败再退回
     * 本应用的应用详情页。与 DSH Go 的「后台运行」页用的是同一类入口。
     */
    private fun openBackgroundKeepAliveSettings() {
        val maker = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        val pages = ArrayList<Intent>()
        fun addPage(pkg: String, cls: String) {
            pages.add(Intent().setComponent(android.content.ComponentName(pkg, cls)))
        }
        when {
            maker.contains("huawei") -> {
                addPage(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                )
                addPage(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
                )
                addPage(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.optimize.process.ProtectActivity"
                )
            }
            maker.contains("honor") || maker.contains("hihonor") -> {
                addPage(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                )
                addPage(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                )
            }
            maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco") -> {
                addPage(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            }
            maker.contains("vivo") || maker.contains("iqoo") -> {
                addPage(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                )
                addPage(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
                )
            }
            maker.contains("oppo") || maker.contains("oneplus") || maker.contains("realme") -> {
                addPage(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                )
                addPage(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity"
                )
            }
        }
        // 所有厂商都有的兜底：本应用的应用详情页，里面通常能进电池/后台管理。
        pages.add(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
        for (intent in pages) {
            if (runCatching {
                    settingsPageLauncher.launch(intent)
                    true
                }.getOrDefault(false)
            ) return
        }
        Toast.makeText(
            this,
            "请到系统设置 → 电池/应用启动管理里手动设置",
            Toast.LENGTH_LONG
        ).show()
    }

    /** 首次 Dhizuku 授权后重启主进程，清理授权前的 Binder/DPM 缓存。 */
    /**
     * 打开应用时锁机仍在生效：先拉锁机页，**确认它真的到前台**再关掉自己。
     *
     * 清后台后 Dhizuku/悬浮窗可能还没就绪，锁机页会拉不起来；此前直接 `finish()`
     * 的结果就是用户只看到"退回桌面"（长期反馈的"打开就闪退"）。
     * 拉不起来时改用兜底页顶住，并每 2 秒自动重试。
     */
    private fun redirectToLockWithFallback() {
        runCatching { com.focusguard.app.enforce.LockScreenActivity.show(this) }
        android.os.Handler(mainLooper).postDelayed({
            val up = runCatching {
                com.focusguard.app.enforce.LockScreenActivity.foreground ||
                    com.focusguard.app.enforce.LockOverlayManager.isShowing
            }.getOrDefault(false)
            if (up) {
                finish()
            } else {
                fallbackLockPage = true
                com.focusguard.app.util.StartupTrace.mark(this, "main.lockFallback")
                android.util.Log.w("MainActivity", "锁机页未到前台，改用兜底页顶住")
            }
        }, 600L)
    }

    private fun restartAfterDhizukuAuthorization() {
        // 旧实现先 startActivity(launcher)+finishAffinity 模拟重启：在部分 ROM 上会
        // 黑屏卡死（用户反馈"提示即将自动重启后黑屏"）。授权后真正需要的只是
        // 清掉授权前的 Binder/DPM 缓存，进程内重置即可，下次调用自动重连初始化。
        com.focusguard.app.util.StartupTrace.mark(this, "main.dhizukuReset")
        com.focusguard.app.enhance.DhizukuEnhancer.resetForRetry()
        Thread {
            val ok = runCatching {
                com.focusguard.app.enhance.DhizukuEnhancer.ensureReady(applicationContext)
            }.getOrDefault(false)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) "Dhizuku 已就绪" else "Dhizuku 已授权，稍后会自动重连",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.start()
    }

    private fun isLockActiveNow(): Boolean = runCatching {
        com.focusguard.app.data.LockState(this).shouldBlockNow
    }.getOrDefault(true)

    /** 后台同步落盘；杀进程前必须确认一次性标志已经持久化。 */
    private fun markDhizukuRestartCompleted(): Boolean {
        if (isLockActiveNow()) return false
        return getSharedPreferences("dhizuku_enhancer", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("post_grant_restart_v1", true)
            .commit()
    }

    private fun clearDhizukuRestartCompleted() {
        getSharedPreferences("dhizuku_enhancer", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("post_grant_restart_v1", false)
            .commit()
    }

    private fun migrateExistingDhizukuAuthorizationOnce() {
        val prefs = getSharedPreferences("dhizuku_enhancer", Context.MODE_PRIVATE)
        if (prefs.getBoolean("post_grant_restart_v1", false)) return
        val locked = runCatching {
            com.focusguard.app.data.LockState(this).shouldBlockNow
        }.getOrDefault(false)
        // 锁机过程中绝不杀进程；等用户正常进入主界面时再执行一次性迁移。
        if (locked) return
        Thread {
            val enhancer = com.focusguard.app.enhance.DhizukuEnhancer
            if (!enhancer.connect(applicationContext) || !enhancer.isPermissionGranted()) {
                return@Thread
            }
            val ready = enhancer.ensureReady(applicationContext) &&
                (enhancer.isLockTaskPermitted(packageName) ||
                    enhancer.grantLockTask(applicationContext))
            if (!ready) return@Thread
            // 必须同步持久化，并在耗时初始化结束后再次确认仍未进入锁机。
            if (!markDhizukuRestartCompleted()) return@Thread
            // 旧版本这里会重启应用；现在只清缓存，不再重启界面（避免黑屏卡死）。
            com.focusguard.app.enhance.DhizukuEnhancer.resetForRetry()
        }.start()
    }

    /**
     * 屏幕录制授权 Intent。
     *
     * Android 14（API 34）起系统授权框会让人选「单个应用 / 整个屏幕」——选了单个应用，
     * MediaProjection 就只截那一个应用，检测等于失效（用户反馈"只能选择一个应用"）。
     * 这里强制用「整个屏幕」的配置，恢复旧行为。
     */
    private fun screenCaptureIntent(): Intent {
        val mgr = mediaProjectionManager
        return if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                mgr.createScreenCaptureIntent(
                    android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()
                )
            }.getOrElse { mgr.createScreenCaptureIntent() }
        } else {
            mgr.createScreenCaptureIntent()
        }
    }

    private fun startGuard() {
        if (appSettings.apiKey.isBlank()) {
            Toast.makeText(this, "请先在设置中填写 API 密钥并保存", Toast.LENGTH_LONG).show()
            return
        }
        // 无障碍可用且开着截屏识别 ⇒ 用无障碍截图，不必弹「共享屏幕」
        // （常驻录屏会让系统/部分 ROM 隐藏通知正文，用户实测过）
        if (appSettings.screenshotDetection &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
            com.focusguard.app.access.GuardAccessibilityService.instance != null
        ) {
            com.focusguard.app.service.MonitorService.startWithoutProjection(this)
            return
        }
        // MediaProjection 授权每次启动都要重新申请，系统不允许复用
        launchingSystemUi = true
        // 关掉「截屏识别」= 走共享屏幕：这里**总是**先武装无障碍代点，
        // 让系统授权弹窗自动点掉（用户不用手动点「共享屏幕」）
        runCatching { com.focusguard.app.enforce.ProjectionConsent.arm() }
        com.focusguard.app.util.StartupTrace.mark(this, "main.reauthLaunch")
        runCatching {
            screenCaptureLauncher.launch(screenCaptureIntent())
        }
    }

    /**
     * 停止守护入口：先答题验证（防止被监管对象随意停止守护）。
     * 答对后真正停止。
     */
    private fun requestStopGuard() {
        showStopVerify = true
    }

    private fun stopGuard() {
        appSettings.serviceRunning = false
        serviceRunning = false
        com.focusguard.app.service.MonitorService.stopService(this)
    }

    /**
     * 「立即检测」按钮：
     * - 守护未运行 → 直接开始守护（弹屏幕录制授权）
     * - 守护运行中 → 立即触发一次检测，结果 Toast 提示（详情见 AI 对话页）
     */
    private fun testDetection() {
        if (!com.focusguard.app.service.MonitorService.isRunning) {
            Toast.makeText(this, "守护未运行，正在开启…", Toast.LENGTH_SHORT).show()
            startGuard()
            return
        }
        Toast.makeText(this, "已触发检测，结果稍后出现在 AI 对话页", Toast.LENGTH_SHORT).show()
        com.focusguard.app.service.MonitorService.requestImmediateCheck(this)
    }

    /**
     * 离开应用时从最近任务里移除自己（设置「隐藏最近任务」可关）。
     * 不是杀进程：守护服务照常运行，只是任务列表里看不到我们。
     * 注意排除「我们自己拉起系统弹窗/设置页」导致的前台切换。
     */
    /**
     * 退出后把自己从最近任务里移除的兜底。
     *
     * `onUserLeaveHint` 只覆盖"Home / 切走 / 最近任务键"这类主动离开；
     * 按返回键、手势返回、通知页面返回等都只是普通 `finish()` ——
     * 空任务在部分 ROM 上会继续留一张卡片。这里对所有 finish 路径兜底。
     */
    override fun onDestroy() {
        if (appSettings.hideFromRecents && isFinishing) {
            com.focusguard.app.util.StartupTrace.mark(this, "main.hideTask")
            runCatching { finishAndRemoveTask() }
        }
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        // 守护期间离开应用（Home/最近任务/切走）就把自己的任务从最近任务移除，
        // 防止被顺手划掉（划掉在华为上可能等同强杀，守护端很难再拉起）。
        if (!isChangingConfigurations && appSettings.guardEnabled && !launchingSystemUi &&
            !com.focusguard.app.util.LeaveGuard.isExpected()
        ) {
            com.focusguard.app.util.StartupTrace.mark(this, "main.hideTaskGuardStop")
            runCatching { finishAndRemoveTask() }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 立即隐藏（用户要求"退出后马上从最近任务消失"）。安全闸门只有两个：
        // ① launchingSystemUi —— 我们自己刚拉起系统弹窗/设置页，此刻离开前台
        //    不是用户意图；② 系统授权框正盖在顶上。
        // 不再延后、也不再因为"前台取不到"而跳过：onUserLeaveHint 本身已经证明
        // 用户离开了（先把锁机页/封锁页这类不能误关的场景交给上面的闸门）。
        // ③ 全局标记：跳浏览器/分享/导出日志/系统设置等"我们自己要离开"的场景一律不隐藏
        if (!appSettings.hideFromRecents || launchingSystemUi || isFinishing ||
            com.focusguard.app.util.LeaveGuard.isExpected()
        ) return
        val fg = runCatching {
            com.focusguard.app.service.ForegroundAppDetector.current(this)
        }.getOrNull()
        // 注意：com.android.systemui **既是**授权框宿主、也是最近任务/通知栏面板本身。
        // 只看包名会把"用户按最近任务键去看"误判成"授权框在顶"⇒ 永远不隐藏；
        // 所以要求我们确实刚拉起过授权框（arm 窗口内）才算数。
        if (fg != null && com.focusguard.app.enforce.ProjectionConsent.isConsentHost(fg) &&
            com.focusguard.app.enforce.ProjectionConsent.isArmed()
        ) {
            return
        }
        // ④ 顶上如果是系统图片选择器/相册，说明用户正在选图，不是要退出应用。
        //    以前这里会 finishAndRemoveTask()，把任务和选图回调一起销毁，
        //    选择器返回后无处可回——用户看到的就是"选图时闪退/被强制退出"。
        if (com.focusguard.app.util.LeaveGuard.isPickerHost(fg)) {
            return
        }
        com.focusguard.app.util.StartupTrace.mark(this, "main.hideTask")
        runCatching { finishAndRemoveTask() }
    }

    /**
     * 自动检测更新（静默 + 24 小时节流）：
     * 有新版且这个版本还没提醒过 ⇒ 设 [pendingUpdate] 弹一个提醒框（点「去下载」打开安装包直链）。
     * 网络失败一律静默，不打扰用户。
     */
    private fun maybeCheckUpdate() {
        if (updateCheckedThisRun) return
        if (!appSettings.autoCheckUpdate) return
        val now = System.currentTimeMillis()
        if (now - appSettings.lastUpdateCheckAt < 24 * 60 * 60 * 1000L) return
        updateCheckedThisRun = true
        val beta = appSettings.updateBetaChannel
        val installedAt = runCatching {
            packageManager.getPackageInfo(packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        Thread {
            val result = runCatching {
                com.focusguard.app.update.UpdateChecker.check(beta = beta, installedAt = installedAt)
            }
            android.os.Handler(mainLooper).post {
                appSettings.lastUpdateCheckAt = System.currentTimeMillis()
                val info = result.getOrNull() ?: return@post
                runCatching {
                    com.focusguard.app.util.StartupTrace.mark(this, "main.updateFound " + info.tag)
                }
                if (info.tag == appSettings.updatePromptedTag) return@post
                pendingUpdate = info
            }
        }.start()
    }

    override fun onPause() {
        serviceTickHandler.removeCallbacks(serviceTickRunnable)
        super.onPause()
    }

    override fun onResume() {
        com.focusguard.app.util.StartupTrace.markHealthy(this)
        // 从系统弹窗/设置页回来：不再是“正在拉起系统界面”
        android.util.Log.d("MainActivity", "onResume（此前是否在拉系统界面=$launchingSystemUi）")
        launchingSystemUi = false
        super.onResume()
        // 从系统设置页返回后同步权限状态
        syncPermissionFlags()
        // 截屏开关改动后回到主界面立即生效
        applyScreenshotBlock()
        permissionRefreshTick++
        // 自动检测更新（24 小时一次；有新版会弹提醒，可用「稍后」忽略）
        maybeCheckUpdate()
        // 开机自动恢复守护：界面真正就绪后再延迟 800ms 请求授权（窗口已获得焦点），
        // 避免"在 onCreate 里弹授权框"那条曾导致部分 ROM 闪退的路径。
        val autoResumePending = pendingAutoResumeGuard
        if (pendingAutoResumeGuard) {
            pendingAutoResumeGuard = false
            com.focusguard.app.util.StartupTrace.mark(this, "main.autoResumeIntent")
            android.os.Handler(mainLooper).postDelayed({
                val skip = when {
                    startupSafeMode -> "safeMode"
                    isLockActiveNow() -> "locked"
                    com.focusguard.app.service.MonitorService.isRunning -> "running"
                    appSettings.apiKey.isBlank() -> "noKey"
                    !appSettings.autoResumeGuardOnBoot -> "disabled"
                    else -> null
                }
                if (skip != null) {
                    com.focusguard.app.util.StartupTrace.mark(this, "main.autoResumeSkip $skip")
                    return@postDelayed
                }
                if (appSettings.screenshotDetection &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ) {
                    // 无障碍截图不依赖录屏令牌。等无障碍重连后由 ensureMonitoring
                    // 直接恢复，不要走 startGuard 的共享屏幕兜底去弹授权框。
                    com.focusguard.app.util.StartupTrace.mark(this, "main.autoResumeA11y")
                    com.focusguard.app.service.MonitorService.ensureMonitoring(this, "auto-resume")
                    return@postDelayed
                }
                com.focusguard.app.util.StartupTrace.mark(this, "main.autoResumeStart")
                startGuard()
            }, 800L)
        }

        // ── 录屏授权自动恢复 ───────────────────────────────
        // 触发场景：① 系统回收录屏授权后，守护服务把本界面拉起来（EXTRA_RESTORE_PROJECTION）；
        // ② 用户自己打开应用，而守护本应在跑、却因授权丢失停下了（guardEnabled 仍为 true）。
        // 每个进程最多主动弹一次，避免用户点「拒绝」后一回到界面就又弹 → 死循环。
        if (!autoResumePending && !projectionRestoreRequested) {
            if (appSettings.guardEnabled && appSettings.screenshotDetection &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !com.focusguard.app.service.MonitorService.isRunning &&
                !startupSafeMode && !isLockActiveNow()
            ) {
                // 截屏识别模式：只尝试用无障碍恢复，绝不自动弹录屏授权。
                runCatching {
                    com.focusguard.app.service.MonitorService.ensureMonitoring(this, "main-resume")
                }
            }
            val shouldRestore = pendingProjectionRestore || appSettings.guardEnabled
            pendingProjectionRestore = false
            if (shouldRestore && !startupSafeMode && !isLockActiveNow() &&
                !com.focusguard.app.service.MonitorService.isRunning &&
                appSettings.autoGrantProjection && appSettings.apiKey.isNotBlank() &&
                !(appSettings.screenshotDetection && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            ) {
                projectionRestoreRequested = true
                android.os.Handler(mainLooper).postDelayed({
                    if (!com.focusguard.app.service.MonitorService.isRunning && !isLockActiveNow()) {
                        com.focusguard.app.util.StartupTrace.mark(this, "main.restoreProjection")
                        requestPermission("screen_capture")
                    }
                }, 500L)
            }
        } else {
            pendingProjectionRestore = false
        }
        // 守护按钮状态按**真实值**校正：延后 800ms（刚点「开始守护」时服务还在启动中，
        // 立刻刷新会把按钮又变回「开始守护」），之后每 3 秒再校一次
        serviceTickHandler.removeCallbacks(serviceTickRunnable)
        serviceTickHandler.postDelayed(serviceTickRunnable, 800L)

        // 自愈：守护"显示开着"但检测循环已停（心跳停止）→ 尝试复活
        try {
            if (com.focusguard.app.service.MonitorService.isRunning &&
                !com.focusguard.app.service.MonitorService.isLoopAlive()
            ) {
                if (!startupSafeMode) com.focusguard.app.service.MonitorService.resurrect(this)
            }
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "复活守护失败：${e.message}")
        }

        // 回到前台时再检查一次锁机状态：
        // 覆盖"应用已在后台 → 锁机开始 → 用户切回主界面"的场景
        try {
            val lockState = com.focusguard.app.data.LockState(this)
            if (lockState.isLocked && lockState.shouldBlockNow) {
                com.focusguard.app.service.LockGuardService.ensureRunning(this)
                com.focusguard.app.enforce.LockScreenActivity.show(this)
                finish()
            }
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "onResume 锁机检查失败：${e.message}")
        }
    }
}

/**
 * 锁机兜底页：锁机生效但锁机页没能到前台时顶住界面，并每 2 秒自动重试拉起。
 *
 * 目的：清后台后 Dhizuku/悬浮窗可能还没就绪，锁机页会拉不起来；
 * 此前直接 finish() 的结果就是用户只看到"退回桌面"（长期反馈的"打开就闪退"）。
 */
@Composable
private fun LockRedirectFallback(onOpenLock: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(2_000L)
            runCatching { com.focusguard.app.enforce.LockScreenActivity.reassert(ctx) }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppTheme.colors.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(28.dp)
        ) {
            Text(
                "锁机进行中",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.onBackground
            )
            Text(
                "正在恢复锁机界面…若一直停在这里，点下面的按钮",
                fontSize = 13.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.6f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Button(onClick = onOpenLock, shape = RoundedCornerShape(12.dp)) {
                Text("打开锁机界面")
            }
        }
    }
}

/**
 * 安全模式页：上次启动异常时，本次只渲染这一页（不做任何重活），保证能打开并拿到诊断。
 */
@Composable
private fun SafeModeScreen(onRetryNormal: () -> Unit, onCopyDiag: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppTheme.colors.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(28.dp)
        ) {
            Text(
                "安全模式",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = AppTheme.colors.onBackground
            )
            Text(
                "上次启动没跑完（可能是被杀、卡死或启动期出错），本次已跳过自动拉起与系统弹窗。",
                fontSize = 13.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.7f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Text(
                "版本 v" + com.focusguard.app.BuildConfig.VERSION_NAME,
                fontSize = 12.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
            )
            Button(onClick = onCopyDiag, shape = RoundedCornerShape(12.dp)) {
                Text("复制诊断信息（发给我）")
            }
            TextButton(onClick = onRetryNormal) { Text("以正常模式重试") }
        }
    }
}
