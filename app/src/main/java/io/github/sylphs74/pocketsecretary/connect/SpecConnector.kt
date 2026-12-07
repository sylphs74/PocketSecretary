package io.github.sylphs74.pocketsecretary.connect

import android.net.Uri
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 独自 JSON 仕様（pocketsecretary-connector/1）で書かれた REST API の連携。
 * 仕様の書き方は docs/CONNECTOR_SPEC.md を参照。
 */
class SpecConnector(private val spec: JSONObject, private val store: ConnectorStore) : Connector {

    override val id: String = spec.getString("id")
    override val name: String = spec.optString("name").ifBlank { id }
    override val description: String = spec.optString("description")
    override val source = "spec"

    private val baseUrl = spec.optString("baseUrl").trimEnd('/')
    private val auth = spec.optJSONObject("auth") ?: JSONObject().put("type", "none")
    private val authType = auth.optString("type", "none")
    private val defaultHeaders = spec.optJSONObject("headers") ?: JSONObject()

    private val fields: List<SettingField> = spec.optJSONArray("settings").objects().map {
        SettingField(it.optString("key"), it.optString("label").ifBlank { it.optString("key") }, it.optBoolean("secret"), it.optString("hint"))
    }

    private val ops: List<JSONObject> = spec.optJSONArray("operations").objects()

    val oauth: OAuth2? = if (authType == "oauth2") OAuth2(
        connectorId = id,
        store = store,
        authorizeUrl = auth.optString("authorizeUrl"),
        tokenUrl = auth.optString("tokenUrl"),
        scopes = auth.optJSONArray("scopes").strings(),
        clientId = { store.setting(id, auth.optString("clientIdSetting", "clientId")) },
        clientSecret = { store.setting(id, auth.optString("clientSecretSetting", "clientSecret")) },
        extraParams = auth.optJSONObject("extraParams")?.let { e -> e.keys().asSequence().associateWith { e.optString(it) } }.orEmpty(),
    ) else null

    override fun settings() = fields

    override fun operations(): List<Operation> = ops.map { o ->
        val params = o.optJSONObject("params")
        Operation(
            id = o.optString("id"),
            description = o.optString("description"),
            params = params?.keys()?.asSequence()?.map { k ->
                val p = params.optJSONObject(k) ?: JSONObject()
                Param(k, p.optString("type", "string"), p.optString("description"), p.optBoolean("required"))
            }?.toList().orEmpty(),
            write = o.optString("method", "GET").uppercase() != "GET",
        )
    }

    override fun status(): ConnectorStatus {
        val missing = fields.filter { f -> store.setting(id, f.key).isBlank() && !optionalSetting(f.key) }
        if (missing.isNotEmpty()) return ConnectorStatus.NeedsSetup("「${missing.first().label}」を設定してください")
        if (oauth != null && !oauth.loggedIn()) return ConnectorStatus.NeedsLogin()
        return ConnectorStatus.Ready
    }

    private fun optionalSetting(key: String) =
        spec.optJSONArray("settings").objects().firstOrNull { it.optString("key") == key }?.optBoolean("optional") == true

    override suspend fun call(op: String, args: JSONObject): String {
        val o = ops.firstOrNull { it.optString("id") == op } ?: throw IOException("「$name」に操作 $op はありません")
        val method = o.optString("method", "GET").uppercase()
        if (method == "DELETE") throw IOException("削除の操作は実行しません")
        // 必須の引数
        o.optJSONObject("params")?.let { p ->
            p.keys().forEach { k -> if (p.optJSONObject(k)?.optBoolean("required") == true && !args.has(k)) throw IOException("引数 $k が必要です") }
        }
        val vars = Vars(args, id, store)

        val url = Uri.parse(baseUrl + Template.string(o.optString("path"), vars, encode = true)).buildUpon()
        o.optJSONObject("query")?.let { q ->
            q.keys().forEach { k ->
                val v = Template.string(q.optString(k), vars)
                if (v.isNotEmpty()) url.appendQueryParameter(k, v)
            }
        }
        val headers = HashMap<String, String>()
        defaultHeaders.keys().forEach { k -> headers[k] = Template.string(defaultHeaders.optString(k), vars) }
        o.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = Template.string(h.optString(k), vars) } }

        // 認証
        when (authType) {
            "api_key" -> {
                val key = store.setting(id, auth.optString("setting", "apiKey"))
                if (auth.optString("in", "header") == "query") url.appendQueryParameter(auth.optString("name", "api_key"), key)
                else headers[auth.optString("name", "X-API-Key")] = auth.optString("prefix") + key
            }
            "bearer" -> headers["Authorization"] = "Bearer " + store.setting(id, auth.optString("setting", "token"))
            "oauth2" -> headers["Authorization"] = "Bearer " + (oauth?.accessToken() ?: "")
        }

        val body = when (val b = o.opt("body")) {
            null, JSONObject.NULL -> null
            is JSONObject, is JSONArray -> Template.json(b, vars).toString()
            else -> Template.string(b.toString(), vars)
        }
        val res = Http.request(method, url.build().toString(), headers, body, o.optString("contentType", "application/json; charset=utf-8"))
        if (!res.ok) {
            if (res.code == 401 && oauth != null) oauth.logout()
            throw IOException(Http.errorMessage(res.code, res.text))
        }
        return format(res.text, o.optJSONObject("result"))
    }

    /** 結果を必要な部分だけに絞る（select: "a.b.0"、fields: 残す項目）。 */
    private fun format(text: String, rule: JSONObject?): String {
        val max = rule?.optInt("maxChars", 4000) ?: 4000
        var value: Any? = runCatching { if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text) }.getOrNull()
            ?: return clip(text.ifBlank { "（成功しました）" }, max)
        rule?.optString("select")?.takeIf { it.isNotBlank() }?.split('.')?.forEach { part ->
            value = when (val v = value) {
                is JSONObject -> v.opt(part)
                is JSONArray -> part.toIntOrNull()?.let { v.opt(it) }
                else -> null
            }
        }
        val keep = rule?.optJSONArray("fields").strings()
        if (keep.isNotEmpty()) {
            fun pick(o: JSONObject) = JSONObject().apply { keep.forEach { k -> if (o.has(k)) put(k, o.get(k)) } }
            value = when (val v = value) {
                is JSONArray -> JSONArray().apply { for (i in 0 until v.length()) v.optJSONObject(i)?.let { put(pick(it)) } }
                is JSONObject -> pick(v)
                else -> v
            }
        }
        return clip(value?.toString() ?: "（結果なし）", max)
    }

    companion object {
        const val SPEC_VERSION = "pocketsecretary-connector/1"

        /** 受け付ける仕様の名前（以前の名前も読めるように）。 */
        private val ACCEPTED_SPECS = setOf(
            SPEC_VERSION,
        )

        /** 仕様を読み込み、明らかな誤りがあれば理由を投げる。 */
        fun parse(text: String): JSONObject {
            val j = runCatching { JSONObject(text) }.getOrElse { throw IOException("JSON として読めません: ${it.message}") }
            if (j.optString("spec") !in ACCEPTED_SPECS) throw IOException("spec に \"$SPEC_VERSION\" を指定してください")
            val id = j.optString("id")
            if (!Regex("[a-z0-9][a-z0-9_-]{1,39}").matches(id)) throw IOException("id は半角英小文字・数字・-_ の 2〜40 文字にしてください")
            if (id == "google" || id == "office365") throw IOException("id「$id」は標準の連携で使っています")
            if (!j.optString("baseUrl").startsWith("https://") && !j.optString("baseUrl").startsWith("http://")) throw IOException("baseUrl を指定してください")
            val ops = j.optJSONArray("operations")
            if (ops == null || ops.length() == 0) throw IOException("operations が空です")
            for (o in ops.objects()) {
                if (o.optString("id").isBlank()) throw IOException("id の無い操作があります")
                if (o.optString("method", "GET").uppercase() !in setOf("GET", "POST", "PUT", "PATCH")) {
                    throw IOException("操作 ${o.optString("id")}: method は GET / POST / PUT / PATCH のいずれか（削除は扱いません）")
                }
            }
            val type = j.optJSONObject("auth")?.optString("type", "none") ?: "none"
            if (type !in setOf("none", "api_key", "bearer", "oauth2")) throw IOException("auth.type は none / api_key / bearer / oauth2 のいずれかです")
            return j
        }
    }
}

/** テンプレートの値（AI の引数 → 設定 → 組み込みの値 の順に探す）。 */
internal class Vars(private val args: JSONObject, private val connector: String, private val store: ConnectorStore) {
    fun raw(name: String): Any? = when {
        args.has(name) -> args.get(name)
        name == "today" -> LocalDate.now().toString()
        name == "now" -> OffsetDateTime.now().withNano(0).toString()
        else -> store.setting(connector, name).takeIf { it.isNotBlank() }
    }
}

/** {name} / {name|既定値} の置き換え。 */
internal object Template {
    private val RE = Regex("\\{([A-Za-z0-9_]+)(?:\\|([^}]*))?}")

    fun string(t: String, vars: Vars, encode: Boolean = false): String = RE.replace(t) { m ->
        val v = vars.raw(m.groupValues[1])?.toString() ?: m.groupValues[2]
        if (encode) Uri.encode(v) else v
    }

    /** JSON の本文。値が "{name}" だけなら型を保ったまま入れ、値が無ければその項目を省く。 */
    fun json(t: Any, vars: Vars): Any = when (t) {
        is JSONObject -> JSONObject().apply {
            t.keys().forEach { k ->
                val v = t.get(k)
                val whole = (v as? String)?.let { RE.matchEntire(it) }
                if (whole != null) {
                    val raw = vars.raw(whole.groupValues[1]) ?: whole.groups[2]?.value
                    if (raw != null) put(k, raw)
                } else put(k, json(v, vars))
            }
        }
        is JSONArray -> JSONArray().apply { for (i in 0 until t.length()) put(json(t.get(i), vars)) }
        is String -> string(t, vars)
        else -> t
    }
}

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
