package io.github.sylphs74.pocketsecretary.browser

import android.net.Uri
import io.github.sylphs74.pocketsecretary.llm.ChatClient
import io.github.sylphs74.pocketsecretary.llm.Turn
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** ブラウザ（WebView）を動かすための窓口。BrowserActivity が実装する。 */
interface BrowserDriver {
    suspend fun js(script: String): String
    suspend fun navigate(url: String)
    suspend fun back()
    /** ページの読み込みが落ち着くまで待つ。 */
    suspend fun settle()

    /** 確定（購入・予約・送信など）の前にユーザーに確認する。true なら続ける。 */
    suspend fun confirm(message: String): Boolean

    /** ユーザーに入力や判断を頼み、答え（中止なら null）を受け取る。 */
    suspend fun askUser(message: String): String?
}

/**
 * 指示をブラウザで実行する AI エージェント。1 手ずつページの要約を AI に渡し、返ってきた操作を実行する。
 *
 * 守ること:
 * - 送信・購入・予約・投稿などの確定ボタンは、押す前にユーザーに確認する
 * - アカウントの新規作成はしない（新規登録のボタンは押さない）
 * - パスワードは AI に入力させない。ログインは保存済みのアカウントをアプリが直接入れる
 * - カード番号などのカード情報は入力しない（ユーザーに入力してもらう）
 */
class BrowserAgent(
    private val client: ChatClient,
    private val driver: BrowserDriver,
    private val vault: CredentialVault,
    private val onProgress: (String) -> Unit,
) {
    private val history = ArrayList<String>()

    /** 実行して、最後の報告文を返す。 */
    suspend fun run(task: String, maxSteps: Int = 25): String {
        history.clear()
        for (step in 1..maxSteps) {
            driver.settle()
            val page = runCatching { JSONObject(unquote(driver.js(PageScripts.SNAPSHOT))) }.getOrElse { JSONObject().put("url", "（読み取り失敗）") }
            onProgress("考え中…（$step 手目）")
            val reply = client.chat(SYSTEM, listOf(Turn("user", prompt(task, page, step, maxSteps))), maxTokens = 600).text
            val a = parseAction(reply)
            if (a == null) {
                history += "$step. （操作を読み取れなかった。JSON だけで返すこと）"
                continue
            }
            val kind = a.optString("action")
            val why = a.optString("reason").take(80)
            onProgress(describe(a, page))
            val result: String = when (kind) {
                "done" -> return a.optString("result").ifBlank { "完了しました" }
                "fail" -> return "できませんでした: " + a.optString("result").ifBlank { a.optString("reason") }
                "navigate" -> {
                    val url = a.optString("url").let { if (it.startsWith("http")) it else "https://$it" }
                    driver.navigate(url)
                    "開いた: $url"
                }
                "back" -> { driver.back(); "戻った" }
                "scroll" -> { driver.js(PageScripts.scroll(a.optString("direction", "down") != "up")); "スクロールした" }
                "wait" -> { delay(2_000); "待った" }
                "click" -> click(page, a.optInt("id"))
                "type" -> type(page, a.optInt("id"), a.optString("text"), a.optBoolean("submit"))
                "select" -> unquote(driver.js(PageScripts.select(a.optInt("id"), a.optString("option")))).let { if (it == "ok") "選択した" else "選択できなかった" }
                "login" -> login(page)
                "ask_user" -> {
                    val ans = driver.askUser(a.optString("question").ifBlank { "どうしますか？" }) ?: return "ユーザーが中止しました"
                    "ユーザーの答え: $ans"
                }
                else -> "未対応の操作: $kind"
            }
            history += "$step. $kind${if (a.has("id")) "#" + a.optInt("id") else ""} → $result${if (why.isNotBlank()) "（$why）" else ""}"
        }
        return "手数の上限（$maxSteps 手）に達したため止めました。途中までの状態はブラウザ画面に残っています。"
    }

    private fun element(page: JSONObject, id: Int): JSONObject? =
        page.optJSONArray("elements")?.let { arr -> (0 until arr.length()).map { arr.optJSONObject(it) }.firstOrNull { it?.optInt("id") == id } }

    private suspend fun click(page: JSONObject, id: Int): String {
        val e = element(page, id) ?: return "その番号の要素はない"
        if (e.optBoolean("signup")) return "禁止: アカウントの新規作成はしない。別の方法を探すか fail で終える"
        if (e.optBoolean("confirm")) {
            val ok = driver.confirm("「${e.optString("label").ifBlank { "確定" }}」を押そうとしています。\n${page.optString("title")}\n\n押してよいですか？")
            if (!ok) return "ユーザーが確定を止めた。ここで done にして状況を報告する"
        }
        val r = unquote(driver.js(PageScripts.click(id)))
        return if (r == "ok") "押した「${e.optString("label")}」" else "押せなかった"
    }

    private suspend fun type(page: JSONObject, id: Int, text: String, submit: Boolean): String {
        val e = element(page, id) ?: return "その番号の要素はない"
        if (e.optBoolean("password")) return "禁止: パスワードは入力しない。login 操作を使う"
        if (e.optBoolean("card")) {
            driver.askUser("カード情報の欄があります。カード情報はご自身で入力し、終わったら「続行」を押してください。")
                ?: return "ユーザーが中止した"
            return "カード情報はユーザーが入力した（AI は入力していない）"
        }
        if (page.optBoolean("signupPage")) return "禁止: 新規登録のページでは入力しない"
        val r = unquote(driver.js(PageScripts.type(id, text, submit)))
        return if (r == "ok") "入力した「${text.take(40)}」${if (submit) "して送信" else ""}" else "入力できなかった"
    }

    private suspend fun login(page: JSONObject): String {
        val host = Uri.parse(page.optString("url")).host.orEmpty()
        val c = vault.find(host)
        if (c == null) {
            driver.askUser("$host のアカウントが保存されていません。ログイン情報をご自身で入力してログインし、終わったら「続行」を押してください。（ブラウザ画面の「パスワード」から保存もできます）")
                ?: return "ユーザーが中止した"
            return "ユーザーが自分でログインした（AI は入力していない）"
        }
        val r = unquote(driver.js(PageScripts.fillLogin(c.username, c.password)))
        return if (r.isBlank()) "ログイン欄が見つからない" else "保存済みのアカウント（${c.username}）を入力した。次にログインボタンを押す"
    }

    private fun describe(a: JSONObject, page: JSONObject): String = when (a.optString("action")) {
        "navigate" -> "ページを開いています: ${a.optString("url").take(60)}"
        "click" -> "押しています: ${element(page, a.optInt("id"))?.optString("label")?.take(30).orEmpty()}"
        "type" -> "入力しています: ${a.optString("text").take(30)}"
        "login" -> "保存済みのアカウントでログインしています"
        "scroll" -> "スクロールしています"
        else -> a.optString("reason").ifBlank { a.optString("action") }.take(60)
    }

    private fun prompt(task: String, page: JSONObject, step: Int, max: Int): String = buildString {
        appendLine("【依頼】$task")
        appendLine("【これまでの操作】")
        if (history.isEmpty()) appendLine("（まだ無し）") else history.takeLast(15).forEach { appendLine(it) }
        appendLine("【現在のページ】（$step / $max 手目）")
        appendLine("URL: ${page.optString("url")}")
        appendLine("タイトル: ${page.optString("title")}")
        if (page.optBoolean("loginForm")) appendLine("※ ログイン欄があります（ログインするなら login 操作）")
        appendLine("操作できる要素（[番号] 種類 ラベル / 印）:")
        val arr = page.optJSONArray("elements") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val flags = listOfNotNull(
                "確定".takeIf { e.optBoolean("confirm") }, "新規登録".takeIf { e.optBoolean("signup") },
                "パスワード".takeIf { e.optBoolean("password") }, "カード".takeIf { e.optBoolean("card") },
            )
            append("[${e.optInt("id")}] ${e.optString("tag")}${e.optString("type").takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty()} ${e.optString("label")}")
            e.optString("value").takeIf { it.isNotBlank() }?.let { append(" 値=$it") }
            e.optJSONArray("options")?.let { append(" 選択肢=$it") }
            if (flags.isNotEmpty()) append(" <${flags.joinToString()}>")
            appendLine()
        }
        appendLine("ページの文章（抜粋）:")
        appendLine(page.optString("text").take(2500))
    }

    private fun parseAction(text: String): JSONObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull()
    }

    /** evaluateJavascript の結果は JSON 文字列として返るので外す。 */
    private fun unquote(s: String): String =
        if (s.length >= 2 && s.startsWith("\"")) runCatching { JSONArray("[$s]").getString(0) }.getOrDefault(s) else s

    companion object {
        val SYSTEM = """
あなたはユーザーの依頼をスマホのブラウザで実行するエージェントです。ページの要約を見て、次の 1 手を JSON だけで返してください。
形式: {"action":"…", …, "reason":"理由を短く"}
操作:
- {"action":"navigate","url":"https://…"} ページを開く（検索なら https://www.google.com/search?q=… など）
- {"action":"click","id":番号}
- {"action":"type","id":番号,"text":"入力する文字","submit":true/false}（submit は検索欄などで Enter を押すとき）
- {"action":"select","id":番号,"option":"選択肢の文字"}
- {"action":"scroll","direction":"down"|"up"} / {"action":"back"} / {"action":"wait"}
- {"action":"login"} 保存済みのアカウントでログイン欄を埋める（パスワードはアプリが入力し、あなたには見えない）
- {"action":"ask_user","question":"…"} ユーザーに判断や情報を聞く
- {"action":"done","result":"ユーザーへの報告（何をしたか・分かったこと）"} 完了
- {"action":"fail","result":"できなかった理由"} 続けられない
守ること:
- アカウントの新規作成・会員登録は絶対にしない（<新規登録> の要素は押さない）。
- パスワード欄やカード欄（<パスワード> <カード>）に type しない。ログインは login 操作だけ。カード情報はユーザーに任せる。
- 購入・注文・予約・送信・投稿などの確定（<確定>）は押してよいが、押す前にアプリがユーザーに確認する。依頼に無い確定はしない。
- ファイルのダウンロードはしない。
- 同じ操作を繰り返して進まないときは、別の方法を試すか fail にする。
- 依頼が達成できたら、すぐに done で結果を報告する。
""".trimIndent()
    }
}
