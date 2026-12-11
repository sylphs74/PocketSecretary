package io.github.sylphs74.pocketsecretary.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.data.ReplyMode
import io.github.sylphs74.pocketsecretary.data.VoiceEngine
import io.github.sylphs74.pocketsecretary.llm.ChatMessage
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.voice.AndroidRecognizer
import io.github.sylphs74.pocketsecretary.voice.ListenState
import io.github.sylphs74.pocketsecretary.voice.OpenAiVoiceInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    val c = (app as PocketSecretaryApp).container

    val messages: StateFlow<List<ChatMessage>> = c.assistant.messages
    val thinking: StateFlow<Boolean> = MascotBus.thinking
    val streaming: StateFlow<String?> = c.assistant.streaming
    val speaking: StateFlow<Boolean> = MascotBus.speaking
    val listen = MutableStateFlow<ListenState>(ListenState.Idle)
    val notice = MutableStateFlow<String?>(null)

    private val android = AndroidRecognizer(
        app,
        onState = { listen.value = it },
        onResult = { send(it) },
        onError = { notice.value = it },
    )
    private val openAi = OpenAiVoiceInput(app)
    private var openAiJob: Job? = null

    fun send(text: String) {
        if (text.isBlank()) return
        c.assistant.send(text)
    }

    fun startListening() {
        if (listen.value != ListenState.Idle) return
        c.assistant.stopSpeaking()
        viewModelScope.launch {
            val s = c.settings.current()
            when (s.sttEngine) {
                VoiceEngine.ANDROID -> android.start()
                VoiceEngine.OPENAI -> {
                    openAiJob = viewModelScope.launch {
                        runCatching { openAi.listen(s) { listen.value = it } }
                            .onSuccess { text -> if (text.isNullOrBlank()) notice.value = "聞き取れませんでした" else send(text) }
                            .onFailure { if (it !is CancellationException) notice.value = "音声入力に失敗: ${it.message}" }
                        listen.value = ListenState.Idle
                    }
                }
            }
        }
    }

    /** 話し終わりを待たずに確定する。 */
    fun finishListening() {
        android.stop()
        openAi.requestStop()
    }

    fun cancelListening() {
        android.cancel()
        openAi.cancel()
        listen.value = ListenState.Idle
    }

    /** 中止する。まだ答えていない発言は取り下げ、その文を返す（入力欄に戻す）。 */
    fun cancelThinking(): String? = c.assistant.cancelAndTakeBack()
    fun retry() = c.assistant.retry()

    /** 通勤ルートを調べ直す（調べられなかったとき）。 */
    fun retryCommute(from: String, goal: String) {
        c.scope.launch { c.commutePlanner.plan(from, goal, ask = false) }
    }
    fun stopSpeaking() = c.assistant.stopSpeaking()
    fun clear() = c.assistant.clear()

    /** このアプリの通知を今後報告しない。 */
    fun excludeApp(pkg: String, label: String) {
        if (pkg.isBlank()) return
        viewModelScope.launch {
            c.settings.update { it.copy(notifyExcluded = it.notifyExcluded + pkg) }
            notice.value = "${label} の通知は報告しないようにしました"
        }
    }

    fun toggleVoiceReply() {
        viewModelScope.launch {
            c.settings.update {
                it.copy(replyMode = if (it.replyMode == ReplyMode.TEXT_AND_VOICE) ReplyMode.TEXT_ONLY else ReplyMode.TEXT_AND_VOICE)
            }
        }
    }

    override fun onCleared() {
        android.destroy()
        openAi.cancel()
        openAiJob?.cancel()
        super.onCleared()
    }
}
