package io.github.sylphs74.pocketsecretary.connect

import android.content.Context
import io.github.sylphs74.pocketsecretary.net.Http
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** 連携 1 つの表示用の状態。 */
data class ConnectorInfo(val connector: Connector, val enabled: Boolean, val status: ConnectorStatus)

/** 1 回の連携呼び出しの結果。summary は会話欄に出す短い記録、text は AI に返す本文。 */
data class ToolResult(val ok: Boolean, val summary: String, val text: String)

/**
 * 連携の一覧（標準の Google・Office365、追加した JSON 仕様、MCP サーバー）を持ち、
 * AI からの呼び出し（<<ACTION {"type":"tool", ...}>>）を実行する。
 */
class Connectors(private val context: Context) {
    val store = ConnectorStore(context)
    val google = GoogleConnector(context, store)
    val office365 = Office365Connector(store)

    private val specDir = File(context.filesDir, "connectors").apply { mkdirs() }
    private val mcpFile = File(context.filesDir, "mcp_servers.json")

    private val _list = MutableStateFlow<List<ConnectorInfo>>(emptyList())
    val list: StateFlow<List<ConnectorInfo>> = _list

    private var specs: List<SpecConnector> = loadSpecs()
    private var mcps: List<McpConnector> = loadMcps()

    init {
        refreshState()
    }

    fun all(): List<Connector> = listOf<Connector>(google, office365) + specs + mcps

    fun get(id: String): Connector? = all().firstOrNull { it.id == id }

    /** OAuth2 のログインを持つ連携（ブラウザから戻ってきたときに使う）。 */
    fun oauth(id: String): OAuth2? = when (val c = get(id)) {
        is Office365Connector -> c.oauth
        is SpecConnector -> c.oauth
        is McpConnector -> c.oauth
        else -> null
    }

    fun refreshState() {
        _list.value = all().map { ConnectorInfo(it, store.isEnabled(it.id), runCatching { it.status() }.getOrDefault(ConnectorStatus.NeedsSetup("状態を確認できません"))) }
    }

    fun setEnabled(id: String, on: Boolean) {
        store.setEnabled(id, on)
        refreshState()
    }

    fun setSetting(id: String, key: String, value: String) {
        store.setSetting(id, key, value)
        refreshState()
    }

    fun logout(id: String) {
        when (val c = get(id)) {
            else -> oauth(c?.id ?: return)?.logout()
        }
        refreshState()
    }

    // ---- 追加・削除 ----

    /** JSON 仕様を追加（同じ id があれば置き換え）。 */
    fun addSpec(text: String): SpecConnector {
        val j = SpecConnector.parse(text)
        if (mcps.any { it.id == j.getString("id") }) throw IOException("id「${j.getString("id")}」は MCP サーバーで使っています")
        File(specDir, j.getString("id") + ".json").writeText(j.toString(2))
        specs = loadSpecs()
        refreshState()
        return specs.first { it.id == j.getString("id") }
    }

    suspend fun addSpecFromUrl(url: String): SpecConnector {
        val res = Http.request("GET", url.trim())
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        return addSpec(res.text)
    }

    /** MCP サーバーを追加し、操作の一覧を取得する。 */
    suspend fun addMcp(name: String, url: String, headers: String): McpConnector {
        val u = url.trim()
        if (!u.startsWith("https://") && !u.startsWith("http://")) throw IOException("URL は https:// から始めてください")
        val base = "mcp-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "server" }.take(30)
        var id = base
        var n = 2
        while (get(id) != null) id = base + "-" + n++
        store.setSetting(id, "headers", headers)
        val c = McpConnector(id, name.ifBlank { u }, u, store, { saveMcps() }, emptyList())
        mcps = mcps + c
        saveMcps()
        try {
            c.refresh()
        } catch (e: NeedLoginException) {
            // OAuth が必要なサーバー。追加はできているので、連携画面からログインしてもらう
        } finally {
            refreshState()
        }
        return c
    }

    /** マーケットプレースから選んだ MCP サーバーを追加する（values は必要なヘッダー・URL 変数の入力）。 */
    val market = McpMarketplace(context)

    suspend fun installFromMarket(m: MarketServer, values: Map<String, String>): McpConnector {
        var u = m.url
        m.variables.forEach { v -> u = u.replace("{${v.name}}", values[v.name].orEmpty().ifBlank { v.default }) }
        val headers = m.headers.mapNotNull { h ->
            val v = values[h.name].orEmpty().ifBlank { h.default }
            if (v.isBlank()) null else "${h.name}: $v"
        }.joinToString("\n")
        return addMcp(m.title, u, headers)
    }

    suspend fun refreshMcp(id: String) {
        (get(id) as? McpConnector)?.refresh()
        refreshState()
    }

    fun remove(id: String) {
        val c = get(id) ?: return
        when (c) {
            is SpecConnector -> File(specDir, "$id.json").delete().also { specs = loadSpecs() }
            is McpConnector -> { mcps = mcps.filterNot { it.id == id }; saveMcps() }
            else -> return // 標準の連携は削除しない（無効にはできる）
        }
        store.clear(id)
        refreshState()
    }

    private fun loadSpecs(): List<SpecConnector> = specDir.listFiles { f -> f.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .mapNotNull { f -> runCatching { SpecConnector(SpecConnector.parse(f.readText()), store) }.getOrNull() }

    private fun loadMcps(): List<McpConnector> = runCatching {
        JSONArray(mcpFile.readText()).objects().map { o ->
            McpConnector(
                o.getString("id"), o.optString("name"), o.getString("url"), store, { saveMcps() },
                McpConnector.opsFromJson(o.optJSONArray("tools")),
            )
        }
    }.getOrDefault(emptyList())

    private fun saveMcps() {
        val arr = JSONArray()
        mcps.forEach { m ->
            arr.put(JSONObject().put("id", m.id).put("name", m.name).put("url", m.url).put("tools", McpConnector.opsToJson(m.operations())))
        }
        mcpFile.writeText(arr.toString())
    }

    // ---- AI から使う ----

    /** 使える連携（有効でログイン済み）。 */
    fun ready(): List<Connector> = all().filter { store.isEnabled(it.id) && runCatching { it.status() }.getOrNull() == ConnectorStatus.Ready }

    /** 削除の操作の見張り（ユーザーの確認の返事を挟んだときだけ実行する）。 */
    private val deleteGate = DeleteGate()

    /** ユーザーが会話で発言した（削除の確認の返事になりうる）。 */
    fun userSpoke() = deleteGate.userSpoke()

    /** AI に渡す、使える連携と操作の一覧。 */
    fun prompt(): String {
        val cs = ready()
        if (cs.isEmpty()) return ""
        return buildString {
            appendLine("外部サービスとの連携（ユーザーの代わりに情報を取得・作成・削除できる）。使うときは返答に次の形式で書く（結果は次の発言で届くので、届いてから答える）:")
            appendLine("<<ACTION {\"type\":\"tool\",\"connector\":\"google\",\"op\":\"mail_search\",\"args\":{\"query\":\"is:unread\"}}>>")
            appendLine("- ユーザーの頼みや質問に、下の連携の操作で調べたり実行したりできるものがあれば、連携やサーバーの名前を言われなくても自分から使う。")
            appendLine("  MCP サーバーも同じで、操作の説明を読んで頼みに合うものを選ぶ。使える操作があるのに「分かりません」「できません」と答えたり、推測で答えたりしない。")
            appendLine("- 1 回の返答で複数の操作を書いてよい。結果を見て、必要なら続けて操作する。")
            appendLine("- 説明に【削除】とある操作は、ユーザーが削除を頼んだときだけ使う。まず一覧の操作で対象とその id を確かめ、件名・日時・名前などを示して「削除してよいですか」とユーザーに確認する。")
            appendLine("  ユーザーが承諾したら、次の返答で同じ操作に \"confirmed\":true を付けて実行する（ユーザーの返事の前に実行しようとしても、アプリが止める）。")
            appendLine("- メールは下書きまで（送信はしない）。予定・連絡先・タスクの作成は確認なしで実行してよい。")
            appendLine("- 日時は端末のタイムゾーンで YYYY-MM-DDTHH:MM。")
            cs.forEach { c ->
                appendLine("【${c.id}】${c.name}${if (c is McpConnector) "（MCP サーバー）" else ""}")
                (c as? McpConnector)?.instructions?.takeIf { it.isNotBlank() }?.let { appendLine("  このサーバーについて: ${it.replace('\n', ' ').take(400)}") }
                c.operations().forEach { o ->
                    val ps = o.params.joinToString(", ") { p -> p.name + (if (p.required) "" else "?") }
                    appendLine("  - ${o.id}($ps): ${if (o.destructive) "【削除】" else ""}${o.description.replace('\n', ' ').take(200)}")
                }
            }
        }
    }

    /** いま使えない連携とその理由（定期実行で「確認できなかった」と正しく報告するため）。 */
    fun unavailablePrompt(): String {
        val lines = all().filter { store.isEnabled(it.id) }.mapNotNull { c ->
            val st = runCatching { c.status() }.getOrNull()
            val reason = when (st) {
                is ConnectorStatus.NeedsLogin -> st.reason
                is ConnectorStatus.NeedsSetup -> st.reason
                else -> (c as? GoogleConnector)?.let { g -> g.scopeText().takeIf { "×" in it }?.let { "一部のみ使える（$it）" } }
            } ?: return@mapNotNull null
            "- ${c.name}: $reason（設定 → 外部サービス連携）"
        }
        if (lines.isEmpty()) return ""
        return "使えない・一部だけ使える連携:\n" + lines.joinToString("\n")
    }

    /** 接続確認（OK なら説明、NG なら例外）。 */
    suspend fun test(id: String): String {
        val c = get(id) ?: throw IOException("連携が見つかりません")
        return try {
            c.test()
        } finally {
            refreshState()
        }
    }

    /** AI の操作指示を実行する。 */
    suspend fun run(action: JSONObject): ToolResult {
        val cid = action.optString("connector")
        val op = action.optString("op")
        val args = action.optJSONObject("args") ?: JSONObject()
        val c = get(cid) ?: return ToolResult(false, "連携「$cid」はありません", "エラー: 連携 $cid はありません")
        if (!store.isEnabled(cid)) return ToolResult(false, "${c.name} は無効です", "エラー: ${c.name} は無効にされています")
        val operation = c.operations().firstOrNull { it.id == op }
        val label = "${c.name.substringBefore("（")} / ${operation?.description?.substringBefore("（") ?: op}"
        // 削除は、ユーザーの確認の返事を挟んだときだけ実行する
        val callArgs = if (operation?.destructive == true) {
            val flat = args.keys().asSequence().associateWith { k -> args.opt(k)?.toString().orEmpty() }
            val confirmed = args.optBoolean("confirmed")
            if (!deleteGate.allow(DeleteGate.key(cid, op, flat), confirmed)) {
                return ToolResult(
                    true, "$label（削除の確認待ち）",
                    "[$cid.$op] まだ削除していません。削除にはユーザーの確認が必要です。対象（件名・日時・名前など）をユーザーに示して「削除してよいですか」と聞き、" +
                        "ユーザーが承諾したら、次の返答で同じ操作・同じ引数に \"confirmed\":true を付けて実行してください。",
                )
            }
            JSONObject(args.toString()).apply { remove("confirmed") }
        } else args
        return try {
            val text = c.call(op, callArgs)
            ToolResult(true, label, "[$cid.$op の結果]\n$text")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: NeedLoginException) {
            refreshState()
            ToolResult(false, "$label: ${e.message}", "[$cid.$op] ログインが必要: ${e.message}（ユーザーに再ログインを頼む）")
        } catch (e: Exception) {
            ToolResult(false, "$label: 失敗（${e.message}）", "[$cid.$op] エラー: ${e.message}")
        }
    }
}
