package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteOrder

class ParticleBatchBufferRingTest {
    @Test
    fun defaultRingRotatesAcrossThreeDistinctDirectNativeOrderBuffers() {
        val ring = DirectVertexBufferRing(byteCapacity = 96)

        assertEquals(DirectVertexBufferRing.DEFAULT_SLOT_COUNT, ring.slotCount)
        assertEquals(3, ring.slotCount)
        assertEquals(96, ring.byteCapacity)

        val slot0 = ring.acquire()
        val slot1 = ring.acquire()
        val slot2 = ring.acquire()

        assertNotSame(slot0, slot1)
        assertNotSame(slot1, slot2)
        assertNotSame(slot0, slot2)

        for (slot in listOf(slot0, slot1, slot2)) {
            assertTrue("Expected direct ByteBuffer", slot.isDirect)
            assertEquals(ByteOrder.nativeOrder(), slot.order())
            assertEquals(96, slot.capacity())
            assertEquals(0, slot.position())
            assertEquals(96, slot.limit())
        }
    }

    @Test
    fun ringWrapsAroundAndClearsReusedSlots() {
        val ring = DirectVertexBufferRing(byteCapacity = 32)

        val first0 = ring.acquire()
        first0.putFloat(1.5f).putFloat(2.5f)
        first0.flip()
        assertEquals(0, first0.position())
        assertEquals(8, first0.limit())

        val first1 = ring.acquire()
        val first2 = ring.acquire()

        val wrapped0 = ring.acquire()
        assertSame(first0, wrapped0)
        assertEquals(0, wrapped0.position())
        assertEquals(32, wrapped0.limit())

        val wrapped1 = ring.acquire()
        assertSame(first1, wrapped1)

        val wrapped2 = ring.acquire()
        assertSame(first2, wrapped2)
    }

    @Test
    fun duplicatedUploadSliceRemainsIsolatedDuringLaterSlotWrites() {
        val ring = DirectVertexBufferRing(byteCapacity = 48)

        val frame0 = ring.acquire()
        frame0.putFloat(10f).putFloat(20f).putFloat(30f).putInt(0x11223344)
        frame0.flip()
        val uploadSlice0 = frame0.duplicate().order(ByteOrder.nativeOrder())

        val frame1 = ring.acquire()
        frame1.putFloat(-1f).putFloat(-2f).putFloat(-3f).putInt(0x55667788)
        frame1.flip()

        val frame2 = ring.acquire()
        frame2.putFloat(99f).putFloat(98f).putFloat(97f).putInt(0x01020304)
        frame2.flip()

        assertEquals(ByteOrder.nativeOrder(), uploadSlice0.order())
        assertEquals(0, uploadSlice0.position())
        assertEquals(16, uploadSlice0.limit())
        assertEquals(10f, uploadSlice0.getFloat(), 0f)
        assertEquals(20f, uploadSlice0.getFloat(), 0f)
        assertEquals(30f, uploadSlice0.getFloat(), 0f)
        assertEquals(0x11223344, uploadSlice0.getInt())
    }

    @Test
    fun customSlotCountRotatesAndWrapsCorrectly() {
        val ring = DirectVertexBufferRing(byteCapacity = 16, slotCount = 2)

        val a = ring.acquire()
        val b = ring.acquire()
        assertNotSame(a, b)
        assertSame(a, ring.acquire())
        assertSame(b, ring.acquire())
    }

    @Test
    fun releasePreventsSubsequentAcquireAndIsIdempotent() {
        val ring = DirectVertexBufferRing(byteCapacity = 24)
        val acquired = ring.acquire()
        assertEquals(24, acquired.capacity())

        ring.release()
        ring.release()

        val error = assertThrows(IllegalStateException::class.java) {
            ring.acquire()
        }
        assertTrue(error.message.orEmpty().contains("released"))
    }

    @Test
    fun invalidConstructorArgumentsAreRejected() {
        val zeroCapacity = assertThrows(IllegalArgumentException::class.java) {
            DirectVertexBufferRing(byteCapacity = 0)
        }
        assertTrue(zeroCapacity.message.orEmpty().contains("byteCapacity"))

        val negativeCapacity = assertThrows(IllegalArgumentException::class.java) {
            DirectVertexBufferRing(byteCapacity = -64)
        }
        assertTrue(negativeCapacity.message.orEmpty().contains("byteCapacity"))

        val singleSlot = assertThrows(IllegalArgumentException::class.java) {
            DirectVertexBufferRing(byteCapacity = 64, slotCount = 1)
        }
        assertTrue(singleSlot.message.orEmpty().contains("slotCount"))

        val zeroSlots = assertThrows(IllegalArgumentException::class.java) {
            DirectVertexBufferRing(byteCapacity = 64, slotCount = 0)
        }
        assertTrue(zeroSlots.message.orEmpty().contains("slotCount"))
    }
}
