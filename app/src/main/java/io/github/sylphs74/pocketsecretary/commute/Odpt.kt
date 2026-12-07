package io.github.sylphs74.pocketsecretary.commute

import android.net.Uri
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 公共交通オープンデータ（ODPT、https://developer.odpt.org/）から、運行情報と駅の発車時刻を取る。
 * キーは無料の開発者登録で発行される。対応している鉄道会社の分だけ正確な時刻が分かり、残りは AI の Web 検索で補う。
 */
class Odpt(private val key: String) {

    private suspend fun get(type: String, params: Map<String, String> = emptyMap()): JSONArray {
        val b = Uri.parse("$BASE/$type").buildUpon().appendQueryParameter("acl:consumerKey", key)
        params.forEach { (k, v) -> b.appendQueryParameter(k, v) }
        val res = Http.request("GET", b.build().toString())
        if (!res.ok) throw IOException("公共交通オープンデータ: ${Http.errorMessage(res.code, res.text)}")
        return runCatching { JSONArray(res.text) }.getOrDefault(JSONArray())
    }

    /** 平常どおりでない路線の運行情報（無ければ空）。 */
    suspend fun troubles(): List<String> {
        val arr = get("odpt:TrainInformation")
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val text = ja(o.opt("odpt:trainInformationText"))
            val status = ja(o.opt("odpt:trainInformationStatus"))
            if (status.isBlank() && (text.isBlank() || text.contains("平常"))) return@mapNotNull null
            val line = label(o.optString("odpt:railway")).ifBlank { label(o.optString("odpt:operator")) }
            "- $line：${status.ifBlank { "お知らせ" }} ${text.take(160)}"
        }
    }

    /**
     * 駅名から、その駅に乗り入れる路線ごとの、いまから約 75 分の発車時刻（行き先・種別付き）を文にする。
     * 駅が見つからなければ空。
     */
    suspend fun departures(stationName: String, now: LocalDateTime = LocalDateTime.now()): String {
        val stations = get("odpt:Station", mapOf("dc:title" to stationName.removeSuffix("駅")))
        if (stations.length() == 0) return ""
        val calendars = when (now.dayOfWeek) {
            DayOfWeek.SATURDAY -> setOf("odpt.Calendar:Saturday", "odpt.Calendar:SaturdayHoliday")
            DayOfWeek.SUNDAY -> setOf("odpt.Calendar:Holiday", "odpt.Calendar:SaturdayHoliday")
            else -> setOf("odpt.Calendar:Weekday")
        }
        val from = now.toLocalTime()
        val out = StringBuilder()
        for (i in 0 until stations.length().coerceAtMost(6)) {
            val st = stations.optJSONObject(i) ?: continue
            val id = st.optString("owl:sameAs")
            if (id.isBlank()) continue
            val tables = runCatching { get("odpt:StationTimetable", mapOf("odpt:station" to id)) }.getOrNull() ?: continue
            for (j in 0 until tables.length()) {
                val t = tables.optJSONObject(j) ?: continue
                if (t.optString("odpt:calendar") !in calendars) continue
                val list = t.optJSONArray("odpt:stationTimetableObject") ?: continue
                val next = (0 until list.length()).mapNotNull { k ->
                    val o = list.optJSONObject(k) ?: return@mapNotNull null
                    val time = runCatching { LocalTime.parse(o.optString("odpt:departureTime")) }.getOrNull() ?: return@mapNotNull null
                    val mins = java.time.Duration.between(from, time).toMinutes().let { if (it < -600) it + 1440 else it }
                    if (mins !in 0..75) return@mapNotNull null
                    val dest = o.optJSONArray("odpt:destinationStation")?.let { d -> (0 until d.length()).joinToString("・") { label(d.optString(it)) } }.orEmpty()
                    val type = label(o.optString("odpt:trainType"))
                    "${o.optString("odpt:departureTime")} ${type}${if (dest.isNotBlank()) " ${dest}行" else ""}"
                }.take(6)
                if (next.isEmpty()) continue
                out.append("・").append(label(st.optString("odpt:railway"))).append("（").append(label(t.optString("odpt:railDirection"))).append("方面）: ")
                    .append(next.joinToString(" / ")).append('\n')
            }
        }
        return out.toString().trim()
    }

    private fun ja(v: Any?): String = when (v) {
        is JSONObject -> v.optString("ja").ifBlank { v.optString("en") }
        is String -> v
        else -> ""
    }

    companion object {
        private const val BASE = "https://api.odpt.org/api/v4"

        /** 「odpt.Railway:TokyoMetro.Ginza」→「TokyoMetro Ginza」のように読める形に。 */
        fun label(id: String): String = id.substringAfter(':').replace('.', ' ').trim()
    }
}
