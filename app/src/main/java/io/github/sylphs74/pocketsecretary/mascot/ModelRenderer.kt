package io.github.sylphs74.pocketsecretary.mascot

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChainFlags
import com.google.android.filament.Texture
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 3D モデル（VRM・GLB）を、正面から見た全身の画像（背景は透明）にする。
 * 描くのは Filament（画面には出さず、裏で 1 枚だけ描いて読み取る）。VRM なら腕を下ろした姿勢にする（T ポーズのままにしない）。
 * できた画像は、ふつうの画像と同じように「元画像・全身画像」として使い、ほかのポーズは AI で作る。
 */
object ModelRenderer {
    private val thread by lazy { HandlerThread("model-render").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var initialized = false

    /** 全身の画像（width×height、まわりに少し余白）。 */
    suspend fun render(bytes: ByteArray, width: Int = 768, height: Int = 1152): Bitmap {
        val info = Glb.info(bytes) // 形式がおかしければここで止める
        // 大きめに描いてから、写っている所だけを切り出して収める（T ポーズの横幅で引いて描くため）
        val raw: Bitmap = suspendCancellableCoroutine { cont ->
            handler.post {
                try {
                    renderOnThread(bytes, info, 1024, 1536) { bmp, err ->
                        if (err != null) cont.resumeWithException(err) else cont.resume(bmp!!)
                    }
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(IOException("3D モデルを描けませんでした: ${t.message}", t))
                }
            }
        }
        return fit(raw, width, height).also { if (it !== raw) raw.recycle() }
    }

    /** 透明でない所だけを切り出し、width×height の真ん中・下寄せに収める。 */
    private fun fit(src: Bitmap, w: Int, h: Int): Bitmap {
        val pw = src.width
        val ph = src.height
        val px = IntArray(pw * ph)
        src.getPixels(px, 0, pw, 0, 0, pw, ph)
        var l = pw; var t = ph; var r = -1; var b = -1
        for (y in 0 until ph) for (x in 0 until pw) {
            if ((px[y * pw + x] ushr 24) > 8) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
        }
        if (r < l || b < t) throw IOException("3D モデルが何も写りませんでした（モデルの向きや大きさを確かめてください）")
        val cw = r - l + 1
        val ch = b - t + 1
        val scale = minOf((w * 0.9f) / cw, (h * 0.94f) / ch)
        val dw = (cw * scale).toInt().coerceAtLeast(1)
        val dh = (ch * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val dst = android.graphics.Rect((w - dw) / 2, h - dh - (h * 0.03f).toInt(), (w - dw) / 2 + dw, h - (h * 0.03f).toInt())
        canvas.drawBitmap(src, android.graphics.Rect(l, t, r + 1, b + 1), dst, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun renderOnThread(bytes: ByteArray, info: GlbInfo, w: Int, h: Int, done: (Bitmap?, Throwable?) -> Unit) {
        if (!initialized) {
            Gltfio.init()
            initialized = true
        }
        val engine = Engine.create()
        val renderer = engine.createRenderer()
        val scene = engine.createScene()
        val view = engine.createView()
        val camera = engine.createCamera(EntityManager.get().create())
        val swap = engine.createSwapChain(w, h, SwapChainFlags.CONFIG_TRANSPARENT or SwapChainFlags.CONFIG_READABLE)
        val provider = UbershaderProvider(engine)
        val loader = AssetLoader(engine, provider, EntityManager.get())
        val resources = ResourceLoader(engine)
        val sun = EntityManager.get().create()
        var light: IndirectLight? = null
        var grading: ColorGrading? = null
        val buffer = ByteBuffer.allocateDirect(w * h * 4)

        fun cleanup(asset: com.google.android.filament.gltfio.FilamentAsset?) {
            runCatching {
                asset?.let { scene.removeEntities(it.entities); loader.destroyAsset(it) }
                engine.lightManager.destroy(sun)
                EntityManager.get().destroy(sun)
                light?.let { engine.destroyIndirectLight(it) }
                grading?.let { engine.destroyColorGrading(it) }
                resources.destroy()
                loader.destroy()
                provider.destroyMaterials()
                provider.destroy()
                engine.destroyCameraComponent(camera.entity)
                EntityManager.get().destroy(camera.entity)
                engine.destroyView(view)
                engine.destroyScene(scene)
                engine.destroyRenderer(renderer)
                engine.destroySwapChain(swap)
                engine.destroy()
            }
        }

        val src = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        src.put(bytes)
        // Android 12〜13 には ByteBuffer.flip() の戻り値が ByteBuffer の版が無いので、Buffer として呼ぶ
        (src as java.nio.Buffer).flip()
        val asset = loader.createAsset(src)
        if (asset == null) {
            cleanup(null)
            done(null, IOException("3D モデルを読み込めませんでした"))
            return
        }
        try {
            resources.loadResources(asset)
            asset.releaseSourceData()
            scene.addEntities(asset.entities)

            // 腕を下ろす（VRM の T ポーズ → 自然に立った姿勢）
            if (info.vrm != null) lowerArms(engine, asset, info)
            asset.instance.animator.updateBoneMatrices()

            // 光：まわりから柔らかく＋正面の少し上から
            light = IndirectLight.Builder().irradiance(1, floatArrayOf(1f, 1f, 1f)).intensity(38_000f).build(engine)
            scene.setIndirectLight(light)
            val dz = if (info.facesPlusZ) -1f else 1f
            LightManager.Builder(LightManager.Type.DIRECTIONAL).color(1f, 1f, 1f).intensity(70_000f)
                .direction(0.2f, -0.5f, dz).castShadows(false).build(engine, sun)
            scene.addEntity(sun)

            // カメラ：正面から、全身がちょうど収まるように（遠近のない正投影）
            val box = asset.boundingBox
            val c = box.center
            val e = box.halfExtent
            val aspect = w.toDouble() / h
            var halfH = e[1] * 1.06
            var halfW = halfH * aspect
            if (e[0] * 1.06 > halfW) { halfW = e[0] * 1.06; halfH = halfW / aspect }
            val dist = (e[2] * 4f + 2f).toDouble()
            val zSign = if (info.facesPlusZ) 1.0 else -1.0
            camera.lookAt(c[0].toDouble(), c[1].toDouble(), c[2] + zSign * dist, c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), 0.0, 1.0, 0.0)
            camera.setProjection(Camera.Projection.ORTHO, -halfW, halfW, -halfH, halfH, 0.01, dist * 3)

            view.setScene(scene)
            view.setCamera(camera)
            view.setViewport(Viewport(0, 0, w, h))
            view.setBlendMode(View.BlendMode.TRANSLUCENT)
            grading = ColorGrading.Builder().toneMapper(ToneMapper.Linear()).build(engine)
            view.setColorGrading(grading)
            // Filament は前のフレームの GPU 処理が終わっていないとフレームを飛ばす（beginFrame が false）ので、
            // 毎回 GPU の完了を待ち、飛ばされたら待ってからやり直す
            fun begin(): Boolean {
                repeat(40) {
                    if (renderer.beginFrame(swap, System.nanoTime())) return true
                    engine.flushAndWait()
                    Thread.sleep(25)
                }
                return false
            }
            fun clear(v: Double) = renderer.setClearOptions(Renderer.ClearOptions().apply { clear = true; clearColor = doubleArrayOf(v, v, v, 1.0) })
            /** 1 枚描いて buf に読み取る（読み終わると onRead）。 */
            fun shot(buf: ByteBuffer, onRead: () -> Unit) {
                if (!begin()) throw IOException("描画を始められませんでした（端末の GPU が応答しません）")
                renderer.render(view)
                renderer.readPixels(0, 0, w, h, Texture.PixelBufferDescriptor(buf, Texture.Format.RGBA, Texture.Type.UBYTE, 1, 0, 0, w, handler) { onRead() })
                renderer.endFrame()
                engine.flushAndWait()
            }

            // テクスチャの準備のため数回描いておく
            clear(0.0)
            repeat(3) {
                if (begin()) {
                    renderer.render(view)
                    renderer.endFrame()
                }
                engine.flushAndWait()
            }

            // 読み取った画素の上下の向きは端末（GPU の方式）で違うので、モデルを画面の上の端に寄せて 1 枚描き、
            // 写った側を上として向きを決める
            val probe = ByteBuffer.allocateDirect(w * h * 4)
            camera.setProjection(Camera.Projection.ORTHO, -halfW, halfW, -halfH * 7, halfH, 0.01, dist * 3)
            shot(probe) {}
            camera.setProjection(Camera.Projection.ORTHO, -halfW, halfW, -halfH, halfH, 0.01, dist * 3)

            // 黒と白の背景で 1 枚ずつ描き、その差から透明度を求める（素材によっては透明度を正しく書かないため）
            val onBlack = ByteBuffer.allocateDirect(w * h * 4)
            clear(0.0)
            shot(onBlack) {}
            clear(1.0)
            shot(buffer) {
                val result = runCatching { toBitmap(onBlack, buffer, w, h, bottomUp = contentAtEnd(probe, w, h)) }
                cleanup(asset)
                done(result.getOrNull(), result.exceptionOrNull())
            }
        } catch (t: Throwable) {
            cleanup(asset)
            throw t
        }
    }

    /** 上腕を体の横へ下ろす（肩から 70° ほど）。腕が +X・-X のどちらに伸びているかを見て回す向きを決める。 */
    private fun lowerArms(engine: Engine, asset: com.google.android.filament.gltfio.FilamentAsset, info: GlbInfo) {
        val tm = engine.transformManager
        for ((upper, lower) in listOf("leftUpperArm" to "leftLowerArm", "rightUpperArm" to "rightLowerArm")) {
            val upperName = info.bones[upper] ?: continue
            val lowerName = info.bones[lower] ?: continue
            val ue = asset.getEntitiesByName(upperName).firstOrNull() ?: continue
            val le = asset.getEntitiesByName(lowerName).firstOrNull() ?: continue
            val ui = tm.getInstance(ue)
            val li = tm.getInstance(le)
            if (ui == 0 || li == 0) continue
            val uw = tm.getWorldTransform(ui, null as FloatArray?)
            val lw = tm.getWorldTransform(li, null as FloatArray?)
            val dx = lw[12] - uw[12]
            if (kotlin.math.abs(dx) < 1e-4f) continue
            // 腕が +X に伸びていれば Z 軸まわりに -70°、-X なら +70°（下へ向ける）
            val angle = if (dx > 0) -70f else 70f
            val local = tm.getTransform(ui, null as FloatArray?)
            val rot = FloatArray(16)
            android.opengl.Matrix.setRotateM(rot, 0, angle, 0f, 0f, 1f)
            // 上腕を、肩の位置のまま世界の Z 軸まわりに回す：
            // 世界の回転を Rb（上腕の世界の変換の回転の部分）とすると、新しいローカル = ローカル × Rb⁻¹ × R × Rb
            val world = uw.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f }
            val inv = FloatArray(16)
            android.opengl.Matrix.invertM(inv, 0, world, 0)
            val tmp = FloatArray(16)
            val r2 = FloatArray(16)
            android.opengl.Matrix.multiplyMM(tmp, 0, rot, 0, world, 0)
            android.opengl.Matrix.multiplyMM(r2, 0, inv, 0, tmp, 0)
            val out = FloatArray(16)
            android.opengl.Matrix.multiplyMM(out, 0, local, 0, r2, 0)
            tm.setTransform(ui, out)
        }
    }

    /**
     * 向きを調べる 1 枚（モデルを画面の上の端に寄せたもの）で、モデルが写っているのがバッファの後ろ（下から上の順）か。
     * 背景は黒なので、黒でない画素の行の平均で判断する。
     */
    private fun contentAtEnd(buf: ByteBuffer, w: Int, h: Int): Boolean {
        val px = ByteArray(w * h * 4)
        buf.rewind()
        buf.get(px)
        var sum = 0L
        var n = 0L
        for (y in 0 until h) {
            var row = 0
            var x = 0
            while (x < w) {
                val i = (y * w + x) * 4
                if ((px[i].toInt() and 0xFF) + (px[i + 1].toInt() and 0xFF) + (px[i + 2].toInt() and 0xFF) > 24) row++
                x += 2
            }
            sum += row.toLong() * y
            n += row
        }
        // 何も写っていなければ OpenGL と同じ下から上の順とみなす
        return n == 0L || sum / n >= h / 2
    }

    /**
     * 黒い背景と白い背景で描いた 2 枚から、透明度付きの Bitmap を作る。
     * 白 − 黒 の差が大きいほど透けている（差 0 = 不透明、差 255 = 背景だけ）。色は黒い背景の方（＝乗算済みの色）を使う。
     */
    private fun toBitmap(onBlack: ByteBuffer, onWhite: ByteBuffer, w: Int, h: Int, bottomUp: Boolean): Bitmap {
        val b = ByteArray(w * h * 4)
        val wt = ByteArray(w * h * 4)
        onBlack.rewind(); onBlack.get(b)
        onWhite.rewind(); onWhite.get(wt)
        val out = ByteArray(b.size)
        val row = w * 4
        for (y in 0 until h) {
            val sy = if (bottomUp) h - 1 - y else y
            for (x in 0 until w) {
                val i = sy * row + x * 4
                val o = y * row + x * 4
                var d = 0
                for (c in 0..2) d = maxOf(d, (wt[i + c].toInt() and 0xFF) - (b[i + c].toInt() and 0xFF))
                val a = (255 - d).coerceIn(0, 255)
                for (c in 0..2) out[o + c] = minOf(b[i + c].toInt() and 0xFF, a).toByte()
                out[o + 3] = a.toByte()
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(out))
        return bmp
    }
}
