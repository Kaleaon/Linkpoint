package app.linkpoint.core

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class OutfitAndMultiHudTest {
    @Test
    fun inventoryItemResolvesClassicAndBomWearableSlots() {
        val tattoo =
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = UUID.randomUUID(),
                name = "Dragon Sleeve",
                assetType = 5,
                invType = 18,
                description = "",
                assetId = UUID.randomUUID(),
                flags = 14,
            )
        assertEquals(WearableType.TATTOO, tattoo.wearableType)
        assertTrue(tattoo.wearableType!!.isBomLayer)

        val universal = tattoo.copy(flags = 16)
        assertEquals(WearableType.UNIVERSAL, universal.wearableType)
        assertTrue(universal.wearableType!!.isBomLayer)

        val shape = tattoo.copy(assetType = 13, flags = 0)
        assertEquals(WearableType.SHAPE, shape.wearableType)
        assertTrue(shape.wearableType!!.isBodyPart)
        assertFalse(shape.wearableType!!.isBomLayer)

        val attachment = tattoo.copy(assetType = 6, flags = 0)
        assertNull(attachment.wearableType)
    }

    @Test
    fun linkInventoryItemAndWearableMessagesEncodeCorrectly() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        val oldItemId = UUID.randomUUID()

        val linkOut =
            Messages.linkInventoryItem(
                agentId = agentId,
                sessionId = sessionId,
                folderId = folderId,
                oldItemId = oldItemId,
                assetType = 5,
                invType = 18,
                name = "Bom Tattoo Link",
                description = "Layer 1",
            )
        assertEquals(Msg.LinkInventoryItem, linkOut.id)
        val r = WireReader(linkOut.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(0L, r.u32()) // CallbackID
        assertEquals(folderId, r.uuid())
        r.uuid() // TransactionID
        assertEquals(oldItemId, r.uuid())
        assertEquals(5, r.u8())
        assertEquals(18, r.u8())
        assertEquals("Bom Tattoo Link", r.str1())
        assertEquals("Layer 1", r.str1())

        val reqWear = Messages.agentWearablesRequest(agentId, sessionId)
        assertEquals(Msg.AgentWearablesRequest, reqWear.id)

        val cached = Messages.agentCachedTexture(agentId, sessionId, serialNum = 9, wearables = listOf(14 to oldItemId))
        assertEquals(Msg.AgentCachedTexture, cached.id)
    }

    @Test
    fun agentWearablesUpdateEncodesAndDecodesRoundTrip() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val shapeItem = UUID.randomUUID()
        val shapeAsset = UUID.randomUUID()
        val jacketItem = UUID.randomUUID()
        val jacketAsset = UUID.randomUUID()

        val body =
            app.linkpoint.core.net
                .WireWriter()
                .uuid(agentId)
                .uuid(sessionId)
                .u32(42L)
                .u8(2)
                .uuid(shapeItem)
                .uuid(shapeAsset)
                .u8(WearableType.SHAPE.code)
                .uuid(jacketItem)
                .uuid(jacketAsset)
                .u8(WearableType.JACKET.code)
                .toByteArray()

        val decoded = Messages.parse(Msg.AgentWearablesUpdate, body)
        assertTrue(decoded is app.linkpoint.core.net.Incoming.AgentWearablesUpdate)
        val update = decoded as app.linkpoint.core.net.Incoming.AgentWearablesUpdate
        assertEquals(agentId, update.agentId)
        assertEquals(sessionId, update.sessionId)
        assertEquals(42L, update.serialNum)
        assertEquals(2, update.wearables.size)
        assertEquals(shapeItem, update.wearables[0].itemId)
        assertEquals(shapeAsset, update.wearables[0].assetId)
        assertEquals(WearableType.SHAPE, update.wearables[0].wearableType)
        assertEquals(jacketItem, update.wearables[1].itemId)
        assertEquals(jacketAsset, update.wearables[1].assetId)
        assertEquals(WearableType.JACKET, update.wearables[1].wearableType)
    }

    @Test
    fun mandatoryBodyPartsAreIdentifiedCorrectly() {
        assertTrue(WearableType.SHAPE.isMandatoryBodyPart)
        assertTrue(WearableType.SKIN.isMandatoryBodyPart)
        assertTrue(WearableType.HAIR.isMandatoryBodyPart)
        assertTrue(WearableType.EYES.isMandatoryBodyPart)
        assertFalse(WearableType.SHIRT.isMandatoryBodyPart)
        assertFalse(WearableType.JACKET.isMandatoryBodyPart)
        assertFalse(WearableType.TATTOO.isMandatoryBodyPart)
        assertFalse(WearableType.UNIVERSAL.isMandatoryBodyPart)
    }
}
