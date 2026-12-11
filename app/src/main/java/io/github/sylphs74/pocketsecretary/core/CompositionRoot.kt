package io.github.sylphs74.pocketsecretary.core

import android.content.Context
import io.github.sylphs74.pocketsecretary.core.adapter.Capability
import io.github.sylphs74.pocketsecretary.core.adapter.ConnectorRef
import io.github.sylphs74.pocketsecretary.core.adapter.UnsupportedCapabilityException
import io.github.sylphs74.pocketsecretary.core.connector.AiConnector
import io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry
import io.github.sylphs74.pocketsecretary.core.connector.AiProtocol
import io.github.sylphs74.pocketsecretary.core.connector.TemplateClient
import io.github.sylphs74.pocketsecretary.llm.ChatClient
import io.github.sylphs74.pocketsecretary.llm.ChatReply
import io.github.sylphs74.pocketsecretary.llm.Turn
import io.github.sylphs74.pocketsecretary.core.adapter.ConversationAdapter
import io.github.sylphs74.pocketsecretary.core.adapter.ConversationRefs
import io.github.sylphs74.pocketsecretary.core.adapter.LocalHistoryAdapter
import io.github.sylphs74.pocketsecretary.core.adapter.OpenAiConversationAdapter
import io.github.sylphs74.pocketsecretary.core.character.CharacterModule
import io.github.sylphs74.pocketsecretary.core.character.ConnectionConfig
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.llm.AnthropicClient
import io.github.sylphs74.pocketsecretary.llm.GeminiClient
import io.github.sylphs74.pocketsecretary.llm.OpenAiCompatClient
import io.github.sylphs74.pocketsecretary.llm.PerplexityAgentClient
import io.github.sylphs74.pocketsecretary.mascot.Mascot

/**
 * 合成ルート：キャラクターの設定から、使う接続アダプターと機能（モジュール）を組み立てる。
 * 接続アダプターは AI 接続コネクターの定義（宣言型の JSON）から作る。外部の実行コードは読み込まない。画面（ユーザー IF）はアダプターを直接作らない。
 */
class CompositionRoot(context: Context, val connectors: AiConnectorRegistry) {
    private val context: Context = context.applicationContext
    val refs: ConversationRefs = PrefsConversationRefs(context)

    /** キャラクター専用の API キー（未設定なら全体の設定のキー）。端末の鍵で暗号化して保存する。keyId はコネクターの keyId。 */
    private val keys = context.getSharedPreferences("character_keys", Context.MODE_PRIVATE)
    private fun keyName(characterId: String, keyId: String) = "$characterId/$keyId"
    fun characterKey(characterId: String, keyId: String): String = io.github.sylphs74.pocketsecretary.data.SecretBox.decrypt(keys.getString(keyName(characterId, keyId), null))
    fun setCharacterKey(characterId: String, keyId: String, key: String) {
        val e = keys.edit()
        if (key.isBlank()) e.remove(keyName(characterId, keyId)) else e.putString(keyName(characterId, keyId), io.github.sylphs74.pocketsecretary.data.SecretBox.encrypt(key.trim()))
        e.apply()
    }
    fun characterKey(characterId: String, p: Provider): String = characterKey(characterId, p.name)
    fun setCharacterKey(characterId: String, p: Provider, key: String) = setCharacterKey(characterId, p.name, key)

    /** バックアップ用：キャラクター → 会社 → キー */
    fun allCharacterKeys(): Map<String, Map<Provider, String>> =
        keys.all.keys.mapNotNull { k ->
            val id = k.substringBefore('/')
            val p = Provider.entries.firstOrNull { it.name == k.substringAfter('/') } ?: return@mapNotNull null
            Triple(id, p, characterKey(id, p))
        }.filter { it.third.isNotBlank() }.groupBy({ it.first }, { it.second to it.third }).mapValues { it.value.toMap() }

    /** keyId の全体のキー（標準のものは「API キーと共通設定」、追加したものはコネクターの設定）。 */
    fun globalKey(keyId: String, s: AppSettings): String =
        Provider.entries.firstOrNull { it.name == keyId }?.let { s.keyFor(it) } ?: connectors.key(keyId)

    fun keyOf(m: Mascot?, def: AiConnector, s: AppSettings): String =
        m?.let { characterKey(it.id, def.keyId) }?.takeIf { it.isNotBlank() } ?: globalKey(def.keyId, s)

    /** コネクターの既定モデル（標準のものは「API キーと共通設定」の既定モデル）。 */
    fun defaultModel(def: AiConnector, s: AppSettings): String =
        Provider.entries.firstOrNull { it.name == def.keyId && def.bundled }?.let { s.modelFor(it) }
            ?: connectors.model(def.id).ifBlank { def.defaultModel }

    /** コネクターのベース URL（変えられるものは設定の値）。 */
    fun baseUrl(def: AiConnector, s: AppSettings): String = when {
        !def.baseUrlEditable -> def.baseUrl
        def.bundled && def.keyId == Provider.CUSTOM.name -> s.baseUrlFor(Provider.CUSTOM)
        else -> connectors.baseUrl(def.id).ifBlank { def.baseUrl }
    }

    /** キャラクターの接続設定（未設定なら以前の全体設定から引き継ぐ）。 */
    fun connectionOf(m: Mascot?, s: AppSettings): ConnectionConfig =
        m?.connection ?: ConnectionConfig(AiConnectorRegistry.BY_PROVIDER[s.provider.name] ?: "openai")

    /** 接続先の既定モデル（キャラクターで空欄のとき）。 */
    fun modelOf(c: ConnectionConfig, s: AppSettings): String =
        c.model.ifBlank { connectors.get(c.connector)?.let { defaultModel(it, s) }.orEmpty() }

    /** 表示名（見つからないコネクターは id のまま）。 */
    fun labelOf(id: String): String = connectors.get(id)?.name
        ?: id

    /** 裏方の仕事（通知の要約・定期実行・通勤ルート）の接続先：同じ接続先で、モデルだけ「裏方のモデル」にする。 */
    fun backgroundAdapter(m: Mascot?, s: AppSettings): ConversationAdapter {
        val c = connectionOf(m, s)
        if (c.backgroundModel.isBlank()) return adapter(m, s)
        val def = connectors.get(c.connector) ?: return adapter(m, s)
        return build(def, m, s, c.backgroundModel.trim(), useWebSearch = m?.moduleOn(CharacterModule.WEB_RESEARCH) ?: true)
    }

    fun adapter(m: Mascot?, s: AppSettings): ConversationAdapter {
        val c = connectionOf(m, s)
        val def = connectors.get(c.connector)
            ?: return MissingConnectorAdapter(ConnectorRef(c.connector, c.connector))
        return build(def, m, s, modelOf(c, s), useWebSearch = m?.moduleOn(CharacterModule.WEB_RESEARCH) ?: true)
    }

    /** コネクターの定義からアダプターを作る（定期実行で接続先を指定したときなどにも使う）。 */
    fun build(def: AiConnector, m: Mascot?, s: AppSettings, model: String = defaultModel(def, s), useWebSearch: Boolean = true): ConversationAdapter {
        val ref = ConnectorRef(def.id, def.name, def.refKey)
        val key = keyOf(m, def, s)
        val base = baseUrl(def, s)
        val headers = def.headers + def.auth.headers(key)
        return when (def.protocol) {
            AiProtocol.OPENAI_RESPONSES -> OpenAiConversationAdapter(
                // 会話を共有するときは、AI 側の会話も全員で一つにする
                ref, key, model, base, refs, if (s.sharedHistory) io.github.sylphs74.pocketsecretary.llm.Assistant.SHARED else m?.id ?: "default",
                // 「Web で調べる」が有効なら、AI 側の Web 検索をそのまま使う
                webSearch = def.webSearch && useWebSearch,
                headers = headers, vision = def.vision, streaming = def.streaming,
            )
            AiProtocol.OPENAI_CHAT -> LocalHistoryAdapter(
                ref,
                OpenAiCompatClient(def.name, base, key, model, keyRequired = def.auth.required, official = false, headers = headers, maxTokensParam = def.maxTokensParam, extraBody = def.extraBody),
                def.vision, def.webSearch,
            )
            AiProtocol.ANTHROPIC_MESSAGES -> LocalHistoryAdapter(ref, AnthropicClient(key, model, base, headers, def.name), def.vision, def.webSearch)
            AiProtocol.GEMINI_GENERATE -> LocalHistoryAdapter(ref, GeminiClient(key, model, base, headers, def.name), def.vision, def.webSearch)
            AiProtocol.PERPLEXITY_AGENT -> LocalHistoryAdapter(ref, PerplexityAgentClient(key, model, base, headers, def.name), def.vision, def.webSearch)
            AiProtocol.TEMPLATE -> LocalHistoryAdapter(ref, TemplateClient(def, key, model, base), def.vision, def.webSearch)
        }
    }

    /** モデルの一覧（API から取れるコネクターだけ）。 */
    suspend fun listModels(def: AiConnector, s: AppSettings, m: Mascot? = null): List<String> {
        if (!def.listModels) return def.modelSuggestions
        val key = keyOf(m, def, s)
        val base = baseUrl(def, s)
        val headers = def.headers + def.auth.headers(key)
        val client: ChatClient = when (def.protocol) {
            AiProtocol.OPENAI_RESPONSES, AiProtocol.OPENAI_CHAT -> OpenAiCompatClient(def.name, base, key, "", false, false, headers)
            AiProtocol.ANTHROPIC_MESSAGES -> AnthropicClient(key, "", base, headers, def.name)
            AiProtocol.GEMINI_GENERATE -> GeminiClient(key, "", base, headers, def.name)
            AiProtocol.PERPLEXITY_AGENT -> PerplexityAgentClient(key, "", base, headers, def.name)
            AiProtocol.TEMPLATE -> return def.modelSuggestions
        }
        return (def.modelSuggestions + client.listModels()).distinct()
    }

    /** このキャラクターで実際に使える機能（有効にしていて、かつ接続先が対応しているもの）。 */
    fun modules(m: Mascot?, adapter: ConversationAdapter): Set<CharacterModule> =
        CharacterModule.entries.filter { (m?.moduleOn(it) ?: true) && adapter.has(it.requires) }.toSet()

    /** 有効にしているのに、接続先が対応していないために使えない機能（設定画面での表示用）。 */
    fun unavailable(m: Mascot?, adapter: ConversationAdapter): Set<CharacterModule> =
        CharacterModule.entries.filter { (m?.moduleOn(it) ?: true) && !adapter.has(it.requires) }.toSet()
}

/** AI 側の会話の識別子（OpenAI の conversation ID など）を端末に保存する。 */
private class PrefsConversationRefs(context: Context) : ConversationRefs {
    private val prefs = context.getSharedPreferences("conversation_refs", Context.MODE_PRIVATE)
    private fun key(id: String, c: ConnectorRef) = "$id/${c.refKey}"
    override fun get(characterId: String, connector: ConnectorRef) = prefs.getString(key(characterId, connector), null)
    // すぐに書き込む（アプリが終了されても会話の識別子を失わないように）
    override fun put(characterId: String, connector: ConnectorRef, ref: String) { prefs.edit().putString(key(characterId, connector), ref).commit() }
    override fun remove(characterId: String, connector: ConnectorRef) { prefs.edit().remove(key(characterId, connector)).commit() }
}

/** 選んでいたコネクターが見つからない（ファイルを消した等）ときのアダプター。送ろうとすると理由を伝える。 */
private class MissingConnectorAdapter(override val connector: ConnectorRef) : ConversationAdapter {
    override val capabilities = setOf(Capability.NATIVE_MESSAGES, Capability.TOOLS)
    private fun fail(): Nothing = throw UnsupportedCapabilityException(
        "AI 接続コネクター「${connector.id}」が見つかりません（設定 → AI 接続コネクター で確認するか、キャラクターの接続先を選び直してください）",
    )
    override suspend fun send(system: String, turns: List<Turn>, maxTokens: Int): ChatReply = fail()
    override suspend fun complete(system: String, turns: List<Turn>, maxTokens: Int): ChatReply = fail()
}
