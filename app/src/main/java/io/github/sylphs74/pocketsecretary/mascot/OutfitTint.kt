package io.github.sylphs74.pocketsecretary.mascot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 服の色をテーマに合わせる。
 * - 服の範囲（マスク）は、画像ごとに一度だけ AI に「服だけを緑一色で塗った絵」を描かせて作る（[buildMask]）
 * - 表示するときは、その範囲だけ色合い（色相）をテーマの色に回し、濃淡・影はそのまま残す（[recolor]）
 */
object OutfitTint {
    private var prefs: android.content.SharedPreferences? = null
    private val _color = MutableStateFlow(0)

    /** いまのテーマの色（アプリの画面のアクセント色。0 = まだ分からない）。 */
    val color: StateFlow<Int> = _color

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("outfit_tint", Context.MODE_PRIVATE)
        _color.value = prefs?.getInt("color", 0) ?: 0
    }

    /** アプリの画面のテーマが決まったときに呼ぶ（常駐の表示は、これを見て塗り直す）。 */
    fun publish(argb: Int) {
        if (_color.value == argb) return
        _color.value = argb
        prefs?.edit()?.putInt("color", argb)?.apply()
    }

    /** 画像の服の範囲のファイル（画像の隣に置く）。 */
    fun maskFile(image: File): File = File(image.parentFile, image.nameWithoutExtension + ".outfit.png")

    /** AI に渡すため、2:3 の白い台紙の真ん中に収める。戻り値の Rect は台紙の中の画像の位置。 */
    fun padTo23(src: Bitmap, width: Int = 1024, height: Int = 1536): Pair<Bitmap, Rect> {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        val scale = min(width.toFloat() / src.width, height.toFloat() / src.height)
        val w = (src.width * scale).toInt()
        val h = (src.height * scale).toInt()
        val r = Rect((width - w) / 2, (height - h) / 2, (width - w) / 2 + w, (height - h) / 2 + h)
        c.drawBitmap(src, null, r, Paint(Paint.FILTER_BITMAP_FLAG))
        return out to r
    }

    /** AI の絵（台紙の大きさ）から、元の画像と同じ位置・大きさの部分を切り出す。 */
    fun unpad(painted: Bitmap, r: Rect, padW: Int, padH: Int, outW: Int, outH: Int): Bitmap {
        // AI の絵の大きさが台紙と違っても、同じ割合の位置を切り出す
        val sx = painted.width.toFloat() / padW
        val sy = painted.height.toFloat() / padH
        val src = Rect((r.left * sx).toInt(), (r.top * sy).toInt(), (r.right * sx).toInt(), (r.bottom * sy).toInt())
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(painted, src, Rect(0, 0, outW, outH), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /**
     * 服の範囲を作る。painted は original と同じ大きさの「服だけ緑一色に塗った絵」。
     * AI の絵は数ピクセルずれることがあるので、緑の所を少し広げ、その中で元の画像の服の色合いに近い所だけを服とする。
     * 白・黒・灰色の部分（襟・ボタンなど）は色を変えない。服がほとんど見つからなければ null。
     */
    fun buildMask(original: Bitmap, painted: Bitmap): Bitmap? {
        val w = original.width
        val h = original.height
        val o = IntArray(w * h).also { original.getPixels(it, 0, w, 0, 0, w, h) }
        val p = IntArray(w * h).also { painted.getPixels(it, 0, w, 0, 0, w, h) }
        val green = BooleanArray(w * h) { i ->
            val c = p[i]
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            g >= 150 && g - max(r, b) >= 70
        }
        // 3 ピクセル広げる
        val grown = dilate(green, w, h, 3)
        // 緑の所の、元の画像の色合いの分布（10° ごと）
        val hsv = FloatArray(3)
        val bins = FloatArray(36)
        var opaque = 0
        var inGreen = 0
        var colored = 0
        for (i in o.indices) {
            if (Color.alpha(o[i]) < 128) continue
            opaque++
            if (!green[i]) continue
            inGreen++
            Color.colorToHSV(o[i], hsv)
            if (hsv[1] < 0.18f || hsv[2] < 0.10f) continue
            colored++
            bins[(hsv[0] / 10f).toInt().coerceIn(0, 35)] += hsv[1]
        }
        if (opaque == 0 || inGreen < opaque * 0.005f) return null
        val out = IntArray(w * h)
        var count = 0
        if (colored < inGreen * 0.4f) {
            // 黒・白・灰色の服：色合いが無いので、AI が塗った所（少しだけ広げる）の、色の薄い部分を「色を付ける」範囲にする（赤で記録）
            val near = dilate(green, w, h, 1)
            for (i in o.indices) {
                if (!near[i] || Color.alpha(o[i]) < 128) continue
                Color.colorToHSV(o[i], hsv)
                if (hsv[1] >= 0.25f) continue // 肌・髪など色のある所は変えない
                out[i] = COLORIZE
                count++
            }
        } else {
            // 色のある服：多い色合いから順に 85% までを服の色合いとする（3 つまで。前後の 10° も含める）。白・黒・灰色の部分は変えない
            val total = bins.sum()
            val order = bins.indices.sortedByDescending { bins[it] }
            val accepted = BooleanArray(36)
            var acc = 0f
            for ((n, b) in order.withIndex()) {
                if (n >= 3 || acc >= total * 0.85f) break
                acc += bins[b]
                accepted[b] = true; accepted[(b + 35) % 36] = true; accepted[(b + 1) % 36] = true
            }
            for (i in o.indices) {
                if (!grown[i] || Color.alpha(o[i]) < 128) continue
                Color.colorToHSV(o[i], hsv)
                if (hsv[1] < 0.12f || hsv[2] < 0.06f) continue
                if (!accepted[(hsv[0] / 10f).toInt().coerceIn(0, 35)]) continue
                out[i] = SHIFT
                count++
            }
        }
        if (count < opaque * 0.005f) return null
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /** 範囲の印：色合いを回す（白）・色を付ける（赤。黒・白・灰色の服）。 */
    private const val SHIFT = 0xFFFFFFFF.toInt()
    private const val COLORIZE = 0xFFFF0000.toInt()

    private fun dilate(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        // 横、縦の順に広げる
        val tmp = BooleanArray(src.size)
        for (y in 0 until h) {
            var last = -10_000
            for (x in 0 until w) if (src[y * w + x]) last = x
                else if (x - last <= r) tmp[y * w + x] = true
            for (x in 0 until w) if (src[y * w + x]) tmp[y * w + x] = true
            var next = 10_000
            for (x in w - 1 downTo 0) if (src[y * w + x]) next = x else if (next - x <= r) tmp[y * w + x] = true
        }
        val out = BooleanArray(src.size)
        for (x in 0 until w) {
            var last = -10_000
            for (y in 0 until h) if (tmp[y * w + x]) { last = y; out[y * w + x] = true } else if (y - last <= r) out[y * w + x] = true
            var next = 10_000
            for (y in h - 1 downTo 0) if (tmp[y * w + x]) next = y else if (next - y <= r) out[y * w + x] = true
        }
        return out
    }

    /** 服の範囲（mask の白い所）だけ、色合いをテーマの色に回す。濃淡・影（明るさ）はそのまま。 */
    fun recolor(src: Bitmap, mask: Bitmap, argb: Int): Bitmap {
        val w = src.width
        val h = src.height
        val m = if (mask.width == w && mask.height == h) mask else Bitmap.createScaledBitmap(mask, w, h, false)
        val px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        val mk = IntArray(w * h).also { m.getPixels(it, 0, w, 0, 0, w, h) }
        val hsv = FloatArray(3)
        // 服のもとの色合い（彩度で重みを付けた平均）と彩度
        var sx = 0.0; var sy = 0.0; var sSum = 0.0; var n = 0
        for (i in px.indices) {
            if (Color.alpha(mk[i]) < 128 || Color.alpha(px[i]) < 16 || Color.green(mk[i]) < 128) continue
            Color.colorToHSV(px[i], hsv)
            val a = Math.toRadians(hsv[0].toDouble())
            sx += cos(a) * hsv[1]; sy += sin(a) * hsv[1]; sSum += hsv[1]; n++
        }
        val target = FloatArray(3).also { Color.colorToHSV(argb, it) }
        val baseHue = ((Math.toDegrees(atan2(sy, sx)) + 360) % 360).toFloat()
        val baseSat = if (n > 0) (sSum / n).toFloat().coerceAtLeast(0.05f) else 0.5f
        // 彩度はテーマの色に寄せるが、極端にはしない（灰色っぽいテーマ色で服が灰色になりすぎないように）
        val satScale = (max(target[1], 0.25f) / baseSat).coerceIn(0.6f, 1.6f)
        val out = px.copyOf()
        for (i in px.indices) {
            if (Color.alpha(mk[i]) < 128) continue
            val c = px[i]
            val a = Color.alpha(c)
            if (a < 16) continue
            Color.colorToHSV(c, hsv)
            if (Color.green(mk[i]) < 128) {
                // 黒・白・灰色の服：テーマの色で染める（明るさは保ち、真っ黒は少しだけ持ち上げて色が見えるようにする）
                hsv[0] = target[0]
                hsv[1] = (max(target[1], 0.35f) * 0.8f).coerceIn(0f, 1f)
                hsv[2] = 0.16f + hsv[2] * 0.84f
                out[i] = Color.HSVToColor(a, hsv)
                continue
            }
            var hue = target[0] + (hsv[0] - baseHue)
            hue = ((hue % 360f) + 360f) % 360f
            hsv[0] = hue
            hsv[1] = (hsv[1] * satScale).coerceIn(0f, 1f)
            out[i] = Color.HSVToColor(a, hsv)
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
