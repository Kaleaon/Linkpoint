package app.linkpoint.core.parcel

import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelOverlayDecoderAndGridTest {

    private fun encodeParcelOverlayPacket(sequenceId: Int, payload: ByteArray, declaredLength: Int = payload.size): ByteArray {
        val body = WireWriter()
            .s32(sequenceId)
            .u16(declaredLength)
            .bytes(payload)
            .toByteArray()
        return PacketCodec.encode(sequence = sequenceId + 1, flags = 0, messageId = Msg.ParcelOverlay, body = body)
    }

    @Test
    fun decodesFourParcelOverlayChunksIntoComplete64x64Grid() {
        val grid = ParcelOverlayGrid()
        assertFalse(grid.isComplete)
        assertEquals(0, grid.version)

        for (chunk in 0 until ParcelOverlayGrid.CHUNK_COUNT) {
            val payload = ByteArray(ParcelOverlayGrid.CHUNK_SIZE) { i ->
                val ownership = (chunk + i) % 6
                val west = if (i % 8 == 0) ParcelOverlayFlags.FLAG_WEST_LINE else 0
                val south = if (i % 16 == 0) ParcelOverlayFlags.FLAG_SOUTH_LINE else 0
                (ownership or west or south).toByte()
            }
            val raw = encodeParcelOverlayPacket(chunk, payload)
            val pkt = PacketCodec.decode(raw)
            val decoded = Messages.parse(pkt.messageId, pkt.body)
            assertTrue("Expected Incoming.ParcelOverlay, got $decoded", decoded is Incoming.ParcelOverlay)
            val overlay = decoded as Incoming.ParcelOverlay
            assertEquals(chunk, overlay.sequenceId)
            assertEquals(ParcelOverlayGrid.CHUNK_SIZE, overlay.data.size)

            val _ = grid.applyChunk(overlay.sequenceId, overlay.data)
        }

        assertTrue(grid.isComplete)
        assertEquals(4, grid.version)

        // Spot-check cells across all 4 chunks (rows 0, 16, 32, 48).
        for (chunk in 0 until 4) {
            val cy = chunk * 16
            val cell = grid.cellAt(0, cy)
            assertEquals(chunk % 6, ParcelOverlayFlags.ownershipCode(cell))
            assertTrue(ParcelOverlayFlags.hasWestLine(cell))
            assertTrue(ParcelOverlayFlags.hasSouthLine(cell))

            val cell7 = grid.cellAt(7, cy)
            assertEquals((chunk + 7) % 6, ParcelOverlayFlags.ownershipCode(cell7))
            assertFalse(ParcelOverlayFlags.hasWestLine(cell7))
            assertFalse(ParcelOverlayFlags.hasSouthLine(cell7))
        }
    }

    @Test
    fun handlesTruncatedAndOutOfRangeSequencePayloadsSafely() {
        val grid = ParcelOverlayGrid()

        // Truncated packet with fewer than 6 bytes (missing Data length).
        val emptyPacket = PacketCodec.encode(sequence = 1, flags = 0, messageId = Msg.ParcelOverlay, body = ByteArray(2))
        val emptyPkt = PacketCodec.decode(emptyPacket)
        val decodedEmpty = Messages.parse(emptyPkt.messageId, emptyPkt.body) as Incoming.ParcelOverlay
        assertEquals(0, decodedEmpty.sequenceId)
        assertEquals(0, decodedEmpty.data.size)

        // Packet whose declared u16 length exceeds remaining bytes.
        val shortPayload = byteArrayOf(0x43, 0x81.toByte(), 0x04)
        val truncatedPacket = encodeParcelOverlayPacket(sequenceId = 1, payload = shortPayload, declaredLength = 1024)
        val truncPkt = PacketCodec.decode(truncatedPacket)
        val decodedTruncated = Messages.parse(truncPkt.messageId, truncPkt.body) as Incoming.ParcelOverlay
        assertEquals(1, decodedTruncated.sequenceId)
        assertEquals(3, decodedTruncated.data.size)
        val _ = grid.applyChunk(decodedTruncated.sequenceId, decodedTruncated.data)
        assertEquals(0x43.toByte(), grid.cellAt(0, 16))
        assertEquals(0x81.toByte(), grid.cellAt(1, 16))
        assertEquals(0x04.toByte(), grid.cellAt(2, 16))

        // Out-of-range sequence IDs (negative and varregion >= 4) must not throw or corrupt grid.
        val versionBefore = grid.version
        val oversized = ByteArray(2048) { 0xFF.toByte() }
        val _ = grid.applyChunk(-1, oversized)
        val _ = grid.applyChunk(4, oversized)
        val _ = grid.applyChunk(99, oversized)
        assertEquals(versionBefore, grid.version)

        // Oversized payload for valid chunk 0 clamps cleanly to 1024 bytes without bleeding into chunk 1.
        val _ = grid.applyChunk(0, oversized)
        assertEquals(0xFF.toByte(), grid.cellAt(63, 15))
        assertEquals(0x43.toByte(), grid.cellAt(0, 16))
    }

    @Test
    fun classifiesRestrictedParcelsAndClearsOnReset() {
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()

        assertEquals(
            BanLineKind.NONE,
            BanLineKind.classify(
                parcelFlags = ParcelFlags.USE_ACCESS_LIST,
                passPrice = 0,
                ownerId = selfId,
                selfId = selfId,
            ),
        )
        assertEquals(
            BanLineKind.NO_ENTRY_YELLOW,
            BanLineKind.classify(
                parcelFlags = ParcelFlags.USE_ACCESS_LIST,
                passPrice = 0,
                ownerId = otherId,
                selfId = selfId,
            ),
        )
        // Non-zero retained PassPrice without USE_PASS_LIST must stay NO_ENTRY_YELLOW.
        assertEquals(
            BanLineKind.NO_ENTRY_YELLOW,
            BanLineKind.classify(
                parcelFlags = ParcelFlags.USE_ACCESS_LIST,
                passPrice = 10,
                ownerId = otherId,
                selfId = selfId,
            ),
        )
        // USE_PASS_LIST with non-positive passPrice is not a purchasable pass.
        assertEquals(
            BanLineKind.NO_ENTRY_YELLOW,
            BanLineKind.classify(
                parcelFlags = ParcelFlags.USE_ACCESS_LIST or ParcelFlags.USE_PASS_LIST,
                passPrice = 0,
                ownerId = otherId,
                selfId = selfId,
            ),
        )
        assertEquals(
            BanLineKind.PAY_TO_ENTER_GREEN,
            BanLineKind.classify(
                parcelFlags = ParcelFlags.USE_ACCESS_LIST or ParcelFlags.USE_PASS_LIST,
                passPrice = 50,
                ownerId = otherId,
                selfId = selfId,
            ),
        )

        val grid = ParcelOverlayGrid()
        val bitmap = ByteArray(512)
        // Mark cell (2, 3) => bit index 3 * 64 + 2 = 194.
        val bitIdx = 3 * ParcelOverlayGrid.GRID_SIZE + 2
        bitmap[bitIdx ushr 3] = (1 shl (bitIdx and 7)).toByte()

        val _ = grid.updateRestrictedParcel(
            localId = 42,
            banLineKind = BanLineKind.NO_ENTRY_YELLOW,
            bitmap = bitmap,
        )
        assertEquals(BanLineKind.NO_ENTRY_YELLOW, grid.banKindAt(2, 3))
        assertEquals(BanLineKind.NONE, grid.banKindAt(3, 3))

        // Update via AABB fallback to pay-to-enter green.
        val _ = grid.updateRestrictedParcel(
            localId = 42,
            banLineKind = BanLineKind.PAY_TO_ENTER_GREEN,
            aabbMin = Vec3(16f, 20f, 0f),
            aabbMax = Vec3(24f, 28f, 0f),
        )
        assertEquals(BanLineKind.NONE, grid.banKindAt(2, 3))
        assertEquals(BanLineKind.PAY_TO_ENTER_GREEN, grid.banKindAt(4, 5))
        assertEquals(BanLineKind.PAY_TO_ENTER_GREEN, grid.banKindAt(5, 6))

        val _ = grid.clear()
        assertFalse(grid.isComplete)
        assertEquals(BanLineKind.NONE, grid.banKindAt(4, 5))
    }
}
