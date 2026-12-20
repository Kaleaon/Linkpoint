package app.linkpoint.viewer.lens

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.FaceAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualLensBitmapResolverTest {
    private val sampleTextureId: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")

    private fun pixelRgba(
        bitmap: Bitmap,
        x: Int,
        y: Int,
    ): List<Int> {
        val buf = ByteBuffer.allocate(bitmap.width * bitmap.height * 4)
        bitmap.copyPixelsToBuffer(buf)
        val bytes = buf.array()
        val o = (y * bitmap.width + x) * 4
        return listOf(
            bytes[o].toInt() and 0xFF,
            bytes[o + 1].toInt() and 0xFF,
            bytes[o + 2].toInt() and 0xFF,
            bytes[o + 3].toInt() and 0xFF,
        )
    }

    private fun standardFace(
        textureId: UUID = sampleTextureId,
        repeatU: Float = 1f,
        repeatV: Float = 1f,
        offsetU: Float = 0f,
        offsetV: Float = 0f,
        rotation: Float = 0f,
        texGen: Int = FaceAppearance.TEX_GEN_DEFAULT,
        hasMedia: Boolean = false,
    ): FaceAppearance = FaceAppearance(
        textureId = textureId,
        color = floatArrayOf(1f, 1f, 1f, 1f),
        repeatU = repeatU,
        repeatV = repeatV,
        glow = 0f,
        offsetU = offsetU,
        offsetV = offsetV,
        rotation = rotation,
        texGen = texGen,
        hasMedia = hasMedia,
    )

    @Test
    fun evaluatePrimFaceForTextureRead_allowsStandardTexturedFace() {
        val reason = VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace())
        assertEquals(VisualLensFallbackReason.NONE, reason)
    }

    @Test
    fun evaluatePrimFaceForTextureRead_fallsBackForMissingBlankMediaAndNonStandardUv() {
        assertEquals(
            VisualLensFallbackReason.NO_TEXTURE_ENTRY,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(null),
        )
        assertEquals(
            VisualLensFallbackReason.SHARED_MEDIA_FACE,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(hasMedia = true)),
        )
        assertEquals(
            VisualLensFallbackReason.BLANK_OR_NULL_TEXTURE,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(textureId = FaceAppearance.NULL_ID)),
        )
        assertEquals(
            VisualLensFallbackReason.BLANK_OR_NULL_TEXTURE,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(textureId = FaceAppearance.BLANK_ID)),
        )
        assertEquals(
            VisualLensFallbackReason.NON_STANDARD_UV,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(repeatU = 2f)),
        )
        assertEquals(
            VisualLensFallbackReason.NON_STANDARD_UV,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(offsetV = 0.25f)),
        )
        assertEquals(
            VisualLensFallbackReason.NON_STANDARD_UV,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(rotation = 1.57f)),
        )
        assertEquals(
            VisualLensFallbackReason.NON_STANDARD_UV,
            VisualLensBitmapResolver.evaluatePrimFaceForTextureRead(standardFace(texGen = FaceAppearance.TEX_GEN_PLANAR)),
        )
    }

    @Test
    fun textureDataToTopDownBitmap_flipsBottomUpRowsToTopDown() {
        // 2x2 bottom-up RGBA8:
        // SL row 0 (bottom) = Red, Green
        // SL row 1 (top)    = Blue, Yellow
        val bottomUpRgba = byteArrayOf(
            // row 0 (bottom)
            0xFF.toByte(), 0x00, 0x00, 0xFF.toByte(),
            0x00, 0xFF.toByte(), 0x00, 0xFF.toByte(),
            // row 1 (top)
            0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0x00, 0xFF.toByte(),
        )
        val texture = TextureData(
            width = 2,
            height = 2,
            hasAlpha = true,
            levels = listOf(bottomUpRgba),
            pixelFormat = TexturePixelFormat.RGBA8,
            isTopDown = false,
        )

        val bitmap = VisualLensBitmapResolver.textureDataToTopDownBitmap(texture, maxDimensionPx = 512)
        assertNotNull(bitmap)
        bitmap!!
        try {
            assertEquals(2, bitmap.width)
            assertEquals(2, bitmap.height)
            // After flipping to top-down, row 0 should be Blue, Yellow and row 1 should be Red, Green.
            assertEquals(listOf(0, 0, 255, 255), pixelRgba(bitmap, 0, 0))
            assertEquals(listOf(255, 255, 0, 255), pixelRgba(bitmap, 1, 0))
            assertEquals(listOf(255, 0, 0, 255), pixelRgba(bitmap, 0, 1))
            assertEquals(listOf(0, 255, 0, 255), pixelRgba(bitmap, 1, 1))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun textureDataToTopDownBitmap_preservesTopDownRowsAndRespectsMaxDimensionCap() {
        val topDownRgba = ByteArray(16 * 8 * 4) { 0xFF.toByte() }
        // Paint top-left pixel red (RGBA: 255, 0, 0, 255)
        topDownRgba[0] = 0xFF.toByte()
        topDownRgba[1] = 0x00
        topDownRgba[2] = 0x00
        topDownRgba[3] = 0xFF.toByte()

        val texture = TextureData(
            width = 16,
            height = 8,
            hasAlpha = false,
            levels = listOf(topDownRgba),
            pixelFormat = TexturePixelFormat.RGBA8,
            isTopDown = true,
        )

        val capped = VisualLensBitmapResolver.textureDataToTopDownBitmap(texture, maxDimensionPx = 8)
        assertNotNull(capped)
        capped!!
        try {
            assertEquals(8, capped.width)
            assertEquals(4, capped.height)
        } finally {
            capped.recycle()
        }
    }

    @Test
    fun textureDataToTopDownBitmap_rejectsCompressedPixelFormat() {
        val compressed = TextureData(
            width = 4,
            height = 4,
            hasAlpha = false,
            levels = listOf(ByteArray(16)),
            pixelFormat = TexturePixelFormat.ASTC_4X4,
            isTopDown = true,
        )
        assertNull(VisualLensBitmapResolver.textureDataToTopDownBitmap(compressed, maxDimensionPx = 512))
    }

    @Test
    fun cropBitmapNormalized_returnsDistinctOwnedBitmapBoundedByMaxDimension() {
        val source = createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        val fullCrop = NormalizedCropRect(0f, 0f, 1f, 1f)
        val cropped = VisualLensBitmapResolver.cropBitmapNormalized(source, fullCrop, maxDimensionPx = 100)
        assertNotNull(cropped)
        cropped!!
        try {
            assertNotSame(source, cropped)
            assertEquals(100, cropped.width)
            assertEquals(50, cropped.height)
        } finally {
            cropped.recycle()
            source.recycle()
        }
    }

    @Test
    fun initialCropAroundTap_centersNearTapAndClampsWithinViewport() {
        val crop = VisualLensBitmapResolver.initialCropAroundTap(
            screenX = 50f,
            screenY = 950f,
            viewportWidth = 1000,
            viewportHeight = 1000,
        )
        assertTrue(crop.left >= 0f && crop.right <= 1f)
        assertTrue(crop.top >= 0f && crop.bottom <= 1f)
        assertEquals(0f, crop.left, 0.001f)
        assertEquals(1f, crop.bottom, 0.001f)
    }
}
