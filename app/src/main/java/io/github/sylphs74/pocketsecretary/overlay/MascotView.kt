package io.github.sylphs74.pocketsecretary.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import io.github.sylphs74.pocketsecretary.mascot.Motion
import io.github.sylphs74.pocketsecretary.mascot.Pose
import io.github.sylphs74.pocketsecretary.mascot.Skeleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * フローティング表示のポケットセクレタリー。ポーズ画像を「呼吸・揺れ・寝息・汗」などの簡易モーションで動かす。
 * 関節の位置（骨格）が分かっている画像は、頭・腕・脚を関節ごとに曲げて動かす（メッシュ変形）。
 * 省電力のため 30fps 程度で描画し、非表示のときは止める。
 */
@SuppressLint("ViewConstructor")
class MascotView(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        /** y はビュー内の縦位置（0 = 上端, 1 = 下端）。頭のあたりか体かの判定に使う。 */
        fun onSingleTap(y: Float)
        fun onDoubleTap()
        /** 3 回以上の連打。 */
        fun onRapidTap(count: Int)
        fun onLongPress()
        fun onDragStart()
        fun onDrag(dx: Float, dy: Float)
        /** pathLength はドラッグで動かした道のりの合計（px）、vy は離したときの縦の速さ（px/秒、下向きが正）。 */
        fun onDragEnd(pathLength: Float, vy: Float)
    }

    private var bitmap: Bitmap? = null
    private var previous: Bitmap? = null
    private var crossfadeStart = 0L
    private var motion = Motion.CALM
    private var jumpStart = 0L
    private val start = SystemClock.uptimeMillis()

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x885E6AD2.toInt() }
    private val dst = RectF()
    private val dropPath = Path()

    fun setBitmap(b: Bitmap?) = setImage(b, null, Pose.IDLE)

    private var rig: LimbRig? = null
    private var rigSkeleton: Skeleton? = null
    private var pose = Pose.IDLE
    private val angles = LimbAngles()

    /** 表示する画像と、その骨格（無ければ画像ごと動かす）、ポーズ。 */
    fun setImage(b: Bitmap?, skeleton: Skeleton?, p: Pose) {
        pose = p
        if (b !== bitmap) {
            previous = bitmap
            bitmap = b
            crossfadeStart = SystemClock.uptimeMillis()
            rig = null
            rigSkeleton = null
        }
        if (b != null && skeleton != null && skeleton !== rigSkeleton) {
            rig = runCatching { LimbRig(b, skeleton) }.getOrNull()
            rigSkeleton = skeleton
        } else if (skeleton == null) {
            rig = null
            rigSkeleton = null
        }
        wake()
    }

    // ---- 動く画像（GIF・アニメーション WebP） ----
    private var anim: android.graphics.drawable.AnimatedImageDrawable? = null
    private var animKey: String? = null

    /** 動く画像のファイル（null なら止めて静止画に戻す）。読み込みは裏で行う。 */
    fun setAnimation(f: java.io.File?) {
        val key = f?.let { it.path + "/" + it.lastModified() }
        if (key == animKey) return
        animKey = key
        if (f == null) {
            anim?.stop()
            anim?.callback = null
            anim = null
            wake()
            return
        }
        Thread {
            val d = runCatching {
                android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(f)) as? android.graphics.drawable.AnimatedImageDrawable
            }.getOrNull()
            post {
                if (animKey != key) return@post
                anim?.stop()
                anim?.callback = null
                anim = d?.apply {
                    repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
                    callback = this@MascotView
                    start()
                }
                wake()
            }
        }.start()
    }

    override fun verifyDrawable(who: android.graphics.drawable.Drawable): Boolean = who === anim || super.verifyDrawable(who)

    private fun drawAnim(canvas: Canvas, d: android.graphics.drawable.AnimatedImageDrawable, top: Float, areaH: Float, alpha: Int) {
        val iw = d.intrinsicWidth.coerceAtLeast(1).toFloat()
        val ih = d.intrinsicHeight.coerceAtLeast(1).toFloat()
        val w = width.toFloat()
        val s = min(w / iw, areaH / ih)
        val dw = iw * s
        val dh = ih * s
        d.setBounds(((w - dw) / 2f).toInt(), (top + areaH - dh).toInt(), ((w + dw) / 2f).toInt(), (top + areaH).toInt())
        d.alpha = alpha
        d.draw(canvas)
    }

    fun setMotion(m: Motion) {
        if (m == motion) return
        // 動きは急に切り替えず、前の動きから少しずつ移る
        prevMotion = motion
        motionChangedAt = SystemClock.uptimeMillis()
        motion = m
        wake()
    }

    private var prevMotion = Motion.CALM
    private var motionChangedAt = 0L
    private val body = FloatArray(5)
    private val bodyPrev = FloatArray(5)
    private val anglesPrev = LimbAngles()

    fun jump() {
        jumpStart = SystemClock.uptimeMillis()
        wake()
    }

    /** ふんわり降りている間（true）と、着地したとき（false）。降りている間は腕を少し広げ、着地では軽く沈み込む。 */
    fun setFloating(on: Boolean) {
        if (on == floating) return
        floating = on
        if (!on) landStart = SystemClock.uptimeMillis()
        wake()
    }

    private var floating = false
    private var landStart = 0L

    /** 勢いよく落ちて地面で弾む（strength は 0.5〜1.3 くらい）。2 回、だんだん小さく弾む。 */
    fun bounce(strength: Float) {
        bounceStart = SystemClock.uptimeMillis()
        bounceAmp = strength.coerceIn(0.4f, 1.4f)
        wake()
    }

    private var bounceStart = 0L
    private var bounceAmp = 1f

    /** 壁を登っている（-1）・降りている（+1）・止まっている（0）。手足を交互に動かし、体を小さく上下させる。 */
    fun setClimbing(dir: Int) {
        if (dir == climbing) return
        climbing = dir
        wake()
    }

    /** 歩いている向き（-1：左へ、1：右へ、0：止まっている）。 */
    private var walking = 0

    fun setWalking(dir: Int) {
        if (dir == walking) return
        walking = dir
        wake()
    }

    private var climbing = 0
    private var climbStep = 0
    private var climbU = 0f

    /**
     * 登り降りの 1 歩の進み具合（step は何歩目か、u は 0〜1）。ウィンドウの動きと同じ拍子で体を動かすため、毎コマ渡す。
     * 0〜0.35：手（降りるときは足）を伸ばす／0.35〜0.85：体を引き上げる（降ろす）／残り：止まる。
     */
    fun setClimbPhase(step: Int, u: Float) {
        climbStep = step
        climbU = u.coerceIn(0f, 1f)
        wake()
    }

    /**
     * 1 歩の進み具合を 3 つに分ける（はしごを登る動き）。
     * reach：体は止めたまま、手を上へ伸ばし反対の足を上げる（0→1、u 0〜0.35）
     * pull：伸ばした手で体を引き上げ、上げた足で押し上げる（0→1、u 0.35〜0.85。ウィンドウはこの間だけ動く）
     * settle：腕と脚を楽な形に戻す（0→1、u 0.85〜1）
     * 降りるときは、登る動きを逆に再生する（足を下ろしてから体を下げる）。
     */
    private class ClimbPhase(val reach: Float, val pull: Float, val settle: Float)

    private fun climbPhase(): ClimbPhase {
        fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        val u = if (climbing > 0) 1f - climbU else climbU
        return ClimbPhase(ease(u / 0.35f), ease((u - 0.35f) / 0.5f), ease((u - 0.85f) / 0.15f))
    }

    /** 空中での縦の速さ（-1〜1 に正規化）。速く落ちるほど縦に伸び、着地の前に体が引き締まって見える。 */
    fun setAirVelocity(v: Float) {
        airV = v.coerceIn(-1f, 1f)
        wake()
    }

    /** 着地して軽く沈み込む。 */
    fun land() {
        landStart = SystemClock.uptimeMillis()
        wake()
    }

    private var airV = 0f

    /** 落ちている間の体の傾き（度）。木の葉のように揺れる向きに傾ける。 */
    fun setAirTilt(deg: Float) {
        airTilt = deg.coerceIn(-20f, 20f)
        wake()
    }

    private var airTilt = 0f

    /** 画像を左右反転して描く（右の壁につかまるとき）。 */
    fun setMirrored(on: Boolean) {
        if (on == mirrored) return
        mirrored = on
        wake()
    }

    private var mirrored = false

    /**
     * 省電力：変化やタッチのあと一定時間だけ動かし、落ち着いた動き（呼吸・寝息）はその後止める。
     * 動きの速さに合わせてコマ数も変える（激しい動き 30fps、落ち着いた動き 10fps）。
     */
    private var lastActivity = SystemClock.uptimeMillis()

    fun wake() {
        lastActivity = SystemClock.uptimeMillis()
        invalidate()
    }

    /** w × h のウィンドウに描いたときの画像の範囲（座る位置・壁際の位置の計算用）。 */
    fun contentRect(w: Int, h: Int): RectF {
        val b = bitmap
        val areaTop = h * 0.18f
        val areaH = h - areaTop
        if (b == null) return RectF(w * 0.2f, areaTop + areaH * 0.3f, w * 0.8f, h.toFloat())
        val sc = min(w.toFloat() / b.width, areaH / b.height)
        val dw = b.width * sc
        val dh = b.height * sc
        return RectF((w - dw) / 2f, h - dh, (w + dw) / 2f, h.toFloat())
    }

    // ---- タッチ ----
    // ダブルタップ・連打・長押し・ドラッグを自前で見分ける（連打を「ダブルタップ 2 回」と誤認しないため）
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val tapWindow = ViewConfiguration.getDoubleTapTimeout().toLong()
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var path = 0f
    private var dragging = false
    private var longPressed = false
    private var taps = 0
    private var tapY = 0f

    private val resolveTaps = Runnable {
        val n = taps
        taps = 0
        when {
            n == 1 -> listener.onSingleTap(tapY)
            n == 2 -> listener.onDoubleTap()
            n >= 3 -> listener.onRapidTap(n)
        }
    }
    private val longPress = Runnable {
        if (!dragging) {
            longPressed = true
            taps = 0
            removeCallbacks(resolveTaps)
            listener.onLongPress()
        }
    }

    private var tracker: android.view.VelocityTracker? = null

    /** 離したときの縦の速さ（ウィンドウごと動くので画面上の座標で測る）。 */
    private fun track(e: MotionEvent) {
        val t = tracker ?: return
        val copy = MotionEvent.obtain(e)
        copy.setLocation(e.rawX, e.rawY)
        t.addMovement(copy)
        copy.recycle()
    }

    private fun releaseVelocity(): Float {
        val t = tracker ?: return 0f
        t.computeCurrentVelocity(1000)
        val vy = t.yVelocity
        t.recycle()
        tracker = null
        return vy
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            tracker?.recycle()
            tracker = android.view.VelocityTracker.obtain()
        }
        track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                lastX = downX
                lastY = downY
                path = 0f
                dragging = false
                longPressed = false
                removeCallbacks(resolveTaps)
                wake()
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong() + 150)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!dragging && !longPressed && hypot(dx, dy) > slop) {
                    dragging = true
                    taps = 0
                    removeCallbacks(longPress)
                    listener.onDragStart()
                }
                if (dragging) {
                    path += hypot(event.rawX - lastX, event.rawY - lastY)
                    listener.onDrag(dx, dy)
                }
                lastX = event.rawX
                lastY = event.rawY
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when {
                    dragging -> listener.onDragEnd(path, releaseVelocity())
                    longPressed -> Unit
                    else -> {
                        taps++
                        tapY = if (height > 0) event.y / height else 0.5f
                        removeCallbacks(resolveTaps)
                        postDelayed(resolveTaps, tapWindow)
                    }
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (dragging) listener.onDragEnd(path, releaseVelocity())
                dragging = false
            }
        }
        return true
    }

    // ---- 描画 ----
    private val tick = Runnable { invalidate() }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        anim?.stop()
        anim?.callback = null
        anim = null
        animKey = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val t = (now - start).toFloat()
        val w = width.toFloat()
        val h = height.toFloat()
        // 上 18% はエフェクト（Zzz・汗など）用の余白
        val areaTop = h * 0.18f
        val areaH = h - areaTop

        // 動きの切り替え中（0.4 秒）は前の動きと混ぜる
        val blend = if (motionChangedAt == 0L) 1f else ((now - motionChangedAt) / 400f).coerceIn(0f, 1f)
        val k = blend * blend * (3f - 2f * blend)
        bodyMotion(motion, t, w, areaH, body)
        if (k < 1f) {
            bodyMotion(prevMotion, t, w, areaH, bodyPrev)
            for (i in body.indices) body[i] = bodyPrev[i] + (body[i] - bodyPrev[i]) * k
        }
        var sx = body[0]
        var sy = body[1]
        val tx = body[2]
        var ty = body[3]
        var rot = body[4]
        // タップ時のジャンプ（0.45 秒）
        val jt = (now - jumpStart) / 450f
        var air = if (jumpStart > 0 && jt in 0f..1f) sin(jt * PI.toFloat()) else 0f
        ty -= air * areaH * 0.12f
        // ふんわり降りている間はゆらゆら揺れ、腕を広げる
        if (floating) {
            rot += if (airTilt != 0f) airTilt else 3f * sin(t / 900f * 2f * PI.toFloat())
            air = maxOf(air, 0.45f)
        }
        // 壁を登り降りしている間は、手足の動きに合わせて体を小さく上下させる
        if (climbing != 0) {
            // 手を伸ばす間は伸ばす手の側へ傾いて体が少し伸び、引き上げる間に戻る
            val ph = climbPhase()
            val side = if (climbStep % 2 == 0) 1f else -1f
            val stretch = 0.035f * ph.reach * (1f - ph.pull)
            sy *= 1f + stretch
            sx *= 1f - 0.015f * ph.reach * (1f - ph.pull)
            if (climbing > 0) ty += areaH * stretch
            rot += side * 3f * ph.reach * (1f - ph.pull)
        }
        // 歩いている：1 歩ごとに小さく弾み、進む向きへ少し傾く
        if (walking != 0) {
            ty -= abs(sin(t / 280f * PI.toFloat())) * areaH * 0.022f
            rot += walking * 2f
        }
        // 地面で弾む（0.75 秒で 2 回。着いた瞬間はつぶれる）
        val bt = (now - bounceStart) / 750f
        val bouncing = bounceStart > 0 && bt in 0f..1f
        if (bouncing) {
            val hop = if (bt < 0.58f) sin(bt / 0.58f * PI.toFloat()) else 0.32f * sin((bt - 0.58f) / 0.42f * PI.toFloat())
            ty -= hop * areaH * 0.16f * bounceAmp
            air = maxOf(air, hop * 0.7f)
            val contact = (1f - minOf(bt, abs(bt - 0.58f), abs(1f - bt)) / 0.07f).coerceAtLeast(0f)
            sy *= 1f - 0.08f * bounceAmp * contact
            sx *= 1f + 0.04f * bounceAmp * contact
        }
        // 空中では速さに合わせて縦に伸び、腕を広げる
        if (airV != 0f) {
            val a = abs(airV)
            sy *= 1f + 0.07f * a
            sx *= 1f - 0.035f * a
            air = maxOf(air, 0.6f * a)
        }
        // 着地したら軽く沈み込む（0.38 秒）
        val lt = (now - landStart) / 380f
        val landing = landStart > 0 && lt in 0f..1f
        if (landing) {
            val d = sin(lt * PI.toFloat())
            sy *= 1f - 0.05f * d
            sx *= 1f + 0.025f * d
        }

        // 関節が分からない画像でも、ポーズに合わせて体全体を動かす
        val a = anim
        if (rig == null || a != null) {
            when (pose) {
                // 壁につかまっている：ぶら下がって小さく揺れる
                Pose.CLING -> { rot += 3.5f * sin(t / 2600f * 2f * PI.toFloat()); ty += abs(sin(t / 1300f * PI.toFloat())) * areaH * 0.008f }
                // 座っている：足をぶらぶらさせる代わりに、体を小さく前後に揺らす
                Pose.SIT -> { rot += 2.5f * sin(t / 1800f * 2f * PI.toFloat()); sy *= 1f + 0.012f * sin(t / 900f * 2f * PI.toFloat()) }
                // 寝転がっている：ゆっくり呼吸する
                Pose.LIE -> { sy *= 1f + 0.015f * sin(t / 3200f * 2f * PI.toFloat()) }
                else -> Unit
            }
        }
        // 手足が動かせるときは、体全体の傾きを控えめにする
        // 動く画像を表示している間は、画像そのものの動きを使う（関節では曲げない）
        val r = if (a != null) null else rig
        if (r != null) {
            rot *= 0.5f
            limbAngles(r, t, air, motion, angles)
            if (k < 1f) {
                limbAngles(r, t, air, prevMotion, anglesPrev)
                angles.mixFrom(anglesPrev, k)
            }
        }

        val b = bitmap
        val prev = previous
        val fade = ((now - crossfadeStart) / 300f).coerceIn(0f, 1f)
        if (fade >= 1f) previous = null

        canvas.save()
        if (mirrored) canvas.scale(-1f, 1f, w / 2f, 0f)
        canvas.translate(tx, ty)
        canvas.rotate(rot, w / 2f, h)
        canvas.scale(sx, sy, w / 2f, h)
        if (prev != null && fade < 1f) drawFit(canvas, prev, areaTop, areaH, ((1f - fade) * 255).toInt())
        if (a != null) {
            drawAnim(canvas, a, areaTop, areaH, if (prev != null) (fade * 255).toInt() else 255)
        } else if (b != null) {
            val alpha = if (prev != null) (fade * 255).toInt() else 255
            if (r != null && r.bitmap === b) drawRig(canvas, r, areaTop, areaH, alpha) else drawFit(canvas, b, areaTop, areaH, alpha)
        }
        else canvas.drawOval(w * 0.2f, areaTop + areaH * 0.3f, w * 0.8f, h * 0.98f, placeholderPaint)
        canvas.restore()

        drawEffects(canvas, t, w, areaTop)

        removeCallbacks(tick)
        if (isShown) {
            val idle = now - lastActivity
            val transient = fade < 1f || k < 1f || floating || landing || bouncing || climbing != 0 || walking != 0 || airV != 0f || (jumpStart > 0 && jt in 0f..1f)
            val delay = when {
                transient -> 16L
                // 待機中も止めずに動かし続ける（触られていない間はコマ数を落として電池を節約）
                motion == Motion.CALM -> if (idle > REST_AFTER_MS) 66L else 40L
                motion == Motion.SLEEPY -> if (idle > REST_AFTER_MS) 100L else 66L
                motion == Motion.HOT || motion == Motion.BUSY -> if (idle > REST_AFTER_MS) 100L else 33L
                else -> 33L
            }
            if (delay > 0) postOnAnimationDelayed(tick, delay)
        }
    }

    private fun drawFit(canvas: Canvas, b: Bitmap, top: Float, areaH: Float, alpha: Int) {
        val w = width.toFloat()
        val s = min(w / b.width, areaH / b.height)
        val dw = b.width * s
        val dh = b.height * s
        dst.set((w - dw) / 2f, top + areaH - dh, (w + dw) / 2f, top + areaH)
        bmpPaint.alpha = alpha
        canvas.drawBitmap(b, null, dst, bmpPaint)
    }

    private fun wave(t: Float, period: Float) = sin(t / period * 2f * PI.toFloat())

    private fun drawRig(canvas: Canvas, r: LimbRig, top: Float, areaH: Float, alpha: Int) {
        val b = r.bitmap
        val w = width.toFloat()
        val s = min(w / b.width, areaH / b.height)
        canvas.save()
        canvas.translate((w - b.width * s) / 2f, top + areaH - b.height * s)
        canvas.scale(s, s)
        bmpPaint.alpha = alpha
        r.draw(canvas, angles, bmpPaint)
        canvas.restore()
    }

    /**
     * 動き・ポーズに合わせた関節の角度。正の角度で画面上の時計回りなので、
     * 画像の左側の腕・脚は「＋で外へ開く」、右側は「－で外へ開く」。
     */
    /** 体全体の動き（拡大 x・y、移動 x・y、傾き）。 */
    private fun bodyMotion(m: Motion, t: Float, w: Float, areaH: Float, out: FloatArray) {
        var sx = 1f
        var sy = 1f
        var tx = 0f
        var ty = 0f
        var rot = 0f
        fun wave(period: Float, phase: Float = 0f) = sin((t / period + phase) * 2f * PI.toFloat())
        when (m) {
            // 待機：呼吸に加えて、ゆっくり左右に体重を移す（止まって見えないように）
            Motion.CALM -> {
                sy = 1f + 0.02f * wave(3200f); sx = 1f - 0.008f * wave(3200f)
                rot = 2.2f * wave(6400f) + 0.8f * wave(2300f, 0.3f)
                tx = wave(6400f) * w * 0.012f
            }
            Motion.SLEEPY -> { sy = 1f + 0.025f * wave(4200f); sx = 1f - 0.01f * wave(4200f); rot = 2.5f * wave(8400f) }
            Motion.BUSY -> { ty = -abs(wave(700f)) * areaH * 0.025f; rot = 1.5f * wave(1400f) }
            Motion.HOT -> { tx = wave(160f) * w * 0.012f; sy = 1f + 0.01f * wave(900f) }
            Motion.TALK -> { sy = 1f + 0.035f * abs(wave(380f)); sx = 1f - 0.012f * abs(wave(380f)) }
            Motion.HAPPY -> { ty = -abs(wave(520f)) * areaH * 0.05f; sy = 1f + 0.02f * wave(260f) }
            Motion.ANNOYED -> { tx = wave(110f) * w * 0.02f; rot = 2f * wave(220f) }
            Motion.SHY -> { rot = 4f * wave(1800f); sx = 1f - 0.01f * wave(900f) }
            Motion.SURPRISED -> { sy = 1.04f; sx = 0.98f; ty = -areaH * 0.02f }
            Motion.DIZZY -> { rot = 9f * wave(900f); tx = wave(1800f) * w * 0.03f }
            Motion.WAVE -> { rot = 4f * wave(700f) }
            // 体操：2 秒ごとに「腕を上げ下げ → 屈伸 → 体を横に倒す → その場で跳ぶ」を繰り返す
            Motion.EXERCISE -> when (exercisePhase(t)) {
                0 -> { sy = 1f + 0.02f * abs(wave(1000f)) }
                1 -> { val d = abs(wave(1000f)); ty = areaH * 0.05f * d; sy = 1f - 0.05f * d; sx = 1f + 0.02f * d }
                2 -> { rot = 7f * wave(2000f) }
                else -> { ty = -abs(wave(500f)) * areaH * 0.06f }
            }
        }
        out[0] = sx; out[1] = sy; out[2] = tx; out[3] = ty; out[4] = rot
    }

    /** 体操のいまの動き（0：腕の上げ下げ／1：屈伸／2：体を横に倒す／3：跳ぶ）。 */
    private fun exercisePhase(t: Float): Int = ((t / 2000f).toInt() % 4)

    private fun limbAngles(r: LimbRig, t: Float, air: Float, m: Motion, a: LimbAngles) {
        a.clear()
        fun w(period: Float, phase: Float = 0f) = sin((t / period + phase) * 2f * PI.toFloat())
        when (m) {
            Motion.CALM -> {
                a.head = 1.5f * w(5200f)
                a.lShoulder = 1.5f * w(3200f); a.rShoulder = -1.5f * w(3200f)
            }
            Motion.SLEEPY -> {
                // うとうと：頭がゆっくり傾いては戻る
                a.head = 5f + 4f * w(4200f)
                a.lShoulder = 1f * w(4200f); a.rShoulder = -1f * w(4200f)
            }
            Motion.BUSY -> {
                // タイピング：前腕を左右交互に小刻みに
                a.lElbow = 5f * w(260f); a.rElbow = -5f * w(260f, 0.5f)
                a.head = 1.5f * w(1400f)
            }
            Motion.HOT -> { a.head = 2f * w(300f); a.lShoulder = 3f * w(600f); a.rShoulder = -3f * w(600f) }
            Motion.TALK -> {
                // 話しながら身ぶり
                a.head = 3f * w(760f)
                a.rElbow = -7f * w(900f); a.rShoulder = -3f * w(900f, 0.2f)
                a.lElbow = 3f * w(1300f)
            }
            Motion.HAPPY -> {
                val k = 6f + 6f * w(520f)
                a.lShoulder = k; a.rShoulder = -k
                a.lElbow = 6f * w(520f, 0.25f); a.rElbow = -6f * w(520f, 0.25f)
                a.head = 4f * w(1040f)
            }
            Motion.ANNOYED -> {
                a.head = 5f * w(220f)
                a.lElbow = -4f * w(440f); a.rElbow = 4f * w(440f)
            }
            Motion.SHY -> { a.head = 7f + 2f * w(1800f); a.lElbow = 3f * w(1800f); a.rElbow = -3f * w(1800f) }
            Motion.SURPRISED -> { a.lShoulder = 10f; a.rShoulder = -10f; a.lElbow = 10f; a.rElbow = -10f; a.head = -3f }
            Motion.DIZZY -> {
                a.head = 9f * w(900f)
                a.lShoulder = 8f * w(1300f); a.rShoulder = 8f * w(1300f, 0.3f)
                a.lHip = 3f * w(1800f); a.rHip = 3f * w(1800f)
            }
            Motion.WAVE -> {
                // 上げている方の手を振る（どちらも下がっていれば、片腕を小さく開いて振る）
                when {
                    r.raisedRight -> { a.rElbow = 18f * w(620f); a.rShoulder = -3f * w(620f, 0.25f) }
                    r.raisedLeft -> { a.lElbow = 18f * w(620f); a.lShoulder = 3f * w(620f, 0.25f) }
                    else -> { a.rShoulder = -(10f + 8f * w(620f)); a.rElbow = -8f * w(620f, 0.25f) }
                }
                a.head = 3f * w(1240f)
            }
            Motion.EXERCISE -> when (exercisePhase(t)) {
                // 両腕を大きく横に上げ下げ
                0 -> { val k = 25f * kotlin.math.abs(w(1000f)); a.lShoulder = k; a.rShoulder = -k; a.lElbow = 8f * kotlin.math.abs(w(1000f)); a.rElbow = -a.lElbow }
                // 屈伸：膝を開いて曲げ、腕を前でそろえる
                1 -> { val d = kotlin.math.abs(w(1000f)); a.lKnee = 20f * d; a.rKnee = -20f * d; a.lHip = 8f * d; a.rHip = -8f * d; a.lElbow = -10f * d; a.rElbow = 10f * d }
                // 体を横に倒す：倒す側と反対の腕を上げる
                2 -> { val s = w(2000f); a.lShoulder = 22f * maxOf(0f, -s); a.rShoulder = -22f * maxOf(0f, s); a.head = 6f * s }
                // その場で跳ぶ：腕と脚を開いて閉じる
                else -> { val o = kotlin.math.abs(w(500f)); a.lShoulder = 20f * o; a.rShoulder = -20f * o; a.lHip = 10f * o; a.rHip = -10f * o }
            }
        }
        // 歩いている：脚を交互に出し、腕を小さく振る
        if (walking != 0) {
            val s = w(560f)
            a.lHip += 7f * s; a.rHip += 7f * s
            a.lKnee += 14f * maxOf(0f, s); a.rKnee -= 14f * maxOf(0f, -s)
            a.lShoulder += 6f * w(560f, 0.5f); a.rShoulder += 6f * w(560f, 0.5f)
        }
        // 壁の登り降り：左右の手足を交互に伸ばす
        if (climbing != 0) {
            // はしごを登る動き（1 歩ごとに左右を入れ替える）
            //  手を伸ばす：体は止めたまま、片手を上へ伸ばし（肘も伸ばす）、反対の足を次の足場へ上げる（膝を曲げる）
            //  引き上げる：体が上がるのに合わせて、伸ばした手を体へ寄せ（肩を戻して肘を曲げる＝手は壁の同じ所に残る）、
            //              上げた足は膝を伸ばして体を押し上げる。もう片方の足は体に付いていく
            //  戻す：肘・膝を楽な形に戻す
            val ph = climbPhase()
            val sg = r.climbSigns
            val leftLead = climbStep % 2 == 0
            val raise = 22f * ph.reach * (1f - ph.pull) - 6f * ph.pull * (1f - ph.settle)
            val elbow = -10f * ph.reach * (1f - ph.pull) + 16f * ph.pull * (1f - ph.settle)
            // 足：手を伸ばす間に、反対の足を太ももごと大きく上げて膝を曲げ（次の足場に掛ける）、もう片方の足は伸ばして体を支える。
            //     引き上げる間に、上げた足の膝を伸ばして体を押し上げ、支えていた足は体に引き寄せられて膝が曲がる
            val reachOnly = ph.reach * (1f - ph.pull)
            val lift = 16f * reachOnly + 4f * ph.pull * (1f - ph.settle)
            val bend = 26f * reachOnly
            val support = -6f * reachOnly
            val trailHip = 9f * ph.pull * (1f - ph.settle)
            val trailKnee = 18f * ph.pull * (1f - ph.settle)
            if (leftLead) {
                a.lShoulder += sg.lRaise * raise; a.lElbow += sg.lPull * elbow
                a.rHip += sg.rLift * lift; a.rKnee += sg.rBend * bend
                a.lHip += sg.lLift * trailHip; a.lKnee += sg.lBend * (support + trailKnee)
            } else {
                a.rShoulder += sg.rRaise * raise; a.rElbow += sg.rPull * elbow
                a.lHip += sg.lLift * lift; a.lKnee += sg.lBend * bend
                a.rHip += sg.rLift * trailHip; a.rKnee += sg.rBend * (support + trailKnee)
            }
        }
        // ポーズごとの動き
        when (pose) {
            // 縁に座っているときは足をぶらぶら
            Pose.SIT -> {
                a.lKnee += 12f * w(1800f); a.rKnee += 12f * w(1800f, 0.5f)
                a.lHip += 2f * w(3600f); a.rHip += 2f * w(3600f, 0.5f)
            }
            // 壁につかまっているときは足をゆらゆら
            Pose.CLING -> { a.lHip += 4f * w(2600f); a.rHip += 4f * w(2600f, 0.4f); a.lKnee += 5f * w(2600f, 0.2f) }
            // 落ちている：風を受けて手足が小さくはためく
            Pose.FALL -> {
                a.lShoulder += 5f * w(620f); a.rShoulder -= 5f * w(620f, 0.5f)
                a.lElbow += 4f * w(480f, 0.2f); a.rElbow -= 4f * w(480f, 0.7f)
                a.lKnee += 4f * w(820f); a.rKnee -= 4f * w(820f, 0.5f)
            }
            // スマホを読みながら小さくうなずく
            Pose.PHONE -> { a.head += 2f * w(3000f); a.lElbow += 1.5f * w(3000f); a.rElbow -= 1.5f * w(3000f) }
            // 寝転がっている：上げた足をぶらぶら、頭を小さく揺らす
            Pose.LIE -> { a.lKnee += 8f * w(1500f); a.rKnee += 8f * w(1500f, 0.5f); a.head += 2f * w(3000f) }
            Pose.IDLE -> {
                // ときどき体重を左右に移す
                a.lHip += 1.5f * w(7000f); a.rHip += 1.5f * w(7000f)
            }
            else -> Unit
        }
        // ジャンプ中は腕を広げ、膝を曲げる（「落ちる」の画像はもともと腕を広げているので控えめに）
        if (air > 0f && pose != Pose.FALL) {
            a.lShoulder += 18f * air; a.rShoulder -= 18f * air
            a.lKnee -= 12f * air; a.rKnee += 12f * air
        }
        a.clamp()
    }

    companion object {
        /** 落ち着いた動きを止めるまでの時間 */
        private const val REST_AFTER_MS = 45_000L
    }

    private fun drawEffects(canvas: Canvas, t: Float, w: Float, top: Float) {
        when (motion) {
            Motion.SLEEPY -> {
                // 右上に Zzz がふわふわ浮かぶ
                for (i in 0 until 3) {
                    val p = ((t / 2400f) + i / 3f) % 1f
                    fxPaint.color = Color.argb((255 * (1f - p)).toInt(), 120, 140, 255)
                    fxPaint.textSize = w * (0.08f + 0.05f * p)
                    canvas.drawText("Z", w * (0.68f + 0.12f * p), top * 1.6f - p * top * 1.3f + top * 0.3f, fxPaint)
                }
            }
            Motion.BUSY -> {
                // 頭上で「…」が点滅
                for (i in 0 until 3) {
                    val on = ((t / 300f).toInt() % 4) > i
                    fxPaint.color = if (on) 0xFF5E6AD2.toInt() else 0x335E6AD2
                    canvas.drawCircle(w * (0.42f + 0.08f * i), top * 0.6f, w * 0.025f, fxPaint)
                }
            }
            Motion.HOT -> {
                // 汗のしずく
                for (i in 0 until 2) {
                    val p = ((t / 900f) + i * 0.5f) % 1f
                    fxPaint.color = Color.argb((220 * (1f - p)).toInt(), 80, 170, 255)
                    val cx = w * (0.25f + 0.5f * i)
                    val cy = top * (0.4f + p * 1.2f)
                    val r = w * 0.03f
                    dropPath.reset()
                    dropPath.moveTo(cx, cy - r * 2.2f)
                    dropPath.quadTo(cx + r * 1.3f, cy, cx, cy + r)
                    dropPath.quadTo(cx - r * 1.3f, cy, cx, cy - r * 2.2f)
                    canvas.drawPath(dropPath, fxPaint)
                }
            }
            Motion.TALK -> {
                // 口元から音符のような波線
                val p = (t / 600f) % 1f
                fxPaint.color = Color.argb((255 * (1f - p)).toInt(), 255, 150, 60)
                fxPaint.textSize = w * 0.09f
                canvas.drawText("♪", w * (0.78f + 0.08f * p), top * (1.2f - p), fxPaint)
            }
            Motion.HAPPY -> {
                // ハートがふわっと上がる
                for (i in 0 until 2) {
                    val p = ((t / 1300f) + i * 0.5f) % 1f
                    fxPaint.color = Color.argb((255 * (1f - p)).toInt(), 255, 110, 150)
                    fxPaint.textSize = w * (0.09f + 0.03f * p)
                    canvas.drawText("♥", w * (0.2f + 0.6f * i) + wave(t, 900f) * w * 0.03f, top * (1.3f - p * 1.1f), fxPaint)
                }
            }
            Motion.ANNOYED -> {
                // 怒りマーク
                val pulse = 1f + 0.15f * abs(wave(t, 400f))
                fxPaint.color = Color.rgb(235, 60, 60)
                fxPaint.textSize = w * 0.13f * pulse
                canvas.drawText("💢", w * 0.78f, top * 0.95f, fxPaint)
            }
            Motion.SHY -> {
                fxPaint.color = Color.argb(200, 255, 120, 150)
                fxPaint.textSize = w * 0.09f
                canvas.drawText("///", w * 0.75f, top * 0.9f, fxPaint)
            }
            Motion.SURPRISED -> {
                fxPaint.color = Color.rgb(255, 170, 40)
                fxPaint.textSize = w * 0.16f
                canvas.drawText("!", w * 0.5f, top * 0.95f, fxPaint)
            }
            Motion.DIZZY -> {
                // 頭の上をぐるぐる回る星
                for (i in 0 until 3) {
                    val a = (t / 900f + i / 3f) * 2f * PI.toFloat()
                    fxPaint.color = Color.rgb(255, 200, 60)
                    fxPaint.textSize = w * 0.08f
                    canvas.drawText("★", w * 0.5f + kotlin.math.cos(a) * w * 0.22f, top * 0.8f + sin(a) * top * 0.25f, fxPaint)
                }
            }
            Motion.WAVE -> Unit
            Motion.CALM -> Unit
            Motion.EXERCISE -> Unit
        }
    }
}
