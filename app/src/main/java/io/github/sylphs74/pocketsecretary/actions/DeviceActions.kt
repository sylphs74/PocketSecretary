package io.github.sylphs74.pocketsecretary.actions

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import org.json.JSONObject
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * AI が返した操作（<<ACTION {...}>>）を実行する。
 * 電話の発信・送信・購入のように取り消せない操作はせず、アプリの画面を開いてユーザーが確定する形にする。
 */
object DeviceActions {

    data class Result(val ok: Boolean, val message: String)

    private val ACTION_RE = Regex("<<\\s*ACTION\\s*(\\{.*?\\})\\s*>>", RegexOption.DOT_MATCHES_ALL)

    /** 本文から操作指示を取り出し、取り除いた本文と操作のリストを返す。 */
    fun extract(text: String): Pair<String, List<JSONObject>> {
        val actions = ACTION_RE.findAll(text).mapNotNull { runCatching { JSONObject(it.groupValues[1]) }.getOrNull() }.toList()
        val clean = text.replace(ACTION_RE, "").trim()
        return clean to actions
    }

    /** AI に渡す操作の説明。 */
    val PROMPT = """
        スマホの操作が必要なときだけ、返答の最後に次の形式で 1 行に 1 つ書いてください（この行はユーザーには表示されません）。
        <<ACTION {"type":"open_app","name":"YouTube"}>>
        使える操作:
        - open_app {name}: アプリを開く（name はアプリの表示名）
        - open_url {url}: Web ページをブラウザで開いて見せる（ユーザーが開いてと頼んだときだけ）
        - web_search {query}: ブラウザで検索画面を開いて見せる（ユーザーが開いてと頼んだときだけ。調べものには使わない）
        - set_alarm {hour, minute, label?}: アラームを設定する（24時間表記）
        - set_timer {seconds, label?}: タイマーを開始する
        - calendar_event {title, start, end?, location?}: 予定の作成画面を開く（日時は "YYYY-MM-DDTHH:MM"）
        - navigate {destination}: 地図アプリで経路案内を開く
        - dial {number}: 電話アプリに番号を入力する（発信はユーザーが行う）
        - play_music {query}: 音楽アプリで曲やアーティストを再生する
        - flashlight {on}: ライトを点ける / 消す（true / false）
        - share_text {text}: 共有メニューで文章を送る先を選ばせる
        - open_settings {page}: 設定画面を開く（wifi / bluetooth / display / sound / battery / location / apps / notifications）
        - current_location {}: 端末の現在地（地域名と大まかな緯度経度）を調べる。「近くの」「ここから」「いまいる所の天気」など、
          答えに現在地が必要なときだけ使う。結果が届いてから答える（推測で現在地を決めない）
        - browser {task}: アプリ内ブラウザを開き、Web サイトでの作業（予約や購入の手続き・サイトでの手続きなど）を代わりに行う。調べものには使わない。
          task には具体的な依頼を書く。購入・予約などの確定前にはユーザーに確認が入り、アカウントの新規作成はしない
        操作を書いたときは「開きますね」「セットしますね」のように伝え、実行済みと断言しないでください。
    """.trimIndent()

    fun execute(context: Context, a: JSONObject): Result = try {
        when (a.optString("type")) {
            "open_app" -> openApp(context, a.optString("name"))
            "open_url" -> {
                var url = a.optString("url").trim()
                if (!url.startsWith("http")) url = "https://$url"
                start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                Result(true, "ページを開きました")
            }
            "web_search" -> webSearch(context, a.optString("query"))
            "set_alarm" -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour").coerceIn(0, 23))
                    .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute").coerceIn(0, 59))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                a.optString("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                start(context, i)
                Result(true, "アラーム %d:%02d を設定しました".format(a.optInt("hour"), a.optInt("minute")))
            }
            "set_timer" -> {
                val sec = a.optInt("seconds").coerceIn(1, 24 * 3600)
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, sec)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                a.optString("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                start(context, i)
                Result(true, "タイマー ${formatDuration(sec)} を開始しました")
            }
            "calendar_event" -> calendar(context, a)
            "navigate" -> {
                val dest = a.optString("destination")
                start(context, Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(dest))).apply {
                    // Google マップが無い端末では geo: で他の地図アプリに渡す
                    if (resolveActivity(context.packageManager) == null) data = Uri.parse("geo:0,0?q=" + Uri.encode(dest))
                })
                Result(true, "「$dest」への経路を開きました")
            }
            "dial" -> {
                start(context, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + a.optString("number").filter { it.isDigit() || it == '+' })))
                Result(true, "電話アプリに番号を入力しました（発信はご自身で）")
            }
            "play_music" -> {
                val q = a.optString("query")
                start(context, Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    .putExtra(SearchManager.QUERY, q))
                Result(true, "「$q」を再生します")
            }
            "flashlight" -> flashlight(context, a.optBoolean("on", true))
            "share_text" -> {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, a.optString("text"))
                start(context, Intent.createChooser(send, "共有"))
                Result(true, "共有メニューを開きました")
            }
            "open_settings" -> {
                val action = when (a.optString("page")) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "display" -> Settings.ACTION_DISPLAY_SETTINGS
                    "sound" -> Settings.ACTION_SOUND_SETTINGS
                    "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
                    "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                    "apps" -> Settings.ACTION_APPLICATION_SETTINGS
                    "notifications" -> "android.settings.ALL_APPS_NOTIFICATION_SETTINGS"
                    else -> Settings.ACTION_SETTINGS
                }
                start(context, Intent(action))
                Result(true, "設定画面を開きました")
            }
            "browser" -> {
                val task = a.optString("task")
                if (task.isBlank()) Result(false, "ブラウザでする作業が指定されていません")
                else {
                    start(context, io.github.sylphs74.pocketsecretary.browser.BrowserActivity.intent(context, task))
                    Result(true, "ブラウザで作業を始めました: ${task.take(40)}")
                }
            }
            "schedule_add", "schedule_delete", "schedule_toggle" ->
                io.github.sylphs74.pocketsecretary.schedule.ScheduleActions.execute(context, a)
            else -> Result(false, "未対応の操作です: ${a.optString("type")}")
        }
    } catch (e: ActivityNotFoundException) {
        Result(false, "対応するアプリが見つかりませんでした")
    } catch (e: Exception) {
        Result(false, "操作に失敗しました: ${e.message}")
    }

    private fun start(context: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().replace(" ", "")

    /** 起動できるアプリの一覧（表示名, パッケージ名）。 */
    fun launchableApps(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    private fun openApp(context: Context, name: String): Result {
        if (name.isBlank()) return Result(false, "アプリ名がありません")
        val apps = launchableApps(context)
        val q = norm(name)
        val hit = apps.firstOrNull { norm(it.first) == q }
            ?: apps.firstOrNull { it.second.equals(name, true) }
            ?: apps.firstOrNull { norm(it.first).contains(q) }
            ?: apps.firstOrNull { q.contains(norm(it.first)) && norm(it.first).length >= 2 }
            ?: return Result(false, "「$name」というアプリが見つかりませんでした")
        val launch = context.packageManager.getLaunchIntentForPackage(hit.second) ?: return Result(false, "「${hit.first}」を起動できません")
        start(context, launch)
        return Result(true, "「${hit.first}」を開きました")
    }

    private fun webSearch(context: Context, query: String): Result {
        return try {
            start(context, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query))
            Result(true, "「$query」を検索しました")
        } catch (e: ActivityNotFoundException) {
            start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
            Result(true, "「$query」を検索しました")
        }
    }

    private fun calendar(context: Context, a: JSONObject): Result {
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE_TIME
        fun parse(s: String): Long? = runCatching {
            val t = if (s.length == 16) "$s:00" else s
            LocalDateTime.parse(t, fmt).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()
        val begin = parse(a.optString("start"))
        val end = parse(a.optString("end")) ?: begin?.plus(60 * 60 * 1000L)
        val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, a.optString("title"))
        begin?.let { i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it) }
        end?.let { i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
        a.optString("location").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
        start(context, i)
        return Result(true, "予定の作成画面を開きました（保存はご自身で）")
    }

    private fun flashlight(context: Context, on: Boolean): Result {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return Result(false, "ライトが見つかりませんでした")
        cm.setTorchMode(id, on)
        return Result(true, if (on) "ライトを点けました" else "ライトを消しました")
    }

    private fun formatDuration(sec: Int): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return buildString {
            if (h > 0) append("${h}時間")
            if (m > 0) append("${m}分")
            if (s > 0 || isEmpty()) append("${s}秒")
        }
    }
}
