package app.linkpoint.viewer.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VoiceCaptionPcmRingBufferTest {

    @Test
    fun writeAndReadPreservesFifoOrderAcrossWrapAround() {
        val ring = VoiceCaptionPcmRingBuffer(capacityBytes = 16)
        val first = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        assertEquals(10, ring.write(first))
        assertEquals(10, ring.availableBytes)

        val out1 = ByteArray(6)
        assertEquals(6, ring.read(out1, timeoutMs = 10L))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), out1)
        assertEquals(4, ring.availableBytes)

        // Writing 10 more bytes wraps past capacityBytes (16).
        val second = byteArrayOf(11, 12, 13, 14, 15, 16, 17, 18, 19, 20)
        assertEquals(10, ring.write(second))
        assertEquals(14, ring.availableBytes)
        assertEquals(0L, ring.droppedBytes)

        val out2 = ByteArray(14)
        assertEquals(14, ring.read(out2, timeoutMs = 10L))
        assertArrayEquals(
            byteArrayOf(7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20),
            out2,
        )
        assertEquals(0, ring.availableBytes)
    }

    @Test
    fun overflowDropsOldestBytesWithoutBlocking() {
        val ring = VoiceCaptionPcmRingBuffer(capacityBytes = 8)
        assertEquals(6, ring.write(byteArrayOf(1, 2, 3, 4, 5, 6)))
        assertEquals(6, ring.write(byteArrayOf(7, 8, 9, 10, 11, 12)))

        assertEquals(8, ring.availableBytes)
        assertEquals(4L, ring.droppedBytes)

        val out = ByteArray(8)
        assertEquals(8, ring.read(out, timeoutMs = 10L))
        assertArrayEquals(byteArrayOf(5, 6, 7, 8, 9, 10, 11, 12), out)
    }

    @Test
    fun writePcm16DownmixesStereoAndResamples48kHzTo16kHzWithoutMutatingBuffer() {
        val ring = VoiceCaptionPcmRingBuffer(capacityBytes = 4096)
        val frames48k = 480 // 10 ms at 48 kHz -> 160 frames (320 bytes) at 16 kHz mono
        val buf = ByteBuffer.allocate(frames48k * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames48k) {
            // Left = 1000, Right = 3000 -> mono average = 2000
            buf.putShort(1000)
            buf.putShort(3000)
        }
        buf.flip()
        val initialPos = buf.position()
        val initialLimit = buf.limit()

        val written = ring.writePcm16(
            audioData = buf,
            bitsPerSample = 16,
            sampleRate = 48_000,
            channelCount = 2,
            numberOfFrames = frames48k,
        )

        assertEquals(160 * 2, written)
        assertEquals(initialPos, buf.position())
        assertEquals(initialLimit, buf.limit())

        val out = ByteArray(written)
        assertEquals(written, ring.read(out, timeoutMs = 10L))
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 160) {
            assertEquals(2000.toShort(), outBuf.short)
        }
    }

    @Test
    fun closeWakesBlockedReaderAndResetReopensBuffer() {
        val ring = VoiceCaptionPcmRingBuffer(capacityBytes = 32)
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val readResult = AtomicInteger(99)

        val reader = Thread {
            started.countDown()
            readResult.set(ring.read(ByteArray(16), timeoutMs = 5_000L))
            finished.countDown()
        }
        reader.start()
        assertTrue(started.await(1, TimeUnit.SECONDS))

        ring.close()
        assertTrue(finished.await(1, TimeUnit.SECONDS))
        assertEquals(-1, readResult.get())
        assertTrue(ring.isClosed)
        assertEquals(0, ring.write(byteArrayOf(1, 2, 3, 4)))

        ring.reset()
        assertFalse(ring.isClosed)
        assertEquals(4, ring.write(byteArrayOf(1, 2, 3, 4)))
        assertEquals(4, ring.availableBytes)
    }
}
