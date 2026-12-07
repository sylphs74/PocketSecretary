package io.github.sylphs74.pocketsecretary.connect

import android.net.Uri
import io.github.sylphs74.pocketsecretary.net.Http
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * リモート MCP サーバー（Streamable HTTP）への連携。
 * initialize → tools/list で操作の一覧を取り、tools/call で実行する。
 * 認証は、固定のヘッダー（例: Authorization: Bearer ...）か、MCP 標準の OAuth（認可サーバーの自動検出・クライアントの自動登録・PKCE）。
 */
class McpConnector(
    override val id: String,
    override val name: String,
    val url: String,
    private val store: ConnectorStore,
    private val cache: (List<Operation>) -> Unit,
    cached: List<Operation>,
) : Connector {
    override val description: String get() = "MCP サーバー（$url）"
    override val source = "mcp"

    private var tools: List<Operation> = cached
    private var sessionId: String? = null
    private var initialized = false
    private var nextId = 1
    private val lock = Mutex()

    override fun operations() = tools

    /** サーバーが initialize で返した説明（どんなときに使うサーバーか）。AI に渡す。 */
    val instructions: String get() = store.setting(id, "instructions")

    override fun settings() = listOf(
        SettingField("headers", "追加のヘッダー（1 行に 1 つ「名前: 値」）", secret = true, hint = "例: Authorization: Bearer xxxxx"),
    )

    /** OAuth が必要なサーバーなら、検出した認可サーバーへのログイン。 */
    val oauth: OAuth2?
        get() {
            val authorize = store.setting(id, "oauthAuthorize")
            if (authorize.isBlank()) return null
            return OAuth2(
                connectorId = id,
                store = store,
                authorizeUrl = authorize,
                tokenUrl = store.setting(id, "oauthToken"),
                scopes = store.setting(id, "oauthScopes").split(' ').filter { it.isNotBlank() },
                clientId = { store.setting(id, "oauthClientId") },
                extraParams = mapOf("resource" to url),
            )
        }

    override fun status(): ConnectorStatus = when {
        oauth?.loggedIn() == false -> ConnectorStatus.NeedsLogin()
        tools.isEmpty() -> ConnectorStatus.NeedsSetup("「操作を取得」を押してください")
        else -> ConnectorStatus.Ready
    }

    private suspend fun headers(): Map<String, String> {
        val h = linkedMapOf(
            "Accept" to "application/json, text/event-stream",
            "MCP-Protocol-Version" to PROTOCOL,
        )
        store.setting(id, "headers").lines().forEach { line ->
            val i = line.indexOf(':')
            if (i > 0) h[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }
        sessionId?.let { h["Mcp-Session-Id"] = it }
        oauth?.takeIf { it.loggedIn() }?.let { h["Authorization"] = "Bearer " + it.accessToken() }
        return h
    }

    /**
     * 401 が返ったら、MCP 標準の手順で認可サーバーを探し、PocketSecretary をクライアントとして自動登録する。
     * （保護リソースのメタデータ → 認可サーバーのメタデータ → 動的クライアント登録）
     */
    private suspend fun discoverAuth(wwwAuthenticate: String?) {
        if (store.setting(id, "oauthAuthorize").isNotBlank() && store.setting(id, "oauthClientId").isNotBlank()) return
        val origin = Uri.parse(url).let { "${it.scheme}://${it.authority}" }
        val resourceMeta = Regex("resource_metadata=\"([^\"]+)\"").find(wwwAuthenticate.orEmpty())?.groupValues?.get(1)
            ?: "$origin/.well-known/oauth-protected-resource"
        val rm = runCatching { JSONObject(Http.request("GET", resourceMeta).text) }.getOrNull()
        val issuer = rm?.optJSONArray("authorization_servers").strings().firstOrNull() ?: origin
        val scopes = rm?.optJSONArray("scopes_supported").strings().orEmpty()
        val asBase = issuer.trimEnd('/')
        val asUri = Uri.parse(asBase)
        // パス付きの発行者は .well-known をホスト直下に挟む形も試す
        val candidates = listOf(
            "${asUri.scheme}://${asUri.authority}/.well-known/oauth-authorization-server${asUri.path.orEmpty()}",
            "$asBase/.well-known/oauth-authorization-server",
            "$asBase/.well-known/openid-configuration",
        ).distinct()
        val meta = candidates.firstNotNullOfOrNull { u ->
            runCatching { Http.request("GET", u).takeIf { it.ok }?.let { JSONObject(it.text) } }.getOrNull()
        } ?: throw IOException("認可サーバーの情報を取得できませんでした")
        val reg = meta.optString("registration_endpoint")
        if (reg.isBlank()) throw IOException("このサーバーは自動登録に対応していません（ヘッダーにトークンを設定してください）")
        val body = JSONObject()
            .put("client_name", "PocketSecretary")
            .put("redirect_uris", JSONArray().put(OAuth2.REDIRECT_URI))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none")
        val r = Http.request("POST", reg, emptyMap(), body.toString())
        if (!r.ok) throw IOException("クライアント登録に失敗: " + Http.errorMessage(r.code, r.text))
        val clientId = JSONObject(r.text).optString("client_id")
        if (clientId.isBlank()) throw IOException("クライアント登録の応答に client_id がありません")
        store.setSetting(id, "oauthAuthorize", meta.optString("authorization_endpoint"))
        store.setSetting(id, "oauthToken", meta.optString("token_endpoint"))
        store.setSetting(id, "oauthScopes", scopes.joinToString(" "))
        store.setSetting(id, "oauthClientId", clientId)
    }

    /** JSON-RPC を 1 回送る。応答は JSON か SSE（text/event-stream）のどちらか。 */
    private suspend fun rpc(method: String, params: JSONObject?, notify: Boolean = false): JSONObject? {
        val msg = JSONObject().put("jsonrpc", "2.0").put("method", method)
        if (params != null) msg.put("params", params)
        val reqId = if (notify) null else nextId++
        reqId?.let { msg.put("id", it) }
        val res = Http.request("POST", url, headers(), msg.toString())
        res.headers["Mcp-Session-Id"]?.let { sessionId = it }
        if (res.code == 401) {
            oauth?.logout()
            discoverAuth(res.headers["WWW-Authenticate"])
            initialized = false
            throw NeedLoginException("このサーバーはログインが必要です（設定 → 連携 で「ログイン」）")
        }
        if (res.code == 404 && sessionId != null) {
            // セッションが切れたので最初からやり直す
            sessionId = null
            initialized = false
            throw IOException("MCP のセッションが切れました。もう一度お試しください")
        }
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        if (notify) return null
        val body = if (res.contentType.contains("text/event-stream")) {
            // data: 行のうち、この要求への応答を探す
            res.text.lineSequence()
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                .firstOrNull { it.opt("id")?.toString() == reqId.toString() }
                ?: throw IOException("MCP の応答を読めませんでした")
        } else {
            runCatching { JSONObject(res.text) }.getOrElse { throw IOException("MCP の応答を読めませんでした: ${res.text.take(200)}") }
        }
        body.optJSONObject("error")?.let { throw IOException("MCP エラー: ${it.optString("message")}") }
        return body.optJSONObject("result") ?: JSONObject()
    }

    private suspend fun ensureInit() {
        if (initialized) return
        val init = rpc(
            "initialize",
            JSONObject()
                .put("protocolVersion", PROTOCOL)
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "PocketSecretary").put("version", "0.1")),
        )
        // どんなときに使うサーバーかの説明を覚えておき、AI が自分から使えるようにする
        init?.let { r ->
            val info = r.optJSONObject("serverInfo")
            val text = listOf(
                info?.optString("title").orEmpty().ifBlank { info?.optString("name").orEmpty() },
                r.optString("instructions"),
            ).filter { it.isNotBlank() }.joinToString("：").take(1000)
            if (text.isNotBlank() && text != instructions) store.setSetting(id, "instructions", text)
        }
        rpc("notifications/initialized", null, notify = true)
        initialized = true
    }

    /** サーバーから操作（ツール）の一覧を取り直す。 */
    override suspend fun test(): String {
        val ops = refresh()
        return "つながりました（使える操作 ${ops.size} 個）"
    }

    suspend fun refresh(): List<Operation> = lock.withLock {
        ensureInit()
        val list = ArrayList<Operation>()
        var cursor: String? = null
        do {
            val r = rpc("tools/list", cursor?.let { JSONObject().put("cursor", it) }) ?: JSONObject()
            r.optJSONArray("tools").objects().forEach { t ->
                val schema = t.optJSONObject("inputSchema")
                val props = schema?.optJSONObject("properties")
                val required = schema?.optJSONArray("required").strings().toSet()
                val ann = t.optJSONObject("annotations")
                val readOnly = ann?.optBoolean("readOnlyHint") == true
                val name = t.optString("name")
                // 削除など取り消せない操作：サーバーが destructiveHint を明示したもの、または名前が削除を表すもの
                val destructive = !readOnly && (ann?.optBoolean("destructiveHint") == true || DeleteGate.isDestructiveName(name))
                list += Operation(
                    id = t.optString("name"),
                    description = t.optString("description").take(200),
                    params = props?.keys()?.asSequence()?.map { k ->
                        val p = props.optJSONObject(k) ?: JSONObject()
                        Param(k, p.optString("type", "string"), p.optString("description").take(100), k in required)
                    }?.toList().orEmpty(),
                    write = !readOnly,
                    destructive = destructive,
                )
            }
            cursor = r.optString("nextCursor").takeIf { it.isNotBlank() }
        } while (cursor != null)
        tools = list
        cache(list)
        list
    }

    override suspend fun call(op: String, args: JSONObject): String = lock.withLock {
        ensureInit()
        val r = try {
            rpc("tools/call", JSONObject().put("name", op).put("arguments", args))
        } catch (e: NeedLoginException) {
            throw e
        } catch (e: IOException) {
            // セッション切れなら 1 回だけ初期化からやり直す
            if (!initialized) {
                ensureInit()
                rpc("tools/call", JSONObject().put("name", op).put("arguments", args))
            } else throw e
        } ?: JSONObject()
        val text = r.optJSONArray("content").objects().joinToString("\n") { c ->
            when (c.optString("type")) {
                "text" -> c.optString("text")
                "resource" -> c.optJSONObject("resource")?.optString("text").orEmpty()
                else -> "（${c.optString("type")} の結果）"
            }
        }.ifBlank { r.optJSONObject("structuredContent")?.toString().orEmpty() }
        if (r.optBoolean("isError")) throw IOException(text.ifBlank { "MCP のツールがエラーを返しました" })
        clip(text.ifBlank { "（成功しました）" })
    }

    companion object {
        const val PROTOCOL = "2025-06-18"

        fun opsToJson(ops: List<Operation>): JSONArray = JSONArray().apply {
            ops.forEach { o ->
                put(
                    JSONObject().put("id", o.id).put("description", o.description).put("write", o.write).put("destructive", o.destructive)
                        .put("params", JSONArray().apply {
                            o.params.forEach { p -> put(JSONObject().put("name", p.name).put("type", p.type).put("description", p.description).put("required", p.required)) }
                        })
                )
            }
        }

        fun opsFromJson(a: JSONArray?): List<Operation> = a.objects().map { o ->
            Operation(
                o.optString("id"), o.optString("description"),
                o.optJSONArray("params").objects().map { Param(it.optString("name"), it.optString("type"), it.optString("description"), it.optBoolean("required")) },
                o.optBoolean("write"),
                o.optBoolean("destructive") || (o.optBoolean("write") && DeleteGate.isDestructiveName(o.optString("id"))),
            )
        }
    }
}
