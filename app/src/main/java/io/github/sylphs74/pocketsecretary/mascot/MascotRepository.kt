package io.github.sylphs74.pocketsecretary.mascot

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import io.github.sylphs74.pocketsecretary.image.Imaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import io.github.sylphs74.pocketsecretary.core.character.CharacterModule
import io.github.sylphs74.pocketsecretary.core.character.ConnectionConfig

/** ポケットセクレタリーのポーズ（状態・反応ごとの画像）。全身画像から内部で自動生成し、ユーザーには見せない。 */
enum class Pose(val key: String, val label: String, val defaultPrompt: String) {
    // 状態
    IDLE("idle", "待機", "standing in a relaxed neutral pose, smiling softly at the viewer"),
    SLEEP("sleep", "寝る", "sleeping peacefully: sitting or curled up with eyes closed, relaxed, hugging a small pillow"),
    LIE(
        "lie", "寝転がる",
        "lying on the stomach on an invisible floor, seen from the front at eye level: propped up on both elbows with the chin resting in the hands, " +
            "lower legs raised and gently crossed behind, a relaxed happy smile. The whole body fits low in the picture. Do not draw the floor or a shadow",
    ),
    PHONE("phone", "スマホを見る", "looking down at a smartphone held in both hands, relaxed and curious"),
    WORK("work", "仕事", "working hard: typing on a small laptop with a focused, determined expression"),

    // 反応
    HAPPY("happy", "喜ぶ", "smiling happily with eyes closed, cheeks slightly flushed, hands clasped joyfully in front of the chest"),
    ANNOYED("annoyed", "嫌がる", "pouting and annoyed with puffed cheeks, arms crossed, frowning slightly and looking away"),
    SHY("shy", "照れる", "blushing shyly, looking away with both hands touching the cheeks"),
    SURPRISED("surprised", "驚く", "surprised with wide eyes and an open mouth, both hands raised slightly"),
    DIZZY("dizzy", "目が回る", "dizzy with swirly spiral eyes, wobbling, one hand on the forehead"),
    WAVE("wave", "手を振る", "waving one hand cheerfully at the viewer with a bright smile"),

    // 画面の線に乗るとき
    SIT(
        "sit", "縁に座る",
        "sitting on the edge of an invisible shelf, seen from the front, legs dangling down over the edge, " +
            "hands resting beside the hips, relaxed smile. Do not draw the shelf",
    ),
    FALL(
        "fall", "落ちる",
        "falling gently through the air, full body seen from the front: both arms raised and spread outward for balance, " +
            "legs slightly bent with the knees together and toes pointing down, hair and clothes fluttering upward from the wind, " +
            "a slightly surprised but delighted expression. No ground, no shadow, no motion lines",
    ),
    CLING(
        "cling", "壁につかまる",
        "clinging to an invisible vertical wall just outside the LEFT edge of the picture: body turned sideways, " +
            "both hands and one foot pressed against the left side, looking at the viewer playfully. Do not draw the wall",
    ),
}

/** ポケットセクレタリー 1 体分の情報。画像は dir に保存する。 */
data class Mascot(
    val id: String,
    val name: String,
    val persona: String,
    val posePrompts: Map<Pose, String>,
    val fullBody: Boolean,
    val chibi: Boolean,
    val transparent: Boolean,
    val extra: String,
    val version: Long,
    val dir: File,
    /** AI の接続設定（未設定なら以前の全体設定から引き継ぐ）。 */
    val connection: ConnectionConfig? = null,
    /** 無効にした機能（CharacterModule.key）。既定はすべて有効。 */
    val disabledModules: Set<String> = emptySet(),
    /** 服の色をアプリのテーマの色に合わせる（服の範囲を作った画像だけ）。 */
    val outfitTheme: Boolean = false,
) {
    fun moduleOn(m: CharacterModule) = m.key !in disabledModules

    val sourceFile: File get() = File(dir, "source.png")
    val baseFile: File get() = File(dir, "base.png")
    fun poseFile(p: Pose): File = File(dir, "${p.key}.png")

    /** 元画像の出典（キャラクターストアから取り込んだときだけ）。 */
    val creditFile: File get() = File(dir, "credit.txt")

    /** 元画像が動く画像（GIF・アニメーション WebP）だったときの元のデータ。 */
    val sourceAnimFile: File get() = File(dir, "source.anim")

    /** 全身画像として使う動く画像（元画像を「そのまま使う」にしたとき）。 */
    val baseAnimFile: File get() = File(dir, "base.anim")

    /** そのポーズで動く画像を使うか（待機中と、専用の画像が無いポーズ）。 */
    fun animationFor(p: Pose): File? = baseAnimFile.takeIf { it.isFile && (p == Pose.IDLE || !poseFile(p).isFile) }
    fun hasPose(p: Pose) = poseFile(p).isFile
    fun promptFor(p: Pose) = posePrompts[p]?.takeIf { it.isNotBlank() } ?: p.defaultPrompt

    /** 表示に使う画像（ポーズ → 待機 → ベース → 元画像 の順に探す）。 */
    fun imageFor(p: Pose): File? =
        listOf(poseFile(p), poseFile(Pose.IDLE), baseFile, sourceFile).firstOrNull { it.isFile }

    companion object {
        const val DEFAULT_PERSONA = "有能で気が利く秘書。明るく素直で、ときどきおちゃめ。ユーザーのことを「マスター」と呼び、丁寧語で話す。"
    }
}

class MascotRepository(private val context: Context) {
    private val root: File get() = File(context.filesDir, "mascots").apply { mkdirs() }
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** 骨格（手足を動かすための関節位置）が更新されるたびに増える。 */
    val rigVersion = MutableStateFlow(0)
    private val skeletons = HashMap<String, Skeleton?>()

    private val _mascots = MutableStateFlow(scan())
    val mascots: StateFlow<List<Mascot>> = _mascots

    fun get(id: String): Mascot? = _mascots.value.firstOrNull { it.id == id }

    /** 選択中のポケットセクレタリー（未選択なら最初の 1 体）。 */
    fun active(activeId: String): Mascot? = get(activeId) ?: _mascots.value.firstOrNull()

    private fun scan(): List<Mascot> =
        root.listFiles { f -> f.isDirectory }.orEmpty()
            .mapNotNull { read(it) }
            // 並び順は作成順で固定する（フォルダーの更新日時は画像の追加で変わるため使わない）
            .sortedBy { m -> m.sourceFile.lastModified().takeIf { it > 0 } ?: m.dir.lastModified() }

    private fun read(dir: File): Mascot? = runCatching {
        val meta = JSONObject(File(dir, "meta.json").readText())
        val prompts = meta.optJSONObject("posePrompts")
        Mascot(
            id = dir.name,
            name = meta.optString("name").ifBlank { "Secretary" },
            persona = meta.optString("persona"),
            posePrompts = Pose.entries.associateWith { prompts?.optString(it.key).orEmpty() }.filterValues { it.isNotBlank() },
            fullBody = meta.optBoolean("fullBody", true),
            chibi = meta.optBoolean("chibi", false),
            transparent = meta.optBoolean("transparent", true),
            outfitTheme = meta.optBoolean("outfitTheme", false),
            extra = meta.optString("extra"),
            version = meta.optLong("version"),
            dir = dir,
            connection = ConnectionConfig.fromJson(meta.optJSONObject("connection")),
            disabledModules = meta.optJSONArray("disabledModules")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty(),
        )
    }.getOrNull()

    private fun writeMeta(m: Mascot) {
        val prompts = JSONObject()
        m.posePrompts.forEach { (p, v) -> prompts.put(p.key, v) }
        val meta = JSONObject()
            .put("name", m.name)
            .put("persona", m.persona)
            .put("posePrompts", prompts)
            .put("fullBody", m.fullBody)
            .put("chibi", m.chibi)
            .put("transparent", m.transparent)
            .put("outfitTheme", m.outfitTheme)
            .put("extra", m.extra)
            .put("version", m.version)
        m.connection?.let { meta.put("connection", it.toJson()) }
        meta.put("disabledModules", org.json.JSONArray(m.disabledModules.toList()))
        File(m.dir, "meta.json").writeText(meta.toString(2))
    }

    private fun refresh() {
        _mascots.value = scan()
    }

    /** 端末の画像から新しいポケットセクレタリーを作る（元画像は長辺 1536px に縮小して保存）。 */
    suspend fun create(name: String, source: Uri, credit: String? = null): Mascot = withContext(Dispatchers.IO) {
        val bmp = Imaging.decodeUri(context, source, 1536) ?: throw IOException("画像を読み込めませんでした")
        val id = UUID.randomUUID().toString().take(12)
        val dir = File(root, id).apply { mkdirs() }
        val m = Mascot(
            id = id, name = name.ifBlank { "Secretary" }, persona = Mascot.DEFAULT_PERSONA, posePrompts = emptyMap(),
            fullBody = true, chibi = false, transparent = true, extra = "", version = System.currentTimeMillis(), dir = dir,
        )
        Imaging.savePng(bmp, m.sourceFile)
        Imaging.saveAnimationIfAny(context, source, m.sourceAnimFile)
        if (!credit.isNullOrBlank()) m.creditFile.writeText(credit)
        writeMeta(m)
        refresh()
        get(id) ?: m
    }

    /** 元画像を登録し直す（長辺 1536px に縮小して保存）。全身画像・動作用の画像はそのまま残す。 */
    suspend fun replaceSource(id: String, source: Uri) = withContext(Dispatchers.IO) {
        val m = get(id) ?: throw IOException("ポケットセクレタリーが見つかりません")
        val bmp = Imaging.decodeUri(context, source, 1536) ?: throw IOException("画像を読み込めませんでした")
        Imaging.savePng(bmp, m.sourceFile)
        Imaging.saveAnimationIfAny(context, source, m.sourceAnimFile)
        // 出典は取り込んだ画像のものなので、ほかの画像に替えたら消す（ストアから替えたときは呼び出し側で書き直す）
        m.creditFile.delete()
        writeMeta(m.copy(version = System.currentTimeMillis()))
        evict(m)
        refresh()
    }

    suspend fun update(id: String, transform: (Mascot) -> Mascot) = withContext(Dispatchers.IO) {
        val m = get(id) ?: return@withContext
        // version は画像の更新を表すので、名前などの変更では変えない
        writeMeta(transform(m).copy(version = m.version))
        refresh()
    }

    /** 画像を保存し、キャッシュを捨てる。 */
    suspend fun saveImage(id: String, file: (Mascot) -> File, bmp: Bitmap) = withContext(Dispatchers.IO) {
        val m = get(id) ?: return@withContext
        Imaging.savePng(bmp, file(m))
        // 画像が変わったら、服の範囲は作り直す
        OutfitTint.maskFile(file(m)).delete()
        writeMeta(m.copy(version = System.currentTimeMillis()))
        evict(m)
        refresh()
    }

    suspend fun deleteImage(id: String, file: (Mascot) -> File) = withContext(Dispatchers.IO) {
        val m = get(id) ?: return@withContext
        file(m).delete()
        Skeleton.fileFor(file(m)).delete()
        OutfitTint.maskFile(file(m)).delete()
        writeMeta(m.copy(version = System.currentTimeMillis()))
        evict(m)
        refresh()
    }

    /** 全身画像の動く画像を、元画像の動く画像にそろえる（use=false なら外す）。 */
    fun setBaseAnimation(m: Mascot, use: Boolean) {
        if (use && m.sourceAnimFile.isFile) m.sourceAnimFile.copyTo(m.baseAnimFile, overwrite = true)
        else m.baseAnimFile.delete()
    }

    fun delete(id: String) {
        val m = get(id) ?: return
        evict(m)
        m.dir.deleteRecursively()
        refresh()
    }

    private fun evict(m: Mascot) {
        cache.snapshot().keys.filter { it.startsWith(m.id + "/") }.forEach { cache.remove(it) }
    }

    /** 表示用ビットマップ（maxHeight に縮小、キャッシュあり）。 */
    fun bitmap(m: Mascot, pose: Pose, maxHeight: Int): Bitmap? {
        val f = m.imageFor(pose) ?: return null
        // 服の色をテーマに合わせるときは、服の範囲があればテーマの色に塗り直す
        val mask = OutfitTint.maskFile(f).takeIf { m.outfitTheme && it.isFile }
        val tint = if (mask != null) OutfitTint.color.value else 0
        val key = "${m.id}/${f.name}/${m.version}/$maxHeight/$tint/${mask?.lastModified() ?: 0}"
        cache.get(key)?.let { return it }
        val decoded = Imaging.decodeFile(f, maxHeight) ?: return null
        val bmp = if (mask != null && tint != 0) {
            Imaging.decodeFile(mask, maxHeight)?.let { runCatching { OutfitTint.recolor(decoded, it, tint) }.getOrNull() } ?: decoded
        } else decoded
        cache.put(key, bmp)
        return bmp
    }

    /** そのポーズで表示する画像の骨格（まだ無い・検出できなかったら null）。 */
    fun skeleton(m: Mascot, pose: Pose): Skeleton? {
        val f = m.imageFor(pose) ?: return null
        val key = "${f.path}/${f.lastModified()}/${rigVersion.value}"
        synchronized(skeletons) {
            if (skeletons.containsKey(key)) return skeletons[key]
        }
        val s = Skeleton.load(f)?.first
        synchronized(skeletons) {
            if (skeletons.size > 64) skeletons.clear()
            skeletons[key] = s
        }
        return s
    }

    /** 服の範囲をまだ作っていない画像（全身画像とポーズ画像）。 */
    fun imagesWithoutOutfitMask(m: Mascot): List<File> =
        // 全身画像がまだ無いうちは、元画像をそのまま表示しているので元画像も
        (listOf(m.baseFile, m.sourceFile).take(if (m.baseFile.isFile) 1 else 2) + Pose.entries.map { m.poseFile(it) })
            .filter { it.isFile && !OutfitTint.maskFile(it).isFile }

    /** 服の範囲を保存する（表示用の画像は作り直す）。 */
    fun saveOutfitMask(m: Mascot, image: File, mask: Bitmap) {
        Imaging.savePng(mask, OutfitTint.maskFile(image))
        evict(m)
        rigVersion.value++
    }

    /** 骨格をまだ調べていない画像（全身画像とポーズ画像）。 */
    fun imagesWithoutSkeleton(m: Mascot): List<File> =
        (listOf(m.baseFile) + Pose.entries.map { m.poseFile(it) }).filter { it.isFile && Skeleton.load(it) == null }

    /** 関節の検出の状況（検出済み・検出できなかった・まだ）。 */
    fun skeletonStats(m: Mascot): Triple<Int, Int, Int> {
        var ok = 0; var failed = 0; var pending = 0
        (listOf(m.baseFile) + Pose.entries.map { m.poseFile(it) }).filter { it.isFile }.forEach { f ->
            val r = Skeleton.load(f)
            when {
                r == null -> pending++
                r.first != null -> ok++
                else -> failed++
            }
        }
        return Triple(ok, failed, pending)
    }

    /** 検出できなかった記録を消して、もう一度検出できるようにする。 */
    fun clearFailedSkeletons(m: Mascot) {
        (listOf(m.baseFile) + Pose.entries.map { m.poseFile(it) }).filter { it.isFile }.forEach { f ->
            if (Skeleton.load(f)?.first == null) Skeleton.fileFor(f).delete()
        }
    }

    fun saveSkeleton(image: File, s: Skeleton?) {
        if (!image.isFile) return
        Skeleton.save(image, s)
        rigVersion.value++
    }

    fun bitmapOf(file: File, maxHeight: Int): Bitmap? =
        if (file.isFile) Imaging.decodeFile(file, maxHeight) else null
}
