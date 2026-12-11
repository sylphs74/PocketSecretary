package io.github.sylphs74.pocketsecretary.schedule

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

enum class ScheduleKind(val label: String) {
    AI("AI に質問"),
    REMINDER("リマインダー"),
    ACTION("端末操作"),
}

enum class RepeatType(val label: String) {
    DAILY("毎日・曜日指定"),
    INTERVAL("一定間隔"),
    ONCE("1 回だけ"),
    MONTHLY("毎月"),
}

/**
 * 定期実行 1 件。時刻の計算は端末のタイムゾーンで行う。
 * weekdays は 1 = 月曜 … 7 = 日曜（空なら毎日）。
 */
data class Schedule(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String = "",
    val kind: ScheduleKind = ScheduleKind.REMINDER,
    /** AI への質問、またはリマインダーで伝える内容 */
    val content: String = "",
    /** 端末操作（DeviceActions の JSON） */
    val action: String = "",
    /** AI に質問するときの AI（Provider の名前。空なら会話と同じ AI） */
    val provider: String = "",
    /** AI に質問するときのモデル（空なら、その AI の既定。会話と同じ AI なら裏方のモデル） */
    val model: String = "",
    val repeat: RepeatType = RepeatType.DAILY,
    val hour: Int = 7,
    val minute: Int = 0,
    val weekdays: Set<Int> = emptySet(),
    val intervalMinutes: Int = 60,
    val onceAt: Long = 0,
    val dayOfMonth: Int = 1,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastRun: Long = 0,
    val nextRun: Long = 0,
    val lastResult: String = "",
    /** 前回の実行が成功したか（依頼を果たせなかった・エラーなら false）。 */
    val lastOk: Boolean = true,
    /** 最後に成功した実行の日時（0 なら未成功）。新着の確認などで「前回以降」の基準にする。 */
    val lastSuccess: Long = 0,
) {
    /** after より後の次の実行時刻（ミリ秒）。もう実行しない（1 回だけで過去）なら null。 */
    fun computeNext(after: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        fun at(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val base = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        return when (repeat) {
            RepeatType.DAILY -> (0..8).asSequence()
                .map { base.plusDays(it.toLong()) }
                .filter { weekdays.isEmpty() || it.dayOfWeek.value in weekdays }
                .map { at(it.atTime(hour, minute)) }
                .firstOrNull { it > after }
            RepeatType.INTERVAL -> {
                val step = intervalMinutes.coerceAtLeast(MIN_INTERVAL) * 60_000L
                val anchor = if (lastRun > 0) lastRun else createdAt
                if (anchor + step > after) anchor + step else anchor + ((after - anchor) / step + 1) * step
            }
            RepeatType.ONCE -> onceAt.takeIf { it > after }
            RepeatType.MONTHLY -> (0..13).asSequence()
                .map { YearMonth.from(base).plusMonths(it.toLong()) }
                .map { ym -> at(ym.atDay(dayOfMonth.coerceIn(1, ym.lengthOfMonth())).atTime(hour, minute)) }
                .firstOrNull { it > after }
        }
    }

    /** 「毎日 7:00」「平日 12:00」「2 時間ごと」などの説明。 */
    fun describe(zone: ZoneId = ZoneId.systemDefault()): String {
        val time = "%d:%02d".format(hour, minute)
        return when (repeat) {
            RepeatType.DAILY -> when {
                weekdays.isEmpty() || weekdays.size == 7 -> "毎日 $time"
                weekdays == setOf(1, 2, 3, 4, 5) -> "平日 $time"
                weekdays == setOf(6, 7) -> "土日 $time"
                else -> "毎週 ${weekdays.sorted().joinToString("・") { WEEKDAY_LABELS[it - 1] }} $time"
            }
            RepeatType.INTERVAL -> {
                val m = intervalMinutes.coerceAtLeast(MIN_INTERVAL)
                if (m % 60 == 0) "${m / 60} 時間ごと" else "$m 分ごと"
            }
            RepeatType.ONCE -> if (onceAt > 0) "${formatTime(onceAt, zone)} に 1 回" else "1 回（日時未設定）"
            RepeatType.MONTHLY -> "毎月 ${dayOfMonth} 日 $time"
        }
    }

    /** AI に渡す前回の実行の情報（無ければ空）。 */
    fun historyNote(zone: ZoneId = ZoneId.systemDefault()): String {
        if (lastRun <= 0) return "（この定期実行は今回が初めての実行です。前回の基準はありません）"
        val fmt = DateTimeFormatter.ofPattern("yyyy年M月d日(E) H:mm", Locale.JAPANESE)
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(fmt)
        return buildString {
            append("前回の実行: ${t(lastRun)}（${if (lastOk) "成功" else "失敗"}）")
            append(" / 前回の成功: ${if (lastSuccess > 0) t(lastSuccess) else "まだありません"}")
            if (lastResult.isNotBlank()) append("\n前回の結果: ${lastResult.take(400)}")
        }
    }

    companion object {
        const val MIN_INTERVAL = 15
        val WEEKDAY_LABELS = listOf("月", "火", "水", "木", "金", "土", "日")

        fun formatTime(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String {
            val dt = Instant.ofEpochMilli(ms).atZone(zone)
            val today = LocalDate.now(zone)
            val fmt = when (dt.toLocalDate()) {
                today -> DateTimeFormatter.ofPattern("今日 H:mm", Locale.JAPANESE)
                today.plusDays(1) -> DateTimeFormatter.ofPattern("明日 H:mm", Locale.JAPANESE)
                else -> DateTimeFormatter.ofPattern("M/d(E) H:mm", Locale.JAPANESE)
            }
            return dt.format(fmt)
        }
    }
}
