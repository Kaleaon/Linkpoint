package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileTextureToUiBitmapTest {

    private fun solidRgbaLevel(
        width: Int,
        height: Int,
        r: Int,
        g: Int,
        b: Int,
        a: Int = 255,
    ): ByteArray {
        val out = ByteArray(width * height * 4)
        var i = 0
        while (i < out.size) {
            out[i] = r.toByte()
            out[i + 1] = g.toByte()
            out[i + 2] = b.toByte()
            out[i + 3] = a.toByte()
            i += 4
        }
        return out
    }

    private fun pixelRgba(bitmap: Bitmap, x: Int, y: Int): List<Int> {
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

    @Test
    fun toUiBitmapSelectsDeepestCoveringMipLevelWhenMipChainExists() {
        val texture = TextureData(
            width = 512,
            height = 512,
            hasAlpha = false,
            levels = listOf(
                solidRgbaLevel(512, 512, r = 255, g = 0, b = 0), // mip 0: red
                solidRgbaLevel(256, 256, r = 0, g = 255, b = 0), // mip 1: green
                solidRgbaLevel(128, 128, r = 0, g = 0, b = 255), // mip 2: blue
                solidRgbaLevel(64, 64, r = 255, g = 255, b = 0), // mip 3: yellow
            ),
        )

        // 88px portrait -> deepest level >= 88 is mip 2 (128x128, blue)
        val portraitBmp = texture.toUiBitmap(maxDimensionPx = 88)
        assertNotNull(portraitBmp)
        try {
            assertEquals(128, portraitBmp!!.width)
            assertEquals(128, portraitBmp.height)
            assertEquals(listOf(0, 0, 255, 255), pixelRgba(portraitBmp, 0, 0))
        } finally {
            portraitBmp?.recycle()
        }

        // 44px inventory row -> deepest level >= 44 is mip 3 (64x64, yellow)
        val pickerBmp = texture.toUiBitmap(maxDimensionPx = 44)
        assertNotNull(pickerBmp)
        try {
            assertEquals(64, pickerBmp!!.width)
            assertEquals(64, pickerBmp.height)
            assertEquals(listOf(255, 255, 0, 255), pixelRgba(pickerBmp, 0, 0))
        } finally {
            pickerBmp?.recycle()
        }

        // Target larger than mip 0 -> falls back to mip 0 (512x512, red)
        val largeBmp = texture.toUiBitmap(maxDimensionPx = 1024)
        assertNotNull(largeBmp)
        try {
            assertEquals(512, largeBmp!!.width)
            assertEquals(512, largeBmp.height)
            assertEquals(listOf(255, 0, 0, 255), pixelRgba(largeBmp, 0, 0))
        } finally {
            largeBmp?.recycle()
        }
    }

    @Test
    fun toUiBitmapDownscalesWhenOnlyMipZeroIsAvailable() {
        val texture = TextureData(
            width = 512,
            height = 256,
            hasAlpha = false,
            levels = listOf(solidRgbaLevel(512, 256, r = 16, g = 180, b = 96)),
        )

        val bmp = texture.toUiBitmap(maxDimensionPx = 88)
        assertNotNull(bmp)
        try {
            assertEquals(88, bmp!!.width)
            assertEquals(44, bmp.height)
        } finally {
            bmp?.recycle()
        }
    }

    @Test
    fun toUiBitmapFlipsBottomUpRowsAndPreservesTopDownRows() {
        // 2x2 texture: row 0 = red, row 1 = blue
        val raw = ByteArray(2 * 2 * 4)
        // Row 0 (bottom in SL coordinates): red
        for (x in 0 until 2) {
            val o = x * 4
            raw[o] = 255.toByte()
            raw[o + 3] = 255.toByte()
        }
        // Row 1 (top in SL coordinates): blue
        for (x in 0 until 2) {
            val o = (2 + x) * 4
            raw[o + 2] = 255.toByte()
            raw[o + 3] = 255.toByte()
        }

        val bottomUp = TextureData(width = 2, height = 2, hasAlpha = false, levels = listOf(raw), isTopDown = false)
        val flippedBmp = bottomUp.toUiBitmap(maxDimensionPx = 8)
        assertNotNull(flippedBmp)
        try {
            // After vertical flip, top row (y=0) is blue and bottom row (y=1) is red
            assertEquals(listOf(0, 0, 255, 255), pixelRgba(flippedBmp!!, 0, 0))
            assertEquals(listOf(255, 0, 0, 255), pixelRgba(flippedBmp, 0, 1))
        } finally {
            flippedBmp?.recycle()
        }

        val topDown = TextureData(width = 2, height = 2, hasAlpha = false, levels = listOf(raw), isTopDown = true)
        val unflippedBmp = topDown.toUiBitmap(maxDimensionPx = 8)
        assertNotNull(unflippedBmp)
        try {
            assertEquals(listOf(255, 0, 0, 255), pixelRgba(unflippedBmp!!, 0, 0))
            assertEquals(listOf(0, 0, 255, 255), pixelRgba(unflippedBmp, 0, 1))
        } finally {
            unflippedBmp?.recycle()
        }
    }

    @Test
    fun toUiBitmapGuardsAgainstCompressedEmptyAndTruncatedTextures() {
        val compressedAstc = TextureData(
            width = 64,
            height = 64,
            hasAlpha = true,
            levels = listOf(ByteArray(64 * 64)),
            pixelFormat = TexturePixelFormat.ASTC_4X4,
        )
        assertNull(compressedAstc.toUiBitmap(maxDimensionPx = 64))

        val rg8 = TextureData(
            width = 64,
            height = 64,
            hasAlpha = false,
            levels = listOf(ByteArray(64 * 64 * 2)),
            pixelFormat = TexturePixelFormat.RG8,
        )
        assertNull(rg8.toUiBitmap(maxDimensionPx = 64))

        val emptyLevels = TextureData(
            width = 64,
            height = 64,
            hasAlpha = false,
            levels = emptyList(),
        )
        assertNull(emptyLevels.toUiBitmap(maxDimensionPx = 64))

        val truncated = TextureData(
            width = 64,
            height = 64,
            hasAlpha = false,
            levels = listOf(ByteArray(16)),
        )
        assertNull(truncated.toUiBitmap(maxDimensionPx = 64))
    }
}
