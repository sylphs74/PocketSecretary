package io.github.sylphs74.pocketsecretary.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 画像の読み込み・保存・背景除去など。 */
object Imaging {

    /** 動く画像（GIF・アニメーション WebP）として保存する上限。 */
    const val MAX_ANIMATION_BYTES = 8 * 1024 * 1024

    /** GIF・アニメーション WebP か（先頭のバイトで判定）。 */
    fun isAnimated(b: ByteArray): Boolean {
        if (b.size < 21) return false
        if (b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte()) return gifFrames(b) > 1
        val riff = String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP"
        // VP8X の拡張ヘッダーの「アニメーション」の印
        return riff && String(b, 12, 4, Charsets.US_ASCII) == "VP8X" && (b[20].toInt() and 0x02) != 0
    }

    /** GIF のコマ数のおおよそ（画像の区切り 0x2C の前に来るコマ制御 0x21 0xF9 を数える）。 */
    private fun gifFrames(b: ByteArray): Int {
        var n = 0
        var i = 0
        while (i < b.size - 2 && n < 2) {
            if (b[i] == 0x21.toByte() && b[i + 1] == 0xF9.toByte() && b[i + 2] == 0x04.toByte()) n++
            i++
        }
        return n
    }

    /** 選んだ画像が動く画像なら、元のデータを dest に保存する（動かない画像なら dest を消す）。 */
    fun saveAnimationIfAny(context: Context, uri: Uri, dest: File): Boolean {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_ANIMATION_BYTES) return@use null
                }
                out.toByteArray()
            }
        }.getOrNull()
        if (bytes == null || !isAnimated(bytes)) {
            dest.delete()
            return false
        }
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(dest)
        return true
    }

    /** 端末の画像を読み込む（向きは自動補正、長辺 maxSide に縮小、編集可能なソフトウェアビットマップ）。 */
    fun decodeUri(context: Context, uri: Uri, maxSide: Int): Bitmap? = runCatching {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val scale = min(1f, maxSide.toFloat() / max(w, h))
            if (scale < 1f) decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }.getOrNull()

    fun decodeBytes(bytes: ByteArray): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }.getOrNull()

    /** ファイルを高さ maxHeight 程度に縮小して読む。 */
    fun decodeFile(f: File, maxHeight: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outHeight <= 0) return null
        var sample = 1
        while (o.outHeight / (sample * 2) >= maxHeight) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (bmp.height > maxHeight) {
            val w = (bmp.width * maxHeight.toFloat() / bmp.height).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bmp, w, maxHeight, true)
        } else bmp
    }.getOrNull()

    fun savePng(bmp: Bitmap, f: File) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(f)
    }

    fun pngBytes(bmp: Bitmap): ByteArray = ByteArrayOutputStream().use {
        bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        it.toByteArray()
    }

    fun scaleToMaxSide(bmp: Bitmap, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(bmp.width, bmp.height)
        if (s >= 1f) return bmp
        return Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt().coerceAtLeast(1), (bmp.height * s).roundToInt().coerceAtLeast(1), true)
    }

    /** 外周の多くが透明なら、すでに背景が抜けているとみなす。 */
    fun hasTransparentBorder(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        var transparent = 0
        var total = 0
        val step = max(1, (w + h) / 200)
        for (x in 0 until w step step) {
            total += 2
            if (bmp.getPixel(x, 0) ushr 24 < 32) transparent++
            if (bmp.getPixel(x, h - 1) ushr 24 < 32) transparent++
        }
        for (y in 0 until h step step) {
            total += 2
            if (bmp.getPixel(0, y) ushr 24 < 32) transparent++
            if (bmp.getPixel(w - 1, y) ushr 24 < 32) transparent++
        }
        return total > 0 && transparent * 2 > total
    }

    /**
     * 単色に近い背景を外周から塗りつぶして透明にする（白背景で生成した画像向け）。
     * キャラクター内部の白（服など）は外周とつながっていなければ残る。
     */
    fun removeBackground(src: Bitmap, tolerance: Float = 42f): Bitmap {
        if (hasTransparentBorder(src)) return src
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)

        val bg = borderMedian(px, w, h)
        val br = (bg shr 16) and 0xFF
        val bgG = (bg shr 8) and 0xFF
        val bb = bg and 0xFF
        fun dist(c: Int): Float {
            val dr = ((c shr 16) and 0xFF) - br
            val dg = ((c shr 8) and 0xFF) - bgG
            val db = (c and 0xFF) - bb
            return sqrt((dr * dr + dg * dg + db * db).toFloat())
        }

        val mark = ByteArray(n) // 1 = 背景
        val queue = IntArray(n)
        var head = 0
        var tail = 0
        fun seed(i: Int) {
            if (mark[i].toInt() == 0 && dist(px[i]) <= tolerance) {
                mark[i] = 1
                queue[tail++] = i
            }
        }
        for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
        for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            if (x > 0) seed(i - 1)
            if (x < w - 1) seed(i + 1)
            if (y > 0) seed(i - w)
            if (y < h - 1) seed(i + w)
        }

        val out = IntArray(n)
        for (i in 0 until n) {
            if (mark[i].toInt() == 1) {
                out[i] = 0
                continue
            }
            val c = px[i]
            // 背景に接する輪郭は、背景色に近いほど薄くして縁取りの白残りを抑える
            val x = i % w
            val y = i / w
            val touchesBg = (x > 0 && mark[i - 1].toInt() == 1) || (x < w - 1 && mark[i + 1].toInt() == 1) ||
                (y > 0 && mark[i - w].toInt() == 1) || (y < h - 1 && mark[i + w].toInt() == 1)
            out[i] = if (touchesBg) {
                val d = dist(c)
                val a = ((d - tolerance) / tolerance).coerceIn(0.35f, 1f)
                (((c ushr 24) * a).roundToInt() shl 24) or (c and 0xFFFFFF)
            } else c
        }
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        return result
    }

    private fun borderMedian(px: IntArray, w: Int, h: Int): Int {
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        fun add(c: Int) { rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF }
        val step = max(1, (w + h) / 400)
        for (x in 0 until w step step) { add(px[x]); add(px[(h - 1) * w + x]) }
        for (y in 0 until h step step) { add(px[y * w]); add(px[y * w + w - 1]) }
        fun med(l: MutableList<Int>) = l.sorted()[l.size / 2]
        return (0xFF shl 24) or (med(rs) shl 16) or (med(gs) shl 8) or med(bs)
    }

    /** 透明な余白を切り落とす（少し余白を残す）。 */
    fun trimTransparent(src: Bitmap, padRatio: Float = 0.03f): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) {
            if (px[y * w + x] ushr 24 > 16) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < 0) return src
        val pad = (max(w, h) * padRatio).roundToInt()
        val l = (minX - pad).coerceAtLeast(0)
        val t = (minY - pad).coerceAtLeast(0)
        val r = (maxX + pad).coerceAtMost(w - 1)
        val b = (maxY + pad).coerceAtMost(h - 1)
        return Bitmap.createBitmap(src, l, t, r - l + 1, b - t + 1)
    }

    /** 生成画像の仕上げ：背景透過 → 余白カット → 縮小。 */
    fun finish(bmp: Bitmap, transparent: Boolean, maxSide: Int = 1024): Bitmap {
        var b = bmp
        if (transparent) b = trimTransparent(removeBackground(b))
        return scaleToMaxSide(b, maxSide)
    }
}
