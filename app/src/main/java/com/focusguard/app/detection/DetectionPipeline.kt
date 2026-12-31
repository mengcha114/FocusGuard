package com.focusguard.app.detection

import android.content.Context
import android.media.projection.MediaProjection
import android.util.Log
import com.focusguard.app.ai.AiClient
import com.focusguard.app.capture.ScreenCapturer
import com.focusguard.app.data.Settings
import com.focusguard.app.token.DecisionCache
import com.focusguard.app.token.ImageHasher
import com.focusguard.app.token.TokenBudget

/**
 * 检测来源。用于日志展示、统计节约效果，也方便排查误判。
 */
enum class DetectionSource {
    WHITELIST,      // 用户白名单，零 token
    APP_CATEGORY,   // 应用分类直接判定，零 token
    SCREEN_TEXT,    // 屏幕文字规则判定，零 token
    SCREEN_UNCHANGED, // 画面与上次几乎相同，复用上次结论，零 token
    CACHE_HIT,      // 感知哈希命中历史判定，零 token
    BLANK_SCREEN,   // 息屏/纯色屏，无识别价值，零 token
    BUDGET_EXCEEDED, // 今日配额用尽，退化为本地判定
    AI_VISION,      // 视觉大模型判定，消耗 token
    PRIVACY_SKIP,   // 敏感应用隐私保护：不截屏、不读取、不上传
    ERROR
}

data class DetectionOutcome(
    val classification: String,   // STUDY_WORK / ENTERTAINMENT / NEUTRAL
    val confidence: Float,
    val reason: String,
    val source: DetectionSource,
    val packageName: String = "",
    val appLabel: String = ""
) {
    /** 本次判定是否真的花了 token。 */
    val consumedToken: Boolean get() = source == DetectionSource.AI_VISION
}

/**
 * 多级检测流水线，目标是让视觉大模型的调用次数降到最低。
 *
 * 判定顺序（越靠前越省钱，命中即返回）：
 *
 *  L0 隐私保护      前台是敏感应用（银行/支付/密码管理等）→
 *                   不截屏、不读文字、不上传，只记一条隐私日志
 *  L1 白名单        用户显式声明的应用 → 直接放行
 *  L2 应用分类      纯游戏 / 纯学习 / 系统应用 → 直接定论
 *  L3 屏幕文字      无障碍读文字，关键词打分 → 有明显倾向就定论
 *  L4 画面去重      与上一帧感知哈希几乎相同 → 复用上次结论
 *  L5 空白画面      息屏、纯色屏 → 判为中性
 *  L6 判定缓存      历史上见过高度相似的画面 → 复用历史结论
 *  L7 预算闸门      今日 token 配额耗尽 → 退化为本地保守判定
 *  L8 视觉大模型    以上都无法定论时才真正调用
 *
 * 关键设计取舍：视频平台不因"是视频应用"就判娱乐。
 * B 站上的编程教程必须能被识别为学习，宁可多花一次 token，
 * 也不能误杀正常的学习行为。
 */
class DetectionPipeline(
    private val context: Context,
    private val settings: Settings,
    private val aiClient: AiClient,
    private val screenCapturer: ScreenCapturer,
    private val tokenBudget: TokenBudget,
    private val decisionCache: DecisionCache,
    private val categoryStore: AppCategoryStore
) {

    companion object {
        private const val TAG = "DetectionPipeline"
        /** 相邻两帧判定为"未变化"的汉明距离阈值。 */
        private const val UNCHANGED_THRESHOLD = 4
    }

    private var lastHash: Long? = null
    private var lastPackage: String? = null
    private var lastClassification: String? = null
    private var lastConfidence: Float = 0f
    private var lastReason: String = ""

    /**
     * 各级开关。用户在设置里关掉 Token 节约系统后，
     * L3 文字预过滤、L4 画面去重、L6 判定缓存全部跳过，
     * 每轮检测都直接调用视觉大模型。
     *
     * L0 隐私保护、L1 白名单、L2 应用分类、L5 空白画面保持始终生效：
     * 这些是零成本的常识判断（隐私边界、用户显式声明、纯游戏应用、息屏），
     * 没有任何理由花钱去问模型"现在是不是息屏"。
     */
    private val dedupOn: Boolean get() = settings.screenHashDedupEnabled
    private val textPrefilterOn: Boolean get() = settings.screenTextPrefilterEnabled
    private val cacheOn: Boolean get() = settings.decisionCacheEnabled

    suspend fun detect(projection: MediaProjection?): DetectionOutcome {
        val startedAt = System.currentTimeMillis()
        // 前台识别统一走 ForegroundAppDetector（ACTIVITY_RESUMED 事件流，秒级），
        // 不再优先用聚合 UsageStats —— 后者在部分 ROM 上有分钟级延迟，
        // 会让「刚切过去的应用」这一轮仍被判成上一个应用。
        val realtimePkg = com.focusguard.app.service.ForegroundAppDetector.current(context).orEmpty()
        // 兜底来源只在实时事件流拿不到时才查：这一句原来是**每轮都查**，
        // 而它是一次 UsageStatsManager 查询 + 一次包管理器读取，
        // 属于"识别慢"里白白花掉的一段（而且旧语义还是错的，见 classifyForegroundApp）。
        val fallbackInfo = if (realtimePkg.isBlank()) {
            AppClassifier.classifyForegroundApp(context, categoryStore)
        } else null
        val usagePkg = realtimePkg.ifBlank { fallbackInfo?.packageName.orEmpty() }
        // 第二来源：无障碍报告的活动窗口。前两个来源都拿不到（刚切换应用、
        // 权限被撤、数据过期）时用它补齐，仍取不到就由 L0 直接跳过本轮。
        val windowPkg = runCatching {
            com.focusguard.app.access.GuardAccessibilityService.instance?.currentWindowPackage()
        }.getOrNull().orEmpty()
        val pkg = usagePkg.ifBlank { windowPkg }
        val appInfo = AppClassifier.classifyPackage(context, pkg, categoryStore) ?: fallbackInfo
        val label = appInfo?.label.ifNullOrBlank { pkg }

        // ── L0 隐私保护（优先于一切判定，含白名单）─────────────────
        // 银行/支付/密码管理等敏感应用的内容绝不能离开设备。即使该应用
        // 被加进白名单，也只是"不判违规"，用户未必愿意把截图发出去——
        // 隐私优先级高于检测功能：本轮不截屏、不读屏幕文字、不上传。
        if (settings.privacyProtectEnabled) {
            val candidates = listOf(usagePkg, windowPkg).filter { it.isNotBlank() }.distinct()
            if (candidates.isEmpty()) {
                // 两个来源都认不出前台应用：宁可少检测一次，也不冒险上传
                com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "无法识别前台应用")
                return DetectionOutcome(
                    "NEUTRAL", 1f,
                    "隐私保护：无法识别前台应用，本轮已跳过截屏与内容读取",
                    DetectionSource.PRIVACY_SKIP, pkg, label
                )
            }
            // AI 曾经标记过的疑似敏感应用：直接本地跳过，不再截图
            val learned = if (settings.aiPrivacyLearning) {
                candidates.firstOrNull {
                    com.focusguard.app.privacy.SensitiveLearning.isMarked(context, it)
                }
            } else null
            if (learned != null) {
                com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "AI 标记的敏感应用：$learned")
                return DetectionOutcome(
                    "NEUTRAL", 1f,
                    "隐私保护：$label 已被标记为敏感应用，本轮直接跳过（未截图）",
                    DetectionSource.PRIVACY_SKIP, learned, label
                )
            }
            val hit = candidates.firstOrNull { candidate ->
                com.focusguard.app.privacy.PrivacyGuard.isSensitive(
                    candidate,
                    if (candidate == usagePkg) label else "",
                    settings.sensitiveApps,
                    useBuiltin = settings.builtinPrivacyHints
                )
            }
            if (hit != null) {
                com.focusguard.app.privacy.PrivacyStats.recordSkip(
                    context, "敏感应用：${if (hit == usagePkg) label else hit}"
                )
                return DetectionOutcome(
                    "NEUTRAL", 1f,
                    "隐私保护：${if (hit == usagePkg) label else hit} 属于敏感应用，本轮已跳过截屏与内容读取",
                    DetectionSource.PRIVACY_SKIP, hit, label
                )
            }
        }

        // ── L1 白名单 ─────────────────────────────────
        if (isWhitelisted(label, pkg)) {
            return saved(
                DetectionOutcome(
                    "STUDY_WORK", 1f, "白名单放行：$label",
                    DetectionSource.WHITELIST, pkg, label
                )
            )
        }

        // ── L2 应用分类 ───────────────────────────────
        if (appInfo != null) {
            val verdict = AppClassifier.classifyByAppInfo(appInfo)
            if (verdict != "NEEDS_AI") {
                val reason = when (verdict) {
                    "ENTERTAINMENT" -> "$label 属于游戏/娱乐类应用"
                    "STUDY_WORK" -> "$label 属于学习/办公类应用"
                    else -> "$label 属于系统或中性界面"
                }
                return saved(
                    DetectionOutcome(verdict, 0.95f, reason, DetectionSource.APP_CATEGORY, pkg, label)
                )
            }
        }

        // ── L3 屏幕文字 ──────────────────────────────
        // 读取时机与「省 token 的文字预过滤」解耦：
        // - textPrefilterOn：命中关键词就直接判定（省一次 AI 调用，省 token 用）
        // - contentPrivacyCheck / textOnlyUpload：需要文字做隐私兜底或纯文字判定
        // 读取文字本身是本地无障碍操作，没有任何网络开销。
        var screenText: String? = null
        val needText = textPrefilterOn ||
            settings.contentPrivacyCheck ||
            settings.textOnlyUpload
        if (needText) {
            ScreenTextReader.readScreenInfo()?.let { info ->
                val text = info.text
                screenText = text.takeIf { it.isNotBlank() }
                // 内容级隐私兜底之一：页面里有**密码输入框**（isPassword=true）。
                // 这是「用户正在输入密码」的强信号，且不依赖页面是否有文字——
                // 因此纯图形的网页小游戏不会被误判（它们没有密码框）。
                if (settings.contentPrivacyCheck && info.hasPasswordField) {
                    com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "检测到密码输入框")
                    return DetectionOutcome(
                        "NEUTRAL", 1f,
                        "隐私保护：页面正在输入密码，本轮已跳过上传",
                        DetectionSource.PRIVACY_SKIP, pkg, label
                    )
                }
                // 内容级隐私兜底之二：屏幕文字里出现身份证/银行卡/验证码这类内容时，
                // 无论前台是哪个应用（浏览器里的网银、政务 H5、聊天里的证件照），
                // 本轮都不上传。仅本地正则判断，不联网。
                if (settings.contentPrivacyCheck) {
                    com.focusguard.app.privacy.ContentPrivacy.inspect(text)?.let { hit ->
                        com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "内容兜底：$hit")
                        return DetectionOutcome(
                            "NEUTRAL", 1f,
                            "隐私保护：屏幕内容$hit，本轮已跳过上传",
                            DetectionSource.PRIVACY_SKIP, pkg, label
                        )
                    }
                }
                // 完整词表（内置默认 + 用户编辑，设置页可查看/修改）
                val settings = com.focusguard.app.data.Settings(context)
                val textVerdict = AppClassifier.classifyByScreenText(
                    text,
                    settings.studyKeywordList(),
                    settings.entertainmentKeywordList()
                )
                if (textPrefilterOn &&
                    (textVerdict == "STUDY_WORK" || textVerdict == "ENTERTAINMENT")
                ) {
                    val reason = if (textVerdict == "STUDY_WORK") {
                        "屏幕文字含学习/工作特征（$label）"
                    } else {
                        "屏幕文字含娱乐特征（$label）"
                    }
                    return saved(
                        DetectionOutcome(textVerdict, 0.65f, reason, DetectionSource.SCREEN_TEXT, pkg, label)
                    )
                }
            }
        }

        // ── 纯文字模式（隐私选项）：不截图、不上传画面，只用屏幕文字判定 ──
        if (settings.textOnlyUpload) {
            val text = screenText
            if (text.isNullOrBlank()) {
                return DetectionOutcome(
                    "NEUTRAL", 0f,
                    "仅上传文字模式：本次拿不到屏幕文字，已跳过",
                    DetectionSource.PRIVACY_SKIP, pkg, label
                )
            }
            val currentKey = settings.apiKey
            if (currentKey.isBlank()) {
                return DetectionOutcome(
                    "NEUTRAL", 0f, "未配置 API 密钥，请在设置中填写并保存",
                    DetectionSource.ERROR, pkg, label
                )
            }
            if (!tokenBudget.canCallAi()) {
                return DetectionOutcome(
                    "NEUTRAL", 0.3f,
                    "今日 AI 配额已用尽（${tokenBudget.dailyCallLimit} 次），仅做本地判定",
                    DetectionSource.BUDGET_EXCEEDED, pkg, label
                )
            }
            val textResult = aiClient.analyzeText(
                screenText = text,
                baseUrl = settings.apiBaseUrl,
                apiKey = currentKey,
                modelName = settings.modelName,
                whitelist = settings.whitelist,
                customPrompt = settings.aiCustomPrompt,
                apiFormat = settings.apiFormat
            )
            tokenBudget.recordCall()
            com.focusguard.app.privacy.PrivacyStats.recordUpload(context)
            val rawReason = textResult.reason.ifBlank { "AI 文字识别" }
            val reason = if (settings.redactLogs) {
                com.focusguard.app.privacy.Redactor.redact(rawReason)
            } else rawReason
            Log.d(TAG, "文字判定 ${textResult.classification} ${textResult.confidence}")
            return DetectionOutcome(
                textResult.classification, textResult.confidence, reason,
                DetectionSource.AI_VISION, pkg, label
            )
        }

        // ── 浏览器隐私优先：读不到文字就不上传 ──
        // 浏览器（网页版网银 / 支付 / 政务）无法靠包名识别内容，如果连屏幕文字都拿不到，
        // 截图里可能有卡号密码——宁可这一轮不检测，也不把它发给 AI。
        if (settings.browserPrivacyFirst &&
            com.focusguard.app.privacy.PrivacyGuard.isBrowserApp(context, pkg) &&
            screenText.isNullOrBlank()
        ) {
            com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "浏览器内未取到文字")
            return DetectionOutcome(
                "NEUTRAL", 0f,
                "隐私保护：浏览器内未取到屏幕文字，本轮已跳过上传",
                DetectionSource.PRIVACY_SKIP, pkg, label
            )
        }

        // 以下步骤需要画面。
        // 有投影就用投影；没有投影（现在默认走无障碍截图，避免常驻录屏让
        // 系统把通知正文隐藏）就先试无障碍截图，都拿不到才跳过本轮。
        val captureStartedAt = System.currentTimeMillis()
        val capture: com.focusguard.app.capture.CaptureResult? =
            if (projection != null) {
                screenCapturer.capture(projection)
            } else if (settings.screenshotDetection) {
                com.focusguard.app.capture.AccessibilityCapturer.capture()
            } else {
                null
            }
        val captureMs = System.currentTimeMillis() - captureStartedAt
        if (capture == null) {
            // 截屏失败兜底（B站/游戏开启 FLAG_SECURE 时系统禁止任何截屏）：
            // 1) 本地屏幕文字（零上传）能定论就用；
            // 2) 视频/短视频类且正在播放音视频 → 按娱乐处理（半票，连续命中才处置）；
            // 3) 其余记错误，原因带模式与错误码，方便排查。
            val a11yMissing = projection == null && settings.screenshotDetection &&
                com.focusguard.app.access.GuardAccessibilityService.instance == null
            val errCode = runCatching {
                if (projection != null) -2
                else com.focusguard.app.capture.AccessibilityCapturer.lastCaptureError()
            }.getOrDefault(0)
            val modeText = if (projection != null) "录屏" else "无障碍截图"

            // 兜底 1：屏幕文字（本地、零上传）
            val fresh = runCatching { ScreenTextReader.readScreenInfo() }.getOrNull()
            if (fresh?.hasPasswordField == true) {
                return DetectionOutcome(
                    "NEUTRAL", 1f,
                    "隐私保护：页面正在输入密码，本轮已跳过（截屏失败）",
                    DetectionSource.PRIVACY_SKIP, pkg, label
                )
            }
            val fallbackText = fresh?.text?.takeIf { it.isNotBlank() } ?: screenText
            if (settings.contentPrivacyCheck) {
                fallbackText?.let { com.focusguard.app.privacy.ContentPrivacy.inspect(it) }?.let { hit ->
                    return DetectionOutcome(
                        "NEUTRAL", 1f,
                        "隐私保护：屏幕内容$hit，本轮已跳过（截屏失败）",
                        DetectionSource.PRIVACY_SKIP, pkg, label
                    )
                }
            }
            if (!fallbackText.isNullOrBlank()) {
                val textVerdict = AppClassifier.classifyByScreenText(
                    fallbackText, settings.studyKeywordList(), settings.entertainmentKeywordList()
                )
                if (textVerdict == "STUDY_WORK" || textVerdict == "ENTERTAINMENT") {
                    return saved(
                        DetectionOutcome(
                            textVerdict, 0.65f,
                            "截屏失败，改用屏幕文字判定：${if (textVerdict == "STUDY_WORK") "学习/工作" else "娱乐"}（$label）",
                            DetectionSource.SCREEN_TEXT, pkg, label
                        )
                    )
                }
            }

            // 兜底 2：正在播放音视频的短视频类应用（无法截屏时也能识别）。
            // 刻意不把长视频类（如 B 站）按声音直接判娱乐：B 站上有大量教程，
            // 必须坚持「视频平台不因是视频就判娱乐」，宁可这轮不判。
            val audioActive = runCatching {
                (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager)
                    .isMusicActive
            }.getOrDefault(false)
            if (audioActive && appInfo?.category == AppCategory.SHORT_VIDEO) {
                return saved(
                    DetectionOutcome(
                        "ENTERTAINMENT", 0.65f,
                        "无法截屏（$label 可能开启了防截屏），但正在播放音视频，按娱乐处理",
                        DetectionSource.SCREEN_TEXT, pkg, label
                    )
                )
            }
            // 识别不了的游戏常会设 FLAG_SECURE（禁止截屏）且界面没有可读文字，
            // 但通常有声音：这种「截屏失败 + 无文字 + 正在出声」的未知应用按疑似娱乐处理（半票）。
            // 只在截屏失败分支里生效，不会误伤能正常截屏的应用。
            if (audioActive && appInfo?.category == AppCategory.UNKNOWN && fallbackText.isNullOrBlank()) {
                return saved(
                    DetectionOutcome(
                        "ENTERTAINMENT", 0.6f,
                        "无法截屏（$label 禁止截屏且无文字），但有音频播放，按疑似游戏/媒体处理",
                        DetectionSource.SCREEN_TEXT, pkg, label
                    )
                )
            }

            val detail = if (settings.logHideCostDetail) "" else
                "（$modeText，${if (a11yMissing) "无障碍服务未连接" else "错误码 $errCode"}，${captureMs}ms）"
            val hint = when {
                a11yMissing -> "；请重新开启无障碍服务"
                errCode != 0 -> "；若该应用禁止截屏，请用应用管控手动限制"
                else -> ""
            }
            return DetectionOutcome(
                "NEUTRAL", 0f,
                "截屏失败：$label$detail$hint",
                DetectionSource.ERROR, pkg, label
            )
        }

        try {
            val hash = ImageHasher.dHash(capture.bitmap)

            // ── L4 画面去重（可关闭）─────────────────
            val prevHash = lastHash
            if (dedupOn &&
                prevHash != null &&
                lastPackage == pkg &&
                lastClassification != null &&
                ImageHasher.isSimilar(prevHash, hash, UNCHANGED_THRESHOLD)
            ) {
                Log.d(TAG, "画面未变化，复用上次结论")
                return saved(
                    DetectionOutcome(
                        lastClassification!!, lastConfidence,
                        "画面未变化，沿用上次判定（$lastReason）",
                        DetectionSource.SCREEN_UNCHANGED, pkg, label
                    )
                )
            }

            // ── L5 空白画面 ───────────────────────────
            if (ImageHasher.isNearlyBlank(capture.bitmap)) {
                remember(hash, pkg, "NEUTRAL", 0.9f, "息屏或纯色画面")
                return saved(
                    DetectionOutcome(
                        "NEUTRAL", 0.9f, "息屏或纯色画面，无需识别",
                        DetectionSource.BLANK_SCREEN, pkg, label
                    )
                )
            }

            // ── L6 判定缓存（可关闭）─────────────────
            if (cacheOn) {
                decisionCache.lookup(pkg, hash)?.let { cached ->
                    remember(hash, pkg, cached.classification, cached.confidence, cached.reason)
                    return saved(
                        DetectionOutcome(
                            cached.classification, cached.confidence,
                            "命中历史判定：${cached.reason}",
                            DetectionSource.CACHE_HIT, pkg, label
                        )
                    )
                }
            }

            // ── L7 预算闸门 ───────────────────────────
            // 每次都从 SharedPreferences 重新读取，而不是构造时缓存，
            // 否则用户在设置里改完密钥后仍会看到"未配置"
            val currentApiKey = settings.apiKey
            if (currentApiKey.isBlank()) {
                return DetectionOutcome(
                    "NEUTRAL", 0f, "未配置 API 密钥，请在设置中填写并保存",
                    DetectionSource.ERROR, pkg, label
                )
            }
            if (!tokenBudget.canCallAi()) {
                Log.w(TAG, "今日 AI 配额已用尽，退化为本地判定")
                return DetectionOutcome(
                    "NEUTRAL", 0.3f,
                    "今日 AI 配额已用尽（${tokenBudget.dailyCallLimit} 次），仅做本地判定",
                    DetectionSource.BUDGET_EXCEEDED, pkg, label
                )
            }

            // ── L8 视觉大模型 ─────────────────────────
            // 把备忘录未完成事项注入提示词：检测到娱乐时，
            // 让模型在提醒语里引用待办（如"你还有 xxx 没做呢"）
            val memoText = runCatching {
                com.focusguard.app.data.MemoStore(context).promptSummary()
            }.getOrDefault("")
            val effectivePrompt = buildString {
                append(settings.aiCustomPrompt)
                // 上下文：当前应用名与类别（提高判准，几乎不增加请求次数）
                val appName = label.ifBlank { pkg }
                val cat = appInfo?.category?.name ?: "UNKNOWN"
                append("\n\n当前前台应用：$appName（类别：$cat）。")
                if (!screenText.isNullOrBlank()) {
                    append("屏幕文字摘要：")
                    append(screenText.take(200))
                }
                if (memoText.isNotBlank()) {
                    append("\n\n用户的待办事项（检测到娱乐时，在提醒语里引用还没做完的事，鼓励用户去做）：\n")
                    append(memoText)
                }
            }

            val aiStartedAt = System.currentTimeMillis()
            val aiResult = aiClient.analyzeScreen(
                imageBytes = capture.jpegBytes,
                baseUrl = settings.apiBaseUrl,
                apiKey = currentApiKey,
                modelName = settings.modelName,
                whitelist = settings.whitelist,
                customPrompt = effectivePrompt,
                apiFormat = settings.apiFormat,
                // 告诉模型本次会真正执行什么，避免选了「仅锁该软件」却写成「锁机」
                enforcementHint = settings.enforcementHint()
            )
            val aiMs = System.currentTimeMillis() - aiStartedAt
            tokenBudget.recordCall()

            com.focusguard.app.privacy.PrivacyStats.recordUpload(context)

            // 模型判定这是隐私画面：不执法、不当成娱乐，记入疑似敏感名单，
            // 之后同一应用直接本地跳过截图（不再上传）
            if (aiResult.sensitive) {
                // 游戏/视频/短视频/社交类不写入长期名单：这些正是本应用要管控的对象，
                // 一次「看着像隐私」的判定不能让它永久免检（AI 也会误判）。
                // 本轮仍然按隐私处理（不执法、不留证），只是不记住该应用。
                // 拿不到分类也**不学**：宁少学一次，也不让未知分类把游戏/娱乐
                // 应用永久写进免检名单（appInfo 为 null 时旧写法恒真，等于放行）
                val category = appInfo?.category
                val learnable = category != null &&
                    category != AppCategory.GAME &&
                    category != AppCategory.VIDEO &&
                    category != AppCategory.SHORT_VIDEO &&
                    category != AppCategory.SOCIAL
                if (settings.aiPrivacyLearning && learnable) {
                    com.focusguard.app.privacy.SensitiveLearning.mark(context, pkg)
                    com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "AI 判定隐私敏感：$label")
                    Log.d(TAG, "AI 判定 $pkg 为隐私敏感，已加入本地跳过名单")
                    return DetectionOutcome(
                        "NEUTRAL", 1f,
                        "隐私保护：AI 判定为隐私敏感画面，已跳过并记住该应用",
                        DetectionSource.PRIVACY_SKIP, pkg, label
                    )
                }
                com.focusguard.app.privacy.PrivacyStats.recordSkip(context, "AI 判定隐私敏感（单轮）：$label")
                Log.d(TAG, "AI 判定 $pkg 为隐私敏感，属娱乐/社交类，只跳过本轮不记入名单")
                return DetectionOutcome(
                    "NEUTRAL", 1f,
                    "隐私保护：本轮画面疑似隐私内容，未执法、未截图留存（不长期跳过该应用）",
                    DetectionSource.PRIVACY_SKIP, pkg, label
                )
            }

            val rawReason = aiResult.reason.ifBlank { "AI 视觉识别" }
            val reason = if (settings.redactLogs) {
                com.focusguard.app.privacy.Redactor.redact(rawReason)
            } else rawReason
            // 只有缓存开启时才写入缓存，关闭时用户期望每次都新鲜判定
            if (cacheOn) {
                decisionCache.put(pkg, hash, aiResult.classification, aiResult.confidence, reason)
            }
            // AI 判定稳定时回写到应用级学习缓存（GAME/STUDY 才做，避免内容随时变的应用误学）
            AppClassifier.learnFromAiResult(pkg, aiResult.classification, aiResult.confidence, categoryStore)
            remember(hash, pkg, aiResult.classification, aiResult.confidence, reason)

            val totalMs = System.currentTimeMillis() - startedAt
            Log.d(
                TAG,
                "AI 判定 ${aiResult.classification} ${aiResult.confidence}，" +
                    "耗时 ${totalMs}ms（取图 ${captureMs}ms / AI ${aiMs}ms），" +
                    "今日已用 ${tokenBudget.callsToday} 次"
            )
            // 用户反复反馈「识别太慢」：把耗时直接写进检测日志，手机上一眼能看出
            // 慢在哪一段（取图慢 = 机型/无障碍限流；AI 慢 = 网络或模型）。
            // 用户开了「隐藏耗时明细」时直接不写进原因：
            // 日志页虽然会过滤，但同一条原因还会被执法弹窗/通知原样展示，
            // 只在展示层过滤会漏掉那些弹窗，所以从源头就不追加。
            val costText = if (settings.logHideCostDetail) "" else
                "〔耗时 ${String.format(java.util.Locale.US, "%.1f", totalMs / 1000.0)} 秒" +
                    "：取图 ${captureMs}ms · AI ${aiMs}ms〕"

            return DetectionOutcome(
                aiResult.classification, aiResult.confidence, "$reason$costText",
                DetectionSource.AI_VISION, pkg, label
            )
        } finally {
            capture.recycle()
        }
    }

    /** 记录一次成功避免的调用，并返回原结果，方便链式书写。 */
    private fun saved(outcome: DetectionOutcome): DetectionOutcome {
        tokenBudget.recordSavedCall()
        return outcome
    }

    private fun remember(
        hash: Long,
        pkg: String,
        classification: String,
        confidence: Float,
        reason: String
    ) {
        lastHash = hash
        lastPackage = pkg
        lastClassification = classification
        lastConfidence = confidence
        lastReason = reason
    }

    /** 用户手动停止或屏幕熄灭后清掉上一帧状态，避免跨会话误复用。 */
    fun resetFrameState() {
        lastHash = null
        lastPackage = null
        lastClassification = null
        lastConfidence = 0f
        lastReason = ""
    }

    private fun isWhitelisted(label: String, packageName: String): Boolean {
        val raw = settings.whitelist
        if (raw.isBlank()) return false
        return raw.split(',', '，', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { entry ->
                label.contains(entry, ignoreCase = true) ||
                    packageName.contains(entry, ignoreCase = true)
            }
    }
}

private inline fun String?.ifNullOrBlank(fallback: () -> String): String =
    if (this.isNullOrBlank()) fallback() else this
