package app.linkpoint.core.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class EquirectangularStitcherTest {

    private fun buildSyntheticFaces(faceSize: Int): List<ByteArray> = List(6) { faceIdx ->
        val buf = ByteArray(faceSize * faceSize * 4)
        var dst = 0
        for (y in 0 until faceSize) {
            for (x in 0 until faceSize) {
                buf[dst++] = ((faceIdx * 40 + x * 3) and 0xFF).toByte()
                buf[dst++] = ((faceIdx * 31 + y * 5) and 0xFF).toByte()
                buf[dst++] = ((x * 7 + y * 11 + faceIdx * 17) and 0xFF).toByte()
                buf[dst++] = 0xFF.toByte()
            }
        }
        buf
    }

    @Test
    fun stitchRowsArgbMatchesReferenceStitchAndReusesSingleRowBuffer() {
        val faceSize = 32
        val outWidth = 128
        val outHeight = 64
        val faces = buildSyntheticFaces(faceSize)

        val referenceRgba = EquirectangularStitcher.stitch(faces, faceSize, outWidth, outHeight)
        val expectedArgb = IntArray(outWidth * outHeight)
        var p = 0
        for (i in expectedArgb.indices) {
            val r = referenceRgba[p++].toInt() and 0xFF
            val g = referenceRgba[p++].toInt() and 0xFF
            val b = referenceRgba[p++].toInt() and 0xFF
            val a = referenceRgba[p++].toInt() and 0xFF
            expectedArgb[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        val streamedArgb = IntArray(outWidth * outHeight)
        var firstBufferRef: IntArray? = null
        var rowCount = 0
        EquirectangularStitcher.stitchRowsArgb(faces, faceSize, outWidth, outHeight) { y, rowArgb ->
            if (firstBufferRef == null) {
                firstBufferRef = rowArgb
            } else {
                assertSame("stitchRowsArgb must reuse one row buffer across all scanlines", firstBufferRef, rowArgb)
            }
            assertEquals(outWidth, rowArgb.size)
            assertEquals(rowCount, y)
            rowArgb.copyInto(streamedArgb, destinationOffset = y * outWidth)
            rowCount++
        }

        assertEquals(outHeight, rowCount)
        assertArrayEquals(expectedArgb, streamedArgb)
    }

    @Test
    fun buildGpanoXmpReflectsConstrained1024x512Dimensions() {
        val xmp = EquirectangularStitcher.buildGpanoXmp(width = 1024, height = 512)
        assertTrue(xmp.contains("<GPano:FullPanoWidthPixels>1024</GPano:FullPanoWidthPixels>"))
        assertTrue(xmp.contains("<GPano:FullPanoHeightPixels>512</GPano:FullPanoHeightPixels>"))
        assertTrue(xmp.contains("<GPano:CroppedAreaImageWidthPixels>1024</GPano:CroppedAreaImageWidthPixels>"))
        assertTrue(xmp.contains("<GPano:CroppedAreaImageHeightPixels>512</GPano:CroppedAreaImageHeightPixels>"))
    }

    @Test
    fun buildGpanoXmpFormatsPoseHeadingDegreesWithAsciiDotUnderNonEnglishLocales() {
        val locales = listOf(
            Locale.GERMANY,
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ar-EG"),
        )
        val previous = Locale.getDefault()
        try {
            for (locale in locales) {
                Locale.setDefault(locale)
                val xmp = EquirectangularStitcher.buildGpanoXmp(width = 1024, height = 512, headingDegrees = 90.5f)
                assertTrue(
                    "Expected ASCII dot decimal for locale ${locale.toLanguageTag()}, got:\n$xmp",
                    xmp.contains("<GPano:PoseHeadingDegrees>90.5</GPano:PoseHeadingDegrees>"),
                )
            }
        } finally {
            Locale.setDefault(previous)
        }
    }
}
