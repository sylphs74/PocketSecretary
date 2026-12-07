package io.github.sylphs74.pocketsecretary.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import io.github.sylphs74.pocketsecretary.mascot.Joint
import io.github.sylphs74.pocketsecretary.mascot.Skeleton
import io.github.sylphs74.pocketsecretary.mascot.segDist

/** 関節ごとの回転角（度）。正の値で画面上の時計回り。 */
class LimbAngles {
    var head = 0f
    var lShoulder = 0f
    var lElbow = 0f
    var rShoulder = 0f
    var rElbow = 0f
    var lHip = 0f
    var lKnee = 0f
    var rHip = 0f
    var rKnee = 0f

    fun clear() {
        head = 0f; lShoulder = 0f; lElbow = 0f; rShoulder = 0f; rElbow = 0f; lHip = 0f; lKnee = 0f; rHip = 0f; rKnee = 0f
    }

    /** from から自分へ k（0〜1）の割合で近づけた角度にする（動きの切り替えを滑らかにする）。 */
    fun mixFrom(from: LimbAngles, k: Float) {
        fun mix(a: Float, b: Float) = a + (b - a) * k
        head = mix(from.head, head)
        lShoulder = mix(from.lShoulder, lShoulder); lElbow = mix(from.lElbow, lElbow)
        rShoulder = mix(from.rShoulder, rShoulder); rElbow = mix(from.rElbow, rElbow)
        lHip = mix(from.lHip, lHip); lKnee = mix(from.lKnee, lKnee)
        rHip = mix(from.rHip, rHip); rKnee = mix(from.rKnee, rKnee)
    }

    /** 画像が大きく崩れないよう、動かせる範囲を制限する。 */
    fun clamp() {
        head = head.coerceIn(-12f, 12f)
        lShoulder = lShoulder.coerceIn(-25f, 25f); rShoulder = rShoulder.coerceIn(-25f, 25f)
        lElbow = lElbow.coerceIn(-28f, 28f); rElbow = rElbow.coerceIn(-28f, 28f)
        // 登るときに足を上げて見えるよう、脚は少し大きく動かせる
        lHip = lHip.coerceIn(-18f, 18f); rHip = rHip.coerceIn(-18f, 18f)
        lKnee = lKnee.coerceIn(-28f, 28f); rKnee = rKnee.coerceIn(-28f, 28f)
    }
}

/**
 * 骨格に沿って画像を格子状に分け、関節の回転に合わせて格子の点を動かす（drawBitmapMesh）。
 * 各点は近い骨ほど強く従う（線形ブレンドスキニング）。重みは画像ごとに 1 回だけ計算する。
 */
class LimbRig(val bitmap: Bitmap, private val skeleton: Skeleton) {

    private enum class Bone { TORSO, HEAD, L_UPPER, L_FORE, R_UPPER, R_FORE, L_THIGH, L_SHIN, R_THIGH, R_SHIN }

    private val bw = bitmap.width.toFloat()
    private val bh = bitmap.height.toFloat()
    private fun px(j: Joint): PointF? = skeleton[j]?.let { PointF(it.x * bw, it.y * bh) }

    private val neck = px(Joint.NECK)!!
    private val pelvis = px(Joint.PELVIS)!!
    private val head = px(Joint.HEAD)
    private val lShoulder = px(Joint.L_SHOULDER)
    private val lElbow = px(Joint.L_ELBOW)
    private val lWrist = px(Joint.L_WRIST)
    private val rShoulder = px(Joint.R_SHOULDER)
    private val rElbow = px(Joint.R_ELBOW)
    private val rWrist = px(Joint.R_WRIST)
    private val lHip = px(Joint.L_HIP)
    private val lKnee = px(Joint.L_KNEE)
    private val lAnkle = px(Joint.L_ANKLE)
    private val rHip = px(Joint.R_HIP)
    private val rKnee = px(Joint.R_KNEE)
    private val rAnkle = px(Joint.R_ANKLE)

    /** 手のひら・足先・頭のてっぺんまで含めるため、末端の骨は少し延ばす。 */
    private fun extend(a: PointF, b: PointF, k: Float) = PointF(b.x + (b.x - a.x) * k, b.y + (b.y - a.y) * k)

    private val segments: Map<Bone, Pair<PointF, PointF>> = buildMap {
        put(Bone.TORSO, pelvis to neck)
        head?.let { put(Bone.HEAD, neck to extend(neck, it, 0.6f)) }
        if (lShoulder != null && lElbow != null) put(Bone.L_UPPER, lShoulder to lElbow)
        if (lElbow != null && lWrist != null) put(Bone.L_FORE, lElbow to extend(lElbow, lWrist, 0.35f))
        if (rShoulder != null && rElbow != null) put(Bone.R_UPPER, rShoulder to rElbow)
        if (rElbow != null && rWrist != null) put(Bone.R_FORE, rElbow to extend(rElbow, rWrist, 0.35f))
        if (lHip != null && lKnee != null) put(Bone.L_THIGH, lHip to lKnee)
        if (lKnee != null && lAnkle != null) put(Bone.L_SHIN, lKnee to extend(lKnee, lAnkle, 0.25f))
        if (rHip != null && rKnee != null) put(Bone.R_THIGH, rHip to rKnee)
        if (rKnee != null && rAnkle != null) put(Bone.R_SHIN, rKnee to extend(rKnee, rAnkle, 0.25f))
    }
    private val bones = segments.keys.toList()

    /** 腕を上げている側（手首が肘より上）。手を振る動きに使う。 */
    val raisedLeft = lWrist != null && lElbow != null && lWrist.y < lElbow.y
    val raisedRight = rWrist != null && rElbow != null && rWrist.y < rElbow.y
    val hasArms = lElbow != null || rElbow != null
    val hasLegs = lKnee != null || rKnee != null

    private val cols = 18
    private val rows = 28
    private val count = (cols + 1) * (rows + 1)
    private val src = FloatArray(count * 2)
    private val out = FloatArray(count * 2)
    private val tmp = Array(bones.size) { FloatArray(count * 2) }
    private val weights = FloatArray(count * bones.size)

    init {
        val unit = bh * 0.035f + 1f
        var i = 0
        for (r in 0..rows) for (c in 0..cols) {
            val x = bw * c / cols
            val y = bh * r / rows
            src[i * 2] = x
            src[i * 2 + 1] = y
            var sum = 0f
            bones.forEachIndexed { b, bone ->
                val (a, e) = segments.getValue(bone)
                val d = segDist(x, y, a.x, a.y, e.x, e.y) / unit
                // 胴体は少し強めにして、胴の近くの点が手足に引っぱられにくくする
                val bias = if (bone == Bone.TORSO) 1.6f else 1f
                val w = bias / (1f + d * d * d * d)
                weights[i * bones.size + b] = w
                sum += w
            }
            for (b in bones.indices) weights[i * bones.size + b] /= sum
            i++
        }
    }

    private val m = HashMap<Bone, Matrix>()
    /**
     * 登る動きで関節を曲げる向き（+1 か -1）。画像ごとに腕・脚の向きが違うので、骨格から求める。
     * Matrix の回転は正の角度で時計回り（y は下向き）。先端は角度 θ で (−v.y, v.x)·θ だけ動く。
     */
    class ClimbSigns(
        val lRaise: Float, val rRaise: Float, // 上腕を上へ（手を上に伸ばす）
        val lPull: Float, val rPull: Float, // 前腕を曲げて手を体へ寄せる（手首が下がる向き）
        val lLift: Float, val rLift: Float, // 太ももを上げる（膝が上がる向き）
        val lBend: Float, val rBend: Float, // 膝を曲げて足先を上げる
    )

    val climbSigns: ClimbSigns by lazy {
        fun sgn(v: Float, fallback: Float) = if (kotlin.math.abs(v) < 1e-3f * bw) fallback else kotlin.math.sign(v)
        fun vec(a: PointF?, b: PointF?) = if (a != null && b != null) PointF(b.x - a.x, b.y - a.y) else null
        val lu = vec(lShoulder, lElbow); val ru = vec(rShoulder, rElbow)
        val lf = vec(lElbow, lWrist); val rf = vec(rElbow, rWrist)
        val lt = vec(lHip, lKnee); val rt = vec(rHip, rKnee)
        val ls = vec(lKnee, lAnkle); val rs = vec(rKnee, rAnkle)
        ClimbSigns(
            lRaise = -sgn(lu?.x ?: -1f, -1f), rRaise = -sgn(ru?.x ?: 1f, 1f),
            lPull = sgn(lf?.x ?: -1f, -1f), rPull = sgn(rf?.x ?: 1f, 1f),
            lLift = -sgn(lt?.x ?: -1f, -1f), rLift = -sgn(rt?.x ?: 1f, 1f),
            lBend = -sgn(ls?.x ?: -1f, -1f), rBend = -sgn(rs?.x ?: 1f, 1f),
        )
    }

    private fun rot(deg: Float, p: PointF?) = Matrix().apply { if (p != null) setRotate(deg, p.x, p.y) }
    private fun child(deg: Float, p: PointF?, parent: Matrix) = rot(deg, p).apply { postConcat(parent) }

    /** 角度に合わせて格子の点を動かし、描く。 */
    fun draw(canvas: Canvas, a: LimbAngles, paint: Paint) {
        val id = Matrix()
        val lUpper = rot(a.lShoulder, lShoulder)
        val rUpper = rot(a.rShoulder, rShoulder)
        val lThigh = rot(a.lHip, lHip)
        val rThigh = rot(a.rHip, rHip)
        m[Bone.TORSO] = id
        m[Bone.HEAD] = rot(a.head, neck)
        m[Bone.L_UPPER] = lUpper
        m[Bone.L_FORE] = child(a.lElbow, lElbow, lUpper)
        m[Bone.R_UPPER] = rUpper
        m[Bone.R_FORE] = child(a.rElbow, rElbow, rUpper)
        m[Bone.L_THIGH] = lThigh
        m[Bone.L_SHIN] = child(a.lKnee, lKnee, lThigh)
        m[Bone.R_THIGH] = rThigh
        m[Bone.R_SHIN] = child(a.rKnee, rKnee, rThigh)

        bones.forEachIndexed { b, bone -> m.getValue(bone).mapPoints(tmp[b], src) }
        val nb = bones.size
        for (i in 0 until count) {
            var x = 0f
            var y = 0f
            val base = i * nb
            for (b in 0 until nb) {
                val w = weights[base + b]
                x += tmp[b][i * 2] * w
                y += tmp[b][i * 2 + 1] * w
            }
            out[i * 2] = x
            out[i * 2 + 1] = y
        }
        canvas.drawBitmapMesh(bitmap, cols, rows, out, 0, null, 0, paint)
    }
}
