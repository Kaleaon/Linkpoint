package app.linkpoint.core.scene

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class HoverTextAndColorTest {

    @Test
    fun `decodes 4-byte RGBA textColor in both ObjectUpdate and ObjectUpdateCompressed`() {
        val goldArgb = 0xE6FFC640.toInt() // R=0xFF, G=0xC6, B=0x40, A=0xE6
        val spec = ObjectSpec(
            localId = 101L,
            fullId = UUID(1L, 101L),
            position = Vec3(10f, 20f, 30f),
            text = "Cyber Jacket · L\$250\nTap to buy",
            textColorArgb = goldArgb,
        )

        val fullObj = (ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec)).single() as ObjectChange.Full).obj
        val compObj = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(spec)).single() as ObjectChange.Full).obj

        for (obj in listOf(fullObj, compObj)) {
            assertEquals("Cyber Jacket · L\$250\nTap to buy", obj.text)
            assertEquals(goldArgb, obj.textColor)
            assertTrue(obj.hasVisibleHoverText)
        }
    }

    @Test
    fun `suppresses zero-alpha textColor in both full and compressed packets`() {
        val transparentCyan = 0x002FD9F4 // A=0x00, R=0x2F, G=0xD9, B=0xF4
        val spec = ObjectSpec(
            localId = 102L,
            fullId = UUID(1L, 102L),
            position = Vec3(5f, 5f, 25f),
            text = "Invisible hover text",
            textColorArgb = transparentCyan,
        )

        val fullObj = (ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec)).single() as ObjectChange.Full).obj
        val compObj = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(spec)).single() as ObjectChange.Full).obj

        for (obj in listOf(fullObj, compObj)) {
            assertEquals("Invisible hover text", obj.text)
            assertEquals(transparentCyan, obj.textColor)
            assertFalse("Zero-alpha text must not be considered visible", obj.hasVisibleHoverText)
        }
    }

    @Test
    fun `SceneStore hoverTextIds indexes visible text, filters water markers and zero alpha, and preserves color across motion`() {
        val store = SceneStore()
        val cyanArgb = 0xFF2FD9F4.toInt()

        val vendor = ObjectSpec(
            localId = 201L,
            fullId = UUID(2L, 201L),
            position = Vec3(12f, 14f, 22f),
            text = "DJ Nova Tip Jar\nTotal: L\$1,450",
            textColorArgb = cyanArgb,
        )
        val zeroAlpha = ObjectSpec(
            localId = 202L,
            fullId = UUID(2L, 202L),
            position = Vec3(15f, 14f, 22f),
            text = "Hidden",
            textColorArgb = 0x00FFFFFF,
        )
        val waterMarker = ObjectSpec(
            localId = 203L,
            fullId = UUID(2L, 203L),
            position = Vec3(18f, 14f, 22f),
            text = WaterPrim.MARKER.toString(),
            textColorArgb = SimObject.DEFAULT_TEXT_COLOR,
        )
        val blankText = ObjectSpec(
            localId = 204L,
            fullId = UUID(2L, 204L),
            position = Vec3(20f, 14f, 22f),
            text = "   \n  ",
            textColorArgb = SimObject.DEFAULT_TEXT_COLOR,
        )

        store.process(Received(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(vendor)))
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(zeroAlpha)))
        store.process(Received(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(waterMarker)))
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(blankText)))

        val indexed = store.hoverTextObjects()
        assertEquals(listOf(201L), indexed.map { it.localId })
        assertEquals(cyanArgb, indexed.single().textColor)

        // Motion update must preserve text and textColor as well as hoverTextIds membership.
        store.process(Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(201L, Vec3(13f, 15f, 23f))))
        val afterMotion = store.get(201L)!!
        assertEquals("DJ Nova Tip Jar\nTotal: L\$1,450", afterMotion.text)
        assertEquals(cyanArgb, afterMotion.textColor)
        assertEquals(listOf(201L), store.hoverTextObjects().map { it.localId })

        // Updating the object with empty text removes it from hoverTextIds.
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(localId = 201L, fullId = UUID(2L, 201L), position = Vec3(13f, 15f, 23f), text = ""))))
        assertTrue(store.hoverTextObjects().isEmpty())

        // Re-inserting and killing also removes from hoverTextIds.
        store.process(Received(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(vendor)))
        assertEquals(1, store.hoverTextObjects().size)
        store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(201L))))
        assertTrue(store.hoverTextObjects().isEmpty())
    }
}
