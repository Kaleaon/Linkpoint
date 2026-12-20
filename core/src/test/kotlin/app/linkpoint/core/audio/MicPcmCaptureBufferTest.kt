package app.linkpoint.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MicPcmCaptureBufferTest {

    private fun sineChunk(sampleCount: Int, freqHz: Double = 440.0, sampleRateHz: Int = 44_100): ShortArray = ShortArray(sampleCount) { i ->
        val t = i.toDouble() / sampleRateHz.toDouble()
        (sin(2.0 * PI * freqHz * t) * 16_000.0).toInt().toShort()
    }

    @Test
    fun `enforces strict 30 second cap at 44_1 kHz mono`() {
        val buffer = MicPcmCaptureBuffer()
        assertEquals(44_100 * 30, buffer.maxSamples)
        assertFalse(buffer.isFull)
        assertEquals(30f, buffer.remainingSec, 0.001f)

        // Feed 35 seconds of audio in 1-second chunks; buffer must clamp at exactly 30.0s.
        val oneSecChunk = sineChunk(44_100)
        var totalAccepted = 0
        repeat(35) {
            totalAccepted += buffer.append(oneSecChunk)
        }
        assertEquals(44_100 * 30, totalAccepted)
        assertEquals(44_100 * 30, buffer.sampleCount)
        assertEquals(30.0f, buffer.durationSec, 0.001f)
        assertEquals(0.0f, buffer.remainingSec, 0.001f)
        assertTrue(buffer.isFull)
        assertEquals(0, buffer.append(oneSecChunk))
    }

    @Test
    fun `toWavBytes produces valid 44_1 kHz mono RIFF WAVE accepted by WavPcmParser`() {
        val buffer = MicPcmCaptureBuffer()
        val chunk = sineChunk(44_100) // 1.0 second
        assertEquals(44_100, buffer.append(chunk))

        val wavBytes = buffer.toWavBytes()
        assertEquals(44 + 44_100 * 2, wavBytes.size)
        val parsed = WavPcmParser.parseAndNormalizeForSecondLife(wavBytes)
        assertEquals(1, parsed.sourceChannels)
        assertEquals(44_100, parsed.sourceSampleRateHz)
        assertEquals(16, parsed.sourceBitsPerSample)
        assertEquals(1.0f, parsed.durationSec, 0.01f)
        assertEquals(44_100, parsed.pcm16Mono44100.size)
    }

    @Test
    fun `computeNormalizedLevel distinguishes silence from loud tone`() {
        val silence = ShortArray(1024)
        val loud = sineChunk(1024)
        assertEquals(0f, MicPcmCaptureBuffer.computeNormalizedLevel(silence), 0.0001f)
        val loudLevel = MicPcmCaptureBuffer.computeNormalizedLevel(loud)
        assertTrue("Expected loud tone level > 0.3, got $loudLevel", loudLevel > 0.3f)
        assertTrue("Expected loud tone level <= 1.0, got $loudLevel", loudLevel <= 1.0f)
    }
}
