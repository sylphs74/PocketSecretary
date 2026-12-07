package io.github.sylphs74.pocketsecretary.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 端末内 LLM（LiteRT-LM）。モデル（.litertlm）はアプリ専用フォルダーの models に置く。
 * - 通信はしない（モデルの読み込みも推論も端末の中だけ）
 * - モデルの読み込みには数秒〜十数秒かかるので、一度読んだエンジンは使い回す（別のモデルに替えたら閉じて読み直す）
 */
object LocalModels {
    const val EXT = "litertlm"

    fun dir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }

    /** 置いてあるモデルのファイル名（大きい順ではなく名前順）。 */
    fun list(context: Context): List<String> =
        dir(context).listFiles { f -> f.isFile && f.extension.equals(EXT, true) }.orEmpty().map { it.name }.sorted()

    fun file(context: Context, name: String): File? =
        name.takeIf { it.isNotBlank() && !it.contains('/') }?.let { File(dir(context), it) }?.takeIf { it.isFile }

    /** 端末のファイル（ダウンロードしたモデル）を models にコピーする。progress は 0〜1。 */
    suspend fun import(context: Context, uri: Uri, progress: (Float) -> Unit): String = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = "model.$EXT"
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        name = name.replace('/', '_')
        if (!name.endsWith(".$EXT", true)) throw IOException("LiteRT-LM のモデル（.$EXT）を選んでください")
        val free = dir(context).usableSpace
        if (size > 0 && size > free - 200L * 1024 * 1024) throw IOException("空き容量が足りません")
        val dest = File(dir(context), name)
        val tmp = File(dir(context), "$name.part")
        try {
            cr.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (size > 0) progress((done.toFloat() / size).coerceIn(0f, 1f))
                    }
                }
            } ?: throw IOException("ファイルを開けませんでした")
            if (!tmp.renameTo(dest)) throw IOException("保存できませんでした")
        } finally {
            tmp.delete()
        }
        name
    }

    fun delete(context: Context, name: String): Boolean {
        LocalEngine.closeIf(name)
        return file(context, name)?.delete() == true
    }
}

/** 読み込んだエンジン（1 つだけ持つ）。 */
internal object LocalEngine {
    private val lock = Mutex()
    private var engine: Engine? = null
    private var loaded: String = ""

    /** 同時に 1 つの会話だけ動かす（端末の資源を使い切らないように）。 */
    suspend fun <T> use(context: Context, model: File, block: (Engine) -> T): T = lock.withLock {
        withContext(Dispatchers.Default) {
            val e = engine?.takeIf { loaded == model.absolutePath } ?: run {
                runCatching { engine?.close() }
                engine = null
                load(context, model).also { engine = it; loaded = model.absolutePath }
            }
            block(e)
        }
    }

    /** GPU で読めればそちら（速い）、だめなら CPU。 */
    private fun load(context: Context, model: File): Engine {
        val cache = context.cacheDir.absolutePath
        val gpu = runCatching { Engine(EngineConfig(modelPath = model.absolutePath, backend = Backend.GPU(), cacheDir = cache)).apply { initialize() } }
        gpu.getOrNull()?.let { return it }
        return runCatching { Engine(EngineConfig(modelPath = model.absolutePath, backend = Backend.CPU(), cacheDir = cache)).apply { initialize() } }
            .getOrElse { throw IOException("モデルを読み込めませんでした（${model.name}）: ${it.message}") }
    }

    fun closeIf(name: String) {
        if (loaded.endsWith("/$name")) {
            runCatching { engine?.close() }
            engine = null
            loaded = ""
        }
    }
}

/** 端末内 LLM と話す。会話の履歴は毎回渡す（アプリが端末内に持っている）。 */
class LiteRtClient(private val context: Context, private val model: String, override val name: String) : ChatClient {
    override suspend fun chat(system: String, turns: List<Turn>, maxTokens: Int): ChatReply {
        if (model.isBlank()) throw IOException("$name のモデルが未選択です（AI 接続コネクター → 端末内 LLM でモデルを取り込んで選ぶ）")
        val file = LocalModels.file(context, model) ?: throw IOException("モデル「$model」が見つかりません（取り込み直してください）")
        val last = turns.lastOrNull { it.role == "user" } ?: throw IOException("送る内容がありません")
        val history = turns.dropLast(1).filter { it.text.isNotBlank() }.map { t ->
            if (t.role == "assistant") Message.model(t.text) else Message.user(t.text)
        }
        val text = LocalEngine.use(context, file) { engine ->
            engine.createConversation(
                ConversationConfig(
                    systemInstruction = system.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                    initialMessages = history,
                    maxOutputToken = maxTokens.takeIf { it > 0 },
                ),
            ).use { conv -> conv.sendMessage(Contents.of(last.text)).toString() }
        }
        return ChatReply(text.trim())
    }

    override suspend fun listModels(): List<String> = LocalModels.list(context)
}
