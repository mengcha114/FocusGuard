package com.focusguard.app.data

/**
 * 按包名统计的「5 分钟滚动窗违规票数」。
 *
 * 替换原来的 `consecutiveViolations`（任何非违规、隐私跳过、网络错误都会清零，
 * 而检测间隔动辄 3–5 分钟 → 永远凑不够 2 次，表现为"抓不到"）。
 * 现在：窗口内累计命中次数，非违规不清零；到 2 票才执法。
 */
class RollingViolationWindow(
    private val windowMs: Long = DEFAULT_WINDOW_MS
) {
    private val events = ArrayList<Triple<String, Long, Double>>()

    /**
     * 记一次违规，返回该包在窗口内的总票数。
     * [weight]：1.0 = 置信达到阈值；0.5 = 边界置信（只加密采样，不提醒）。
     */
    @Synchronized
    fun record(pkg: String, nowMs: Long, weight: Double = 1.0): Double {
        events.add(Triple(pkg, nowMs, weight))
        prune(nowMs)
        return events.filter { it.first == pkg }.sumOf { it.third }
    }

    @Synchronized
    fun count(pkg: String, nowMs: Long): Double {
        prune(nowMs)
        return events.filter { it.first == pkg }.sumOf { it.third }
    }

    /** 执法后清掉该包的票，避免刚锁完马上又累计。 */
    @Synchronized
    fun clearPkg(pkg: String) {
        events.removeAll { it.first == pkg }
    }

    @Synchronized
    fun clear() {
        events.clear()
    }

    @Synchronized
    fun serialize(): String = events.joinToString(";") { "${it.first}|${it.second}|${it.third}" }

    @Synchronized
    fun restore(raw: String) {
        events.clear()
        if (raw.isBlank()) return
        raw.split(';').forEach { seg ->
            val parts = seg.split('|')
            if (parts.size < 2) return@forEach
            val ts = parts[1].toLongOrNull() ?: return@forEach
            val w = parts.getOrNull(2)?.toDoubleOrNull() ?: 1.0
            events.add(Triple(parts[0], ts, w))
        }
    }

    private fun prune(nowMs: Long) {
        events.removeAll { nowMs - it.second > windowMs }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 5 * 60_000L
    }
}
