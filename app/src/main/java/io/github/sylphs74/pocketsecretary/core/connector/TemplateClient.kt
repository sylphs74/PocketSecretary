package io.github.sylphs74.pocketsecretary.core.connector

import android.net.Uri
import io.github.sylphs74.pocketsecretary.llm.ChatClient
import io.github.sylphs74.pocketsecretary.llm.ChatReply
import io.github.sylphs74.pocketsecretary.llm.Source
import io.github.sylphs74.pocketsecretary.llm.Turn
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * テンプレート方式のコネクター。定義の template に書かれた形で JSON を送り、返答の文を道筋で取り出す。
 * 使える置き換え：{{model}} {{system}} {{messages}} {{maxTokens}} {{prompt}}（最後の発言）、発言の形では {{role}} {{text}}
 */
class TemplateClient(
    private val def: AiConnector,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String,
) : ChatClient {
    override val name = def.name
    private val t = def.template ?: throw IOException("${def.name}: template がありません")

    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        if (def.auth.required && apiKey.isBlank()) throw IOException("${def.name} の API キーが未設定です（設定 → AI 接続コネクター）")
        val body = request(system, turns, maxTokens)
        var url = baseUrl + t.path
        def.auth.query(apiKey)?.let { (k, v) -> url = Uri.parse(url).buildUpon().appendQueryParameter(k, v).build().toString() }
        val headers = def.headers + def.auth.headers(apiKey)
        val res = Http.request(t.method, url, headers, if (t.method == "GET") null else body.toString())
        val json: Any? = runCatching { JSONObject(res.text) }.getOrElse { runCatching { JSONArray(res.text) }.getOrNull() }
        if (!res.ok) {
            val why = t.errorPath.takeIf { it.isNotBlank() }?.let { JsonPath.text(json, it) }.orEmpty()
            throw IOException("${def.name}: ${why.ifBlank { Http.errorMessage(res.code, res.text) }}")
        }
        return parse(json)
    }

    /** 送る JSON を作る（テスト用に分けてある）。 */
    fun request(system: String, turns: List<Turn>, maxTokens: Int): JSONObject {
        val messages = JSONArray()
        fun role(r: String) = t.roles[r] ?: r
        if (t.systemAsMessage && system.isNotBlank()) {
            messages.put(Placeholders.fill(t.messageItem, mapOf("role" to role("system"), "text" to system)))
        }
        turns.filter { it.text.isNotBlank() }.forEach { turn ->
            messages.put(Placeholders.fill(t.messageItem, mapOf("role" to role(turn.role), "text" to turn.text)))
        }
        val values = mapOf(
            "model" to model,
            "system" to system.ifBlank { null },
            "messages" to messages,
            "maxTokens" to maxTokens,
            "prompt" to turns.lastOrNull { it.role == "user" }?.text.orEmpty(),
        )
        val body = Placeholders.fill(t.body, values) as JSONObject
        def.extraBody.keys().forEach { k -> if (!body.has(k)) body.put(k, def.extraBody.get(k)) }
        return body
    }

    /** 返答の JSON から文と出典を取り出す（テスト用に分けてある）。 */
    fun parse(json: Any?): ChatReply {
        val text = JsonPath.text(json, t.textPath).trim()
        if (text.isBlank()) throw IOException("${def.name} の応答が空です（template.response.text の場所を確認してください）")
        val sources = ArrayList<Source>()
        if (t.sourcesPath.isNotBlank()) {
            when (val arr = JsonPath.get(json, t.sourcesPath)) {
                is JSONArray -> for (i in 0 until arr.length()) {
                    val e = arr.opt(i)
                    val url = (if (e is String) e else JsonPath.text(e, t.sourceUrl)).trim()
                    if (!url.startsWith("http")) continue
                    val title = if (e is JSONObject && t.sourceTitle.isNotBlank()) JsonPath.text(e, t.sourceTitle) else ""
                    sources += Source(title.ifBlank { url }, url)
                }
            }
        }
        return ChatReply(text, sources.distinctBy { it.url })
    }
}
