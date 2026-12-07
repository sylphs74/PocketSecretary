package io.github.sylphs74.pocketsecretary.notify

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 連携 AI アプリから通知で届いた結果（ChatGPT のタスクの結果など）。 */
data class AiResult(val app: String, val title: String, val text: String, val time: Long)

/**
 * ChatGPT・Claude・Gemini・Perplexity アプリの通知を「連携 AI の結果」として保管する。
 * 各社の定期実行の結果は外部から取り出す API が無いため、通知で届いた内容を手元に残して参照する。
 */
class AiResultStore(context: Context) {
    private val file = File(context.filesDir, "ai_results.json")
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<AiResult>> = _list

    @Synchronized
    fun add(r: AiResult) {
        // 同じ通知の更新は最新の内容で置き換える
        val rest = _list.value.filterNot { it.app == r.app && it.title == r.title && r.time - it.time < 10 * 60_000L }
        _list.value = (listOf(r) + rest).take(MAX)
        save()
    }

    @Synchronized
    fun clear() {
        _list.value = emptyList()
        save()
    }

    /** AI への文脈に入れる要約（新しい順に数件）。 */
    fun forPrompt(n: Int = 5): String = _list.value.take(n).joinToString("\n") { r ->
        val t = java.time.Instant.ofEpochMilli(r.time).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("M/d H:mm"))
        "- [$t ${r.app}] ${listOf(r.title, r.text).filter { it.isNotBlank() }.joinToString("：").take(400)}"
    }

    private fun save() = runCatching {
        val arr = JSONArray()
        _list.value.forEach { arr.put(JSONObject().put("app", it.app).put("title", it.title).put("text", it.text).put("time", it.time)) }
        file.writeText(arr.toString())
    }

    private fun load(): List<AiResult> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { AiResult(it.optString("app"), it.optString("title"), it.optString("text"), it.optLong("time")) }
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val MAX = 60

        /** 連携 AI アプリ（通知を結果として保管する対象）。 */
        val AI_APPS = mapOf(
            "com.openai.chatgpt" to "ChatGPT",
            "com.anthropic.claude" to "Claude",
            "com.google.android.apps.bard" to "Gemini",
            "ai.perplexity.app.android" to "Perplexity",
        )
    }
}
