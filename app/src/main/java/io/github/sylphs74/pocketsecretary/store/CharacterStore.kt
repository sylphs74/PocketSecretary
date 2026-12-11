package io.github.sylphs74.pocketsecretary.store

import android.content.Context
import android.net.Uri
import io.github.sylphs74.pocketsecretary.net.Http
import io.github.sylphs74.pocketsecretary.net.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** ストアの 1 件（Openverse の画像）。 */
data class StoreItem(
    val id: String,
    val title: String,
    val creator: String,
    val license: String,
    val url: String,
    val thumbnail: String,
    val landing: String,
    val width: Int,
    val height: Int,
    val filetype: String,
) {
    /** 出典の表示（CC0 は表示の義務はないが、どこから来た画像かを残しておく）。 */
    val credit: String
        get() = buildString {
            append(title.ifBlank { "無題" })
            if (creator.isNotBlank()) append(" / ").append(creator)
            append("（").append(licenseLabel).append("）")
            if (landing.isNotBlank()) append("\n").append(landing)
        }

    val licenseLabel: String
        get() = when (license.lowercase()) {
            "cc0" -> "CC0"
            "pdm" -> "パブリックドメイン"
            else -> license.uppercase()
        }
}

/**
 * キャラクターストア：Openverse（https://openverse.org）で、自由に使える画像（CC0・パブリックドメイン）だけを検索して取り込む。
 * API キーは不要（匿名の利用は回数に上限がある）。
 */
class CharacterStore(private val context: Context) {

    suspend fun search(query: String, page: Int = 1): List<StoreItem> {
        val q = query.trim().ifBlank { DEFAULT_QUERY }
        val url = API.toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("license", "cc0,pdm")
            .addQueryParameter("category", "illustration,digitized_artwork")
            .addQueryParameter("mature", "false")
            // API キーなしで使うときは、1 回に 20 件まで
            .addQueryParameter("page_size", PAGE_SIZE.toString())
            .addQueryParameter("page", page.toString())
            .build().toString()
        return parse(Http.getJson(url, mapOf("User-Agent" to USER_AGENT)))
    }

    /** 画像を端末に落とし、取り込みに使える Uri を返す（大きすぎる画像は断る）。 */
    suspend fun download(item: StoreItem): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "store").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000L) it.delete() }
        val ext = item.filetype.lowercase().takeIf { it in setOf("png", "jpg", "jpeg", "gif", "webp") } ?: "img"
        val file = File(dir, item.id.filter { it.isLetterOrDigit() || it == '-' } + "." + ext)
        val req = Request.Builder().url(item.url).header("User-Agent", USER_AGENT).build()
        Http.client.newCall(req).await().use { res ->
            if (!res.isSuccessful) throw IOException("画像を取得できませんでした（HTTP ${res.code}）")
            val body = res.body ?: throw IOException("画像が空でした")
            if (body.contentLength() > MAX_BYTES) throw IOException("画像が大きすぎます")
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw IOException("画像が大きすぎます")
                        out.write(buf, 0, n)
                    }
                }
            }
        }
        Uri.fromFile(file)
    }

    /** サムネイル（一覧の表示用）。 */
    suspend fun thumbnail(url: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT)
            .header("Accept", "image/webp,image/png,image/jpeg,image/gif,image/*;q=0.8").build()
        Http.client.newCall(req).await().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val body = res.body ?: throw IOException("空")
            if (body.contentLength() > 12L * 1024 * 1024) throw IOException("画像が大きすぎます")
            body.bytes()
        }
    }

    companion object {
        const val API = "https://api.openverse.org/v1/images/"
        const val DEFAULT_QUERY = "character illustration"
        const val PAGE_SIZE = 20
        private const val USER_AGENT = "PocketSecretary/2.0 (Android; +https://github.com/sylphs74/PocketSecretary)"
        private const val MAX_BYTES = 25L * 1024 * 1024

        /** Openverse の検索結果を読む（単体テスト用に公開）。CC0・パブリックドメイン以外は念のため捨てる。 */
        fun parse(json: JSONObject): List<StoreItem> {
            val arr = json.optJSONArray("results") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val license = o.optString("license")
                if (license.lowercase() !in setOf("cc0", "pdm")) return@mapNotNull null
                val url = o.optString("url")
                if (!url.startsWith("https://") && !url.startsWith("http://")) return@mapNotNull null
                StoreItem(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    creator = o.optString("creator").takeUnless { it == "null" }.orEmpty(),
                    license = license,
                    url = url,
                    // JSON の null は optString だと文字列の "null" になるので、空として扱う
                    thumbnail = o.optString("thumbnail").takeUnless { it == "null" || !it.startsWith("http") } ?: url,
                    landing = o.optString("foreign_landing_url").takeUnless { it == "null" }.orEmpty(),
                    width = o.optInt("width"),
                    height = o.optInt("height"),
                    filetype = o.optString("filetype").takeUnless { it == "null" }.orEmpty(),
                )
            }
        }
    }
}
