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
    private val events = ArrayList<Pair<String, Long>>()

    /** 记一次违规，返回该包在窗口内的票数。 */
    @Synchronized
    fun record(pkg: String, nowMs: Long): Int {
        events.add(pkg to nowMs)
        prune(nowMs)
        return events.count { it.first == pkg }
    }

    @Synchronized
    fun count(pkg: String, nowMs: Long): Int {
        prune(nowMs)
        return events.count { it.first == pkg }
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
    fun serialize(): String = events.joinToString(";") { "${it.first}|${it.second}" }

    @Synchronized
    fun restore(raw: String) {
        events.clear()
        if (raw.isBlank()) return
        raw.split(';').forEach { seg ->
            val i = seg.lastIndexOf('|')
            if (i <= 0) return@forEach
            val pkg = seg.substring(0, i)
            val ts = seg.substring(i + 1).toLongOrNull() ?: return@forEach
            events.add(pkg to ts)
        }
    }

    private fun prune(nowMs: Long) {
        events.removeAll { nowMs - it.second > windowMs }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 5 * 60_000L
    }
}
