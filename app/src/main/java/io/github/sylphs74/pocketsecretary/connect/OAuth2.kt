package io.github.sylphs74.pocketsecretary.connect

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.net.Http
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * OAuth 2.0 認可コード＋PKCE（公開クライアント）。ブラウザでログインし、
 * io.github.sylphs74.pocketsecretary://oauth2redirect に戻ってきたコードをトークンに換える。
 * トークンは ConnectorStore に暗号化して保存し、期限が近ければリフレッシュトークンで更新する。
 */
class OAuth2(
    private val connectorId: String,
    private val store: ConnectorStore,
    val authorizeUrl: String,
    val tokenUrl: String,
    val scopes: List<String>,
    private val clientId: () -> String,
    private val clientSecret: () -> String = { "" },
    private val extraParams: Map<String, String> = emptyMap(),
) {
    private val lock = Mutex()

    fun loggedIn(): Boolean = store.token(connectorId)?.optString("refresh_token").orEmpty().isNotBlank() ||
        (store.token(connectorId)?.optLong("expires_at") ?: 0L) > System.currentTimeMillis()

    fun logout() = store.setToken(connectorId, null)

    /** ブラウザでログイン画面を開く。 */
    fun startLogin(context: Context) {
        val cid = clientId()
        require(cid.isNotBlank()) { "クライアント ID が未設定です" }
        val verifier = randomString(64)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        val state = randomString(24)
        pending(context).edit()
            .putString("state", state).putString("verifier", verifier).putString("connector", connectorId)
            .apply()
        val uri = Uri.parse(authorizeUrl).buildUpon()
            .appendQueryParameter("client_id", cid)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", scopes.joinToString(" "))
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .apply { extraParams.forEach { (k, v) -> appendQueryParameter(k, v) } }
            .build()
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** 戻ってきた認可コードをトークンに換える。 */
    suspend fun exchange(code: String, verifier: String) {
        val fields = mutableMapOf(
            "client_id" to clientId(),
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "code_verifier" to verifier,
        )
        clientSecret().takeIf { it.isNotBlank() }?.let { fields["client_secret"] = it }
        if (scopes.isNotEmpty()) fields["scope"] = scopes.joinToString(" ")
        save(Http.postForm(tokenUrl, fields))
    }

    /** 有効なアクセストークン（期限が近ければ更新）。ログインが必要なら NeedLoginException。 */
    suspend fun accessToken(): String = lock.withLock {
        val t = store.token(connectorId) ?: throw NeedLoginException("ログインしていません（設定 → 連携）")
        if (t.optLong("expires_at") - 60_000 > System.currentTimeMillis()) return@withLock t.optString("access_token")
        val refresh = t.optString("refresh_token")
        if (refresh.isBlank()) throw NeedLoginException("ログインの有効期限が切れました（設定 → 連携 で再ログイン）")
        val fields = mutableMapOf(
            "client_id" to clientId(),
            "grant_type" to "refresh_token",
            "refresh_token" to refresh,
        )
        clientSecret().takeIf { it.isNotBlank() }?.let { fields["client_secret"] = it }
        if (scopes.isNotEmpty()) fields["scope"] = scopes.joinToString(" ")
        val res = runCatching { Http.postForm(tokenUrl, fields) }.getOrElse {
            throw NeedLoginException("ログインの更新に失敗しました（設定 → 連携 で再ログイン）: ${it.message}")
        }
        // 新しいリフレッシュトークンが返らない場合は前のものを使い続ける
        if (!res.has("refresh_token")) res.put("refresh_token", refresh)
        save(res).optString("access_token")
    }

    private fun save(res: JSONObject): JSONObject {
        val access = res.optString("access_token")
        if (access.isBlank()) throw NeedLoginException("トークンを取得できませんでした")
        val t = JSONObject()
            .put("access_token", access)
            .put("refresh_token", res.optString("refresh_token"))
            .put("expires_at", System.currentTimeMillis() + res.optLong("expires_in", 3600) * 1000)
        store.setToken(connectorId, t)
        return t
    }

    companion object {
        const val REDIRECT_URI = "io.github.sylphs74.pocketsecretary://oauth2redirect"

        fun pending(context: Context) = context.getSharedPreferences("oauth_pending", Context.MODE_PRIVATE)

        private fun randomString(n: Int): String {
            val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
            val r = SecureRandom()
            return (1..n).map { chars[r.nextInt(chars.length)] }.joinToString("")
        }
    }
}

/** ログイン後にブラウザから戻ってくる画面（コードをトークンに換えて閉じる）。 */
class OAuthRedirectActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val p = OAuth2.pending(this)
        val state = uri?.getQueryParameter("state")
        val code = uri?.getQueryParameter("code")
        val error = uri?.getQueryParameter("error_description") ?: uri?.getQueryParameter("error")
        val connectorId = p.getString("connector", null)
        val verifier = p.getString("verifier", null)
        if (uri == null || state == null || state != p.getString("state", null) || connectorId == null || verifier == null) {
            finishWith("ログインを確認できませんでした（もう一度お試しください）")
            return
        }
        p.edit().clear().apply()
        if (code == null) {
            finishWith("ログインできませんでした: ${error ?: "不明なエラー"}")
            return
        }
        val registry = (application as PocketSecretaryApp).container.connectors
        lifecycleScope.launch {
            val r = runCatching { registry.oauth(connectorId)?.exchange(code, verifier) ?: error("連携が見つかりません") }
            // MCP サーバーならログイン後に操作の一覧を取り直す
            if (r.isSuccess && registry.get(connectorId) is McpConnector) runCatching { registry.refreshMcp(connectorId) }
            registry.refreshState()
            finishWith(r.fold({ "ログインしました" }, { "ログインに失敗しました: ${it.message}" }))
        }
    }

    private fun finishWith(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        // 連携の設定画面に戻る
        startActivity(
            Intent(this, io.github.sylphs74.pocketsecretary.MainActivity::class.java)
                .putExtra("open", "connectors")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        setResult(Activity.RESULT_OK)
        finish()
    }
}
