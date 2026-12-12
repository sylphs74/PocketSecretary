package io.github.sylphs74.pocketsecretary.llm

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** AI を呼ぶ処理の種類（使用量の記録の分類）。withContext(UsageTag("通知")) のように付ける。 */
class UsageTag(val name: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<UsageTag>
}

/** 1 回の呼び出しで使ったトークン。cached は input のうちキャッシュで安くなった分。 */
data class Usage(val input: Long, val cached: Long, val output: Long)

/**
 * AI の使用量（トークン）を、日ごと・機能ごと・モデルごとに端末に記録する。
 * どの機能で使っているかを見て、利用料を抑える手がかりにする。
 */
object UsageMeter {
    /** 各社の応答の usage を読む（読めなければ null）。単体テスト用に公開。 */
    fun parse(o: JSONObject?): Usage? {
        o ?: return null
        o.optJSONObject("usage")?.let { u ->
            val input = u.optLong("input_tokens", u.optLong("prompt_tokens", 0))
            val output = u.optLong("output_tokens", u.optLong("completion_tokens", 0))
            val cached = u.optJSONObject("input_tokens_details")?.optLong("cached_tokens")
                ?: u.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens")
                ?: u.optLong("cache_read_input_tokens", 0)
            // Claude は cache_read_input_tokens を input_tokens と別に数える
            val totalIn = if (u.has("cache_read_input_tokens")) input + cached + u.optLong("cache_creation_input_tokens", 0) else input
            if (totalIn == 0L && output == 0L) return null
            return Usage(totalIn, cached, output)
        }
        o.optJSONObject("usageMetadata")?.let { u ->
            val input = u.optLong("promptTokenCount", 0)
            val output = u.optLong("candidatesTokenCount", 0) + u.optLong("thoughtsTokenCount", 0)
            if (input == 0L && output == 0L) return null
            return Usage(input, u.optLong("cachedContentTokenCount", 0), output)
        }
        return null
    }

    private var prefs: android.content.SharedPreferences? = null
    private val day = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE
    private val hour = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH")

    /** 1 日分の記録：分類 → モデル → [回数, 入力, うちキャッシュ, 出力]。 */
    data class Row(val category: String, val model: String, val calls: Long, val input: Long, val cached: Long, val output: Long)

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("usage", Context.MODE_PRIVATE)
    }

    /**
     * 応答の JSON から使用量を読んで記録する（分類は category、無ければ呼び出し側の UsageTag、それも無ければ「その他」）。
     * countCall なら、トークン数が返ってこない呼び出し（読み上げなど）も回数だけ数える。
     */
    suspend fun record(model: String, response: JSONObject?, category: String? = null, countCall: Boolean = false) {
        val u = parse(response) ?: if (countCall) Usage(0, 0, 0) else return
        add(category ?: currentCoroutineContext()[UsageTag]?.name ?: "その他", model, u)
    }

    @Synchronized
    private fun add(category: String, model: String, u: Usage) {
        val p = prefs ?: return
        val key = "d:" + java.time.LocalDate.now().format(day)
        val o = runCatching { JSONObject(p.getString(key, "{}")!!) }.getOrDefault(JSONObject())
        val k = "$category\t${model.ifBlank { "-" }}"
        val a = o.optJSONArray(k)
        val v = LongArray(4) { a?.optLong(it) ?: 0 }
        v[0] += 1; v[1] += u.input; v[2] += u.cached; v[3] += u.output
        o.put(k, org.json.JSONArray(v.toList()))
        val e = p.edit().putString(key, o.toString())
        // 時間ごとの合計（グラフ用。機能ごとに分ける。モデルは分けない）
        val hk = "h:" + java.time.LocalDateTime.now().format(hour)
        val hm = hourly(p.getString(hk, null)).toMutableMap()
        val hv = hm.getOrPut(category) { LongArray(4) }
        hv[0] += 1; hv[1] += u.input; hv[2] += u.cached; hv[3] += u.output
        val ho = JSONObject()
        hm.forEach { (c, v) -> ho.put(c, org.json.JSONArray(v.toList())) }
        e.putString(hk, ho.toString())
        val oldestHour = java.time.LocalDateTime.now().minusDays(8).format(hour)
        p.all.keys.filter { it.startsWith("h:") && it.removePrefix("h:") < oldestHour }.forEach { e.remove(it) }
        // 40 日より前の記録は消す
        val oldest = java.time.LocalDate.now().minusDays(40).format(day)
        p.all.keys.filter { it.startsWith("d:") && it.removePrefix("d:") < oldest }.forEach { e.remove(it) }
        e.apply()
    }

    /** 今日から days 日分を合計した記録。 */
    fun rows(days: Int): List<Row> {
        val p = prefs ?: return emptyList()
        val sum = LinkedHashMap<String, LongArray>()
        for (i in 0 until days) {
            val key = "d:" + java.time.LocalDate.now().minusDays(i.toLong()).format(day)
            val o = runCatching { JSONObject(p.getString(key, "{}")!!) }.getOrNull() ?: continue
            o.keys().forEach { k ->
                val a = o.optJSONArray(k) ?: return@forEach
                val t = sum.getOrPut(k) { LongArray(4) }
                for (j in 0 until 4) t[j] += a.optLong(j)
            }
        }
        return sum.map { (k, v) ->
            val (c, m) = k.split("\t", limit = 2).let { it[0] to it.getOrElse(1) { "-" } }
            Row(c, m, v[0], v[1], v[2], v[3])
        }.sortedByDescending { it.input + it.output }
    }

    /** 1 時間分の記録（機能 → [回数, 入力, うちキャッシュ, 出力]）。以前の形式（機能を分けない配列）は「その他」として読む。 */
    private fun hourly(raw: String?): Map<String, LongArray> {
        raw ?: return emptyMap()
        if (raw.trimStart().startsWith("[")) {
            val a = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyMap()
            return mapOf("その他" to LongArray(4) { a.optLong(it) })
        }
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return o.keys().asSequence().associateWith { k -> o.optJSONArray(k).let { a -> LongArray(4) { a?.optLong(it) ?: 0 } } }
    }

    /**
     * グラフ用の合計（古い順）：今日（days=1）は 1 時間ごと、7 日は 6 時間ごと、それより長いときは 1 日ごと。
     * 値は機能 → [回数, 入力, うちキャッシュ, 出力]。ラベルは区切りの始まりの時刻。
     */
    fun series(days: Int): List<Pair<java.time.LocalDateTime, Map<String, LongArray>>> {
        if (days > 7) return daily(days).map { (d, v) -> d.atStartOfDay() to v }
        val p = prefs
        val step = if (days <= 1) 1L else 6L
        val start = java.time.LocalDate.now().minusDays((days - 1).toLong()).atStartOfDay()
        val count = (days * 24 / step).toInt()
        return (0 until count).map { b ->
            val from = start.plusHours(b * step)
            val t = HashMap<String, LongArray>()
            for (h in 0 until step) {
                hourly(p?.getString("h:" + from.plusHours(h).format(hour), null)).forEach { (c, v) ->
                    val s = t.getOrPut(c) { LongArray(4) }
                    for (j in 0 until 4) s[j] += v[j]
                }
            }
            from to t
        }
    }

    /** 日ごとの合計（古い日から。記録の無い日は空）：機能 → [回数, 入力, うちキャッシュ, 出力]。 */
    fun daily(days: Int): List<Pair<java.time.LocalDate, Map<String, LongArray>>> {
        val p = prefs
        return (days - 1 downTo 0).map { i ->
            val d = java.time.LocalDate.now().minusDays(i.toLong())
            val t = HashMap<String, LongArray>()
            val o = p?.let { runCatching { JSONObject(it.getString("d:" + d.format(day), "{}")!!) }.getOrNull() }
            o?.keys()?.forEach { k ->
                val c = k.substringBefore("\t")
                o.optJSONArray(k)?.let { a -> val s = t.getOrPut(c) { LongArray(4) }; for (j in 0 until 4) s[j] += a.optLong(j) }
            }
            d to t
        }
    }

    fun clear() {
        prefs?.edit()?.clear()?.apply()
    }
}
