package io.github.sylphs74.pocketsecretary.mascot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.util.Base64
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.image.Imaging
import io.github.sylphs74.pocketsecretary.llm.ChatClients
import io.github.sylphs74.pocketsecretary.llm.Turn
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import kotlin.math.hypot
import kotlin.math.min

/**
 * 画像の中の関節の位置（画像の幅・高さに対する 0〜1）。
 * 左右は「画像の左側（L）・右側（R）」で表す（キャラクターから見た左右ではない）。
 */
enum class Joint(val key: String, val label: String) {
    HEAD("head", "center of the head"),
    NECK("neck", "base of the neck (between the shoulders)"),
    PELVIS("pelvis", "center of the hips / crotch"),
    L_SHOULDER("l_shoulder", "shoulder on the LEFT side of the image"),
    L_ELBOW("l_elbow", "elbow on the LEFT side of the image"),
    L_WRIST("l_wrist", "wrist of that same arm"),
    R_SHOULDER("r_shoulder", "shoulder on the RIGHT side of the image"),
    R_ELBOW("r_elbow", "elbow on the RIGHT side of the image"),
    R_WRIST("r_wrist", "wrist of that same arm"),
    L_HIP("l_hip", "hip joint on the LEFT side of the image"),
    L_KNEE("l_knee", "knee of that leg"),
    L_ANKLE("l_ankle", "ankle of that leg"),
    R_HIP("r_hip", "hip joint on the RIGHT side of the image"),
    R_KNEE("r_knee", "knee of that leg"),
    R_ANKLE("r_ankle", "ankle of that leg"),
}

class Skeleton(val joints: Map<Joint, PointF>) {
    operator fun get(j: Joint): PointF? = joints[j]

    fun toJson(): JSONObject = JSONObject().apply {
        joints.forEach { (j, p) -> put(j.key, org.json.JSONArray().put(p.x.toDouble()).put(p.y.toDouble())) }
    }

    companion object {
        fun fromJson(o: JSONObject?): Skeleton? {
            o ?: return null
            val map = HashMap<Joint, PointF>()
            for (j in Joint.entries) {
                val a = o.optJSONArray(j.key) ?: continue
                if (a.length() < 2) continue
                val x = a.optDouble(0, Double.NaN).toFloat()
                val y = a.optDouble(1, Double.NaN).toFloat()
                if (x.isNaN() || y.isNaN() || x !in -0.05f..1.05f || y !in -0.05f..1.05f) continue
                map[j] = PointF(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
            }
            val neck = map[Joint.NECK] ?: return null
            val pelvis = map[Joint.PELVIS] ?: return null
            // 首が腰より下なら（逆さま・横たわりなど）動かさない
            if (neck.y >= pelvis.y - 0.03f) return null
            // つながりの不自然な関節（肘だけ・手首だけなど）は捨てる
            fun chain(vararg js: Joint) {
                for (i in 1 until js.size) if (map[js[i - 1]] == null) js.drop(i).forEach { map.remove(it) }
            }
            chain(Joint.L_SHOULDER, Joint.L_ELBOW, Joint.L_WRIST)
            chain(Joint.R_SHOULDER, Joint.R_ELBOW, Joint.R_WRIST)
            chain(Joint.L_HIP, Joint.L_KNEE, Joint.L_ANKLE)
            chain(Joint.R_HIP, Joint.R_KNEE, Joint.R_ANKLE)
            return Skeleton(map)
        }

        /** 画像ファイルに対応する骨格ファイル。 */
        fun fileFor(image: File) = File(image.parentFile, image.nameWithoutExtension + ".skel.json")

        /** 保存済みの骨格（画像が更新されていたら null）。failed は「検出できなかった」記録があるか。 */
        fun load(image: File): Pair<Skeleton?, Boolean>? {
            val f = fileFor(image)
            if (!f.isFile) return null
            val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
            if (o.optLong("src") != image.lastModified()) return null
            return Skeleton.fromJson(o.optJSONObject("joints")) to !o.optBoolean("ok")
        }

        fun save(image: File, s: Skeleton?) {
            val o = JSONObject().put("src", image.lastModified()).put("ok", s != null)
            if (s != null) o.put("joints", s.toJson())
            fileFor(image).writeText(o.toString())
        }
    }
}

/**
 * AI に画像を見せて関節の位置を答えてもらう。画像には位置を読み取りやすいよう目盛りを描いて渡す。
 * 使う AI は「画像生成 AI」で選んでいる会社（OpenAI か Gemini）のもの。失敗しても別の AI では試さない。
 */
object SkeletonDetector {
    private const val GRID = 1000

    /**
     * 検出できなかったら null（同じ画像では二度と試さない）。
     * どの AI にもつながらなかったときは例外（あとでやり直す）。
     */
    suspend fun detect(bmp: Bitmap, s: AppSettings): Skeleton? {
        val img = Base64.encodeToString(Imaging.pngBytes(withGrid(bmp)), Base64.NO_WRAP)
        val prompt = buildString {
            appendLine("This is a character illustration on a white background with a coordinate grid.")
            appendLine("x goes from 0 (left edge) to $GRID (right edge), y from 0 (top edge) to $GRID (bottom edge). Gray lines are drawn every 100.")
            appendLine("Locate these joints of the character. LEFT/RIGHT mean the side of the IMAGE, not the character's own left/right.")
            Joint.entries.forEach { appendLine("- ${it.key}: ${it.label}") }
            appendLine("Use null for a joint that is hidden or outside the picture. Do not guess hidden limbs.")
            appendLine("Answer with JSON only, e.g. {\"head\":[512,140],\"neck\":[510,260],\"l_wrist\":null, ...}")
        }
        // 画像の解析には「画像生成 AI」で選んでいる会社の AI だけを使う（ほかの AI には切り替えない）
        val order = listOf(
            when (s.imageProvider) {
                io.github.sylphs74.pocketsecretary.data.ImageProvider.OPENAI -> Provider.OPENAI
                io.github.sylphs74.pocketsecretary.data.ImageProvider.GEMINI -> Provider.GEMINI
            },
        ).filter { s.keyFor(it).isNotBlank() }
        var answered = false
        var lastError: Exception? = null
        for (p in order) {
            val reply = try {
                ChatClients.create(s, p).chat(
                    "You are a precise pose-estimation tool. Output only JSON.",
                    listOf(Turn("user", prompt, listOf(img))),
                    maxTokens = 800,
                ).text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                continue
            }
            answered = true
            parse(reply)?.let { return it }
        }
        if (!answered) throw java.io.IOException("画像を読める AI に接続できませんでした: ${lastError?.message.orEmpty()}")
        return null
    }

    fun parse(reply: String): Skeleton? {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(reply.substring(start, end + 1)) }.getOrNull() ?: return null
        // 0〜1000 → 0〜1 にそろえる（0〜1 で答えた場合もそのまま受け付ける）
        val big = Joint.entries.any { j -> o.optJSONArray(j.key)?.let { it.optDouble(0) > 1.5 || it.optDouble(1) > 1.5 } == true }
        val norm = JSONObject()
        for (j in Joint.entries) {
            val a = o.optJSONArray(j.key) ?: continue
            val k = if (big) GRID.toDouble() else 1.0
            norm.put(j.key, org.json.JSONArray().put(a.optDouble(0) / k).put(a.optDouble(1) / k))
        }
        return Skeleton.fromJson(norm)
    }

    /** 白背景に描き、100 ごとに薄い線と目盛りを入れる（長辺 768px）。 */
    private fun withGrid(src: Bitmap): Bitmap {
        val sc = min(1f, 768f / maxOf(src.width, src.height))
        val w = (src.width * sc).toInt().coerceAtLeast(1)
        val h = (src.height * sc).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(Bitmap.createScaledBitmap(src, w, h, true), 0f, 0f, null)
        val line = Paint().apply { color = 0x55888888; strokeWidth = 1f }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC666666.toInt(); textSize = (w / 48f).coerceIn(9f, 14f) }
        for (i in 1 until 10) {
            val x = w * i / 10f
            val y = h * i / 10f
            c.drawLine(x, 0f, x, h.toFloat(), line)
            c.drawLine(0f, y, w.toFloat(), y, line)
            c.drawText("${i * 100}", x + 2f, text.textSize, text)
            c.drawText("${i * 100}", 2f, y - 2f, text)
        }
        return out
    }
}

/** 2 点間の距離（線分 a-b と点 p）。 */
internal fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val vx = bx - ax
    val vy = by - ay
    val len2 = vx * vx + vy * vy
    val t = if (len2 < 1e-6f) 0f else (((px - ax) * vx + (py - ay) * vy) / len2).coerceIn(0f, 1f)
    return hypot(px - (ax + vx * t), py - (ay + vy * t))
}
