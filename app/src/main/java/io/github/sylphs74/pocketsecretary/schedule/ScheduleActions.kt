package io.github.sylphs74.pocketsecretary.schedule

import android.content.Context
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.actions.DeviceActions
import io.github.sylphs74.pocketsecretary.data.Provider
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/** 会話から定期実行を登録・削除・切り替えする操作（AI が <<ACTION>> で指示する）。 */
object ScheduleActions {

    fun prompt(list: List<Schedule>): String = buildString {
        appendLine("定期実行（決まった時間に自動で行うこと）の登録・変更も同じ形式でできます。")
        appendLine("- schedule_add {title, kind, content?, action?, repeat, time?, weekdays?, interval_minutes?, datetime?, day_of_month?, provider?}")
        appendLine("  kind: ai（AI に質問して結果を報告）/ reminder（決まった言葉で声をかける）/ action（スマホの操作。action に上の操作の JSON を入れる）")
        appendLine("  repeat: daily（time と、曜日指定なら weekdays: 1=月〜7=日）/ interval（interval_minutes、15 以上）/ once（datetime: \"YYYY-MM-DDTHH:MM\"）/ monthly（day_of_month と time）")
        appendLine("  time は \"HH:MM\"（24 時間）。provider は ai のときだけ任意で openai / perplexity / anthropic / gemini（最新ニュースなどは perplexity 推奨）")
        appendLine("  例: <<ACTION {\"type\":\"schedule_add\",\"title\":\"朝のニュース\",\"kind\":\"ai\",\"content\":\"今日の主要ニュースを3つ教えて\",\"repeat\":\"daily\",\"time\":\"07:00\",\"provider\":\"perplexity\"}>>")
        appendLine("- schedule_delete {id}: 削除する")
        appendLine("- schedule_toggle {id, enabled}: 有効 / 無効を切り替える")
        if (list.isEmpty()) {
            append("登録済みの定期実行: なし")
        } else {
            appendLine("登録済みの定期実行:")
            list.forEach { s ->
                val next = if (s.enabled && s.nextRun > 0) "次回 ${Schedule.formatTime(s.nextRun)}" else "停止中"
                appendLine("- id=${s.id}「${s.title}」${s.kind.label} ${s.describe()}（$next）${if (s.kind == ScheduleKind.AI) " 内容: ${s.content.take(60)}" else ""}")
            }
        }
    }

    fun execute(context: Context, a: JSONObject): DeviceActions.Result {
        val schedules = (context.applicationContext as PocketSecretaryApp).container.schedules
        return when (a.optString("type")) {
            "schedule_add" -> add(schedules, a)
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

    private fun add(schedules: Schedules, a: JSONObject): DeviceActions.Result {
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
        val provider = a.optString("provider").lowercase().let { p ->
            Provider.entries.firstOrNull { it.name.lowercase() == p }?.name
                ?: when (p) { "chatgpt" -> Provider.OPENAI.name; "claude" -> Provider.ANTHROPIC.name; else -> "" }
        }
        val s = schedules.upsert(
            Schedule(
                title = a.optString("title").ifBlank { a.optString("content").take(20).ifBlank { "定期実行" } },
                kind = kind,
                content = a.optString("content"),
                action = actionJson,
                provider = if (kind == ScheduleKind.AI) provider else "",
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
        return DeviceActions.Result(true, "定期実行「${s.title}」を登録しました（${s.describe()}、次回 ${Schedule.formatTime(s.nextRun)}）")
    }
}
