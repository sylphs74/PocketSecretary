package io.github.sylphs74.pocketsecretary.mascot

import android.graphics.Bitmap
import io.github.sylphs74.pocketsecretary.data.SettingsRepository
import io.github.sylphs74.pocketsecretary.image.ImageGenerators
import io.github.sylphs74.pocketsecretary.image.Imaging
import io.github.sylphs74.pocketsecretary.image.MascotPrompts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * ポケットセクレタリー画像の生成状況（画面を離れても続くようアプリ全体で持つ）。
 * ユーザーに見せるのは全身画像（base）だけで、ポーズ画像は内部で自動生成する。
 */
data class GenState(
    val baseBusy: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
    /** 動作用画像の準備状況 */
    val posesBusy: Boolean = false,
    val posesDone: Int = 0,
    val posesTotal: Int = 0,
    val posesFailed: Int = 0,
    /** 服の範囲の準備状況（服の色をテーマに合わせるとき） */
    val outfitBusy: Boolean = false,
    val outfitDone: Int = 0,
    val outfitTotal: Int = 0,
    val outfitFailed: Int = 0,
)

class MascotGenerator(
    private val repo: MascotRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<Map<String, GenState>>(emptyMap())
    val state: StateFlow<Map<String, GenState>> = _state
    private val poseJobs = HashMap<String, Job>()

    // API のレート制限に配慮して同時 2 枚まで
    private val gate = Semaphore(2)

    private fun set(id: String, f: (GenState) -> GenState) =
        _state.update { it + (id to f(it[id] ?: GenState())) }

    fun clearMessage(id: String) = set(id) { it.copy(message = null, error = false) }

    private suspend fun loadBitmap(f: java.io.File): Bitmap? = withContext(Dispatchers.IO) { Imaging.decodeFile(f, 1536) }

    /** 全身画像を作る処理を走らせ、終わったら動作用画像を作り直す。 */
    private fun baseTask(id: String, label: String, block: suspend (Mascot) -> Bitmap) {
        if (_state.value[id]?.baseBusy == true) return
        set(id) { it.copy(baseBusy = true, message = "$label…", error = false) }
        scope.launch {
            val r = runCatching {
                val m = repo.get(id) ?: error("ポケットセクレタリーが見つかりません")
                val bmp = block(m)
                val done = withContext(Dispatchers.Default) { Imaging.finish(bmp, m.transparent) }
                repo.saveImage(id, { it.baseFile }, done)
            }
            set(id) { s ->
                r.fold(
                    onSuccess = { s.copy(baseBusy = false, message = "全身画像を作成しました", error = false) },
                    onFailure = { e -> s.copy(baseBusy = false, message = "全身画像の生成に失敗: ${e.message}", error = true) },
                )
            }
            if (r.isSuccess) regeneratePoses(id)
        }
    }

    /** 元画像から全身画像を AI で作る。 */
    fun generateBase(id: String) = baseTask(id, "全身画像を生成中") { m ->
        val src = loadBitmap(m.sourceFile) ?: error("元画像を読み込めません")
        repo.setBaseAnimation(m, use = false)
        val prompt = MascotPrompts.base(MascotPrompts.BaseOptions(m.fullBody, m.chibi, m.extra))
        gate.withPermit { ImageGenerators.create(settings.current()).edit(src, prompt) }
    }

    /** 生成せず、元画像（背景透過のみ）を全身画像にする。 */
    fun useSourceAsBase(id: String) = baseTask(id, "元画像を全身画像にしています") { m ->
        (loadBitmap(m.sourceFile) ?: error("元画像を読み込めません")).also {
            // 元画像が GIF・アニメーション WebP なら、待機中はその動きのまま表示する
            withContext(Dispatchers.IO) { repo.setBaseAnimation(m, use = true) }
        }
    }

    /** 自分で用意した画像を全身画像にする。 */
    fun useImageAsBase(id: String, bmp: Bitmap) = baseTask(id, "画像を全身画像にしています") { m ->
        withContext(Dispatchers.IO) { repo.setBaseAnimation(m, use = false) }
        bmp
    }

    /** 全身画像が変わったので、動作用画像を消して作り直す。 */
    fun regeneratePoses(id: String) {
        poseJobs.remove(id)?.cancel()
        scope.launch {
            repo.get(id)?.let { m -> Pose.entries.forEach { p -> if (m.hasPose(p)) repo.deleteImage(id) { it.poseFile(p) } } }
            ensurePoses(id)
        }
    }

    /** まだ無い動作用画像を裏で作る（すでに動いていれば何もしない）。 */
    fun ensurePoses(id: String) {
        if (poseJobs[id]?.isActive == true) return
        val m = repo.get(id) ?: return
        if (!m.baseFile.isFile) return
        val total = Pose.entries.size
        val missing = Pose.entries.filter { !m.hasPose(it) }
        if (missing.isEmpty()) {
            set(id) { it.copy(posesBusy = false, posesDone = total, posesTotal = total, posesFailed = 0) }
            ensureSkeletons(id)
            ensureOutfitMasks(id)
            return
        }
        set(id) { it.copy(posesBusy = true, posesDone = total - missing.size, posesTotal = total, posesFailed = 0) }
        poseJobs[id] = scope.launch {
            withContext(Dispatchers.Default) {
                missing.map { p ->
                    async {
                        val ok = runCatching { doPose(id, p) }.isSuccess
                        set(id) { if (ok) it.copy(posesDone = it.posesDone + 1) else it.copy(posesFailed = it.posesFailed + 1) }
                    }
                }.awaitAll()
            }
            set(id) { it.copy(posesBusy = false) }
            poseJobs.remove(id)
            ensureSkeletons(id)
            ensureOutfitMasks(id)
        }
    }

    private val rigJobs = HashMap<String, Job>()
    private val outfitJobs = HashMap<String, Job>()

    /**
     * 服の色をテーマに合わせるため、各画像の服の範囲を作る（画像ごとに 1 回、AI に服だけ緑一色で塗った絵を描かせる）。
     * 動作用の画像が作り終わってから呼ぶ。失敗した画像は、次に呼ばれたときにやり直す。
     */
    fun ensureOutfitMasks(id: String) {
        if (outfitJobs[id]?.isActive == true) return
        val m = repo.get(id) ?: return
        if (!m.outfitTheme) return
        val files = repo.imagesWithoutOutfitMask(m)
        if (files.isEmpty()) {
            set(id) { it.copy(outfitBusy = false, outfitFailed = 0) }
            return
        }
        set(id) { it.copy(outfitBusy = true, outfitDone = 0, outfitTotal = files.size, outfitFailed = 0) }
        outfitJobs[id] = scope.launch {
            withContext(Dispatchers.Default) {
                files.map { f ->
                    async {
                        val ok = runCatching { doOutfitMask(id, f) }.onFailure {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                        }.getOrDefault(false)
                        set(id) { if (ok) it.copy(outfitDone = it.outfitDone + 1) else it.copy(outfitFailed = it.outfitFailed + 1) }
                    }
                }.awaitAll()
            }
            set(id) { it.copy(outfitBusy = false) }
            outfitJobs.remove(id)
        }
    }

    private suspend fun doOutfitMask(id: String, image: java.io.File): Boolean {
        val m = repo.get(id) ?: return false
        val original = loadBitmap(image) ?: return false
        val (pad, rect) = withContext(Dispatchers.Default) { OutfitTint.padTo23(flattenOnWhite(original)) }
        val gen = ImageGenerators.create(settings.current())
        val painted = gate.withPermit { gen.edit(pad, MascotPrompts.OUTFIT_MASK) }
        val mask = withContext(Dispatchers.Default) {
            val back = OutfitTint.unpad(painted, rect, pad.width, pad.height, original.width, original.height)
            OutfitTint.buildMask(original, back)
        } ?: return false
        withContext(Dispatchers.IO) { repo.saveOutfitMask(m, image, mask) }
        return true
    }

    /**
     * 手足を動かすため、各画像の関節の位置を AI に画像を見せて調べる（画像ごとに 1 回だけ）。
     * つながらなかったときは、次に呼ばれたときにやり直す。
     */
    fun ensureSkeletons(id: String) {
        if (rigJobs[id]?.isActive == true) return
        val m = repo.get(id) ?: return
        rigJobs[id] = scope.launch {
            val files = withContext(Dispatchers.IO) { repo.imagesWithoutSkeleton(m) }
            for (f in files) {
                val bmp = loadBitmap(f) ?: continue
                val st = settings.current()
                val r = runCatching { gate.withPermit { withContext(Dispatchers.Default) { SkeletonDetector.detect(bmp, st) } } }
                if (r.isFailure) {
                    if (r.exceptionOrNull() is kotlinx.coroutines.CancellationException) throw r.exceptionOrNull()!!
                    break
                }
                withContext(Dispatchers.IO) { repo.saveSkeleton(f, r.getOrNull()) }
            }
            rigJobs.remove(id)
        }
    }

    private suspend fun doPose(id: String, pose: Pose) {
        val m = repo.get(id) ?: error("ポケットセクレタリーが見つかりません")
        val ref = loadBitmap(m.baseFile) ?: error("全身画像を読み込めません")
        // 透過 PNG はモデルによって黒背景と解釈されるため、白で塗ってから渡す
        val flat = withContext(Dispatchers.Default) { flattenOnWhite(ref) }
        val gen = ImageGenerators.create(settings.current())
        val out = gate.withPermit { gen.edit(flat, MascotPrompts.pose(m.promptFor(pose), m.fullBody)) }
        val done = withContext(Dispatchers.Default) { Imaging.finish(out, m.transparent) }
        repo.saveImage(id, { it.poseFile(pose) }, done)
    }

    private fun flattenOnWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(android.graphics.Color.WHITE)
        c.drawBitmap(src, 0f, 0f, null)
        return out
    }
}
