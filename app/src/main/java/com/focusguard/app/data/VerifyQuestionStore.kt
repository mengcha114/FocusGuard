package com.focusguard.app.data

import android.content.Context
import com.focusguard.app.challenge.ChallengeQuestion
import org.json.JSONArray
import org.json.JSONObject

/**
 * 验证弹窗（停止守护 / 放宽限制 / 设置等）的当前题目持久化。
 *
 * 之前题目只存在 Compose 的 remember 里：弹窗一关再开就会换题。
 * 这里按「难题 / 简单算术」分两个槽位保存，退出重进仍是同一题；
 * 答对通过后清掉。
 */
object VerifyQuestionStore {

    private const val PREFS = "verify_question"

    private fun slot(hard: Boolean) = if (hard) "hard" else "easy"

    fun load(context: Context, hard: Boolean): ChallengeQuestion? {
        val raw = runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(slot(hard), null)
        }.getOrNull() ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val opts = o.optJSONArray("o") ?: JSONArray()
            ChallengeQuestion(
                question = o.getString("q"),
                answer = o.getString("a"),
                explanation = o.optString("e", ""),
                kind = o.optString("k", ""),
                timeLimitSec = o.optInt("t", 90),
                options = List(opts.length()) { opts.optString(it) },
                subject = o.optString("s", "")
            )
        }.getOrNull()
    }

    fun save(context: Context, hard: Boolean, q: ChallengeQuestion) {
        runCatching {
            val o = JSONObject()
                .put("q", q.question)
                .put("a", q.answer)
                .put("e", q.explanation)
                .put("k", q.kind)
                .put("t", q.timeLimitSec)
                .put("o", JSONArray().apply { q.options.forEach { put(it) } })
                .put("s", q.subject)
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(slot(hard), o.toString()).apply()
        }
    }

    fun clear(context: Context, hard: Boolean) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(slot(hard)).apply()
        }
    }
}
