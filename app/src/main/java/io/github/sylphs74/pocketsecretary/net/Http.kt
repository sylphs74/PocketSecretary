package io.github.sylphs74.pocketsecretary.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES) // LLM の長い生成に備える
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val JSON = "application/json; charset=utf-8".toMediaType()

    class ApiException(val code: Int, message: String) : IOException(message)

    suspend fun postJson(url: String, body: JSONObject, headers: Map<String, String> = emptyMap()): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
            headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).await().use { res -> parse(res) }
        }

    suspend fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url).get()
            headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).await().use { res -> parse(res) }
        }

    /** multipart/form-data で送り、JSON を受け取る（画像編集・文字起こし用）。 */
    suspend fun postMultipart(url: String, body: okhttp3.MultipartBody, headers: Map<String, String> = emptyMap()): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url).post(body)
            headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).await().use { res -> parse(res) }
        }

    /** JSON を送り、バイト列（音声など）を受け取る。 */
    suspend fun postJsonForBytes(url: String, body: JSONObject, headers: Map<String, String> = emptyMap()): ByteArray =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
            headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).await().use { res ->
                if (!res.isSuccessful) parse(res) // 例外を投げる
                res.body?.bytes() ?: throw IOException("空のレスポンスです")
            }
        }

    /** 生のレスポンス（連携の実行用）。 */
    class Raw(val code: Int, val contentType: String, val headers: okhttp3.Headers, val text: String) {
        val ok: Boolean get() = code in 200..299
    }

    /** 任意のメソッドで送り、本文をそのまま受け取る（エラーでも例外にしない）。 */
    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        contentType: String = "application/json; charset=utf-8",
    ): Raw = withContext(Dispatchers.IO) {
        val m = method.uppercase()
        val rb = when {
            body != null -> body.toRequestBody(contentType.toMediaType())
            m == "POST" || m == "PUT" || m == "PATCH" -> "".toRequestBody(contentType.toMediaType())
            else -> null
        }
        val req = Request.Builder().url(url).method(m, rb)
        headers.forEach { (k, v) -> req.header(k, v) }
        client.newCall(req.build()).await().use { res ->
            Raw(res.code, res.header("Content-Type").orEmpty(), res.headers, res.body?.string().orEmpty())
        }
    }

    /** application/x-www-form-urlencoded で送り、JSON を受け取る（OAuth のトークン取得用）。 */
    suspend fun postForm(url: String, fields: Map<String, String>, headers: Map<String, String> = emptyMap()): JSONObject =
        withContext(Dispatchers.IO) {
            val form = okhttp3.FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
            val req = Request.Builder().url(url).post(form)
            headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).await().use { res -> parse(res) }
        }

    /** エラー本文から読みやすいメッセージを取り出す。 */
    fun errorMessage(code: Int, text: String): String {
        val msg = runCatching {
            val j = JSONObject(text)
            j.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: j.optString("error_description").takeIf { it.isNotBlank() }
                ?: j.optString("message").takeIf { it.isNotBlank() }
                ?: j.optString("error").takeIf { it.isNotBlank() }
        }.getOrNull() ?: text.take(300)
        val type = runCatching { JSONObject(text).optJSONObject("error")?.let { it.optString("code").ifBlank { it.optString("type") } } }.getOrNull().orEmpty()
        // よくある原因は、日本語で何をすればよいかを先に書く（元の説明も残す）
        val hint = when {
            code == 429 && (type == "insufficient_quota" || msg.contains("credit", true) || msg.contains("quota", true)) ->
                "AI のサービスのクレジット（残高）が足りません。サービスの請求（Billing）の画面でクレジットを追加してください。"
            code == 429 -> "AI のサービスへの送信が多すぎます。少し待ってからもう一度試してください。"
            code == 401 -> "API キーが正しくないか、無効になっています。設定の API キーを確認してください。"
            code == 403 -> "この API キーでは使えません（権限・地域・モデルの利用許可を確認してください）。"
            else -> ""
        }
        return (if (hint.isNotEmpty()) "$hint（" else "") + "HTTP $code: $msg" + (if (hint.isNotEmpty()) "）" else "")
    }

    private fun parse(res: Response): JSONObject {
        val text = res.body?.string().orEmpty()
        if (!res.isSuccessful) {
            val msg = runCatching {
                val j = JSONObject(text)
                j.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: j.optString("message").takeIf { it.isNotBlank() }
                    ?: j.optString("error").takeIf { it.isNotBlank() }
            }.getOrNull() ?: text.take(300)
            throw ApiException(res.code, "HTTP ${res.code}: $msg")
        }
        return runCatching { JSONObject(text) }.getOrElse { throw IOException("JSON を解釈できません: ${text.take(200)}") }
    }
}

/** キャンセル可能な OkHttp 呼び出し。 */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
