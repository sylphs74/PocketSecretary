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
/**
 * 自宅・勤務地。address は利用者が入れた住所や地名、area は地域（都道府県・市区町村・町名まで。番地は含めない）。
 * AI には area だけを伝える（天気など地域で答えが変わることに使う）。
 */
data class Place(val address: String, val area: String, val lat: Double, val lon: Double) {
    fun toJson(): JSONObject = JSONObject().put("address", address).put("area", area).put("lat", lat).put("lon", lon)

    companion object {
        fun from(o: JSONObject?): Place? {
            o ?: return null
            val lat = o.optDouble("lat", Double.NaN)
            val lon = o.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return null
            return Place(o.optString("address"), o.optString("area"), lat, lon)
        }
    }
}

data class CommuteConfig(
    val enabled: Boolean = false,
    /** 自宅・勤務地（最寄り駅を近くから探す・地域の情報を答えるのに使う）。 */
    val homePlace: Place? = null,
    val workPlace: Place? = null,
    val home: Station? = null,
    val work: Station? = null,
    val transfers: List<Station> = emptyList(),
    /** 駅に近づいたとみなす距離（m）。 */
    val radiusM: Int = 300,
    /**
     * 位置の確認を併用する：端末のジオフェンスに加えて、数分ごとに大まかな位置（Wi-Fi・基地局）を受け取り、駅との距離を自分で測る。
     * ジオフェンスの知らせが来ない・遅れる端末でも気づけるようにする（電池は少し多く使う）。
     */
    val locationAssist: Boolean = true,
    /** ふだんの乗換駅を経由しないルートを選ぶのは、この分数以上早く着くときだけ（0 なら、いちばん早いルート）。 */
    val gainMinutes: Int = 5,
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

    /** 経由駅を URL で指定できるか（Yahoo!乗換案内の via）。 */
    val supportsVia: Boolean get() = this == YAHOO

    /** 検索結果のページ。via は経由駅（指定できるサイトだけ。最大 3 駅）。 */
    fun url(from: String, to: String, t: java.time.LocalDateTime, via: List<String> = emptyList()): String {
        val f = enc(from)
        val g = enc(to)
        val v = if (supportsVia) via.take(3).joinToString("") { "&via=" + enc(it) } else ""
        // 駅名は %E6… のように符号化されるので、String.format には通さない（%E が書式と見なされて失敗する）
        fun two(n: Int) = n.toString().padStart(2, '0')
        return when (this) {
            YAHOO -> "https://transit.yahoo.co.jp/search/result?from=$f&to=$g&y=${t.year}&m=${two(t.monthValue)}&d=${two(t.dayOfMonth)}&hh=${two(t.hour)}&m1=${t.minute / 10}&m2=${t.minute % 10}&type=1&ticket=ic&s=0$v"
            JORUDAN -> "https://www.jorudan.co.jp/norikae/cgi/nori.cgi?eki1=$f&eki2=$g&Dyy=${t.year}&Dmm=${t.monthValue}&Ddd=${t.dayOfMonth}&Dhh=${t.hour}&Dmn1=${t.minute / 10}&Dmn2=${t.minute % 10}&Cway=0&S=%E6%A4%9C%E7%B4%A2"
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** いま向かっている先（駅に近づいてから数時間だけ覚えておき、乗換駅でも同じゴールで案内する）。 */
data class Trip(val goal: String, val until: Long, val from: String = "", val route: String = "") {
    /**
     * 調べたルートで、[station] 駅で列車を乗り換えるか。ルートがまだ無い（調べていない・失敗した）ときは null。
     * 直通運転などで乗り換えずに通り過ぎる乗換駅では false になり、そこでは案内しない。
     */
    fun changesAt(station: String): Boolean? = changesAt(route, station)

    companion object {
        fun changesAt(route: String, station: String): Boolean? {
            val lines = route.lines().map { it.trim() }
            // 案内の形（「乗換：」「到着：」の行）になっていなければ判断しない
            if (lines.none { it.startsWith("乗換") } || lines.none { it.startsWith("到着") }) return null
            val name = station.trim().removeSuffix("駅")
            val at = Regex("(^|[\\s：:、・→（(])" + Regex.escape(name) + "駅")
            return lines.filter { it.startsWith("乗換") }.any { at.containsMatchIn(it) }
        }
    }
}

class CommuteStore(context: Context) {
    private val prefs = context.getSharedPreferences("commute", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<CommuteConfig> = _config

    private fun load(): CommuteConfig = CommuteConfig(
        enabled = prefs.getBoolean("enabled", false),
        homePlace = Place.from(prefs.getString("home_place", null)?.let { runCatching { JSONObject(it) }.getOrNull() }),
        workPlace = Place.from(prefs.getString("work_place", null)?.let { runCatching { JSONObject(it) }.getOrNull() }),
        home = Station.from(prefs.getString("home", null)?.let { runCatching { JSONObject(it) }.getOrNull() }),
        work = Station.from(prefs.getString("work", null)?.let { runCatching { JSONObject(it) }.getOrNull() }),
        transfers = runCatching {
            val a = JSONArray(prefs.getString("transfers", "[]"))
            (0 until a.length()).mapNotNull { Station.from(a.optJSONObject(it)) }
        }.getOrDefault(emptyList()),
        radiusM = prefs.getInt("radius", 300),
        locationAssist = prefs.getBoolean("location_assist", true),
        gainMinutes = prefs.getInt("gain_minutes", 5),
    )

    fun update(transform: (CommuteConfig) -> CommuteConfig) {
        val c = transform(_config.value)
        prefs.edit()
            .putBoolean("enabled", c.enabled)
            .putString("home_place", c.homePlace?.toJson()?.toString())
            .putString("work_place", c.workPlace?.toJson()?.toString())
            .putString("home", c.home?.toJson()?.toString())
            .putString("work", c.work?.toJson()?.toString())
            .putString("transfers", JSONArray().apply { c.transfers.forEach { put(it.toJson()) } }.toString())
            .putInt("radius", c.radiusM)
            .putBoolean("location_assist", c.locationAssist)
            .putInt("gain_minutes", c.gainMinutes)
            .apply()
        // 駅や範囲が変わったら、範囲の中にいたかどうかは測り直す
        if (c.home != _config.value.home || c.work != _config.value.work || c.transfers != _config.value.transfers || c.radiusM != _config.value.radiusM) clearInside()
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
            return if (System.currentTimeMillis() < until) {
                Trip(g, until, prefs.getString("trip_from", "").orEmpty(), prefs.getString("trip_route", "").orEmpty())
            } else null
        }
        set(t) {
            prefs.edit().apply {
                if (t == null) remove("trip_goal").remove("trip_until").remove("trip_from").remove("trip_route")
                else putString("trip_goal", t.goal).putLong("trip_until", t.until).putString("trip_from", t.from).putString("trip_route", t.route)
            }.apply()
        }

    /** 同じ駅で何度も案内しないよう、最後に案内した時刻を覚える。 */
    fun lastAlert(id: String): Long = prefs.getLong("alert_$id", 0)

    fun setLastAlert(id: String, at: Long) {
        prefs.edit().putLong("alert_$id", at).apply()
    }

    /** 位置の確認で、その駅の範囲の中にいたか（null = まだ分からない）。範囲の外 → 中に変わったときだけ案内する。 */
    fun inside(id: String): Boolean? = if (prefs.contains("inside_$id")) prefs.getBoolean("inside_$id", false) else null

    fun setInside(id: String, v: Boolean) {
        prefs.edit().putBoolean("inside_$id", v).apply()
    }

    fun clearInside() {
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("inside_") }.forEach { e.remove(it) }
        e.apply()
    }

    /** ジオフェンスの登録の結果（設定画面に出す）。 */
    private val _registration = MutableStateFlow(prefs.getString("registration", "").orEmpty())
    val registration: StateFlow<String> = _registration

    fun setRegistration(text: String) {
        _registration.value = text
        prefs.edit().putString("registration", text).apply()
    }
}
