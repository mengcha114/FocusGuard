package com.focusguard.app.ai

import android.content.Context
import kotlin.math.max
import kotlin.math.min

/**
 * 全局 AI 请求限流器：所有 AI 调用（检测 / 对话 / 解析 / 测试）共用同一把锁。
 *
 * 目的：不撞 Agnes 免费账号的 RPM 上限（免费/默认约 10 次/分钟，动态调整）。
 * - 默认 [DEFAULT_RPM] = 6 次/分钟，留下安全余量
 * - 检测保底 [DETECTION_RESERVE] = 4 次/分钟，交互式（对话/解析）最多用其余 2 次
 * - 全局单并发；429 后全局暂停并指数退避，期间不发任何请求
 */
object AiRateLimiter {

    const val DEFAULT_RPM = 6
    const val DETECTION_RESERVE = 4
    private const val WINDOW_MS = 60_000L
    private const val MIN_PAUSE_MS = 30_000L
    private const val MAX_PAUSE_MS = 10 * 60_000L

    enum class Kind { DETECTION, INTERACTIVE }

    private val lock = Any()
    private val slots = ArrayDeque<Pair<Long, Kind>>()
    private var inFlight = 0
    private var pausedUntil = 0L
    private var pauseAttempts = 0
    private var dayKey = ""
    private var dayCount = 0

    @Volatile
    var rpm: Int = DEFAULT_RPM
        private set

    fun configure(context: Context) {
        val v = runCatching {
            context.applicationContext
                .getSharedPreferences("ai_rate_limiter", Context.MODE_PRIVATE)
                .getInt("rpm", DEFAULT_RPM)
        }.getOrDefault(DEFAULT_RPM).coerceIn(2, 9)
        rpm = v
    }

    fun setRpm(value: Int) {
        rpm = value.coerceIn(2, 9)
    }

    /** 阻塞式获取一个请求名额（在 OkHttp 拦截器的线程里调用）。 */
    fun acquireBlocking(kind: Kind) {
        while (true) {
            val waitMs: Long
            synchronized(lock) {
                val now = System.currentTimeMillis()
                prune(now)
                waitMs = when {
                    now < pausedUntil -> pausedUntil - now
                    inFlight > 0 -> 120L
                    slots.size >= rpm -> (slots.first().first + WINDOW_MS - now).coerceAtLeast(50L)
                    kind == Kind.INTERACTIVE &&
                        slots.count { it.second == Kind.INTERACTIVE } >= (rpm - DETECTION_RESERVE).coerceAtLeast(1) ->
                        (slots.first().first + WINDOW_MS - now).coerceAtLeast(50L)
                    else -> {
                        slots.addLast(now to kind)
                        inFlight++
                        bumpDay(now)
                        0L
                    }
                }
            }
            if (waitMs <= 0L) return
            try {
                Thread.sleep(min(waitMs, 250L))
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    fun release() {
        synchronized(lock) { if (inFlight > 0) inFlight-- }
    }

    /** 收到 429：全局暂停；用服务端的 Retry-After（秒）优先。 */
    fun on429(retryAfterSeconds: Long?) {
        synchronized(lock) {
            pauseAttempts++
            val base = max(MIN_PAUSE_MS, (retryAfterSeconds ?: 0) * 1000L)
            val pause = min(base * (1L shl (pauseAttempts - 1).coerceAtMost(4)), MAX_PAUSE_MS)
            pausedUntil = max(pausedUntil, System.currentTimeMillis() + pause)
        }
    }

    /** 一次成功响应（非 429）后重置退避计数。 */
    fun onSuccess() {
        synchronized(lock) { pauseAttempts = 0 }
    }

    /** 最近 60 秒已用名额。 */
    fun minuteUsed(): Int = synchronized(lock) {
        prune(System.currentTimeMillis())
        slots.size
    }

    fun todayUsed(): Int = synchronized(lock) {
        val today = dayStamp(System.currentTimeMillis())
        if (today != dayKey) 0 else dayCount
    }

    fun isPaused(): Boolean = synchronized(lock) {
        System.currentTimeMillis() < pausedUntil
    }

    /** 暂停剩余秒数（0 表示未暂停）。 */
    fun pauseLeftSeconds(): Int = synchronized(lock) {
        ((pausedUntil - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L).toInt()
    }

    private fun prune(now: Long) {
        while (slots.isNotEmpty() && now - slots.first().first >= WINDOW_MS) slots.removeFirst()
    }

    private fun bumpDay(now: Long) {
        val today = dayStamp(now)
        if (today != dayKey) {
            dayKey = today
            dayCount = 0
        }
        dayCount++
    }

    private fun dayStamp(now: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        return "${cal.get(java.util.Calendar.YEAR)}-${cal.get(java.util.Calendar.DAY_OF_YEAR)}"
    }
}
