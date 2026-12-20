package com.focusguard.app.util

import android.content.Context
import java.io.File

/** 主进程心跳（写文件，跨进程可读）：供 :keeper 双进程守护检测主进程是否还活着。 */
object Heartbeat {

    private const val FILE = "guard_heartbeat"

    fun touch(context: Context) {
        runCatching {
            File(context.applicationContext.filesDir, FILE)
                .writeText(System.currentTimeMillis().toString())
        }
    }

    fun isStale(context: Context, maxAgeMs: Long = 30_000L): Boolean {
        val f = File(context.applicationContext.filesDir, FILE)
        val t = runCatching { f.readText().trim().toLong() }.getOrDefault(0L)
        return System.currentTimeMillis() - t > maxAgeMs
    }
}
