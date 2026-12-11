package io.github.sylphs74.pocketsecretary.core.character

import io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry
import io.github.sylphs74.pocketsecretary.core.adapter.Capability
import org.json.JSONObject

/*
 * 4 層構成の「キャラクター制御」層で使う、キャラクターごとの設定。
 * 常駐するのは 1 体。AI の接続先・モデル・使う機能（モジュール）・人格はキャラクターごとに持つ。
 */

/** キャラクターの AI 接続設定。connector は AI 接続コネクターの id。model が空なら接続先の既定モデル。 */
data class ConnectionConfig(
    val connector: String,
    val model: String = "",
    /** 画面を埋め込む型の接続先で開く会話の URL。空ならホーム。 */
    val chatUrl: String = "",
    /** 画面を埋め込む型の接続先で、表示中の応答を端末内で読み上げる（本人が ON にしたときだけ）。 */
    val readAloudWeb: Boolean = false,
    /** 裏方の仕事（通知の要約・定期実行・通勤ルート）に使うモデル。空なら会話と同じモデル。 */
    val backgroundModel: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("connector", connector)
        .put("model", model)
        .put("chatUrl", chatUrl)
        .put("readAloudWeb", readAloudWeb)
        .put("backgroundModel", backgroundModel)

    companion object {
        fun fromJson(o: JSONObject?): ConnectionConfig? {
            o ?: return null
            // 以前の版は接続先の種類（kind）で覚えていたので、コネクターの id に読み替える
            val id = o.optString("connector").ifBlank { AiConnectorRegistry.LEGACY[o.optString("kind")].orEmpty() }
            if (id.isBlank()) return null
            return ConnectionConfig(id, o.optString("model"), o.optString("chatUrl"), o.optBoolean("readAloudWeb"), o.optString("backgroundModel"))
        }
    }
}

/**
 * キャラクターごとに有効・無効を切り替えられる機能。requires の能力を持つ接続先でだけ動く。
 * 新しい機能を足すときはここに項目を追加する（外部の実行コードは読み込まない）。
 */
enum class CharacterModule(val key: String, val label: String, val description: String, val requires: Capability) {
    WEB_RESEARCH("web_research", "Web で調べる", "ブラウザを表示せずに検索・ページを読み、要約と出典だけを会話に出す", Capability.TOOLS),
    DEVICE_ACTIONS("actions", "スマホの操作", "アプリを開く・アラーム・タイマー・設定画面など", Capability.TOOLS),
    SCHEDULE_CHAT("schedule", "会話から定期実行を登録", "「毎朝 7 時に天気を教えて」などを会話で登録", Capability.TOOLS),
    CONNECTORS("connectors", "外部サービス連携・MCP", "メール・予定・連絡先・タスク、MCP サーバー", Capability.TOOLS),
    BROWSER("browser", "ブラウザ操作", "アプリ内ブラウザで Web 上の作業をする", Capability.TOOLS),
    NOTIFY_SUMMARY("notify_summary", "通知の要約", "届いた通知を AI がまとめて報告する（無効なら通知の内容をそのまま短く伝える）", Capability.NATIVE_MESSAGES),
    AI_RESULTS("ai_results", "連携 AI の結果の参照", "ChatGPT などから通知で届いた結果を会話で参照する", Capability.NATIVE_MESSAGES),
}
