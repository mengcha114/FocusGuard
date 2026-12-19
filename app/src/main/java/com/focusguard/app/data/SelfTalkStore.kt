package com.focusguard.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 自勉句：一句想对自己说的话 + 确认前必须等待的秒数。 */
data class SelfTalkItem(val text: String, val waitSeconds: Int = 5)

/**
 * 自勉句存储（SharedPreferences 里的一个 JSON 串）。
 * 答题前随机抽一句，确认按钮要等该句的秒数才可点。
 */
class SelfTalkStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("self_talk", Context.MODE_PRIVATE)

    fun list(): List<SelfTalkItem> {
        val raw = prefs.getString(KEY, null)
        if (raw.isNullOrBlank()) return defaults()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                SelfTalkItem(o.optString("t"), o.optInt("w", 5).coerceIn(0, 30))
            }.filter { it.text.isNotBlank() }
        }.getOrElse { defaults() }
    }

    fun save(items: List<SelfTalkItem>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("t", it.text).put("w", it.waitSeconds)) }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    fun random(): SelfTalkItem? = list().filter { it.text.isNotBlank() }.randomOrNull()

    private fun defaults(): List<SelfTalkItem> = listOf(
        SelfTalkItem("现在的坚持，是为了以后更从容。", 5),
        SelfTalkItem("慢一点没关系，别停下来。", 5),
        SelfTalkItem("这一步做对，就去休息一下。", 5)
    )

    companion object {
        private const val KEY = "items"
    }
}
