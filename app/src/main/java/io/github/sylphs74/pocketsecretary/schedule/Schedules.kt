package io.github.sylphs74.pocketsecretary.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 定期実行の一覧を保存し、次に実行するものに合わせてアラームを 1 つだけ掛ける。
 * 正確なアラームが許可されていなければ、省電力に配慮した（数分ずれることがある）アラームにする。
 */
class Schedules(private val context: Context) {
    private val file = File(context.filesDir, "schedules.json")
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<Schedule>> = _list

    fun get(id: String): Schedule? = _list.value.firstOrNull { it.id == id }

    /** 追加または更新（次回の実行時刻を計算し直す）。1 回だけで過去の日時なら無効にして保存する。 */
    @Synchronized
    fun upsert(s: Schedule): Schedule {
        val now = System.currentTimeMillis()
        val next = if (s.enabled) s.computeNext(now) else null
        val fixed = s.copy(nextRun = next ?: 0, enabled = s.enabled && next != null)
        val list = _list.value
        _list.value = if (list.any { it.id == s.id }) list.map { if (it.id == s.id) fixed else it } else list + fixed
        persistAndArm()
        return fixed
    }

    @Synchronized
    fun delete(id: String) {
        _list.value = _list.value.filterNot { it.id == id }
        persistAndArm()
    }

    fun setEnabled(id: String, on: Boolean): Schedule? = get(id)?.let { upsert(it.copy(enabled = on)) }

    /** 実行したことを記録し、次回を決める（1 回だけなら無効にする）。 */
    @Synchronized
    fun markRun(id: String, at: Long, result: String, ok: Boolean) {
        _list.value = _list.value.map { s ->
            if (s.id != id) s
            else {
                val ran = s.copy(lastRun = at, lastResult = result.take(2000), lastOk = ok, lastSuccess = if (ok) at else s.lastSuccess)
                val next = ran.computeNext(at)
                ran.copy(nextRun = next ?: 0, enabled = ran.enabled && next != null)
            }
        }
        persistAndArm()
    }

    /** 時刻になったもの（2 時間以上前に逃したものは実行せず次回へ回す）。 */
    fun due(now: Long): List<Schedule> =
        _list.value.filter { it.enabled && it.nextRun > 0 && it.nextRun <= now + 30_000 && now - it.nextRun < GRACE_MS }

    /** 端末の再起動・時刻変更のあと。逃したものの次回を計算し直し、アラームを掛け直す。 */
    @Synchronized
    fun refreshAll() {
        val now = System.currentTimeMillis()
        _list.value = _list.value.map { s ->
            if (!s.enabled) s
            else if (s.nextRun == 0L || now - s.nextRun >= GRACE_MS) {
                val next = s.computeNext(now)
                s.copy(nextRun = next ?: 0, enabled = next != null)
            } else s
        }
        persistAndArm()
    }

    fun canExact(): Boolean = runCatching { alarms.canScheduleExactAlarms() }.getOrDefault(false)

    private fun persistAndArm() {
        save(_list.value)
        arm()
    }

    /** いちばん近い実行時刻にアラームを 1 つ掛ける（無ければ解除）。 */
    fun arm() {
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, ScheduleAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val next = _list.value.filter { it.enabled && it.nextRun > 0 }.minOfOrNull { it.nextRun }
        if (next == null) {
            alarms.cancel(pi)
            return
        }
        try {
            if (canExact()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        } catch (e: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }
    }

    // ---- 保存 ----

    private fun save(list: List<Schedule>) = runCatching {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject()
                    .put("id", s.id).put("title", s.title).put("kind", s.kind.name)
                    .put("content", s.content).put("action", s.action).put("provider", s.provider).put("model", s.model)
                    .put("repeat", s.repeat.name).put("hour", s.hour).put("minute", s.minute)
                    .put("weekdays", JSONArray(s.weekdays.sorted()))
                    .put("intervalMinutes", s.intervalMinutes).put("onceAt", s.onceAt).put("dayOfMonth", s.dayOfMonth)
                    .put("enabled", s.enabled).put("createdAt", s.createdAt).put("lastRun", s.lastRun)
                    .put("nextRun", s.nextRun).put("lastResult", s.lastResult)
                    .put("lastOk", s.lastOk).put("lastSuccess", s.lastSuccess)
            )
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }

    private fun load(): List<Schedule> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val wd = o.optJSONArray("weekdays")
            Schedule(
                id = o.optString("id"),
                title = o.optString("title"),
                kind = runCatching { ScheduleKind.valueOf(o.optString("kind")) }.getOrDefault(ScheduleKind.REMINDER),
                content = o.optString("content"),
                action = o.optString("action"),
                provider = o.optString("provider"),
                model = o.optString("model"),
                repeat = runCatching { RepeatType.valueOf(o.optString("repeat")) }.getOrDefault(RepeatType.DAILY),
                hour = o.optInt("hour", 7),
                minute = o.optInt("minute", 0),
                weekdays = (0 until (wd?.length() ?: 0)).map { wd!!.optInt(it) }.filter { it in 1..7 }.toSet(),
                intervalMinutes = o.optInt("intervalMinutes", 60),
                onceAt = o.optLong("onceAt"),
                dayOfMonth = o.optInt("dayOfMonth", 1),
                enabled = o.optBoolean("enabled", true),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                lastRun = o.optLong("lastRun"),
                nextRun = o.optLong("nextRun"),
                lastResult = o.optString("lastResult"),
                lastOk = o.optBoolean("lastOk", true),
                // 以前の版は成功を記録していなかったので、結果が失敗の文でなければ前回の実行を成功とみなす
                lastSuccess = if (o.has("lastSuccess")) o.optLong("lastSuccess") else o.optLong("lastRun").takeIf { !o.optString("lastResult").contains("に失敗しました") } ?: 0L,
            )
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val GRACE_MS = 2 * 3_600_000L
    }
}
