package com.focusguard.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * 守护端在「没有 Shizuku」时唤醒主软件的第二通道。
 * 守护端调用 contentResolver.call("content://<pkg>.guardianwake", "wake") 或 query，
 * 系统会拉起本应用进程并执行 [GuardianBridgeReceiver.handleWake]。
 * 由签名权限保护，只允许同签名守护端调用。
 */
class GuardianWakeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        wake()
        return Bundle().apply {
            putBoolean("ok", true)
            // 顺便把本应用的 PendingIntent 交给守护端做保底唤醒通道
            runCatching {
                val app = context?.applicationContext ?: return@runCatching
                val svcIntent = Intent(app, com.focusguard.app.service.LockGuardService::class.java)
                    .setAction("com.focusguard.app.LOCK_GUARD_START")
                putParcelable(
                    "servicePi",
                    PendingIntent.getForegroundService(
                        app, 21, svcIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
                val uiIntent = Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putParcelable(
                    "activityPi",
                    PendingIntent.getActivity(
                        app, 22, uiIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        wake()
        return null
    }

    private fun wake() {
        val app = context?.applicationContext ?: return
        // 不依赖清单签名权限（避免签名权限未授予导致守护端调用被拒），直接用调用方 uid 校验同签名
        if (!fromSameSignature(app)) return
        GuardianBridgeReceiver.handleWake(app, "guardian-provider")
    }

    private fun fromSameSignature(app: android.content.Context): Boolean {
        return runCatching {
            val uid = Binder.getCallingUid()
            uid == Process.myUid() ||
                app.packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH
        }.getOrDefault(false)
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
