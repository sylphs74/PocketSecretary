package io.github.sylphs74.pocketsecretary.browser

import android.content.Context
import io.github.sylphs74.pocketsecretary.data.SecretBox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** ブラウザ操作でのログインに使うアカウント（パスワードは Android Keystore の鍵で暗号化して保存）。 */
data class Credential(val host: String, val username: String, val password: String)

/**
 * ログイン情報の保管庫。AI にはパスワードを見せず、ログイン操作のときにアプリが直接ページに入力する。
 * カード番号は保存しない。
 */
class CredentialVault(context: Context) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<Credential>> = _list

    /** 表示用（パスワードは伏せる）。 */
    fun hosts(): List<Pair<String, String>> = _list.value.map { it.host to it.username }

    fun find(host: String): Credential? {
        val h = host.lowercase().removePrefix("www.")
        // 完全一致 → 親ドメイン（accounts.example.com に example.com の情報）の順
        return _list.value.firstOrNull { it.host == h }
            ?: _list.value.firstOrNull { h.endsWith("." + it.host) || it.host.endsWith(".$h") }
    }

    @Synchronized
    fun put(c: Credential) {
        val host = normalize(c.host)
        _list.value = _list.value.filterNot { it.host == host && it.username == c.username } + c.copy(host = host)
        save()
    }

    @Synchronized
    fun remove(host: String, username: String) {
        _list.value = _list.value.filterNot { it.host == host && it.username == username }
        save()
    }

    private fun save() {
        val arr = JSONArray()
        _list.value.forEach { arr.put(JSONObject().put("host", it.host).put("user", it.username).put("pass", it.password)) }
        prefs.edit().putString("data", SecretBox.encrypt(arr.toString())).apply()
    }

    private fun load(): List<Credential> = runCatching {
        val arr = JSONArray(SecretBox.decrypt(prefs.getString("data", null)).ifBlank { "[]" })
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Credential(it.optString("host"), it.optString("user"), it.optString("pass")) }
        }
    }.getOrDefault(emptyList())

    companion object {
        /** 「https://www.example.com/login」→「example.com」 */
        fun normalize(input: String): String {
            val s = input.trim().lowercase()
            val host = runCatching { android.net.Uri.parse(if (s.contains("://")) s else "https://$s").host }.getOrNull() ?: s
            return host.removePrefix("www.")
        }
    }
}
