package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Size
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Behavioral tests for [LocalTextureBitmapHelper.cropSquareAndScalePot],
 * [decodeAndCropCapturedJpeg], and [buildCameraCaptureResolutionSelector].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalTextureBitmapHelperTest {

    @Test
    fun cropSquareAndScalePotCenterCropsLandscapeInput() {
        val source = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        val paint = Paint()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, 64f, 128f, paint)
        paint.color = Color.GREEN
        canvas.drawRect(64f, 0f, 192f, 128f, paint)
        paint.color = Color.BLUE
        canvas.drawRect(192f, 0f, 256f, 128f, paint)

        val result = LocalTextureBitmapHelper.cropSquareAndScalePot(source, rotationDegrees = 0)
        try {
            assertEquals(128, result.width)
            assertEquals(128, result.height)
            assertEquals(Bitmap.Config.ARGB_8888, result.config)
            assertFalse("Caller owns source bitmap and it must not be recycled", source.isRecycled)
            assertEquals(Color.GREEN, result.getPixel(4, 64))
            assertEquals(Color.GREEN, result.getPixel(64, 64))
            assertEquals(Color.GREEN, result.getPixel(123, 64))
        } finally {
            if (!result.isRecycled) result.recycle()
            if (!source.isRecycled) source.recycle()
        }
    }

    @Test
    fun cropSquareAndScalePotCenterCropsPortraitInput() {
        val source = Bitmap.createBitmap(128, 256, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        val paint = Paint()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, 128f, 64f, paint)
        paint.color = Color.GREEN
        canvas.drawRect(0f, 64f, 128f, 192f, paint)
        paint.color = Color.BLUE
        canvas.drawRect(0f, 192f, 128f, 256f, paint)

        val result = LocalTextureBitmapHelper.cropSquareAndScalePot(source, rotationDegrees = 0)
        try {
            assertEquals(128, result.width)
            assertEquals(128, result.height)
            assertEquals(Bitmap.Config.ARGB_8888, result.config)
            assertEquals(Color.GREEN, result.getPixel(64, 4))
            assertEquals(Color.GREEN, result.getPixel(64, 64))
            assertEquals(Color.GREEN, result.getPixel(64, 123))
        } finally {
            if (!result.isRecycled) result.recycle()
            if (!source.isRecycled) source.recycle()
        }
    }

    @Test
    fun cropSquareAndScalePotRotatesAllCardinalAngles() {
        // 128x64 landscape bitmap with a 64x64 color-coded center square surrounded by black bars.
        val source = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.BLACK)
        val paint = Paint()
        // Center square spans x in [32, 96), y in [0, 64)
        paint.color = Color.RED
        canvas.drawRect(32f, 0f, 64f, 32f, paint) // TL
        paint.color = Color.GREEN
        canvas.drawRect(64f, 0f, 96f, 32f, paint) // TR
        paint.color = Color.BLUE
        canvas.drawRect(32f, 32f, 64f, 64f, paint) // BL
        paint.color = Color.YELLOW
        canvas.drawRect(64f, 32f, 96f, 64f, paint) // BR

        data class Case(
            val degrees: Int,
            val expectedTl: Int,
            val expectedTr: Int,
            val expectedBl: Int,
            val expectedBr: Int,
        )

        val cases = listOf(
            Case(0, Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW),
            Case(90, Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN),
            Case(180, Color.YELLOW, Color.BLUE, Color.GREEN, Color.RED),
            Case(270, Color.GREEN, Color.YELLOW, Color.RED, Color.BLUE),
        )

        try {
            for (case in cases) {
                val result = LocalTextureBitmapHelper.cropSquareAndScalePot(source, rotationDegrees = case.degrees)
                try {
                    assertEquals("width for ${case.degrees}deg", 64, result.width)
                    assertEquals("height for ${case.degrees}deg", 64, result.height)
                    assertEquals("TL for ${case.degrees}deg", case.expectedTl, result.getPixel(16, 16))
                    assertEquals("TR for ${case.degrees}deg", case.expectedTr, result.getPixel(48, 16))
                    assertEquals("BL for ${case.degrees}deg", case.expectedBl, result.getPixel(16, 48))
                    assertEquals("BR for ${case.degrees}deg", case.expectedBr, result.getPixel(48, 48))
                } finally {
                    if (!result.isRecycled) result.recycle()
                }
            }
        } finally {
            if (!source.isRecycled) source.recycle()
        }
    }

    @Test
    fun cropSquareAndScalePotCapsOversizedInputAt1024PowerOfTwo() {
        val source = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val resultDefault = LocalTextureBitmapHelper.cropSquareAndScalePot(source, rotationDegrees = 90)
        val resultOverCap = LocalTextureBitmapHelper.cropSquareAndScalePot(
            source = source,
            rotationDegrees = 0,
            maxDimension = 4096,
        )
        val resultCustomCap = LocalTextureBitmapHelper.cropSquareAndScalePot(
            source = source,
            rotationDegrees = 180,
            maxDimension = 256,
        )
        try {
            assertEquals(LocalTextureRegistry.MAX_DIMENSION, resultDefault.width)
            assertEquals(LocalTextureRegistry.MAX_DIMENSION, resultDefault.height)
            assertEquals(Bitmap.Config.ARGB_8888, resultDefault.config)
            assertTrue(resultDefault.width and (resultDefault.width - 1) == 0)

            assertEquals(LocalTextureRegistry.MAX_DIMENSION, resultOverCap.width)
            assertEquals(LocalTextureRegistry.MAX_DIMENSION, resultOverCap.height)

            assertEquals(256, resultCustomCap.width)
            assertEquals(256, resultCustomCap.height)
            assertFalse(source.isRecycled)
        } finally {
            if (!resultDefault.isRecycled) resultDefault.recycle()
            if (!resultOverCap.isRecycled) resultOverCap.recycle()
            if (!resultCustomCap.isRecycled) resultCustomCap.recycle()
            if (!source.isRecycled) source.recycle()
        }
    }

    /**
     * Builds a rectangular bitmap whose outer margins are painted [Color.BLACK] and whose
     * central `side x side` square is divided into four solid quadrants:
     * - Top-Left: [Color.RED]
     * - Top-Right: [Color.GREEN]
     * - Bottom-Left: [Color.BLUE]
     * - Bottom-Right: [Color.YELLOW]
     */
    private fun createQuadrantBitmap(width: Int, height: Int): Bitmap {
        val bmp = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val side = minOf(width, height)
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        val half = side / 2f
        val paint = Paint()

        paint.color = Color.RED
        canvas.drawRect(left, top, left + half, top + half, paint)
        paint.color = Color.GREEN
        canvas.drawRect(left + half, top, left + side, top + half, paint)
        paint.color = Color.BLUE
        canvas.drawRect(left, top + half, left + half, top + side, paint)
        paint.color = Color.YELLOW
        canvas.drawRect(left + half, top + half, left + side, top + side, paint)

        return bmp
    }

    private fun compressJpeg(bitmap: Bitmap, quality: Int = 95): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out))
        return out.toByteArray()
    }

    private fun assertColorNear(expected: Int, actual: Int, tolerance: Int = 24) {
        assertTrue(
            "Expected R=${Color.red(expected)} near ${Color.red(actual)}",
            abs(Color.red(expected) - Color.red(actual)) <= tolerance,
        )
        assertTrue(
            "Expected G=${Color.green(expected)} near ${Color.green(actual)}",
            abs(Color.green(expected) - Color.green(actual)) <= tolerance,
        )
        assertTrue(
            "Expected B=${Color.blue(expected)} near ${Color.blue(actual)}",
            abs(Color.blue(expected) - Color.blue(actual)) <= tolerance,
        )
    }

    @Test
    fun cropSquareAndScalePotPreservesOrientationAcrossAllRotationsAndCropsMargins() {
        val source = createQuadrantBitmap(width = 128, height = 64)
        try {
            val cases = listOf(
                // rotationDegrees to expected (TL, TR, BL, BR)
                0 to listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW),
                90 to listOf(Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN),
                180 to listOf(Color.YELLOW, Color.BLUE, Color.GREEN, Color.RED),
                270 to listOf(Color.GREEN, Color.YELLOW, Color.RED, Color.BLUE),
            )
            for ((rotation, expected) in cases) {
                val out = LocalTextureBitmapHelper.cropSquareAndScalePot(
                    source = source,
                    rotationDegrees = rotation,
                    maxDimension = 64,
                )
                try {
                    assertEquals(64, out.width)
                    assertEquals(64, out.height)
                    assertEquals(Bitmap.Config.ARGB_8888, out.config)
                    assertNotSame(source, out)
                    assertFalse(source.isRecycled)

                    assertColorNear(expected[0], out[16, 16], tolerance = 2)
                    assertColorNear(expected[1], out[48, 16], tolerance = 2)
                    assertColorNear(expected[2], out[16, 48], tolerance = 2)
                    assertColorNear(expected[3], out[48, 48], tolerance = 2)
                } finally {
                    out.recycle()
                }
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun cropSquareAndScalePotCropsPortraitRectangleAndScalesToPowerOfTwo() {
        val portrait = createQuadrantBitmap(width = 200, height = 360)
        try {
            val (expectedDim, _) = J2kEncoder.computeTargetDimensions(
                width = 200,
                height = 200,
                maxDimension = LocalTextureRegistry.MAX_DIMENSION,
                resizeToPowerOfTwo = true,
            )
            val result = LocalTextureBitmapHelper.cropSquareAndScalePot(
                source = portrait,
                rotationDegrees = 90,
                maxDimension = LocalTextureRegistry.MAX_DIMENSION,
            )
            try {
                assertEquals(expectedDim, result.width)
                assertEquals(expectedDim, result.height)
                assertTrue("Dimension $expectedDim must be power of two", expectedDim > 0 && (expectedDim and (expectedDim - 1)) == 0)
                assertEquals(Bitmap.Config.ARGB_8888, result.config)

                val q1 = expectedDim / 4
                val q3 = (expectedDim * 3) / 4
                assertColorNear(Color.BLUE, result[q1, q1], tolerance = 4)
                assertColorNear(Color.RED, result[q3, q1], tolerance = 4)
                assertColorNear(Color.YELLOW, result[q1, q3], tolerance = 4)
                assertColorNear(Color.GREEN, result[q3, q3], tolerance = 4)
            } finally {
                result.recycle()
            }
        } finally {
            portrait.recycle()
        }
    }

    @Test
    fun cropSquareAndScalePotRespectsCustomAndClampedMaxDimension() {
        val large = createQuadrantBitmap(width = 1400, height = 1200)
        try {
            val capped512 = LocalTextureBitmapHelper.cropSquareAndScalePot(
                source = large,
                rotationDegrees = 0,
                maxDimension = 512,
            )
            try {
                assertEquals(512, capped512.width)
                assertEquals(512, capped512.height)
            } finally {
                capped512.recycle()
            }

            val clampedToRegistryMax = LocalTextureBitmapHelper.cropSquareAndScalePot(
                source = large,
                rotationDegrees = 0,
                maxDimension = 4096,
            )
            try {
                assertEquals(LocalTextureRegistry.MAX_DIMENSION, clampedToRegistryMax.width)
                assertEquals(LocalTextureRegistry.MAX_DIMENSION, clampedToRegistryMax.height)
            } finally {
                clampedToRegistryMax.recycle()
            }
        } finally {
            large.recycle()
        }
    }

    @Test
    fun decodeAndCropCapturedJpegSubsamplesOversizedJpegAndPreservesRotation() {
        val oversized = createQuadrantBitmap(width = 2400, height = 1600)
        val jpegBytes = try {
            compressJpeg(oversized)
        } finally {
            oversized.recycle()
        }

        val capped512 = decodeAndCropCapturedJpeg(
            bytes = jpegBytes,
            rotationDegrees = 90,
            maxDimension = 512,
        )
        try {
            assertEquals(512, capped512.width)
            assertEquals(512, capped512.height)
            assertEquals(Bitmap.Config.ARGB_8888, capped512.config)
            assertFalse(capped512.isRecycled)

            assertColorNear(Color.BLUE, capped512[128, 128])
            assertColorNear(Color.RED, capped512[384, 128])
            assertColorNear(Color.YELLOW, capped512[128, 384])
            assertColorNear(Color.GREEN, capped512[384, 384])
        } finally {
            capped512.recycle()
        }

        val cappedDefault = decodeAndCropCapturedJpeg(
            bytes = jpegBytes,
            rotationDegrees = 0,
        )
        try {
            assertEquals(LocalTextureRegistry.MAX_DIMENSION, cappedDefault.width)
            assertEquals(LocalTextureRegistry.MAX_DIMENSION, cappedDefault.height)
        } finally {
            cappedDefault.recycle()
        }
    }

    @Test
    fun decodeAndCropCapturedJpegRejectsEmptyAndInvalidBytes() {
        assertThrows(IllegalStateException::class.java) {
            val _ = decodeAndCropCapturedJpeg(ByteArray(0), rotationDegrees = 0)
        }
        assertThrows(IllegalStateException::class.java) {
            val _ = decodeAndCropCapturedJpeg(byteArrayOf(0x01, 0x02, 0x03, 0x04), rotationDegrees = 90)
        }
    }

    @Test
    fun buildCameraCaptureResolutionSelectorBoundsTargetSizeAndFallbackRule() {
        val defaultSelector = buildCameraCaptureResolutionSelector()
        val defaultStrategy = defaultSelector.resolutionStrategy
        assertNotNull(defaultStrategy)
        assertEquals(
            Size(LocalTextureRegistry.MAX_DIMENSION, LocalTextureRegistry.MAX_DIMENSION),
            defaultStrategy!!.boundSize,
        )
        assertEquals(
            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
            defaultStrategy.fallbackRule,
        )

        val tier512Strategy = buildCameraCaptureResolutionSelector(maxDimension = 512).resolutionStrategy
        assertNotNull(tier512Strategy)
        assertEquals(Size(512, 512), tier512Strategy!!.boundSize)
        assertEquals(
            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
            tier512Strategy.fallbackRule,
        )

        val clampedHigh = buildCameraCaptureResolutionSelector(maxDimension = 8192).resolutionStrategy
        assertEquals(
            Size(LocalTextureRegistry.MAX_DIMENSION, LocalTextureRegistry.MAX_DIMENSION),
            clampedHigh!!.boundSize,
        )

        val clampedLow = buildCameraCaptureResolutionSelector(maxDimension = 0).resolutionStrategy
        assertEquals(Size(1, 1), clampedLow!!.boundSize)
    }
}
