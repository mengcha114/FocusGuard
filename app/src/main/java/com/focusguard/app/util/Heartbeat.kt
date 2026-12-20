package com.focusguard.app.util

import android.content.Context
import android.os.SystemClock
import java.io.File

/**
 * 主进程心跳（写文件，跨进程可读）：供 :keeper 双进程守护判断主进程是否还活着、是否还在锁机。
 *
 * 时间基准用**单调钟**（elapsedRealtime），不用墙钟：用户/破解工具拨系统时间
 * 不会造成「永远拉活」或「永不拉活」。写入用 临时文件 + rename 原子替换，
 * 避免进程在写一半时被杀留下半截文件。
 */
object Heartbeat {

    private const val FILE = "guard_heartbeat"
    private const val TMP = "guard_heartbeat.tmp"

    /** 心跳样本：seq（自增计数）、elapsed（开机单调钟）、wall（墙钟，展示用）、locked（是否仍在锁机）。 */
    data class Sample(val seq: Long, val elapsed: Long, val wall: Long, val locked: Boolean)

    @Synchronized
    fun touch(context: Context, locked: Boolean = true) {
        try {
            val dir = context.applicationContext.filesDir
            val prev = read(context)?.seq ?: 0L
            val tmp = File(dir, TMP)
            tmp.writeText(
                "${prev + 1}|${SystemClock.elapsedRealtime()}|${System.currentTimeMillis()}|${if (locked) 1 else 0}"
            )
            if (!tmp.renameTo(File(dir, FILE))) {
                // 极少数文件系统 rename 失败：退化为覆盖写（不完美，但至少不丢心跳）
                File(dir, FILE).writeText(tmp.readText())
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    fun read(context: Context): Sample? {
        return try {
            val txt = File(context.applicationContext.filesDir, FILE).readText().trim()
            val parts = txt.split("|")
            if (parts.size < 4) return null
            val seq = parts[0].toLongOrNull() ?: return null
            val elapsed = parts[1].toLongOrNull() ?: return null
            val wall = parts[2].toLongOrNull() ?: 0L
            Sample(seq, elapsed, wall, parts[3] == "1")
        } catch (_: Throwable) {
            null
        }
    }

    /** 单调钟年龄；重启后 elapsed 变小（时钟归零），按过期处理。 */
    fun ageMs(sample: Sample): Long {
        val now = SystemClock.elapsedRealtime()
        if (sample.elapsed > now) return Long.MAX_VALUE
        return now - sample.elapsed
    }

    fun isStale(context: Context, maxAgeMs: Long = 30_000L): Boolean {
        val s = read(context) ?: return true
        return ageMs(s) > maxAgeMs
    }
}
