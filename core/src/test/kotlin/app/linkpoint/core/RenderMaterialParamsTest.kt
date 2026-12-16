package app.linkpoint.core

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.scene.PARAMS_RENDER_MATERIAL
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.parseRenderMaterialParams
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Per-face base material ids (design §6, step 3b): the LLRenderMaterialParams
 * payload (U32 count + one UUID per face) carried as ExtraParams type 0x80 in
 * ObjectUpdate, and the override → base asset → sDefault resolve it feeds.
 */
class RenderMaterialParamsTest {
    private val idA = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val idB = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val nullId = UUID(0, 0)

    private fun payload(vararg ids: UUID): ByteArray {
        val w = WireWriter().u8(ids.size)
        ids.forEachIndexed { idx, id -> w.u8(idx).uuid(id) }
        return w.toByteArray()
    }

    @Test fun renderMaterialParamTypeIs0x80() {
        // Pinned official viewer cf58687, indra/llprimitive/llprimitive.h:100–113
        // (anonymous enum in LLNetworkData). 0x50 is PARAMS_RESERVED, server-side.
        assertEquals(0x80, PARAMS_RENDER_MATERIAL)
    }

    @Test fun parsesCountPlusUuidsInFaceOrder() {
        val ids = parseRenderMaterialParams(payload(idA, nullId, idB))
        assertEquals(listOf(idA, nullId, idB), ids)
    }

    @Test fun parsesSparseFaceIndicesWithNullPadding() {
        val sparse = WireWriter().u8(2).u8(0).uuid(idA).u8(2).uuid(idB).toByteArray()
        assertEquals(listOf(idA, nullId, idB), parseRenderMaterialParams(sparse))
    }

    @Test fun parsesZeroFaces() {
        assertTrue(parseRenderMaterialParams(payload()).isEmpty())
    }

    @Test fun truncatedPayloadThrows() {
        assertThrows(IllegalArgumentException::class.java) { parseRenderMaterialParams(ByteArray(0)) }
        val short = payload(idA, idB).copyOf(payload(idA, idB).size - 5)
        assertThrows(IllegalArgumentException::class.java) { parseRenderMaterialParams(short) }
        // Count claims more entries than the bytes hold.
        val lying = WireWriter().u8(3).u8(0).uuid(idA).toByteArray()
        assertThrows(IllegalArgumentException::class.java) { parseRenderMaterialParams(lying) }
    }

    @Test fun fullAndCompressedUpdatesCarryMaterialIds() {
        val ids = listOf(idA, nullId, idB)
        val spec = ObjectSpec(
            77,
            fullId = UUID(5, 77),
            position = app.linkpoint.core.scene.Vec3(10f, 20f, 30f),
            materialIds = ids,
        )
        for ((id, body) in listOf(Msg.ObjectUpdate to ObjectPackets.full(spec), Msg.ObjectUpdateCompressed to ObjectPackets.compressed(spec))) {
            val o = (ObjectDecoder.decode(id, body).single() as ObjectChange.Full).obj
            assertEquals(ids, o.materialIds)
        }
    }

    @Test fun sculptAndMaterialIdsRideTogether() {
        val spec = ObjectSpec(
            78,
            fullId = UUID(5, 78),
            position = app.linkpoint.core.scene.Vec3(1f, 2f, 3f),
            sculpt = UUID(8, 8) to 5,
            materialIds = listOf(idB),
        )
        val o = (ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec)).single() as ObjectChange.Full).obj
        assertEquals(UUID(8, 8), o.sculpt!!.assetId)
        assertEquals(listOf(idB), o.materialIds)
    }

    @Test fun objectsWithoutTheBlockHaveNoMaterialIds() {
        val spec = ObjectSpec(79, fullId = UUID(5, 79), position = app.linkpoint.core.scene.Vec3(0f, 0f, 0f))
        val o = (ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec)).single() as ObjectChange.Full).obj
        assertTrue(o.materialIds.isEmpty())
    }

    @Test fun resolvePrefersBaseAssetOverSDefault() {
        val json = """{"materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.5,0.25,0.125,1.0],"metallicFactor":0.2,"roughnessFactor":0.8}}]}"""
        val base = GltfMaterial.parseGltf(json)
        val resolved = ResolvedPbr.resolve(base, null)
        assertEquals(0.2f, resolved.metallic, 0.001f)
        assertEquals(0.8f, resolved.roughness, 0.001f)
        assertArrayEquals(floatArrayOf(0.5f, 0.25f, 0.125f, 1f), resolved.baseColor, 0.001f)
    }

    @Test fun resolveOverrideBeatsBaseAsset() {
        val json = """{"materials":[{"pbrMetallicRoughness":{"metallicFactor":0.2,"roughnessFactor":0.8}}]}"""
        val base = GltfMaterial.parseGltf(json)
        val override = MaterialOverride(metallicFactor = 0.9f)
        val resolved = ResolvedPbr.resolve(base, override)
        assertEquals(0.9f, resolved.metallic, 0.001f)
        assertEquals(0.8f, resolved.roughness, 0.001f) // untouched field still comes from the base asset
    }
}
