package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.schedule.RepeatType
import io.github.sylphs74.pocketsecretary.schedule.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduleTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private fun ms(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()

    // 2026-12-04 は金曜日
    private val now = ms("2026-12-04T08:00:00")

    @Test
    fun dailyNextDayWhenTimePassed() {
        val s = Schedule(repeat = RepeatType.DAILY, hour = 7, minute = 0)
        assertEquals(ms("2026-12-05T07:00:00"), s.computeNext(now, zone))
    }

    @Test
    fun dailySameDayWhenTimeAhead() {
        val s = Schedule(repeat = RepeatType.DAILY, hour = 21, minute = 30)
        assertEquals(ms("2026-12-04T21:30:00"), s.computeNext(now, zone))
    }

    @Test
    fun weekdaysSkipToMonday() {
        val s = Schedule(repeat = RepeatType.DAILY, hour = 7, minute = 0, weekdays = setOf(1, 2, 3, 4, 5))
        assertEquals(ms("2026-12-07T07:00:00"), s.computeNext(now, zone))
    }

    @Test
    fun intervalFromCreation() {
        val s = Schedule(repeat = RepeatType.INTERVAL, intervalMinutes = 60, createdAt = now - 150 * 60_000L)
        // 作成から 60 分ごと: -150 分 → 次は +30 分
        assertEquals(now + 30 * 60_000L, s.computeNext(now, zone))
    }

    @Test
    fun onceInPastIsNull() {
        val s = Schedule(repeat = RepeatType.ONCE, onceAt = now - 1)
        assertNull(s.computeNext(now, zone))
        val f = Schedule(repeat = RepeatType.ONCE, onceAt = now + 1000)
        assertEquals(now + 1000, f.computeNext(now, zone))
    }

    @Test
    fun monthlyClampsToMonthEnd() {
        val s = Schedule(repeat = RepeatType.MONTHLY, dayOfMonth = 31, hour = 10, minute = 0)
        assertEquals(ms("2026-12-31T10:00:00"), s.computeNext(now, zone))
        assertEquals(ms("2027-02-28T10:00:00"), s.computeNext(ms("2027-02-01T00:00:00"), zone))
    }

    @Test
    fun describeWeekdays() {
        assertEquals("平日 7:00", Schedule(weekdays = setOf(1, 2, 3, 4, 5)).describe(zone))
        assertEquals("毎週 月・水 7:05", Schedule(weekdays = setOf(3, 1), minute = 5).describe(zone))
        assertEquals("2 時間ごと", Schedule(repeat = RepeatType.INTERVAL, intervalMinutes = 120).describe(zone))
    }

    @Test fun historyNote() {
        val zone = ZoneId.of("Asia/Tokyo")
        val t = LocalDateTime.of(2026, 12, 10, 7, 0).atZone(zone).toInstant().toEpochMilli()
        val t2 = LocalDateTime.of(2026, 12, 11, 7, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(Schedule().historyNote(zone).contains("初めて"))
        val n = Schedule(lastRun = t2, lastOk = false, lastSuccess = t, lastResult = "確認できませんでした").historyNote(zone)
        assertTrue(n, n.contains("前回の実行: 2026年12月11日(金) 7:00（失敗）"))
        assertTrue(n, n.contains("前回の成功: 2026年12月10日(木) 7:00"))
        assertTrue(n, n.contains("前回の結果: 確認できませんでした"))
    }
}
