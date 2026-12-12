package io.github.sylphs74.pocketsecretary.voice

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.llm.requireKey
import io.github.sylphs74.pocketsecretary.net.Http
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException

/** 音声入力の進み具合。 */
sealed interface ListenState {
    data object Idle : ListenState
    data class Listening(val partial: String = "", val level: Float = 0f) : ListenState
    data object Transcribing : ListenState
}

/** Android 標準の音声認識（メインスレッドで使う）。 */
class AndroidRecognizer(
    context: Context,
    private val onState: (ListenState) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val recognizer: SpeechRecognizer? =
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    private var partial = ""

    val available: Boolean get() = recognizer != null

    fun start() {
        val r = recognizer ?: return onError("この端末では音声認識を使えません（Google アプリなどの音声入力を有効にしてください）")
        partial = ""
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = onState(ListenState.Listening())
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = onState(ListenState.Listening(partial, ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)))
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                onState(ListenState.Idle)
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onError("聞き取れませんでした")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onError("マイクの権限がありません")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onError("音声認識の通信に失敗しました")
                    SpeechRecognizer.ERROR_CLIENT -> Unit // stop() による中断
                    else -> onError("音声認識エラー ($error)")
                }
            }

            override fun onResults(results: Bundle?) {
                onState(ListenState.Idle)
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) onResult(text) else onError("聞き取れませんでした")
            }

            override fun onPartialResults(partialResults: Bundle?) {
                partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                onState(ListenState.Listening(partial))
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ja-JP")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        r.startListening(intent)
        onState(ListenState.Listening())
    }

    fun stop() {
        recognizer?.stopListening()
    }

    fun cancel() {
        recognizer?.cancel()
        onState(ListenState.Idle)
    }

    fun destroy() {
        recognizer?.destroy()
    }
}

/**
 * マイクで録音し、話し終わり（無音）を検出したら止める。OpenAI の文字起こしに送る。
 */
class OpenAiVoiceInput(private val context: Context) {
    private var recorder: MediaRecorder? = null
    @Volatile private var stopRequested = false
    @Volatile private var cancelled = false

    fun requestStop() {
        stopRequested = true
    }

    /** 録音して文字起こしする。話さずに 8 秒経つか中断されたら null。 */
    suspend fun listen(s: AppSettings, onState: (ListenState) -> Unit): String? {
        val key = s.keyFor(Provider.OPENAI)
        requireKey(key, "OpenAI")
        val f = File(context.cacheDir, "voice.m4a")
        f.delete()
        stopRequested = false
        cancelled = false
        val rec = MediaRecorder(context).apply {
            setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(16000)
            setAudioEncodingBitRate(48000)
            setOutputFile(f.path)
            prepare()
            start()
        }
        recorder = rec
        var spoke = false
        var silentMs = 0L
        var elapsed = 0L
        try {
            onState(ListenState.Listening())
            while (!stopRequested) {
                delay(100)
                elapsed += 100
                val amp = rec.maxAmplitude
                val level = (amp / 12000f).coerceIn(0f, 1f)
                onState(ListenState.Listening(if (spoke) "（聞いています…）" else "", level))
                if (amp > 2200) { spoke = true; silentMs = 0 } else silentMs += 100
                if (spoke && silentMs >= 1400) break
                if (!spoke && elapsed >= 8000) break
                if (elapsed >= 60_000) break
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            recorder = null
        }
        if (cancelled || (!spoke && !stopRequested)) {
            onState(ListenState.Idle)
            return null
        }
        onState(ListenState.Transcribing)
        try {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", s.sttModel.ifBlank { "gpt-4o-mini-transcribe" })
                .addFormDataPart("language", "ja")
                .addFormDataPart("file", "voice.m4a", f.asRequestBody("audio/mp4".toMediaType()))
                .build()
            val res = Http.postMultipart("https://api.openai.com/v1/audio/transcriptions", body, mapOf("Authorization" to "Bearer $key"))
            io.github.sylphs74.pocketsecretary.llm.UsageMeter.record(s.sttModel.ifBlank { "gpt-4o-mini-transcribe" }, res, "音声", countCall = true)
            return res.optString("text").trim().ifBlank { throw IOException("聞き取れませんでした") }
        } finally {
            onState(ListenState.Idle)
        }
    }

    fun cancel() {
        cancelled = true
        stopRequested = true
    }
}
