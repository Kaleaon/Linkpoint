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

    @Test
    fun portraitPresetsAndCustomResolutionRespectDeviceTierBounds() {
        assertEquals(
            1080 to 1350,
            SnapshotCapture.computeTargetDimensions(1920, 1080, SnapshotResolution.PORTRAIT_4_5, DeviceTier.CONSTRAINED),
        )
        assertEquals(
            1080 to 1920,
            SnapshotCapture.computeTargetDimensions(1920, 1080, SnapshotResolution.VERTICAL_9_16, DeviceTier.CONSTRAINED),
        )
        assertTrue(SnapshotCapture.allowedResolutions(DeviceTier.CONSTRAINED).contains(SnapshotResolution.PORTRAIT_4_5))
        assertTrue(SnapshotCapture.allowedResolutions(DeviceTier.CONSTRAINED).contains(SnapshotResolution.VERTICAL_9_16))
        assertTrue(SnapshotCapture.allowedResolutions(DeviceTier.CONSTRAINED).contains(SnapshotResolution.CUSTOM))

        // Constrained tier clamps custom dimensions to [64, 1920]
        assertEquals(
            1920 to 1920,
            SnapshotCapture.computeTargetDimensions(
                srcWidth = 1280,
                srcHeight = 720,
                resolution = SnapshotResolution.CUSTOM,
                deviceTier = DeviceTier.CONSTRAINED,
                customSize = CustomSnapshotSize(width = 3840, height = 2400, lockAspectRatio = false),
            ),
        )
        assertEquals(
            64 to 64,
            SnapshotCapture.computeTargetDimensions(
                srcWidth = 1280,
                srcHeight = 720,
                resolution = SnapshotResolution.CUSTOM,
                deviceTier = DeviceTier.CONSTRAINED,
                customSize = CustomSnapshotSize(width = 0, height = -50, lockAspectRatio = false),
            ),
        )

        // Standard and High-End tiers allow up to 4096 px per axis
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertEquals(
                4096 to 2304,
                SnapshotCapture.computeTargetDimensions(
                    srcWidth = 1280,
                    srcHeight = 720,
                    resolution = SnapshotResolution.CUSTOM,
                    deviceTier = tier,
                    customSize = CustomSnapshotSize(width = 6000, height = 2304, lockAspectRatio = false),
                ),
            )
        }
    }

    @Test
    fun constrainCustomDimensionLocksAspectRatioSwapsOrientationAndScalesJ2k() {
        val initial = CustomSnapshotSize(width = 1440, height = 1800, lockAspectRatio = true)

        // Width edit with aspect lock keeps 4:5 ratio
        val resizedW = SnapshotCapture.constrainCustomDimension(
            current = initial,
            editedWidth = 800,
            deviceTier = DeviceTier.STANDARD,
        )
        assertEquals(800, resizedW.width)
        assertEquals(1000, resizedW.height)
        assertTrue(resizedW.lockAspectRatio)

        // Height edit with aspect lock keeps 4:5 ratio
        val resizedH = SnapshotCapture.constrainCustomDimension(
            current = initial,
            editedHeight = 2000,
            deviceTier = DeviceTier.STANDARD,
        )
        assertEquals(1600, resizedH.width)
        assertEquals(2000, resizedH.height)

        // Constrained tier clamps locked edits to 1920 max
        val clampedConstrained = SnapshotCapture.constrainCustomDimension(
            current = initial,
            editedWidth = 2400,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(1920, clampedConstrained.width)
        assertEquals(1920, clampedConstrained.height)

        // Unlocked edit changes only the edited axis
        val unlocked = SnapshotCapture.constrainCustomDimension(
            current = initial.copy(lockAspectRatio = false),
            editedWidth = 1200,
            deviceTier = DeviceTier.STANDARD,
        )
        assertEquals(1200, unlocked.width)
        assertEquals(1800, unlocked.height)
        assertFalse(unlocked.lockAspectRatio)

        // Swap orientation transposes width and height
        val swapped = SnapshotCapture.swapCustomOrientation(initial, DeviceTier.STANDARD)
        assertEquals(1800, swapped.width)
        assertEquals(1440, swapped.height)

        // Power-of-two J2K upload dimensions preserve orientation within 1024
        assertEquals(
            1024 to 1024,
            SnapshotCapture.computeJ2kUploadDimensions(
                srcWidth = 1920,
                srcHeight = 1080,
                resolution = SnapshotResolution.CUSTOM,
                deviceTier = DeviceTier.STANDARD,
                customSize = initial,
            ),
        )
        assertEquals(
            512 to 1024,
            SnapshotCapture.computeJ2kUploadDimensions(
                srcWidth = 1920,
                srcHeight = 1080,
                resolution = SnapshotResolution.VERTICAL_9_16,
                deviceTier = DeviceTier.STANDARD,
            ),
        )
    }
}
