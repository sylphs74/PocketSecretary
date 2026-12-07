package io.github.sylphs74.pocketsecretary.core.adapter

import io.github.sylphs74.pocketsecretary.llm.ChatReply
import io.github.sylphs74.pocketsecretary.llm.Citations
import io.github.sylphs74.pocketsecretary.llm.Source
import io.github.sylphs74.pocketsecretary.llm.Turn
import io.github.sylphs74.pocketsecretary.llm.requireKey
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** AI 側の会話の識別子を、キャラクターごとに覚えておく場所。 */
interface ConversationRefs {
    fun get(characterId: String, connector: ConnectorRef): String?
    fun put(characterId: String, connector: ConnectorRef, ref: String)
    fun remove(characterId: String, connector: ConnectorRef)
}

/**
 * OpenAI の Responses API ＋ Conversations API。会話の履歴は OpenAI 側の conversation に保存され（Provider First）、
 * 毎回はまだ送っていない新しい発言だけを送る。人格・現在日時などの指示（instructions）は毎回付ける。
 */
class OpenAiConversationAdapter(
    override val connector: ConnectorRef,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String,
    private val refs: ConversationRefs,
    private val characterId: String,
    /** OpenAI の Web 検索（ホスト型ツール）を使う。ブラウザを表示せずに調べ、出典つきで答える。 */
    private val webSearch: Boolean = false,
    /** AI 接続コネクターの定義のヘッダー（認証を含む）。null なら Bearer。 */
    private val headers: Map<String, String>? = null,
    private val vision: Boolean = true,
    /** 少しずつ受け取る。 */
    private val streaming: Boolean = true,
) : ConversationAdapter {
    override val capabilities = buildSet {
        addAll(listOf(Capability.NATIVE_MESSAGES, Capability.SERVER_HISTORY, Capability.TOOLS))
        if (vision) add(Capability.VISION)
        if (webSearch) add(Capability.WEB_SEARCH)
    }

    private fun JSONObject.withTools(): JSONObject = apply {
        if (webSearch) put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
    }

    private fun headers() = headers ?: mapOf("Authorization" to "Bearer $apiKey")

    /** 直前の send で、OpenAI 側に新しい会話を作ったか（会話の画面に知らせる用）。 */
    var startedNewConversation = false
        private set

    override suspend fun send(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        requireKey(apiKey, label)
        // 末尾の、まだ AI 側に無い発言（最後の返答より後の user 発言）だけを送る
        val pending = turns.takeLastWhile { it.role == "user" }.ifEmpty { turns.takeLast(1) }
        startedNewConversation = false
        val existing = refs.get(characterId, connector)
        if (existing != null) {
            val first = respond(system, pending, existing)
            if (first.code != 404) return parse(first)
        }
        // 会話がまだ無い・見つからない（削除された等）ときは新しい会話を作り、端末に残っている直近のやりとりも一緒に送って文脈を引き継ぐ
        // （同じ OpenAI に送るだけで、別の AI には切り替えない）
        val conv = create()
        startedNewConversation = true
        return parse(respond(system, turns, conv))
    }

    override suspend fun sendStreaming(system: String, turns: List<Turn>, onDelta: (String) -> Unit): ChatReply {
        if (!streaming) return send(system, turns)
        requireKey(apiKey, label)
        val pending = turns.takeLastWhile { it.role == "user" }.ifEmpty { turns.takeLast(1) }
        startedNewConversation = false
        refs.get(characterId, connector)?.let { existing -> stream(system, pending, existing, onDelta)?.let { return it } }
        // 会話がまだ無い・見つからないときは、新しい会話に直近のやりとりを一緒に送る
        val conv = create()
        startedNewConversation = true
        return stream(system, turns, conv, onDelta) ?: throw IOException("会話を作成できませんでした")
    }

    /** 返答を SSE で少しずつ受け取る。会話が見つからない（404）ときは null。 */
    private suspend fun stream(system: String, items: List<Turn>, conv: String, onDelta: (String) -> Unit): ChatReply? = withContext(Dispatchers.IO) {
        val body = JSONObject().put("model", model).put("conversation", conv).put("input", input(items)).put("stream", true).withTools()
        if (system.isNotBlank()) body.put("instructions", system)
        val req = Request.Builder().url("$baseUrl/responses")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        Http.client.newCall(req).execute().use { res ->
            if (res.code == 404) return@withContext null
            if (!res.isSuccessful) throw IOException(Http.errorMessage(res.code, res.body?.string().orEmpty()))
            val src = res.body?.source() ?: throw IOException("応答がありません")
            val text = StringBuilder()
            var final: ChatReply? = null
            while (!src.exhausted()) {
                coroutineContext.ensureActive()
                val line = src.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val o = runCatching { JSONObject(data) }.getOrNull() ?: continue
                when (o.optString("type")) {
                    "response.output_text.delta" -> o.optString("delta").takeIf { it.isNotEmpty() }?.let { text.append(it); onDelta(it) }
                    "response.completed" -> final = runCatching { parseResponse(o.getJSONObject("response")) }.getOrNull()
                    "response.failed", "response.incomplete" -> {
                        val err = o.optJSONObject("response")?.optJSONObject("error")?.optString("message")
                        if (text.isBlank()) throw IOException(err ?: "応答を作れませんでした")
                    }
                    "error" -> throw IOException(o.optString("message").ifBlank { "応答の途中でエラーになりました" })
                }
            }
            final ?: if (text.isNotBlank()) Citations.clean(ChatReply(text.toString().trim())) else throw IOException("応答が空です")
        }
    }

    override suspend fun complete(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        requireKey(apiKey, label)
        val body = JSONObject().put("model", model).put("input", input(turns)).put("store", false).withTools()
        if (system.isNotBlank()) body.put("instructions", system)
        return parse(Http.request("POST", "$baseUrl/responses", headers(), body.toString()))
    }

    override suspend fun reset() = refs.remove(characterId, connector)

    /** 確認用：OpenAI 側の会話の ID と、保存されている項目の数（100 件以上は「100+」）。 */
    suspend fun inspect(): Pair<String?, String> {
        val id = refs.get(characterId, connector) ?: return null to "まだありません（次に話しかけたときに作ります）"
        requireKey(apiKey, label)
        val res = Http.request("GET", "$baseUrl/conversations/$id/items?limit=100", headers())
        if (res.code == 404) return id to "OpenAI 側に見つかりません（次に話しかけたときに作り直します）"
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        val o = JSONObject(res.text)
        val n = o.optJSONArray("data")?.length() ?: 0
        return id to (if (o.optBoolean("has_more")) "100 件以上" else "$n 件") + "のやりとり（発言・返答）が保存されています"
    }

    private suspend fun create(): String {
        val res = Http.request("POST", "$baseUrl/conversations", headers(), JSONObject().put("metadata", JSONObject().put("app", "PocketSecretary")).toString())
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        val id = JSONObject(res.text).optString("id")
        if (id.isBlank()) throw IOException("会話を作成できませんでした")
        refs.put(characterId, connector, id)
        return id
    }

    private suspend fun respond(system: String, pending: List<Turn>, conv: String): Http.Raw {
        val body = JSONObject().put("model", model).put("conversation", conv).put("input", input(pending)).withTools()
        if (system.isNotBlank()) body.put("instructions", system)
        return Http.request("POST", "$baseUrl/responses", headers(), body.toString())
    }

    private fun input(turns: List<Turn>): JSONArray = JSONArray().apply {
        for (t in turns) {
            if (t.text.isBlank() && t.images.isEmpty()) continue
            val content: Any = if (t.images.isEmpty()) t.text else JSONArray().apply {
                t.images.forEach { put(JSONObject().put("type", "input_image").put("image_url", "data:image/png;base64,$it")) }
                if (t.text.isNotBlank()) put(JSONObject().put("type", "input_text").put("text", t.text))
            }
            put(JSONObject().put("role", if (t.role == "assistant") "assistant" else "user").put("content", content))
        }
    }

    private fun parse(res: Http.Raw): ChatReply {
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        return parseResponse(JSONObject(res.text))
    }

    private fun parseResponse(o: JSONObject): ChatReply {
        val text = StringBuilder()
        val sources = ArrayList<Source>()
        val output = o.optJSONArray("output") ?: JSONArray()
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            if (item.optString("type") != "message") continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                if (part.optString("type") == "output_text") text.append(part.optString("text"))
                val ann = part.optJSONArray("annotations") ?: continue
                for (k in 0 until ann.length()) {
                    val a = ann.optJSONObject(k) ?: continue
                    val url = a.optString("url")
                    if (url.startsWith("http")) sources += Source(a.optString("title").ifBlank { url }, url)
                }
            }
        }
        // 完了したのに文が無い（検索だけで終わった等）ときは空の返答を返し、呼び出し側で頼み直す
        if (text.isBlank() && o.optString("status") != "completed") throw IOException("応答が空です（status: ${o.optString("status")}）")
        // 本文の途中の出典は取り除き、最後にまとめて表示する
        return Citations.clean(ChatReply(text.toString().trim(), sources.distinctBy { it.url }))
    }
}
