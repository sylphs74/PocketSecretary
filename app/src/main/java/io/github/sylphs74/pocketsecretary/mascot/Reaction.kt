package io.github.sylphs74.pocketsecretary.mascot

/**
 * 反応のきっかけ。きっかけごとに複数の反応（パターン）を登録でき、そのつど自然に選ばれる。
 * パターンを増やすときは [Reaction] に項目を足し、triggers に対応するきっかけを書くだけでよい。
 */
enum class Trigger {
    // 触られたとき
    PAT, POKE, CALLED, CALLED_RELUCTANT, ANNOYED, VERY_ANNOYED, LONG_PRESS, LIFTED, DIZZY,
    // 端末のできごと
    CHARGE_ON, CHARGE_OFF, FULL, BATTERY_LOW, MORNING, MORNING_HOLIDAY, EVENING, WELCOME, LATE_NIGHT, BREAK, LUNCH, NOTIFIED,
    // AI の応答ができあがった
    REPLY_DONE,
    // 体を動かしたあと（勢いよく着地・壁の上まで登った・壁から飛び降りる）
    HARD_LANDING, CLIMB_TOP, WALL_JUMP,
    // 乗っていたアプリの画面が替わって、上の縁から落ちる
    FELL_OFF,
    // 特別な日（その日に初めて画面を開いたとき）・金曜の夕方
    NEW_YEAR, NEW_YEARS_EVE, CHRISTMAS_EVE, CHRISTMAS, VALENTINE, WHITE_DAY, TANABATA, HALLOWEEN, SETSUBUN, FRIDAY_EVENING,
    // ひとりでいるとき（夜はあくびが多め）
    IDLE, IDLE_LATE,
    // ひとりでいるとき：体操する・下の線で寝転がる
    EXERCISE, LOUNGE,
}

/**
 * ポケットセクレタリーの一時的な反応（設定画面には出さない隠し動作）。
 * pose の画像がまだ無いときは待機の画像に動き（motion）だけ付けて見せる。
 * weight は同じきっかけの中での選ばれやすさ、cooldownMs は一度見せたあと再び選ばれるまでの最短時間。
 */
enum class Reaction(
    val triggers: Set<Trigger>,
    val pose: Pose,
    val motion: Motion,
    val durationMs: Long,
    val lines: List<String>,
    /** 吹き出しを出す確率。 */
    val lineChance: Float = 1f,
    val weight: Int = 10,
    val cooldownMs: Long = 0,
) {
    // ---- 触られたとき ----
    PAT(setOf(Trigger.PAT), Pose.HAPPY, Motion.HAPPY, 2_500, listOf("えへへ…", "くすぐったいです", "なでなで、うれしいです", "もっとなでてもいいですよ？")),
    PAT_SHY(setOf(Trigger.PAT), Pose.SHY, Motion.SHY, 2_500, listOf("ふふっ、ありがとうございます", "そ、そんなに褒めても何も出ませんよ？", "…もう少しだけ、なら"), weight = 4),
    POKE(
        setOf(Trigger.POKE), Pose.SURPRISED, Motion.SURPRISED, 1_200,
        listOf("ひゃっ", "はい？", "なんですか？", "わっ、びっくりしました", "どうかしましたか？", "ご用ですか？", "くすぐったいです"), 0.8f,
    ),
    POKE_LOOK(setOf(Trigger.POKE), Pose.IDLE, Motion.SURPRISED, 1_200, listOf("？", "呼びました？", "（きょとん）"), 0.7f, weight = 4),
    CALLED(setOf(Trigger.CALLED), Pose.HAPPY, Motion.HAPPY, 1_400, listOf("はいっ、お呼びですか？", "なんでしょう？", "ご用件をどうぞ")),
    CALLED_WAVE(setOf(Trigger.CALLED), Pose.WAVE, Motion.WAVE, 1_400, listOf("はーい、ここです！", "お待たせしました"), weight = 4),
    CALLED_RELUCTANT(setOf(Trigger.CALLED_RELUCTANT), Pose.ANNOYED, Motion.ANNOYED, 1_400, listOf("もう、なんですか〜", "はいはい、聞いてますよ", "いま忙しいんですけど…")),
    ANNOYED(setOf(Trigger.ANNOYED), Pose.ANNOYED, Motion.ANNOYED, 3_000, listOf("もう、つつかないでください！", "やめてください〜！", "怒りますよ？", "連打は禁止です！")),
    VERY_ANNOYED(setOf(Trigger.VERY_ANNOYED), Pose.ANNOYED, Motion.ANNOYED, 5_000, listOf("……（ぷいっ）", "知りません！", "しばらく口をききません")),
    SHY(setOf(Trigger.LONG_PRESS), Pose.SHY, Motion.SHY, 3_000, listOf("そんなに見つめないでください…", "て、照れます…", "あの…近いです…")),
    LIFTED(setOf(Trigger.LIFTED), Pose.SURPRISED, Motion.SURPRISED, 60_000, listOf("わっ！", "どこへ連れていくんですか？", "おっとっと"), 0.6f),
    DIZZY(setOf(Trigger.DIZZY), Pose.DIZZY, Motion.DIZZY, 3_500, listOf("目が回ります〜", "ふらふら…", "ぐるぐる〜")),

    // ---- 端末のできごと ----
    CHARGE_ON(setOf(Trigger.CHARGE_ON), Pose.HAPPY, Motion.HAPPY, 3_000, listOf("充電ありがとうございます！", "ごはんの時間ですね", "元気をチャージします")),
    CHARGE_NAP(setOf(Trigger.CHARGE_ON), Pose.SLEEP, Motion.SLEEPY, 3_000, listOf("充電中は、ちょっとだけお昼寝…", "ほかほかして眠くなってきました"), weight = 3),
    CHARGE_OFF(setOf(Trigger.CHARGE_OFF), Pose.WAVE, Motion.WAVE, 3_000, listOf("いってらっしゃいませ", "充電おしまいですね")),
    FULL(setOf(Trigger.FULL), Pose.HAPPY, Motion.HAPPY, 3_000, listOf("満タンになりました！", "充電完了です")),
    FULL_WAVE(setOf(Trigger.FULL), Pose.WAVE, Motion.WAVE, 3_000, listOf("元気いっぱいです！", "100% です。いつでもどうぞ"), weight = 4),
    BATTERY_LOW(setOf(Trigger.BATTERY_LOW), Pose.SURPRISED, Motion.SLEEPY, 3_500, listOf("電池が少なくなってきました…", "そろそろ充電しませんか？", "お腹がすいてきました…（電池的に）")),
    MORNING(setOf(Trigger.MORNING), Pose.WAVE, Motion.WAVE, 3_500, listOf("おはようございます！", "おはようございます。今日も一日がんばりましょう")),
    MORNING_STRETCH(setOf(Trigger.MORNING), Pose.HAPPY, Motion.HAPPY, 3_500, listOf("おはようございます。よく眠れましたか？", "んーっ、いい朝ですね"), weight = 5),
    MORNING_HOLIDAY(setOf(Trigger.MORNING_HOLIDAY), Pose.HAPPY, Motion.HAPPY, 3_500, listOf("おはようございます。今日はお休みですね", "ゆっくりできる朝ですね", "お休みの日も、おはようございます！")),
    EVENING(setOf(Trigger.EVENING), Pose.WAVE, Motion.WAVE, 3_500, listOf("今日もおつかれさまでした！", "おつかれさまです。ひと息つきましょう", "夕方ですね。今日もがんばりました")),
    WELCOME(setOf(Trigger.WELCOME), Pose.WAVE, Motion.WAVE, 3_000, listOf("おかえりなさい！", "お待ちしてました")),
    WELCOME_HAPPY(setOf(Trigger.WELCOME), Pose.HAPPY, Motion.HAPPY, 3_000, listOf("おかえりなさい、待ってました！", "やっと会えました！"), weight = 4),
    LATE_NIGHT(setOf(Trigger.LATE_NIGHT), Pose.SLEEP, Motion.SLEEPY, 3_500, listOf("まだ起きてるんですか？そろそろ寝ましょう", "ふぁ…夜更かしはほどほどに")),
    BREAK(setOf(Trigger.BREAK), Pose.IDLE, Motion.WAVE, 4_000, listOf("そろそろ少し休憩しませんか？", "目を休めるのも大事ですよ", "肩、こってませんか？")),
    LUNCH(setOf(Trigger.LUNCH), Pose.HAPPY, Motion.HAPPY, 3_500, listOf("お昼の時間ですね", "お昼ごはん、何にしますか？")),
    NOTIFIED(setOf(Trigger.NOTIFIED), Pose.SURPRISED, Motion.SURPRISED, 1_200, emptyList()),
    NOTIFIED_LOOK(setOf(Trigger.NOTIFIED), Pose.PHONE, Motion.CALM, 1_500, emptyList(), lineChance = 0f, weight = 4),

    FRIDAY_EVENING(setOf(Trigger.FRIDAY_EVENING), Pose.HAPPY, Motion.HAPPY, 3_500, listOf("今週もおつかれさまでした！", "金曜日の夕方です。週末はゆっくり休みましょう", "一週間、よくがんばりました！")),

    // ---- 特別な日 ----
    NEW_YEAR(setOf(Trigger.NEW_YEAR), Pose.HAPPY, Motion.HAPPY, 4_000, listOf("あけましておめでとうございます！今年もよろしくお願いします", "新しい一年ですね。今年もしっかりお手伝いします！")),
    NEW_YEARS_EVE(setOf(Trigger.NEW_YEARS_EVE), Pose.WAVE, Motion.WAVE, 4_000, listOf("今年も一年、おつかれさまでした", "大みそかですね。来年もよろしくお願いします")),
    CHRISTMAS_EVE(setOf(Trigger.CHRISTMAS_EVE), Pose.HAPPY, Motion.HAPPY, 4_000, listOf("今日はクリスマスイブですね", "素敵なイブになりますように")),
    CHRISTMAS(setOf(Trigger.CHRISTMAS), Pose.WAVE, Motion.WAVE, 4_000, listOf("メリークリスマス！", "サンタさん、来てくれましたか？")),
    VALENTINE(setOf(Trigger.VALENTINE), Pose.SHY, Motion.SHY, 4_000, listOf("今日はバレンタインですね…（そわそわ）", "チョコ、たくさんもらえましたか？")),
    WHITE_DAY(setOf(Trigger.WHITE_DAY), Pose.SHY, Motion.SHY, 4_000, listOf("今日はホワイトデーですね", "お返し、準備できてますか？")),
    TANABATA(setOf(Trigger.TANABATA), Pose.HAPPY, Motion.HAPPY, 4_000, listOf("今日は七夕ですね。お願いごとは決まりましたか？", "晴れて天の川が見えるといいですね")),
    HALLOWEEN(setOf(Trigger.HALLOWEEN), Pose.SURPRISED, Motion.SURPRISED, 4_000, listOf("トリック・オア・トリート！", "お菓子をくれないと、いたずらしちゃいますよ？")),
    SETSUBUN(setOf(Trigger.SETSUBUN), Pose.ANNOYED, Motion.ANNOYED, 4_000, listOf("鬼は外！福は内！", "今日は節分ですね。恵方巻、食べますか？")),

    // ---- AI の応答 ----
    REPLY_DONE(setOf(Trigger.REPLY_DONE), Pose.HAPPY, Motion.HAPPY, 1_500, listOf("できました！", "お待たせしました"), 0.4f),
    REPLY_DONE_WAVE(setOf(Trigger.REPLY_DONE), Pose.WAVE, Motion.WAVE, 1_500, listOf("どうぞ！"), 0.3f, weight = 5),

    // ---- 体を動かしたあと ----
    HARD_LANDING(setOf(Trigger.HARD_LANDING), Pose.DIZZY, Motion.DIZZY, 1_800, listOf("いたた…", "ふぅ、びっくりしました", "もう少しやさしく下ろしてください…"), 0.7f),
    LANDING_POSE(setOf(Trigger.HARD_LANDING), Pose.HAPPY, Motion.HAPPY, 1_500, listOf("着地成功です！", "10 点満点！"), 0.7f, weight = 6),
    CLIMB_TOP(setOf(Trigger.CLIMB_TOP), Pose.HAPPY, Motion.HAPPY, 2_000, listOf("いい眺めです！", "ここまで登りました", "ふぅ、ひと休み"), 0.6f),
    FELL_OFF(setOf(Trigger.FELL_OFF), Pose.SURPRISED, Motion.SURPRISED, 1_500, listOf("わわっ！", "あっ、足場が…！", "きゃっ"), 0.7f),
    WALL_JUMP(setOf(Trigger.WALL_JUMP), Pose.HAPPY, Motion.HAPPY, 900, listOf("えいっ！", "とうっ！", "それっ！"), 0.6f),

    // ---- ひとりでいるとき ----
    EXERCISE(
        setOf(Trigger.EXERCISE), Pose.IDLE, Motion.EXERCISE, 8_000,
        listOf("体操の時間です！", "いっち、にー、さん、しっ", "のびのび〜", "体をほぐしましょう"), 0.7f, cooldownMs = 8 * 60_000,
    ),
    LOUNGE(
        setOf(Trigger.LOUNGE), Pose.LIE, Motion.CALM, 25_000,
        listOf("ちょっと横になりますね", "ごろーん", "床がひんやりして気持ちいいです"), 0.5f, cooldownMs = 10 * 60_000,
    ),
    YAWN(setOf(Trigger.IDLE, Trigger.IDLE_LATE), Pose.SLEEP, Motion.SLEEPY, 2_500, listOf("ふぁ〜あ…", "ちょっと眠いです"), 0.6f, weight = 10),
    STRETCH(setOf(Trigger.IDLE), Pose.HAPPY, Motion.HAPPY, 2_500, listOf("んーっ…", "のびのび〜"), 0.4f),
    WAVE_IDLE(setOf(Trigger.IDLE), Pose.WAVE, Motion.WAVE, 2_500, listOf("（ふりふり）", "ここにいますよ〜"), 0.3f),
    LOOK_AROUND(setOf(Trigger.IDLE), Pose.IDLE, Motion.WAVE, 2_500, listOf("きょろきょろ…"), 0.3f),
    HUM(setOf(Trigger.IDLE), Pose.HAPPY, Motion.TALK, 3_000, listOf("ふんふふ〜ん♪", "らら〜♪"), 0.5f, weight = 6, cooldownMs = 20 * 60_000L),
    PEEK_PHONE(setOf(Trigger.IDLE), Pose.PHONE, Motion.CALM, 3_500, listOf("なにか面白いニュース、ないかな…", "（スマホをちらっ）"), 0.3f, weight = 5),
    BUSY_WORK(setOf(Trigger.IDLE), Pose.WORK, Motion.BUSY, 3_500, listOf("今のうちにお仕事を…", "カタカタ…"), 0.3f, weight = 4, cooldownMs = 15 * 60_000L),
    THINK(setOf(Trigger.IDLE), Pose.IDLE, Motion.BUSY, 3_000, listOf("うーん…今日の予定は…", "あれ、なにか忘れているような…"), 0.4f, weight = 5, cooldownMs = 20 * 60_000L),
    DANCE(setOf(Trigger.IDLE), Pose.HAPPY, Motion.HAPPY, 3_500, listOf("♪〜", "（ステップ、ステップ）"), 0.4f, weight = 3, cooldownMs = 30 * 60_000L),
    SNEEZE(setOf(Trigger.IDLE), Pose.SURPRISED, Motion.SURPRISED, 1_500, listOf("くしゅん！", "…だれか噂してます？"), 0.8f, weight = 2, cooldownMs = 60 * 60_000L),
    SHY_GLANCE(setOf(Trigger.IDLE), Pose.SHY, Motion.SHY, 2_500, listOf("…見てました？", "（ちらっ）"), 0.4f, weight = 3, cooldownMs = 30 * 60_000L),
    DOZE(setOf(Trigger.IDLE_LATE), Pose.SLEEP, Motion.SLEEPY, 3_500, listOf("すぴー…", "むにゃ…まだ起きてます…"), 0.5f, weight = 8),
}

/**
 * きっかけに合う反応を選ぶ。同じ反応・同じセリフが続かないようにし、長さにも少し揺らぎを付けて機械的に見えないようにする。
 */
object ReactionPicker {
    private val lastShown = HashMap<Reaction, Long>()
    private val lastLine = HashMap<Reaction, String>()
    private var last: Reaction? = null

    fun pick(trigger: Trigger, now: Long = System.currentTimeMillis()): Reaction? {
        val all = Reaction.entries.filter { trigger in it.triggers }
        if (all.isEmpty()) return null
        val ready = all.filter { r -> now - (lastShown[r] ?: 0L) >= r.cooldownMs }.ifEmpty { all }
        // 直前と同じ反応は、ほかに候補があれば避ける
        val pool = ready.filter { it != last }.ifEmpty { ready }
        val total = pool.sumOf { it.weight.coerceAtLeast(1) }
        var x = (Math.random() * total).toInt()
        val r = pool.firstOrNull { x -= it.weight.coerceAtLeast(1); x < 0 } ?: pool.last()
        lastShown[r] = now
        last = r
        return r
    }

    /** セリフ（出さないこともある）。直前と同じセリフは避ける。 */
    fun line(r: Reaction): String? {
        if (r.lines.isEmpty() || Math.random() >= r.lineChance) return null
        val l = r.lines.filter { it != lastLine[r] }.ifEmpty { r.lines }.random()
        lastLine[r] = l
        return l
    }

    /** 表示する長さ（±15% の揺らぎ。長く続く反応はそのまま）。 */
    fun duration(r: Reaction): Long =
        if (r.durationMs >= 30_000) r.durationMs else (r.durationMs * (0.85 + Math.random() * 0.3)).toLong()
}
