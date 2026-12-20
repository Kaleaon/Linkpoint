package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteOrder

class GpuFaceDynamicBufferRingTest {
    @Test
    fun ringAllocatesLazilyOnFirstAcquire() {
        val lazyRing = LazyDirectVertexBufferRing()

        assertEquals(DirectVertexBufferRing.DEFAULT_SLOT_COUNT, lazyRing.slotCount)
        assertEquals(3, lazyRing.slotCount)
        assertFalse(lazyRing.isAllocated)
        assertEquals(0, lazyRing.byteCapacity)

        val first = lazyRing.acquire(byteCount = 84)
        assertTrue(lazyRing.isAllocated)
        assertEquals(84, lazyRing.byteCapacity)
        assertTrue("Expected direct ByteBuffer", first.isDirect)
        assertEquals(ByteOrder.nativeOrder(), first.order())
        assertEquals(0, first.position())
        assertEquals(84, first.limit())
        assertEquals(84, first.capacity())
    }

    @Test
    fun defaultRingRotatesAcrossThreeDistinctDirectNativeOrderBuffersAndWraps() {
        val lazyRing = LazyDirectVertexBufferRing()

        val slot0 = lazyRing.acquire(byteCount = 56)
        val slot1 = lazyRing.acquire(byteCount = 56)
        val slot2 = lazyRing.acquire(byteCount = 56)

        assertNotSame(slot0, slot1)
        assertNotSame(slot1, slot2)
        assertNotSame(slot0, slot2)

        for (slot in listOf(slot0, slot1, slot2)) {
            assertTrue("Expected direct ByteBuffer", slot.isDirect)
            assertEquals(ByteOrder.nativeOrder(), slot.order())
            assertEquals(56, slot.capacity())
            assertEquals(0, slot.position())
            assertEquals(56, slot.limit())
        }

        slot0.putFloat(1.5f).putFloat(2.5f)
        slot0.flip()
        assertEquals(8, slot0.limit())

        val wrapped0 = lazyRing.acquire(byteCount = 56)
        assertSame(slot0, wrapped0)
        assertEquals(0, wrapped0.position())
        assertEquals(56, wrapped0.limit())

        assertSame(slot1, lazyRing.acquire(byteCount = 56))
        assertSame(slot2, lazyRing.acquire(byteCount = 56))
    }

    @Test
    fun frameNSliceRemainsIsolatedAcrossFrameNPlus1AndFrameNPlus2Writes() {
        val lazyRing = LazyDirectVertexBufferRing()

        val frame0 = lazyRing.acquire(byteCount = 28)
        frame0.putFloat(10f).putFloat(20f).putFloat(30f).putInt(0x11223344)
        frame0.rewind()
        val uploadSlice0 = frame0.duplicate().order(ByteOrder.nativeOrder())

        val frame1 = lazyRing.acquire(byteCount = 28)
        frame1.putFloat(-1f).putFloat(-2f).putFloat(-3f).putInt(0x55667788)

        val frame2 = lazyRing.acquire(byteCount = 28)
        frame2.putFloat(99f).putFloat(98f).putFloat(97f).putInt(0x01020304)

        assertEquals(ByteOrder.nativeOrder(), uploadSlice0.order())
        assertEquals(0, uploadSlice0.position())
        assertEquals(28, uploadSlice0.limit())
        assertEquals(10f, uploadSlice0.getFloat(), 0f)
        assertEquals(20f, uploadSlice0.getFloat(), 0f)
        assertEquals(30f, uploadSlice0.getFloat(), 0f)
        assertEquals(0x11223344, uploadSlice0.getInt())
    }

    @Test
    fun growingCapacityAllocatesFreshRingAndPreservesPreviousSlices() {
        val lazyRing = LazyDirectVertexBufferRing()

        val oldSlot0 = lazyRing.acquire(byteCount = 28)
        oldSlot0.putFloat(4f).putFloat(5f).putFloat(6f).putInt(0x0A0B0C0D)
        oldSlot0.rewind()
        val oldSlice0 = oldSlot0.duplicate().order(ByteOrder.nativeOrder())

        val grownSlot0 = lazyRing.acquire(byteCount = 112)
        grownSlot0.putFloat(-9f).putFloat(-8f).putFloat(-7f).putInt(0x7F6E5D4C)

        assertEquals(112, lazyRing.byteCapacity)
        assertNotSame(oldSlot0, grownSlot0)
        assertEquals(112, grownSlot0.capacity())
        assertEquals(112, grownSlot0.limit())

        val grownSlot1 = lazyRing.acquire(byteCount = 112)
        val grownSlot2 = lazyRing.acquire(byteCount = 112)
        assertNotSame(grownSlot0, grownSlot1)
        assertNotSame(grownSlot1, grownSlot2)
        assertNotSame(grownSlot0, grownSlot2)
        assertSame(grownSlot0, lazyRing.acquire(byteCount = 112))

        // Previous ring's duplicated slice remains completely intact for Filament.
        assertEquals(0, oldSlice0.position())
        assertEquals(28, oldSlice0.limit())
        assertEquals(4f, oldSlice0.getFloat(), 0f)
        assertEquals(5f, oldSlice0.getFloat(), 0f)
        assertEquals(6f, oldSlice0.getFloat(), 0f)
        assertEquals(0x0A0B0C0D, oldSlice0.getInt())
    }

    @Test
    fun smallerByteCountReusesExistingRingAndClampsLimit() {
        val lazyRing = LazyDirectVertexBufferRing()

        val full0 = lazyRing.acquire(byteCount = 112)
        val smaller1 = lazyRing.acquire(byteCount = 28)
        val smaller2 = lazyRing.acquire(byteCount = 56)

        assertEquals(112, lazyRing.byteCapacity)
        assertEquals(112, smaller1.capacity())
        assertEquals(0, smaller1.position())
        assertEquals(28, smaller1.limit())
        assertEquals(112, smaller2.capacity())
        assertEquals(0, smaller2.position())
        assertEquals(56, smaller2.limit())

        // Wrapping back to slot 0 and slot 1 restores full capacity when requested again.
        val wrapped0 = lazyRing.acquire(byteCount = 28)
        assertSame(full0, wrapped0)
        assertEquals(0, wrapped0.position())
        assertEquals(28, wrapped0.limit())

        val wrapped1 = lazyRing.acquire(byteCount = 112)
        assertSame(smaller1, wrapped1)
        assertEquals(0, wrapped1.position())
        assertEquals(112, wrapped1.limit())
    }

    @Test
    fun customSlotCountRotatesAndWrapsCorrectly() {
        val lazyRing = LazyDirectVertexBufferRing(slotCount = 4)

        val slots = List(4) { lazyRing.acquire(byteCount = 32) }
        for (i in slots.indices) {
            for (j in i + 1 until slots.size) {
                assertNotSame(slots[i], slots[j])
            }
        }
        assertSame(slots[0], lazyRing.acquire(byteCount = 32))
    }

    @Test
    fun releaseClearsRingIsIdempotentAndAllowsFreshLazyReallocation() {
        val lazyRing = LazyDirectVertexBufferRing()

        // Releasing before any allocation is a safe no-op.
        lazyRing.release()
        assertFalse(lazyRing.isAllocated)
        assertEquals(0, lazyRing.byteCapacity)

        val beforeRelease = lazyRing.acquire(byteCount = 64)
        assertTrue(lazyRing.isAllocated)
        assertEquals(64, lazyRing.byteCapacity)

        lazyRing.release()
        lazyRing.release()
        assertFalse(lazyRing.isAllocated)
        assertEquals(0, lazyRing.byteCapacity)

        val afterRelease = lazyRing.acquire(byteCount = 32)
        assertTrue(lazyRing.isAllocated)
        assertEquals(32, lazyRing.byteCapacity)
        assertNotSame(beforeRelease, afterRelease)
        assertEquals(32, afterRelease.capacity())
        assertEquals(32, afterRelease.limit())
    }

    @Test
    fun invalidArgumentsAreRejected() {
        val singleSlot = assertThrows(IllegalArgumentException::class.java) {
            LazyDirectVertexBufferRing(slotCount = 1)
        }
        assertTrue(singleSlot.message.orEmpty().contains("slotCount"))

        val zeroSlots = assertThrows(IllegalArgumentException::class.java) {
            LazyDirectVertexBufferRing(slotCount = 0)
        }
        assertTrue(zeroSlots.message.orEmpty().contains("slotCount"))

        val lazyRing = LazyDirectVertexBufferRing()
        val zeroBytes = assertThrows(IllegalArgumentException::class.java) {
            lazyRing.acquire(byteCount = 0)
        }
        assertTrue(zeroBytes.message.orEmpty().contains("byteCount"))
        assertFalse(lazyRing.isAllocated)

        val negativeBytes = assertThrows(IllegalArgumentException::class.java) {
            lazyRing.acquire(byteCount = -28)
        }
        assertTrue(negativeBytes.message.orEmpty().contains("byteCount"))
        assertFalse(lazyRing.isAllocated)
    }
}
