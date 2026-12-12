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


    fun init(context: Context) {
    }

    /**
     * 応答の JSON から使用量を読んで記録する（分類は category、無ければ呼び出し側の UsageTag、それも無ければ「その他」）。
     * countCall なら、トークン数が返ってこない呼び出し（読み上げなど）も回数だけ数える。
     */
    suspend fun record(model: String, response: JSONObject?, category: String? = null, countCall: Boolean = false) {
    }

}
