package io.github.sylphs74.pocketsecretary.connect

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import com.sun.mail.imap.IMAPFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.search.AndTerm
import javax.mail.search.BodyTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FlagTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.NotTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm
import javax.mail.search.RecipientStringTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

/**
 * 標準の Google 連携。Google Cloud コンソールでの登録は不要。
 * - 予定・連絡先：端末に追加した Google アカウントの同期データ（端末のカレンダー・連絡先）を、端末の許可だけで使う
 * - メール：Gmail の IMAP に、メールアドレスとアプリ パスワードで接続（本文の参照と下書きの作成。送信はしない）
 * 削除は行わない。タスク（Google ToDo リスト）は対象外。
 */
class GoogleConnector(private val context: Context, private val store: ConnectorStore) : Connector {
    override val id = ID
    override val name = "Google（Gmail・カレンダー・連絡先）"
    override val description = "端末の Google アカウントの予定・連絡先と、Gmail（アプリ パスワード）のメール"
    override val source = "builtin"

    override fun settings() = listOf(
        SettingField("address", "Gmail のアドレス", hint = "メールの参照と下書きに使います。予定・連絡先の登録先の Google アカウントにもなります"),
        SettingField(
            "app_password", "Gmail のアプリ パスワード", secret = true,
            hint = "Google アカウント → セキュリティ → 2 段階認証プロセス → アプリ パスワード で作った 16 文字",
        ),
    )

    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun calendarOk() = granted(Manifest.permission.READ_CALENDAR)
    private fun contactsOk() = granted(Manifest.permission.READ_CONTACTS)
    private fun address() = store.setting(ID, "address").trim()
    private fun appPassword() = store.setting(ID, "app_password").replace(" ", "")
    private fun mailOk() = address().contains("@") && appPassword().isNotBlank()

    /** 予定・連絡先の端末の許可がそろっているか（無ければ連携画面で許可を求める）。 */
    fun devicePermitted() = calendarOk() && contactsOk() &&
        granted(Manifest.permission.WRITE_CALENDAR) && granted(Manifest.permission.WRITE_CONTACTS)

    override fun status(): ConnectorStatus {
        val parts = buildList {
            if (calendarOk()) add("予定")
            if (contactsOk()) add("連絡先")
            if (mailOk()) add("メール")
        }
        if (parts.isEmpty()) {
            return ConnectorStatus.NeedsSetup("予定・連絡先は「端末の予定・連絡先を使う」で許可、メールはアドレスとアプリ パスワードを入力してください")
        }
        return ConnectorStatus.Ready
    }

    /** 状態の補足（使える範囲）。 */
    fun scopeText(): String = buildList {
        add(if (calendarOk()) "予定 ✓" else "予定 ×")
        add(if (contactsOk()) "連絡先 ✓" else "連絡先 ×")
        add(if (mailOk()) "メール ✓" else "メール ×")
    }.joinToString("　")

    override fun operations(): List<Operation> = OPS.filter { o ->
        when {
            o.id.startsWith("mail_") -> mailOk()
            o.id.startsWith("calendar_") -> calendarOk()
            o.id.startsWith("contacts_") -> contactsOk()
            else -> false
        }
    }

    override suspend fun call(op: String, args: JSONObject): String = withContext(Dispatchers.IO) {
        when (op) {
            "mail_search" -> mail { mailSearch(it, args) }
            "mail_read" -> mail { mailRead(it, args.optString("id")) }
            "mail_draft" -> mail { mailDraft(it, args) }
            "calendar_list" -> { needCalendar(); calendarList(args) }
            "calendar_create" -> { needCalendar(write = true); calendarCreate(args) }
            "contacts_search" -> { needContacts(); contactsSearch(args.optString("query")) }
            "contacts_create" -> { needContacts(write = true); contactsCreate(args) }
            "calendar_delete" -> { needCalendar(write = true); calendarDelete(args) }
            "contacts_delete" -> { needContacts(write = true); contactsDelete(args) }
            "tasks_list", "tasks_create", "tasks_delete" -> throw IOException("Google ToDo リストには対応していません")
            else -> throw IOException("Google に操作 $op はありません")
        }
    }

    /** 予定・連絡先・メールのそれぞれを、読み取りだけで試す。1 つでも使えれば OK、使えない理由も添える。 */
    override suspend fun test(): String = withContext(Dispatchers.IO) {
        val ok = ArrayList<String>()
        val ng = ArrayList<String>()
        if (calendarOk()) {
            runCatching { googleCalendars().size }
                .onSuccess { n -> if (n > 0) ok += "予定（カレンダー $n 件）" else ng += "予定：端末に Google のカレンダーがありません（端末の設定 → アカウント で同期を ON）" }
                .onFailure { ng += "予定：${it.message}" }
        } else ng += "予定：端末のカレンダーの利用が未許可"
        if (contactsOk()) {
            runCatching {
                context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID), null, null, null)?.use { it.count } ?: 0
            }.onSuccess { n -> ok += "連絡先（$n 件）" }.onFailure { ng += "連絡先：${it.message}" }
        } else ng += "連絡先：端末の連絡先の利用が未許可"
        if (mailOk()) {
            runCatching {
                mail { box ->
                    val f = box.inbox
                    f.open(Folder.READ_ONLY)
                    try { f.messageCount to f.unreadMessageCount } finally { runCatching { f.close(false) } }
                }
            }.onSuccess { (n, u) -> ok += "メール（受信トレイ $n 通・未読 $u 通）" }.onFailure { ng += "メール：${it.message}" }
        } else ng += "メール：Gmail のアドレスとアプリ パスワードが未入力"
        if (ok.isEmpty()) throw IOException(ng.joinToString("\n"))
        "使えます：" + ok.joinToString("・") + if (ng.isEmpty()) "" else "\n使えません：" + ng.joinToString("\n")
    }

    private fun needCalendar(write: Boolean = false) {
        if (!calendarOk() || write && !granted(Manifest.permission.WRITE_CALENDAR)) {
            throw IOException("端末のカレンダーの利用が許可されていません（設定 → 外部サービス連携 → Google で許可）")
        }
    }

    private fun needContacts(write: Boolean = false) {
        if (!contactsOk() || write && !granted(Manifest.permission.WRITE_CONTACTS)) {
            throw IOException("端末の連絡先の利用が許可されていません（設定 → 外部サービス連携 → Google で許可）")
        }
    }

    // ===================== メール（Gmail の IMAP） =====================

    private class Mailbox(val store: Store) {
        private val folders by lazy { (store.defaultFolder.list("*").toList()).filterIsInstance<IMAPFolder>() }
        private fun special(attr: String) = folders.firstOrNull { f -> f.attributes.any { it.equals(attr, true) } }
        val inbox: IMAPFolder get() = store.getFolder("INBOX") as IMAPFolder
        val all: IMAPFolder get() = special("\\All") ?: inbox

        /** id の頭の文字（i＝受信トレイ、a＝すべてのメール、s＝送信済み、d＝下書き、t＝スター付き）からフォルダーを選ぶ。 */
        fun byKey(k: Char): IMAPFolder = when (k) {
            'a' -> all
            's' -> special("\\Sent") ?: inbox
            'd' -> special("\\Drafts") ?: inbox
            't' -> special("\\Flagged") ?: inbox
            else -> inbox
        }
        val drafts: IMAPFolder get() = special("\\Drafts") ?: throw IOException("Gmail の下書きフォルダーが見つかりません（IMAP の設定を確認してください）")
    }

    private fun <T> mail(block: (Mailbox) -> T): T {
        if (!mailOk()) throw IOException("Gmail のアドレスとアプリ パスワードが未設定です（設定 → 外部サービス連携 → Google）")
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", IMAP_HOST)
            put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.ssl.checkserveridentity", "true")
            put("mail.imaps.connectiontimeout", "15000")
            put("mail.imaps.timeout", "30000")
            put("mail.imaps.peek", "true") // 読んでも既読にしない
            put("mail.mime.decodetext.strict", "false")
            put("mail.mime.charset", "UTF-8")
        }
        val session = Session.getInstance(props)
        val st = session.getStore("imaps")
        try {
            st.connect(IMAP_HOST, 993, address(), appPassword())
        } catch (e: AuthenticationFailedException) {
            throw IOException("Gmail にログインできません。アドレスとアプリ パスワード、Gmail の IMAP が有効かを確認してください")
        }
        try {
            return block(Mailbox(st))
        } finally {
            runCatching { st.close() }
        }
    }

    /** 検索語を IMAP の標準の検索条件に直したもの。 */
    private class MailQuery(val folderKey: Char, val term: SearchTerm?)

    /**
     * Gmail と同じ書き方の検索語（from: to: subject: is:unread is:starred newer_than:2d after:2026/12/01 in:sent など）を、
     * IMAP の標準の検索条件に直す。それ以外の語は、件名・差出人・本文のどれかに含むものを探す。
     */
    private fun parseQuery(q: String): MailQuery {
        var folder = 'i'
        val terms = ArrayList<SearchTerm>()
        val zone = ZoneId.systemDefault()
        fun date(v: String): java.util.Date? = runCatching {
            java.util.Date.from(LocalDate.parse(v.replace('/', '-').let { d ->
                d.split('-').let { p -> if (p.size == 3) "%04d-%02d-%02d".format(p[0].toInt(), p[1].toInt(), p[2].toInt()) else d }
            }).atStartOfDay(zone).toInstant())
        }.getOrNull()
        // "…" で囲んだ語はひとまとまりに
        val tokens = Regex("(\\S+:\"[^\"]*\"|\"[^\"]*\"|\\S+)").findAll(q).map { it.value }.toList()
        for (raw in tokens) {
            val tok = raw.trim()
            if (tok.isEmpty() || tok.equals("OR", true) || tok.equals("AND", true)) continue
            val neg = tok.startsWith("-")
            val t = tok.removePrefix("-")
            val key = t.substringBefore(':', "").lowercase()
            val v = t.substringAfter(':', t).trim('"')
            val term: SearchTerm? = when (key) {
                "is" -> when (v.lowercase()) {
                    "unread" -> FlagTerm(Flags(Flags.Flag.SEEN), false)
                    "read" -> FlagTerm(Flags(Flags.Flag.SEEN), true)
                    "starred", "flagged" -> FlagTerm(Flags(Flags.Flag.FLAGGED), true)
                    else -> null
                }
                "in", "label" -> {
                    folder = when (v.lowercase()) {
                        "inbox" -> 'i'
                        "anywhere", "all", "all mail" -> 'a'
                        "sent" -> 's'
                        "drafts", "draft" -> 'd'
                        "starred" -> 't'
                        else -> folder
                    }
                    null
                }
                "from" -> FromStringTerm(v)
                "to" -> RecipientStringTerm(Message.RecipientType.TO, v)
                "cc" -> RecipientStringTerm(Message.RecipientType.CC, v)
                "subject" -> SubjectTerm(v)
                "after", "since" -> date(v)?.let { ReceivedDateTerm(ComparisonTerm.GE, it) }
                "before" -> date(v)?.let { ReceivedDateTerm(ComparisonTerm.LT, it) }
                "newer_than", "older_than" -> {
                    val n = v.dropLast(1).toLongOrNull()
                    val d = n?.let {
                        val now = ZonedDateTime.now(zone)
                        when (v.lastOrNull()?.lowercaseChar()) {
                            'd' -> now.minusDays(it)
                            'm' -> now.minusMonths(it)
                            'y' -> now.minusYears(it)
                            'h' -> now.minusHours(it)
                            else -> null
                        }
                    }
                    d?.let { ReceivedDateTerm(if (key == "newer_than") ComparisonTerm.GE else ComparisonTerm.LT, java.util.Date.from(it.toInstant())) }
                }
                "has", "category", "larger", "smaller", "filename" -> null
                else -> v.takeIf { it.isNotBlank() }?.let { w -> OrTerm(arrayOf(SubjectTerm(w), FromStringTerm(w), BodyTerm(w))) }
            }
            if (term != null) terms += if (neg) NotTerm(term) else term
        }
        val all = when (terms.size) {
            0 -> null
            1 -> terms[0]
            else -> AndTerm(terms.toTypedArray())
        }
        return MailQuery(folder, all)
    }

    /** Gmail と同じ書き方の検索語で、新しい順に探す（id は「フォルダーの頭文字＋番号」）。 */
    private fun mailSearch(box: Mailbox, a: JSONObject): String {
        val max = a.optInt("max", 10).coerceIn(1, 20)
        val q = parseQuery(a.optString("query"))
        val folder = box.byKey(q.folderKey)
        folder.open(Folder.READ_ONLY)
        try {
            val count = folder.messageCount
            if (count <= 0) return "該当するメールはありません（${folderLabel(q.folderKey)}は空です）"
            val found: Array<Message> = if (q.term == null) {
                folder.getMessages((count - max + 1).coerceAtLeast(1), count)
            } else {
                // 全件の検索は重いので、新しい方から最大 2000 通の範囲で探す
                val from = (count - 1999).coerceAtLeast(1)
                folder.search(q.term, folder.getMessages(from, count))
            }
            if (found.isEmpty()) return "条件に当てはまるメールはありません（${folderLabel(q.folderKey)}）"
            val msgs = found.sortedByDescending { it.messageNumber }.take(max).toTypedArray()
            folder.fetch(msgs, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            return msgs.sortedByDescending { it.sentDate?.time ?: it.receivedDate?.time ?: 0L }.joinToString("\n") { m ->
                val uid = folder.getUID(m)
                val unread = !m.isSet(Flags.Flag.SEEN)
                "- id=${q.folderKey}$uid ${if (unread) "[未読] " else ""}${(m.sentDate ?: m.receivedDate)?.let { fmtMillis(it.time) }.orEmpty()} / 差出人: ${from(m)} / 件名: ${m.subject.orEmpty()}"
            }
        } finally {
            runCatching { folder.close(false) }
        }
    }

    private fun folderLabel(k: Char) = when (k) {
        'a' -> "すべてのメール"
        's' -> "送信済み"
        'd' -> "下書き"
        't' -> "スター付き"
        else -> "受信トレイ"
    }

    private fun mailRead(box: Mailbox, id: String): String {
        val raw = id.trim()
        val key = raw.firstOrNull()?.takeIf { it.isLetter() } ?: 'a'
        val uid = raw.dropWhile { it.isLetter() }.toLongOrNull() ?: throw IOException("id（mail_search で得た id）が必要です")
        val folder = box.byKey(key)
        folder.open(Folder.READ_ONLY)
        try {
            val m = folder.getMessageByUID(uid) ?: throw IOException("id=$id のメールが見つかりません")
            val to = runCatching { m.getRecipients(Message.RecipientType.TO)?.joinToString { addr(it) } }.getOrNull().orEmpty()
            val body = runCatching { plainText(m) }.getOrNull().orEmpty().trim()
            return clip(
                "件名: ${m.subject.orEmpty()}\n差出人: ${from(m)}\n宛先: $to\n日時: ${m.sentDate?.let { fmtMillis(it.time) }.orEmpty()}\n\n$body",
                8000,
            )
        } finally {
            runCatching { folder.close(false) }
        }
    }

    private fun mailDraft(box: Mailbox, a: JSONObject): String {
        val to = a.optString("to")
        val subject = a.optString("subject")
        val body = a.optString("body")
        if (body.isBlank() && subject.isBlank()) throw IOException("件名か本文が必要です")
        val session = Session.getInstance(Properties())
        val msg = MimeMessage(session).apply {
            setFrom(InternetAddress(address()))
            if (to.isNotBlank()) setRecipients(Message.RecipientType.TO, InternetAddress.parse(to, false))
            a.optString("cc").takeIf { it.isNotBlank() }?.let { setRecipients(Message.RecipientType.CC, InternetAddress.parse(it, false)) }
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
            sentDate = java.util.Date()
            setFlag(Flags.Flag.DRAFT, true)
            saveChanges()
        }
        val drafts = box.drafts
        drafts.open(Folder.READ_WRITE)
        try {
            drafts.appendMessages(arrayOf<Message>(msg))
        } finally {
            runCatching { drafts.close(false) }
        }
        return "Gmail に下書きを作成しました（宛先: ${to.ifBlank { "未指定" }} / 件名: $subject）。送信はしていません。"
    }

    private fun addr(a: javax.mail.Address): String =
        (a as? InternetAddress)?.let { ia -> ia.personal?.let { "$it <${ia.address}>" } ?: ia.address } ?: a.toString()

    private fun from(m: Message) = runCatching { m.from?.joinToString { addr(it) } }.getOrNull().orEmpty()

    /** text/plain の本文を探して取り出す（無ければ HTML からタグを除く）。 */
    private fun plainText(p: Part): String? {
        if (p.isMimeType("text/plain")) return p.content as? String
        if (p.isMimeType("multipart/*")) {
            val mp = p.content as? Multipart ?: return null
            val parts = (0 until mp.count).map { mp.getBodyPart(it) }
            parts.firstOrNull { it.isMimeType("text/plain") }?.let { part -> plainText(part)?.let { return it } }
            parts.forEach { part -> plainText(part)?.let { return it } }
            return null
        }
        if (p.isMimeType("message/rfc822")) return (p.content as? Part)?.let { plainText(it) }
        if (p.isMimeType("text/html")) {
            val html = p.content as? String ?: return null
            return html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n\n").trim()
        }
        return null
    }

    // ===================== 予定（端末のカレンダー） =====================

    private data class Cal(val id: Long, val account: String, val name: String, val primary: Boolean, val writable: Boolean)

    /** 端末に同期している Google アカウントのカレンダー。 */
    private fun googleCalendars(): List<Cal> {
        val out = ArrayList<Cal>()
        val proj = arrayOf(
            CalendarContract.Calendars._ID, CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.OWNER_ACCOUNT,
        )
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, proj,
            "${CalendarContract.Calendars.ACCOUNT_TYPE} = ? AND ${CalendarContract.Calendars.VISIBLE} = 1", arrayOf(GOOGLE_TYPE), null,
        )?.use { c ->
            while (c.moveToNext()) {
                val account = c.getString(1).orEmpty()
                val primary = c.getInt(3) == 1 || c.getString(5).orEmpty().equals(account, true)
                out += Cal(c.getLong(0), account, c.getString(2).orEmpty(), primary, c.getInt(4) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR)
            }
        }
        return out
    }

    private fun calendarList(a: JSONObject): String {
        val zone = ZoneId.systemDefault()
        val from = parseDate(a.optString("from"))?.atStartOfDay(zone) ?: ZonedDateTime.now(zone)
        val to = parseDate(a.optString("to"))?.plusDays(1)?.atStartOfDay(zone) ?: from.toLocalDate().plusDays(7).atStartOfDay(zone)
        val cals = googleCalendars()
        if (cals.isEmpty()) return "端末に Google アカウントのカレンダーがありません（端末の設定 → アカウント で Google アカウントを追加し、カレンダーの同期を ON にしてください）"
        val q = a.optString("query").trim()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.toInstant().toEpochMilli())
            ContentUris.appendId(it, to.toInstant().toEpochMilli())
        }.build()
        val proj = arrayOf(
            CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.EVENT_ID,
        )
        val ids = cals.joinToString(",") { it.id.toString() }
        val lines = ArrayList<String>()
        val max = a.optInt("max", 50).coerceIn(1, 100)
        context.contentResolver.query(uri, proj, "${CalendarContract.Instances.CALENDAR_ID} IN ($ids)", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && lines.size < max) {
                val title = c.getString(0).orEmpty()
                val loc = c.getString(4).orEmpty()
                if (q.isNotBlank() && !title.contains(q, true) && !loc.contains(q, true)) continue
                val allDay = c.getInt(3) == 1
                val begin = c.getLong(1)
                val end = c.getLong(2)
                val whenText = if (allDay) {
                    val d = Instant.ofEpochMilli(begin).atZone(ZoneOffset.UTC).toLocalDate()
                    d.format(DateTimeFormatter.ofPattern("M/d(E)", Locale.JAPANESE)) + "（終日）"
                } else {
                    fmtMillis(begin) + "〜" + Instant.ofEpochMilli(end).atZone(zone).format(DateTimeFormatter.ofPattern("H:mm"))
                }
                val calName = cals.firstOrNull { it.id == c.getLong(5) }?.takeIf { cals.size > 1 }?.name
                lines += "- $whenText ${title.ifBlank { "（件名なし）" }}${if (loc.isNotBlank()) " @$loc" else ""}${calName?.let { "［$it］" }.orEmpty()} id=${c.getLong(6)}"
            }
        }
        if (lines.isEmpty()) return "${from.toLocalDate()}〜${to.toLocalDate().minusDays(1)} の予定はありません"
        return lines.joinToString("\n")
    }

    private fun calendarCreate(a: JSONObject): String {
        val title = a.optString("title").ifBlank { throw IOException("title が必要です") }
        val cals = googleCalendars().filter { it.writable }
        val want = address()
        val cal = cals.filter { want.isBlank() || it.account.equals(want, true) }.let { mine -> mine.firstOrNull { it.primary } ?: mine.firstOrNull() }
            ?: cals.firstOrNull { it.primary } ?: cals.firstOrNull()
            ?: throw IOException("予定を登録できる Google カレンダーが端末にありません（端末の設定 → アカウント で Google アカウントのカレンダーの同期を ON にしてください）")
        val zone = ZoneId.systemDefault()
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal.id)
            put(CalendarContract.Events.TITLE, title)
            a.optString("location").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            a.optString("description").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val startStr = a.optString("start")
        if (a.optBoolean("all_day") || startStr.length == 10) {
            val d = parseDate(startStr) ?: throw IOException("start は YYYY-MM-DD か YYYY-MM-DDTHH:MM で指定してください")
            val e = parseDate(a.optString("end"))?.plusDays(1) ?: d.plusDays(1)
            v.put(CalendarContract.Events.ALL_DAY, 1)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
            v.put(CalendarContract.Events.DTSTART, d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.DTEND, e.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        } else {
            val s = parseDateTime(startStr, zone) ?: throw IOException("start は YYYY-MM-DDTHH:MM で指定してください")
            val e = parseDateTime(a.optString("end"), zone)?.takeIf { it.isAfter(s) } ?: s.plusHours(1)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
            v.put(CalendarContract.Events.DTSTART, s.toInstant().toEpochMilli())
            v.put(CalendarContract.Events.DTEND, e.toInstant().toEpochMilli())
        }
        context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: throw IOException("予定を登録できませんでした")
        return "Google カレンダー（${cal.account}）に「$title」（$startStr）を登録しました。Google への反映は端末の同期のタイミングです"
    }

    /** 予定を削除する（Google のカレンダーで、書き込めるものだけ）。 */
    private fun calendarDelete(a: JSONObject): String {
        val id = a.optString("id").trim().toLongOrNull() ?: throw IOException("id（calendar_list で得た数字）が必要です")
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
        var title = ""
        var calId = -1L
        context.contentResolver.query(uri, arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.CALENDAR_ID), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                title = c.getString(0).orEmpty()
                calId = c.getLong(1)
            }
        }
        if (calId < 0) throw IOException("id=$id の予定が見つかりません（calendar_list で id を確かめてください）")
        val cal = googleCalendars().firstOrNull { it.id == calId && it.writable }
            ?: throw IOException("この予定は、削除できる Google のカレンダーにありません")
        if (context.contentResolver.delete(uri, null, null) <= 0) throw IOException("予定を削除できませんでした")
        return "Google カレンダー（${cal.account}）から「${title.ifBlank { "（件名なし）" }}」を削除しました。Google への反映は端末の同期のタイミングです"
    }

    // ===================== 連絡先（端末の連絡先） =====================

    private fun contactsSearch(q: String): String {
        if (q.isBlank()) throw IOException("query が必要です")
        val ids = LinkedHashSet<Long>()
        val cr = context.contentResolver
        fun collect(base: Uri, col: String) {
            runCatching {
                cr.query(Uri.withAppendedPath(base, Uri.encode(q)), arrayOf(col), null, null, null)?.use { c ->
                    while (c.moveToNext() && ids.size < 20) ids += c.getLong(0)
                }
            }
        }
        collect(ContactsContract.Contacts.CONTENT_FILTER_URI, ContactsContract.Contacts._ID)
        collect(ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI, ContactsContract.CommonDataKinds.Email.CONTACT_ID)
        collect(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
        if (ids.isEmpty()) return "「$q」に当てはまる連絡先はありません"
        return ids.joinToString("\n") { cid ->
            var name = ""
            val mails = ArrayList<String>()
            val phones = ArrayList<String>()
            var org = ""
            cr.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Contacts.DISPLAY_NAME),
                "${ContactsContract.Data.CONTACT_ID} = ?", arrayOf(cid.toString()), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    if (name.isBlank()) name = c.getString(2).orEmpty()
                    val v = c.getString(1).orEmpty()
                    when (c.getString(0)) {
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (v.isNotBlank()) mails += v
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (v.isNotBlank()) phones += v
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> if (org.isBlank()) org = v
                    }
                }
            }
            "- $name${if (org.isNotBlank()) "（$org）" else ""} メール: ${mails.distinct().joinToString().ifBlank { "なし" }} 電話: ${phones.distinct().joinToString().ifBlank { "なし" }} id=$cid"
        }
    }

    /** 登録先の Google アカウント（設定のアドレスが端末にあればそれ、無ければ最初のもの）。 */
    private fun contactAccount(): String? {
        val names = LinkedHashSet<String>()
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI, arrayOf(ContactsContract.RawContacts.ACCOUNT_NAME),
            "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ?", arrayOf(GOOGLE_TYPE), null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let { names += it } }
        if (names.isEmpty() && calendarOk()) names += googleCalendars().map { it.account }
        val want = address()
        return names.firstOrNull { it.equals(want, true) } ?: names.firstOrNull()
    }

    private fun contactsCreate(a: JSONObject): String {
        val name = a.optString("name").ifBlank { throw IOException("name が必要です") }
        val account = contactAccount()
            ?: throw IOException("連絡先を登録できる Google アカウントが端末にありません（端末の設定 → アカウント で Google アカウントの連絡先の同期を ON にしてください）")
        val ops = ArrayList<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, GOOGLE_TYPE)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, account)
            .build()
        fun data(mime: String, vararg kv: Pair<String, Any>) {
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, mime)
                .apply { kv.forEach { (k, v) -> withValue(k, v) } }
                .build()
        }
        data(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME to name)
        a.optString("email").takeIf { it.isNotBlank() }?.let {
            data(
                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Email.ADDRESS to it,
                ContactsContract.CommonDataKinds.Email.TYPE to ContactsContract.CommonDataKinds.Email.TYPE_OTHER,
            )
        }
        a.optString("phone").takeIf { it.isNotBlank() }?.let {
            data(
                ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Phone.NUMBER to it,
                ContactsContract.CommonDataKinds.Phone.TYPE to ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
            )
        }
        a.optString("company").takeIf { it.isNotBlank() }?.let {
            data(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Organization.COMPANY to it)
        }
        a.optString("note").takeIf { it.isNotBlank() }?.let {
            data(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Note.NOTE to it)
        }
        context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        return "Google 連絡先（$account）に「$name」を登録しました。Google への反映は端末の同期のタイミングです"
    }

    /** 連絡先を削除する（Google アカウントの連絡先だけ。端末だけ・ほかのアプリの連絡先には触れない）。 */
    private fun contactsDelete(a: JSONObject): String {
        val id = a.optString("id").trim().toLongOrNull() ?: throw IOException("id（contacts_search で得た数字）が必要です")
        val cr = context.contentResolver
        var name = ""
        cr.query(ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id), arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0).orEmpty()
        }
        val n = cr.delete(
            ContactsContract.RawContacts.CONTENT_URI,
            "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ?",
            arrayOf(id.toString(), GOOGLE_TYPE),
        )
        if (n <= 0) throw IOException("id=$id の Google の連絡先が見つかりません（contacts_search で id を確かめてください）")
        return "Google 連絡先から「${name.ifBlank { "id=$id" }}」を削除しました。Google への反映は端末の同期のタイミングです"
    }

    companion object {
        const val ID = "google"
        private const val GOOGLE_TYPE = "com.google"
        private const val IMAP_HOST = "imap.gmail.com"

        /** 連携画面で求める端末の許可。 */
        val PERMISSIONS = arrayOf(
            Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
            Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS,
        )

        /** Google と Office365 で同じ操作名・引数にそろえる。 */
        val OPS = listOf(
            Operation("mail_search", "メールを新しい順に検索（query は検索語。省略で受信トレイの最新）", listOf(
                Param("query", description = "検索語（Gmail は from: subject: is:unread なども可）"), Param("max", "integer", "件数（既定 10）"),
            )),
            Operation("mail_read", "メールの本文を読む", listOf(Param("id", description = "mail_search で得た id", required = true))),
            Operation("mail_draft", "メールの下書きを作る（送信はしない）", listOf(
                Param("to", description = "宛先メールアドレス（複数はカンマ区切り）"), Param("subject", description = "件名"),
                Param("body", description = "本文", required = true), Param("cc", description = "CC"),
            ), write = true),
            Operation("calendar_list", "予定を見る（既定は今日から 7 日間）", listOf(
                Param("from", description = "開始日 YYYY-MM-DD"), Param("to", description = "終了日 YYYY-MM-DD"), Param("query", description = "絞り込みの語"),
            )),
            Operation("calendar_create", "予定を登録する", listOf(
                Param("title", description = "件名", required = true),
                Param("start", description = "開始 YYYY-MM-DDTHH:MM（終日は YYYY-MM-DD）", required = true),
                Param("end", description = "終了（省略で 1 時間後）"), Param("location", description = "場所"),
                Param("description", description = "メモ"), Param("all_day", "boolean", "終日の予定"),
            ), write = true),
            Operation("calendar_delete", "予定を削除する（id は calendar_list で得たもの。繰り返しの予定はすべての回が消える）", listOf(
                Param("id", description = "calendar_list で得た id", required = true), Param("confirmed", "boolean", "ユーザーが削除を承諾したら true"),
            ), write = true, destructive = true),
            Operation("contacts_search", "連絡先を名前・メール・電話番号で探す", listOf(Param("query", description = "検索語", required = true))),
            Operation("contacts_create", "連絡先を登録する", listOf(
                Param("name", description = "名前", required = true), Param("email", description = "メールアドレス"),
                Param("phone", description = "電話番号"), Param("company", description = "会社"), Param("note", description = "メモ"),
            ), write = true),
            Operation("contacts_delete", "連絡先を削除する（id は contacts_search で得たもの）", listOf(
                Param("id", description = "contacts_search で得た id", required = true), Param("confirmed", "boolean", "ユーザーが削除を承諾したら true"),
            ), write = true, destructive = true),
            Operation("tasks_list", "タスクの一覧（既定は未完了のみ）", listOf(Param("include_completed", "boolean", "完了も含める"))),
            Operation("tasks_create", "タスクを追加する", listOf(
                Param("title", description = "タスク名", required = true), Param("notes", description = "メモ"), Param("due", description = "期限 YYYY-MM-DD"),
            ), write = true),
            Operation("tasks_delete", "タスクを削除する（id は tasks_list で得たもの）", listOf(
                Param("id", description = "tasks_list で得た id", required = true), Param("confirmed", "boolean", "ユーザーが削除を承諾したら true"),
            ), write = true, destructive = true),
        )

        fun parseDate(s: String): LocalDate? = runCatching { LocalDate.parse(s.take(10)) }.getOrNull()

        fun parseDateTime(s: String, zone: ZoneId): ZonedDateTime? = runCatching {
            java.time.LocalDateTime.parse(if (s.length == 16) "$s:00" else s.take(19)).atZone(zone)
        }.getOrNull()

        /** ISO 日時を「12/5(金) 10:00」の形に。 */
        fun fmtTime(iso: String, timeOnly: Boolean = false): String = runCatching {
            val z = runCatching { ZonedDateTime.parse(iso) }.getOrElse {
                Instant.parse(if (iso.endsWith("Z")) iso else iso + "Z").atZone(ZoneId.systemDefault())
            }.withZoneSameInstant(ZoneId.systemDefault())
            z.format(DateTimeFormatter.ofPattern(if (timeOnly) "H:mm" else "M/d(E) H:mm", Locale.JAPANESE))
        }.getOrDefault(iso)

        fun fmtMillis(ms: Long): String =
            Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("M/d(E) H:mm", Locale.JAPANESE))
    }
}
