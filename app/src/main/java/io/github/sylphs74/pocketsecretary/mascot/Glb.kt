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
}
