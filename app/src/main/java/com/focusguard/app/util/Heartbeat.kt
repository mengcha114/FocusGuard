package com.focusguard.app.util

import android.content.Context
import java.io.File

/** 主进程心跳（写文件，跨进程可读）：供 :keeper 双进程守护检测主进程是否还活着/是否还在锁机。 */
object Heartbeat {

    private const val FILE = "guard_heartbeat"

    fun touch(context: Context, locked: Boolean = true) {
        runCatching {
            File(context.applicationContext.filesDir, FILE)
                .writeText("${System.currentTimeMillis()}|${if (locked) 1 else 0}")
        }
    }

    /** (时间戳, 是否仍在锁机)；没有心跳返回 null。 */
    fun read(context: Context): Pair<Long, Boolean>? {
        return try {
            val txt = File(context.applicationContext.filesDir, FILE).readText().trim()
            val parts = txt.split("|")
            val ts = parts.getOrNull(0)?.toLongOrNull() ?: return null
            val locked = parts.getOrNull(1)?.let { it == "1" } ?: true
            ts to locked
        } catch (e: Throwable) {
            null
        }
    }

    fun isStale(context: Context, maxAgeMs: Long = 30_000L): Boolean {
        val (ts, _) = read(context) ?: return true
        return System.currentTimeMillis() - ts > maxAgeMs
    }
}
