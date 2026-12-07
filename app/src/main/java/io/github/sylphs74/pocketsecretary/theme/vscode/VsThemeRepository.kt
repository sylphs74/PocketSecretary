package io.github.sylphs74.pocketsecretary.theme.vscode

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.sylphs74.pocketsecretary.net.Http
import io.github.sylphs74.pocketsecretary.net.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class OvsxEntry(
    val namespace: String,
    val name: String,
    val displayName: String,
    val description: String,
    val version: String,
    val downloads: Long,
    val downloadUrl: String?,
    val detailUrl: String,
) {
    val id: String get() = "$namespace.$name"
}

/**
 * Open VSX Registry（Eclipse Foundation 運営の VS Code 拡張機能レジストリ）からテーマを探して取り込む。
 * VS Code Marketplace は利用規約上 VS Code 系製品以外からの利用が認められていないため使わない。
 * Marketplace のテーマは、ブラウザで .vsix をダウンロードして「ファイルから取り込む」で使える。
 */
class OpenVsxClient {
    private val base = "https://open-vsx.org/api"

    suspend fun search(query: String, offset: Int = 0, size: Int = 30): List<OvsxEntry> {
        val url = "$base/-/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query.trim())
            .addQueryParameter("category", "Themes")
            .addQueryParameter("sortBy", if (query.isBlank()) "downloadCount" else "relevance")
            .addQueryParameter("sortOrder", "desc")
            .addQueryParameter("size", size.toString())
            .addQueryParameter("offset", offset.toString())
            .build().toString()
        val res = Http.getJson(url)
        val arr = res.optJSONArray("extensions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::entry) }
    }

    private fun entry(o: JSONObject): OvsxEntry? {
        val ns = o.optString("namespace").ifBlank { return null }
        val name = o.optString("name").ifBlank { return null }
        return OvsxEntry(
            namespace = ns,
            name = name,
            displayName = o.optString("displayName").ifBlank { name },
            description = o.optString("description"),
            version = o.optString("version"),
            downloads = o.optLong("downloadCount"),
            downloadUrl = o.optJSONObject("files")?.optString("download")?.takeIf { it.startsWith("http") },
            detailUrl = o.optString("url").ifBlank { "$base/$ns/$name" },
        )
    }

    suspend fun downloadVsix(e: OvsxEntry): ByteArray = withContext(Dispatchers.IO) {
        val url = e.downloadUrl ?: Http.getJson(e.detailUrl).optJSONObject("files")?.optString("download")
            ?.takeIf { it.startsWith("http") } ?: throw IOException("ダウンロード URL が見つかりません")
        Http.client.newCall(Request.Builder().url(url).build()).await().use { res ->
            if (!res.isSuccessful) throw IOException("ダウンロードに失敗しました (HTTP ${res.code})")
            val body = res.body ?: throw IOException("空のレスポンスです")
            if (body.contentLength() > MAX_BYTES) throw IOException("ファイルが大きすぎます")
            body.bytes().also { if (it.size > MAX_BYTES) throw IOException("ファイルが大きすぎます") }
        }
    }

    companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
    }
}

/** 取り込んだ VS Code テーマ（変換済みの配色）を保存する。 */
class VsThemeRepository(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "vscode-themes").apply { mkdirs() }

    private val _themes = MutableStateFlow(scan())
    val themes: StateFlow<List<VsTheme>> = _themes

    private fun scan(): List<VsTheme> =
        dir.listFiles { f -> f.extension == "json" }.orEmpty()
            .mapNotNull { f -> runCatching { VsTheme.fromMap(Jsonc.parseObject(f.readText())) }.getOrNull() }
            .sortedWith(compareBy({ it.extension.lowercase() }, { it.label.lowercase() }))

    fun get(id: String): VsTheme? = _themes.value.firstOrNull { it.id == id }

    private fun save(themes: List<VsTheme>) {
        for (t in themes) File(dir, "${t.id}.json").writeText(Jsonc.stringify(t.toMap()))
        _themes.value = scan()
    }

    suspend fun installVsix(bytes: ByteArray, name: String = ""): List<VsTheme> = withContext(Dispatchers.Default) {
        VsixReader.readVsix(bytes, name).also { withContext(Dispatchers.IO) { save(it) } }
    }

    /** 端末のファイル（.vsix、テーマの .json、TextMate の .tmTheme）から取り込む。 */
    suspend fun importFile(uri: Uri): List<VsTheme> = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = "theme"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
        val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("ファイルを開けませんでした")
        val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        val themes = when {
            isZip -> VsixReader.readVsix(bytes, name.substringBeforeLast('.'))
            VsixReader.isThemeSource(name) ->
                listOf(VsixReader.readThemeFile(String(bytes, Charsets.UTF_8), name))
            else -> throw IOException(".vsix か テーマの .json・.tmTheme を選んでください")
        }
        save(themes)
        themes
    }

    fun delete(t: VsTheme) {
        File(dir, "${t.id}.json").delete()
        _themes.value = scan()
    }
}
