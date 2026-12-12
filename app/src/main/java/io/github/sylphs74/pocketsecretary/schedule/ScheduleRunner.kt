package io.github.sylphs74.pocketsecretary.schedule

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import io.github.sylphs74.pocketsecretary.R
import io.github.sylphs74.pocketsecretary.actions.DeviceActions
import io.github.sylphs74.pocketsecretary.chat.ChatActivity
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.data.SettingsRepository
import io.github.sylphs74.pocketsecretary.llm.Assistant
import io.github.sylphs74.pocketsecretary.llm.ChatClients
import io.github.sylphs74.pocketsecretary.core.adapter.Capability
import io.github.sylphs74.pocketsecretary.core.adapter.LocalHistoryAdapter
import io.github.sylphs74.pocketsecretary.llm.Source
import io.github.sylphs74.pocketsecretary.llm.Turn
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.mascot.MascotRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 定期実行を 1 件実行し、結果をポケットセクレタリーの吹き出し・会話履歴に出す。
 * ポケットセクレタリーが見えていないとき（画面 OFF・常駐停止中など）は Android の通知でも知らせる。
 */
class ScheduleRunner(
    private val context: Context,
    private val settings: SettingsRepository,
    private val mascots: MascotRepository,
    private val assistant: Assistant,
) {
    /** 実行の結果。ok は依頼を果たせたか（エラーや「確認できなかった」は false）。 */
    data class Outcome(val text: String, val ok: Boolean)

    /** 実行して結果を返す。 */
    suspend fun run(s: Schedule): Outcome {
        var sources = emptyList<Source>()
        var ok = true
        val text = try {
            when (s.kind) {
                ScheduleKind.REMINDER -> s.content.ifBlank { "「${s.title}」の時間です" }
                ScheduleKind.AI -> {
                    val ses = assistant.backgroundSession()
                    val st = ses.settings
                    // 定期実行で AI（コネクター）を明示的に指定していればそれを、なければ常駐中のキャラクターの接続先を使う（失敗しても切り替えない）
                    // 以前の版は会社（Provider）の名前で覚えていたので、コネクターの id に読み替える
                    // 個別の指定が無ければ、定期実行の既定の AI・モデル（設定）を使う
                    val useDefault = s.provider.isBlank()
                    val explicitId = (if (useDefault) st.scheduleProvider else s.provider).takeIf { it.isNotBlank() }
                        ?.let { io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry.BY_PROVIDER[it] ?: it }
                    val composition = (context.applicationContext as io.github.sylphs74.pocketsecretary.PocketSecretaryApp).container.composition
                    // モデルの指定があればそのモデルで（AI が会話と同じなら、会話の接続先のモデルだけを変える）
                    val explicitModel = s.model.trim().ifEmpty { if (useDefault) st.scheduleModel.trim() else "" }
                    val def = (explicitId ?: composition.connectionOf(ses.mascot, st).connector.takeIf { explicitModel.isNotEmpty() })
                        ?.let { composition.connectors.get(it) }
                    val web = ses.mascot?.moduleOn(io.github.sylphs74.pocketsecretary.core.character.CharacterModule.WEB_RESEARCH) ?: true
                    val adapter = def?.let {
                        if (explicitModel.isNotEmpty()) composition.build(it, ses.mascot, st, explicitModel, useWebSearch = web)
                        else composition.build(it, ses.mascot, st, useWebSearch = web)
                    } ?: ses.adapter
                    if (!adapter.has(Capability.NATIVE_MESSAGES)) {
                        error("接続先（${adapter.label}）では AI への質問の定期実行は使えません。定期実行の設定で AI を指定してください")
                    }
                    val modules = ses.modules.filter { adapter.has(it.requires) }.toSet()
                    val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy年M月d日(E) H:mm", Locale.JAPANESE))
                    // 外部サービスの連携（メールの確認など）も使える
                    val reply = kotlinx.coroutines.withContext(io.github.sylphs74.pocketsecretary.llm.UsageTag("定期実行")) { assistant.chatWithTools(
                        adapter,
                        assistant.schedulePrompt(ses.mascot, modules, nativeSearch = adapter.has(Capability.WEB_SEARCH)),
                        listOf(Turn("user", "【定期実行「${s.title}」 $now】\n${s.historyNote()}\n\n${s.content}")),
                        modules,
                        stateless = true,
                    ) }
                    sources = reply.sources
                    val body = DeviceActions.extract(reply.text).first.trim()
                    when {
                        body.isBlank() -> { ok = false; "AI から結果の報告がありませんでした（もう一度実行するか、依頼の文を見直してください）" }
                        body.startsWith(INCOMPLETE) -> { ok = false; body.removePrefix(INCOMPLETE).trim() }
                        else -> body
                    }
                }
                ScheduleKind.ACTION -> {
                    val a = runCatching { JSONObject(s.action) }.getOrNull() ?: error("操作の内容が読めません")
                    val r = withContext(Dispatchers.Main) { DeviceActions.execute(context, a) }
                    if (r.ok) "「${s.title}」: ${r.message}" else error(r.message)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ok = false
            "定期実行「${s.title}」に失敗しました: ${e.message}"
        }
        withContext(Dispatchers.Main) { assistant.postScheduleResult(s.title, text, sources) }
        notifyIfHidden(s, text)
        return Outcome(text, ok)
    }

    private fun notifyIfHidden(s: Schedule, text: String) {
        val snap = MascotBus.snapshot.value
        if (MascotBus.overlayVisible.value && snap.screenOn) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "定期実行の結果", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "定期実行（AI への質問・リマインダー・端末操作）の結果"
            }
        )
        val pi = PendingIntent.getActivity(
            context, s.id.hashCode(), ChatActivity.intent(context, voice = false),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secretary)
            .setContentTitle(s.title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(s.id.hashCode(), n) }
    }

    companion object {
        private const val CHANNEL = "schedule"
        /** 依頼を果たせなかったとき AI が返答の先頭に付ける印（Assistant.schedulePrompt と合わせる）。 */
        const val INCOMPLETE = "[未完了]"
    }
}
