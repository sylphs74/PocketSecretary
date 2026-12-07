package io.github.sylphs74.pocketsecretary.connect

import android.net.Uri
import io.github.sylphs74.pocketsecretary.connect.GoogleConnector.Companion.fmtTime
import io.github.sylphs74.pocketsecretary.connect.GoogleConnector.Companion.parseDate
import io.github.sylphs74.pocketsecretary.connect.GoogleConnector.Companion.parseDateTime
import io.github.sylphs74.pocketsecretary.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 標準の Office365 連携（Microsoft Graph: Outlook メール・予定表・連絡先・To Do）。
 * 操作の名前と引数は Google 連携と同じ。削除は行わない。
 */
class Office365Connector(private val store: ConnectorStore) : Connector {
    override val id = ID
    override val name = "Office365（Outlook・予定表・連絡先・To Do）"
    override val description = "Microsoft 365 / Outlook.com のメール、予定表、連絡先、Microsoft To Do"
    override val source = "builtin"

    /** 実際に使うクライアント ID とテナント（空欄なら標準のアプリ）。 */
    private fun clientId() = store.setting(ID, "clientId").trim().ifBlank { DEFAULT_CLIENT_ID }
    private fun tenant() = store.setting(ID, "tenant").trim().ifBlank { if (store.setting(ID, "clientId").isBlank()) DEFAULT_TENANT else "common" }

    /** テナントの設定が変わっても反映されるよう、使うたびに作る（トークンは保存先が共通）。 */
    val oauth: OAuth2
        get() {
            val tenant = tenant()
            return OAuth2(
                connectorId = ID,
                store = store,
                authorizeUrl = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/authorize",
                tokenUrl = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/token",
                scopes = SCOPES,
                clientId = { clientId() },
            )
        }

    override fun settings() = listOf(
        SettingField("clientId", "アプリケーション (クライアント) ID（任意）", hint = "空欄なら標準のアプリを使います（ログインだけで使えます）。自分で登録したアプリを使うときだけ入力"),
        SettingField("tenant", "テナント（任意）", hint = "空欄なら標準の組織。自分のアプリを使うときは common か組織のテナント ID"),
    )

    override fun status(): ConnectorStatus = when {
        !GUID.matches(clientId()) ->
            ConnectorStatus.NeedsSetup("クライアント ID は「1a2b3c4d-…」のような 36 文字の ID です（Entra のアプリの「概要」に表示）")
        !oauth.loggedIn() -> ConnectorStatus.NeedsLogin()
        else -> ConnectorStatus.Ready
    }

    override fun operations() = GoogleConnector.OPS

    override suspend fun call(op: String, args: JSONObject): String = when (op) {
        "mail_search" -> mailSearch(args)
        "mail_read" -> mailRead(args.optString("id"))
        "mail_draft" -> mailDraft(args)
        "calendar_list" -> calendarList(args)
        "calendar_create" -> calendarCreate(args)
        "contacts_search" -> contactsSearch(args.optString("query"))
        "contacts_create" -> contactsCreate(args)
        "tasks_list" -> tasksList(args)
        "tasks_create" -> tasksCreate(args)
        "calendar_delete" -> calendarDelete(args)
        "contacts_delete" -> contactsDelete(args)
        "tasks_delete" -> tasksDelete(args)
        else -> throw IOException("Office365 に操作 $op はありません")
    }

    override suspend fun test(): String {
        if (status() != ConnectorStatus.Ready) return super.test()
        val me = api("GET", "/me?\$select=displayName,mail,userPrincipalName")
        return "${me.optString("displayName")}（${me.optString("mail").ifBlank { me.optString("userPrincipalName") }}）としてつながりました"
    }

    private suspend fun api(method: String, path: String, body: JSONObject? = null, extra: Map<String, String> = emptyMap()): JSONObject {
        val token = oauth.accessToken()
        val url = if (path.startsWith("http")) path else GRAPH + path
        val res = Http.request(method, url, mapOf("Authorization" to "Bearer $token") + extra, body?.toString())
        if (res.code == 401) {
            oauth.logout()
            throw NeedLoginException("Office365 のログインが切れました（設定 → 連携 で再ログイン）")
        }
        if (!res.ok) throw IOException(Http.errorMessage(res.code, res.text))
        return runCatching { JSONObject(res.text.ifBlank { "{}" }) }.getOrDefault(JSONObject())
    }

    // ---- メール ----

    private suspend fun mailSearch(a: JSONObject): String {
        val max = a.optInt("max", 10).coerceIn(1, 25)
        val q = a.optString("query")
        val url = Uri.parse("$GRAPH/me/messages").buildUpon()
            .appendQueryParameter("\$top", max.toString())
            .appendQueryParameter("\$select", "id,subject,from,receivedDateTime,bodyPreview,isRead")
            .apply {
                // $search と $orderby は同時に使えない
                if (q.isNotBlank()) appendQueryParameter("\$search", "\"${q.replace("\"", "")}\"")
                else appendQueryParameter("\$orderby", "receivedDateTime desc")
            }
            .build().toString()
        val items = api("GET", url).optJSONArray("value").objects()
        if (items.isEmpty()) return "該当するメールはありません"
        return items.joinToString("\n") { m ->
            val from = m.optJSONObject("from")?.optJSONObject("emailAddress")
            "- id=${m.optString("id")} ${if (!m.optBoolean("isRead", true)) "[未読] " else ""}${fmtTime(m.optString("receivedDateTime"))} / 差出人: ${from?.optString("name")} <${from?.optString("address")}> / 件名: ${m.optString("subject")} / ${m.optString("bodyPreview").take(120)}"
        }
    }

    private suspend fun mailRead(id: String): String {
        if (id.isBlank()) throw IOException("id が必要です")
        val m = api(
            "GET", "/me/messages/${Uri.encode(id)}?\$select=subject,from,toRecipients,receivedDateTime,body",
            extra = mapOf("Prefer" to "outlook.body-content-type=\"text\""),
        )
        val from = m.optJSONObject("from")?.optJSONObject("emailAddress")
        val to = m.optJSONArray("toRecipients").objects().joinToString { it.optJSONObject("emailAddress")?.optString("address").orEmpty() }
        return clip(
            "件名: ${m.optString("subject")}\n差出人: ${from?.optString("name")} <${from?.optString("address")}>\n宛先: $to\n日時: ${fmtTime(m.optString("receivedDateTime"))}\n\n" +
                m.optJSONObject("body")?.optString("content").orEmpty(),
            8000,
        )
    }

    private fun recipients(s: String) = JSONArray().apply {
        s.split(',', ';').map { it.trim() }.filter { it.isNotBlank() }.forEach { put(JSONObject().put("emailAddress", JSONObject().put("address", it))) }
    }

    private suspend fun mailDraft(a: JSONObject): String {
        val subject = a.optString("subject")
        val body = a.optString("body")
        if (body.isBlank() && subject.isBlank()) throw IOException("件名か本文が必要です")
        val msg = JSONObject()
            .put("subject", subject)
            .put("body", JSONObject().put("contentType", "Text").put("content", body))
            .put("toRecipients", recipients(a.optString("to")))
        a.optString("cc").takeIf { it.isNotBlank() }?.let { msg.put("ccRecipients", recipients(it)) }
        // /me/messages への POST は下書きとして保存される（送信しない）
        val r = api("POST", "/me/messages", msg)
        return "Outlook に下書きを作成しました（宛先: ${a.optString("to").ifBlank { "未指定" }} / 件名: $subject / 下書き id=${r.optString("id").take(24)}…）。送信はしていません。"
    }

    // ---- 予定表 ----

    private val utc: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    private suspend fun calendarList(a: JSONObject): String {
        val zone = ZoneId.systemDefault()
        val from = parseDate(a.optString("from"))?.atStartOfDay(zone) ?: ZonedDateTime.now(zone)
        val to = parseDate(a.optString("to"))?.plusDays(1)?.atStartOfDay(zone) ?: from.plusDays(7)
        val url = Uri.parse("$GRAPH/me/calendarView").buildUpon()
            .appendQueryParameter("startDateTime", from.withZoneSameInstant(ZoneOffset.UTC).format(utc) + "Z")
            .appendQueryParameter("endDateTime", to.withZoneSameInstant(ZoneOffset.UTC).format(utc) + "Z")
            .appendQueryParameter("\$orderby", "start/dateTime")
            .appendQueryParameter("\$top", a.optInt("max", 30).coerceIn(1, 100).toString())
            .appendQueryParameter("\$select", "id,subject,start,end,location,isAllDay")
            .build().toString()
        // 時刻は UTC で受け取り、端末のタイムゾーンで表示する
        val query = a.optString("query")
        val items = api("GET", url, extra = mapOf("Prefer" to "outlook.timezone=\"UTC\"")).optJSONArray("value").objects()
            .filter { query.isBlank() || it.optString("subject").contains(query, true) }
        if (items.isEmpty()) return "${from.toLocalDate()}〜${to.toLocalDate().minusDays(1)} の予定はありません"
        return items.joinToString("\n") { e ->
            val s = e.optJSONObject("start")?.optString("dateTime").orEmpty()
            val en = e.optJSONObject("end")?.optString("dateTime").orEmpty()
            val time = if (e.optBoolean("isAllDay")) "${s.take(10)}（終日）" else fmtTime(s) + "〜" + fmtTime(en, timeOnly = true)
            val loc = e.optJSONObject("location")?.optString("displayName").orEmpty()
            "- $time ${e.optString("subject")}${if (loc.isNotBlank()) " @$loc" else ""} id=${e.optString("id")}"
        }
    }

    private suspend fun calendarCreate(a: JSONObject): String {
        val title = a.optString("title").ifBlank { throw IOException("title が必要です") }
        val zone = ZoneId.systemDefault()
        val ev = JSONObject().put("subject", title)
        a.optString("location").takeIf { it.isNotBlank() }?.let { ev.put("location", JSONObject().put("displayName", it)) }
        a.optString("description").takeIf { it.isNotBlank() }?.let { ev.put("body", JSONObject().put("contentType", "Text").put("content", it)) }
        val startStr = a.optString("start")
        if (a.optBoolean("all_day") || startStr.length == 10) {
            val d = parseDate(startStr) ?: throw IOException("start は YYYY-MM-DD か YYYY-MM-DDTHH:MM で指定してください")
            val e = parseDate(a.optString("end"))?.plusDays(1) ?: d.plusDays(1)
            ev.put("isAllDay", true)
            ev.put("start", JSONObject().put("dateTime", "${d}T00:00:00").put("timeZone", "UTC"))
            ev.put("end", JSONObject().put("dateTime", "${e}T00:00:00").put("timeZone", "UTC"))
        } else {
            val s = parseDateTime(startStr, zone) ?: throw IOException("start は YYYY-MM-DDTHH:MM で指定してください")
            val e = parseDateTime(a.optString("end"), zone) ?: s.plusHours(1)
            ev.put("start", JSONObject().put("dateTime", s.withZoneSameInstant(ZoneOffset.UTC).format(utc)).put("timeZone", "UTC"))
            ev.put("end", JSONObject().put("dateTime", e.withZoneSameInstant(ZoneOffset.UTC).format(utc)).put("timeZone", "UTC"))
        }
        api("POST", "/me/events", ev)
        return "Outlook の予定表に「$title」（$startStr）を登録しました"
    }

    private fun needId(a: JSONObject, from: String): String =
        a.optString("id").trim().ifBlank { throw IOException("id（$from で得たもの）が必要です") }

    private suspend fun calendarDelete(a: JSONObject): String {
        val path = "/me/events/${Uri.encode(needId(a, "calendar_list"))}"
        val subject = api("GET", "$path?\$select=subject").optString("subject")
        api("DELETE", path)
        return "Outlook の予定表から「$subject」を削除しました"
    }

    // ---- 連絡先 ----

    private suspend fun contactsSearch(q: String): String {
        if (q.isBlank()) throw IOException("query が必要です")
        // 連絡先の検索条件は組織によって使えないことがあるため、取得してから端末側で絞り込む
        val items = api("GET", "/me/contacts?\$top=500&\$select=id,displayName,emailAddresses,mobilePhone,businessPhones,companyName")
            .optJSONArray("value").objects()
            .filter { c ->
                val hay = listOf(
                    c.optString("displayName"), c.optString("companyName"), c.optString("mobilePhone"),
                    c.optJSONArray("emailAddresses").objects().joinToString { it.optString("address") },
                    c.optJSONArray("businessPhones").strings().joinToString(),
                ).joinToString(" ")
                hay.contains(q, true)
            }.take(20)
        if (items.isEmpty()) return "「$q」に当てはまる連絡先はありません"
        return items.joinToString("\n") { c ->
            val mails = c.optJSONArray("emailAddresses").objects().map { it.optString("address") }
            val phones = listOf(c.optString("mobilePhone")).filter { it.isNotBlank() } + c.optJSONArray("businessPhones").strings()
            val org = c.optString("companyName")
            "- ${c.optString("displayName")}${if (org.isNotBlank()) "（$org）" else ""} メール: ${mails.joinToString().ifBlank { "なし" }} 電話: ${phones.joinToString().ifBlank { "なし" }} id=${c.optString("id")}"
        }
    }

    private suspend fun contactsCreate(a: JSONObject): String {
        val name = a.optString("name").ifBlank { throw IOException("name が必要です") }
        val c = JSONObject().put("givenName", name).put("displayName", name)
        a.optString("email").takeIf { it.isNotBlank() }?.let {
            c.put("emailAddresses", JSONArray().put(JSONObject().put("address", it).put("name", name)))
        }
        a.optString("phone").takeIf { it.isNotBlank() }?.let { c.put("mobilePhone", it) }
        a.optString("company").takeIf { it.isNotBlank() }?.let { c.put("companyName", it) }
        a.optString("note").takeIf { it.isNotBlank() }?.let { c.put("personalNotes", it) }
        api("POST", "/me/contacts", c)
        return "Outlook の連絡先に「$name」を登録しました"
    }

    private suspend fun contactsDelete(a: JSONObject): String {
        val path = "/me/contacts/${Uri.encode(needId(a, "contacts_search"))}"
        val name = api("GET", "$path?\$select=displayName").optString("displayName")
        api("DELETE", path)
        return "Outlook の連絡先から「$name」を削除しました"
    }

    // ---- To Do ----

    private suspend fun defaultListId(): String {
        val lists = api("GET", "/me/todo/lists").optJSONArray("value").objects()
        return (lists.firstOrNull { it.optString("wellknownListName") == "defaultList" } ?: lists.firstOrNull())
            ?.optString("id") ?: throw IOException("To Do のリストが見つかりません")
    }

    private suspend fun tasksList(a: JSONObject): String {
        val listId = defaultListId()
        val filter = if (a.optBoolean("include_completed")) "" else "&\$filter=status ne 'completed'"
        val items = api("GET", "/me/todo/lists/${Uri.encode(listId)}/tasks?\$top=50$filter").optJSONArray("value").objects()
        if (items.isEmpty()) return "未完了のタスクはありません"
        return items.joinToString("\n") { t ->
            val due = t.optJSONObject("dueDateTime")?.optString("dateTime")?.take(10)?.let { " 期限 $it" }.orEmpty()
            "- ${if (t.optString("status") == "completed") "[完了] " else ""}${t.optString("title")}$due id=${t.optString("id")}"
        }
    }

    private suspend fun tasksCreate(a: JSONObject): String {
        val title = a.optString("title").ifBlank { throw IOException("title が必要です") }
        val t = JSONObject().put("title", title)
        a.optString("notes").takeIf { it.isNotBlank() }?.let { t.put("body", JSONObject().put("content", it).put("contentType", "text")) }
        parseDate(a.optString("due"))?.let { t.put("dueDateTime", JSONObject().put("dateTime", "${it}T00:00:00").put("timeZone", "UTC")) }
        api("POST", "/me/todo/lists/${Uri.encode(defaultListId())}/tasks", t)
        return "Microsoft To Do に「$title」を追加しました"
    }

    private suspend fun tasksDelete(a: JSONObject): String {
        val path = "/me/todo/lists/${Uri.encode(defaultListId())}/tasks/${Uri.encode(needId(a, "tasks_list"))}"
        val title = api("GET", path).optString("title")
        api("DELETE", path)
        return "Microsoft To Do から「$title」を削除しました"
    }

    private val GUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    companion object {
        const val ID = "office365"
        /** 標準のアプリ（gradle.properties の secretary.o365.* から。公開版では空＝利用者が入力）。 */
        private val DEFAULT_CLIENT_ID = io.github.sylphs74.pocketsecretary.BuildConfig.O365_CLIENT_ID
        private val DEFAULT_TENANT = io.github.sylphs74.pocketsecretary.BuildConfig.O365_TENANT.ifBlank { "common" }
        private const val GRAPH = "https://graph.microsoft.com/v1.0"
        val SCOPES = listOf(
            "offline_access", "User.Read", "Mail.ReadWrite", "Calendars.ReadWrite", "Contacts.ReadWrite", "Tasks.ReadWrite",
        )
    }
}
