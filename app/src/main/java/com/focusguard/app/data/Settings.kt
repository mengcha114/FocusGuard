package com.focusguard.app.data

import android.content.Context
import android.content.SharedPreferences

class Settings(context: Context) {
    
    companion object {
        private const val PREFS_NAME = "focus_guard_settings"
        
        // API settings
        private const val KEY_API_BASE_URL = "api_base_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL_NAME = "model_name"
        private const val KEY_AI_CUSTOM_PROMPT = "ai_custom_prompt"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_CUSTOM_ACCENT = "custom_accent"
        // 界面组件库（focus / mochi / miuix）及各库独立的主题设置
        private const val KEY_UI_KIT = "ui_kit"
        private const val KEY_MOCHI_APPEARANCE = "mochi_appearance"
        private const val KEY_MOCHI_LOOK = "mochi_look"
        private const val KEY_MOCHI_SEED = "mochi_seed"
        private const val KEY_MOCHI_GLASS = "mochi_glass"
        private const val KEY_MOCHI_LIST = "mochi_list"
        private const val KEY_MOCHI_CONTROLS = "mochi_controls"
        private const val KEY_MOCHI_PURE_BLACK = "mochi_pure_black"
        private const val KEY_MIUIX_APPEARANCE = "miuix_appearance"
        private const val KEY_MIUIX_MONET = "miuix_monet"
        private const val KEY_MIUIX_SEED = "miuix_seed"
        private const val KEY_MIUIX_PALETTE = "miuix_palette"
        private const val KEY_MIUIX_SPEC = "miuix_spec"
        private const val KEY_MOCHI_FONT_SCALE = "mochi_font_scale"
        private const val KEY_MIUIX_FONT_SCALE = "miuix_font_scale"
        private const val KEY_API_FORMAT = "api_format"
        
        // Detection settings
        private const val KEY_INTERVAL_MINUTES = "interval_minutes"
        private const val KEY_CONFIDENCE_THRESHOLD = "confidence_threshold"
        private const val KEY_CONSECUTIVE_VIOLATIONS = "consecutive_violations"
        private const val KEY_WHITELIST = "whitelist"
        private const val KEY_LOCK_MINUTES_ON_VIOLATION = "lock_minutes_on_violation"
        private const val KEY_UNLOCK_QUESTION_COUNT = "unlock_question_count"

        // AI 执法锁机默认参数
        private const val KEY_AI_LOCK_STRENGTH = "ai_lock_strength"
        private const val KEY_AI_ALERT_ENABLED = "ai_alert_enabled"
        private const val KEY_AI_ALERT_DELAY_SECONDS = "ai_alert_delay_seconds"

        // 仅锁该软件（APP_BLOCK）时长
        private const val KEY_APP_BLOCK_MINUTES = "app_block_minutes"

        // 设置防篡改：二次修改需答题验证
        private const val KEY_SETTINGS_EDIT_COUNT = "settings_edit_count"

        // 自定义锁机箴言（每行一条）
        private const val KEY_CUSTOM_MOTTOS = "custom_mottos"

        // 自定义 API 配置（预设切换时保留用户填写的地址与模型）
        private const val KEY_CUSTOM_API_BASE_URL = "custom_api_base_url"
        private const val KEY_CUSTOM_API_MODEL = "custom_api_model"

        // API 锁定：测试连接成功后锁定当前接口，改 API 需答题
        private const val KEY_API_LOCKED = "api_locked"
        private const val KEY_API_LOCK_FINGERPRINT = "api_lock_fingerprint"
        private const val KEY_API_LOCKED_AT = "api_locked_at"

        /**
         * 计算 API 配置指纹（纯函数，便于单测）。
         *
         * 参与字段：地址（去首尾空白与末尾斜杠）、模型、协议、密钥。
         * 任一字段变化 → 指纹变化 → 锁定自动失效（避免锁着一个与实际配置
         * 不符的"假锁"，例如备份恢复到新设备后 Keystore 密钥丢失）。
         */
        fun fingerprintOf(
            baseUrl: String,
            modelName: String,
            apiFormat: String,
            apiKey: String
        ): String {
            val raw = "${baseUrl.trim().trimEnd('/')}|${modelName.trim()}|" +
                "${apiFormat.trim()}|$apiKey"
            return try {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(raw.toByteArray(Charsets.UTF_8))
                digest.joinToString("") {
                    (it.toInt() and 0xff).toString(16).padStart(2, '0')
                }
            } catch (e: Exception) {
                ""
            }
        }

        /**
         * 锁定判定（纯函数，便于单测）：锁定开关为真且「保存的指纹」
         * 与「当前配置指纹」一致，才算真正锁定。
         *
         * 不一致时按未锁定处理——配置已经变了（如备份恢复后密钥丢失、
         * 或被外部改写），继续显示"已锁定"就是假锁。
         */
        fun isApiLocked(
            lockedSwitch: Boolean,
            storedFingerprint: String,
            currentFingerprint: String
        ): Boolean = lockedSwitch &&
            storedFingerprint.isNotEmpty() &&
            storedFingerprint == currentFingerprint

        // 智能检测模式（风险驱动的秒级动态间隔）
        private const val KEY_SMART_SCHEDULE = "smart_schedule"

        // 首次启动流程（免责声明 + 权限设置完成标志）
        private const val KEY_FIRST_RUN_DONE = "first_run_done"

        // 屏幕文字特征关键词（完整词表，首次读取写入内置默认）
        private const val KEY_STUDY_KEYWORDS = "study_keywords"
        private const val KEY_ENTERTAINMENT_KEYWORDS = "entertainment_keywords"

        /** 内置默认学习/工作特征词（每行一个，用户可编辑）。 */
        val DEFAULT_STUDY_KEYWORDS = """
课程
教程
学习
编程
讲座
公开课
教学
培训
笔记
课件
作业
考试
复习
预习
论文
报告
研究
分析
document
code
IDE
terminal
editor
spreadsheet
word
excel
powerpoint
""".trimIndent()

        /** 内置默认娱乐特征词（每行一个，用户可编辑）。 */
        val DEFAULT_ENTERTAINMENT_KEYWORDS = """
搞笑
娱乐
综艺
八卦
段子
笑话
电影
电视剧
动漫
直播
打赏
刷
funny
entertainment
comedy
game
play
battle
rank
level
reward
gacha
""".trimIndent()

        // Token 节约系统开关
        private const val KEY_TOKEN_SAVING_ENABLED = "token_saving_enabled"
        // 一次性迁移标记：保证「省 Token 默认关闭」对老用户也生效一次
        private const val KEY_TOKEN_SAVING_RESET_DONE = "token_saving_reset_done"
        private const val KEY_OVERLAY_WHITELIST = "overlay_whitelist"
        private const val KEY_SCREEN_HASH_DEDUP = "screen_hash_dedup"
        private const val KEY_SCREEN_TEXT_PREFILTER = "screen_text_prefilter"
        private const val KEY_DECISION_CACHE_ENABLED = "decision_cache_enabled"
        private const val KEY_ADAPTIVE_INTERVAL = "adaptive_interval"
        private const val KEY_DAILY_CALL_LIMIT = "daily_call_limit"
        
        // Enforcement mode
        private const val KEY_ENFORCEMENT_MODE = "enforcement_mode"
        
        // Service state
        private const val KEY_SERVICE_RUNNING = "service_running"
        
        // Permission states
        private const val KEY_SCREEN_CAPTURE_GRANTED = "screen_capture_granted"
        private const val KEY_OVERLAY_GRANTED = "overlay_granted"
        private const val KEY_ACCESSIBILITY_GRANTED = "accessibility_granted"
        private const val KEY_ACCESSIBILITY_LOST_AT = "accessibility_lost_notified_at"

        // ── 隐私保护 ───────────────────────────────────────────
        // 敏感应用隐私保护（默认开启）：检测到银行/支付/密码管理等
        // 敏感应用时，本轮不截屏、不读屏幕文字、不上传任何内容。
        private const val KEY_PRIVACY_PROTECT = "privacy_protect"
        private const val KEY_CONTENT_PRIVACY = "content_privacy_check"
        private const val KEY_TEXT_ONLY_UPLOAD = "text_only_upload"
        private const val KEY_REDACT_LOGS = "redact_logs"
        private const val KEY_LOG_HIDE_COST = "log_hide_cost_detail"

        // 守护「用户意愿」标记：与 serviceRunning（真实运行态）分开存，
        // 系统回收录屏授权导致服务停止时，仍知道用户本意是要守护的。
        private const val KEY_GUARD_ENABLED = "guard_enabled"

        // 录屏授权自动恢复的节流：上次尝试时刻 / 窗口起点 / 窗口内次数
        private const val KEY_PROJECTION_RESTORE_AT = "projection_restore_at"
        private const val KEY_PROJECTION_RESTORE_WINDOW = "projection_restore_window"
        private const val KEY_PROJECTION_RESTORE_COUNT = "projection_restore_count"
        private const val KEY_BUILTIN_HINTS = "builtin_privacy_hints"
        private const val KEY_BROWSER_PRIVACY = "browser_privacy_first"
        private const val KEY_AI_PRIVACY = "ai_privacy_learning"
        // 用户自定义敏感应用列表（逗号/换行分隔，按包名或应用名片段匹配）。
        private const val KEY_SENSITIVE_APPS = "sensitive_apps"
    }
    
    enum class EnforcementMode(val value: Int) {
        /** 全局锁机：检测到娱乐后全屏锁机，答题/时间结束解锁。 */
        LOCK(0),

        /**
         * 仅锁该软件（替代旧"强制退出"）：检测到娱乐后，
         * 该应用被临时封锁 [appBlockMinutes] 分钟——打开即被全屏挡住，
         * 退出该应用去用别的则不受影响。时长结束后自动恢复。
         */
        APP_BLOCK(1),

        /** 仅提醒：弹横幅，不锁机。 */
        WARN(2);
        
        companion object {
            fun fromValue(value: Int): EnforcementMode {
                return entries.firstOrNull { it.value == value } ?: LOCK
            }
        }
    }
    
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // 「省 Token」默认关闭：早期版本默认开启，值写进 prefs 后老用户升级
        // 看上去仍像"默认开着"。这里一次性重置为关闭（只执行一次，
        // 之后用户在设置里的选择照常保留）。
        if (!prefs.getBoolean(KEY_TOKEN_SAVING_RESET_DONE, false)) {
            prefs.edit()
                .putBoolean(KEY_TOKEN_SAVING_ENABLED, false)
                .putBoolean(KEY_TOKEN_SAVING_RESET_DONE, true)
                .apply()
        }
    }
    
    // API settings
    var apiBaseUrl: String
        get() = prefs.getString(KEY_API_BASE_URL, "https://api.moonshot.cn/v1") ?: "https://api.moonshot.cn/v1"
        set(value) = prefs.edit().putString(KEY_API_BASE_URL, value).apply()

    /**
     * API 密钥（AES-256-GCM 加密存储，密文在独立 prefs 文件中）。
     *
     * - setter：直接加密落盘，明文不再写入 SharedPreferences；
     * - getter：发现旧版明文时做一次性加密迁移（加密成功后删除明文），
     *   之后只从保险库解密读取。解密失败（换机恢复/密文损坏）返回空串，
     *   表现为"未配置密钥"，用户重新输入即可。
     */
    var apiKey: String
        get() {
            // ── 旧版明文迁移 ────────────────────────────────
            // 历史版本把密钥明文存在本 prefs 的 api_key 键里。
            // 首次读取时加密到保险库并删除明文；迁移期间进程被杀也无害——
            // 明文仍在，下次读取会重新迁移。
            val legacy = prefs.getString(KEY_API_KEY, null)
            if (!legacy.isNullOrEmpty()) {
                if (com.focusguard.app.privacy.ApiKeyVault.encrypt(appContext, legacy)) {
                    prefs.edit().remove(KEY_API_KEY).apply()
                }
                return legacy
            }
            return com.focusguard.app.privacy.ApiKeyVault.decrypt(appContext)
        }
        set(value) {
            if (value.isBlank()) {
                com.focusguard.app.privacy.ApiKeyVault.clear(appContext)
            } else {
                com.focusguard.app.privacy.ApiKeyVault.encrypt(appContext, value)
            }
        }
    
    var modelName: String
        get() {
            val raw = prefs.getString(KEY_MODEL_NAME, "moonshot-v1-8k-vision-preview")
                ?: "moonshot-v1-8k-vision-preview"
            // 已下架 Gemini 模型的自动迁移（Google 停新用户后旧模型名返回 404）
            return when (raw) {
                "gemini-1.5-flash", "gemini-1.5-pro",
                "gemini-2.5-flash", "gemini-2.5-pro",
                "gemini-2.0-flash", "gemini-2.0-flash-lite" -> "gemini-3.1-flash-lite"
                else -> raw
            }
        }
        set(value) = prefs.edit().putString(KEY_MODEL_NAME, value).apply()

    /**
     * 自定义 AI 提示词（附加到系统提示词末尾）。
     *
     * 默认场景：检测到娱乐行为时仅给出分类结果。
     * 用户可自定义为角色扮演式提醒（如"检测到你在打游戏，用妈妈的口吻说两句"），
     * 让提醒更有情绪价值。
     */
    var aiCustomPrompt: String
        get() = prefs.getString(KEY_AI_CUSTOM_PROMPT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AI_CUSTOM_PROMPT, value).apply()

    /**
     * UI 主题，编码见 [com.focusguard.app.ui.theme.ThemeModes]
     * （旧值 0..3 兼容，新值 = 100 + 风格×10 + 外观）。
     */
    var themeMode: Int
        get() = prefs.getInt(KEY_THEME_MODE, 0)
        set(value) = prefs.edit().putInt(KEY_THEME_MODE, value.coerceIn(0, 199)).apply()

    /** 自定义强调色（ARGB），0 = 使用风格自带强调色。 */
    var customAccent: Int
        get() = prefs.getInt(KEY_CUSTOM_ACCENT, 0)
        set(value) = prefs.edit().putInt(KEY_CUSTOM_ACCENT, value).apply()

    // ── 界面组件库（独立保存各库主题设置，切库不互相覆盖）────────
    /** focus（原生，默认）/ mochi / miuix */
    var uiKit: String
        get() = prefs.getString(KEY_UI_KIT, "focus") ?: "focus"
        set(value) = prefs.edit().putString(KEY_UI_KIT, value).apply()

    /** 0=跟随系统，1=深色，2=浅色 */
    var mochiAppearance: Int
        get() = prefs.getInt(KEY_MOCHI_APPEARANCE, 0)
        set(value) = prefs.edit().putInt(KEY_MOCHI_APPEARANCE, value).apply()

    /** mochi / material / ios / nothing */
    var mochiLook: String
        get() = prefs.getString(KEY_MOCHI_LOOK, "mochi") ?: "mochi"
        set(value) = prefs.edit().putString(KEY_MOCHI_LOOK, value).apply()

    /** 0=跟随外观风格；其他为自定义种子色 ARGB */
    var mochiSeed: Int
        get() = prefs.getInt(KEY_MOCHI_SEED, 0)
        set(value) = prefs.edit().putInt(KEY_MOCHI_SEED, value).apply()

    /** follow / off / regular / thick / frosted */
    var mochiGlass: String
        get() = prefs.getString(KEY_MOCHI_GLASS, "follow") ?: "follow"
        set(value) = prefs.edit().putString(KEY_MOCHI_GLASS, value).apply()

    /** follow / grouped / separate */
    var mochiList: String
        get() = prefs.getString(KEY_MOCHI_LIST, "follow") ?: "follow"
        set(value) = prefs.edit().putString(KEY_MOCHI_LIST, value).apply()

    /** follow / mochi / material */
    var mochiControls: String
        get() = prefs.getString(KEY_MOCHI_CONTROLS, "follow") ?: "follow"
        set(value) = prefs.edit().putString(KEY_MOCHI_CONTROLS, value).apply()

    var mochiPureBlack: Boolean
        get() = prefs.getBoolean(KEY_MOCHI_PURE_BLACK, false)
        set(value) = prefs.edit().putBoolean(KEY_MOCHI_PURE_BLACK, value).apply()

    /** Mochi 主题独立字号，85..125（%）；不与原生外观字号共用。 */
    var mochiFontScale: Int
        get() = prefs.getInt(KEY_MOCHI_FONT_SCALE, 100).coerceIn(85, 125)
        set(value) = prefs.edit().putInt(KEY_MOCHI_FONT_SCALE, value.coerceIn(85, 125)).apply()

    /** 0=跟随系统，1=深色，2=浅色 */
    var miuixAppearance: Int
        get() = prefs.getInt(KEY_MIUIX_APPEARANCE, 0)
        set(value) = prefs.edit().putInt(KEY_MIUIX_APPEARANCE, value).apply()

    var miuixMonet: Boolean
        get() = prefs.getBoolean(KEY_MIUIX_MONET, false)
        set(value) = prefs.edit().putBoolean(KEY_MIUIX_MONET, value).apply()

    /** 0=跟随系统壁纸；其他为自定义种子色 ARGB */
    var miuixSeed: Int
        get() = prefs.getInt(KEY_MIUIX_SEED, 0)
        set(value) = prefs.edit().putInt(KEY_MIUIX_SEED, value).apply()

    var miuixPalette: String
        get() = prefs.getString(KEY_MIUIX_PALETTE, "TonalSpot") ?: "TonalSpot"
        set(value) = prefs.edit().putString(KEY_MIUIX_PALETTE, value).apply()

    var miuixSpec: String
        get() = prefs.getString(KEY_MIUIX_SPEC, "Spec2021") ?: "Spec2021"
        set(value) = prefs.edit().putString(KEY_MIUIX_SPEC, value).apply()

    /** Miuix 主题独立字号，85..125（%）；不与原生外观字号共用。 */
    var miuixFontScale: Int
        get() = prefs.getInt(KEY_MIUIX_FONT_SCALE, 100).coerceIn(85, 125)
        set(value) = prefs.edit().putInt(KEY_MIUIX_FONT_SCALE, value.coerceIn(85, 125)).apply()




    /**
     * API 协议格式：openai（默认，兼容 Kimi/GLM/Qwen/DeepSeek 等）、
     * anthropic（Claude）、gemini（Google）。
     */
    var apiFormat: String
        get() = prefs.getString(KEY_API_FORMAT, "openai") ?: "openai"
        set(value) = prefs.edit().putString(KEY_API_FORMAT, value).apply()

    // ── API 接口锁定 ───────────────────────────────────────────────
    // 「测试连接」成功后自动锁定当前 API 配置（地址/密钥/模型/协议）。
    // 锁定后设置页的四个输入框不可直接编辑，需答对一题才能解锁修改。
    // 指纹包含密钥，所以备份恢复到别的设备（Keystore 密钥丢失、密钥读不出）
    // 或外部改写了配置时，指纹不匹配 → 自动视为未锁定，避免锁着一个与
    // 实际配置不符的"假锁"。

    /** 当前 API 配置的指纹（地址|模型|协议|密钥 的 SHA-256）。 */
    fun apiFingerprint(): String =
        fingerprintOf(apiBaseUrl, modelName, apiFormat, apiKey)

    /** 是否已锁定 API（仅当锁定指纹与当前配置一致时才算锁定）。 */
    val apiLocked: Boolean
        get() = isApiLocked(
            lockedSwitch = prefs.getBoolean(KEY_API_LOCKED, false),
            storedFingerprint = prefs.getString(KEY_API_LOCK_FINGERPRINT, "").orEmpty(),
            currentFingerprint = apiFingerprint()
        )

    /** 锁定当前 API 配置（测试连接成功后调用）。 */
    fun lockApi() {
        prefs.edit()
            .putString(KEY_API_LOCK_FINGERPRINT, apiFingerprint())
            .putBoolean(KEY_API_LOCKED, true)
            .putLong(KEY_API_LOCKED_AT, System.currentTimeMillis())
            .apply()
    }

    /** 解除锁定（答题通过后调用；修改完成后需重新测试才会再次锁定）。 */
    fun unlockApi() {
        prefs.edit()
            .putBoolean(KEY_API_LOCKED, false)
            .remove(KEY_API_LOCK_FINGERPRINT)
            .apply()
    }

    /** 上次锁定时间（毫秒，0 = 从未锁定）。 */
    val apiLockedAt: Long
        get() = prefs.getLong(KEY_API_LOCKED_AT, 0L)
    
    // Detection settings
    var intervalMinutes: Int
        get() = prefs.getInt(KEY_INTERVAL_MINUTES, 3)
        set(value) = prefs.edit().putInt(KEY_INTERVAL_MINUTES, value).apply()
    
    var confidenceThreshold: Float
        get() = prefs.getFloat(KEY_CONFIDENCE_THRESHOLD, 0.7f)
        set(value) = prefs.edit().putFloat(KEY_CONFIDENCE_THRESHOLD, value).apply()
    
    var consecutiveViolations: Int
        get() = prefs.getInt(KEY_CONSECUTIVE_VIOLATIONS, 2)
        set(value) = prefs.edit().putInt(KEY_CONSECUTIVE_VIOLATIONS, value).apply()
    
    // ── 定时锁机 ──────────────────────────────────────
    /** 定时锁机规则（JSON 数组字符串；解析失败按空处理）。 */
    var scheduledLocks: List<ScheduledLockRule>
        get() = ScheduledLockRule.listFromJson(prefs.getString("scheduled_locks", "[]"))
        set(value) = prefs.edit()
            .putString("scheduled_locks", ScheduledLockRule.listToJson(value)).apply()

    /** 某条规则上次触发的时间（毫秒）。用于防重复上锁（300ms 巡检不会连点）。 */
    fun scheduledLastFired(ruleId: String): Long =
        prefs.getLong("sched_fired_$ruleId", 0L)

    fun markScheduledFired(ruleId: String, wallMs: Long) {
        prefs.edit().putLong("sched_fired_$ruleId", wallMs).apply()
    }

    var whitelist: String
        get() = prefs.getString(KEY_WHITELIST, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WHITELIST, value).apply()

    /** AI 判定违规后自动锁机的时长（分钟）。 */
    var lockMinutesOnViolation: Int
        get() = prefs.getInt(KEY_LOCK_MINUTES_ON_VIOLATION, 10)
        set(value) = prefs.edit().putInt(KEY_LOCK_MINUTES_ON_VIOLATION, value).apply()

    /** 解锁需要连续答对的题目数量。 */
    var unlockQuestionCount: Int
        get() = prefs.getInt(KEY_UNLOCK_QUESTION_COUNT, 2)
        set(value) = prefs.edit().putInt(KEY_UNLOCK_QUESTION_COUNT, value).apply()

    // ── AI 执法锁机默认参数 ──────────────────────────────────────

    /**
     * AI 判定娱乐后自动锁机的解锁强度（1-4）：
     * 1=答对 1 题；2=连对 5 题；3=朋友辅助；4=不可提前解锁。
     * 默认 1（AI 执法是被动触发，不宜过严）。
     */
    var aiLockStrength: Int
        get() = prefs.getInt(KEY_AI_LOCK_STRENGTH, 1)
        set(value) = prefs.edit().putInt(KEY_AI_LOCK_STRENGTH, value.coerceIn(1, 4)).apply()

    /**
     * 检测到娱乐时先弹横幅提醒（IMPORTANCE_HIGH 通知），
     * 延迟 [aiAlertDelaySeconds] 秒后才真正锁机，给用户主动收手的机会。
     * 默认开启。
     */
    var aiAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_ALERT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AI_ALERT_ENABLED, value).apply()

    /** 答题前显示「自勉句」：默认开。 */
    var selfTalkEnabled: Boolean
        get() = prefs.getBoolean("self_talk_enabled", true)
        set(value) = prefs.edit().putBoolean("self_talk_enabled", value).apply()

    /**
     * 答题难度：0=默认(按解锁强度自动)，1=简单，2=中等，3=较难。
     * 用户可以调低做题难度，不必被强制出难题。
     */
    var challengeDifficulty: Int
        get() = prefs.getInt("challenge_difficulty", 0).coerceIn(0, 3)
        set(value) = prefs.edit().putInt("challenge_difficulty", value.coerceIn(0, 3)).apply()

    /** 提醒到锁机的宽限秒数（0 = 立即锁机）。默认 15 秒。 */
    var aiAlertDelaySeconds: Int
        get() = prefs.getInt(KEY_AI_ALERT_DELAY_SECONDS, 15)
        set(value) = prefs.edit().putInt(KEY_AI_ALERT_DELAY_SECONDS, value.coerceIn(0, 120)).apply()

    /**
     * 「仅锁该软件」模式的封锁时长（分钟）。
     * AI 判定娱乐后，该应用在这段时间内打开即被全屏封锁。
     */
    var appBlockMinutes: Int
        get() = prefs.getInt(KEY_APP_BLOCK_MINUTES, 15)
        set(value) = prefs.edit().putInt(KEY_APP_BLOCK_MINUTES, value.coerceIn(1, 480)).apply()

    /**
     * 设置被保存的次数。首次配置免费；
     * 之后每次修改设置都需要答题验证（防被监管对象随意篡改）。
     */
    var settingsEditCount: Int
        get() = prefs.getInt(KEY_SETTINGS_EDIT_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_SETTINGS_EDIT_COUNT, value).apply()

    /**
     * 自定义锁机箴言（每行一条）。为空时使用内置箴言库。
     */
    var customMottos: String
        get() = prefs.getString(KEY_CUSTOM_MOTTOS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_MOTTOS, value).apply()

    /**
     * 自定义 API 地址与模型。
     *
     * 用户手动填写的自定义配置会保存在这里；点击厂商预设会先把
     * 当前输入保存进来，再点「自定义 API」时恢复显示，切换预设不丢内容。
     */
    var customApiBaseUrl: String
        get() = prefs.getString(KEY_CUSTOM_API_BASE_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_API_BASE_URL, value).apply()

    var customApiModel: String
        get() = prefs.getString(KEY_CUSTOM_API_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_API_MODEL, value).apply()

    // ── 首次启动流程 ──────────────────────────────────
    // 首次打开：先弹免责声明 → 权限设置页 → 用户手动点击
    // 「完成设置 / 稍后设置」后才进入主界面（授权完不自动跳转）。

    /** 首次启动流程是否已完成（免责声明已同意 + 已进入过主界面）。 */
    var firstRunDone: Boolean
        get() = prefs.getBoolean(KEY_FIRST_RUN_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_FIRST_RUN_DONE, value).apply()

    // ── 屏幕文字特征关键词（L2 检测，完整词表可编辑） ──
    // 首次读取时写入内置默认词表；用户可在设置页查看/增删改。
    // v2.7.0 的 custom_* 字段自动迁移合并进完整词表。

    /** 学习/工作特征词完整词表（每行一个，默认内置，可编辑）。 */
    var studyKeywords: String
        get() {
            val stored = prefs.getString(KEY_STUDY_KEYWORDS, null)
            if (stored != null) return stored
            // 首次读取：合并旧版 custom 字段（用户曾自定义过）或使用内置默认
            val legacy = prefs.getString("custom_study_keywords", "") ?: ""
            val merged = if (legacy.isNotBlank()) {
                DEFAULT_STUDY_KEYWORDS + "\n" + legacy
            } else {
                DEFAULT_STUDY_KEYWORDS
            }
            prefs.edit().putString(KEY_STUDY_KEYWORDS, merged).apply()
            return merged
        }
        set(value) = prefs.edit().putString(KEY_STUDY_KEYWORDS, value).apply()

    /** 娱乐特征词完整词表（每行一个，默认内置，可编辑）。 */
    var entertainmentKeywords: String
        get() {
            val stored = prefs.getString(KEY_ENTERTAINMENT_KEYWORDS, null)
            if (stored != null) return stored
            val legacy = prefs.getString("custom_entertainment_keywords", "") ?: ""
            val merged = if (legacy.isNotBlank()) {
                DEFAULT_ENTERTAINMENT_KEYWORDS + "\n" + legacy
            } else {
                DEFAULT_ENTERTAINMENT_KEYWORDS
            }
            prefs.edit().putString(KEY_ENTERTAINMENT_KEYWORDS, merged).apply()
            return merged
        }
        set(value) = prefs.edit().putString(KEY_ENTERTAINMENT_KEYWORDS, value).apply()

    /** 学习/工作特征词列表（去空行）。 */
    fun studyKeywordList(): List<String> =
        studyKeywords.lines().map { it.trim() }.filter { it.isNotBlank() }

    /** 娱乐特征词列表（去空行）。 */
    fun entertainmentKeywordList(): List<String> =
        entertainmentKeywords.lines().map { it.trim() }.filter { it.isNotBlank() }

    /**
     * 智能检测模式（默认开启）。
     *
     * 开启后检测间隔由 [com.focusguard.app.token.SmartScheduler] 秒级动态计算：
     * 风险 EWMA + 应用停留时长学习（奈奎斯特采样）+ 提醒后间隔折半。
     * 关闭则回退到固定间隔（老行为）。
     */
    var smartScheduleEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMART_SCHEDULE, true)
        set(value) = prefs.edit().putBoolean(KEY_SMART_SCHEDULE, value).apply()

    // ── Token 节约系统 ───────────────────────────────────────────────

    /**
     * Token 节约总开关。关闭后每次检测都直接调用视觉大模型，
     * 不做任何本地过滤。默认关闭（用户要求：省 token 系列默认关）。
     */
    /** 悬浮窗豁免白名单：锁机期间这些应用仍允许弹出悬浮窗（修改需答题）。 */
    val overlayWhitelist: Set<String>
        get() = prefs.getStringSet(KEY_OVERLAY_WHITELIST, emptySet())?.toSet().orEmpty()

    /** 冻结豁免白名单：锁机/AI 执法都不会挂起这些应用（改需答题）。 */
    val freezeWhitelist: Set<String>
        get() = prefs.getStringSet("freeze_whitelist", emptySet())?.toSet().orEmpty()

    fun setFreezeWhitelist(pkgs: Set<String>) {
        prefs.edit().putStringSet("freeze_whitelist", pkgs).apply()
    }

    fun setOverlayWhitelist(pkgs: Set<String>) {
        prefs.edit().putStringSet(KEY_OVERLAY_WHITELIST, pkgs).apply()
    }

    var tokenSavingEnabled: Boolean
        get() = prefs.getBoolean(KEY_TOKEN_SAVING_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TOKEN_SAVING_ENABLED, value).apply()

    /**
     * 感知哈希去重：画面与上次几乎相同时直接复用上次判定结论，
     * 不截图、不调用 AI。默认关闭。
     */
    var screenHashDedupEnabled: Boolean
        get() = tokenSavingEnabled && prefs.getBoolean(KEY_SCREEN_HASH_DEDUP, false)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_HASH_DEDUP, value).apply()

    /**
     * 屏幕文字预过滤：通过无障碍服务读取屏幕文字，命中关键词规则时
     * 不消耗 token 直接定论。默认关闭（需要无障碍权限）。
     */
    var screenTextPrefilterEnabled: Boolean
        get() = tokenSavingEnabled && prefs.getBoolean(KEY_SCREEN_TEXT_PREFILTER, false)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_TEXT_PREFILTER, value).apply()

    /**
     * 判定结果缓存：对历史上见过的相似画面复用大模型结论，
     * TTL 6 小时，避免同一内容反复付费。默认关闭。
     */
    var decisionCacheEnabled: Boolean
        get() = tokenSavingEnabled && prefs.getBoolean(KEY_DECISION_CACHE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_DECISION_CACHE_ENABLED, value).apply()

    /**
     * 自适应检测间隔：连续学习状态时自动延长间隔（最多 4×），
     * 发现娱乐迹象时立刻缩短到最小值。默认关闭。
     */
    var adaptiveIntervalEnabled: Boolean
        get() = tokenSavingEnabled && prefs.getBoolean(KEY_ADAPTIVE_INTERVAL, false)
        set(value) = prefs.edit().putBoolean(KEY_ADAPTIVE_INTERVAL, value).apply()

    /**
     * 每日 AI 调用次数上限。0 表示不限制。默认 120 次。
     * 达到上限后退化为纯本地判定，功能不中断但精度下降。
     */
    var dailyCallLimit: Int
        get() = prefs.getInt(KEY_DAILY_CALL_LIMIT, 120)
        set(value) = prefs.edit().putInt(KEY_DAILY_CALL_LIMIT, value.coerceAtLeast(0)).apply()

    // Enforcement mode
    var enforcementMode: EnforcementMode
        get() = EnforcementMode.fromValue(prefs.getInt(KEY_ENFORCEMENT_MODE, 0))
        set(value) = prefs.edit().putInt(KEY_ENFORCEMENT_MODE, value.value).apply()
    
    // Service state
    var serviceRunning: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_RUNNING, false)
        set(value) = prefs.edit().putBoolean(KEY_SERVICE_RUNNING, value).apply()
    
    // Permission states
    /**
     * 离开应用时把自己从最近任务里移除。默认关闭（显示卡片）：
     * 华为/荣耀等 ROM 需要卡片可见才能在最近任务里「锁定」，锁定的应用才不容易被一键清理；
     * 需要防划掉时可手动打开（MainActivity.onUserLeaveHint → finishAndRemoveTask()）。
     */
    var hideFromRecents: Boolean
        get() = prefs.getBoolean("hide_from_recents", false)
        set(value) = prefs.edit().putBoolean("hide_from_recents", value).apply()

    /**
     * 没有 Shizuku/Dhizuku 授权时，用无障碍代点系统「强行停止」把被锁应用真正停掉。
     * 默认开（这类用户没有冻结能力，只能靠这个）；会短暂跳一下应用信息页（被封锁页盖住）。
     */
    var forceStopUnlocked: Boolean
        get() = prefs.getBoolean("force_stop_unlocked", true)
        set(value) = prefs.edit().putBoolean("force_stop_unlocked", value).apply()

    /** 重启后自动点掉「屏幕录制」授权弹窗（无障碍代点）；默认开，可关。 */
    var autoGrantProjection: Boolean
        get() = prefs.getBoolean("auto_grant_projection", true)
        set(value) = prefs.edit().putBoolean("auto_grant_projection", value).apply()

    /**
     * 主界面是否禁止截屏/录屏（防「截屏交给外部 AI 识别」）。默认开。
     * 锁机页 / 答题页 / 封锁页 / 悬浮窗强制禁止，不受这里影响。
     */
    var blockScreenshots: Boolean
        get() = prefs.getBoolean("block_screenshots", true)
        set(value) = prefs.edit().putBoolean("block_screenshots", value).apply()

    /**
     * 开机后自动恢复守护：由 BootReceiver 打开主界面并在界面就绪后自动请求录屏授权
     * （授权框由无障碍代点）。默认开；关掉则只留一条「点这里一键恢复」的通知。
     */
    var autoResumeGuardOnBoot: Boolean
        get() = prefs.getBoolean("auto_resume_guard_on_boot", true)
        set(value) = prefs.edit().putBoolean("auto_resume_guard_on_boot", value).apply()

    /** 上次「检测更新」的时间（毫秒），用于节流。 */
    var lastUpdateCheckAt: Long
        get() = prefs.getLong("last_update_check_at", 0L)
        set(value) = prefs.edit().putLong("last_update_check_at", value).apply()

    /** 已经弹窗提醒过的版本号：同一个版本只提醒一次，避免每次打开都弹。 */
    var updatePromptedTag: String
        get() = prefs.getString("update_prompted_tag", "").orEmpty()
        set(value) = prefs.edit().putString("update_prompted_tag", value).apply()

    /** 是否自动检测更新（打开应用时静默查，24 小时一次）。默认开；弹窗里选过「不再提示」会关掉。 */
    var autoCheckUpdate: Boolean
        get() = prefs.getBoolean("auto_check_update", true)
        set(value) = prefs.edit().putBoolean("auto_check_update", value).apply()

    /** 测试版通道：检测 CI 构建的测试版（GitHub 上每次构建自动覆盖的 pre-release）。默认关。 */
    var updateBetaChannel: Boolean
        get() = prefs.getBoolean("update_beta_channel", false)
        set(value) = prefs.edit().putBoolean("update_beta_channel", value).apply()

    /** 锁机期间把锁机页「屏幕固定」（系统自带能力，不需要 Shizuku/Dhizuku）：Home/最近任务/状态栏按不动。默认开。 */
    var pinningLock: Boolean
        get() = prefs.getBoolean("pinning_lock", true)
        set(value) = prefs.edit().putBoolean("pinning_lock", value).apply()

    /** 锁机期间收起系统的电源菜单（长按电源键的关机/重启）。默认开。 */
    var blockPowerMenu: Boolean
        get() = prefs.getBoolean("block_power_menu", true)
        set(value) = prefs.edit().putBoolean("block_power_menu", value).apply()

    /**
     * 拦住系统「要退出固定模式吗？」确认框。
     * **默认关**：屏幕固定是系统留的官方逃生手势，拦掉后答不出题又记不住密码的用户
     * 会被彻底困死（只能长按电源键硬重启）。想更狠再打开。
     */
    var blockPinningEscape: Boolean
        get() = prefs.getBoolean("block_pinning_escape", false)
        set(value) = prefs.edit().putBoolean("block_pinning_escape", value).apply()

    /** 锁机期间限制盖在锁机页上方的陌生应用/语音助手（先顶回，反复出现才冻结）。默认开。 */
    var strangerGuard: Boolean
        get() = prefs.getBoolean("stranger_guard", true)
        set(value) = prefs.edit().putBoolean("stranger_guard", value).apply()

    var screenCaptureGranted: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_CAPTURE_GRANTED, false)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_CAPTURE_GRANTED, value).apply()
    
    /**
     * 截屏识别——**两值语义（用户定义）**：
     * - 打开：用**无障碍截图**识别画面（Android 11+ 且无障碍已授权才行；
     *   不弹「共享屏幕」，也不会让系统隐藏通知栏内容）；
     * - 关闭：用**共享屏幕（录屏）**识别画面（兼容所有版本、更稳，
     *   但每次开始守护要授权，部分机型会因此隐藏通知栏内容）。
     *
     * 默认值按系统版本：高版本默认开、低版本默认关（低版本没有无障碍截图能力）。
     */
    var screenshotDetection: Boolean
        // 默认值按版本：无障碍截图只有 Android 11+ 才有，
        // 低版本默认关（=用共享屏幕），高版本默认开（=用无障碍截图）
        get() = prefs.getBoolean(
            "screenshot_detection",
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
        )
        set(value) = prefs.edit().putBoolean("screenshot_detection", value).apply()

    var overlayGranted: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_GRANTED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_GRANTED, value).apply()
    
    var accessibilityGranted: Boolean
        get() = prefs.getBoolean(KEY_ACCESSIBILITY_GRANTED, false)
        set(value) = prefs.edit().putBoolean(KEY_ACCESSIBILITY_GRANTED, value).apply()

    /**
     * 「无障碍已关闭」提醒的最近发送时刻。
     *
     * 必须持久化：进程被杀后重建时内存里的节流变量会归零，
     * 否则每次守护重启都会再弹一条（用户眼里就是"一直骚扰我"）。
     */
    var accessibilityLostNotifiedAt: Long
        get() = prefs.getLong(KEY_ACCESSIBILITY_LOST_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_ACCESSIBILITY_LOST_AT, value).apply()

    // ── 隐私保护 ───────────────────────────────────────────────

    /**
     * 敏感应用隐私保护开关。默认开启。
     *
     * 开启后，检测流水线在发现前台应用是银行/支付/密码管理等敏感应用时，
     * 本轮直接跳过：不截屏、不通过无障碍读屏幕文字、不发任何网络请求，
     * 只记录一条「隐私保护」日志。判定为中性，不会触发执法。
     */
    /**
     * 给模型的措辞提示：说明本次检测会真正执行什么动作，
     * 避免选了「仅锁该软件」时提醒语仍写「即将锁机」（用户反馈的文案不一致）。
     */
    private fun hintText(mode: EnforcementMode): String = when (mode) {
        EnforcementMode.APP_BLOCK ->
            "检测到娱乐后只会锁定该应用（不是整机锁机）：提醒语请说「该应用将被锁定 N 分钟」，禁止说「锁机」"
        EnforcementMode.WARN ->
            "检测到娱乐后只会弹一条提醒（不锁定、不锁机）：提醒语只做提醒，禁止提「锁机」或「锁定」"
        EnforcementMode.LOCK ->
            "检测到娱乐并达到次数后会整机锁机：提醒语可以说「即将锁机」"
    }

    /** 给模型的措辞提示（按当前执法方式），见 [hintText]。 */
    fun enforcementHint(): String = hintText(enforcementMode)

    /**
     * 浏览器严格隐私模式（默认关）。
     *
     * 默认的隐私保护靠「密码输入框」与「卡号/密码/验证码等文字」判定，已经能拦住
     * 网页版网银，同时不会误伤纯图形的网页小游戏。打开本开关后更保守：浏览器页面
     * 读不到任何文字时也不上传——代价是网页小游戏这类纯图形页面将无法被识别。
     */
    var browserPrivacyFirst: Boolean
        get() = prefs.getBoolean(KEY_BROWSER_PRIVACY, false)
        set(value) = prefs.edit().putBoolean(KEY_BROWSER_PRIVACY, value).apply()

    /**
     * AI 参与隐私识别（默认开）：应用类型识别时让模型额外标记"是否隐私敏感"，
     * 命中即记入疑似敏感名单，此后该应用直接本地跳过截图。
     */
    var aiPrivacyLearning: Boolean
        get() = prefs.getBoolean(KEY_AI_PRIVACY, true)
        set(value) = prefs.edit().putBoolean(KEY_AI_PRIVACY, value).apply()

    /** 上传前内容级隐私兜底（识别身份证/银行卡/验证码等，默认开）。 */
    var contentPrivacyCheck: Boolean
        get() = prefs.getBoolean(KEY_CONTENT_PRIVACY, true)
        set(value) = prefs.edit().putBoolean(KEY_CONTENT_PRIVACY, value).apply()

    /** 仅上传屏幕文字、不上传截图（默认关，准确率会下降）。 */
    var textOnlyUpload: Boolean
        get() = prefs.getBoolean(KEY_TEXT_ONLY_UPLOAD, false)
        set(value) = prefs.edit().putBoolean(KEY_TEXT_ONLY_UPLOAD, value).apply()

    /** 日志与导出脱敏：长数字串打码并截断（默认开）。 */
    var redactLogs: Boolean
        get() = prefs.getBoolean(KEY_REDACT_LOGS, true)
        set(value) = prefs.edit().putBoolean(KEY_REDACT_LOGS, value).apply()

    /**
     * 隐藏日志里的耗时明细（耗时 / 取图 / AI 分段用时，默认关）。
     * 只影响展示，不改变已存日志内容。
     */
    var logHideCostDetail: Boolean
        get() = prefs.getBoolean(KEY_LOG_HIDE_COST, false)
        set(value) = prefs.edit().putBoolean(KEY_LOG_HIDE_COST, value).apply()

    /**
     * 用户是否**希望**守护在跑（意愿，不代表当前真的在跑）。
     *
     * 与 [serviceRunning] 的区别：后者在录屏授权被系统回收时会立刻变 false，
     * 只靠它无法判断"该不该自动恢复"。用户主动点停止才会把这里置 false。
     */
    var guardEnabled: Boolean
        get() = prefs.getBoolean(KEY_GUARD_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_GUARD_ENABLED, value).apply()

    /** 上次尝试自动恢复录屏授权的时刻（毫秒）。 */
    var projectionRestoreAt: Long
        get() = prefs.getLong(KEY_PROJECTION_RESTORE_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_PROJECTION_RESTORE_AT, value).apply()

    /** 当前自动恢复窗口的起点（毫秒）。 */
    var projectionRestoreWindow: Long
        get() = prefs.getLong(KEY_PROJECTION_RESTORE_WINDOW, 0L)
        set(value) = prefs.edit().putLong(KEY_PROJECTION_RESTORE_WINDOW, value).apply()

    /** 当前窗口内已自动恢复次数。 */
    var projectionRestoreCount: Int
        get() = prefs.getInt(KEY_PROJECTION_RESTORE_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_PROJECTION_RESTORE_COUNT, value).apply()

    /** 内置敏感应用兜底（默认开；关闭后只用用户自定义列表）。 */
    var builtinPrivacyHints: Boolean
        get() = prefs.getBoolean(KEY_BUILTIN_HINTS, true)
        set(value) = prefs.edit().putBoolean(KEY_BUILTIN_HINTS, value).apply()

    var privacyProtectEnabled: Boolean
        get() = prefs.getBoolean(KEY_PRIVACY_PROTECT, true)
        set(value) = prefs.edit().putBoolean(KEY_PRIVACY_PROTECT, value).apply()

    /**
     * 用户自定义敏感应用列表（逗号/换行分隔）。
     * 每项按"包含"匹配包名或应用名（忽略大小写），例如
     * "notion" 或 "密码本"。为空时仅使用内置特征表。
     */
    var sensitiveApps: String
        get() = prefs.getString(KEY_SENSITIVE_APPS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SENSITIVE_APPS, value).apply()
}
