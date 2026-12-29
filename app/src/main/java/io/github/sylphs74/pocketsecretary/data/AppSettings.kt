package io.github.sylphs74.pocketsecretary.data

enum class ThemeMode(val label: String) { SYSTEM("端末の設定に従う"), LIGHT("ライト"), DARK("ダーク") }

enum class Palette(val label: String) {
    DYNAMIC("壁紙から（Material You）"),
    AI("藍"),
    MATCHA("抹茶"),
    SAKURA("桜"),
    KOHAKU("琥珀"),
    SUMI("墨"),
    VSCODE("VS Code テーマ"),
}

object FontIds {
    const val SYSTEM = "builtin:system"
    const val SERIF = "builtin:serif"
    const val SANS = "builtin:sans"
    const val MONO = "builtin:mono"
}

/** 会話に使う AI。API キーは各社のものを使う。 */
enum class Provider(
    val label: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val keyHint: String,
    val note: String,
) {
    OPENAI(
        "ChatGPT（OpenAI）", "https://api.openai.com/v1", "gpt-5.4-mini",
        "sk-...", "画像生成・音声（Whisper系/TTS）にも同じキーを使います",
    ),
    PERPLEXITY(
        "Perplexity", "https://api.perplexity.ai", "fast",
        "pplx-...", "Web 検索つきで答えます。モデル欄は fast / low / medium / high（effort）か provider/model 形式",
    ),
    ANTHROPIC(
        "Claude（Anthropic）", "https://api.anthropic.com/v1", "claude-sonnet-5-5",
        "sk-ant-...", "",
    ),
    GEMINI(
        "Gemini（Google）", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.8-flash",
        "AIza...", "画像生成（Nano Banana）にも同じキーを使います",
    ),
    CUSTOM(
        "OpenAI 互換 API", "http://192.168.0.10:11434/v1", "",
        "（不要なら空欄）", "OpenRouter・Ollama・LM Studio など。ベース URL は /v1 まで",
    ),
}

enum class ImageProvider(val label: String, val defaultModel: String) {
    OPENAI("OpenAI（GPT Image）", "gpt-image-2"),
    GEMINI("Gemini（Nano Banana）", "gemini-3.1-flash-image"),
}

enum class VoiceEngine(val label: String) { ANDROID("Android 標準（無料）"), OPENAI("OpenAI（高品質・有料）") }

enum class ReplyMode(val label: String) { TEXT_AND_VOICE("文字＋音声"), TEXT_ONLY("文字のみ") }

enum class InputMode(val label: String) { VOICE("音声で話しかける"), TEXT("文字で入力する") }

enum class DisplayMode(val label: String, val overlay: Boolean, val widget: Boolean) {
    OVERLAY("フローティング表示", true, false),
    WIDGET("ウィジェットのみ", false, true),
    BOTH("フローティング＋ウィジェット", true, true),
}

object OpenAiVoices {
    val all = listOf("alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse", "marin", "cedar")
}

data class AppSettings(
    // 会話 AI
    val provider: Provider = Provider.OPENAI,
    val models: Map<Provider, String> = emptyMap(),
    val apiKeys: Map<Provider, String> = emptyMap(),
    val customBaseUrl: String = Provider.CUSTOM.defaultBaseUrl,
    val allowActions: Boolean = true,
    val historyTurns: Int = 10,
    /** 会話をポケットセクレタリー全員で共有する（切り替えても続きから話せる。話し方は切り替えた先のもの）。 */
    val sharedHistory: Boolean = false,
    /** 定期実行の既定の AI（空なら会話と同じ）とモデル（空ならその AI の既定。会話と同じ AI なら裏方のモデル）。個別の指定が優先。 */
    val scheduleProvider: String = "",
    val scheduleModel: String = "",
    /** 会話で現在地を AI に渡すときの細かさ（false：町名まで・約 100m、true：番地まで・正確な緯度経度）。 */
    val exactLocation: Boolean = false,

    // 画像生成
    val imageProvider: ImageProvider = ImageProvider.OPENAI,
    val openAiImageModel: String = ImageProvider.OPENAI.defaultModel,
    val geminiImageModel: String = ImageProvider.GEMINI.defaultModel,

    // 音声
    val inputMode: InputMode = InputMode.VOICE,
    val replyMode: ReplyMode = ReplyMode.TEXT_AND_VOICE,
    val sttEngine: VoiceEngine = VoiceEngine.ANDROID,
    val ttsEngine: VoiceEngine = VoiceEngine.ANDROID,
    val sttModel: String = "gpt-4o-mini-transcribe",
    val ttsModel: String = "gpt-4o-mini-tts",
    val ttsVoice: String = "coral",
    val ttsInstructions: String = "明るく親しみやすい口調で、テンポよく話してください。",
    val androidTtsRate: Float = 1.0f,
    val androidTtsPitch: Float = 1.0f,

    // 表示
    val serviceEnabled: Boolean = false,
    /** 端末の起動・アプリ更新のあとに自動で常駐を始める。 */
    val autoStart: Boolean = true,
    val displayMode: DisplayMode = DisplayMode.BOTH,
    val mascotSizeDp: Int = 120,
    val onlyOnHome: Boolean = false,
    val bubbleSeconds: Int = 8,
    val activeMascotId: String = "",

    // 状態判定
    val useUsageStats: Boolean = true,
    val useThermal: Boolean = true,
    val nightStart: Int = 0,
    val nightEnd: Int = 6,
    val lowBattery: Int = 15,
    val workPackages: Set<String> = emptySet(),
    /** ゲーム中はフローティングのポケットセクレタリーを隠す */
    val hideInGames: Boolean = true,
    /** ゲームとして扱うアプリ（Android の「ゲーム」分類に加えて） */
    val gamePackages: Set<String> = emptySet(),

    // 通知の報告（全アプリが対象。除外したアプリは報告しない）
    val notifyReport: Boolean = true,
    val notifyExcluded: Set<String> = emptySet(),
    /** 重要：報告時間帯の外でもすぐ報告する。 */
    val notifyImportant: Set<String> = emptySet(),
    /** サイレント：記録だけして、吹き出し・AI の要約はしない。 */
    val notifySilent: Set<String> = emptySet(),
    /** 報告する時間帯（0 時からの分）。外の時間は報告を保留し、時間帯に入ったらまとめて知らせる。開始＝終了なら終日。 */
    val reportStartMin: Int = 7 * 60,
    val reportEndMin: Int = 23 * 60 + 30,

    // 見た目
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val palette: Palette = Palette.DYNAMIC,
    val pureBlack: Boolean = false,
    val vscodeThemeId: String = "",
    val uiFontId: String = FontIds.SYSTEM,
    val chatFontId: String = FontIds.SYSTEM,
    val chatScale: Float = 1.0f,
) {
    fun keyFor(p: Provider): String = apiKeys[p].orEmpty()
    fun modelFor(p: Provider): String = models[p]?.takeIf { it.isNotBlank() } ?: p.defaultModel
    fun baseUrlFor(p: Provider): String = (if (p == Provider.CUSTOM) customBaseUrl else p.defaultBaseUrl).trimEnd('/')
    val imageModel: String get() = when (imageProvider) {
        ImageProvider.OPENAI -> openAiImageModel.ifBlank { ImageProvider.OPENAI.defaultModel }
        ImageProvider.GEMINI -> geminiImageModel.ifBlank { ImageProvider.GEMINI.defaultModel }
    }

    /** 報告してよい時刻（0 時からの分）か。 */
    fun inReportWindow(minute: Int): Boolean =
        if (reportStartMin == reportEndMin) true
        else if (reportStartMin < reportEndMin) minute in reportStartMin until reportEndMin
        else minute >= reportStartMin || minute < reportEndMin

    /** 夜間（就寝時間帯）か。開始 > 終了 なら日付をまたぐ。 */
    fun isNight(hour: Int): Boolean =
        if (nightStart == nightEnd) false
        else if (nightStart < nightEnd) hour in nightStart until nightEnd
        else hour >= nightStart || hour < nightEnd
}
