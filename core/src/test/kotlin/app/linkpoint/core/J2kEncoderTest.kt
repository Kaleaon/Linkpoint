package app.linkpoint.core

import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class J2kEncoderTest {

    @Test
    fun roundTripsRgbImageLosslesslyThroughJ2kDecoder() {
        val w = 32
        val h = 32
        val pixels = ByteArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 3
                pixels[i] = ((x * 8) and 0xFF).toByte()
                pixels[i + 1] = ((y * 8) and 0xFF).toByte()
                pixels[i + 2] = (((x + y) * 4) and 0xFF).toByte()
            }
        }

        val encoded = J2kEncoder.encode(w, h, 3, pixels)
        assertEquals(w, encoded.width)
        assertEquals(h, encoded.height)
        assertEquals(3, encoded.components)
        assertFalse(encoded.resized)
        assertFalse(encoded.hasAlpha)
        assertEquals(0xFF.toByte(), encoded.bytes[0])
        assertEquals(0x4F.toByte(), encoded.bytes[1])

        val decoded = J2kDecoder.decode(encoded.bytes)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertEquals(3, decoded.components)
        assertArrayEquals("Reversible 5/3 RGB round-trip must be bit-exact", pixels, decoded.data)
    }

    @Test
    fun roundTripsRgbaWithLosslessAlphaThroughJ2kDecoder() {
        val w = 64
        val h = 32
        val pixels = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 4
                pixels[i] = ((x * 4) and 0xFF).toByte()
                pixels[i + 1] = ((y * 7) and 0xFF).toByte()
                pixels[i + 2] = (255 - ((x * 3) and 0xFF)).toByte()
                pixels[i + 3] = if ((x + y) % 3 == 0) {
                    0
                } else if ((x + y) % 3 == 1) {
                    128.toByte()
                } else {
                    255.toByte()
                }
            }
        }

        val encoded = J2kEncoder.encode(w, h, 4, pixels)
        assertTrue(encoded.hasAlpha)
        assertFalse(encoded.resized)

        val decoded = J2kDecoder.decode(encoded.bytes)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertEquals(4, decoded.components)
        assertArrayEquals("RGBA + alpha channel must round-trip losslessly", pixels, decoded.data)
    }

    @Test
    fun roundTripsGrayscaleAndSolidImages() {
        val w = 16
        val h = 16
        val solid = ByteArray(w * h) { 128.toByte() }
        val encoded = J2kEncoder.encode(w, h, 1, solid)
        val decoded = J2kDecoder.decode(encoded.bytes)
        assertEquals(1, decoded.components)
        assertArrayEquals(solid, decoded.data)
    }

    @Test
    fun resizesNonPowerOfTwoAndEnforces1024MaxDimension() {
        val srcW = 300
        val srcH = 200
        val pixels = ByteArray(srcW * srcH * 3) { (it % 251).toByte() }

        val encoded = J2kEncoder.encode(srcW, srcH, 3, pixels, J2kEncodeOptions(maxDimension = 1024, resizeToPowerOfTwo = true))
        assertTrue(encoded.resized)
        assertEquals(256, encoded.width)
        assertEquals(256, encoded.height)
        val decoded = J2kDecoder.decode(encoded.bytes)
        assertEquals(256, decoded.width)
        assertEquals(256, decoded.height)

        val (clampedW, clampedH) = J2kEncoder.computeTargetDimensions(2048, 1536, maxDimension = 1024, resizeToPowerOfTwo = true)
        assertEquals(1024, clampedW)
        assertEquals(1024, clampedH)
    }
}
