package io.github.sylphs74.pocketsecretary.core.connector

import android.content.Context
import android.net.Uri
import io.github.sylphs74.pocketsecretary.data.SecretBox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException

/** 読み込めなかったファイルとその理由（設定画面に出す）。 */
data class ConnectorLoadError(val file: String, val reasons: List<String>)

/**
 * AI 接続コネクターの一覧。アプリ専用フォルダー（Android/data/<パッケージ>/files/ai-connectors）の *.json を読み込む。
 * - 標準のコネクター（OpenAI・Claude・Gemini・Perplexity・OpenAI 互換）はアプリに同梱し、フォルダーへ書き出してから読む
 *   （フォルダーに同じ id のファイルがあればそちらが優先。同梱の版が新しくなったら書き換える。利用者が書き換えたファイルは上書きしない）
 * - 取り込み（インポート）したファイルもこのフォルダーに置く
 */
class AiConnectorRegistry(private val context: Context) {

    val folder: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "ai-connectors").apply { mkdirs() }

    private val prefs = context.getSharedPreferences("ai_connectors", Context.MODE_PRIVATE)

    private val _list = MutableStateFlow<List<AiConnector>>(emptyList())
    val list: StateFlow<List<AiConnector>> = _list

    private val _errors = MutableStateFlow<List<ConnectorLoadError>>(emptyList())
    val errors: StateFlow<List<ConnectorLoadError>> = _errors

    init {
        reload()
    }

    fun get(id: String): AiConnector? = _list.value.firstOrNull { it.id == id }

    /** 同梱の標準コネクターをフォルダーへ書き出し、フォルダーの *.json を読み直す。 */
    @Synchronized
    fun reload() {
        val bundled = runCatching { context.assets.list(ASSET_DIR)?.filter { it.endsWith(".json") }.orEmpty() }.getOrDefault(emptyList())
        for (name in bundled) {
            val text = runCatching { context.assets.open("$ASSET_DIR/$name").bufferedReader().use { it.readText() } }.getOrNull() ?: continue
            val def = runCatching { AiConnector.parse(text, bundled = true) }.getOrNull() ?: continue
            val f = File(folder, name)
            val written = prefs.getInt("bundled_${def.id}", 0)
            // 初めて・同梱の版が新しくなった・消された（元に戻したい）ときに書き出す。書き出した後に利用者が書き換えていたら上書きしない
            val untouched = f.isFile && f.readText().hashCode() == prefs.getInt("bundled_hash_${def.id}", 0)
            if (!f.isFile || (def.version > written && untouched)) {
                f.writeText(text)
                prefs.edit().putInt("bundled_${def.id}", def.version).putInt("bundled_hash_${def.id}", text.hashCode()).apply()
            }
        }
        // 同梱をやめた標準コネクター：書き出したまま手を加えていなければ消す
        for (id in RETIRED) {
            val f = File(folder, "$id.json")
            if (f.isFile && f.readText().hashCode() == prefs.getInt("bundled_hash_$id", 0)) f.delete()
            if (prefs.contains("bundled_$id")) prefs.edit().remove("bundled_$id").remove("bundled_hash_$id").apply()
        }
        val bundledIds = bundled.map { it.removeSuffix(".json") }.toSet()
        val loaded = LinkedHashMap<String, AiConnector>()
        val errs = ArrayList<ConnectorLoadError>()
        folder.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
            runCatching { AiConnector.parse(f.readText(), bundled = f.name.removeSuffix(".json") in bundledIds) }
                .onSuccess { c ->
                    if (loaded.containsKey(c.id)) errs += ConnectorLoadError(f.name, listOf("id「${c.id}」がほかのファイルと重なっています"))
                    else loaded[c.id] = c
                }
                .onFailure { e -> errs += ConnectorLoadError(f.name, (e as? InvalidConnectorException)?.errors ?: listOf(e.message ?: "読み込めません")) }
        }
        // 標準のものを先に、追加したものを後に
        _list.value = loaded.values.sortedWith(compareBy({ !it.bundled }, { ORDER.indexOf(it.id).let { i -> if (i < 0) 99 else i } }, { it.name }))
        _errors.value = errs
    }

    /** ファイルを取り込む（確かめてからフォルダーへ置く）。同じ id のものは置き換える。 */
    fun import(uri: Uri): AiConnector {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw IOException("ファイルを開けません")
        if (text.length > 256 * 1024) throw IOException("ファイルが大きすぎます（256KB まで）")
        val def = AiConnector.parse(text)
        // 同じ id の既存ファイルを置き換える
        folder.listFiles()?.filter { it.name.endsWith(".json") }?.forEach { f ->
            if (runCatching { AiConnector.parse(f.readText()).id }.getOrNull() == def.id) f.delete()
        }
        File(folder, "${def.id}.json").writeText(text)
        reload()
        return def
    }

    /** 追加したコネクターを消す（標準のものは消すと元の内容に戻る）。 */
    fun remove(id: String) {
        folder.listFiles()?.filter { it.name.endsWith(".json") }?.forEach { f ->
            if (runCatching { AiConnector.parse(f.readText()).id }.getOrNull() == id) f.delete()
        }
        prefs.edit().remove("bundled_$id").remove("bundled_hash_$id").apply()
        reload()
    }

    // ---- 追加したコネクターの API キー・既定モデル・ベース URL（標準のものは「API キーと共通設定」のキーを使う） ----

    fun key(keyId: String): String = SecretBox.decrypt(prefs.getString("key_$keyId", null))
    fun setKey(keyId: String, v: String) {
        prefs.edit().apply { if (v.isBlank()) remove("key_$keyId") else putString("key_$keyId", SecretBox.encrypt(v.trim())) }.apply()
    }

    fun model(id: String): String = prefs.getString("model_$id", "").orEmpty()
    fun setModel(id: String, v: String) { prefs.edit().putString("model_$id", v.trim()).apply() }

    fun baseUrl(id: String): String = prefs.getString("base_$id", "").orEmpty()
    fun setBaseUrl(id: String, v: String) { prefs.edit().putString("base_$id", v.trim().trimEnd('/')).apply() }

    companion object {
        /** 同梱をやめた標準コネクターの id（local：端末内 LLM。2026-12-09 に取りやめ）。 */
        private val RETIRED = listOf("local")

        const val ASSET_DIR = "ai-connectors"
        private val ORDER = listOf("openai", "claude", "gemini", "perplexity", "compat")

        /** 以前の版の接続先（種類の名前）→ コネクターの id。 */
        val LEGACY = mapOf(
            "OPENAI_API" to "openai", "CLAUDE_API" to "claude", "GEMINI_API" to "gemini",
            "PERPLEXITY_API" to "perplexity", "COMPAT_API" to "compat",
        )

        /** 以前の「全体で 1 つの AI」（Provider の名前）→ コネクターの id。 */
        val BY_PROVIDER = mapOf(
            "OPENAI" to "openai", "ANTHROPIC" to "claude", "GEMINI" to "gemini", "PERPLEXITY" to "perplexity", "CUSTOM" to "compat",
        )
    }
}
