package io.github.sylphs74.pocketsecretary.llm

import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** 会話の 1 発言。role は "user" か "assistant"。images は PNG の Base64（画像を見せるとき）。 */
data class Turn(val role: String, val text: String, val images: List<String> = emptyList())

data class Source(val title: String, val url: String)

data class ChatReply(val text: String, val sources: List<Source> = emptyList())

/**
 * 本文の途中に入った出典（「（[サイト名](URL)）」や「[文](URL)」）を取り除き、出典の一覧にまとめる。
 * 出典は返答の最後にまとめて表示するので、本文は読みやすいままにする。
 */
object Citations {
    // 「([title](url))」「（[title](url)）」のような、文のあとに付く出典
    private val PAREN = Regex("\\s*[（(]\\s*\\[([^\\]]*)]\\((https?://[^)\\s]+)\\)(?:\\s*[,、]\\s*\\[([^\\]]*)]\\((https?://[^)\\s]+)\\))*\\s*[)）]")
    // 文中のリンク [文](url) → 文
    private val LINK = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)")
    // むき出しの URL を含む「出典：…」の行
    private val SOURCE_LINE = Regex("(?m)^\\s*(出典|参考|ソース|Sources?)\\s*[:：].*$")

    fun strip(text: String): Pair<String, List<Source>> {
        val found = ArrayList<Source>()
        var t = PAREN.replace(text) { m ->
            LINK.findAll(m.value).forEach { l -> found += Source(l.groupValues[1].ifBlank { l.groupValues[2] }, l.groupValues[2]) }
            ""
        }
        t = LINK.replace(t) { m ->
            found += Source(m.groupValues[1], m.groupValues[2])
            m.groupValues[1]
        }
        t = SOURCE_LINE.replace(t, "")
        t = t.replace(Regex("[ \\t]+\\n"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        return t to found.distinctBy { it.url }
    }

    /** 返答の本文から出典を取り除き、出典の一覧の最後に足す。 */
    fun clean(r: ChatReply): ChatReply {
        val (t, s) = strip(r.text)
        return r.copy(text = t, sources = (r.sources + s).distinctBy { it.url })
    }
}

interface ChatClient {
    val name: String
    suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int = 1500): ChatReply
    suspend fun listModels(): List<String> = emptyList()
}

object ChatClients {
    fun create(s: AppSettings, provider: Provider = s.provider): ChatClient {
        val key = s.keyFor(provider)
        val model = s.modelFor(provider)
        return when (provider) {
            Provider.OPENAI -> OpenAiCompatClient(provider.label, s.baseUrlFor(provider), key, model, keyRequired = true, official = true)
            Provider.CUSTOM -> OpenAiCompatClient(provider.label, s.baseUrlFor(provider), key, model, keyRequired = false, official = false)
            Provider.ANTHROPIC -> AnthropicClient(key, model)
            Provider.GEMINI -> GeminiClient(key, model)
            Provider.PERPLEXITY -> PerplexityAgentClient(key, model)
        }
    }
}

internal fun requireKey(key: String, who: String) {
    if (key.isBlank()) throw IOException("$who の API キーが未設定です（設定 → AI）")
}

private fun requireModel(model: String, who: String) {
    if (model.isBlank()) throw IOException("$who のモデル名が未設定です（設定 → AI）")
}

/** 最初の発言が user になるように整える（Claude / Gemini は assistant 始まりを受け付けない）。 */
private fun List<Turn>.normalized(): List<Turn> {
    val out = ArrayList<Turn>()
    for (t in this) {
        if (t.text.isBlank() && t.images.isEmpty()) continue
        if (out.isEmpty() && t.role != "user") continue
        // 同じ役割が続いたら結合
        if (out.isNotEmpty() && out.last().role == t.role) {
            out[out.size - 1] = Turn(t.role, out.last().text + "\n" + t.text, out.last().images + t.images)
        }
        else out += t
    }
    return out
}

/** OpenAI / OpenRouter / Ollama / LM Studio など Chat Completions 互換。 */
class OpenAiCompatClient(
    override val name: String,
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val keyRequired: Boolean,
    private val official: Boolean,
    /** AI 接続コネクターの定義から作るときのヘッダー（認証を含む）。null なら Bearer。 */
    private val headers: Map<String, String>? = null,
    /** 最大の長さを送る項目の名前（null なら official で決める。空なら送らない）。 */
    private val maxTokensParam: String? = null,
    /** 送る JSON に足す項目。 */
    private val extraBody: JSONObject? = null,
) : ChatClient {

    private fun headers() = headers ?: if (apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")

    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        if (keyRequired) requireKey(apiKey, name)
        requireModel(model, name)
        val messages = JSONArray()
        if (system.isNotBlank()) messages.put(JSONObject().put("role", "system").put("content", system))
        for (t in turns.normalized()) {
            val content: Any = if (t.images.isEmpty()) t.text else JSONArray().apply {
                t.images.forEach { put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/png;base64,$it"))) }
                put(JSONObject().put("type", "text").put("text", t.text))
            }
            messages.put(JSONObject().put("role", t.role).put("content", content))
        }
        val body = JSONObject().put("model", model).put("messages", messages)
        // 公式 API の推論モデルは max_tokens / temperature を受け付けないため送らない
        when {
            maxTokensParam != null -> if (maxTokensParam.isNotBlank()) body.put(maxTokensParam, maxTokens)
            !official -> body.put("max_tokens", maxTokens)
        }
        extraBody?.keys()?.forEach { k -> if (!body.has(k)) body.put(k, extraBody.get(k)) }
        val res = Http.postJson("$baseUrl/chat/completions", body, headers())
        UsageMeter.record(model, res)
        val msg = res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw IOException("応答が空です")
        val text = when (val content = msg.opt("content")) {
            is String -> content
            is JSONArray -> (0 until content.length()).joinToString("") { content.optJSONObject(it)?.optString("text").orEmpty() }
            else -> ""
        }
        // OpenRouter などは annotations / citations で出典を返すことがある
        val sources = ArrayList<Source>()
        msg.optJSONArray("annotations")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i)?.optJSONObject("url_citation") ?: continue
                c.optString("url").takeIf { it.startsWith("http") }?.let { sources += Source(c.optString("title").ifBlank { it }, it) }
            }
        }
        return ChatReply(text.trim(), sources.distinctBy { it.url })
    }

    override suspend fun listModels(): List<String> {
        val res = Http.getJson("$baseUrl/models", headers())
        val data = res.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf { s -> s.isNotBlank() } }.sorted()
    }
}

class AnthropicClient(
    private val apiKey: String,
    private val model: String,
    private val base: String = "https://api.anthropic.com/v1",
    private val headers: Map<String, String>? = null,
    override val name: String = "Claude",
) : ChatClient {
    private fun headers() = headers ?: mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01")

    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        requireKey(apiKey, name)
        requireModel(model, name)
        val messages = JSONArray()
        for (t in turns.normalized()) {
            val content: Any = if (t.images.isEmpty()) t.text else JSONArray().apply {
                t.images.forEach {
                    put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", "image/png").put("data", it)))
                }
                put(JSONObject().put("type", "text").put("text", t.text))
            }
            messages.put(JSONObject().put("role", t.role).put("content", content))
        }
        val body = JSONObject().put("model", model).put("max_tokens", maxTokens).put("messages", messages)
        if (system.isNotBlank()) body.put("system", system)
        val res = Http.postJson("$base/messages", body, headers())
        UsageMeter.record(model, res)
        val content = res.optJSONArray("content") ?: throw IOException("応答が空です")
        val text = (0 until content.length()).mapNotNull { i ->
            content.optJSONObject(i)?.takeIf { it.optString("type") == "text" }?.optString("text")
        }.joinToString("")
        return ChatReply(text.trim())
    }

    override suspend fun listModels(): List<String> {
        requireKey(apiKey, name)
        val res = Http.getJson("$base/models?limit=100", headers())
        val data = res.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id") }
    }
}

class GeminiClient(
    private val apiKey: String,
    private val model: String,
    private val base: String = "https://generativelanguage.googleapis.com/v1beta",
    private val headers: Map<String, String>? = null,
    override val name: String = "Gemini",
) : ChatClient {
    private fun headers() = headers ?: mapOf("x-goog-api-key" to apiKey)

    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        requireKey(apiKey, name)
        requireModel(model, name)
        val id = model.removePrefix("models/")
        val contents = JSONArray()
        for (t in turns.normalized()) {
            contents.put(
                JSONObject().put("role", if (t.role == "assistant") "model" else "user")
                    .put("parts", JSONArray().apply {
                        t.images.forEach { put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/png").put("data", it))) }
                        put(JSONObject().put("text", t.text))
                    })
            )
        }
        val body = JSONObject().put("contents", contents)
        if (system.isNotBlank()) {
            body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        }
        val res = Http.postJson("$base/models/$id:generateContent", body, headers())
        UsageMeter.record(id, res)
        val parts = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        if (parts == null) {
            val reason = res.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
            throw IOException("Gemini の応答が空です${if (reason.isNotEmpty()) "（$reason）" else ""}")
        }
        val text = (0 until parts.length()).mapNotNull { i ->
            parts.optJSONObject(i)?.takeIf { !it.optBoolean("thought", false) }?.optString("text")
        }.joinToString("")
        return ChatReply(text.trim())
    }

    override suspend fun listModels(): List<String> {
        requireKey(apiKey, name)
        val res = Http.getJson("$base/models?pageSize=200", headers())
        val arr = res.optJSONArray("models") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val m = arr.optJSONObject(i) ?: return@mapNotNull null
            val methods = m.optJSONArray("supportedGenerationMethods")
            val ok = methods == null || (0 until methods.length()).any { methods.optString(it) == "generateContent" }
            if (ok) m.optString("name").removePrefix("models/") else null
        }
    }
}

/**
 * Perplexity Agent API（POST /v1/agent）。旧 Sonar Chat Completions は 2026-09 に終了。
 * モデル欄が fast / low / medium / high / xhigh なら effort（プリセット）、それ以外は provider/model として送る。
 */
class PerplexityAgentClient(
    private val apiKey: String,
    private val model: String,
    private val base: String = "https://api.perplexity.ai/v1",
    private val headers: Map<String, String>? = null,
    override val name: String = "Perplexity",
) : ChatClient {
    private fun headers() = headers ?: mapOf("Authorization" to "Bearer $apiKey")

    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        requireKey(apiKey, name)
        val input = JSONArray()
        for (t in turns.normalized()) {
            val content: Any = if (t.images.isEmpty()) t.text else JSONArray().apply {
                t.images.forEach { put(JSONObject().put("type", "input_image").put("image_url", "data:image/png;base64,$it")) }
                put(JSONObject().put("type", "input_text").put("text", t.text))
            }
            input.put(JSONObject().put("type", "message").put("role", t.role).put("content", content))
        }
        val body = JSONObject().put("input", input)
        if (system.isNotBlank()) body.put("instructions", system)
        val m = model.trim().ifBlank { "fast" }
        if (m.lowercase() in EFFORTS) {
            body.put("effort", m.lowercase())
        } else {
            body.put("model", m)
            body.put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
        }
        val res = Http.postJson("$base/agent", body, headers())
        UsageMeter.record(m, res)
        val output = res.optJSONArray("output") ?: throw IOException("応答が空です")
        val text = StringBuilder()
        val sources = ArrayList<Source>()
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            when (item.optString("type")) {
                "message" -> {
                    val content = item.optJSONArray("content") ?: continue
                    for (j in 0 until content.length()) {
                        val part = content.optJSONObject(j) ?: continue
                        text.append(part.optString("text"))
                        part.optJSONArray("annotations")?.let { ann ->
                            for (k in 0 until ann.length()) {
                                val a = ann.optJSONObject(k) ?: continue
                                val url = a.optString("url")
                                if (url.startsWith("http")) sources += Source(a.optString("title").ifBlank { url }, url)
                            }
                        }
                    }
                }
                "search_results" -> {
                    if (sources.isEmpty()) {
                        val results = item.optJSONArray("results") ?: continue
                        for (k in 0 until minOf(results.length(), 5)) {
                            val r = results.optJSONObject(k) ?: continue
                            val url = r.optString("url")
                            if (url.startsWith("http")) sources += Source(r.optString("title").ifBlank { url }, url)
                        }
                    }
                }
            }
        }
        if (text.isBlank()) throw IOException("Perplexity の応答が空です（status: ${res.optString("status")}）")
        // 本文中の [1] などの引用番号は読み上げの邪魔なので消す
        val clean = text.toString().replace(Regex("\\[\\d+(?:,\\s*\\d+)*]"), "").trim()
        return ChatReply(clean, sources.distinctBy { it.url }.take(6))
    }

    override suspend fun listModels(): List<String> {
        requireKey(apiKey, name)
        val res = Http.getJson("$base/models", headers())
        val data = res.optJSONArray("data") ?: return EFFORTS
        return EFFORTS + (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf { s -> s.isNotBlank() } }.sorted()
    }

    companion object {
        val EFFORTS = listOf("fast", "low", "medium", "high", "xhigh")
    }
}
