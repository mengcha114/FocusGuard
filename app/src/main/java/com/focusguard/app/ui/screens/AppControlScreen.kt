package com.focusguard.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.focusguard.app.detection.AppCategory
import com.focusguard.app.detection.AppCategoryStore
import com.focusguard.app.detection.AppClassifier
import com.focusguard.app.detection.AppInventory
import com.focusguard.app.detection.InstalledApp
import com.focusguard.app.data.AppBlockStore
import com.focusguard.app.usage.AppUsageRule
import com.focusguard.app.usage.UsageRuleStore
import kotlinx.coroutines.launch

/**
 * 应用管控页。
 *
 * 点击任意应用直接进入编辑弹窗，一个弹窗里完成全部设置：
 * - 应用类型（自动识别 / 游戏 / 学习办公 / 视频 / 短视频 / 社交 / 系统）
 * - 允许使用时间（到点前只计时不检测；超过后开始 AI 检测）
 * - 最多使用时间（超过后全屏封锁）
 */
@Composable
fun AppControlScreen() {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var filterText by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var editingApp by remember { mutableStateOf<InstalledApp?>(null) }
    // ── 批量操作（多选）──
    var batchMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchMsg by remember { mutableStateOf<String?>(null) }
    var showBatchVerify by remember { mutableStateOf(false) }
    var showBatchSheet by remember { mutableStateOf(false) }
    var pendingBatchAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val batchScope = rememberCoroutineScope()

    // 读取已安装应用（含自动识别出的分类）
    LaunchedEffect(Unit) {
        loading = true
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val store = AppCategoryStore.shared(context)
            apps = AppInventory.listLaunchableApps(context, store)
        }
        loading = false
    }

    val filteredApps = remember(apps, selectedTab, filterText) {
        apps.filter { app ->
            val matchesSearch = filterText.isBlank() ||
                app.label.contains(filterText, ignoreCase = true) ||
                app.packageName.contains(filterText, ignoreCase = true)
            val matchesTab = when (selectedTab) {
                1 -> app.category == AppCategory.GAME || app.category == AppCategory.SHORT_VIDEO
                2 -> app.category == AppCategory.STUDY
                3 -> AppClassifier.needsAiDetection(app.category)
                else -> true
            }
            matchesSearch && matchesTab
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("应用管控", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Text(
            "点击应用即可设置类型与使用时长，纯游戏自动拦截，视频/社交由 AI 动态识别",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f)
        )

        // ── 搜索 ──────────────────────────────────────
        OutlinedTextField(
            value = filterText,
            onValueChange = { filterText = it },
            placeholder = { Text("搜索应用...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            singleLine = true
        )

        // ── 分类 Tab ──────────────────────────────────
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onBackground
        ) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }) {
                Text("全部 (${apps.size})", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }) {
                Text("游戏/娱乐", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }) {
                Text("学习/办公", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }) {
                Text("需 AI 识别", modifier = Modifier.padding(12.dp))
            }
        }

        // ── 应用列表 ──────────────────────────────────
        if (loading) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(10.dp))
                    Text("正在读取应用列表…", color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f), fontSize = 13.sp)
                }
            }
        } else {
            // ── 批量操作：入口做成整行按钮（此前只是一个不起眼的文字按钮）──
            if (!batchMode) {
                Button(
                    onClick = {
                        batchMode = true
                        selected = emptySet()
                        batchMsg = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("批量设置应用（可多选）", fontSize = 14.sp) }
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "已选 ${selected.size} / ${filteredApps.size}",
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = {
                                selected = if (selected.size == filteredApps.size) emptySet()
                                else filteredApps.map { it.packageName }.toSet()
                            }) { Text(if (selected.size == filteredApps.size) "取消全选" else "全选", fontSize = 13.sp) }
                            TextButton(onClick = {
                                selected = filteredApps.map { it.packageName }.toSet() - selected
                            }) { Text("反选", fontSize = 13.sp) }
                            TextButton(onClick = {
                                batchMode = false
                                selected = emptySet()
                                batchMsg = null
                            }) { Text("退出", fontSize = 13.sp) }
                        }
                        Button(
                            onClick = { showBatchSheet = true },
                            enabled = selected.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                if (selected.isEmpty()) "先勾选要设置的应用"
                                else "下一步：批量设置（${selected.size} 个）",
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
            batchMsg?.let {
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    bottom = 12.dp + com.focusguard.app.ui.theme.LocalLiquidBottomBarPadding.current
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredApps, key = { it.packageName }) { app ->
                    val isSel = app.packageName in selected
                    AppControlRow(
                        app = app,
                        hasRule = remember(app.packageName) {
                            UsageRuleStore.shared(context).getRule(app.packageName) != null
                        },
                        inBatch = batchMode,
                        checked = isSel,
                        onClick = {
                            if (batchMode) {
                                selected = if (isSel) selected - app.packageName
                                else selected + app.packageName
                            } else {
                                editingApp = app
                            }
                        }
                    )
                }
            }
            // 批量改动管控规则：与单应用弹窗一致——保存规则需要答题（防篡改）
            if (showBatchVerify) {
                val pending = pendingBatchAction
                com.focusguard.app.ui.components.VerifyDialog(
                    title = "批量修改管控需要先答题",
                    description = "应用管控规则改了就等于放行/收紧这些应用，需要先答对一道题。" +
                        "本题由应用本地题库按你的年级出题，与 AI 无关；答错立即换题，错 5 次要等 1 分钟。",
                    confirmText = "验证并应用",
                    onPassed = {
                        showBatchVerify = false
                        pending?.invoke()
                        pendingBatchAction = null
                        batchMode = false
                        selected = emptySet()
                        batchScope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val store = AppCategoryStore.shared(context)
                                apps = AppInventory.listLaunchableApps(context, store, forceRefresh = true)
                            }
                        }
                    },
                    onCancel = { showBatchVerify = false }
                )
            }
            // 批量设置窗口（应用类型 / 允许使用时长 / 最多使用时长 / 清除管控）
            if (showBatchSheet) {
                BatchEditSheet(
                    count = selected.size,
                    onDismiss = { showBatchSheet = false },
                    onApply = { category, trigger, hard, clear ->
                        val targets = selected.toList()
                        showBatchSheet = false
                        pendingBatchAction = {
                            val catStore = AppCategoryStore.shared(context)
                            val ruleStore = UsageRuleStore.shared(context)
                            val blockStore = AppBlockStore(context)
                            var anyHardBlock = false
                            targets.forEach { pkg ->
                                if (clear) {
                                    blockStore.clear(pkg)
                                    ruleStore.removeRule(pkg)
                                    ruleStore.resetToday(pkg)
                                    com.focusguard.app.enforce.AppBlockActivity.dismissIfShowing(pkg)
                                    return@forEach
                                }
                                if (category != null) catStore.setUserOverride(pkg, category)
                                if (trigger != null || hard != null) {
                                    val cur = ruleStore.getRule(pkg)
                                    var t = trigger ?: cur?.triggerMinutes
                                    var h = hard ?: cur?.hardBlockMinutes
                                    // AppUsageRule 要求 hard >= trigger：
                                    // 只填了允许时长而旧的硬封锁更小 ⇒ 抬到相等；
                                    // 只填了硬封锁而旧的允许时长更大 ⇒ 把允许时长压到相等。
                                    if (t != null && h != null) {
                                        if (h < t) h = t
                                        if (t > h) t = h
                                    }
                                    if (h != null) anyHardBlock = true
                                    if (t != null || h != null) {
                                        runCatching { ruleStore.setRule(AppUsageRule(pkg, t, h)) }
                                    }
                                }
                                blockStore.clear(pkg)
                                ruleStore.resetToday(pkg)
                            }
                            if (clear) com.focusguard.app.enforce.AppBlockOverlay.hide()
                            // 设了硬封锁就必须让守护跑起来，否则"超时后仍可使用"（单应用弹窗里也是这么做的）
                            if (anyHardBlock) {
                                com.focusguard.app.service.LockGuardService.start(context)
                                com.focusguard.app.service.GuardWatchdogWorker.schedule(context)
                            }
                            com.focusguard.app.enforce.AppBlockActivity.let { }
                            AppInventory.invalidate()
                            batchMsg = if (clear) "已清除 ${targets.size} 个应用的管控规则"
                            else "已更新 ${targets.size} 个应用的设置"
                        }
                        showBatchVerify = true
                    }
                )
            }
        }
    }

    // ── 编辑弹窗：类型 + 时长一体 ────────────────────
    val scope = rememberCoroutineScope()
    editingApp?.let { app ->
        AppEditSheet(
            app = app,
            onDismiss = { editingApp = null },
            onSaved = { category, rule ->
                val categoryStore = AppCategoryStore.shared(context)
                val ruleStore = UsageRuleStore.shared(context)

                // 限额改动后必须解除既有封锁，否则旧封锁在新限额下仍然生效
                // （用户反馈"修改限额后软件仍被封锁"的根因）：
                // ① 清掉 AI 执法下发的临时封锁截止时间
                // ② 归零今日累计，让新限额从干净状态重新计时
                // ③ 若封锁页正挂在前台，通知它自行退出
                AppBlockStore(context).clear(app.packageName)
                ruleStore.resetToday(app.packageName)
                com.focusguard.app.enforce.AppBlockActivity
                    .dismissIfShowing(app.packageName)
                com.focusguard.app.enforce.AppBlockOverlay.hide()
                if (category == null) {
                    categoryStore.clearUserOverride(app.packageName)
                } else {
                    categoryStore.setUserOverride(app.packageName, category)
                }
                if (rule == null) {
                    ruleStore.removeRule(app.packageName)
                } else {
                    ruleStore.setRule(rule)
                    // 设了硬封锁上限就必须启动守护服务，
                    // 否则超限后没人负责拉起封锁页（用户反馈"超时后仍可使用"的根因）
                    if (rule.hardBlockMinutes != null) {
                        com.focusguard.app.service.LockGuardService.start(context)
                        com.focusguard.app.service.GuardWatchdogWorker.schedule(context)
                    }
                }
                AppInventory.invalidate()
                editingApp = null
                // 重新加载以刷新分类显示
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val store = AppCategoryStore.shared(context)
                        apps = AppInventory.listLaunchableApps(context, store, forceRefresh = true)
                    }
                }
            }
        )
    }
}

/** 批量设置弹窗：应用类型 / 允许使用时长 / 最多使用时长 / 清除管控（改动需答题，与单应用一致）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchEditSheet(
    count: Int,
    onDismiss: () -> Unit,
    onApply: (category: AppCategory?, trigger: Int?, hard: Int?, clear: Boolean) -> Unit
) {
    var selectedCategory by remember { mutableStateOf<AppCategory?>(null) }   // null = 不修改
    var allowText by remember { mutableStateOf("") }                          // 空 = 不修改
    var maxText by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "批量设置 · 已选 $count 个应用",
                fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "只填你想改的项；没填的保持原样。保存前需要答一道题（和单应用设置一样）。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f)
            )

            Text("应用类型", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            val options = listOf(
                null to "不修改",
                AppCategory.GAME to "游戏",
                AppCategory.STUDY to "学习/办公",
                AppCategory.VIDEO to "视频",
                AppCategory.SHORT_VIDEO to "短视频",
                AppCategory.SOCIAL to "社交",
                AppCategory.SYSTEM to "系统"
            )
            options.chunked(4).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { (cat, label) ->
                        FilterChip(
                            shape = RoundedCornerShape(10.dp),
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(label, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f))
            Text("使用时长限制（可选）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = allowText,
                onValueChange = { allowText = it; errorMsg = null },
                label = { Text("允许使用时间（分钟）") },
                placeholder = { Text("留空 = 不修改；如 30") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            OutlinedTextField(
                value = maxText,
                onValueChange = { maxText = it; errorMsg = null },
                label = { Text("最多使用时间（分钟）") },
                placeholder = { Text("留空 = 不修改；如 60，超过后全屏封锁") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            errorMsg?.let {
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }

            Button(
                onClick = {
                    val trigger = allowText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
                    val hard = maxText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
                    if (allowText.trim().isNotEmpty() && trigger == null) {
                        errorMsg = "「允许使用时间」要填数字（分钟）"; return@Button
                    }
                    if (maxText.trim().isNotEmpty() && hard == null) {
                        errorMsg = "「最多使用时间」要填数字（分钟）"; return@Button
                    }
                    if (trigger != null && hard != null && hard < trigger) {
                        errorMsg = "「最多使用时间」不能小于「允许使用时间」"; return@Button
                    }
                    if (selectedCategory == null && trigger == null && hard == null) {
                        errorMsg = "至少要改一项（类型 / 时长）"; return@Button
                    }
                    onApply(selectedCategory, trigger, hard, false)
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) { Text("应用到 $count 个应用", fontSize = 15.sp) }

            OutlinedButton(
                onClick = { onApply(null, null, null, true) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) { Text("清除这 $count 个应用的管控（解除限时/封锁）", fontSize = 14.sp) }
        }
    }
}

/** 应用行：图标 + 名称 + 分类标签 + 时长规则标记。 */
@Composable
private fun AppControlRow(
    app: InstalledApp,
    hasRule: Boolean,
    inBatch: Boolean = false,
    checked: Boolean = false,
    onClick: () -> Unit
) {
    val (statusLabel, statusColor) = when (app.category) {
        AppCategory.GAME -> "游戏" to MaterialTheme.colorScheme.error
        AppCategory.STUDY -> "学习" to MaterialTheme.colorScheme.tertiary
        AppCategory.SYSTEM -> "系统" to MaterialTheme.colorScheme.onSurfaceVariant
        AppCategory.VIDEO -> "视频" to MaterialTheme.colorScheme.tertiary
        AppCategory.SHORT_VIDEO -> "短视频" to MaterialTheme.colorScheme.tertiary
        AppCategory.SOCIAL -> "社交" to MaterialTheme.colorScheme.tertiary
        AppCategory.UNKNOWN -> "未知" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    val iconBitmap: ImageBitmap? = remember(app.packageName) {
        runCatching { app.icon?.toBitmap(48, 48)?.asImageBitmap() }.getOrNull()
    }

    val highlight = inBatch && checked
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(
            if (highlight) 2.dp else 1.dp,
            if (highlight) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (highlight) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            else com.focusguard.app.ui.theme.cardContainer()
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 批量模式：最前面给一个勾选框，选中态再叠高亮底色 + 边框（此前完全分不出来）
            if (inBatch) {
                Checkbox(checked = checked, onCheckedChange = null)
                Spacer(Modifier.width(4.dp))
            }
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp)
                )
            } else {
                Box(
                    modifier = Modifier.size(36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        app.label.take(1),
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1
                )
                Text(
                    text = app.packageName,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f),
                    maxLines = 1
                )
            }

            if (highlight) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "已选",
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            if (hasRule) {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "限时",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
            }

            Surface(
                color = statusColor.copy(alpha = 0.2f),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = statusLabel,
                    color = statusColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}

/** 应用编辑底部弹窗：类型 + 允许使用时间 + 最多使用时间。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppEditSheet(
    app: InstalledApp,
    onDismiss: () -> Unit,
    onSaved: (category: AppCategory?, rule: AppUsageRule?) -> Unit
) {
    val context = LocalContext.current
    val categoryStore = remember { AppCategoryStore.shared(context) }
    val ruleStore = remember { UsageRuleStore.shared(context) }

    // 初始值：用户手动设置优先，否则取自动识别分类
    val initialCategory = remember {
        categoryStore.getUserOverride(app.packageName) ?: app.category
    }
    var selectedCategory by remember {
        mutableStateOf<AppCategory?>(initialCategory)
    }
    val existingRule = remember { ruleStore.getRule(app.packageName) }
    val initialAllow = remember { existingRule?.triggerMinutes?.toString() ?: "" }
    val initialMax = remember { existingRule?.hardBlockMinutes?.toString() ?: "" }
    var allowMinutes by remember { mutableStateOf(initialAllow) }
    var maxMinutes by remember { mutableStateOf(initialMax) }
    // 逐应用的豁免开关（与设置里的两份白名单是同一份数据）
    val settingsForExempt = remember { com.focusguard.app.data.Settings(context) }
    val initialOverlayExempt = remember {
        app.packageName in settingsForExempt.overlayWhitelist
    }
    val initialFreezeExempt = remember {
        app.packageName in settingsForExempt.freezeWhitelist
    }
    var overlayExempt by remember { mutableStateOf(initialOverlayExempt) }
    var freezeExempt by remember { mutableStateOf(initialFreezeExempt) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    // 把本应用的豁免勾选写回两份白名单
    fun writeExempt(s: com.focusguard.app.data.Settings) {
        val pkg = app.packageName
        val ov = s.overlayWhitelist.toMutableSet()
        if (overlayExempt) ov.add(pkg) else ov.remove(pkg)
        s.setOverlayWhitelist(ov)
        val fz = s.freezeWhitelist.toMutableSet()
        if (freezeExempt) fz.add(pkg) else fz.remove(pkg)
        s.setFreezeWhitelist(fz)
    }

    // 是否有未保存的更改：任一字段与初始值不同即为"脏"。
    // 无更改 → 保存按钮灰色（禁用感）；有更改 → 亮色可保存；改回原值自动恢复灰色。
    val isDirty = selectedCategory != initialCategory ||
        allowMinutes != initialAllow ||
        maxMinutes != initialMax ||
        overlayExempt != initialOverlayExempt ||
        freezeExempt != initialFreezeExempt

    // 防篡改答题验证（首次免费，之后每次保存规则都要答题）
    var showVerify by remember { mutableStateOf(false) }
    var pendingRule by remember { mutableStateOf<AppUsageRule?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = app.label,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = app.packageName,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f)
            )

            // ── 应用类型 ──────────────────────────────
            Text("应用类型", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))

            val options = listOf(
                null to "自动识别",
                AppCategory.GAME to "游戏",
                AppCategory.STUDY to "学习/办公",
                AppCategory.VIDEO to "视频",
                AppCategory.SHORT_VIDEO to "短视频",
                AppCategory.SOCIAL to "社交",
                AppCategory.SYSTEM to "系统"
            )
            options.chunked(4).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { (cat, label) ->
                        FilterChip(shape = RoundedCornerShape(10.dp),
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(label, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            // 敏感标记改动后强制重算（同一弹窗内连续切换）
            var settingsRevision by remember { mutableIntStateOf(0) }
            // ── 标为敏感（写回敏感应用列表，检测时跳过截屏与内容上传）──
            val sensitiveNow = remember(app.packageName, settingsRevision) {
                runCatching {
                    com.focusguard.app.data.Settings(context).sensitiveApps
                        .split(',', '，', ';', '；', '、', '\n')
                        .map { it.trim().lowercase() }
                        .filter { it.isNotEmpty() }
                        .any { app.packageName.lowercase().contains(it) || (app.label.isNotBlank() && app.label.lowercase().contains(it)) }
                }.getOrDefault(false)
            }
            var marked by remember(app.packageName, settingsRevision) { mutableStateOf(sensitiveNow) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("标为敏感应用", fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        "检测到此应用时不截图、不读屏幕内容、不上传",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f)
                    )
                }
                Switch(checked = marked, onCheckedChange = { on ->
                    // 锁机期间禁止改「检测相关」配置（与设置页同一条规则）：
                    // 标为敏感会让该应用直接免检（L0 直接 PRIVACY_SKIP），
                    // 属于能被用来绕过执法的改动。
                    if (com.focusguard.app.data.LockState(context).isLocked) {
                        android.widget.Toast.makeText(
                            context,
                            "锁机期间不能修改检测与隐私配置，锁机结束后再改",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        return@Switch
                    }
                    marked = on
                    val store = com.focusguard.app.data.Settings(context)
                    val cur = store.sensitiveApps
                        .split(',', '，', ';', '；', '、', '\n')
                        .map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                    if (on) {
                        if (cur.none { it.equals(app.packageName, true) }) cur.add(app.packageName)
                    } else {
                        cur.removeAll { it.equals(app.packageName, true) }
                    }
                    store.sensitiveApps = cur.joinToString(",")
                    settingsRevision++
                })
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f))

            // ── 使用时长 ──────────────────────────────
            Text("使用时长限制（可选）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))

            OutlinedTextField(
                value = allowMinutes,
                onValueChange = { allowMinutes = it; errorMsg = null },
                label = { Text("允许使用时间（分钟）") },
                placeholder = { Text("如 30，超过后开始 AI 检测") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            OutlinedTextField(
                value = maxMinutes,
                onValueChange = { maxMinutes = it; errorMsg = null },
                label = { Text("最多使用时间（分钟）") },
                placeholder = { Text("如 60，超过后全屏封锁") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Text(
                text = "留空表示不限制，最多使用时间必须 ≥ 允许使用时间；"
                    + "设了时长的应用在到点前不做 AI 检测，没设规则的应用照常检测",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f)
            )

            errorMsg?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }

            // ── 豁免开关（放到最后，避免把「应用类型」标签和选项拆开）──
            Text(
                "豁免（可选）",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f)
            )

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("悬浮窗豁免", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "锁机时允许它弹出悬浮窗（不被遮盖/冻结）",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f)
                    )
                }
                androidx.compose.material3.Switch(
                    checked = overlayExempt,
                    onCheckedChange = { overlayExempt = it }
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("冻结豁免", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "锁机与 AI 执法都不会冻结它（如系统「主题中心」）",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f)
                    )
                }
                androidx.compose.material3.Switch(
                    checked = freezeExempt,
                    onCheckedChange = { freezeExempt = it }
                )
            }

            Spacer(Modifier.height(4.dp))

            // ── 操作按钮 ──────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("取消") }
                Button(
                    onClick = {
                        val trigger = allowMinutes.trim().toIntOrNull()
                        val hard = maxMinutes.trim().toIntOrNull()
                        when {
                            trigger != null && trigger <= 0 ->
                                errorMsg = "允许使用时间必须大于 0"
                            hard != null && hard <= 0 ->
                                errorMsg = "最多使用时间必须大于 0"
                            trigger != null && hard != null && hard < trigger ->
                                errorMsg = "最多使用时间必须 ≥ 允许使用时间"
                            else -> {
                                val rule = if (trigger != null || hard != null) {
                                    AppUsageRule(
                                        packageName = app.packageName,
                                        triggerMinutes = trigger,
                                        hardBlockMinutes = hard
                                    )
                                } else null
                                // 防篡改：首次配置免费，之后每次保存需答题验证
                                val settings = com.focusguard.app.data.Settings(context)
                                // 豁免名单即时写入（与规则一起保存）
                                writeExempt(settings)
                                if (settings.settingsEditCount > 0) {
                                    pendingRule = rule
                                    showVerify = true
                                } else {
                                    settings.settingsEditCount = settings.settingsEditCount + 1
                                    onSaved(selectedCategory, rule)
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    enabled = isDirty,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isDirty) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f)
                    )
                ) { Text("保存") }
            }
        }

        // ── 修改规则答题验证对话框（答错即换题、错 5 次冷却 1 分钟、换题 5 次） ──
        if (showVerify) {
            com.focusguard.app.ui.components.VerifyDialog(
                title = "修改规则需先答题",
                description = "为防止限制被随意篡改，请先答对一道题。",
                confirmText = "验证并保存",
                onPassed = {
                    com.focusguard.app.data.Settings(context).settingsEditCount =
                        com.focusguard.app.data.Settings(context).settingsEditCount + 1
                    showVerify = false
                    writeExempt(com.focusguard.app.data.Settings(context))
                    onSaved(selectedCategory, pendingRule)
                },
                onCancel = { showVerify = false }
            )
        }
    }
}
