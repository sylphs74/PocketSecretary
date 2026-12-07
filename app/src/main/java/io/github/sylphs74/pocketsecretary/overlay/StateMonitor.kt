package io.github.sylphs74.pocketsecretary.overlay

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.mascot.DeviceSnapshot
import io.github.sylphs74.pocketsecretary.mascot.Motion
import io.github.sylphs74.pocketsecretary.mascot.Mood
import io.github.sylphs74.pocketsecretary.mascot.Pose
import java.util.Calendar

/** 端末の状態を集め、ポケットセクレタリーの様子（ポーズ・動き）を決める。 */
class StateMonitor(private val context: Context) {
    private val pm = context.packageManager
    private val power = context.getSystemService(PowerManager::class.java)
    private val usage = context.getSystemService(UsageStatsManager::class.java)

    /** サービスが受け取った最新の電池情報（無ければその場で問い合わせる）。 */
    @Volatile var battery: Intent? = null

    private var lastForeground = ""

    /** 前面の画面（Activity）のクラス名。自分のアプリの会話パネルと設定画面を見分けるため。 */
    @Volatile var lastForegroundClass = ""
        private set
    private var lastQuery = 0L
    private val labelCache = HashMap<String, AppMeta>()

    /** アプリの表示名・分類・ゲームかどうか（ゲームの判定は分類と古い FLAG_IS_GAME の両方を見る）。 */
    private data class AppMeta(val label: String, val category: Int, val game: Boolean)
    private var homePackages: Set<String> = emptySet()
    private var homeCheckedAt = 0L

    fun hasUsageAccess(): Boolean = Companion.hasUsageAccess(context)

    fun snapshot(s: AppSettings): DeviceSnapshot {
        val battery = this.battery ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val temp = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1

        val fg = if (s.useUsageStats && hasUsageAccess()) foregroundPackage() else ""
        val meta = if (fg.isNotEmpty()) appInfo(fg) else AppMeta("", ApplicationInfo.CATEGORY_UNDEFINED, false)
        val label = meta.label
        val onHome = fg.isNotEmpty() && fg in homes()
        val game = fg.isNotEmpty() && !onHome && (fg in s.gamePackages || meta.game)
        val work = fg.isNotEmpty() && !onHome && !game && (fg in s.workPackages || meta.category == ApplicationInfo.CATEGORY_PRODUCTIVITY)

        return DeviceSnapshot(
            screenOn = power.isInteractive,
            charging = plugged,
            battery = pct,
            batteryTempC = temp,
            thermalStatus = if (s.useThermal) power.currentThermalStatus else 0,
            thermalHeadroom = if (s.useThermal) runCatching { power.getThermalHeadroom(10) }.getOrDefault(Float.NaN) else Float.NaN,
            foregroundPackage = fg,
            foregroundLabel = label,
            onHome = onHome,
            work = work,
            game = game,
        )
    }

    /** 前面のアプリとホーム画面かどうかだけを軽く調べる（上の縁に乗っている間、細かく確認するため）。 */
    fun quickForeground(): Pair<String, Boolean> {
        val fg = foregroundPackage()
        return fg to (fg.isNotEmpty() && fg in homes())
    }

    /** 直近のイベントから前面のアプリを推定（イベントが無ければ前回の値を保つ）。 */
    @Synchronized
    private fun foregroundPackage(): String {
        val now = System.currentTimeMillis()
        val from = if (lastQuery == 0L) now - 10 * 60_000L else lastQuery - 2_000L
        lastQuery = now
        runCatching {
            val events = usage.queryEvents(from, now)
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    lastForeground = e.packageName
                    lastForegroundClass = e.className.orEmpty()
                }
            }
        }
        return lastForeground
    }

    @Suppress("DEPRECATION")
    private fun appInfo(pkg: String): AppMeta = labelCache.getOrPut(pkg) {
        runCatching {
            val ai = pm.getApplicationInfo(pkg, 0)
            val game = ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            AppMeta(pm.getApplicationLabel(ai).toString(), ai.category, game)
        }.getOrDefault(AppMeta(pkg, ApplicationInfo.CATEGORY_UNDEFINED, false))
    }

    private fun homes(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - homeCheckedAt > 60_000L) {
            homeCheckedAt = now
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            homePackages = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo.packageName }.toSet() + "com.android.systemui"
        }
        return homePackages
    }

    companion object {
        fun hasUsageAccess(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            return mode == AppOpsManager.MODE_ALLOWED
        }

        /**
         * 状態からポケットセクレタリーの様子を決める（上ほど優先）。
         * AI 応答中 → 仕事 / 読み上げ中 → 話す / 画面 OFF → 寝る / 電池残量わずか → 眠そう /
         * 端末が熱い → 慌てる / 夜のホーム画面 → 寝る / 仕事系アプリ → 仕事 / その他のアプリ → スマホを見る / ホーム → 待機
         */
        fun decide(d: DeviceSnapshot, s: AppSettings, thinking: Boolean, speaking: Boolean, ownPackage: String): Mood {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val night = s.isNight(hour)
            val inApp = d.foregroundPackage.isNotEmpty() && !d.onHome && d.foregroundPackage != ownPackage
            val appName = d.foregroundLabel.ifBlank { "アプリ" }
            val hot = s.useThermal && (d.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE || d.batteryTempC >= 42f)
            val basePose = when {
                d.work -> Pose.WORK
                inApp -> Pose.PHONE
                else -> Pose.IDLE
            }
            return when {
                thinking -> Mood(Pose.WORK, Motion.BUSY, "考え中…")
                speaking -> Mood(Pose.IDLE, Motion.TALK, "おしゃべり中")
                !d.screenOn -> Mood(Pose.SLEEP, Motion.SLEEPY, if (d.charging) "充電しながら寝ています" else "寝ています")
                d.battery in 0..s.lowBattery && !d.charging -> Mood(Pose.SLEEP, Motion.SLEEPY, "電池が少なくて眠い… (${d.battery}%)")
                hot -> Mood(basePose, Motion.HOT, "スマホが熱くなっています（${"%.0f".format(d.batteryTempC)}℃）")
                s.useThermal && !d.thermalHeadroom.isNaN() && d.thermalHeadroom >= 0.8f ->
                    Mood(if (inApp) basePose else Pose.WORK, Motion.BUSY, "スマホが頑張っています（負荷高め）")
                night && !inApp -> Mood(Pose.SLEEP, Motion.SLEEPY, "夜なので寝ています")
                d.game -> Mood(Pose.PHONE, Motion.CALM, "$appName で遊んでいます")
                d.work -> Mood(Pose.WORK, Motion.BUSY, "$appName でお仕事中")
                inApp -> Mood(Pose.PHONE, if (night) Motion.SLEEPY else Motion.CALM, if (night) "夜更かしして $appName を見ています" else "$appName を一緒に見ています")
                d.charging -> Mood(Pose.IDLE, Motion.CALM, "充電中 (${d.battery}%)")
                else -> Mood(Pose.IDLE, Motion.CALM, "待機中")
            }
        }
    }
}
