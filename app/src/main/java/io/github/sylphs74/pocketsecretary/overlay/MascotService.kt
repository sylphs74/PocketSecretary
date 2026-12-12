package io.github.sylphs74.pocketsecretary.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import io.github.sylphs74.pocketsecretary.AppExit
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.R
import io.github.sylphs74.pocketsecretary.chat.ChatActivity
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.InputMode
import io.github.sylphs74.pocketsecretary.data.Palette
import io.github.sylphs74.pocketsecretary.mascot.DeviceSnapshot
import io.github.sylphs74.pocketsecretary.mascot.Mascot
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.mascot.Mood
import io.github.sylphs74.pocketsecretary.mascot.Motion
import io.github.sylphs74.pocketsecretary.mascot.Pose
import io.github.sylphs74.pocketsecretary.mascot.Reaction
import io.github.sylphs74.pocketsecretary.mascot.ReactionPicker
import io.github.sylphs74.pocketsecretary.mascot.Trigger
import io.github.sylphs74.pocketsecretary.widget.MascotWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** ポケットセクレタリーを常駐させるフォアグラウンドサービス（フローティング表示・状態判定・ウィジェット更新）。 */
class MascotService : LifecycleService() {

    companion object {
        /** キーボードの上の入力欄（送信ボタン）の高さの目安。 */
        private const val INPUT_BAR_DP = 60
        /** 予測候補の列の高さの目安。 */
        private const val CANDIDATES_DP = 44
        /** 入力フォームとみなす高さの上限（ユーザー補助で入力欄の位置が分かるとき）。 */
        private const val FORM_MAX_DP = 200
        /** キーボードからこれ以上離れた入力欄（画面上部の検索欄など）には乗らず、キーボードの上に立つ。 */
        private const val FORM_NEAR_DP = 240

        private const val CHANNEL = "mascot"
        private const val NOTIFICATION_ID = 1
        const val ACTION_EXIT = "io.github.sylphs74.pocketsecretary.EXIT"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MascotService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MascotService::class.java))
        }

        /** 常駐の通知の文言。中身は変えない（書き換えると、裏で何か起きたように見えるため）。 */
        private const val RESIDENT_TEXT = "ポケットセクレタリーが動いています"

        /** 常駐の通知のチャンネルを作る（無ければ）。 */
        fun ensureResidentChannel(context: Context) {
            val ch = NotificationChannel(CHANNEL, "ポケットセクレタリー常駐", NotificationManager.IMPORTANCE_MIN).apply {
                description = "ポケットセクレタリーを表示し続けるための通知です。オフにしてもポケットセクレタリーは動き続けます"
                setShowBadge(false)
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }

        /** 常駐の通知（アイコン）をユーザーがオフにしているか。 */
        fun residentHidden(context: Context): Boolean {
            val nm = context.getSystemService(NotificationManager::class.java)
            return nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        }

        /** 常駐の通知のチャンネルの設定画面（ここでオフにするとアイコンが消える）。 */
        fun residentSettingsIntent(context: Context): Intent {
            ensureResidentChannel(context)
            return Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        }
    }

    private val c get() = (application as PocketSecretaryApp).container
    private lateinit var wm: WindowManager
    private lateinit var monitor: StateMonitor
    private val prefs by lazy { getSharedPreferences("overlay", MODE_PRIVATE) }

    private var settings = AppSettings()
    private var mascotView: MascotView? = null
    private var mascotParams: WindowManager.LayoutParams? = null
    private var bubbleView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    /**
     * 吹き出しをポケットセクレタリーのウィンドウの「子ウィンドウ」として出しているか。
     * 子ウィンドウは必ず親の手前に重なるので、触ったり動かしたりしても吹き出しが背後に隠れない。位置は親からの相対になる。
     */
    private var bubbleAttached = false
    private var bubbleJob: Job? = null
    private var dragStartX = 0
    private var dragStartY = 0
    private var lastWidgetKey = ""
    private val trigger = Channel<Unit>(Channel.CONFLATED)

    // 隠し動作（反応）の状態
    private var reaction: Reaction? = null
    private var reactionJob: Job? = null
    private val tapTimes = ArrayDeque<Long>()
    private val annoyTimes = ArrayDeque<Long>()
    private var nextIdleAt = 0L
    private var useStart = 0L
    private var lastBreakAt = 0L
    private var lastLateNightAt = 0L
    private var lastBattery = -1

    // 画面の線（ステータスバーの下・ナビゲーションバーの上・左右の端）のどこに乗っているか
    /** 乗っている所。LEDGE：分割画面・ポップアップ表示のほかのアプリのウィンドウの上端（ユーザー補助が ON のときだけ）。 */
    private enum class Perch { BOTTOM, TOP, LEFT, RIGHT, LEDGE }

    /** 乗っているウィンドウ（LEDGE のとき）。id と、最後に見た範囲。 */
    private var ledgeId = -1
    private var ledge: android.graphics.Rect? = null
    private var perch = Perch.BOTTOM
    private var dragging = false

    /**
     * 離してから乗る場所に着くまで（落ちている途中も含む）は true。
     * この間は画像の更新で位置をその場に合わせ直さない（合わせ直すと、落ちる途中を飛ばして地面へ瞬間移動してしまう）。
     */
    private var settling = false

    /** 最後に前面にあったアプリ（ホーム画面は "home"）。上の縁に乗っているときに替わったら、足場が消えたので落ちる。 */
    private var lastForeground = ""
    private var moveAnim: ValueAnimator? = null
    /** 壁につかまったまま放っておかれたときの動き（登る・降りる・飛び降りる）。上の線に座っているときの動きにも使う。 */
    private var wallJob: Job? = null
    /** 線の上をうろちょろ歩く・キーボードの端へ歩く動き。 */
    private var walkJob: Job? = null
    /** キーボードが出ている間、入力フォームの上に座っている。 */
    private var inputSit = false

    // キーボード（IME）の上端（0 = 出ていない）。透明な検知用ウィンドウで受け取る
    private var imeProbe: View? = null
    private var imeTop = 0
    private var imeFromInsets = 0
    private var imeFromLayout = 0
    /** キーボードそのものの上端（0 = 出ていない）。imeTop は立つ線（入力フォームの上端など）。 */
    private var keyboardTop = 0
    private var formJob: Job? = null

    /** キーボードの高さが落ち着くのを待ってから立つ線を直す（予測候補の列の出し入れで動かないように）。 */
    private var imeDebounce: Job? = null
    private val imeSettle = Runnable { applyIme() }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 電池の情報は変化したときにだけ届くので、毎回問い合わせずにここで覚えておく
            monitor.battery = intent
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trigger.trySend(Unit)
            onDeviceEvent(intent.action)
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        monitor = StateMonitor(this)
        createChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        MascotBus.serviceRunning.value = true

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        perch = runCatching { Perch.valueOf(prefs.getString("perch", Perch.BOTTOM.name)!!) }.getOrDefault(Perch.BOTTOM)
        // 乗っていたウィンドウは、作り直したあとでは分からないので下に立つ
        if (perch == Perch.LEDGE) perch = Perch.BOTTOM

        lifecycleScope.launch {
            c.settings.settings.collect { s ->
                val sizeChanged = s.mascotSizeDp != settings.mascotSizeDp
                settings = s
                if (sizeChanged) removeMascotWindow()
                trigger.trySend(Unit)
                updateImage()
            }
        }
        lifecycleScope.launch {
            combine(c.mascots.mascots, MascotBus.mood, c.mascots.rigVersion, io.github.sylphs74.pocketsecretary.mascot.OutfitTint.color) { _, m, _, _ -> m }.collect { updateImage() }
        }
        lifecycleScope.launch {
            combine(MascotBus.thinking, MascotBus.speaking, MascotBus.chatVisible) { a, b, v -> Triple(a, b, v) }
                .distinctUntilChanged().collect { trigger.trySend(Unit) }
        }
        lifecycleScope.launch { MascotBus.bubble.collect { text -> if (!MascotBus.chatVisible.value) showBubble(text) } }
        lifecycleScope.launch { MascotBus.chatVisible.collect { if (it) removeBubble() } }
        // 会話画面の開け閉めに合わせて、その上端に飛び乗る / 元の線へ落ちる
        lifecycleScope.launch {
            combine(MascotBus.chatVisible, MascotBus.chatSheetTop) { v, t -> if (v) t else 0 }
                .distinctUntilChanged()
                .collect { if (!dragging) mascotParams?.let { placeOnLine(it, animate = true) } }
        }
        lifecycleScope.launch { MascotBus.react.collect { react(it) } }
        // AI の応答ができあがったら、ひと言（会話画面が開いていれば吹き出しは出さず、動きだけ）
        lifecycleScope.launch {
            var was = false
            MascotBus.thinking.collect { now ->
                if (was && !now && !MascotBus.speaking.value) react(Trigger.REPLY_DONE)
                was = now
            }
        }
        watchForegroundWhileOnTop()
        watchLedge()
        lifecycleScope.launch {
            // 省電力：画面 ON の間だけ 5 秒ごと（ホーム画面だけ表示するときは 3 秒）に状態を見る。
            // 画面 OFF の間は何も見えないので、画面 ON などのできごとが届くまで止まって待つ。
            while (true) {
                refresh()
                if (MascotBus.snapshot.value.screenOn) {
                    withTimeoutOrNull(if (settings.onlyOnHome) 3_000L else 5_000L) { trigger.receive() }
                } else {
                    trigger.receive()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_EXIT) AppExit.exit(this)
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { unregisterReceiver(batteryReceiver) }
        removeImeProbe()
        moveAnim?.cancel()
        wallJob?.cancel()
        removeBubble()
        removeMascotWindow()
        MascotBus.serviceRunning.value = false
        // ウィジェットを「常駐停止中」の表示にする
        val app = application as PocketSecretaryApp
        val s = settings
        app.container.scope.launch(Dispatchers.IO) {
            runCatching { MascotWidget.updateAll(app, app.container.mascots.active(s.activeMascotId), MascotBus.mood.value) }
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mascotParams?.let { placeOnLine(it, animate = false) }
    }

    // ---- 状態 ----

    /** 上の縁に乗っている間だけ、0.2 秒ごとに前面のアプリを軽く確認する（替わったらすぐ落ちる）。 */
    private fun watchForegroundWhileOnTop() {
        lifecycleScope.launch {
            while (true) {
                val v = mascotView
                if (perch == Perch.TOP && v != null && v.visibility == View.VISIBLE && MascotBus.snapshot.value.screenOn && !dragging) {
                    val (pkg, home) = withContext(Dispatchers.Default) { monitor.quickForeground() }
                    onForegroundChanged(pkg, home)
                    delay(200)
                } else {
                    delay(500)
                }
            }
        }
    }

    /**
     * ウィンドウの上端に乗っている間は、そのウィンドウを追いかける：動けば一緒に動き、閉じた・画面いっぱいになったら落ちる。
     * ウィンドウが変わった合図（ユーザー補助）で見直し、合図が来ない場合に備えて 0.4 秒ごとにも見る。
     */
    private fun watchLedge() {
        val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        InputFieldLocator.onWindowsChanged = { poke.trySend(Unit) }
        lifecycleScope.launch {
            while (true) {
                if (perch != Perch.LEDGE) {
                    withTimeoutOrNull(2_000) { poke.receive() }
                    continue
                }
                withTimeoutOrNull(400) { poke.receive() }
                followLedge()
            }
        }
    }

    private fun followLedge() {
        val p = mascotParams ?: return
        val v = mascotView ?: return
        if (perch != Perch.LEDGE || dragging || settling || moveAnim?.isRunning == true || v.visibility != View.VISIBLE) return
        val now = InputFieldLocator.appWindows().firstOrNull { it.id == ledgeId }?.bounds
        val (topLine, bottomLine) = lines()
        if (now == null || !ledgeUsable(now, topLine, bottomLine)) {
            // 足場のウィンドウが閉じた・画面いっぱいになった → 落ちる
            perch = Perch.BOTTOM
            ledgeId = -1
            ledge = null
            prefs.edit().putString("perch", perch.name).apply()
            settling = true
            react(Trigger.FELL_OFF)
            placeOnLine(p, animate = true)
            return
        }
        val before = ledge
        ledge = now
        if (before == null || before == now) return
        // ウィンドウと一緒に動く（横はウィンドウの中での位置を保つ）
        val content = v.contentRect(p.width, p.height)
        val minX = (now.left - content.left).toInt()
        val maxX = (now.right - content.right).toInt().coerceAtLeast(minX)
        p.x = (p.x + (now.left - before.left)).coerceIn(minX, maxX)
        p.y = now.top - p.height
        runCatching { wm.updateViewLayout(v, p) }
        moveBubble()
        prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
    }

    /** そのウィンドウの上端に乗れるか（上端がステータスバーのすぐ下や、下の線のすぐ上でない）。 */
    private fun ledgeUsable(r: android.graphics.Rect, topLine: Int, bottomLine: Int): Boolean =
        r.top > topLine + dp(48) && r.top < bottomLine - dp(80) && r.width() > dp(80)

    /** 離した場所の真下にある、乗れるウィンドウの上端（いちばん近いもの）。 */
    private fun ledgeBelow(p: WindowManager.LayoutParams): AppWindow? {
        if (!InputFieldLocator.running) return null
        val v = mascotView ?: return null
        val (topLine, bottomLine) = lines()
        val content = v.contentRect(p.width, p.height)
        val cx = p.x + (content.left + content.right) / 2f
        val feet = p.y + content.bottom
        return InputFieldLocator.appWindows()
            .filter { ledgeUsable(it.bounds, topLine, bottomLine) && cx >= it.bounds.left && cx <= it.bounds.right && it.bounds.top >= feet - dp(48) }
            .minByOrNull { it.bounds.top }
    }

    private suspend fun refresh() {
        val s = settings
        val snap = withContext(Dispatchers.Default) { monitor.snapshot(s) }
        MascotBus.snapshot.value = snap
        if (snap.screenOn) onForegroundChanged(snap.foregroundPackage, snap.onHome)
        val mood = StateMonitor.decide(snap, s, MascotBus.thinking.value, MascotBus.speaking.value, packageName)
        if (mood != MascotBus.mood.value) MascotBus.mood.value = mood

        val canOverlay = Settings.canDrawOverlays(this)
        val homeOk = !s.onlyOnHome || !monitor.hasUsageAccess() || snap.onHome || MascotBus.chatVisible.value
        // ゲーム中は邪魔にならないよう隠れる（隠れている間は描画も止まる）
        val inGame = s.hideInGames && snap.game
        val visible = s.displayMode.overlay && canOverlay && snap.screenOn && homeOk && !inGame
        if (visible) ensureMascotWindow() else hideMascot()

        // 常駐の通知は書き換えない（状態は姿と吹き出しで伝える）。通知が増えたり変わったりするのは、
        // 裏で新しいことがあったとき（定期実行の結果・通勤の案内など）だけにする
        if (visible) spontaneous(snap, mood)
        lastBattery = snap.battery
    }

    /**
     * 上の縁は、いま開いているアプリの画面の上端として扱う。ほかのアプリやホーム画面に替わったら足場が消えたので、下へ落ちる。
     * 自分のアプリ（会話パネルなど）を開いたときは替わったことにしない。
     */
    private fun onForegroundChanged(pkg: String, onHome: Boolean) {
        // 通知パネル（システム UI）や会話パネル（ポケットセクレタリーの上に重ねて出す画面）を開いただけでは替わったことにしない。
        // 自分のアプリでも、設定画面などふつうの画面はほかのアプリと同じ足場として扱う
        if (pkg.isBlank() || pkg == "com.android.systemui") return
        if (pkg == packageName && (MascotBus.chatVisible.value || isOverlayLikeScreen(monitor.lastForegroundClass))) return
        val fg = if (onHome) "home" else pkg
        val before = lastForeground
        lastForeground = fg
        if (before.isEmpty() || before == fg) return
        val v = mascotView ?: return
        val p = mascotParams ?: return
        if (perch != Perch.TOP || dragging || settling || moveAnim?.isRunning == true || v.visibility != View.VISIBLE) return
        perch = Perch.BOTTOM
        prefs.edit().putString("perch", perch.name).apply()
        wallJob?.cancel()
        settling = true
        react(Trigger.FELL_OFF)
        placeOnLine(p, animate = true)
    }

    /** 自分のアプリのうち、会話パネル・ログイン画面など、ポケットセクレタリーの上に重ねて出す画面。 */
    private fun isOverlayLikeScreen(cls: String): Boolean =
        cls.isBlank() || cls.contains(".chat.") || cls.contains("Login") || cls.contains("Proxy") || cls.contains("Voice")

    // ---- 隠し動作 ----

    /** 反応を見せる（表示中のときだけ）。時間が来たら元の様子に戻る。 */
    /** きっかけに合う反応を選んで見せる（同じ反応・セリフが続かないよう選ぶ）。 */
    private fun react(t: Trigger) {
        val v = mascotView ?: return
        if (v.visibility != View.VISIBLE) return
        ReactionPicker.pick(t)?.let { react(it, ReactionPicker.line(it)) }
    }

    private fun react(r: Reaction, line: String?) {
        val v = mascotView ?: return
        if (v.visibility != View.VISIBLE) return
        reaction = r
        reactionJob?.cancel()
        reactionJob = lifecycleScope.launch {
            updateImage()
            delay(ReactionPicker.duration(r))
            if (reaction == r) {
                reaction = null
                updateImage()
            }
        }
        if (line != null && !MascotBus.chatVisible.value) showBubble(line)
    }

    private fun clearReaction() {
        reactionJob?.cancel()
        reaction = null
        lifecycleScope.launch { updateImage() }
    }

    private fun annoy() {
        val now = System.currentTimeMillis()
        tapTimes.clear()
        annoyTimes.addLast(now)
        while (annoyTimes.isNotEmpty() && now - annoyTimes.first() > 60_000) annoyTimes.removeFirst()
        react(if (annoyTimes.size >= 3) Trigger.VERY_ANNOYED else Trigger.ANNOYED)
    }

    private fun recentlyAnnoyed(): Boolean = annoyTimes.lastOrNull()?.let { System.currentTimeMillis() - it < 15_000 } == true

    private fun today(): String = java.time.LocalDate.now().toString()

    /** 今日が特別な日ならそのきっかけ。 */
    private fun specialDay(): Trigger? {
        val d = java.time.LocalDate.now()
        return when (d.monthValue to d.dayOfMonth) {
            1 to 1, 1 to 2, 1 to 3 -> Trigger.NEW_YEAR
            2 to 3 -> Trigger.SETSUBUN
            2 to 14 -> Trigger.VALENTINE
            3 to 14 -> Trigger.WHITE_DAY
            7 to 7 -> Trigger.TANABATA
            10 to 31 -> Trigger.HALLOWEEN
            12 to 24 -> Trigger.CHRISTMAS_EVE
            12 to 25 -> Trigger.CHRISTMAS
            12 to 31 -> Trigger.NEW_YEARS_EVE
            else -> null
        }
    }
    private fun hour(): Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)

    /** 画面 ON・充電などのできごとに反応する。 */
    private fun onDeviceEvent(action: String?) {
        val now = System.currentTimeMillis()
        when (action) {
            Intent.ACTION_SCREEN_OFF -> {
                prefs.edit().putLong("screen_off_at", now).apply()
                useStart = 0
                clearReaction()
            }
            Intent.ACTION_USER_PRESENT -> lifecycleScope.launch {
                delay(1_500)
                val offAt = prefs.getLong("screen_off_at", now)
                val h = hour()
                val special = specialDay()
                when {
                    // 特別な日は、その日に初めて画面を開いたときにひと言
                    special != null && h in 6..23 && prefs.getString("special_day", "") != today() -> {
                        prefs.edit().putString("special_day", today()).putString("morning_day", today()).apply()
                        react(special)
                    }
                    h in 5..10 && prefs.getString("morning_day", "") != today() -> {
                        prefs.edit().putString("morning_day", today()).apply()
                        val dow = java.time.LocalDate.now().dayOfWeek
                        val holiday = dow == java.time.DayOfWeek.SATURDAY || dow == java.time.DayOfWeek.SUNDAY
                        react(if (holiday && Math.random() < 0.7) Trigger.MORNING_HOLIDAY else Trigger.MORNING)
                    }
                    h in 17..20 && prefs.getString("evening_day", "") != today() && now - offAt > 30 * 60_000L -> {
                        prefs.edit().putString("evening_day", today()).apply()
                        val friday = java.time.LocalDate.now().dayOfWeek == java.time.DayOfWeek.FRIDAY
                        react(if (friday && Math.random() < 0.7) Trigger.FRIDAY_EVENING else Trigger.EVENING)
                    }
                    h in 1..4 && now - lastLateNightAt > 30 * 60_000L -> {
                        lastLateNightAt = now
                        react(Trigger.LATE_NIGHT)
                    }
                    now - offAt > 3 * 3_600_000L -> react(Trigger.WELCOME)
                }
            }
            Intent.ACTION_POWER_CONNECTED -> lifecycleScope.launch { delay(800); react(Trigger.CHARGE_ON) }
            Intent.ACTION_POWER_DISCONNECTED -> lifecycleScope.launch { delay(800); react(Trigger.CHARGE_OFF) }
        }
    }

    /** ときどき自分から動く（あくび・伸び・手を振る・休憩のすすめ など）。 */
    private fun spontaneous(snap: DeviceSnapshot, mood: Mood) {
        val now = System.currentTimeMillis()
        val busy = MascotBus.thinking.value || MascotBus.speaking.value || MascotBus.chatVisible.value
        if (snap.charging && snap.battery == 100 && lastBattery in 0..99) react(Trigger.FULL)
        // 電池が 15%・5% を切ったら知らせる（充電していないときだけ）
        if (!snap.charging && snap.battery in 0..15 && lastBattery > 15) react(Trigger.BATTERY_LOW)
        if (!snap.charging && snap.battery in 0..5 && lastBattery > 5) react(Trigger.BATTERY_LOW)

        // 長時間の利用には休憩をすすめる（1 時間ごと）
        val using = snap.screenOn && (mood.pose == Pose.PHONE || mood.pose == Pose.WORK)
        if (using) {
            if (useStart == 0L) useStart = now
            if (now - useStart > 60 * 60_000L && now - lastBreakAt > 60 * 60_000L && !busy && reaction == null) {
                lastBreakAt = now
                react(Trigger.BREAK)
                return
            }
        } else if (!snap.screenOn) {
            useStart = 0
        }

        if (hour() == 12 && prefs.getString("lunch_day", "") != today() && !busy && reaction == null) {
            prefs.edit().putString("lunch_day", today()).apply()
            react(Trigger.LUNCH)
            return
        }

        // ひとりのときの小さな動き（のび・手を振る・あくび・きょろきょろ）は 40〜120 秒ごと
        if (nextIdleAt == 0L) nextIdleAt = now + (40..120).random() * 1_000L
        if (now >= nextIdleAt && !busy && reaction == null && mood.pose == Pose.IDLE && walkJob?.isActive != true) {
            nextIdleAt = now + (40..120).random() * 1_000L
            val late = hour() >= 22 || hour() < 6
            // 下の線・ウィンドウの上に立っているときは、うろちょろ歩く・体操する・（下の線なら）寝転がることもある
            val standing = (perch == Perch.BOTTOM || perch == Perch.LEDGE) && imeTop <= 0 && !dragging && !settling && !airborne
            val roll = Math.random()
            when {
                standing && roll < 0.35 -> wander()
                standing && !late && roll < 0.47 -> react(Trigger.EXERCISE)
                standing && perch == Perch.BOTTOM && roll < 0.6 -> react(Trigger.LOUNGE)
                else -> react(if (late && Math.random() < 0.6) Trigger.IDLE_LATE else Trigger.IDLE)
            }
        }
    }

    private suspend fun updateImage() {
        val s = settings
        val mood: Mood = MascotBus.mood.value
        val r = reaction
        val m = c.mascots.active(s.activeMascotId)
        val heightPx = (dp(s.mascotSizeDp) * 1.4f).toInt()
        // 線に座っている・壁につかまっている間は、その姿勢のまま反応の動きだけ付ける
        val perchPose = perchPose(m)
        // 宙にいる間は「落ちる」の画像（まだ無ければ「驚く」）にする
        val airPose = if (!airborne) null else listOf(Pose.FALL, Pose.SURPRISED).firstOrNull { m?.hasPose(it) == true }
        val pose = airPose ?: perchPose ?: r?.pose ?: mood.pose
        val (bmp, skel) = withContext(Dispatchers.IO) {
            (m?.let { c.mascots.bitmap(it, pose, heightPx) }) to (m?.let { c.mascots.skeleton(it, pose) })
        }
        mascotView?.setImage(bmp, skel, pose)
        mascotView?.setAnimation(m?.animationFor(pose))
        mascotView?.setMirrored(perch == Perch.RIGHT && perchPose == Pose.CLING)
        // 壁につかまっている・宙にいる間は眠そうな動き（Zzz）にしない
        val motion = (r?.motion ?: mood.motion).let { mo ->
            if (mo == Motion.SLEEPY && (perchPose == Pose.CLING || airPose != null)) Motion.CALM else mo
        }
        mascotView?.setMotion(motion)
        if (!dragging && !settling && moveAnim?.isRunning != true) mascotParams?.let { placeOnLine(it, animate = false) }

        // ウィジェットはポーズか表示文が変わったときだけ更新
        if (s.displayMode.widget) {
            val key = "${m?.id}/${m?.version}/${mood.pose}/${mood.status}"
            if (key != lastWidgetKey) {
                lastWidgetKey = key
                withContext(Dispatchers.IO) { MascotWidget.updateAll(this@MascotService, m, mood) }
            }
        }
    }

    // ---- フローティング表示 ----

    private fun dp(v: Int): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics)

    private fun screen(): Pair<Int, Int> {
        val b = wm.currentWindowMetrics.bounds
        return b.width() to b.height()
    }

    /** ドラッグ中は、半分までなら画面の外にはみ出してよい。 */
    private fun clamp(p: WindowManager.LayoutParams) {
        val (sw, sh) = screen()
        p.x = p.x.coerceIn(-p.width / 2, sw - p.width / 2)
        p.y = p.y.coerceIn(-p.height / 2, sh - p.height / 2)
    }

    /** ステータスバーの下端と、ナビゲーションバー（キーボードが出ていればキーボード）の上端。ポケットセクレタリーが乗る線。 */
    private fun lines(): Pair<Int, Int> {
        val metrics = wm.currentWindowMetrics
        val ins = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val navTop = metrics.bounds.height() - ins.bottom
        // 会話画面が開いていればその上端に立つ（入力中も見えたまま、入力欄やキーボードを隠さない）
        val sheet = MascotBus.chatSheetTop.value.takeIf { MascotBus.chatVisible.value && it > ins.top }
        val bottom = when {
            sheet != null -> sheet
            imeTop > 0 -> minOf(navTop, imeTop)
            else -> navTop
        }
        return ins.top to bottom
    }

    // ---- キーボードの検知 ----

    /**
     * 幅 1px・画面の高さの透明なウィンドウを置き、キーボードに合わせて縮む・キーボードの高さが届くのを使って
     * キーボードの上端を知る（描画もタッチもしない。届くのはキーボードの出入りのときだけなので電池への影響はほぼ無い）。
     */
    private fun ensureImeProbe() {
        if (imeProbe != null) return
        val v = View(this)
        val lp = WindowManager.LayoutParams(
            1, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSPARENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        v.setOnApplyWindowInsetsListener { _, insets ->
            imeFromInsets = if (insets.isVisible(WindowInsets.Type.ime())) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
            scheduleIme()
            insets
        }
        v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            // キーボードの分だけウィンドウが縮んだら、その下端がキーボードの上端
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val bottom = loc[1] + view.height
            val (_, sh) = screen()
            imeFromLayout = if (sh - bottom > dp(120)) bottom else 0
            scheduleIme()
        }
        runCatching { wm.addView(v, lp) }.onSuccess { imeProbe = v }
    }

    private fun removeImeProbe() {
        imeProbe?.let { it.removeCallbacks(imeSettle); runCatching { wm.removeView(it) } }
        imeProbe = null
        imeTop = 0
        keyboardTop = 0
        formJob?.cancel()
    }

    /** キーボードの出入りのアニメーション中は何度も届くので、落ち着いてから反映する。 */
    private fun scheduleIme() {
        val v = imeProbe ?: return
        v.removeCallbacks(imeSettle)
        v.postDelayed(imeSettle, 150)
    }

    private fun applyIme() {
        val (_, sh) = screen()
        val top = when {
            imeFromInsets > dp(80) -> sh - imeFromInsets
            imeFromLayout > 0 -> imeFromLayout
            else -> 0
        }
        keyboardTop = top
        // ユーザー補助が ON なら、入力中の欄を囲む入力フォームの実際の上端に立つ
        val form = if (top > 0) formLine(top) else null
        // キーボードが出ている間は、入力フォーム（入力欄と送信ボタン）の上に立つ
        val next = when {
            top <= 0 -> 0
            form != null -> form
            else -> (top - dp(INPUT_BAR_DP)).toInt()
        }
        watchForm()
        requestImeLine(next)
    }

    /** 立つ線を移すのを待っている先（予測候補の列の出し入れで行ったり来たりしないように）。 */
    private var pendingImeLine = 0

    /**
     * 入力フォームの上端に合わせて立つ線を移す。1 文字ごとに予測候補の列が出たり消えたりして
     * フォームが上下しても動かないよう、しばらく同じ高さが続いたときだけ移る。
     * - キーボードが開いた・閉じた：すぐ移る
     * - フォームが上がった（重なってしまう）：0.35 秒続いたら移る
     * - フォームが下がった（少し浮いて見えるだけ）：1.5 秒続いたら移る
     * - 12dp 以内の差は無視する
     */
    private fun requestImeLine(target: Int) {
        // キーボードを開いたときは、予測候補の列が出てフォームが上がる分を最初から見込んで少し上に立つ。
        // そのあとフォームが上がってきても、その高さまでは動かずに済む。見込む高さはキーボード（IME）ごとに覚える
        val opening = target > 0 && imeTop <= 0
        if (opening) {
            imeId = currentIme()
            imeOpenTarget = target
            imeFirstRise = 0
        } else if (target > 0 && imeFirstRise == 0 && imeOpenTarget - target > dp(12)) {
            // 開いてから最初にフォームが上がった分（候補の列が出た分）
            imeFirstRise = imeOpenTarget - target
        } else if (target <= 0 && imeTop > 0) {
            learnCandidates()
        }
        val next = if (opening) (target - dp(candidateAllowance(imeId).toInt())).toInt() else target
        if (next <= 0 || imeTop <= 0) {
            imeDebounce?.cancel()
            pendingImeLine = 0
            if (next == imeTop) return
            val wasOpen = imeTop > 0
            imeTop = next
            if (next <= 0) {
                // キーボードを閉じた：座るのをやめて、元の線へ降りる
                inputSit = false
                walkJob?.cancel()
                mascotView?.setWalking(0)
            }
            trigger.trySend(Unit)
            // 下の線に立っているときは、キーボードの上に飛び乗る / 閉じたら元の線へ落ちる
            if (!dragging) mascotParams?.let { placeOnLine(it, animate = true) }
            // キーボードを開いた：入力フォームの端（近い方の壁際）まで歩いて、そこに座る
            if (next > 0 && !wasOpen) sitOnInputLater()
            return
        }
        val near = dp(12)
        // キーボードが出ている間は下へは移らない（候補の列が消えてフォームが下がっても、少し浮いて見えるだけなので動かない）。
        // フォームが上がってきてポケットセクレタリーに重なるときだけ上へ移る
        // ただし絵文字の一覧を閉じたときのように大きく（120dp を超えて）下がったときは、落ち着いてから下へ移る
        val farBelow = next > imeTop + dp(120)
        if (next >= imeTop - near && !farBelow) {
            // 元の高さに戻った：待っていた移動は取りやめる
            imeDebounce?.cancel()
            pendingImeLine = 0
            return
        }
        // 同じ先へ移るのを待っている最中なら、そのまま待つ
        if (pendingImeLine != 0 && kotlin.math.abs(next - pendingImeLine) <= near && imeDebounce?.isActive == true) return
        imeDebounce?.cancel()
        pendingImeLine = next
        val wait = if (farBelow) 1_500L else 350L
        imeDebounce = lifecycleScope.launch {
            delay(wait)
            if (keyboardTop <= 0) return@launch
            imeTop = pendingImeLine
            pendingImeLine = 0
            trigger.trySend(Unit)
            if (!dragging) mascotParams?.let { placeOnLine(it, animate = true, gentle = true) }
        }
    }

    // ---- 予測候補の列の高さの見込み（キーボードごとに覚える） ----
    private var imeId = ""
    private var imeOpenTarget = 0
    private var imeFirstRise = 0

    private fun currentIme(): String =
        runCatching { Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) }.getOrNull().orEmpty()

    /** 見込む高さ（dp）。初めてのキーボードは CANDIDATES_DP。 */
    private fun candidateAllowance(ime: String): Float =
        if (ime.isBlank()) CANDIDATES_DP.toFloat() else prefs.getFloat("ime_allow_$ime", CANDIDATES_DP.toFloat())

    /**
     * キーボードを閉じたときに、今回の様子から見込みを直す。
     * - 候補の列が出てフォームが上がった → その高さ（少し余裕を足す）に寄せる
     * - 上がらなかった（候補の列が最初から出ているキーボード）→ 見込みを減らす（入力フォームとのすき間が小さくなる）
     * - 大きく上がった（複数行・絵文字など）→ 判断しない
     */
    private fun learnCandidates() {
        val ime = imeId
        if (ime.isBlank()) return
        val old = candidateAllowance(ime)
        val density = resources.displayMetrics.density
        val rise = imeFirstRise / density
        val updated = when {
            imeFirstRise == 0 -> old * 0.6f
            rise <= 90f -> (old + rise + 4f) / 2f
            else -> return
        }.coerceIn(0f, 72f)
        prefs.edit().putFloat("ime_allow_$ime", updated).apply()
        imeFirstRise = 0
        imeOpenTarget = 0
    }

    /** 入力フォームの上端（ユーザー補助が OFF・見つからないときは null）。キーボードから遠い欄なら、キーボードの上端。 */
    private fun formLine(kbTop: Int): Int? {
        val f = InputFieldLocator.inputFormTop(kbTop, dp(FORM_MAX_DP).toInt()) ?: return null
        return if (kbTop - f > dp(FORM_NEAR_DP)) kbTop else f
    }

    /** キーボードが出ている間は、入力フォームの位置の変化（複数行になって高くなった等）に合わせて立つ線を直す。 */
    private fun watchForm() {
        formJob?.cancel()
        if (keyboardTop <= 0 || !InputFieldLocator.running) {
            InputFieldLocator.onChange = null
            return
        }
        // 入力欄で文字が変わったら（ユーザー補助からの合図）測り直す。合図が来ない場合に備えて 0.5 秒ごとにも測る。
        // 移るかどうかは requestImeLine が決める（しばらく同じ高さが続いたときだけ移る）
        val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        InputFieldLocator.onChange = { poke.trySend(Unit) }
        formJob = lifecycleScope.launch {
            while (keyboardTop > 0) {
                withTimeoutOrNull(500) { poke.receive() }
                // 入力フォームが新しい大きさに描き直されるのを少し待つ
                delay(80)
                val f = formLine(keyboardTop) ?: continue
                requestImeLine(f)
            }
            InputFieldLocator.onChange = null
        }
    }

    /** その線に合う姿勢の画像があるか（無ければ下の線に立つ）。 */
    private fun perchPose(m: Mascot?): Pose? = when (perch) {
        Perch.TOP -> Pose.SIT.takeIf { m?.hasPose(it) == true }
        Perch.LEFT, Perch.RIGHT -> Pose.CLING.takeIf { m?.hasPose(it) == true }
        // キーボードが出ている間は、入力フォームの上に座る
        Perch.BOTTOM -> Pose.SIT.takeIf { inputSit && imeTop > 0 && m?.hasPose(it) == true }
        Perch.LEDGE -> null
    }

    /** いまの乗り場所に合わせて置く（座る・壁につかまる姿勢の画像が無いときは下の線に立つ）。 */
    /** throwSpeed：下向きに投げたときの速さ（px/秒）。速く投げた・低い所から落ちたときは勢いよく落ちて弾む。 */
    /** gentle：入力フォームの高さに合わせる小さな移動（落ちたり弾んだりせず、すっと寄せる）。 */
    private fun placeOnLine(p: WindowManager.LayoutParams, animate: Boolean, throwSpeed: Float = 0f, gentle: Boolean = false) {
        val view = mascotView ?: return
        val (sw, _) = screen()
        val (topLine, bottomLine) = lines()
        val content = view.contentRect(p.width, p.height)
        val m = c.mascots.active(settings.activeMascotId)
        // ウィンドウの上端：キーボードや会話画面で隠れている間は、下の線に立つ
        val ledgeNow = ledge?.takeIf { perch == Perch.LEDGE && !MascotBus.chatVisible.value && it.top < bottomLine - dp(40) }
        val effective = when {
            perch == Perch.LEDGE -> if (ledgeNow != null) Perch.LEDGE else Perch.BOTTOM
            perchPose(m) == null -> Perch.BOTTOM
            else -> perch
        }
        // 入力フォームの上に座っている（腰をフォームの上端に）
        val sitOnInput = effective == Perch.BOTTOM && perchPose(m) == Pose.SIT
        val minX = (if (ledgeNow != null && effective == Perch.LEDGE) ledgeNow.left - content.left else -content.left).toInt()
        val maxX = (if (ledgeNow != null && effective == Perch.LEDGE) ledgeNow.right - content.right else sw - content.right).toInt()
        var tx = p.x.coerceIn(minX, maxX.coerceAtLeast(minX))
        var ty = p.y
        when (effective) {
            // 足元をナビゲーションバーの上の線に
            Perch.BOTTOM -> ty = if (sitOnInput) (bottomLine - (content.top + content.height() * 0.62f)).toInt() else bottomLine - p.height
            // 足元をウィンドウの上端に
            Perch.LEDGE -> ty = (ledgeNow?.top ?: bottomLine) - p.height
            // 腰（画像の 6 割ほどの高さ）をステータスバーの下の線に
            Perch.TOP -> ty = (topLine - (content.top + content.height() * 0.62f)).toInt()
            Perch.LEFT -> { tx = minX; ty = ty.coerceIn(topLine, bottomLine - p.height) }
            Perch.RIGHT -> { tx = maxX; ty = ty.coerceIn(topLine, bottomLine - p.height) }
        }
        if (tx == p.x && ty == p.y) { settling = false; return }
        moveAnim?.cancel()
        if (!animate) {
            p.x = tx
            p.y = ty
            runCatching { wm.updateViewLayout(view, p) }
            moveBubble()
            settling = false
            return
        }
        // 下の線へは、羽のようにゆっくりふんわり降りる（左右に少し揺れながら、最後はそっと着地）。それ以外はすっと寄せる
        val fromX = p.x
        val fromY = p.y
        val drop = (effective == Perch.BOTTOM || effective == Perch.LEDGE) && ty > fromY && !(gentle && kotlin.math.abs(ty - fromY) < dp(160))
        val dist = kotlin.math.hypot((tx - fromX).toFloat(), (ty - fromY).toFloat())
        // 勢いよく投げた・低い所から落ちた → すとんと落ちて地面で弾む。それ以外 → ふんわり降りる
        val quick = drop && (throwSpeed > dp(1800) || dist < dp(90))
        val fall = drop && !quick
        if (quick) {
            // 勢いよく落ちる：重力で加速しながら落ち、着地の速さに合わせて弾む
            p.x = tx
            settling = true
            lifecycleScope.launch { try { landing(ballistic(p, 0f, throwSpeed.coerceAtLeast(0f), ty, g = dp(2600), vTerm = dp(1700))) } finally { settling = false } }
            return
        }
        if (fall) {
            // ふだんの落下は見せ場：一瞬止まって→落ち始め→ふわっと減速して木の葉のように揺れながら降り→そっと着地
            p.x = tx
            settling = true
            lifecycleScope.launch { try { landing(showFall(p, ty)) } finally { settling = false } }
            return
        }
        val sway = if (fall) (dp(10) + dist * 0.03f).coerceAtMost(dp(28)) else 0f
        val swayTurns = if (fall) (1f + dist / dp(500)).coerceAtMost(2.5f) else 0f
        if (fall) mascotView?.setFloating(true)
        moveAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            setDuration(
                when {
                    fall -> (650 + kotlin.math.sqrt(dist) * 38).toLong().coerceIn(700L, 2400L)
                    quick -> (140 + kotlin.math.sqrt(dist) * 12).toLong().coerceAtMost(520L)
                    else -> 220L
                },
            )
            interpolator = when {
                fall -> android.view.animation.PathInterpolator(0.35f, 0f, 0.3f, 1f)
                quick -> AccelerateInterpolator(1.5f)
                else -> DecelerateInterpolator()
            }
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                // 揺れは降りるにつれて小さくする
                val swing = if (fall) (kotlin.math.sin(f * swayTurns * 2f * kotlin.math.PI.toFloat()) * sway * (1f - f)).toInt() else 0
                p.x = (fromX + (tx - fromX) * f).toInt() + swing
                p.y = (fromY + (ty - fromY) * f).toInt()
                mascotView?.let { runCatching { wm.updateViewLayout(it, p) } }
                moveBubble()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    settling = false
                    // 着地したら軽く沈み込む
                    if (fall) mascotView?.setFloating(false)
                    // 勢いよく落ちたら弾む（速く落ちたほど高く）
                    if (quick) {
                        mascotView?.bounce(0.6f + (throwSpeed / dp(3000)).coerceIn(0f, 0.7f) + (dist / dp(600)).coerceIn(0f, 0.3f))
                        if (throwSpeed > dp(2400)) afterHardLanding()
                    }
                    prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
                }
            })
            start()
        }
    }

    // ---- 線の上を歩く ----

    /** いまの線の上で動ける左右の範囲（ウィンドウの x）。 */
    private fun walkRange(p: WindowManager.LayoutParams): Pair<Int, Int> {
        val view = mascotView ?: return p.x to p.x
        val (sw, _) = screen()
        val content = view.contentRect(p.width, p.height)
        val ledgeNow = ledge?.takeIf { perch == Perch.LEDGE }
        val minX = (if (ledgeNow != null) ledgeNow.left - content.left else -content.left).toInt()
        val maxX = (if (ledgeNow != null) ledgeNow.right - content.right else sw - content.right).toInt()
        return minX to maxX.coerceAtLeast(minX)
    }

    /** targetX まで歩く（手足を動かしながら。遠いときは少し速く）。触られたら止まる。 */
    private suspend fun walkTo(p: WindowManager.LayoutParams, targetX: Int) {
        val v = mascotView ?: return
        val from = p.x
        if (kotlin.math.abs(targetX - from) < dp(8)) return
        val dist = kotlin.math.abs(targetX - from).toFloat()
        val ms = (dist / dp(80) * 1000).toLong().coerceIn(500L, 3_500L)
        v.setWalking(if (targetX > from) 1 else -1)
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                p.x = from + ((targetX - from) * (a.animatedValue as Float)).toInt()
                mascotView?.let { runCatching { wm.updateViewLayout(it, p) } }
                moveBubble()
            }
        }
        moveAnim?.cancel()
        moveAnim = anim
        try {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                anim.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                    }
                })
                cont.invokeOnCancellation { anim.cancel() }
                anim.start()
            }
        } finally {
            mascotView?.setWalking(0)
            prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
        }
    }

    /** ひとりのとき、線の上をうろちょろ歩く（1〜3 回、少し止まりながら）。 */
    private fun wander() {
        walkJob?.cancel()
        walkJob = lifecycleScope.launch {
            repeat((1..3).random()) { i ->
                val p = mascotParams ?: return@launch
                if (dragging || reaction != null || MascotBus.chatVisible.value || imeTop > 0) return@launch
                val (minX, maxX) = walkRange(p)
                if (maxX - minX < dp(80)) return@launch
                // 今いる所から 60dp 以上離れた所へ（端に寄りすぎない）
                val margin = ((maxX - minX) * 0.08f).toInt()
                var target = p.x
                repeat(6) { if (kotlin.math.abs(target - p.x) < dp(60)) target = (minX + margin..maxX - margin).random() }
                walkTo(p, target)
                if (i < 2) delay((600..2_000).random().toLong())
            }
        }
    }

    /** キーボードを開いたら、飛び乗ったあとで入力フォームの近い方の端まで歩き、そこに座る。 */
    private fun sitOnInputLater() {
        walkJob?.cancel()
        walkJob = lifecycleScope.launch {
            // キーボードの上に飛び乗る動きが終わるのを待つ
            delay(900)
            while (settling || moveAnim?.isRunning == true) delay(100)
            val p = mascotParams ?: return@launch
            if (imeTop <= 0 || perch != Perch.BOTTOM || dragging) return@launch
            if (c.mascots.active(settings.activeMascotId)?.hasPose(Pose.SIT) != true) return@launch
            if (reaction?.pose == Pose.LIE) clearReaction()
            val (minX, maxX) = walkRange(p)
            // 入力欄の真ん中をふさがないよう、近い方の端へ（端から少しだけ内側）
            val inset = dp(4).toInt()
            val target = if (p.x - minX < maxX - p.x) minX + inset else maxX - inset
            walkTo(p, target)
            if (imeTop <= 0 || dragging) return@launch
            inputSit = true
            updateImage()
            mascotParams?.let { placeOnLine(it, animate = true, gentle = true) }
        }
    }

    // ---- 壁での動き ----

    /**
     * 壁につかまったまま放っておかれたら、ときどき 登る／降りる／飛び降りる。
     * 登ったあとも、最後は必ず壁を伝って降りるか飛び降りるかして、地面に着く。
     * 触られたり会話を開いたりしたら、その場で止める。
     */
    private fun scheduleWallActions() {
        wallJob?.cancel()
        if (perch == Perch.TOP) { scheduleTopActions(); return }
        if (perch != Perch.LEFT && perch != Perch.RIGHT) return
        wallJob = lifecycleScope.launch {
            var climbedUp = false
            while (perch == Perch.LEFT || perch == Perch.RIGHT) {
                delay((if (climbedUp) (5..12).random() else (8..20).random()) * 1000L)
                val v = mascotView ?: return@launch
                val p = mascotParams ?: return@launch
                // 壁につかまる姿勢の画像が無いときは地面に立っているので何もしない
                if (perchPose(c.mascots.active(settings.activeMascotId)) == null) return@launch
                if (dragging || reaction != null || MascotBus.chatVisible.value || v.visibility != View.VISIBLE) continue
                val (topLine, bottomLine) = lines()
                val roomUp = p.y - topLine
                when {
                    // 登る（まだ登っていなくて、上に余裕があるとき）
                    !climbedUp && roomUp > dp(140) && Math.random() < 0.45 -> {
                        // ときどき上まで登り切って、上の線に座る
                        val toTop = Math.random() < 0.4 && c.mascots.active(settings.activeMascotId)?.hasPose(Pose.SIT) == true
                        val target = if (toTop) topLine else (p.y - roomUp * (0.3f + 0.4f * Math.random().toFloat())).toInt().coerceAtLeast(topLine)
                        climb(p, target)
                        if (toTop) {
                            climbOntoTop(p)
                            return@launch
                        }
                        climbedUp = true
                        if (Math.random() < 0.5) react(Trigger.CLIMB_TOP)
                    }
                    // 壁を伝って降り、地面に着く
                    Math.random() < 0.5 -> {
                        // 地面の少し上まで降りてから、手を離して着地する
                        climb(p, (bottomLine - p.height - dp(44).toInt()).coerceAtLeast(p.y))
                        delay(250)
                        landFromWall(p, jump = false)
                        return@launch
                    }
                    // 飛び降りる
                    else -> {
                        if (Math.random() < 0.5) react(Trigger.WALL_JUMP)
                        landFromWall(p, jump = true)
                        return@launch
                    }
                }
            }
        }
    }

    /** 壁を登り切ったら、上の線（ステータスバーの下）に腰掛ける。壁から少し内側に寄って座る。 */
    private suspend fun climbOntoTop(p: WindowManager.LayoutParams) {
        val fromLeft = perch == Perch.LEFT
        val content = mascotView?.contentRect(p.width, p.height) ?: return
        perch = Perch.TOP
        p.x += ((if (fromLeft) 1 else -1) * content.width() * 0.35f).toInt()
        prefs.edit().putString("perch", perch.name).putInt("x", p.x).apply()
        updateImage()
        placeOnLine(p, animate = true)
        delay(300)
        if (Math.random() < 0.6) react(Trigger.CLIMB_TOP)
        scheduleTopActions()
    }

    /** 上の線に座ったまま放っておかれたら、しばらくして飛び降りる（下の線へふわっと落ちる）。 */
    private fun scheduleTopActions() {
        wallJob?.cancel()
        wallJob = lifecycleScope.launch {
            while (perch == Perch.TOP) {
                delay((25..70).random() * 1000L)
                val v = mascotView ?: return@launch
                val p = mascotParams ?: return@launch
                if (perch != Perch.TOP) return@launch
                if (dragging || reaction != null || MascotBus.chatVisible.value || v.visibility != View.VISIBLE) continue
                if (Math.random() < 0.5) react(Trigger.WALL_JUMP)
                delay(400)
                perch = Perch.BOTTOM
                prefs.edit().putString("perch", perch.name).apply()
                settling = true
                updateImage()
                placeOnLine(p, animate = true)
                return@launch
            }
        }
    }

    /** 壁に沿って targetY まで登る／降りる（ゆっくり、手足を動かしながら）。 */
    private suspend fun climb(p: WindowManager.LayoutParams, targetY: Int) {
        val v = mascotView ?: return
        val from = p.y
        if (from == targetY) return
        v.setClimbing(if (targetY < from) -1 else 1)
        // 1 歩ずつ：手を伸ばす（体は止まったまま）→ 体を引き上げる → 少し止まる。降りるときは足から伸ばす
        val dir = if (targetY < from) -1 else 1
        val stepLen = if (dir < 0) dp(18) else dp(24)
        val stepMs = if (dir < 0) 640L else 540L
        val dist = kotlin.math.abs(targetY - from).toFloat()
        val steps = kotlin.math.ceil(dist / stepLen).toInt().coerceAtLeast(1)
        val fromX = p.x
        val away = if (perch == Perch.LEFT) 1 else -1
        val anim = ValueAnimator.ofFloat(0f, steps.toFloat()).apply {
            duration = steps * stepMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                val i = f.toInt().coerceAtMost(steps - 1)
                val u = (f - i).coerceIn(0f, 1f)
                // 手を伸ばす間（0〜0.35）は体を止め、引き上げる間（0.35〜0.85）だけ体が動く（MascotView.climbPhase と同じ区間）
                // 降りるときは手足の動きを逆に再生するので、体が動く区間も 0.15〜0.65 になる
                val pu = ((u - (if (dir < 0) 0.35f else 0.15f)) / 0.5f).coerceIn(0f, 1f)
                val m = pu * pu * (3f - 2f * pu)
                val moved = ((i + m) * stepLen).coerceAtMost(dist)
                p.y = from + (dir * moved).toInt()
                // 引き上げるときに体が壁から少し離れて戻る
                p.x = fromX + (away * kotlin.math.sin(m * kotlin.math.PI.toFloat()) * dp(2)).toInt()
                mascotView?.setClimbPhase(i, u)
                mascotView?.let { runCatching { wm.updateViewLayout(it, p) } }
                moveBubble()
            }
        }
        moveAnim?.cancel()
        moveAnim = anim
        try {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                anim.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                    }
                })
                cont.invokeOnCancellation { anim.cancel() }
                anim.start()
            }
        } finally {
            mascotView?.setClimbing(0)
            p.x = fromX
            prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
        }
    }

    /**
     * 重力に従って動かす（初速 vx・vy で飛び出し、targetY に着くまで）。着地の速さ（px/秒）を返す。
     * 空気の抵抗で落ちる速さは vTerm 以上にならない（跳んでから落ちる弧も、投げられて落ちるのも同じ計算）。
     */
    private suspend fun ballistic(
        p: WindowManager.LayoutParams, vx: Float, vy0: Float, targetY: Int,
        g: Float = dp(2000), vTerm: Float = dp(900),
    ): Float {
        airStart = AirState(p.x.toFloat(), p.y.toFloat(), vx, vy0)
        return simulate(p, targetY) { st, dt ->
        st.vy += g * dt
        if (st.vy > vTerm) st.vy += (vTerm - st.vy) * (1f - kotlin.math.exp(-dt / 0.12f))
        st.vx *= kotlin.math.exp(-dt / 1.2f)
        st.x += st.vx * dt
        st.y += st.vy * dt
        mascotView?.setAirVelocity(st.vy / dp(2200))
        }
    }

    /** 物理の計算の途中の状態。 */
    private class AirState(var x: Float, var y: Float, var vx: Float, var vy: Float, var t: Float = 0f)

    private var airStart: AirState? = null

    /** 宙にいる（落ちている・跳んでいる）間は true。表示する画像を「落ちる」にする。 */
    private var airborne = false

    private fun setAirborne(on: Boolean) {
        if (airborne == on) return
        airborne = on
        lifecycleScope.launch { updateImage() }
    }

    /**
     * 1 コマごとに step で速さと位置を進め、targetY に着いたら止める。着地の速さを返す。
     * 横は画面の中に収め、竜巻のような急な動きにならないよう 1 コマの長さを抑える。
     */
    private suspend fun simulate(p: WindowManager.LayoutParams, targetY: Int, step: (AirState, Float) -> Unit): Float {
        val view = mascotView ?: return 0f
        val (sw, _) = screen()
        val content = view.contentRect(p.width, p.height)
        val minX = (-content.left).toInt()
        val maxX = (sw - content.right).toInt().coerceAtLeast(minX)
        val st = airStart ?: AirState(p.x.toFloat(), p.y.toFloat(), 0f, 0f)
        airStart = null
        var last = -1L
        var done = false
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 12_000
            interpolator = android.view.animation.LinearInterpolator()
        }
        anim.addUpdateListener { a ->
            if (done) return@addUpdateListener
            val now = a.currentPlayTime
            val dt = if (last < 0) 0f else ((now - last) / 1000f).coerceIn(0f, 0.05f)
            last = now
            if (dt > 0f) {
                st.t += dt
                step(st, dt)
            }
            st.x = st.x.coerceIn(minX.toFloat(), maxX.toFloat())
            p.x = st.x.toInt()
            p.y = st.y.toInt().coerceAtMost(targetY)
            mascotView?.let { runCatching { wm.updateViewLayout(it, p) } }
            moveBubble()
            if (st.y >= targetY) {
                done = true
                a.end()
            }
        }
        moveAnim?.cancel()
        moveAnim = anim
        setAirborne(true)
        try {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                anim.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                    }
                })
                cont.invokeOnCancellation { anim.cancel() }
                anim.start()
            }
        } finally {
            setAirborne(false)
            mascotView?.setAirVelocity(0f)
            mascotView?.setAirTilt(0f)
            prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
        }
        return st.vy
    }

    /**
     * 見せる落下。離した所で一瞬ふわっと止まり、重力で落ち始めてから空気をはらんで減速し、
     * 木の葉のように左右へ揺れながら（揺れる向きに体を傾けて）ゆっくり降りる。地面の手前でさらに速さを落としてそっと着く。
     */
    private suspend fun showFall(p: WindowManager.LayoutParams, targetY: Int): Float {
        val view = mascotView ?: return 0f
        val dist = (targetY - p.y).toFloat().coerceAtLeast(1f)
        view.setFloating(true)
        // 離した瞬間：その場で小さく浮き上がって止まる（0.32 秒）
        delay(60)
        val g = dp(1500)
        // 降りる速さ：ふつうは dp(170)/秒。とても高い所からでも 4 秒ほどで降りきる
        val vTerm = maxOf(dp(170), dist / 4.2f)
        val vSoft = dp(80)
        val swayAmp = (dp(14) + dist * 0.025f).coerceAtMost(dp(34))
        val period = 1.7f
        val cx = p.x.toFloat()
        airStart = AirState(cx, p.y.toFloat(), 0f, -dp(90))
        val speed = simulate(p, targetY) { st, dt ->
            val remain = targetY - st.y
            when {
                // 浮き上がり → 止まる → 落ち始め
                st.t < 0.32f -> st.vy += dp(280) * dt / 0.32f + (if (st.vy < 0f) 0f else g * 0.15f * dt)
                else -> {
                    st.vy += g * dt
                    // 空気をはらんで、だんだん一定の速さに
                    val want = if (remain < dp(70)) vSoft else vTerm
                    if (st.vy > want) st.vy += (want - st.vy) * (1f - kotlin.math.exp(-dt / 0.28f))
                }
            }
            // 木の葉のような揺れ：落ち始めてから大きくなり、着地の手前で小さくなる
            val grow = ((st.t - 0.3f) / 0.8f).coerceIn(0f, 1f)
            val fadeOut = (remain / dp(90)).coerceIn(0f, 1f)
            val phase = (st.t - 0.3f).coerceAtLeast(0f) / period * 2f * kotlin.math.PI.toFloat()
            val off = kotlin.math.sin(phase) * swayAmp * grow * fadeOut
            st.x = cx + off
            st.y += st.vy * dt
            // 揺れて動く向きに体を傾ける。振り子の端では少し浮いて、真ん中で少し速く落ちる
            val swingV = kotlin.math.cos(phase) * grow * fadeOut
            mascotView?.setAirTilt(swingV * 11f)
            mascotView?.setAirVelocity((st.vy / dp(2200)) * 0.6f)
            if (st.t > 0.3f) st.y -= kotlin.math.abs(kotlin.math.sin(phase)) * dp(20) * dt * grow * fadeOut
        }
        view.setFloating(false)
        return speed
    }

    /** 着地の速さに合わせて、弾む（速い）か軽く沈み込む（遅い）。 */
    private fun landing(speed: Float) {
        val v = mascotView ?: return
        if (speed > dp(1300)) v.bounce(0.5f + ((speed - dp(1300)) / dp(2500)).coerceIn(0f, 0.8f)) else v.land()
        if (speed > dp(2400)) afterHardLanding()
    }

    /** 勢いよく着地したら、弾み終わってから「いたた…」か「着地成功」の反応（ときどき）。 */
    private fun afterHardLanding() {
        if (Math.random() > 0.6) return
        lifecycleScope.launch {
            delay(760)
            if (!dragging && reaction == null) react(Trigger.HARD_LANDING)
        }
    }

    /** 壁から地面へ：飛び降りる（壁から少し離れて、すとんと落ちて弾む）か、降りきった所で手を離して立つ。 */
    private suspend fun landFromWall(p: WindowManager.LayoutParams, jump: Boolean) {
        val wasLeft = perch == Perch.LEFT
        val away = if (wasLeft) 1f else -1f
        val (_, bottomLine) = lines()
        val ground = bottomLine - p.height
        perch = Perch.BOTTOM
        prefs.edit().putString("perch", perch.name).apply()
        // 跳んだ瞬間に立ち姿へ替える（動き始めてから替えるので、地面へ瞬間移動しない）
        lifecycleScope.launch { delay(80); updateImage() }
        val speed = if (jump) {
            // 壁を蹴って、弧を描いて飛び降りる
            ballistic(p, vx = away * dp(260), vy0 = -dp(620), targetY = ground, g = dp(1700), vTerm = dp(700))
        } else {
            // 地面の少し上で手を離し、小さく跳んで降りる
            ballistic(p, vx = away * dp(110), vy0 = -dp(260), targetY = ground, g = dp(1500), vTerm = dp(500))
        }
        landing(speed)
    }

    /** 離した場所から、どの線に乗るかを決める。 */
    private fun choosePerch(p: WindowManager.LayoutParams): Perch {
        val (sw, sh) = screen()
        val (topLine, _) = lines()
        val cx = p.x + p.width / 2
        val cy = p.y + p.height / 2
        return when {
            cy < topLine + sh * 0.15f -> Perch.TOP
            cx < sw * 0.12f -> Perch.LEFT
            cx > sw * 0.88f -> Perch.RIGHT
            else -> {
                // 真下に分割画面・ポップアップのウィンドウがあれば、その上端に落ちて乗る
                val w = ledgeBelow(p)
                ledgeId = w?.id ?: -1
                ledge = w?.bounds
                if (w != null) Perch.LEDGE else Perch.BOTTOM
            }
        }
    }

    private fun ensureMascotWindow() {
        MascotBus.overlayVisible.value = true
        ensureImeProbe()
        mascotView?.let { v ->
            if (v.visibility != View.VISIBLE) { v.visibility = View.VISIBLE; v.invalidate() }
            return
        }
        val w = dp(settings.mascotSizeDp).toInt()
        val h = (w * 1.4f).toInt()
        val (sw, sh) = screen()
        val p = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 線に座ると画面の上端より上にはみ出すため、画面の外にも置けるようにする
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", sw - w - dp(8).toInt())
            y = prefs.getInt("y", (sh * 0.55f).toInt())
        }
        clamp(p)
        val v = MascotView(this, object : MascotView.Listener {
            override fun onSingleTap(y: Float) {
                val now = System.currentTimeMillis()
                tapTimes.addLast(now)
                while (tapTimes.isNotEmpty() && now - tapTimes.first() > 8_000) tapTimes.removeFirst()
                when {
                    // 何度もつつかれると嫌がる
                    tapTimes.size >= 4 -> annoy()
                    // 頭のあたりはなでられたことにする
                    y in 0.12f..0.42f -> react(Trigger.PAT)
                    // 体をつつかれたら、ぴょんと跳ねて反応する（「待機中」などの状態は言わない）
                    else -> {
                        mascotView?.jump()
                        react(Trigger.POKE)
                    }
                }
            }

            override fun onDoubleTap() {
                // 呼ばれた反応（ときどき嫌がる）を見せてから会話画面を開く
                val reluctant = recentlyAnnoyed() || Math.random() < 0.25
                react(if (reluctant) Trigger.CALLED_RELUCTANT else Trigger.CALLED)
                lifecycleScope.launch {
                    delay(700)
                    startActivity(ChatActivity.intent(this@MascotService, voice = settings.inputMode == InputMode.VOICE))
                }
            }

            override fun onRapidTap(count: Int) = annoy()

            override fun onLongPress() = react(Trigger.LONG_PRESS)

            override fun onDragStart() {
                dragging = true
                settling = false
                wallJob?.cancel()
                walkJob?.cancel()
                inputSit = false
                mascotView?.setClimbing(0)
                mascotView?.setWalking(0)
                moveAnim?.cancel()
                dragStartX = p.x
                dragStartY = p.y
                removeBubble()
                react(Trigger.LIFTED)
            }

            override fun onDrag(dx: Float, dy: Float) {
                p.x = dragStartX + dx.toInt()
                p.y = dragStartY + dy.toInt()
                clamp(p)
                mascotView?.let { runCatching { wm.updateViewLayout(it, p) } }
                moveBubble()
            }

            override fun onDragEnd(pathLength: Float, vy: Float) {
                dragging = false
                // 離した場所に近い画面の線へ（上なら座る・左右なら壁につかまる・それ以外は下に落ちて立つ）
                perch = choosePerch(p)
                prefs.edit().putString("perch", perch.name).putInt("x", p.x).putInt("y", p.y).apply()
                // 振り回されると目を回す
                if (pathLength > screen().first * 2.5f) react(Trigger.DIZZY) else clearReaction()
                // 落ちる途中を飛ばさないよう、着くまでは画像の更新で位置を合わせ直さない
                settling = true
                lifecycleScope.launch {
                    updateImage()
                    placeOnLine(p, animate = true, throwSpeed = vy)
                    scheduleWallActions()
                }
            }
        })
        v.contentDescription = "ポケットセクレタリー（ダブルタップで話しかける）"
        runCatching { wm.addView(v, p) }.onSuccess {
            mascotView = v
            mascotParams = p
            raiseBubble()
            // updateImage の中で画像に合わせて線の上に置く。壁につかまっていたら、放っておかれたときの動きも始める
            lifecycleScope.launch { updateImage(); scheduleWallActions() }
        }
    }

    private fun hideMascot() {
        MascotBus.overlayVisible.value = false
        mascotView?.visibility = View.GONE
        removeBubble()
    }

    private fun removeMascotWindow() {
        MascotBus.overlayVisible.value = false
        removeBubble()
        mascotView?.let { runCatching { wm.removeView(it) } }
        mascotView = null
        mascotParams = null
    }

    // ---- 吹き出し ----

    private fun bubbleColors(): Triple<Int, Int, Int> {
        val s = settings
        if (s.palette == Palette.VSCODE) {
            c.vsThemes.get(s.vscodeThemeId)?.palette?.let { p ->
                return Triple(p.surfaceContainerHigh.toInt() or 0xFF000000.toInt(), p.onBackground.toInt() or 0xFF000000.toInt(), p.primary.toInt() or 0xFF000000.toInt())
            }
        }
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return if (night) Triple(0xFF2B2D36.toInt(), 0xFFE6E6EE.toInt(), 0xFF8E9BFF.toInt())
        else Triple(0xFFFFFFFF.toInt(), 0xFF1B1B1F.toInt(), 0xFF5E6AD2.toInt())
    }

    private fun showBubble(text: String?) {
        removeBubble()
        val p = mascotParams ?: return
        val mv = mascotView ?: return
        if (text.isNullOrBlank() || mv.visibility != View.VISIBLE) return
        val (bg, fg, stroke) = bubbleColors()
        val shown = if (text.length > 160) text.take(158) + "…" else text
        val tv = TextView(this).apply {
            this.text = shown
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * settings.chatScale)
            c.fonts.typeface(settings.chatFontId)?.let { typeface = it }
            val pad = dp(10).toInt()
            setPadding(pad, pad - 2, pad, pad - 2)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
            background = GradientDrawable().apply {
                cornerRadius = dp(14)
                setColor(bg)
                setStroke(dp(1).toInt().coerceAtLeast(1), stroke)
            }
            elevation = dp(4)
        }
        val (sw, _) = screen()
        val maxW = (sw * 0.75f).toInt()
        tv.maxWidth = maxW
        tv.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val bw = tv.measuredWidth
        val bh = tv.measuredHeight
        fun params(attached: Boolean) = WindowManager.LayoutParams(
            bw, bh,
            if (attached) WindowManager.LayoutParams.TYPE_APPLICATION_PANEL else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 押せるようにする（押すと会話画面を開く）。吹き出しの外の操作は、下のアプリにそのまま届く
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (attached) token = mv.windowToken
        }
        // 吹き出しを押したら、内容を見られる会話画面を開く（通知の報告・定期実行の結果は会話の履歴に入っている。つついたときの反応などでも同じ）
        tv.setOnClickListener {
            removeBubble()
            startActivity(ChatActivity.intent(this, voice = false))
        }
        // まずはポケットセクレタリーの子ウィンドウとして（必ず手前に出る）。出せなければ、ふつうの重ねて表示するウィンドウで
        var added = false
        if (mv.windowToken != null) {
            val bp = params(attached = true)
            bubbleAttached = true
            placeBubble(bp, p)
            added = runCatching { wm.addView(tv, bp) }.onSuccess { bubbleView = tv; bubbleParams = bp }.isSuccess
        }
        if (!added) {
            val bp = params(attached = false)
            bubbleAttached = false
            placeBubble(bp, p)
            runCatching { wm.addView(tv, bp) }.onSuccess { bubbleView = tv; bubbleParams = bp }
        }
        val secs = (settings.bubbleSeconds + shown.length / 20).coerceAtMost(30)
        bubbleJob = lifecycleScope.launch {
            delay(secs * 1000L)
            removeBubble()
        }
    }

    /**
     * 吹き出しを、描いている画像（頭）の上に重ならないように置く。
     * 上に入らなければ横（入る方）に、横にも入らなければ足元に出す。画像の範囲は contentRect から求める。
     */
    private fun placeBubble(bp: WindowManager.LayoutParams, p: WindowManager.LayoutParams) {
        val (sw, sh) = screen()
        val (topLine, _) = lines()
        val content = mascotView?.contentRect(p.width, p.height) ?: android.graphics.RectF(0f, p.height * 0.18f, p.width.toFloat(), p.height.toFloat())
        val gap = dp(6).toInt()
        // 跳ねたり弾んだりして頭が上がっても重ならないよう、少し余裕を取る
        val headTop = p.y + content.top.toInt() - (content.height() * 0.08f).toInt()
        val left = p.x + content.left.toInt()
        val right = p.x + content.right.toInt()
        val above = headTop - gap - bp.height
        when {
            above >= topLine -> {
                bp.x = (p.x + p.width / 2 - bp.width / 2).coerceIn(0, (sw - bp.width).coerceAtLeast(0))
                bp.y = above
            }
            right + gap + bp.width <= sw || left - gap - bp.width >= 0 -> {
                // 横に出す（広い方）
                bp.x = if (sw - right >= left) right + gap else left - gap - bp.width
                bp.y = (p.y + content.top.toInt() + dp(8).toInt()).coerceIn(topLine, (sh - bp.height).coerceAtLeast(topLine))
            }
            else -> {
                bp.x = (p.x + p.width / 2 - bp.width / 2).coerceIn(0, (sw - bp.width).coerceAtLeast(0))
                bp.y = (p.y + p.height + gap).coerceAtMost((sh - bp.height).coerceAtLeast(0))
            }
        }
        // 子ウィンドウの位置は、親（ポケットセクレタリーのウィンドウ）の左上からの相対
        if (bubbleAttached && bp.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL) {
            bp.x -= p.x
            bp.y -= p.y
        }
    }

    /** 吹き出しを一番手前に出し直す（ポケットセクレタリーのウィンドウを後から出したときに、吹き出しが背後に隠れないように）。 */
    private fun raiseBubble() {
        val tv = bubbleView ?: return
        val bp = bubbleParams ?: return
        // 子ウィンドウとして出していた吹き出しは、親が作り直されたら一緒に消えるので片付けるだけ
        if (bubbleAttached) { removeBubble(); return }
        runCatching { wm.removeView(tv) }
        runCatching { wm.addView(tv, bp) }.onFailure { bubbleView = null; bubbleParams = null }
    }

    private fun moveBubble() {
        val tv = bubbleView ?: return
        val bp = bubbleParams ?: return
        val p = mascotParams ?: return
        placeBubble(bp, p)
        runCatching { wm.updateViewLayout(tv, bp) }
    }

    private fun removeBubble() {
        bubbleJob?.cancel()
        bubbleJob = null
        bubbleView?.let { runCatching { wm.removeView(it) } }
        bubbleView = null
        bubbleParams = null
    }

    // ---- 通知 ----

    private fun createChannel() = ensureResidentChannel(this)

    /** 常駐の通知（Android の決まりで、動き続けるあいだは必ず出す）。文言は固定で、あとから書き換えない。 */
    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val talk = PendingIntent.getActivity(this, 1, ChatActivity.intent(this, voice = settings.inputMode == InputMode.VOICE), flags)
        val text = PendingIntent.getActivity(this, 2, ChatActivity.intent(this, voice = false), flags)
        val exit = PendingIntent.getService(this, 3, Intent(this, MascotService::class.java).setAction(ACTION_EXIT), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secretary)
            .setContentTitle("PocketSecretary")
            .setContentText(RESIDENT_TEXT)
            .setOngoing(true)
            // 更新しても音・振動・「今」の時刻表示で目立たせない
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(text)
            .addAction(0, "話しかける", talk)
            .addAction(0, "終了", exit)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
