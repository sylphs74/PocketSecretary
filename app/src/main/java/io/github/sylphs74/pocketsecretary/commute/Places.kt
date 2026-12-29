package io.github.sylphs74.pocketsecretary.commute

import android.content.Context
import android.location.Address
import android.location.Geocoder
import io.github.sylphs74.pocketsecretary.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** 自宅・勤務地の位置を調べる・近くの駅を探す。 */
object Places {
    /** 住所・地名から位置を調べる（端末のジオコーダー）。 */
    suspend fun locate(context: Context, text: String): Place = withContext(Dispatchers.IO) {
        val q = text.trim()
        if (q.isEmpty()) throw IOException("住所・地名を入力してください")
        @Suppress("DEPRECATION")
        val a = runCatching { Geocoder(context, Locale.JAPAN).getFromLocationName(q, 1) }.getOrNull()?.firstOrNull()
            ?: throw IOException("「$q」の位置が見つかりませんでした（その場所にいるときに「現在地を使う」でも登録できます）")
        Place(q, area(a), a.latitude, a.longitude)
    }

    /** いまいる場所を登録する（住所の欄には地域名を入れる）。 */
    suspend fun current(context: Context): Place {
        val s = CommuteGeofence.current(context, "")
        val a = withContext(Dispatchers.IO) {
            @Suppress("DEPRECATION")
            runCatching { Geocoder(context, Locale.JAPAN).getFromLocation(s.lat, s.lon, 1) }.getOrNull()?.firstOrNull()
        }
        val area = a?.let { area(it) }.orEmpty()
        return Place(area.ifBlank { "現在地" }, area, s.lat, s.lon)
    }

    /** いまいる場所の住所（番地まで）と正確な位置。住所が分からないときは地域名か空。 */
    suspend fun currentExact(context: Context): Pair<String, Station> {
        val s = CommuteGeofence.current(context, "")
        val a = withContext(Dispatchers.IO) {
            @Suppress("DEPRECATION")
            runCatching { Geocoder(context, Locale.JAPAN).getFromLocation(s.lat, s.lon, 1) }.getOrNull()?.firstOrNull()
        }
        val line = a?.getAddressLine(0)?.removePrefix("日本、")?.replace(Regex("^〒\\d{3}-\\d{4}\\s*"), "")?.trim().orEmpty()
        return line.ifBlank { a?.let { area(it) }.orEmpty() } to s
    }

    /** 地域名（都道府県・市区町村・町名まで。番地は含めない）。 */
    fun area(a: Address): String =
        listOfNotNull(a.adminArea, a.subAdminArea, a.locality, a.subLocality, a.thoroughfare)
            .filter { it.isNotBlank() && it.none(Char::isDigit) }
            .distinct()
            .joinToString("")

    /** 近くの駅：駅・距離（m）・路線または運営会社（分かるものだけ）・情報の出典。 */
    data class Nearby(val station: Station, val distanceM: Int, val operators: List<String>, val credit: String = OSM_CREDIT)

    const val OSM_CREDIT = "© OpenStreetMap contributors"
    const val HEARTRAILS_CREDIT = "HeartRails Express"

    /**
     * 近くの駅を近い順に返す。日本の駅は HeartRails Express（駅データの無料 API。API キー不要）で調べ、
     * 使えないときや見つからないときは OpenStreetMap で調べる。
     */
    suspend fun nearbyStations(p: Place, radiusM: Int = 2_000): List<Nearby> {
        val hr = runCatching { heartRails(p) }.getOrNull()
        if (!hr.isNullOrEmpty()) {
            val within = hr.filter { it.distanceM <= radiusM }
            // 範囲内に無くても、いちばん近い駅がそれほど遠くなければ出す（郊外では駅が遠い）
            return within.ifEmpty { hr.filter { it.distanceM <= 5_000 } }
        }
        return overpass(p, radiusM)
    }

    private suspend fun heartRails(p: Place): List<Nearby> = withContext(Dispatchers.IO) {
        val url = "https://express.heartrails.com/api/json?method=getStations&x=${p.lon}&y=${p.lat}"
        val o = withTimeout(10_000) { Http.getJson(url, mapOf("User-Agent" to "PocketSecretary/2.0 (Android)")) }
        parseHeartRails(o, p.lat, p.lon)
    }

    /** HeartRails Express の結果を読む（同じ名前の駅は 1 つにまとめ、路線を並べる。単体テスト用に公開）。 */
    fun parseHeartRails(o: JSONObject, lat: Double, lon: Double): List<Nearby> {
        val arr = o.optJSONObject("response")?.optJSONArray("station") ?: return emptyList()
        val best = LinkedHashMap<String, Pair<Station, Int>>()
        val lines = HashMap<String, LinkedHashSet<String>>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val name = e.optString("name").trim().removeSuffix("駅")
            val sl = e.optDouble("y", Double.NaN)
            val so = e.optDouble("x", Double.NaN)
            if (name.isBlank() || sl.isNaN() || so.isNaN()) continue
            val d = distanceM(lat, lon, sl, so)
            val cur = best[name]
            if (cur == null || d < cur.second) best[name] = Station(name, sl, so) to d
            e.optString("line").trim().takeIf { it.isNotEmpty() }?.let { lines.getOrPut(name) { LinkedHashSet() }.add(it) }
        }
        return best.entries.sortedBy { it.value.second }
            .map { (name, v) -> Nearby(v.first, v.second, lines[name]?.toList().orEmpty(), HEARTRAILS_CREDIT) }
    }

    /**
     * 近くの駅（OpenStreetMap の Overpass API。API キー不要）を、近い順に返す。
     * 同じ名前の駅（路線ごとに別の点になっている）は、いちばん近いものにまとめ、運営会社を並べる。
     */
    private suspend fun overpass(p: Place, radiusM: Int): List<Nearby> = coroutineScope {
        // 駅は点（node）のほか、駅舎の形（way・relation）で登録されていることもあるので、中心の位置で受け取る
        val a = "around:$radiusM,${p.lat},${p.lon}"
        val q = "[out:json][timeout:12];(" +
            "nwr($a)[railway=station];" +
            "nwr($a)[railway=halt];" +
            "nwr($a)[public_transport=station][train=yes];" +
            "nwr($a)[public_transport=station][subway=yes];" +
            ");out center tags 80;"
        val data = java.net.URLEncoder.encode(q, "UTF-8")
        // 公開サーバーは混むと遅いので、3 秒ずつずらしてほかのサーバーにも頼み、最初に返ってきた結果を使う
        val results = Channel<Result<JSONObject>>(SERVERS.size)
        val jobs = SERVERS.mapIndexed { i, host ->
            launch(Dispatchers.IO) {
                delay(i * 3_000L)
                results.send(runCatching { withTimeout(15_000) { Http.getJson("$host?data=$data", mapOf("User-Agent" to "PocketSecretary/2.0 (Android)")) } })
            }
        }
        var last: Throwable? = null
        repeat(SERVERS.size) {
            results.receive()
                .onSuccess { o -> jobs.forEach { it.cancel() }; return@coroutineScope parseStations(o, p.lat, p.lon) }
                .onFailure { last = it }
        }
        // サーバーが混んでいると、JSON ではなく HTML のエラーページが返る
        val reason = last?.message?.takeIf { !it.contains("<") }?.take(80) ?: "地図のサーバーが混んでいます"
        throw IOException("近くの駅を調べられませんでした（$reason）。少し待ってからもう一度お試しください")
    }

    private val SERVERS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
    )

    /** 長い会社名は、ふだん呼ぶ名前に。 */
    private val OPERATOR_SHORT = mapOf(
        "東日本旅客鉄道" to "JR東日本",
        "東海旅客鉄道" to "JR東海",
        "西日本旅客鉄道" to "JR西日本",
        "九州旅客鉄道" to "JR九州",
        "北海道旅客鉄道" to "JR北海道",
        "四国旅客鉄道" to "JR四国",
        "東京地下鉄" to "東京メトロ",
        "東京都交通局" to "都営",
    )

    /** Overpass の結果を読む（単体テスト用に公開）。 */
    fun parseStations(o: JSONObject, lat: Double, lon: Double): List<Nearby> {
        val arr = o.optJSONArray("elements") ?: return emptyList()
        val best = LinkedHashMap<String, Pair<Station, Int>>()
        val ops = HashMap<String, LinkedHashSet<String>>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val tags = e.optJSONObject("tags") ?: continue
            val name = tags.optString("name:ja").ifBlank { tags.optString("name") }.trim().removeSuffix("駅")
            if (name.isBlank()) continue
            val c = e.optJSONObject("center")
            val sl = c?.optDouble("lat", Double.NaN) ?: e.optDouble("lat", Double.NaN)
            val so = c?.optDouble("lon", Double.NaN) ?: e.optDouble("lon", Double.NaN)
            if (sl.isNaN() || so.isNaN()) continue
            val d = distanceM(lat, lon, sl, so)
            val cur = best[name]
            if (cur == null || d < cur.second) best[name] = Station(name, sl, so) to d
            tags.optString("operator:ja").ifBlank { tags.optString("operator") }
                .split(';').map { it.trim() }.filter { it.isNotEmpty() }
                .forEach { op -> ops.getOrPut(name) { LinkedHashSet() }.add(OPERATOR_SHORT[op] ?: op) }
        }
        return best.entries.sortedBy { it.value.second }.take(10)
            .map { (name, v) -> Nearby(v.first, v.second, ops[name]?.toList().orEmpty()) }
    }

    /** 2 点の距離（m）。 */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2).let { it * it } +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2).let { it * it }
        return (2 * r * Math.asin(Math.sqrt(a))).toInt()
    }
}
