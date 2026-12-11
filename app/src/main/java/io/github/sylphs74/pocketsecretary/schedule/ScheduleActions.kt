package io.github.sylphs74.pocketsecretary.schedule

import android.content.Context
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.actions.DeviceActions
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/** 会話から定期実行を登録・削除・切り替えする操作（AI が <<ACTION>> で指示する）。 */
object ScheduleActions {

    fun prompt(list: List<Schedule>, connectors: List<io.github.sylphs74.pocketsecretary.core.connector.AiConnector> = emptyList()): String = buildString {
        appendLine("定期実行（決まった時間に自動で行うこと）の登録・変更も同じ形式でできます。")
        appendLine("- schedule_add {title, kind, content?, action?, repeat, time?, weekdays?, interval_minutes?, datetime?, day_of_month?, provider?, model?}")
        appendLine("  kind: ai（AI に質問して結果を報告）/ reminder（決まった言葉で声をかける）/ action（スマホの操作。action に上の操作の JSON を入れる）")
        appendLine("  repeat: daily（time と、曜日指定なら weekdays: 1=月〜7=日）/ interval（interval_minutes、15 以上）/ once（datetime: \"YYYY-MM-DDTHH:MM\"）/ monthly（day_of_month と time）")
        appendLine("  time は \"HH:MM\"（24 時間）")
        appendLine("  provider（使う AI）はふつう書かない（書かなければ、いま会話している AI＝利用者が設定した接続先を使う）。")
        appendLine("  利用者が別の AI を名前で指定したときだけ、その AI 接続コネクターの id を書く。内容に合いそうだからと自分の判断で AI を選んではいけない。")
        if (connectors.isNotEmpty()) appendLine("  AI 接続コネクター: " + connectors.joinToString("、") { "${it.id}（${it.name}）" })
        appendLine("  例: <<ACTION {\"type\":\"schedule_add\",\"title\":\"朝のニュース\",\"kind\":\"ai\",\"content\":\"今日の主要ニュースを3つ教えて\",\"repeat\":\"daily\",\"time\":\"07:00\"}>>")
        appendLine("  model（使うモデル）も、利用者がモデル名を言ったときだけ書く（例: \"gpt-5-mini\"）。書かなければその AI の既定のモデル。")
        appendLine("- schedule_update {id, title?, content?, time?, provider?, model?}: 一部を変える（provider を \"\" にすると、会話と同じ AI に戻す。model を \"\" にすると既定のモデルに戻す）")
        appendLine("- schedule_delete {id}: 削除する")
        appendLine("- schedule_toggle {id, enabled}: 有効 / 無効を切り替える")
        if (list.isEmpty()) {
            append("登録済みの定期実行: なし")
        } else {
            appendLine("登録済みの定期実行:")
            list.forEach { s ->
                val next = if (s.enabled && s.nextRun > 0) "次回 ${Schedule.formatTime(s.nextRun)}" else "停止中"
                val ai = if (s.kind == ScheduleKind.AI) {
                    val id = s.provider.takeIf { it.isNotBlank() }?.let { BY_PROVIDER[it] ?: it }
                    " 使う AI: " + (id?.let { i -> connectors.firstOrNull { it.id == i }?.name ?: i } ?: "会話と同じ") + (s.model.takeIf { it.isNotBlank() }?.let { "（モデル $it）" } ?: "") + " 内容: ${s.content.take(60)}"
                } else ""
                val last = if (s.lastRun > 0) "、前回 ${Schedule.formatTime(s.lastRun)} ${if (s.lastOk) "成功" else "失敗"}" else ""
                appendLine("- id=${s.id}「${s.title}」${s.kind.label} ${s.describe()}（$next$last）$ai")
            }
        }
    }

    fun execute(context: Context, a: JSONObject): DeviceActions.Result {
        val schedules = (context.applicationContext as PocketSecretaryApp).container.schedules
        return when (a.optString("type")) {
            "schedule_add" -> add(context, schedules, a)
            "schedule_update" -> update(context, schedules, a)
            "schedule_delete" -> {
                val s = schedules.get(a.optString("id")) ?: return DeviceActions.Result(false, "その定期実行は見つかりませんでした")
                schedules.delete(s.id)
                DeviceActions.Result(true, "定期実行「${s.title}」を削除しました")
            }
            "schedule_toggle" -> {
                val on = a.optBoolean("enabled", true)
                val s = schedules.setEnabled(a.optString("id"), on) ?: return DeviceActions.Result(false, "その定期実行は見つかりませんでした")
                DeviceActions.Result(true, "定期実行「${s.title}」を${if (s.enabled) "有効" else "停止"}にしました")
            }
            else -> DeviceActions.Result(false, "未対応の操作です")
        }
    }

    private val BY_PROVIDER = io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry.BY_PROVIDER

    /**
     * AI が書いた provider を AI 接続コネクターの id にする。利用者が最後の発言でその AI を名前で頼んでいなければ使わない（"" = 会話と同じ）。
     * AI が内容から勝手に別の AI を選ぶことがあるため（例：ニュースだから Perplexity）。
     */
    private fun providerFor(context: Context, raw: String): Pair<String, String?> {
        val p = raw.trim()
        if (p.isBlank() || p.equals("default", true)) return "" to null
        val composition = (context.applicationContext as PocketSecretaryApp).container.composition
        val all = composition.connectors.list.value
        val id = BY_PROVIDER[p.uppercase()] ?: when (p.lowercase()) {
            "chatgpt", "gpt" -> "openai"
            "anthropic" -> "claude"
            else -> p.lowercase()
        }
        val def = all.firstOrNull { it.id == id } ?: return "" to "「$raw」という AI は無いので、会話と同じ AI を使います"
        val said = (context.applicationContext as PocketSecretaryApp).container.assistant.messages.value
            .lastOrNull { it.kind == "user" }?.text.orEmpty().lowercase()
        val words = (listOf(def.id) + def.name.split(Regex("[^\\p{L}\\p{N}]+")) + ALIASES[def.id].orEmpty())
            .map { it.lowercase() }
            .filter { (it.length >= 3 || it.any { c -> c.code > 0x3000 }) && it !in GENERIC }
        return if (words.any { it.isNotBlank() && said.contains(it) }) def.id to null
        else "" to "使う AI は指定が無かったので、会話と同じ AI（接続先）にしました"
    }

    /** モデル名は、利用者が最後の発言でその名前を言ったときだけ受け付ける（AI が自分の判断でモデルを選ばないように）。 */
    private fun modelFor(context: Context, raw: String): Pair<String, String?> {
        val m = raw.trim()
        if (m.isBlank() || m.equals("default", true)) return "" to null
        val said = (context.applicationContext as PocketSecretaryApp).container.assistant.messages.value
            .lastOrNull { it.kind == "user" }?.text.orEmpty().lowercase()
        return if (said.contains(m.lowercase())) m to null else "" to "モデルは指定が無かったので、既定のモデルにしました"
    }

    /** 名前に含まれていても、その AI を指したことにはならない言葉。 */
    private val GENERIC = setOf("api", "llm", "lan", "google", "openai互換", "互換", "内", "など")

    private val ALIASES = mapOf(
        "openai" to listOf("chatgpt", "gpt", "チャットgpt", "オープンai"),
        "claude" to listOf("クロード"),
        "gemini" to listOf("ジェミニ"),
        "perplexity" to listOf("パープレキシティ", "パープレ"),
    )

    private fun update(context: Context, schedules: Schedules, a: JSONObject): DeviceActions.Result {
        val s = schedules.get(a.optString("id")) ?: return DeviceActions.Result(false, "その定期実行は見つかりませんでした")
        var note: String? = null
        val provider = if (a.has("provider") && s.kind == ScheduleKind.AI) {
            providerFor(context, a.optString("provider")).also { note = it.second }.first
        } else s.provider
        val (h, m) = a.optString("time").takeIf { it.contains(":") }?.split(":")?.let { p ->
            (p[0].trim().toIntOrNull() ?: s.hour).coerceIn(0, 23) to (p.getOrNull(1)?.trim()?.toIntOrNull() ?: s.minute).coerceIn(0, 59)
        } ?: (s.hour to s.minute)
        val u = schedules.upsert(
            s.copy(
                title = a.optString("title").ifBlank { s.title },
                content = a.optString("content").ifBlank { s.content },
                provider = provider,
                model = if (a.has("model") && s.kind == ScheduleKind.AI) modelFor(context, a.optString("model")).also { r -> r.second?.let { note = listOfNotNull(note, it).joinToString("。") } }.first else s.model,
                hour = h,
                minute = m,
            ),
        )
        return DeviceActions.Result(true, "定期実行「${u.title}」を変更しました" + (note?.let { "（$it）" } ?: ""))
    }

    private fun add(context: Context, schedules: Schedules, a: JSONObject): DeviceActions.Result {
        val kind = when (a.optString("kind").lowercase()) {
            "ai" -> ScheduleKind.AI
            "action" -> ScheduleKind.ACTION
            else -> ScheduleKind.REMINDER
        }
        val repeat = when (a.optString("repeat").lowercase()) {
            "interval" -> RepeatType.INTERVAL
            "once" -> RepeatType.ONCE
            "monthly" -> RepeatType.MONTHLY
            else -> RepeatType.DAILY
        }
        val (h, m) = a.optString("time").split(":").let { p ->
            (p.getOrNull(0)?.trim()?.toIntOrNull() ?: 7).coerceIn(0, 23) to (p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0).coerceIn(0, 59)
        }
        val weekdays = a.optJSONArray("weekdays")?.let { arr -> (0 until arr.length()).map { arr.optInt(it) }.filter { it in 1..7 }.toSet() }.orEmpty()
        val onceAt = a.optString("datetime").takeIf { it.isNotBlank() }?.let { dt ->
            runCatching {
                LocalDateTime.parse(if (dt.length == 16) "$dt:00" else dt).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrNull()
        } ?: 0L
        val actionJson = when (val act = a.opt("action")) {
            is JSONObject -> act.toString()
            is String -> act
            is JSONArray -> act.optJSONObject(0)?.toString().orEmpty()
            else -> ""
        }
        if (kind == ScheduleKind.ACTION && actionJson.isBlank()) return DeviceActions.Result(false, "定期実行する操作の内容がありません")
        if (repeat == RepeatType.ONCE && onceAt == 0L) return DeviceActions.Result(false, "1 回だけの日時が分かりませんでした")
        val (provider, note) = if (kind == ScheduleKind.AI) providerFor(context, a.optString("provider")) else ("" to null)
        val s = schedules.upsert(
            Schedule(
                title = a.optString("title").ifBlank { a.optString("content").take(20).ifBlank { "定期実行" } },
                kind = kind,
                content = a.optString("content"),
                action = actionJson,
                provider = if (kind == ScheduleKind.AI) provider else "",
                model = if (kind == ScheduleKind.AI) modelFor(context, a.optString("model")).first else "",
                repeat = repeat,
                hour = h,
                minute = m,
                weekdays = weekdays,
                intervalMinutes = a.optInt("interval_minutes", 60).coerceAtLeast(Schedule.MIN_INTERVAL),
                onceAt = onceAt,
                dayOfMonth = a.optInt("day_of_month", 1).coerceIn(1, 31),
            )
        )
        if (!s.enabled) return DeviceActions.Result(false, "「${s.title}」を登録しましたが、日時が過ぎているため停止中です")
        return DeviceActions.Result(true, "定期実行「${s.title}」を登録しました（${s.describe()}、次回 ${Schedule.formatTime(s.nextRun)}" + (note?.let { "。$it" } ?: "") + "）")
    }
}
