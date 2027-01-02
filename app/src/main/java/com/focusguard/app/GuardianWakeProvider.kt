package com.focusguard.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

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
        return Bundle().apply { putBoolean("ok", true) }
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
        GuardianBridgeReceiver.handleWake(app, "guardian-provider")
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
