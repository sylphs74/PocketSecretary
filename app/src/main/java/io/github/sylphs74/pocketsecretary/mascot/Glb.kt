package io.github.sylphs74.pocketsecretary.mascot

import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GLB（バイナリの glTF）・VRM の中身のうち、ポーズを付けるのに要る所だけを読む。
 * VRM は glTF に人型の骨の対応（どのノードが左上腕か など）を足したもの。
 */
data class GlbInfo(
    /** VRM の版（0 = VRM 0.x、1 = VRM 1.0、null = ただの glTF）。 */
    val vrm: Int?,
    /** 人型の骨の名前（leftUpperArm など）→ ノードの名前。 */
    val bones: Map<String, String>,
    /** モデルの正面が +Z 向きか（VRM 0.x だけ -Z 向き）。 */
    val facesPlusZ: Boolean,
)

object Glb {
    private const val MAGIC = 0x46546C67 // "glTF"
    private const val JSON_CHUNK = 0x4E4F534A // "JSON"

    fun isGlb(bytes: ByteArray): Boolean =
        bytes.size >= 20 && ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == MAGIC

    /** GLB の JSON の部分。 */
    fun json(bytes: ByteArray): JSONObject {
        if (!isGlb(bytes)) throw IOException("GLB・VRM のファイルではありません（.gltf は、バイナリをまとめた .glb にしてください）")
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = b.getInt(4)
        if (version != 2) throw IOException("glTF $version には対応していません（glTF 2.0 のみ）")
        val len = b.getInt(12)
        val type = b.getInt(16)
        if (type != JSON_CHUNK || len <= 0 || 20 + len > bytes.size) throw IOException("GLB の形式が正しくありません")
        return JSONObject(String(bytes, 20, len, Charsets.UTF_8))
    }

    fun info(bytes: ByteArray): GlbInfo = info(json(bytes))

    fun info(root: JSONObject): GlbInfo {
        val nodes = root.optJSONArray("nodes")
        fun nodeName(i: Int): String? = nodes?.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }
        val ext = root.optJSONObject("extensions")
        val bones = LinkedHashMap<String, String>()
        // VRM 1.0：extensions.VRMC_vrm.humanoid.humanBones.{骨}.node
        ext?.optJSONObject("VRMC_vrm")?.optJSONObject("humanoid")?.optJSONObject("humanBones")?.let { hb ->
            hb.keys().forEach { k -> nodeName(hb.optJSONObject(k)?.optInt("node", -1) ?: -1)?.let { bones[k] = it } }
            return GlbInfo(1, bones, facesPlusZ = true)
        }
        // VRM 0.x：extensions.VRM.humanoid.humanBones[{ bone, node }]
        ext?.optJSONObject("VRM")?.optJSONObject("humanoid")?.optJSONArray("humanBones")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                nodeName(o.optInt("node", -1))?.let { bones[o.optString("bone")] = it }
            }
            return GlbInfo(0, bones, facesPlusZ = false)
        }
        return GlbInfo(null, emptyMap(), facesPlusZ = true)
    }

    /**
     * 描画用に素材を単純にした GLB を作る（形とテクスチャはそのまま）。
     * - 光を受けない素材（KHR_materials_unlit・VRM の MToon）は、描画エンジンによっては何も描かれないので、ふつうの素材にする
     * - 金属の素材は、まわりの景色の映り込みが無いと真っ黒になるので、金属らしさを抑える
     * - 何もしないテクスチャの変換（KHR_texture_transform の初期値）は外す
     */
    fun forRendering(bytes: ByteArray): ByteArray {
        val root = json(bytes)
        val materials = root.optJSONArray("materials") ?: return bytes
        for (i in 0 until materials.length()) {
            val m = materials.optJSONObject(i) ?: continue
            m.optJSONObject("extensions")?.let { ext ->
                ext.remove("KHR_materials_unlit")
                ext.remove("VRMC_materials_mtoon")
                if (ext.length() == 0) m.remove("extensions")
            }
            val pbr = m.optJSONObject("pbrMetallicRoughness") ?: JSONObject().also { m.put("pbrMetallicRoughness", it) }
            pbr.put("metallicFactor", minOf(pbr.optDouble("metallicFactor", 1.0), 0.2))
            for (key in listOf("baseColorTexture", "metallicRoughnessTexture")) pbr.optJSONObject(key)?.let(::dropIdentityTransform)
            for (key in listOf("normalTexture", "occlusionTexture", "emissiveTexture")) m.optJSONObject(key)?.let(::dropIdentityTransform)
        }
        for (key in listOf("extensionsUsed", "extensionsRequired")) {
            val arr = root.optJSONArray(key) ?: continue
            val kept = org.json.JSONArray()
            for (i in 0 until arr.length()) {
                val name = arr.optString(i)
                if (name != "KHR_materials_unlit" && name != "VRMC_materials_mtoon") kept.put(name)
            }
            root.put(key, kept)
        }
        return withJson(bytes, root)
    }

    private fun dropIdentityTransform(tex: JSONObject) {
        val ext = tex.optJSONObject("extensions") ?: return
        val t = ext.optJSONObject("KHR_texture_transform") ?: return
        val off = t.optJSONArray("offset")
        val scale = t.optJSONArray("scale")
        val identity = (off == null || (off.optDouble(0, 0.0) == 0.0 && off.optDouble(1, 0.0) == 0.0)) &&
            (scale == null || (scale.optDouble(0, 1.0) == 1.0 && scale.optDouble(1, 1.0) == 1.0)) &&
            t.optDouble("rotation", 0.0) == 0.0 && !t.has("texCoord")
        if (!identity) return
        ext.remove("KHR_texture_transform")
        if (ext.length() == 0) tex.remove("extensions")
    }

    /** JSON の部分だけを差し替えた GLB（バイナリの部分はそのまま）。 */
    private fun withJson(bytes: ByteArray, root: JSONObject): ByteArray {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val oldLen = b.getInt(12)
        val rest = bytes.copyOfRange(20 + oldLen, bytes.size) // BIN チャンク（ヘッダー付き）
        // Android の org.json は「/」を「\/」と書くが、描画エンジンの glTF 読み込み（cgltf）は文字列のエスケープを戻さずに比べるため、
        // "image\/png" が画像の種類として認識されずテクスチャが真っ黒になる。元の「/」に戻す
        var json = root.toString().replace("\\/", "/").toByteArray(Charsets.UTF_8)
        val pad = (4 - json.size % 4) % 4
        if (pad > 0) json += ByteArray(pad) { ' '.code.toByte() }
        val total = 12 + 8 + json.size + rest.size
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(MAGIC).putInt(2).putInt(total)
        out.putInt(json.size).putInt(JSON_CHUNK).put(json)
        out.put(rest)
        return out.array()
    }
}
