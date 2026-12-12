package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.mascot.Glb
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GlbTest {
    private fun glb(json: String): ByteArray {
        var j = json.toByteArray()
        while (j.size % 4 != 0) j += ' '.code.toByte()
        val b = ByteBuffer.allocate(20 + j.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46546C67).putInt(2).putInt(20 + j.size).putInt(j.size).putInt(0x4E4F534A).put(j)
        return b.array()
    }

    @Test fun vrm1() {
        val bytes = glb("""{"asset":{"version":"2.0"},"nodes":[{"name":"Hips"},{"name":"UpperArm_L"},{"name":"LowerArm_L"}],
            "extensions":{"VRMC_vrm":{"humanoid":{"humanBones":{"hips":{"node":0},"leftUpperArm":{"node":1},"leftLowerArm":{"node":2}}}}}}""")
        assertTrue(Glb.isGlb(bytes))
        val info = Glb.info(bytes)
        assertEquals(1, info.vrm)
        assertEquals("UpperArm_L", info.bones["leftUpperArm"])
        assertTrue(info.facesPlusZ)
    }

    @Test fun vrm0() {
        val info = Glb.info(JSONObject("""{"nodes":[{"name":"J_Bip_L_UpperArm"}],"extensions":{"VRM":{"humanoid":{"humanBones":[{"bone":"leftUpperArm","node":0}]}}}}"""))
        assertEquals(0, info.vrm)
        assertEquals("J_Bip_L_UpperArm", info.bones["leftUpperArm"])
        assertFalse(info.facesPlusZ)
    }

    @Test fun plainGltf() {
        val info = Glb.info(glb("""{"asset":{"version":"2.0"}}"""))
        assertEquals(null, info.vrm)
        assertTrue(info.bones.isEmpty())
    }

    @Test fun notGlb() {
        assertFalse(Glb.isGlb("{\"asset\":{}}".toByteArray()))
    }

    @Test fun forRendering() {
        val src = glb("""{"asset":{"version":"2.0"},"images":[{"mimeType":"image/png","bufferView":0}],"extensionsUsed":["KHR_materials_unlit","VRMC_materials_mtoon","KHR_texture_transform"],
            "materials":[{"pbrMetallicRoughness":{"metallicFactor":1,"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0,0],"scale":[1,1]}}}},
            "extensions":{"KHR_materials_unlit":{},"VRMC_materials_mtoon":{}}},
            {"pbrMetallicRoughness":{"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0.5,0],"scale":[1,1]}}}}}]}""")
        val out = Glb.forRendering(src)
        val j = Glb.json(out)
        val m0 = j.getJSONArray("materials").getJSONObject(0)
        assertFalse(m0.has("extensions"))
        assertEquals(0.2, m0.getJSONObject("pbrMetallicRoughness").getDouble("metallicFactor"), 1e-9)
        assertFalse(m0.getJSONObject("pbrMetallicRoughness").getJSONObject("baseColorTexture").has("extensions"))
        // 初期値でない変換は残す
        assertTrue(j.getJSONArray("materials").getJSONObject(1).getJSONObject("pbrMetallicRoughness").getJSONObject("baseColorTexture").has("extensions"))
        assertEquals(listOf("KHR_texture_transform"), (0 until j.getJSONArray("extensionsUsed").length()).map { j.getJSONArray("extensionsUsed").getString(it) })
        assertFalse(String(out, Charsets.UTF_8).contains("\\/"))
        assertEquals(0, out.size % 4)
        assertEquals(out.size, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getInt(8))
    }
}
