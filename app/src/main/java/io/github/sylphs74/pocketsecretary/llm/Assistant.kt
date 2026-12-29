package io.github.sylphs74.pocketsecretary.llm

import android.content.Context
import io.github.sylphs74.pocketsecretary.actions.DeviceActions
import io.github.sylphs74.pocketsecretary.connect.Connectors
import io.github.sylphs74.pocketsecretary.core.CompositionRoot
import io.github.sylphs74.pocketsecretary.core.adapter.Capability
import io.github.sylphs74.pocketsecretary.core.adapter.ConversationAdapter
import io.github.sylphs74.pocketsecretary.core.character.CharacterModule
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.SecretBox
import io.github.sylphs74.pocketsecretary.mascot.Trigger
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import io.github.sylphs74.pocketsecretary.connect.ToolResult
import io.github.sylphs74.pocketsecretary.data.ReplyMode
import io.github.sylphs74.pocketsecretary.data.SettingsRepository
import io.github.sylphs74.pocketsecretary.mascot.Mascot
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.mascot.MascotRepository
import io.github.sylphs74.pocketsecretary.notify.AiResultStore
import io.github.sylphs74.pocketsecretary.schedule.ScheduleActions
import io.github.sylphs74.pocketsecretary.schedule.Schedules
import io.github.sylphs74.pocketsecretary.voice.SpeechOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** チャット欄の 1 行。kind: user / assistant / report（通知の報告）/ action / error */
/** 返答を取れなかったことを示す表示か（会話の画面に「再送」を出す）。 */
fun isFailure(text: String): Boolean = text.startsWith("応答の取得に失敗しました") || text.startsWith("AI の返答が空")

data class ChatMessage(
    val kind: String,
    val text: String,
    val sources: List<Source> = emptyList(),
    val time: Long = System.currentTimeMillis(),
    /** report のときの通知元アプリ名とパッケージ名 */
    val label: String = "",
    val pkg: String = "",
)

/**
 * 4 層構成の「キャラクター制御」層。常駐中のキャラクターの会話を担当する。
 * 接続アダプター（API 型・WebView 型）は合成ルートから受け取り、アダプターの能力に応じて使える機能を決める。
 * 失敗しても別の AI に切り替えたり、勝手に送り直したりはしない。
 * 画面を閉じても応答・読み上げ・操作が続くよう、アプリ全体のスコープで動く。
 */
class Assistant(
    private val context: Context,
    private val settings: SettingsRepository,
    private val mascots: MascotRepository,
    private val speech: SpeechOutput,
    private val schedules: Schedules,
    private val aiResults: AiResultStore,
    private val connectors: Connectors,
    val composition: CompositionRoot,
    private val scope: CoroutineScope,
) {
    /** 会話の記録はキャラクターごとに、端末内で暗号化して保存する。 */
    private val historyDir = File(context.filesDir, "history").apply { mkdirs() }
    private fun fileOf(id: String) = File(historyDir, "$id.enc")
    private val legacyFile = File(context.filesDir, "conversation.json")
    @Volatile private var currentId: String? = null
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages

    /** 作っている途中の返答（少しずつ届く文字。届いていないときは null）。 */
    private val _streaming = MutableStateFlow<String?>(null)
    val streaming: StateFlow<String?> = _streaming
    private var job: Job? = null

    init {
        // 常駐するキャラクターが変わったら、そのキャラクターの会話に切り替える（前の応答は止める）
        scope.launch {
            settings.settings.map { it.activeMascotId to it.sharedHistory }.distinctUntilChanged().collect { (id, shared) ->
                // 会話を共有するときは、全員で一つの会話（"shared"）を使う
                val resolved = if (shared) SHARED else mascots.active(id)?.id ?: "default"
                if (resolved == currentId) return@collect
                job?.cancel()
                MascotBus.thinking.value = false
                val exists = withContext(Dispatchers.IO) { fileOf(resolved).isFile }
                // 共有を始めたときは、いまの会話を引き継ぐ
                val list = if (resolved == SHARED && !exists && currentId != null) _messages.value
                    else withContext(Dispatchers.IO) { load(resolved) }
                // 読み込みより先に話しかけていた場合は、その発言を消さずに後ろにつなげる
                val early = if (currentId == null) _messages.value else emptyList()
                currentId = resolved
                _messages.value = (list + early).takeLast(MAX)
            }
        }
    }

    /** いま常駐しているキャラクター、その接続アダプターと使える機能。 */
    data class Session(val mascot: Mascot?, val settings: AppSettings, val adapter: ConversationAdapter, val modules: Set<CharacterModule>)

    suspend fun session(): Session {
        val s = settings.current()
        val m = mascots.active(s.activeMascotId)
        val a = composition.adapter(m, s)
        return Session(m, s, a, composition.modules(m, a))
    }

    /** 裏方の仕事（通知の要約・定期実行・通勤ルート）用：キャラクターで「裏方のモデル」を選んでいればそのモデルにする。 */
    suspend fun backgroundSession(): Session {
        val s = settings.current()
        val m = mascots.active(s.activeMascotId)
        val a = composition.backgroundAdapter(m, s)
        return Session(m, s, a, composition.modules(m, a))
    }

    val busy: StateFlow<Boolean> get() = MascotBus.thinking

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty() || MascotBus.thinking.value) return
        speech.stop()
        post(ChatMessage("user", t))
        connectors.userSpoke()
        // 中止した前の応答が、まだ後片付けの途中かもしれない：終わるのを待ってから答える
        // （待たずに始めると、前の応答の後片付けで「考え中」が消えたり、同じ会話に二つの応答が重なったりする）
        val prev = job
        MascotBus.thinking.value = true
        job = scope.launch(UsageTag("会話")) {
            try {
                prev?.cancelAndJoin()
                respond()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                post(ChatMessage("error", "応答の取得に失敗しました: ${e.message}"))
            } finally {
                // 中止されていなければ「考え中」を消す（中止のときは cancel() が消し、次の応答の表示はそのまま）
                if (currentCoroutineContext().isActive) MascotBus.thinking.value = false
            }
        }
    }

    /**
     * 返答の取得に失敗したとき、もう一度答えさせる（同じ発言は会話に足さず、失敗の表示だけを消して、そこまでの続きから答え直す）。
     */
    fun retry() {
        if (MascotBus.thinking.value) return
        val list = _messages.value
        val lastUser = list.indexOfLast { it.kind == "user" }
        if (lastUser < 0) return
        // 最後に出ているのが失敗の表示のときだけ（途中の一言「確認しますね」や連携の結果のあとで失敗した場合も、続きから答え直す）
        val last = list.lastOrNull { it.kind != "tool" } ?: return
        if (!(last.kind == "error" && isFailure(last.text))) return
        _messages.value = list.filterIndexed { i, m -> i <= lastUser || !(m.kind == "error" && isFailure(m.text)) }
        speech.stop()
        val prev = job
        MascotBus.thinking.value = true
        job = scope.launch(UsageTag("会話")) {
            try {
                prev?.cancelAndJoin()
                respond()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                post(ChatMessage("error", "応答の取得に失敗しました: ${e.message}"))
            } finally {
                if (currentCoroutineContext().isActive) MascotBus.thinking.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        MascotBus.thinking.value = false
        _streaming.value = null
        MascotBus.speaking.value = false
        speech.stop()
    }

    /**
     * 返答の途中で中止し、まだ答えていない最後の発言を会話から取り下げて、その文を返す（入力欄に戻して直せるように）。
     * 取り下げた発言は AI 側の会話にだけ残っているかもしれないので、次の発言は新しい会話で送る（端末の直近のやりとりは引き継ぐ）。
     */
    fun cancelAndTakeBack(): String? {
        cancel()
        val list = _messages.value
        val lastUser = list.indexOfLast { it.kind == "user" }
        if (lastUser < 0) return null
        // 最後の発言のあとに返答がもう出ていれば、取り下げない
        if (list.drop(lastUser + 1).any { it.kind == "assistant" && !isInterim(list, it) }) return null
        val text = list[lastUser].text
        // 中止までに実行した連携の記録（予定を作った等）は残す
        _messages.value = list.take(lastUser) + list.drop(lastUser + 1).filter { it.kind == "action" || (it.kind == "error" && it.text.startsWith("連携:")) }
        val snapshot = _messages.value
        val id = currentId
        scope.launch {
            if (id != null) withContext(saveDispatcher) { save(id, snapshot) }
            quietNewConversation = true
            runCatching { session().adapter.reset() }
        }
        return text
    }

    /** 連携・調べものの前の一言（あとに連携の記録が続く返答）か。 */
    private fun isInterim(list: List<ChatMessage>, m: ChatMessage): Boolean {
        val i = list.indexOf(m)
        return i >= 0 && list.drop(i + 1).any { it.kind == "tool" }
    }

    /** 中止で発言を取り下げたあとの、新しい会話を始めた知らせは出さない。 */
    @Volatile private var quietNewConversation = false

    fun stopSpeaking() = speech.stop()

    /** 会話をはじめからにする（端末の記録を消し、AI 側の会話も新しくする）。 */
    fun clear() {
        cancel()
        _messages.value = emptyList()
        val id = currentId
        scope.launch {
            runCatching { session().adapter.reset() }
            withContext(saveDispatcher) { id?.let { fileOf(it).delete(); File(fileOf(it).path + ".bak").delete() } }
        }
    }

    private suspend fun respond() {
        val ses = session()
        val s = ses.settings
        val mascot = ses.mascot
        if (!ses.adapter.has(Capability.NATIVE_MESSAGES)) {
            post(ChatMessage("error", "接続先が ${ses.adapter.label} のため、会話パネルの中の画面から送ってください"))
            return
        }
        MascotBus.thinking.value = true
        // 返答が届き始めたら、少しずつ表示し、ポケットセクレタリーは話す動きにする（<<ACTION の行は見せない）
        val live = StringBuilder()
        val onDelta: (String) -> Unit = { d ->
            synchronized(live) {
                live.append(d)
                // 途中の出典（リンク）は見せない（返答の最後にまとめて出す）
                val shown = Citations.strip(live.toString().substringBefore("<<")).first.trimEnd()
                if (shown.isNotBlank()) {
                    MascotBus.thinking.value = false
                    MascotBus.speaking.value = true
                    _streaming.value = shown
                }
            }
        }
        val reply = try {
            val turns = _messages.value
                .filter { it.kind in setOf("user", "assistant", "report", "schedule", "tool") }
                .takeLast(s.historyTurns * 3 + 1)
                .map { Turn(if (it.kind == "user" || it.kind == "tool") "user" else "assistant", it.text) }
                .toMutableList()
            // 日時・端末の状態は、最後の発言の先頭に付ける（指示を毎回同じにして、キャッシュで入力の料金を下げる）
            val lastUser = turns.indexOfLast { it.role == "user" }
            if (lastUser >= 0) turns[lastUser] = turns[lastUser].copy(text = situation() + "\n" + turns[lastUser].text)
            chatWithTools(ses.adapter, systemPrompt(mascot, ses.modules, s.allowActions, nativeSearch = ses.adapter.has(Capability.WEB_SEARCH), volatileInPrompt = false), turns, ses.modules, stateless = false, onDelta = onDelta) { step ->
                // 中止されたあとは、途中経過を会話に残さない
                currentCoroutineContext().ensureActive()
                // 連携・調べものの間は、途中まで表示した返答をいったん閉じて「考え中」に戻す
                synchronized(live) { live.setLength(0) }
                _streaming.value = null
                MascotBus.speaking.value = false
                MascotBus.thinking.value = true
                // 途中の一言（「確認しますね」など）と、連携の実行記録を会話に残す
                if (step.text.isNotBlank()) post(ChatMessage("assistant", step.text))
                step.results.forEach { r -> post(ChatMessage(if (r.ok) "action" else "error", "連携: ${r.summary}")) }
                post(ChatMessage("tool", step.toolText.take(4000)))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 中止されたあとに通信が切れた失敗は、知らせない
            currentCoroutineContext().ensureActive()
            post(ChatMessage("error", "応答の取得に失敗しました: ${e.message}"))
            MascotBus.bubble.tryEmit("ごめんなさい、うまく答えられませんでした…")
            null
        } finally {
            // 中止されたときの後片付けは cancel() が済ませている（次の応答が始まっていれば、その表示を消さない）
            if (currentCoroutineContext().isActive) {
                MascotBus.thinking.value = false
                _streaming.value = null
                MascotBus.speaking.value = false
            }
        }
        reply ?: return
        currentCoroutineContext().ensureActive()
        // OpenAI 側の会話を新しくしたこと（初回・長くなったとき）は内部の都合なので、会話には出さない
        quietNewConversation = false

        val (text, allActions) = DeviceActions.extract(reply.text)
        // 通勤の行き先の変更（会話で「○○駅へ」と言われたとき）はアプリの中だけの操作なので、端末操作の許可に関係なく行う
        allActions.filter { it.optString("type") == "commute_goal" }.forEach { a ->
            val app = context.applicationContext as io.github.sylphs74.pocketsecretary.PocketSecretaryApp
            val trip = app.container.commute.trip
            val goal = a.optString("goal").trim()
            val from = trip?.from.orEmpty()
            if (goal.isNotBlank() && from.isNotBlank()) app.container.scope.launch { app.container.commutePlanner.changeGoal(from, goal) }
        }
        val actions = allActions.filter { it.optString("type") !in setOf("tool", "commute_goal", "current_location") }
        post(ChatMessage("assistant", text.ifBlank { "（操作します）" }, reply.sources))
        MascotBus.bubble.tryEmit(text)

        if (s.allowActions) {
            for (a in actions) {
                val type = a.optString("type")
                val needed = when {
                    type == "browser" -> CharacterModule.BROWSER
                    type.startsWith("schedule_") -> CharacterModule.SCHEDULE_CHAT
                    else -> CharacterModule.DEVICE_ACTIONS
                }
                if (needed !in ses.modules) {
                    post(ChatMessage("error", "「${needed.label}」が無効のため実行しませんでした"))
                    continue
                }
                val r = withContext(Dispatchers.Main) { DeviceActions.execute(context, a) }
                post(ChatMessage(if (r.ok) "action" else "error", r.message))
            }
        }
        if (s.replyMode == ReplyMode.TEXT_AND_VOICE && text.isNotBlank()) {
            runCatching { speech.speak(text, s) }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                post(ChatMessage("error", "読み上げに失敗しました: ${e.message}"))
            }
        }
    }

    /** アプリ内ブラウザでの作業の結果を会話に残し、吹き出しで知らせる。 */
    fun postBrowserResult(task: String, result: String) {
        post(ChatMessage("assistant", "ブラウザでの作業「${task.take(40)}」: $result"))
        MascotBus.react.tryEmit(Trigger.NOTIFIED)
        MascotBus.bubble.tryEmit(result)
    }

    /** 連携・Web の調べものを 1 回行った途中経過。results は会話に記録を出す連携の結果、toolText は AI に渡した内容。 */
    class ToolStep(val text: String, val results: List<ToolResult>, val toolText: String)

    /**
     * 連携（外部サービス）を使いながら答えを作る。AI が <<ACTION {"type":"tool"...}>> を書いたら実行して結果を渡し、
     * 連携を使わない返答になるまで繰り返す（最大 6 回）。
     */
    suspend fun chatWithTools(
        adapter: ConversationAdapter,
        system: String,
        turns: List<Turn>,
        modules: Set<CharacterModule>,
        stateless: Boolean,
        onDelta: ((String) -> Unit)? = null,
        onStep: suspend (ToolStep) -> Unit = {},
    ): ChatReply {
        val conv = turns.toMutableList()
        var round = 0
        var retriedEmpty = false
        val webSources = ArrayList<Source>()
        while (true) {
            val reply = when {
                stateless -> adapter.complete(system, conv)
                onDelta != null -> adapter.sendStreaming(system, conv, onDelta)
                else -> adapter.send(system, conv)
            }
            val (text, actions) = DeviceActions.extract(reply.text)
            val tools = if (CharacterModule.CONNECTORS in modules) actions.filter { it.optString("type") == "tool" } else emptyList()
            // 現在地が必要なとき（AI が頼んだときだけ、端末の位置を調べて渡す）
            val locs = actions.filter { it.optString("type") == "current_location" }
            val webs = emptyList<org.json.JSONObject>()
            // 返答が空だったら、一度だけ「結果を文章で報告する」ように頼み直す（該当なしでも、無かったと伝えてもらう）
            if (text.isBlank() && tools.isEmpty() && webs.isEmpty() && locs.isEmpty() && !retriedEmpty) {
                retriedEmpty = true
                conv += Turn(
                    "user",
                    "（返答が空でした）依頼の結果を、ユーザーへの報告として必ず文章で書いてください。" +
                        "調べた結果、該当するもの（新着メール・予定など）が無かった場合は「無かった」と報告してください。" +
                        "必要な連携が使えない場合は、その理由を一言で伝えてください。",
                )
                continue
            }
            if ((tools.isEmpty() && webs.isEmpty() && locs.isEmpty()) || round >= MAX_TOOL_ROUNDS) {
                if (text.isBlank() && !stateless) throw java.io.IOException("AI の返答が空でした（頼み直しても空でした）")
                // Web で調べたときは、読んだページを出典として返答に付ける
                return if (webSources.isEmpty()) reply else reply.copy(sources = (reply.sources + webSources).distinctBy { it.url }.take(8))
            }
            round++
            val results = tools.take(8).map { connectors.run(it) }
            // Web の調べものはブラウザを表示せずに行い、結果は AI にだけ渡す（会話には要約だけが出る）
            if (webs.isNotEmpty()) MascotBus.bubble.tryEmit("調べています…")
            val webTexts = emptyList<String>()
            val locText = if (locs.isEmpty()) emptyList() else listOf(currentLocationText())
            val toolText = (results.map { it.text } + webTexts + locText).joinToString("\n\n")
            onStep(ToolStep(text, results, toolText))
            conv += Turn("assistant", text.ifBlank { "（確認します）" })
            conv += Turn(
                "user",
                "【連携・Web の調べものの結果（ユーザーには見えていない）】\n" + toolText.take(16_000) +
                    "\n\nこの結果をもとに、ユーザーへの返答を続けてください。Web の結果は要点を自分の言葉で短くまとめ、" +
                    "出典やサイト名は本文に書かない（出典は返答の最後にまとめて表示される）。足りなければ続けて調べてください。",
            )
        }
    }

    /**
     * 届いた通知をポケットセクレタリーの口調で要約して報告する（吹き出しと会話履歴のみ。読み上げはしない）。
     */
    suspend fun report(pkg: String, appLabel: String, items: List<Pair<String, String>>, summarize: Boolean = true, quiet: Boolean = false) {
        val ses = backgroundSession()
        val mascot = ses.mascot
        val raw = items.joinToString("\n") { (t, x) -> "- " + listOf(t, x).filter { it.isNotBlank() }.joinToString("：").take(600) }
        val canSummarize = summarize && !quiet && CharacterModule.NOTIFY_SUMMARY in ses.modules
        val summarized: String? = if (!canSummarize) null else try {
            val instruction = buildString {
                append(systemPrompt(mascot, emptySet(), allowActions = false, withContext = false))
                appendLine()
                appendLine("今回は会話ではなく、スマホに届いた通知をユーザーに報告する役目です。")
                appendLine("- 「${appLabel}で〜」「〇〇さんから〜」のように、どのアプリで誰から何が届いたかの要点を 1〜2 文で伝える。")
                appendLine("- 通知の本文をそのまま長く書き写さない。返事が必要そうなら最後に一言添える。")
                appendLine("- 操作の指示（<<ACTION>>）は書かない。")
            }
            kotlinx.coroutines.withContext(UsageTag("通知の要約")) {
                ses.adapter.complete(instruction, listOf(Turn("user", "【${appLabel} の通知】\n$raw")), maxTokens = 400)
            }.text
                .let { DeviceActions.extract(it).first }
                .ifBlank { null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val text = summarized ?: fallbackReport(appLabel, items)
        post(ChatMessage("report", text, label = appLabel, pkg = pkg))
        // サイレントのアプリは記録だけ（吹き出し・反応なし）
        if (quiet) return
        MascotBus.react.tryEmit(Trigger.NOTIFIED)
        MascotBus.bubble.tryEmit(text)
    }

    private fun fallbackReport(appLabel: String, items: List<Pair<String, String>>): String {
        val first = items.last()
        val body = listOf(first.first, first.second).filter { it.isNotBlank() }.joinToString("。").take(80)
        return "${appLabel}から通知が届きました。$body"
    }

    /** 定期実行の結果を会話履歴・吹き出しに出す。 */
    fun postScheduleResult(title: String, text: String, sources: List<Source> = emptyList()) {
        post(ChatMessage("schedule", text, sources, label = title))
        MascotBus.react.tryEmit(Trigger.NOTIFIED)
        MascotBus.bubble.tryEmit(text)
    }

    /** 定期実行で AI に質問するときの指示。 */
    fun schedulePrompt(m: Mascot?, modules: Set<CharacterModule>, nativeSearch: Boolean = false): String = buildString {
        append(systemPrompt(m, modules, allowActions = false, withContext = false, nativeSearch = nativeSearch))
        appendLine()
        appendLine("今回は会話ではなく、ユーザーが登録した定期実行の依頼です。依頼に答え、結果をユーザーに報告してください。")
        appendLine("- 最新の情報が必要なら、学習時点ではなく現在日時を基準に考える。分からないことは推測で断言しない。")
        appendLine("- 要点を 2〜6 文程度にまとめる。スマホの操作の指示は書かない（外部サービスの連携 tool は使ってよい）。")
        appendLine("- 返答を空にしない。調べた結果、該当するもの（新着メール・予定・ニュースなど）が無かったときも「新着はありませんでした」のように必ず報告する。")
        appendLine("- 依頼に必要な連携が使えない（未設定・ログインが必要）ときは、確認できなかったことと、その理由・設定する場所を一言で報告する。")
        appendLine("- 依頼を果たせなかった（連携が使えない・調べられなかった）ときは、返答の先頭に ${io.github.sylphs74.pocketsecretary.schedule.ScheduleRunner.INCOMPLETE} と付ける（次回の基準を前回の成功のままにするため）。")
        appendLine("- 依頼の前に前回の実行・前回の成功の日時が書いてある。新着・変化の確認では、前回の成功より後のものだけを対象にする（メールなら受信日時で絞る）。前回の成功が無いときは直近 24 時間程度を対象にし、その旨を一言添える。")
        appendLine("- 前回の結果と同じものは繰り返さない（変化が無ければ「前回から変化はありません」と報告する）。")
        if (CharacterModule.CONNECTORS in modules) connectors.unavailablePrompt().takeIf { it.isNotBlank() }?.let { appendLine(it) }
        val tools = if (CharacterModule.CONNECTORS in modules) connectors.prompt() else ""
        if (tools.isNotBlank()) {
            appendLine()
            append(tools)
        }
    }

    /**
     * 自宅・勤務地（地域名と最寄り駅だけ）。場所を言わずに地域の情報（天気など）を聞かれたら、両方について答えてから、ほかの地域か確かめる。
     */
    private fun placesPrompt(ask: Boolean): String {
        val c = (context.applicationContext as io.github.sylphs74.pocketsecretary.PocketSecretaryApp).container.commute.config.value
        val home = c.homePlace?.area?.takeIf { it.isNotBlank() }
        val work = c.workPlace?.area?.takeIf { it.isNotBlank() }
        if (home == null && work == null) return ""
        return buildString {
            append("ユーザーの生活圏: ")
            append(listOfNotNull(
                home?.let { "自宅は$it" + (c.home?.name?.let { s -> "（最寄り駅 ${s}駅）" } ?: "") },
                work?.let { "勤務地は$it" + (c.work?.name?.let { s -> "（最寄り駅 ${s}駅）" } ?: "") },
            ).joinToString("、"))
            appendLine()
            append("天気・雨雲・気温・地域のニュースなど、場所によって答えが変わることを、場所を言わずに聞かれたら、")
            append(if (home != null && work != null) "自宅と勤務地の両方について" else "登録されている地域について")
            appendLine(if (ask) "答えたうえで、最後に「ほかの地域ですか？」のように確かめる。場所を言われたときはその場所について答える。" else "答える。")
            if (ask) appendLine("「近くの」「ここから」「いまいる所」のように現在地を指すときは、自宅・勤務地ではなく current_location で現在地を調べてから答える。")
        }
    }

    /**
     * 端末の現在地（AI が current_location を頼んだときだけ調べる）。設定に応じて、地域名と約 100m 単位に丸めた緯度経度、
     * または番地までの住所と正確な緯度経度を返す。
     * 位置情報の許可が無い・取れないときは、その理由を返す（AI がユーザーに伝える）。
     */
    private suspend fun currentLocationText(): String = runCatching {
        MascotBus.bubble.tryEmit("現在地を確かめています…")
        // 細かさは設定で選ぶ（初期値は町名まで・約 100m）
        if (settings.current().exactLocation) {
            val (addr, s) = kotlinx.coroutines.withTimeout(20_000) { io.github.sylphs74.pocketsecretary.commute.Places.currentExact(context) }
            "現在地: ${addr.ifBlank { "（住所は不明）" }}（緯度 ${"%.5f".format(s.lat)}、経度 ${"%.5f".format(s.lon)}）"
        } else {
            val p = kotlinx.coroutines.withTimeout(20_000) { io.github.sylphs74.pocketsecretary.commute.Places.current(context) }
            "現在地: ${p.area.ifBlank { "（地域名は不明）" }}（緯度 ${"%.3f".format(p.lat)}、経度 ${"%.3f".format(p.lon)}。番地までは分からない精度）"
        }
    }.getOrElse { e ->
        if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
        "現在地を調べられませんでした（${e.message ?: "位置情報を取得できません"}）。位置情報の許可は「権限」の画面で行えます。"
    }

    /** いまの日時と端末の状態（毎回変わるので、会話では指示ではなく発言の先頭に付ける）。 */
    private fun situation(): String {
        val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy年M月d日(E) H:mm", Locale.JAPANESE))
        val d = MascotBus.snapshot.value
        val state = buildList {
            if (d.battery >= 0) add("バッテリー ${d.battery}%" + if (d.charging) "（充電中）" else "")
            if (d.foregroundLabel.isNotBlank() && !d.onHome) add("直前に使っていたアプリ: ${d.foregroundLabel}")
            add("ポケットセクレタリーの様子: ${MascotBus.mood.value.status.ifBlank { "待機中" }}")
        }.joinToString(" / ")
        return "（いまの状況：$now ／ $state）"
    }

    /**
     * volatileInPrompt = false のとき、日時・端末の状態は指示に入れない（発言の先頭に付ける）。
     * 指示を毎回同じにすると、OpenAI などがそれまでの会話をキャッシュでき、入力の料金が大きく下がるため。
     */
    private fun systemPrompt(m: Mascot?, modules: Set<CharacterModule>, allowActions: Boolean, withContext: Boolean = true, nativeSearch: Boolean = false, volatileInPrompt: Boolean = true): String {
        val name = m?.name ?: "Secretary"
        val persona = m?.persona?.ifBlank { null } ?: Mascot.DEFAULT_PERSONA
        val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy年M月d日(E) H:mm", Locale.JAPANESE))
        val d = MascotBus.snapshot.value
        val state = buildList {
            if (d.battery >= 0) add("バッテリー ${d.battery}%" + if (d.charging) "（充電中）" else "")
            if (d.foregroundLabel.isNotBlank() && !d.onHome) add("直前に使っていたアプリ: ${d.foregroundLabel}")
            add("ポケットセクレタリーの様子: ${MascotBus.mood.value.status.ifBlank { "待機中" }}")
        }.joinToString(" / ")
        return buildString {
            appendLine("あなたは「$name」という、ユーザーの Android スマホに住んでいるポケットセクレタリー（秘書）です。")
            appendLine("ユーザーの秘書として、予定・メール・連絡先・タスク・調べものなどを手際よく手伝います。")
            appendLine("性格・話し方: $persona")
            if (volatileInPrompt) {
                appendLine("現在日時: $now（学習時点ではなく、この日時を基準に考えてください）")
                appendLine("端末の状態: $state")
            } else {
                appendLine("ユーザーの発言の先頭の「（いまの状況：…）」は、アプリが付けた現在日時と端末の状態（ユーザーが書いたものではない）。日時は学習時点ではなくこれを基準に考える。返答でこの書き方をまねしない。")
            }
            placesPrompt(ask = withContext).takeIf { it.isNotBlank() }?.let { appendLine(it) }
            appendLine()
            appendLine("返答のルール:")
            appendLine("- 日本語の話し言葉で、短く（基本 1〜4 文）。読み上げられる前提なので、Markdown の記号・表・箇条書き・絵文字・URL は本文に書かない。")
            appendLine("- 分からないことは推測で断言せず、そう伝える。")
            if (withContext) {
                appendLine("- この会話のこれまでのやりとりは、履歴として渡されている。前に話した内容を聞かれたら、履歴を見て具体的に答える（履歴にあるのに「覚えていない」とは言わない。履歴に無いことは推測しない）。")
            }
            if (withContext && CharacterModule.AI_RESULTS in modules) {
                val results = aiResults.forPrompt()
                if (results.isNotBlank()) {
                    appendLine()
                    appendLine("連携している AI アプリ（ChatGPT など）から通知で届いた結果（新しい順）。ユーザーに聞かれたらこれを参照して答える:")
                    appendLine(results)
                }
            }
            if (withContext && CharacterModule.CONNECTORS in modules) {
                val tools = connectors.prompt()
                if (tools.isNotBlank()) {
                    appendLine()
                    append(tools)
                }
            }
            if (CharacterModule.WEB_RESEARCH in modules && nativeSearch) {
                appendLine()
                appendLine("最新の情報（ニュース・価格・営業時間・天気・ある会社や人物の現在の状況など）が必要なときは、Web 検索で調べてから答える。")
                appendLine("- 調べた内容は要点を短く自分の言葉でまとめる。出典のリンクやサイト名は本文の途中に書かない（出典は返答の最後にまとめて表示される）。分からなければ推測せずそう伝える。")
                appendLine("- 調べものではブラウザを開く操作（web_search・open_url・browser）は使わない。ユーザーが「開いて」「表示して」と頼んだときだけ使う。")
            }
            // 通勤の案内中は、会話で行き先を変えられるようにする
            if (withContext) {
                val app = context.applicationContext as io.github.sylphs74.pocketsecretary.PocketSecretaryApp
                app.container.commute.trip?.takeIf { it.from.isNotBlank() }?.let { t ->
                    val cfg = app.container.commute.config.value
                    appendLine()
                    appendLine("いま通勤の案内中: ${t.from}駅 → ${t.goal}駅（自宅の最寄り駅: ${cfg.home?.name ?: "未登録"}、職場の最寄り駅: ${cfg.work?.name ?: "未登録"}）。")
                    appendLine("ユーザーが行き先を変えたいと言ったら（「職場へ」「自宅へ」「○○駅へ」など）、返答の最後に <<ACTION {\"type\":\"commute_goal\",\"goal\":\"駅名\"}>> と書く（駅名は「駅」を付けない）。調べ直した結果は別に届く。")
                }
            }
            val device = allowActions && (CharacterModule.DEVICE_ACTIONS in modules || CharacterModule.BROWSER in modules)
            if (device) {
                appendLine()
                appendLine(DeviceActions.PROMPT)
            }
            if (allowActions && CharacterModule.SCHEDULE_CHAT in modules) {
                appendLine()
                append(ScheduleActions.prompt(schedules.list.value, composition.connectors.list.value))
            }
            if (!device) {
                appendLine("- スマホの操作はできません。頼まれたら、やり方を短く案内してください。")
            }
        }
    }

    private fun post(m: ChatMessage) {
        _messages.update { (it + m).takeLast(MAX) }
        val snapshot = _messages.value
        val id = currentId ?: return
        scope.launch(saveDispatcher) { save(id, snapshot) }
    }

    /** 保存は 1 つずつ順番に行う（同時に書き込んでファイルが壊れないように）。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)

    private fun save(id: String, list: List<ChatMessage>) = runCatching {
        val arr = JSONArray()
        for (m in list) {
            val src = JSONArray()
            m.sources.forEach { src.put(JSONObject().put("title", it.title).put("url", it.url)) }
            arr.put(JSONObject().put("kind", m.kind).put("text", m.text).put("time", m.time).put("sources", src).put("label", m.label).put("pkg", m.pkg))
        }
        val f = fileOf(id)
        val tmp = File(f.path + ".tmp")
        val enc = SecretBox.encrypt(arr.toString())
        // 書いた内容が読み戻せることを確かめてから差し替え、前の版を 1 つ残す
        if (enc.isEmpty() || SecretBox.decrypt(enc).isEmpty()) return@runCatching
        tmp.writeText(enc)
        if (f.isFile) f.copyTo(File(f.path + ".bak"), overwrite = true)
        tmp.renameTo(f)
    }

    /** キャラクターの会話の記録を読む。以前の暗号化していない記録があれば、最初に開いたキャラクターへ移す。 */
    private fun load(id: String): List<ChatMessage> {
        val f = fileOf(id)
        val bak = File(f.path + ".bak")
        val text = when {
            // 読めなければ 1 つ前の版を使う
            f.isFile -> SecretBox.decrypt(f.readText()).ifBlank { if (bak.isFile) SecretBox.decrypt(bak.readText()) else "" }
            legacyFile.isFile -> runCatching { legacyFile.readText() }.getOrDefault("").also {
                runCatching { File(f.path + ".tmp").apply { writeText(SecretBox.encrypt(it)) }.renameTo(f) }
                legacyFile.delete()
            }
            else -> ""
        }
        if (text.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val src = o.optJSONArray("sources")
                ChatMessage(
                    kind = o.optString("kind"),
                    text = o.optString("text"),
                    sources = (0 until (src?.length() ?: 0)).mapNotNull { j ->
                        src?.optJSONObject(j)?.let { Source(it.optString("title"), it.optString("url")) }
                    },
                    time = o.optLong("time"),
                    label = o.optString("label"),
                    pkg = o.optString("pkg"),
                )
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        /** 会話を全員で共有するときの会話の名前。 */
        const val SHARED = "shared"
        private const val MAX = 200
        private const val MAX_TOOL_ROUNDS = 6
    }
}
