package io.github.sylphs74.pocketsecretary.connect

import android.content.Context
import io.github.sylphs74.pocketsecretary.data.SecretBox
import org.json.JSONObject
import java.io.IOException

/**
 * 外部サービス連携の共通の形。
 * 標準の Google・Office365、独自 JSON 仕様（REST）、リモート MCP サーバーのどれもこの形で AI から呼ばれる。
 */
interface Connector {
    val id: String
    val name: String
    val description: String

    /** どこから来た連携か（builtin / spec / mcp）。 */
    val source: String

    /** AI が使える操作（MCP は最後に取得した一覧）。 */
    fun operations(): List<Operation>

    /** 使える状態か（ログインや設定が必要なら理由）。 */
    fun status(): ConnectorStatus

    /** 操作を実行し、AI に渡す結果の文を返す。 */
    suspend fun call(op: String, args: JSONObject): String

    /** 利用者が入力する設定（クライアント ID・API キーなど）。 */
    fun settings(): List<SettingField> = emptyList()

    /**
     * 接続確認。実際にサービスへつないで、読み取りだけの軽い操作を試す（書き込みはしない）。
     * つながれば確認できた内容の短い説明を返し、つながらなければ理由を例外で返す。
     */
    suspend fun test(): String {
        when (val s = status()) {
            is ConnectorStatus.NeedsLogin -> throw java.io.IOException(s.reason)
            is ConnectorStatus.NeedsSetup -> throw java.io.IOException(s.reason)
            ConnectorStatus.Ready -> Unit
        }
        val op = operations().firstOrNull { !it.write && it.params.none { p -> p.required } }
            ?: return "設定はそろっています（読み取りだけで試せる操作が無いため、実際の接続は試していません）"
        val r = call(op.id, JSONObject())
        return "「${op.description.substringBefore("（")}」を試せました（${r.length} 文字の結果）"
    }
}

/**
 * 操作 1 つ。write は作成・更新など書き込みを伴うもの。
 * destructive は削除など取り消せないもの（ユーザーの確認の返事を挟まないと実行しない。[DeleteGate]）。
 */
data class Operation(
    val id: String,
    val description: String,
    val params: List<Param> = emptyList(),
    val write: Boolean = false,
    val destructive: Boolean = false,
)

data class Param(
    val name: String,
    val type: String = "string",
    val description: String = "",
    val required: Boolean = false,
)

data class SettingField(
    val key: String,
    val label: String,
    val secret: Boolean = false,
    val hint: String = "",
)

sealed interface ConnectorStatus {
    data object Ready : ConnectorStatus
    data class NeedsSetup(val reason: String) : ConnectorStatus
    data class NeedsLogin(val reason: String = "ログインが必要です") : ConnectorStatus
}

/** ログインし直しが必要なときの例外（AI には理由として返す）。 */
class NeedLoginException(message: String) : IOException(message)

/** 連携ごとの設定値とトークンを暗号化して保存する。 */
class ConnectorStore(context: Context) {
    private val prefs = context.getSharedPreferences("connectors", Context.MODE_PRIVATE)

    fun setting(connector: String, key: String): String = SecretBox.decrypt(prefs.getString("s/$connector/$key", null))

    fun setSetting(connector: String, key: String, value: String) {
        prefs.edit().putString("s/$connector/$key", SecretBox.encrypt(value.trim())).apply()
    }

    fun token(connector: String): JSONObject? =
        SecretBox.decrypt(prefs.getString("t/$connector", null)).takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun setToken(connector: String, token: JSONObject?) {
        prefs.edit().apply {
            if (token == null) remove("t/$connector") else putString("t/$connector", SecretBox.encrypt(token.toString()))
        }.apply()
    }

    fun isEnabled(connector: String): Boolean = prefs.getBoolean("e/$connector", true)

    fun setEnabled(connector: String, on: Boolean) {
        prefs.edit().putBoolean("e/$connector", on).apply()
    }

    fun clear(connector: String) {
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("s/$connector/") || it == "t/$connector" || it == "e/$connector" }.forEach { e.remove(it) }
        e.apply()
    }
}

/** AI に渡す結果を長すぎないように切る。 */
internal fun clip(text: String, max: Int = 6000): String =
    if (text.length <= max) text else text.take(max) + "\n…（${text.length - max} 文字省略）"
