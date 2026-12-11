package io.github.sylphs74.pocketsecretary.commute

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.R
import io.github.sylphs74.pocketsecretary.actions.DeviceActions
import io.github.sylphs74.pocketsecretary.chat.ChatActivity
import io.github.sylphs74.pocketsecretary.core.adapter.Capability
import io.github.sylphs74.pocketsecretary.llm.Turn
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 通勤の案内。駅に近づいたら、そこから乗れる列車と運行情報をもとに、最適なルート（乗換駅とその到着時刻・ゴールの到着時刻）を調べて知らせる。
 * - 自宅・職場の最寄り駅：行き先（職場・自宅・別の目的地）を通知で確認する。答えが無ければ、自宅⇄職場のまま案内する
 * - 乗換駅：いま向かっている先（数時間だけ覚えている）までを案内し直す
 * 時刻表・運行情報は、公共交通オープンデータ（キーがあれば）と、AI の Web 検索の両方を使う。
 */
class CommutePlanner(private val context: Context) {
    private val app get() = context.applicationContext as PocketSecretaryApp
    private val store get() = app.container.commute
    private val lock = Mutex()

    /** 駅（ジオフェンスの id）に近づいた。 */
    suspend fun onEnter(id: String, src: String = "") {
        val cfg = store.config.value
        if (!cfg.enabled) return
        val station = cfg.watched()[id] ?: return
        val now = System.currentTimeMillis()
        // 同じ駅では 20 分に 1 回まで（外側と内側の輪の両方で知らされても 1 回だけ）
        if (now - store.lastAlert(id) < 20 * 60_000L) return
        store.setLastAlert(id, now)
        val trip = store.trip
        // 向かっていた駅に着いた → 案内はおしまい
        if (trip != null && trip.goal == station.name) {
            store.trip = null
            MascotBus.bubble.tryEmit("${station.name}に着きましたね。おつかれさまでした")
            return
        }
        when {
            id == CommuteConfig.ID_HOME || id == CommuteConfig.ID_WORK -> {
                // 答えが無ければ、自宅⇄職場のまま案内する
                val other = if (id == CommuteConfig.ID_HOME) cfg.work else cfg.home
                val goal = other?.name
                // 画面に出ているときは会話で、裏で動いているときは通知で行き先を教えてもらう
                val via = if (inForeground()) "話しかけて" else "通知から"
                MascotBus.bubble.tryEmit(
                    if (goal != null) "${station.name}駅ですね。${if (id == CommuteConfig.ID_HOME) "職場" else "ご自宅"}（$goal）へ向かいますか？ちがう行き先なら${via}教えてください"
                    else "${station.name}駅ですね。どこへ向かいますか？${via}教えてください",
                )
                if (goal == null) {
                    notify(station.name, null, "行き先を通知から教えてください", ask = true)
                    return
                }
                plan(station.name, goal, ask = true)
            }
            trip != null -> {
                // 調べたルートでこの駅では乗り換えない（直通運転などで通り過ぎるだけ）なら、何も出さない
                if (trip.changesAt(station.name) == false) return
                plan(station.name, trip.goal, ask = false)
            }
            else -> Unit
        }
    }

    /** 行き先を選び直した（通知のボタン・入力から）。 */
    suspend fun changeGoal(from: String, goal: String) {
        if (goal.isBlank()) return
        MascotBus.bubble.tryEmit("${goal}駅までのルートを調べ直します")
        plan(from, goal.trim().removeSuffix("駅"), ask = false)
    }

    /** from から goal までのルートを調べて、通知・吹き出し・会話に出す。 */
    suspend fun plan(from: String, goal: String, ask: Boolean): String = lock.withLock {
        store.trip = Trip(goal, System.currentTimeMillis() + 3 * 3_600_000L, from)
        notify(from, goal, "ルートを調べています…", ask)
        var ok = false
        val text = runCatching { research(from, goal).also { ok = true } }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            "ルートを調べられませんでした: ${e.message}"
        }
        // 調べたルートを覚えておき、乗換駅に近づいたときに、そこで乗り換えるかを見分ける
        if (ok) store.trip?.takeIf { it.goal == goal }?.let { store.trip = it.copy(route = text) }
        notify(from, goal, text, ask)
        withContext(Dispatchers.Main) { app.container.assistant.postScheduleResult("通勤ルート（$from → $goal）", text) }
        text
    }

    private suspend fun research(from: String, goal: String): String {
        val cfg = store.config.value
        val now = LocalDateTime.now()
        val key = store.odptKey
        // 公共交通オープンデータ（キーがあるときだけ）
        val official = if (key.isBlank()) "" else runCatching {
            val o = Odpt(key)
            val troubles = o.troubles()
            val deps = o.departures(from, now)
            buildString {
                appendLine("【公式データ（公共交通オープンデータ）】")
                appendLine("運行情報（平常どおりでない路線）: " + if (troubles.isEmpty()) "なし" else "")
                troubles.take(20).forEach { appendLine(it) }
                if (deps.isNotBlank()) {
                    appendLine("${from}駅のこれからの発車時刻:")
                    appendLine(deps)
                }
            }
        }.getOrElse { e -> if (e is kotlinx.coroutines.CancellationException) throw e else "（公共交通オープンデータを取得できませんでした: ${e.message}）" }

        val site = store.transitSite
        val transfers = cfg.transfers.map { it.name }.filter { it != from && it != goal }
        val time = now.format(DateTimeFormatter.ofPattern("yyyy年M月d日(E) H:mm", Locale.JAPANESE))
        val ask = buildString {
            appendLine("【通勤ルートの案内】現在 $time")
            appendLine("いまいる駅: ${from}駅（ここから乗る）")
            appendLine("ゴール: ${goal}駅")
            if (transfers.isNotEmpty()) appendLine("ユーザーがふだん使う乗換駅: ${transfers.joinToString("・") { "${it}駅" }}")
            if (official.isNotBlank()) appendLine(official)
            appendLine()
            appendLine("これから${from}駅で乗れる列車のうち、運行情報（遅延・運休・見合わせ）を踏まえて${goal}駅に最も早く着くルートを調べてください。")
            // 毎回同じサイトで調べて、案内の形をそろえる
            appendLine("乗換案内は必ず「${site.label}」（${site.domain}）の検索結果のページで調べる。ほかの乗換案内のサイトは使わない:")
            appendLine(site.url(from, goal, now))
            if (transfers.isNotEmpty() && cfg.gainMinutes > 0) {
                // ふだんの乗換駅を経由するルートを基本にし、経由しないルートは十分に早いときだけ選ぶ
                if (site.supportsVia) {
                    appendLine("ふだんの乗換駅を経由する検索結果:")
                    transfers.forEach { appendLine(site.url(from, goal, now, via = listOf(it))) }
                }
                appendLine(
                    "ルートの選び方：ふだんの乗換駅（${transfers.joinToString("・") { "${it}駅" }}）を経由するルート（そこで乗り換える・直通運転で通り抜ける）を基本にする。" +
                        "経由しないルートを選ぶのは、経由するルートより${cfg.gainMinutes}分以上早く${goal}駅に着く場合だけにする（運行情報で経由するルートが遅れている・止まっている場合も含めて比べる）。",
                )
            }
            appendLine("運行情報も「${site.label}」の運行情報（${site.diaInfo}）で調べる。公式データ（上）があればそれを優先する。")
            appendLine("出典やサイト名は本文に書かない。")
            appendLine("答えは次の形だけで書く（前置きは不要。時刻は 24 時間制 H:MM）:")
            appendLine("発車：H:MM ○○線（種別・行き先）")
            appendLine("乗換：○○駅 H:MM 着 → H:MM 発 ○○線（乗換が無ければ「乗換：なし」。複数なら 1 回ごとに 1 行）")
            appendLine("乗換には、列車を降りて乗り換える駅だけを書く。直通運転などで同じ列車のまま通り過ぎる駅（ふだん使う乗換駅でも）は書かない。")
            appendLine("到着：${goal}駅 H:MM 着")
            appendLine("運行情報：（使う路線に遅延・運休があれば路線名と内容。無ければ「平常どおり」）")
            if (transfers.isNotEmpty() && cfg.gainMinutes > 0) appendLine("経由：（ふだんの乗換駅を経由しないルートを選んだときだけ、「ふだんの乗換駅より○分早い」と書く。経由するときはこの行を書かない）")
            appendLine("ひとこと：（キャラクターの口調で 1 文）")
            appendLine("分からない時刻は推測せず「不明」と書く。")
        }
        val assistant = app.container.assistant
        val ses = assistant.backgroundSession()
        val adapter = ses.adapter
        if (!adapter.has(Capability.NATIVE_MESSAGES)) throw IllegalStateException("接続先（${adapter.label}）では調べられません")
        val modules = ses.modules.filter { adapter.has(it.requires) }.toSet()
        val reply = kotlinx.coroutines.withContext(io.github.sylphs74.pocketsecretary.llm.UsageTag("通勤")) { assistant.chatWithTools(
            adapter,
            assistant.schedulePrompt(ses.mascot, modules, nativeSearch = adapter.has(Capability.WEB_SEARCH)),
            listOf(Turn("user", ask)),
            modules,
            stateless = true,
        ) }
        return DeviceActions.extract(reply.text).first.trim().ifBlank { "ルートを調べられませんでした（AI の返答が空）" }
    }

    // ---- 通知 ----

    /** ポケットセクレタリーが画面に出ている（端末を見ている）か。出ていれば通知は出さず、吹き出しと会話で知らせる。 */
    private fun inForeground(): Boolean = MascotBus.overlayVisible.value && MascotBus.snapshot.value.screenOn

    /** 通知は、裏で動いている（ポケットセクレタリーが画面に出ていない）ときだけ出す。 */
    private fun notify(from: String, goal: String?, text: String, ask: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (inForeground()) {
            nm.cancel(NOTIFICATION_ID)
            return
        }
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "通勤ルート", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "自宅・職場・乗換の駅に近づいたときのルートの案内"
            },
        )
        val cfg = store.config.value
        val open = PendingIntent.getActivity(
            context, 7101, ChatActivity.intent(context, voice = false),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secretary)
            .setContentTitle(if (goal != null) "${from}駅 → ${goal}駅" else "${from}駅")
            .setContentText(text.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        if (ask) {
            var req = 7110
            fun goalAction(label: String, target: String) {
                val pi = PendingIntent.getBroadcast(
                    context, req++,
                    Intent(context, CommuteReceiver::class.java).setAction(CommuteReceiver.ACTION_GOAL)
                        .putExtra(CommuteReceiver.EXTRA_FROM, from).putExtra(CommuteReceiver.EXTRA_GOAL, target),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                b.addAction(0, label, pi)
            }
            cfg.work?.let { if (it.name != from && it.name != goal) goalAction("職場（${it.name}）へ", it.name) }
            cfg.home?.let { if (it.name != from && it.name != goal) goalAction("自宅（${it.name}）へ", it.name) }
            // 別の目的地は、通知から駅名を入力してもらう
            val input = RemoteInput.Builder(CommuteReceiver.EXTRA_INPUT).setLabel("行き先の駅名").build()
            val other = PendingIntent.getBroadcast(
                context, 7119,
                Intent(context, CommuteReceiver::class.java).setAction(CommuteReceiver.ACTION_GOAL).putExtra(CommuteReceiver.EXTRA_FROM, from),
                // 入力した文字を書き込んでもらうため、変更可能にする
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            b.addAction(NotificationCompat.Action.Builder(0, "別の目的地", other).addRemoteInput(input).build())
        }
        runCatching { nm.notify(NOTIFICATION_ID, b.build()) }
    }

    companion object {
        private const val CHANNEL = "commute"
        const val NOTIFICATION_ID = 7100
    }
}
