package io.github.sylphs74.pocketsecretary.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.data.VoiceEngine
import io.github.sylphs74.pocketsecretary.llm.requireKey
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.net.Http
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/** 応答の読み上げ（Android 標準 TTS / OpenAI TTS）。アプリ全体で 1 つ。 */
class SpeechOutput(private val context: Context) {
    private var tts: TextToSpeech? = null
    private var ttsReady: CompletableDeferred<Boolean>? = null
    private var player: MediaPlayer? = null
    private var finishCurrent: (() -> Unit)? = null
    @Volatile private var generation = 0

    /** 読み上げ用に Markdown 記号や URL を取り除く。 */
    fun clean(text: String): String = text
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("[*#`>|_~]+"), "")
        .replace(Regex("\\[(.*?)]\\(.*?\\)"), "$1")
        .replace(Regex("\\n{2,}"), "\n")
        .trim()

    suspend fun speak(text: String, s: AppSettings) {
        stop()
        val t = clean(text)
        if (t.isBlank()) return
        val my = ++generation
        MascotBus.speaking.value = true
        try {
            when (s.ttsEngine) {
                VoiceEngine.ANDROID -> speakAndroid(t, s)
                VoiceEngine.OPENAI -> speakOpenAi(t, s)
            }
        } finally {
            if (generation == my) MascotBus.speaking.value = false
        }
    }

    fun stop() {
        tts?.stop()
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        finishCurrent?.invoke()
        finishCurrent = null
        MascotBus.speaking.value = false
    }

    private suspend fun ensureTts(): TextToSpeech? {
        tts?.let { if (ttsReady?.await() == true) return it }
        val ready = CompletableDeferred<Boolean>()
        ttsReady = ready
        val engine = withContext(Dispatchers.Main) {
            TextToSpeech(context.applicationContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        }
        tts = engine
        return if (ready.await()) engine else null
    }

    private suspend fun speakAndroid(text: String, s: AppSettings) {
        val engine = ensureTts() ?: throw IllegalStateException("音声読み上げエンジンを使えません（端末の設定 → テキスト読み上げ を確認してください）")
        engine.setLanguage(Locale.JAPANESE)
        engine.setSpeechRate(s.androidTtsRate)
        engine.setPitch(s.androidTtsPitch)
        val id = UUID.randomUUID().toString()
        suspendCancellableCoroutine { cont ->
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
            })
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
            cont.invokeOnCancellation { engine.stop() }
        }
    }

    private suspend fun speakOpenAi(text: String, s: AppSettings) {
        val key = s.keyFor(Provider.OPENAI)
        requireKey(key, "OpenAI")
        val body = JSONObject()
            .put("model", s.ttsModel.ifBlank { "gpt-4o-mini-tts" })
            .put("voice", s.ttsVoice.ifBlank { "coral" })
            .put("input", text.take(4000))
            .put("response_format", "mp3")
        if (s.ttsInstructions.isNotBlank()) body.put("instructions", s.ttsInstructions)
        val bytes = Http.postJsonForBytes("https://api.openai.com/v1/audio/speech", body, mapOf("Authorization" to "Bearer $key"))
        // 読み上げはトークン数が返ってこないので回数だけ数える
        io.github.sylphs74.pocketsecretary.llm.UsageMeter.record(s.ttsModel.ifBlank { "gpt-4o-mini-tts" }, null, "音声", countCall = true)
        val f = File(context.cacheDir, "tts.mp3")
        withContext(Dispatchers.IO) { f.writeBytes(bytes) }
        withContext(Dispatchers.Main) {
            var local: MediaPlayer? = null
            suspendCancellableCoroutine { cont ->
                val mp = MediaPlayer()
                local = mp
                player = mp
                mp.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                finishCurrent = { if (cont.isActive) cont.resume(Unit) }
                mp.setDataSource(f.path)
                mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                mp.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); true }
                mp.prepare()
                mp.start()
                cont.invokeOnCancellation { runCatching { mp.stop() } }
            }
            if (player === local) {
                player = null
                finishCurrent = null
            }
            runCatching { local?.release() }
        }
    }
}
