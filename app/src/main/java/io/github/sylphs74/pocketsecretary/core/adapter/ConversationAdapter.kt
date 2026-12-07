package io.github.sylphs74.pocketsecretary.core.adapter

import android.net.Uri
import io.github.sylphs74.pocketsecretary.llm.ChatClient
import io.github.sylphs74.pocketsecretary.llm.ChatReply
import io.github.sylphs74.pocketsecretary.llm.Turn

/*
 * 4 層構成の「接続アダプター」層。
 *   ユーザー IF ↔ キャラクター制御 ↔ 接続アダプター（ここ） ↔ AI Provider
 * アダプターは自分にできること（Capability）を申告し、キャラクター制御はそれを見て使い方を決める。
 * 失敗しても別の AI へ勝手に切り替えたり、送り直したりはしない。
 */

/** アダプターにできること。 */
enum class Capability {
    /** アプリから文を送って返答を受け取れる（API 型） */
    NATIVE_MESSAGES,
    /** AI サービスの画面をそのまま埋め込んで使う（WebView 型） */
    EMBEDDED_UI,
    /** 会話の履歴を AI サービス側が持つ（Provider First） */
    SERVER_HISTORY,
    /** 返答の中の <<ACTION>> で道具（スマホ操作・連携・ブラウザ）を使える */
    TOOLS,
    /** 画像を読める */
    VISION,
    /** Web 検索で最新の情報を調べられる */
    WEB_SEARCH,
}

/**
 * 接続先（AI 接続コネクター）の識別。id はコネクターの id、label は表示名。
 * refKey は AI 側の会話の識別子を覚えておくときの名前（以前の版との互換のため）。
 */
data class ConnectorRef(val id: String, val label: String, val refKey: String = id)

class UnsupportedCapabilityException(message: String) : Exception(message)

interface ConversationAdapter {
    val connector: ConnectorRef
    /** 表示名。 */
    val label: String get() = connector.label
    val capabilities: Set<Capability>
    fun has(c: Capability) = c in capabilities

    /**
     * 会話として送る。turns は端末に残っている履歴（新しい発言を含む）。
     * 履歴を AI 側が持つアダプターは、まだ送っていない末尾の発言だけを送る。
     */
    suspend fun send(system: String, turns: List<Turn>, maxTokens: Int = 1500): ChatReply

    /**
     * 会話として送り、返答を少しずつ受け取る（onDelta に届いた分の文字が渡される。別のスレッドから呼ばれることがある）。
     * 逐次の受け取りに対応しないアダプターは、まとめて返す。
     */
    suspend fun sendStreaming(system: String, turns: List<Turn>, onDelta: (String) -> Unit): ChatReply = send(system, turns)

    /** 会話に残さない単発の問い合わせ（通知の要約・定期実行・ブラウザ操作の判断など）。 */
    suspend fun complete(system: String, turns: List<Turn>, maxTokens: Int = 1500): ChatReply

    /** 会話をはじめからにする（AI 側の会話を新しくする）。 */
    suspend fun reset() {}
}

/** 単発の問い合わせだけを使う部品（ブラウザ操作など）に渡すための包み。 */
fun ConversationAdapter.asStatelessClient(): ChatClient = object : ChatClient {
    override val name = label
    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int) = complete(system, turns, maxTokens)
}

/** 履歴を端末側で持つ API 型（Claude・Gemini・Perplexity・OpenAI 互換・テンプレート）。毎回、履歴ごと送る。 */
class LocalHistoryAdapter(
    override val connector: ConnectorRef,
    private val client: ChatClient,
    vision: Boolean = false,
    webSearch: Boolean = false,
) : ConversationAdapter {
    override val capabilities: Set<Capability> = buildSet {
        add(Capability.NATIVE_MESSAGES)
        add(Capability.TOOLS)
        if (vision) add(Capability.VISION)
        if (webSearch) add(Capability.WEB_SEARCH)
    }

    override suspend fun send(system: String, turns: List<Turn>, maxTokens: Int) = client.chat(system, turns, maxTokens)
    override suspend fun complete(system: String, turns: List<Turn>, maxTokens: Int) = client.chat(system, turns, maxTokens)
}

