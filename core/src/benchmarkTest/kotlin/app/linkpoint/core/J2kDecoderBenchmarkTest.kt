package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM benchmark for [J2kDecoder.decode] (full and discard-level) and
 * [J2kDecoder.probeDimensions] on deterministic codestreams generated via [J2kEncoder.encode].
 */
class J2kDecoderBenchmarkTest {

    private fun buildDeterministicRgbaPixels(width: Int, height: Int): ByteArray {
        val pixels = ByteArray(width * height * 4)
        var offset = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val checker = if (((x shr 3) xor (y shr 3)) and 1 == 0) 210 else 45
                val r = ((x * 2 + checker) and 0xFF)
                val g = ((y * 2 + (checker ushr 1)) and 0xFF)
                val b = (((x xor y) * 3 + 32) and 0xFF)
                val a = if ((x + y) % 17 == 0) 180 else 255
                pixels[offset++] = r.toByte()
                pixels[offset++] = g.toByte()
                pixels[offset++] = b.toByte()
                pixels[offset++] = a.toByte()
            }
        }
        return pixels
    }

    @Test
    fun benchmarkPureKotlinJ2kDecodeAndProbe() {
        assertNull("Pure-JVM benchmark expects no native J2K backend", J2kDecoder.currentNativeDecoder())

        val width = 128
        val height = 128
        val srcPixels = buildDeterministicRgbaPixels(width, height)
        val encoded = J2kEncoder.encode(
            width = width,
            height = height,
            components = 4,
            pixels = srcPixels,
            options = J2kEncodeOptions(resizeToPowerOfTwo = false),
        )
        val codestream = encoded.bytes
        assertTrue("Encoded J2K codestream must be non-empty", codestream.isNotEmpty())
        assertEquals(width to height, J2kDecoder.probeDimensions(codestream))

        val fullCheck = J2kDecoder.decode(codestream, discardLevels = 0)
        assertEquals(width, fullCheck.width)
        assertEquals(height, fullCheck.height)
        assertEquals(4, fullCheck.components)

        val halfCheck = J2kDecoder.decode(codestream, discardLevels = 1)
        assertEquals(width / 2, halfCheck.width)
        assertEquals(height / 2, halfCheck.height)

        // Warmup JIT
        repeat(4) {
            val _ = J2kDecoder.decode(codestream, discardLevels = 0)
            val _ = J2kDecoder.decode(codestream, discardLevels = 1)
            repeat(100) {
                val _ = J2kDecoder.probeDimensions(codestream)
            }
        }

        val samples = 15
        val probeBatch = 500
        val fullSamplesNs = LongArray(samples)
        val discard1SamplesNs = LongArray(samples)
        val probeSamplesNs = LongArray(samples)
        var checksum = 0

        for (s in 0 until samples) {
            val t0 = System.nanoTime()
            val imgFull = J2kDecoder.decode(codestream, discardLevels = 0)
            fullSamplesNs[s] = System.nanoTime() - t0
            checksum += imgFull.data[0].toInt() and 0xFF

            val t1 = System.nanoTime()
            val imgHalf = J2kDecoder.decode(codestream, discardLevels = 1)
            discard1SamplesNs[s] = System.nanoTime() - t1
            checksum += imgHalf.data[0].toInt() and 0xFF

            val t2 = System.nanoTime()
            repeat(probeBatch) {
                val dims = J2kDecoder.probeDimensions(codestream)
                checksum += dims?.first ?: 0
            }
            probeSamplesNs[s] = System.nanoTime() - t2
        }

        assertTrue("Expected positive checksum", checksum > 0)

        BenchmarkReporter.recordNanos(
            suite = "J2kDecoderBenchmarkTest",
            metric = "decode_128x128_rgba_full",
            samplesNanos = fullSamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "J2kDecoderBenchmarkTest",
            metric = "decode_128x128_rgba_discard1",
            samplesNanos = discard1SamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "J2kDecoderBenchmarkTest",
            metric = "probe_dimensions_500_calls",
            samplesNanos = probeSamplesNs,
            unit = "ms",
        )
    }
}
