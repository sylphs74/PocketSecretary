package io.github.sylphs74.pocketsecretary.notify

import io.github.sylphs74.pocketsecretary.data.SettingsRepository
import io.github.sylphs74.pocketsecretary.llm.Assistant
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 届いた通知をまとめてポケットセクレタリーに報告させる。
 * - 同じ内容の通知（更新の繰り返し）は 30 分間は報告しない。同じアプリから続けて届いた通知は 3 秒待ってまとめる。
 * - アプリごとの優先度：重要（時間帯の外でもすぐ報告）／通常／サイレント（記録だけ）。
 * - 報告時間帯の外に届いた通常の通知は保留し、時間帯に入ったらまとめて知らせる。
 * - 認証コードらしき数字は、記録・報告・AI に渡す前に伏せる。
 */
class NotificationReporter(
    private val settings: SettingsRepository,
    private val assistant: Assistant,
    private val aiResults: AiResultStore,
    private val scope: CoroutineScope,
) {
    private val seen = LinkedHashMap<String, Long>()
    private val pending = LinkedHashMap<String, MutableList<Pair<String, String>>>()
    private val timers = HashMap<String, Job>()
    /** AI で要約した時刻（通信と電池の使いすぎを防ぐため、10 分に 6 回まで） */
    private val summaries = ArrayDeque<Long>()

    /** 最近通知を出したアプリ（パッケージ名 → 表示名）。除外リストの画面で上に出す。 */
    private val _recent = MutableStateFlow<Map<String, String>>(emptyMap())
    val recent: StateFlow<Map<String, String>> = _recent

    fun onNotification(pkg: String, label: String, key: String, title: String, text: String) {
        // 連携 AI アプリの通知は、報告の設定に関係なく「連携 AI の結果」として残す
        AiResultStore.AI_APPS[pkg]?.let { app -> aiResults.add(AiResult(app, title, text, System.currentTimeMillis())) }
        scope.launch {
            _recent.update { (mapOf(pkg to label) + it).entries.take(40).associate { e -> e.key to e.value } }
            val s = settings.current()
            if (!s.notifyReport || pkg in s.notifyExcluded) return@launch
            // そのアプリを見ている最中なら報告しない
            val snap = MascotBus.snapshot.value
            if (snap.screenOn && snap.foregroundPackage == pkg) return@launch

            val now = System.currentTimeMillis()
            seen.entries.removeAll { now - it.value > DEDUPE_MS }
            val sig = "$pkg|$key|$title|$text"
            if (seen.containsKey(sig)) return@launch
            seen[sig] = now

            val important = pkg in s.notifyImportant
            val quiet = pkg in s.notifySilent
            val item = Sensitive.mask(title) to Sensitive.mask(text)
            val minute = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            if (!important && !quiet && !s.inReportWindow(minute)) {
                // 時間帯の外：保留して、時間帯に入ったら知らせる
                val list = deferred.getOrPut(pkg) { mutableListOf() }
                list += item
                while (list.size > 20) list.removeAt(0)
                deferredLabels[pkg] = label
                ensureFlusher()
                return@launch
            }
            if (quiet) {
                assistant.report(pkg, label, listOf(item), summarize = false, quiet = true)
                return@launch
            }
            pending.getOrPut(pkg) { mutableListOf() } += item
            timers[pkg]?.cancel()
            timers[pkg] = scope.launch {
                delay(3_000)
                val items = pending.remove(pkg).orEmpty()
                timers.remove(pkg)
                if (items.isNotEmpty()) {
                    val t = System.currentTimeMillis()
                    while (summaries.isNotEmpty() && t - summaries.first() > 10 * 60_000L) summaries.removeFirst()
                    val summarize = summaries.size < 6
                    if (summarize) summaries.addLast(t)
                    assistant.report(pkg, label, items.takeLast(5), summarize)
                }
            }
        }
    }

    // ---- 時間帯の外に届いた通知の保留 ----
    private val deferred = LinkedHashMap<String, MutableList<Pair<String, String>>>()
    private val deferredLabels = HashMap<String, String>()
    private var flusher: Job? = null

    private fun ensureFlusher() {
        if (flusher?.isActive == true) return
        flusher = scope.launch {
            while (deferred.isNotEmpty()) {
                delay(60_000)
                val s = settings.current()
                val minute = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
                if (!s.inReportWindow(minute)) continue
                // 時間帯に入ったら、アプリごとにまとめて報告（AI の要約は使いすぎないよう最初の 3 件まで）
                val all = deferred.toList()
                deferred.clear()
                all.forEachIndexed { i, (pkg, items) ->
                    val label = deferredLabels.remove(pkg) ?: pkg
                    assistant.report(pkg, label, items.takeLast(5), summarize = i < 3)
                    delay(1_500)
                }
            }
        }
    }

    companion object {
        private const val DEDUPE_MS = 30 * 60_000L
    }
}

/** 認証コード・ワンタイムパスワードらしき数字を伏せる。 */
object Sensitive {
    private val keywords = Regex(
        "認証|確認コード|確認番号|ワンタイム|パスコード|暗証|セキュリティコード|ログインコード|verification|one[- ]?time|passcode|\\botp\\b|\\bpin\\b|\\bcode\\b",
        RegexOption.IGNORE_CASE,
    )
    private val digits = Regex("(?<![0-9])[0-9][0-9 -]{2,8}[0-9](?![0-9])")

    fun mask(text: String): String =
        if (keywords.containsMatchIn(text)) digits.replace(text) { m -> if (m.value.count { it.isDigit() } in 4..8) "••••" else m.value } else text
}
