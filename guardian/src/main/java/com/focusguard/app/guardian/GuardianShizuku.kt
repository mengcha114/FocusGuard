package com.focusguard.app.guardian

import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * 守护端用的精简 Shizuku 封装：状态查询、申请授权、以 shell 身份执行命令。
 * 只在后台线程调用（pingBinder/checkSelfPermission 可能阻塞）。
 */
object GuardianShizuku {

    private const val TAG = "GuardianShizuku"
    private const val CACHE_MS = 2_000L

    @Volatile private var availableCache = false
    @Volatile private var availableAt = 0L
    @Volatile private var grantedCache = false
    @Volatile private var grantedAt = 0L

    private fun refreshNow() {
        val a = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        val now = SystemClock.elapsedRealtime()
        availableCache = a
        availableAt = now
        grantedCache = if (a) {
            try {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        grantedAt = now
    }

    fun isAvailable(force: Boolean = false): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (force || now - availableAt >= CACHE_MS) refreshNow()
        return availableCache
    }

    fun isPermissionGranted(force: Boolean = false): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (force || now - grantedAt >= CACHE_MS) refreshNow()
        return grantedCache
    }

    fun isReady(): Boolean = isAvailable() && isPermissionGranted()

    /** 拉起 Shizuku 授权界面（主线程调用）。 */
    fun requestPermission(requestCode: Int = 1001) {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "请求 Shizuku 授权失败：${e.message}")
        }
    }

    private fun newProcess(cmd: Array<String>): Process? {
        val binder: IBinder = Shizuku.getBinder() ?: return null
        val serviceClass = Class.forName("moe.shizuku.server.IShizukuService")
        val stubClass = Class.forName("moe.shizuku.server.IShizukuService\$Stub")
        val service = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val remote = serviceClass.getMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).invoke(service, cmd, null, null) ?: return null
        val wrapper = Class.forName("rikka.shizuku.ShizukuRemoteProcess")
        val iface = Class.forName("moe.shizuku.server.IRemoteProcess")
        val ctor = wrapper.getDeclaredConstructor(iface)
        ctor.isAccessible = true
        return ctor.newInstance(remote) as Process
    }

    fun runForOutput(vararg cmd: String, timeoutMs: Long = 3_000L): String? {
        if (!isReady()) return null
        return try {
            val p = newProcess(arrayOf(*cmd)) ?: return null
            val out = StringBuilder()
            val reader = Thread {
                runCatching { out.append(p.inputStream.bufferedReader().readText()) }
            }.apply { start() }
            reader.join(timeoutMs)
            runCatching { p.destroy() }
            out.toString()
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku 命令失败：${e.message}")
            null
        }
    }
}
