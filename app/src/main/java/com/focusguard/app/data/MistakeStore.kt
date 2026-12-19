package com.focusguard.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一条错题记录。 */
data class MistakeRecord(
    val at: Long = System.currentTimeMillis(),
    val question: String,
    val options: List<String>,
    val answer: String,
    val myAnswer: String,
    val explanation: String = "",
    val grade: String = "",
    val subject: String = "",
    val kind: String = ""
)

/**
 * 错题本：记录做错的题目与解析（三位数加法验证题不记）。
 * 存 filesDir/mistakes.json，最多保留 300 条。
 */
class MistakeStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, "mistakes.json")
    private var cache: List<MistakeRecord>? = null

    @Synchronized
    fun all(): List<MistakeRecord> {
        cache?.let { return it }
        val list = runCatching {
            if (!file.exists()) return@runCatching emptyList()
            val arr = JSONArray(file.readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val opts = o.optJSONArray("o") ?: JSONArray()
                MistakeRecord(
                    at = o.optLong("at"),
                    question = o.optString("q"),
                    options = List(opts.length()) { opts.optString(it) },
                    answer = o.optString("a"),
                    myAnswer = o.optString("my"),
                    explanation = o.optString("e"),
                    grade = o.optString("g"),
                    subject = o.optString("s"),
                    kind = o.optString("k")
                )
            }
        }.getOrDefault(emptyList())
        cache = list
        return list
    }

    /** 记一条错题（自动忽略 kind=arith3 的验证题）。重复题干不重复记。 */
    @Synchronized
    fun add(rec: MistakeRecord) {
        if (rec.kind == "arith3") return
        val q = rec.question.trim()
        if (q.isBlank()) return
        val current = all().toMutableList()
        current.removeAll { it.question == q && it.answer == rec.answer }
        current.add(0, rec)
        while (current.size > 300) current.removeAt(current.size - 1)
        cache = current
        save(current)
    }

    /** 删除指定记录（批量选择用）。按 (时间, 题干) 匹配，避免重叠记录误删。 */
    @Synchronized
    fun remove(records: Collection<MistakeRecord>) {
        if (records.isEmpty()) return
        val keys = records.map { it.at to it.question }.toSet()
        val left = all().filter { (it.at to it.question) !in keys }
        cache = left
        save(left)
    }

    @Synchronized
    fun clear() {
        cache = emptyList()
        runCatching { file.delete() }
    }

    fun exportText(): String = all().joinToString("\n\n") { r ->
        buildString {
            append(r.question).append('\n')
            r.options.forEach { append(it).append("  ") }
            append("\n答案：").append(r.answer).append("  我的：").append(r.myAnswer)
            if (r.explanation.isNotBlank()) append("\n解析：").append(r.explanation)
        }
    }

    private fun save(list: List<MistakeRecord>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { r ->
                arr.put(
                    JSONObject()
                        .put("at", r.at).put("q", r.question)
                        .put("o", JSONArray().apply { r.options.forEach { put(it) } })
                        .put("a", r.answer).put("my", r.myAnswer)
                        .put("e", r.explanation).put("g", r.grade)
                        .put("s", r.subject).put("k", r.kind)
                )
            }
            file.writeText(arr.toString())
        }
    }
}
