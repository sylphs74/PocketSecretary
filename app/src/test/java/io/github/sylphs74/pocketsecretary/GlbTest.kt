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
}
