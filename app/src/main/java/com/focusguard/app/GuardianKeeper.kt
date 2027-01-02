package com.focusguard.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * 主软件 → 守护端的互保：守护进行中时
 * 1) 向守护端发送签名权限保护的 START 广播；
 * 2) 用 BIND_AUTO_CREATE | BIND_IMPORTANT 绑定守护端的 GuardianAnchorService。
 * 绑定存在时守护端进程被杀后系统会为其重建进程并回调 onCreate → 启动守护端前台服务，
 * 不需要 Shizuku；与守护端绑定主软件的 GuardianBindService 形成双向保活。
 */
object GuardianKeeper {

    private const val TAG = "GuardianKeeper"
    private const val GUARDIAN_PKG = "com.focusguard.app.guardian"
    private const val ANCHOR_CLASS = "com.focusguard.app.guardian.GuardianAnchorService"
    private const val RECEIVER_CLASS = "com.focusguard.app.guardian.GuardianControlReceiver"
    private const val ACTION_START = "com.focusguard.app.guardian.action.START"

    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var bound = false
    @Volatile private var requested = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun isInstalled(context: Context): Boolean = runCatching {
        context.applicationContext.packageManager.getPackageInfo(GUARDIAN_PKG, 0)
        true
    }.getOrDefault(false)

    fun ensure(context: Context) {
        val app = context.applicationContext
        if (!isInstalled(app)) return

        // 1) 显式广播 START（守护端进程不在且非 stopped 时可直接拉起）
        runCatching {
            app.sendBroadcast(
                Intent(ACTION_START)
                    .setComponent(ComponentName(GUARDIAN_PKG, RECEIVER_CLASS))
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            )
        }.onFailure { Log.d(TAG, "发送守护端 START 广播失败：${it.message}") }

        // 2) 绑定锚点服务（系统级：绑定存在则在守护端被杀后重建其进程）
        mainHandler.post {
            if (bound || requested) return@post
            val conn = connection ?: object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    bound = true
                    requested = false
                    Log.d(TAG, "已绑定守护端锚点服务")
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    bound = false
                    Log.w(TAG, "守护端绑定断开（进程可能被清理）")
                    // 绑定仍在，系统通常会自动重连；同时补发 START 广播
                    runCatching {
                        app.sendBroadcast(
                            Intent(ACTION_START)
                                .setComponent(ComponentName(GUARDIAN_PKG, RECEIVER_CLASS))
                                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                        )
                    }
                }

                override fun onBindingDied(name: ComponentName?) {
                    bound = false
                    requested = false
                    connection?.let { c ->
                        connection = null
                        runCatching { app.unbindService(c) }
                    }
                    mainHandler.postDelayed({ ensure(app) }, 3_000L)
                }

                override fun onNullBinding(name: ComponentName?) {
                    bound = false
                    requested = false
                    connection?.let { c ->
                        connection = null
                        runCatching { app.unbindService(c) }
                    }
                }
            }.also { connection = it }
            requested = true
            val ok = runCatching {
                app.bindService(
                    Intent().setComponent(ComponentName(GUARDIAN_PKG, ANCHOR_CLASS)),
                    conn,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
                )
            }.getOrDefault(false)
            if (!ok) {
                requested = false
                bound = false
                connection = null
                Log.d(TAG, "绑定守护端锚点服务失败")
            }
        }
    }
}
