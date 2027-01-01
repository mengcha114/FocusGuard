package com.focusguard.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import com.focusguard.app.ui.kit.*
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
import androidx.compose.material3.TabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ExperimentalMaterial3Api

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
        Text("应用管控", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AppTheme.colors.onBackground)
        Text(
            "点击应用即可设置类型与使用时长，纯游戏自动拦截，视频/社交由 AI 动态识别",
            fontSize = 14.sp,
            color = AppTheme.colors.onBackground.copy(alpha = 0.7f)
        )

        // ── 搜索 ──────────────────────────────────────
        OutlinedTextField(
            value = filterText,
            onValueChange = { filterText = it },
            placeholder = { Text("搜索应用...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            singleLine = true, placeholderText = "搜索应用..."
)

        // ── 分类 Tab ──────────────────────────────────
                if (AppUiState.kit == AppUiKit.FOCUS) {
TabRow(
            selectedTabIndex = selectedTab,
            containerColor = AppTheme.colors.surfaceVariant,
            contentColor = AppTheme.colors.onBackground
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
        } else {
            KitTabButtons(
                labels = listOf("全部 (${apps.size})", "游戏/娱乐", "学习/办公", "需 AI 识别"),
                selectedIndex = selectedTab,
                onSelect = { selectedIndex -> selectedTab = selectedIndex }
            )
        }

        // ── 应用列表 ──────────────────────────────────
        if (loading) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = AppTheme.colors.primary)
                    Spacer(Modifier.height(10.dp))
                    Text("正在读取应用列表…", color = AppTheme.colors.onBackground.copy(alpha = 0.5f), fontSize = 13.sp)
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
                    color = AppTheme.colors.primary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "已选 ${selected.size} / ${filteredApps.size}",
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                color = AppTheme.colors.primary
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
                Text(it, fontSize = 12.sp, color = AppTheme.colors.tertiary)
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

/** 批量设置弹窗：类型 / 时长 一次设置到多个应用；底部固定操作栏。 */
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

    fun applyNow() {
        val trigger = allowText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        val hard = maxText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (allowText.trim().isNotEmpty() && trigger == null) {
            errorMsg = "「允许使用时间」要填数字（分钟）"; return
        }
        if (maxText.trim().isNotEmpty() && hard == null) {
            errorMsg = "「最多使用时间」要填数字（分钟）"; return
        }
        if (trigger != null && hard != null && hard < trigger) {
            errorMsg = "「最多使用时间」不能小于「允许使用时间」"; return
        }
        if (selectedCategory == null && trigger == null && hard == null) {
            errorMsg = "至少要改一项（类型 / 时长）"; return
        }
        onApply(selectedCategory, trigger, hard, false)
    }

    // 打开即全展开，避免「半展开 → 自动弹到全高」闪一下
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxBodyHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.6f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AppTheme.colors.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            // ── 固定头部 ─────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "批量设置 · 已选 $count 个应用",
                        fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        color = AppTheme.colors.onBackground
                    )
                    Text(
                        "只填你想改的项；没填的保持原样。保存前需要答一道题",
                        fontSize = 12.sp, color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
                    )
                }
                TextButton(onClick = { onApply(null, null, null, true) }) {
                    Text(
                        "清除管控",
                        fontSize = 13.sp,
                        color = AppTheme.colors.error
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))

            // ── 中部：可滚动 ─────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 14.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SheetLabel("应用类型")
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
                        repeat(4) { idx ->
                            val opt = rowItems.getOrNull(idx)
                            if (opt == null) {
                                Spacer(Modifier.weight(1f))
                            } else {
                                CategoryChip(
                                    label = opt.second,
                                    selected = selectedCategory == opt.first,
                                    onClick = { selectedCategory = opt.first },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
                SheetLabel("使用时长限制（可选）")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = allowText,
                        onValueChange = { allowText = it; errorMsg = null },
                        label = { Text("允许（分钟）", fontSize = 12.sp) },
                        placeholder = { Text("不修改", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), labelText = "允许（分钟）", placeholderText = "不修改"
)
                    OutlinedTextField(
                        value = maxText,
                        onValueChange = { maxText = it; errorMsg = null },
                        label = { Text("最多（分钟）", fontSize = 12.sp) },
                        placeholder = { Text("不修改", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), labelText = "最多（分钟）", placeholderText = "不修改"
)
                }
                Text(
                    "留空 = 不修改；最多使用时间需 ≥ 允许使用时间",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.4f)
                )
                errorMsg?.let {
                    Text(it, fontSize = 12.sp, color = AppTheme.colors.error)
                }
            }

            // ── 固定底部操作栏 ───────────────────────
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("取消") }
                Button(
                    onClick = { applyNow() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("应用到 $count 个应用", fontSize = 14.sp) }
            }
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
        AppCategory.GAME -> "游戏" to AppTheme.colors.error
        AppCategory.STUDY -> "学习" to AppTheme.colors.tertiary
        AppCategory.SYSTEM -> "系统" to AppTheme.colors.onSurfaceVariant
        AppCategory.VIDEO -> "视频" to AppTheme.colors.tertiary
        AppCategory.SHORT_VIDEO -> "短视频" to AppTheme.colors.tertiary
        AppCategory.SOCIAL -> "社交" to AppTheme.colors.tertiary
        AppCategory.UNKNOWN -> "未知" to AppTheme.colors.onSurfaceVariant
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
            if (highlight) AppTheme.colors.primary
            else AppTheme.colors.outline.copy(alpha = 0.6f)
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (highlight) AppTheme.colors.primary.copy(alpha = 0.14f)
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
                        color = AppTheme.colors.onBackground.copy(alpha = 0.5f)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = AppTheme.colors.onBackground,
                    maxLines = 1
                )
                Text(
                    text = app.packageName,
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.4f),
                    maxLines = 1
                )
            }

            if (highlight) {
                Surface(
                    color = AppTheme.colors.primary,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "已选",
                        color = AppTheme.colors.onPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            if (hasRule) {
                Surface(
                    color = AppTheme.colors.primary.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "限时",
                        color = AppTheme.colors.primary,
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

/** 应用编辑底部弹窗：应用类型 + 保护 + 豁免；底部固定「取消 / 保存」。 */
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
    val isDirty = selectedCategory != initialCategory ||
        allowMinutes != initialAllow ||
        maxMinutes != initialMax ||
        overlayExempt != initialOverlayExempt ||
        freezeExempt != initialFreezeExempt

    // 防篡改答题验证（首次免费，之后每次保存规则都要答题）
    var showVerify by remember { mutableStateOf(false) }
    var pendingRule by remember { mutableStateOf<AppUsageRule?>(null) }

    // 敏感应用状态
    var settingsRevision by remember { mutableIntStateOf(0) }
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

    fun onSaveClick() {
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
    }

    // 打开即全展开，避免「半展开 → 自动弹到全高」闪一下
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxBodyHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.6f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AppTheme.colors.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            // ── 固定头部 ─────────────────────────────
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(
                    text = app.label,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AppTheme.colors.onBackground
                )
                Text(
                    text = app.packageName,
                    fontSize = 12.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.45f)
                )
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))

            // ── 中部：可滚动 ─────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 14.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SheetLabel("应用类型")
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
                        repeat(4) { idx ->
                            val opt = rowItems.getOrNull(idx)
                            if (opt == null) {
                                Spacer(Modifier.weight(1f))
                            } else {
                                CategoryChip(
                                    label = opt.second,
                                    selected = selectedCategory == opt.first,
                                    onClick = { selectedCategory = opt.first },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
                SheetLabel("保护")
                SettingSwitchRow(
                    title = "标为敏感应用",
                    subtitle = "检测到此应用时不截图、不读屏幕内容、不上传",
                    checked = marked,
                    onCheckedChange = switch@{ on ->
                        // 锁机期间禁止改「检测相关」配置（与设置页同一条规则）
                        if (com.focusguard.app.data.LockState(context).isLocked) {
                            android.widget.Toast.makeText(
                                context,
                                "锁机期间不能修改检测与隐私配置，锁机结束后再改",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            return@switch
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
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = allowMinutes,
                        onValueChange = { allowMinutes = it; errorMsg = null },
                        label = { Text("允许（分钟）", fontSize = 12.sp) },
                        placeholder = { Text("不限", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), labelText = "允许（分钟）", placeholderText = "不限"
)
                    OutlinedTextField(
                        value = maxMinutes,
                        onValueChange = { maxMinutes = it; errorMsg = null },
                        label = { Text("最多（分钟）", fontSize = 12.sp) },
                        placeholder = { Text("不限", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), labelText = "最多（分钟）", placeholderText = "不限"
)
                }
                Text(
                    text = "留空 不限；最多使用时间需 ≥ 允许使用时间",
                    fontSize = 11.sp,
                    color = AppTheme.colors.onBackground.copy(alpha = 0.4f)
                )
                errorMsg?.let {
                    Text(it, color = AppTheme.colors.error, fontSize = 12.sp)
                }

                HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
                SheetLabel("豁免（可选）")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(AppTheme.colors.surfaceVariant.copy(alpha = 0.35f))
                        .padding(horizontal = 14.dp, vertical = 2.dp)
                ) {
                    SettingSwitchRow(
                        title = "悬浮窗豁免",
                        subtitle = "锁机时允许它弹出悬浮窗",
                        checked = overlayExempt,
                        onCheckedChange = { overlayExempt = it }
                    )
                    HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
                    SettingSwitchRow(
                        title = "冻结豁免",
                        subtitle = "锁机与 AI 执法都不会冻结它",
                        checked = freezeExempt,
                        onCheckedChange = { freezeExempt = it }
                    )
                }
            }

            // ── 固定底部操作栏 ───────────────────────
            HorizontalDivider(color = AppTheme.colors.onBackground.copy(alpha = 0.08f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("取消") }
                Button(
                    onClick = { onSaveClick() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    enabled = isDirty,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isDirty) AppTheme.colors.primary else AppTheme.colors.surfaceVariant,
                        disabledContainerColor = AppTheme.colors.surfaceVariant,
                        disabledContentColor = AppTheme.colors.onBackground.copy(alpha = 0.4f)
                    )
                ) { Text("保存") }
            }
        }

        // ── 修改规则答题验证对话框 ──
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

/** 小节标题（统一样式）。 */
@Composable
private fun SheetLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = AppTheme.colors.onBackground.copy(alpha = 0.7f)
    )
}

/** 等宽类型芯片：单行、不折行。 */
@Composable
private fun CategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    val bg = if (selected) AppTheme.colors.primary else Color.Transparent
    val fg = if (selected) AppTheme.colors.onPrimary else AppTheme.colors.onBackground
    val line = if (selected) AppTheme.colors.primary else AppTheme.colors.outline.copy(alpha = 0.45f)
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, line, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 标题 + 说明 + 开关 的一行。 */
@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = AppTheme.colors.onBackground)
            Text(
                subtitle,
                fontSize = 11.sp,
                color = AppTheme.colors.onBackground.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
