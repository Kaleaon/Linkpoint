package app.linkpoint.viewer.world

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.image.EquirectangularStitcher
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SnapshotCaptureTierAndPanoramaTest {

    @Test
    fun constrainedTierExcludesAndClampsHiRes2kWhileStandardAndHighEndKeepIt() {
        val constrainedAllowed = SnapshotCapture.allowedResolutions(DeviceTier.CONSTRAINED)
        assertFalse(constrainedAllowed.contains(SnapshotResolution.HI_RES_2K))
        assertTrue(constrainedAllowed.contains(SnapshotResolution.NATIVE))
        assertTrue(constrainedAllowed.contains(SnapshotResolution.HD_1080P))
        assertTrue(constrainedAllowed.contains(SnapshotResolution.SQUARE_1080))

        assertEquals(
            SnapshotResolution.HD_1080P,
            SnapshotCapture.clampResolutionForTier(SnapshotResolution.HI_RES_2K, DeviceTier.CONSTRAINED),
        )
        assertEquals(
            1920 to 1080,
            SnapshotCapture.computeTargetDimensions(1280, 720, SnapshotResolution.HI_RES_2K, DeviceTier.CONSTRAINED),
        )

        val src = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val framed = SnapshotCapture.frameBitmap(
            source = src,
            resolution = SnapshotResolution.HI_RES_2K,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        try {
            assertEquals(1920, framed.width)
            assertEquals(1080, framed.height)
        } finally {
            if (framed !== src && !framed.isRecycled) framed.recycle()
            if (!src.isRecycled) src.recycle()
        }

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertTrue(SnapshotCapture.allowedResolutions(tier).contains(SnapshotResolution.HI_RES_2K))
            assertEquals(
                SnapshotResolution.HI_RES_2K,
                SnapshotCapture.clampResolutionForTier(SnapshotResolution.HI_RES_2K, tier),
            )
            assertEquals(
                2048 to 2048,
                SnapshotCapture.computeTargetDimensions(1280, 720, SnapshotResolution.HI_RES_2K, tier),
            )
        }
    }

    @Test
    fun stitch360PanoramaBitmapMatchesReferenceProjectionRecyclesFacesAndPreserves1024x512GpanoXmp() = runBlocking {
        val faceSize = 32
        val outWidth = DeviceTierDefaults.CONSTRAINED.panoramaOutputWidth
        val outHeight = DeviceTierDefaults.CONSTRAINED.panoramaOutputHeight
        assertEquals(1024, outWidth)
        assertEquals(512, outHeight)

        val faceColors = intArrayOf(
            Color.rgb(220, 40, 40),
            Color.rgb(40, 220, 40),
            Color.rgb(40, 40, 220),
            Color.rgb(220, 220, 40),
            Color.rgb(220, 40, 220),
            Color.rgb(40, 220, 220),
        )
        val faceBitmaps = Array(6) { idx ->
            createBitmap(faceSize, faceSize, Bitmap.Config.ARGB_8888).apply {
                eraseColor(faceColors[idx])
            }
        }
        val expectedRgbaFaces = List(6) { idx ->
            val c = faceColors[idx]
            val r = Color.red(c).toByte()
            val g = Color.green(c).toByte()
            val b = Color.blue(c).toByte()
            val a = Color.alpha(c).toByte()
            ByteArray(faceSize * faceSize * 4).apply {
                var dst = 0
                while (dst < size) {
                    this[dst++] = r
                    this[dst++] = g
                    this[dst++] = b
                    this[dst++] = a
                }
            }
        }

        val stitched = SnapshotCapture.stitch360PanoramaBitmap(
            faces = faceBitmaps,
            outWidth = outWidth,
            outHeight = outHeight,
        )
        assertNotNull(stitched)
        val bmp = stitched!!
        try {
            // Every input face bitmap must have been recycled.
            for (idx in faceBitmaps.indices) {
                assertTrue("Face bitmap $idx must be recycled during stitching", faceBitmaps[idx].isRecycled)
            }
            assertEquals(outWidth, bmp.width)
            assertEquals(outHeight, bmp.height)

            // Verify streamed output matches reference EquirectangularStitcher.stitch.
            val refRgba = EquirectangularStitcher.stitch(expectedRgbaFaces, faceSize, outWidth, outHeight)
            val expectedPixels = IntArray(outWidth * outHeight)
            var p = 0
            for (i in expectedPixels.indices) {
                val r = refRgba[p++].toInt() and 0xFF
                val g = refRgba[p++].toInt() and 0xFF
                val b = refRgba[p++].toInt() and 0xFF
                val a = refRgba[p++].toInt() and 0xFF
                expectedPixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            val actualPixels = IntArray(outWidth * outHeight)
            bmp.getPixels(actualPixels, 0, outWidth, 0, 0, outWidth, outHeight)
            assertArrayEquals(expectedPixels, actualPixels)

            // Verify GPano XMP carries exact 1024x512 dimensions on export.
            val jpegBytes = SnapshotCapture.renderSnapshotBytes(
                bitmap = bmp,
                format = SnapshotFormat.JPEG,
                resolution = SnapshotResolution.NATIVE,
                is360Panorama = true,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertNotNull(jpegBytes)
            val ascii = String(jpegBytes!!, Charsets.ISO_8859_1)
            assertTrue(ascii.contains("<GPano:FullPanoWidthPixels>1024</GPano:FullPanoWidthPixels>"))
            assertTrue(ascii.contains("<GPano:FullPanoHeightPixels>512</GPano:FullPanoHeightPixels>"))
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}
