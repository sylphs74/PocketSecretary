package io.github.sylphs74.pocketsecretary.core.connector

import org.json.JSONArray
import org.json.JSONObject

/*
 * AI 接続コネクターの定義（宣言型の JSON）。仕様は docs/AI_CONNECTOR_SPEC.md。
 * コードは読み込まず、決められた項目（URL・認証・送る形・返答の取り出し方）だけを読む。
 */

/** 送受信の方式。template 以外は、アプリに組み込んだ各社の API の形に合わせて送る。 */
enum class AiProtocol(val key: String, val label: String) {
    OPENAI_RESPONSES("openai-responses", "OpenAI Responses API（会話の履歴は AI 側）"),
    OPENAI_CHAT("openai-chat", "OpenAI 互換 Chat Completions"),
    ANTHROPIC_MESSAGES("anthropic-messages", "Anthropic Messages API"),
    GEMINI_GENERATE("gemini-generate", "Google Gemini generateContent"),
    PERPLEXITY_AGENT("perplexity-agent", "Perplexity Agent API"),
    TEMPLATE("template", "テンプレート（送る形と返答の取り出し方を JSON で書く）"),
    LITERT_LM("litert-lm", "端末内 LLM（LiteRT-LM。通信しない）"),
    ;

    companion object {
        fun of(key: String): AiProtocol? = entries.firstOrNull { it.key == key }
    }
}

/** API キーの渡し方。 */
data class AiAuth(
    /** bearer：Authorization: Bearer キー／header：name のヘッダーに prefix＋キー／query：URL の name に付ける／none：キー無し */
    val type: String = "bearer",
    val name: String = "Authorization",
    val prefix: String = "",
    /** キーが無いと送らない。 */
    val required: Boolean = true,
    /** 設定画面に出すキーの説明（例「sk-...」）と、キーを作るページ。 */
    val hint: String = "",
    val url: String = "",
) {
    fun headers(key: String): Map<String, String> = when {
        key.isBlank() -> emptyMap()
        type == "bearer" -> mapOf("Authorization" to "Bearer $key")
        type == "header" -> mapOf(name to prefix + key)
        else -> emptyMap()
    }

    fun query(key: String): Pair<String, String>? = if (type == "query" && key.isNotBlank()) name to key else null
}

/** テンプレート方式の、送る形と返答の取り出し方。 */
data class AiTemplate(
    val method: String,
    val path: String,
    /** 送る JSON。文字列 "{{messages}}" などは置き換える。 */
    val body: JSONObject,
    /** 1 発言の形（"{{role}}" "{{text}}" を置き換える）。 */
    val messageItem: JSONObject,
    /** 役割の名前の置き換え（user / assistant / system → 各社の名前）。 */
    val roles: Map<String, String>,
    /** システムの指示を発言の先頭に入れるか（false なら body の "{{system}}" でだけ渡す）。 */
    val systemAsMessage: Boolean,
    /** 返答の文の場所（"choices.0.message.content" のような、. で区切った道筋）。 */
    val textPath: String,
    /** 出典の一覧の場所（任意）と、その中の URL・題名の道筋。 */
    val sourcesPath: String,
    val sourceUrl: String,
    val sourceTitle: String,
    /** 失敗したときの説明の場所（任意）。 */
    val errorPath: String,
)

/** AI 接続コネクター 1 つ。 */
data class AiConnector(
    val id: String,
    val name: String,
    val description: String,
    val protocol: AiProtocol,
    val baseUrl: String,
    /** 利用者がベース URL を変えられる（LAN 内の LLM など）。 */
    val baseUrlEditable: Boolean,
    val auth: AiAuth,
    /** 送るときに足すヘッダー。 */
    val headers: Map<String, String>,
    /** 同じ keyId のコネクターは API キーを共有する（標準の OPENAI・ANTHROPIC・GEMINI・PERPLEXITY・CUSTOM は「API キーと共通設定」のキー）。 */
    val keyId: String,
    val defaultModel: String,
    val modelSuggestions: List<String>,
    /** モデルの一覧を API から取れる。 */
    val listModels: Boolean,
    /** できること：vision（画像を読む）・web_search（Web 検索で調べる）。文のやりとりと道具（<<ACTION>>）はいつでも使える。 */
    val vision: Boolean,
    val webSearch: Boolean,
    /** 少しずつ受け取る（openai-responses のみ）。 */
    val streaming: Boolean,
    /** 送る JSON に足す項目（temperature など）。 */
    val extraBody: JSONObject,
    /** max_tokens などの名前（openai-chat。空なら送らない）。 */
    val maxTokensParam: String,
    val template: AiTemplate?,
    /** 定義の版（標準のコネクターを入れ替えるときに比べる）。 */
    val version: Int,
    /** アプリに同梱の標準のコネクター。 */
    val bundled: Boolean,
    /** 会話の識別子を覚えておく名前（以前の版との互換のため。ふつうは id）。 */
    val refKey: String,
) {
    companion object {
        const val SPEC = "pocketsecretary.ai-connector/1"

        /** 受け付ける仕様の名前（以前の名前も読めるように）。 */
        private val ACCEPTED_SPECS = setOf(
            SPEC,
        )
        private val ID = Regex("[a-z0-9][a-z0-9_-]{1,39}")

        /** JSON を読んで確かめる。おかしなところがあれば理由の一覧を例外で返す。 */
        fun parse(text: String, bundled: Boolean = false): AiConnector {
            val o = runCatching { JSONObject(text) }.getOrElse { throw InvalidConnectorException(listOf("JSON として読めません: ${it.message}")) }
            val errors = ArrayList<String>()
            if (o.optString("spec") !in ACCEPTED_SPECS) errors += "spec は \"$SPEC\" にしてください"
            val id = o.optString("id")
            if (!ID.matches(id)) errors += "id は英小文字・数字・- _ の 2〜40 文字にしてください"
            val name = o.optString("name").trim()
            if (name.isEmpty()) errors += "name（表示名）が必要です"
            val protocol = AiProtocol.of(o.optString("protocol"))
            if (protocol == null) errors += "protocol は ${AiProtocol.entries.joinToString(" / ") { it.key }} のどれかにしてください"
            val baseUrl = o.optString("baseUrl").trimEnd('/')
            // 端末内 LLM は通信しないので baseUrl は要らない
            if (protocol != AiProtocol.LITERT_LM && !(baseUrl.startsWith("https://") || baseUrl.startsWith("http://"))) errors += "baseUrl は http(s):// で始めてください"
            val a = o.optJSONObject("auth") ?: JSONObject()
            val auth = AiAuth(
                type = a.optString("type", "bearer"),
                name = a.optString("name", "Authorization"),
                prefix = a.optString("prefix"),
                required = a.optBoolean("required", a.optString("type", "bearer") != "none"),
                hint = a.optString("hint"),
                url = a.optString("url"),
            )
            if (auth.type !in setOf("bearer", "header", "query", "none")) errors += "auth.type は bearer / header / query / none のどれかにしてください"
            if (auth.type in setOf("header", "query") && auth.name.isBlank()) errors += "auth.name が必要です"
            if (auth.type == "query" && protocol != AiProtocol.TEMPLATE) errors += "auth.type の query は protocol が template のときだけ使えます"
            if (protocol == AiProtocol.LITERT_LM && auth.type != "none") errors += "protocol が litert-lm のときは auth.type を none にしてください"
            val m = o.optJSONObject("models") ?: JSONObject()
            val caps = o.optJSONArray("capabilities")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty()
            caps.filter { it !in setOf("vision", "web_search", "streaming") }.forEach { errors += "capabilities の「$it」は使えません（vision / web_search / streaming）" }
            val streaming = "streaming" in caps
            if (streaming && protocol != AiProtocol.OPENAI_RESPONSES) errors += "streaming は protocol が openai-responses のときだけ使えます"
            val template = if (protocol == AiProtocol.TEMPLATE) parseTemplate(o.optJSONObject("template"), errors) else null
            if (errors.isNotEmpty()) throw InvalidConnectorException(errors)
            return AiConnector(
                id = id,
                name = name,
                description = o.optString("description"),
                protocol = protocol!!,
                baseUrl = baseUrl,
                baseUrlEditable = o.optBoolean("baseUrlEditable", false),
                auth = auth,
                headers = o.optJSONObject("headers")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } }.orEmpty(),
                keyId = o.optString("keyId").ifBlank { id },
                defaultModel = m.optString("default"),
                modelSuggestions = m.optJSONArray("suggestions")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty(),
                listModels = m.optBoolean("list", protocol != AiProtocol.TEMPLATE),
                vision = "vision" in caps,
                webSearch = "web_search" in caps,
                streaming = streaming,
                extraBody = o.optJSONObject("extraBody") ?: JSONObject(),
                maxTokensParam = o.optString("maxTokensParam"),
                template = template,
                version = o.optInt("version", 1),
                bundled = bundled,
                refKey = o.optString("refKey").ifBlank { id },
            )
        }

        private fun parseTemplate(t: JSONObject?, errors: MutableList<String>): AiTemplate? {
            if (t == null) {
                errors += "protocol が template のときは template が必要です"
                return null
            }
            val body = t.optJSONObject("body")
            if (body == null) errors += "template.body（送る JSON）が必要です"
            val item = t.optJSONObject("message") ?: JSONObject().put("role", "{{role}}").put("content", "{{text}}")
            val resp = t.optJSONObject("response") ?: JSONObject()
            val textPath = resp.optString("text")
            if (textPath.isBlank()) errors += "template.response.text（返答の文の場所）が必要です"
            val roles = t.optJSONObject("roles")?.let { r -> r.keys().asSequence().associateWith { r.optString(it) } }.orEmpty()
            val src = resp.optJSONObject("sources")
            return AiTemplate(
                method = t.optString("method", "POST").uppercase(),
                path = t.optString("path"),
                body = body ?: JSONObject(),
                messageItem = item,
                roles = roles,
                systemAsMessage = t.optBoolean("systemAsMessage", false),
                textPath = textPath,
                sourcesPath = src?.optString("path").orEmpty(),
                sourceUrl = src?.optString("url").orEmpty(),
                sourceTitle = src?.optString("title").orEmpty(),
                errorPath = resp.optString("error"),
            )
        }
    }
}

class InvalidConnectorException(val errors: List<String>) : Exception(errors.joinToString("／"))

/** 「a.b.0.c」のような道筋で JSON の中の値を取り出す（数字は配列の何番目か）。 */
object JsonPath {
    fun get(root: Any?, path: String): Any? {
        if (path.isBlank()) return root
        var cur: Any? = root
        for (seg in path.split('.')) {
            cur = when (cur) {
                is JSONObject -> cur.opt(seg)
                is JSONArray -> seg.toIntOrNull()?.let { cur.opt(it) }
                else -> null
            }
            if (cur == null || cur == JSONObject.NULL) return null
        }
        return cur
    }

    /** 文として取り出す（配列なら中の文をつなげる。{text: …} の配列にも対応）。 */
    fun text(root: Any?, path: String): String = when (val v = get(root, path)) {
        null -> ""
        is String -> v
        is JSONArray -> (0 until v.length()).joinToString("") { i ->
            when (val e = v.opt(i)) {
                is String -> e
                is JSONObject -> e.optString("text")
                else -> ""
            }
        }
        else -> v.toString()
    }
}

/** テンプレートの "{{名前}}" を置き換える。文字列がちょうど "{{名前}}" なら値（配列・数など）そのものに置き換える。 */
object Placeholders {
    private val WHOLE = Regex("^\\{\\{(\\w+)}}$")
    private val PART = Regex("\\{\\{(\\w+)}}")

    fun fill(v: Any?, values: Map<String, Any?>): Any? = when (v) {
        is JSONObject -> JSONObject().also { out ->
            v.keys().forEach { k ->
                val filled = fill(v.opt(k), values)
                if (filled != null && filled != Unit) out.put(k, filled)
            }
        }
        is JSONArray -> JSONArray().also { out ->
            (0 until v.length()).forEach { i -> fill(v.opt(i), values)?.takeIf { it != Unit }?.let { out.put(it) } }
        }
        is String -> {
            val whole = WHOLE.find(v)?.groupValues?.get(1)
            when {
                whole != null && values.containsKey(whole) -> values[whole] ?: Unit
                else -> PART.replace(v) { m -> values[m.groupValues[1]]?.toString() ?: m.value }
            }
        }
        else -> v
    }
}
