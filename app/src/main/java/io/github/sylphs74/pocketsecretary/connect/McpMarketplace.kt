package io.github.sylphs74.pocketsecretary.connect

import android.content.Context
import android.net.Uri
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import java.io.IOException

/** マーケットプレース（MCP Registry）に載っているリモート MCP サーバー。 */
data class MarketServer(
    val name: String,
    val title: String,
    val description: String,
    val version: String,
    val url: String,
    val website: String,
    /** 接続に必要なヘッダー（API キーなど） */
    val headers: List<MarketInput>,
    /** URL の {変数} */
    val variables: List<MarketInput>,
)

data class MarketInput(val name: String, val description: String, val required: Boolean, val secret: Boolean, val default: String = "")

/**
 * MCP Registry API（公式: registry.modelcontextprotocol.io。同じ API のサブレジストリも追加可）から
 * リモート MCP サーバーを検索する。PocketSecretary が使える Streamable HTTP のサーバーだけを返す。
 */
class McpMarketplace(context: Context) {
    private val prefs = context.getSharedPreferences("mcp_registries", Context.MODE_PRIVATE)

    fun registries(): List<String> =
        (listOf(OFFICIAL) + prefs.getStringSet("extra", emptySet()).orEmpty().sorted()).distinct()

    fun addRegistry(url: String) {
        val u = url.trim().trimEnd('/')
        if (!u.startsWith("https://")) throw IOException("https:// から始まる URL を入力してください")
        prefs.edit().putStringSet("extra", prefs.getStringSet("extra", emptySet()).orEmpty() + u).apply()
    }

    fun removeRegistry(url: String) {
        prefs.edit().putStringSet("extra", prefs.getStringSet("extra", emptySet()).orEmpty() - url).apply()
    }

    /** 検索する。戻り値は（結果, 次のページのカーソル）。 */
    suspend fun search(registry: String, query: String, cursor: String? = null): Pair<List<MarketServer>, String?> {
        val url = Uri.parse("${registry.trimEnd('/')}/v0/servers").buildUpon()
            .appendQueryParameter("limit", "50")
            .appendQueryParameter("version", "latest")
            .apply {
                if (query.isNotBlank()) appendQueryParameter("search", query.trim())
                cursor?.let { appendQueryParameter("cursor", it) }
            }
            .build().toString()
        val res = Http.request("GET", url, mapOf("Accept" to "application/json"))
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        val root = org.json.JSONObject(res.text)
        val items = root.optJSONArray("servers").objects().mapNotNull { entry ->
            // 新しい形式は { server: {...}, _meta: {...} }、古い形式は server の中身がそのまま
            val s = entry.optJSONObject("server") ?: entry
            val status = entry.optJSONObject("_meta")?.optJSONObject("io.modelcontextprotocol.registry/official")?.optString("status")
            if (status != null && status.isNotBlank() && status != "active") return@mapNotNull null
            val remote = s.optJSONArray("remotes").objects().firstOrNull { it.optString("type") == "streamable-http" }
                ?: return@mapNotNull null
            MarketServer(
                name = s.optString("name"),
                title = s.optString("title").ifBlank { s.optString("name").substringAfterLast('/') },
                description = s.optString("description"),
                version = s.optString("version"),
                url = remote.optString("url"),
                website = s.optString("websiteUrl").ifBlank { s.optJSONObject("repository")?.optString("url").orEmpty() },
                headers = remote.optJSONArray("headers").inputs(),
                variables = remote.optJSONObject("variables")?.let { v ->
                    v.keys().asSequence().map { k ->
                        val o = v.optJSONObject(k) ?: org.json.JSONObject()
                        MarketInput(k, o.optString("description"), o.optBoolean("isRequired", true), o.optBoolean("isSecret"), o.optString("default"))
                    }.toList()
                }.orEmpty(),
            )
        }.distinctBy { it.url }
        val next = root.optJSONObject("metadata")?.optString("nextCursor")?.takeIf { it.isNotBlank() }
        return items to next
    }

    private fun JSONArray?.inputs(): List<MarketInput> = objects().map {
        MarketInput(it.optString("name"), it.optString("description"), it.optBoolean("isRequired"), it.optBoolean("isSecret"), it.optString("value"))
    }.filter { it.name.isNotBlank() }

    companion object {
        const val OFFICIAL = "https://registry.modelcontextprotocol.io"
    }
}
