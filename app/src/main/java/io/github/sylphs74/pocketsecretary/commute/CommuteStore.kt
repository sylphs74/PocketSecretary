package io.github.sylphs74.pocketsecretary.commute

import android.content.Context
import io.github.sylphs74.pocketsecretary.data.SecretBox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** 駅 1 つ（名前と、近づいたことを知るための位置。位置が無ければ近づいても分からない）。 */
data class Station(val name: String, val lat: Double = Double.NaN, val lon: Double = Double.NaN) {
    val hasLocation: Boolean get() = !lat.isNaN() && !lon.isNaN()

    fun toJson(): JSONObject = JSONObject().put("name", name).apply {
        if (hasLocation) put("lat", lat).put("lon", lon)
    }

    companion object {
        fun from(o: JSONObject?): Station? {
            o ?: return null
            val n = o.optString("name").trim()
            if (n.isEmpty()) return null
            return Station(n, o.optDouble("lat", Double.NaN), o.optDouble("lon", Double.NaN))
        }
    }
}

/** 通勤の設定（自宅・職場の最寄り駅、乗換駅、公共交通オープンデータのキー）。 */
data class CommuteConfig(
    val enabled: Boolean = false,
    val home: Station? = null,
    val work: Station? = null,
    val transfers: List<Station> = emptyList(),
    /** 駅に近づいたとみなす距離（m）。 */
    val radiusM: Int = 300,
) {
    /** 位置が分かっていて、近づいたことを検知できる駅（id → 駅）。 */
    fun watched(): Map<String, Station> = buildMap {
        home?.takeIf { it.hasLocation }?.let { put(ID_HOME, it) }
        work?.takeIf { it.hasLocation }?.let { put(ID_WORK, it) }
        transfers.forEachIndexed { i, s -> if (s.hasLocation) put("$ID_TRANSFER$i", s) }
    }

    companion object {
        const val ID_HOME = "home"
        const val ID_WORK = "work"
        const val ID_TRANSFER = "transfer"
    }
}

/**
 * 乗換案内に使うサイト（毎回同じサイトで調べ、案内の形をそろえる）。
 * url は出発駅・到着駅・日時を入れた検索結果のページ。
 */
enum class TransitSite(val label: String, val domain: String, val diaInfo: String) {
    YAHOO("Yahoo!乗換案内", "transit.yahoo.co.jp", "https://transit.yahoo.co.jp/diainfo"),
    JORUDAN("ジョルダン乗換案内", "www.jorudan.co.jp", "https://www.jorudan.co.jp/unk/"),
    ;

    fun url(from: String, to: String, t: java.time.LocalDateTime): String {
        val f = enc(from)
        val g = enc(to)
        // 駅名は %E6… のように符号化されるので、String.format には通さない（%E が書式と見なされて失敗する）
        fun two(n: Int) = n.toString().padStart(2, '0')
        return when (this) {
            YAHOO -> "https://transit.yahoo.co.jp/search/result?from=$f&to=$g&y=${t.year}&m=${two(t.monthValue)}&d=${two(t.dayOfMonth)}&hh=${two(t.hour)}&m1=${t.minute / 10}&m2=${t.minute % 10}&type=1&ticket=ic&s=0"
            JORUDAN -> "https://www.jorudan.co.jp/norikae/cgi/nori.cgi?eki1=$f&eki2=$g&Dyy=${t.year}&Dmm=${t.monthValue}&Ddd=${t.dayOfMonth}&Dhh=${t.hour}&Dmn1=${t.minute / 10}&Dmn2=${t.minute % 10}&Cway=0&S=%E6%A4%9C%E7%B4%A2"
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** いま向かっている先（駅に近づいてから数時間だけ覚えておき、乗換駅でも同じゴールで案内する）。 */
data class Trip(val goal: String, val until: Long, val from: String = "")

class CommuteStore(context: Context) {
    private val prefs = context.getSharedPreferences("commute", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<CommuteConfig> = _config

    private fun load(): CommuteConfig = CommuteConfig(
        enabled = prefs.getBoolean("enabled", false),
        home = Station.from(prefs.getString("home", null)?.let { runCatching { JSONObject(it) }.getOrNull() }),
        work = Station.from(prefs.getString("work", null)?.let { runCatching { JSONObject(it) }.getOrNull() }),
        transfers = runCatching {
            val a = JSONArray(prefs.getString("transfers", "[]"))
            (0 until a.length()).mapNotNull { Station.from(a.optJSONObject(it)) }
        }.getOrDefault(emptyList()),
        radiusM = prefs.getInt("radius", 300),
    )

    fun update(transform: (CommuteConfig) -> CommuteConfig) {
        val c = transform(_config.value)
        prefs.edit()
            .putBoolean("enabled", c.enabled)
            .putString("home", c.home?.toJson()?.toString())
            .putString("work", c.work?.toJson()?.toString())
            .putString("transfers", JSONArray().apply { c.transfers.forEach { put(it.toJson()) } }.toString())
            .putInt("radius", c.radiusM)
            .apply()
        _config.value = c
    }

    /** 乗換案内に使うサイト。 */
    var transitSite: TransitSite
        get() = runCatching { TransitSite.valueOf(prefs.getString("transit_site", "") ?: "") }.getOrDefault(TransitSite.YAHOO)
        set(v) { prefs.edit().putString("transit_site", v.name).apply() }

    /** 公共交通オープンデータ（ODPT）のキー（任意。暗号化して保存）。 */
    var odptKey: String
        get() = SecretBox.decrypt(prefs.getString("odpt_key", null))
        set(v) { prefs.edit().putString("odpt_key", SecretBox.encrypt(v.trim())).apply() }

    var trip: Trip?
        get() {
            val g = prefs.getString("trip_goal", null) ?: return null
            val until = prefs.getLong("trip_until", 0)
            return if (System.currentTimeMillis() < until) Trip(g, until, prefs.getString("trip_from", "").orEmpty()) else null
        }
        set(t) {
            prefs.edit().apply {
                if (t == null) remove("trip_goal").remove("trip_until").remove("trip_from")
                else putString("trip_goal", t.goal).putLong("trip_until", t.until).putString("trip_from", t.from)
            }.apply()
        }

    /** 同じ駅で何度も案内しないよう、最後に案内した時刻を覚える。 */
    fun lastAlert(id: String): Long = prefs.getLong("alert_$id", 0)

    fun setLastAlert(id: String, at: Long) {
        prefs.edit().putLong("alert_$id", at).apply()
    }
}
