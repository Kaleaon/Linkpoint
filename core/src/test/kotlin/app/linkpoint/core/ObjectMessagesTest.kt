package app.linkpoint.core

import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.PARAMS_RENDER_MATERIAL
import app.linkpoint.core.scene.parseRenderMaterialParams
import app.linkpoint.core.scene.renderMaterialPayload
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Byte-exact encoding of the object-edit builders (message_template.msg:
 * ObjectAdd Medium 1, ObjectExtraParams Low 99, ObjectDelete Low 89 — all
 * Zerocoded). These builders are what the live 0x80 probe drives; the layout
 * is pinned here so a field-order slip fails in the unit suite, not on the grid.
 */
class ObjectMessagesTest {
    private val agent = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val session = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
    private val nullUuid = UUID(0, 0)

    @Test fun objectAddDefaultsAreTheBuildFloatersBox() {
        val out = Messages.objectAdd(agent, session, rayEndX = 130f, rayEndY = 128f, rayEndZ = 25f)
        assertEquals(Msg.ObjectAdd, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(nullUuid, r.uuid()) // GroupID
        assertEquals(9, r.u8()) // PCode: prim
        assertEquals(3, r.u8()) // Material: wood
        assertEquals(0L, r.u32()) // AddFlags
        assertEquals(16, r.u8()) // PathCurve: straight
        assertEquals(0, r.u8()) // ProfileCurve: square
        assertEquals(0, r.u16()) // PathBegin
        assertEquals(100, r.u16()) // PathEnd: full
        assertEquals(100, r.u8()) // PathScaleX
        assertEquals(100, r.u8()) // PathScaleY
        assertEquals(0, r.u8()) // PathShearX
        assertEquals(0, r.u8()) // PathShearY
        assertEquals(0, r.u8()) // PathTwist
        assertEquals(0, r.u8()) // PathTwistBegin
        assertEquals(0, r.u8()) // PathRadiusOffset
        assertEquals(0, r.u8()) // PathTaperX
        assertEquals(0, r.u8()) // PathTaperY
        assertEquals(67, r.u8()) // PathRevolutions: ~1.0 in 0.015 quanta
        assertEquals(0, r.u8()) // PathSkew
        assertEquals(0, r.u16()) // ProfileBegin
        assertEquals(100, r.u16()) // ProfileEnd: full
        assertEquals(0, r.u16()) // ProfileHollow
        assertEquals(1, r.u8()) // BypassRaycast
        assertEquals(0f, r.f32(), 0f)
        assertEquals(0f, r.f32(), 0f)
        assertEquals(0f, r.f32(), 0f) // RayStart
        assertEquals(130f, r.f32(), 0f)
        assertEquals(128f, r.f32(), 0f)
        assertEquals(25f, r.f32(), 0f) // RayEnd
        assertEquals(nullUuid, r.uuid()) // RayTargetID
        assertEquals(0, r.u8()) // RayEndIsIntersection
        assertEquals(0.5f, r.f32(), 0f)
        assertEquals(0.5f, r.f32(), 0f)
        assertEquals(0.5f, r.f32(), 0f) // Scale
        assertEquals(0f, r.f32(), 0f)
        assertEquals(0f, r.f32(), 0f)
        assertEquals(0f, r.f32(), 0f) // Rotation
        assertEquals(0, r.u8()) // State
        assertEquals(0, r.remaining)
    }

    @Test fun objectExtraParamsCarriesTheRenderMaterialPayload() {
        val material = UUID.fromString("12345678-1234-4123-8123-123456789abc")
        val payload = renderMaterialPayload(listOf(material, material))
        assertEquals(listOf(material, material), parseRenderMaterialParams(payload)) // encoder/decoder round-trip
        val out = Messages.objectExtraParams(agent, session, 42L, PARAMS_RENDER_MATERIAL, true, payload)
        assertEquals(Msg.ObjectExtraParams, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(1, r.u8()) // one ObjectData block
        assertEquals(42L, r.u32()) // ObjectLocalID
        assertEquals(0x80, r.u16()) // ParamType: PARAMS_RENDER_MATERIAL
        assertTrue(r.bool()) // ParamInUse
        assertEquals(payload.size.toLong(), r.u32()) // ParamSize
        assertEquals(payload.size, r.u8()) // ParamData Variable 1 length
        assertArrayEquals(payload, r.bytes(payload.size))
        assertEquals(0, r.remaining)
    }

    @Test fun objectDeleteListsLocalIds() {
        val out = Messages.objectDelete(agent, session, listOf(7L, 8L))
        assertEquals(Msg.ObjectDelete, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertFalse(r.bool()) // Force
        assertEquals(2, r.u8())
        assertEquals(7L, r.u32())
        assertEquals(8L, r.u32())
        assertEquals(0, r.remaining)
    }
}
