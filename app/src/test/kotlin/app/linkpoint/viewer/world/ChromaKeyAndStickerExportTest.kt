package app.linkpoint.viewer.world

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChromaKeyAndStickerExportTest {

    private class FakeMediaStoreProvider : ContentProvider() {
        val insertedValues = mutableListOf<ContentValues>()
        val updatedValues = mutableListOf<Pair<Uri, ContentValues>>()
        var nextId: Long = 1L
        var openFileBehavior: (Uri) -> ParcelFileDescriptor? = { null }

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            values?.let { val _ = insertedValues.add(ContentValues(it)) }
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            values?.let { val _ = updatedValues.add(uri to ContentValues(it)) }
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 1

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = openFileBehavior(uri)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null
    }

    private fun setupFakeMediaStore(): Pair<Context, FakeMediaStoreProvider> {
        val info = ProviderInfo().apply { authority = MediaStore.AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(info)
            .get()
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        return appContext to provider
    }

    private fun chromaGreenArgb(): Int = Color.argb(
        255,
        (StudioBackdropMode.CHROMA_GREEN.clearR * 255f).roundToInt(),
        (StudioBackdropMode.CHROMA_GREEN.clearG * 255f).roundToInt(),
        (StudioBackdropMode.CHROMA_GREEN.clearB * 255f).roundToInt(),
    )

    private fun blendArgb(a: Int, b: Int, t: Float): Int {
        val inv = 1f - t
        val r = (Color.red(a) * inv + Color.red(b) * t).roundToInt().coerceIn(0, 255)
        val g = (Color.green(a) * inv + Color.green(b) * t).roundToInt().coerceIn(0, 255)
        val bl = (Color.blue(a) * inv + Color.blue(b) * t).roundToInt().coerceIn(0, 255)
        return Color.argb(255, r, g, bl)
    }

    @Test
    fun keyChromaGreenPixelsProducesZeroAlphaForBackdropAndFullAlphaForAvatarPixels() {
        val chroma = chromaGreenArgb()
        val toneMappedDarkerGreen = Color.argb(255, 4, 155, 28)
        val skinTone = Color.argb(255, 217, 166, 140)
        val neutralGray = Color.argb(255, 128, 128, 128)
        val cobaltBlue = Color.argb(255, 36, 90, 210)
        val crimsonRed = Color.argb(255, 200, 42, 48)
        val antiAliasedEdge = blendArgb(neutralGray, chroma, 0.55f)

        val input = intArrayOf(
            chroma,
            toneMappedDarkerGreen,
            skinTone,
            neutralGray,
            cobaltBlue,
            crimsonRed,
            antiAliasedEdge,
        )
        val keyed = SnapshotCapture.keyChromaGreenPixels(input, ChromaKeyConfig.DEFAULT)

        assertEquals("Chroma green backdrop must have alpha 0", 0, Color.alpha(keyed[0]))
        assertEquals("Tone-mapped darker chroma green must have alpha 0", 0, Color.alpha(keyed[1]))
        assertEquals("Skin tone must retain alpha 255", 255, Color.alpha(keyed[2]))
        assertEquals("Neutral gray must retain alpha 255", 255, Color.alpha(keyed[3]))
        assertEquals("Blue outfit must retain alpha 255", 255, Color.alpha(keyed[4]))
        assertEquals("Red outfit must retain alpha 255", 255, Color.alpha(keyed[5]))
        val edgeAlpha = Color.alpha(keyed[6])
        assertTrue("Anti-aliased edge should produce smooth intermediate alpha (was $edgeAlpha)", edgeAlpha in 1..254)
    }

    @Test
    fun greenSpillSuppressionRemovesEdgeHaloWithoutShiftingNeutralGrayOrSkinTones() {
        val chroma = chromaGreenArgb()
        val skinTone = Color.argb(255, 218, 168, 142)
        val neutralGray = Color.argb(255, 140, 140, 140)
        val warmWhite = Color.argb(255, 245, 240, 232)
        // 45% green / 55% gray anti-aliased silhouette pixel with strong green spill.
        val edgeWithGreenHalo = blendArgb(neutralGray, chroma, 0.45f)
        assertTrue(
            "Test fixture edge pixel should start with green spill",
            Color.green(edgeWithGreenHalo) > maxOf(Color.red(edgeWithGreenHalo), Color.blue(edgeWithGreenHalo)) + 30,
        )

        val keyed = SnapshotCapture.keyChromaGreenPixels(
            intArrayOf(skinTone, neutralGray, warmWhite, edgeWithGreenHalo),
            ChromaKeyConfig.DEFAULT,
        )

        // Neutral gray, warm white, and skin tones must remain byte-for-byte identical.
        assertEquals("Skin tone must not shift under despill", skinTone, keyed[0])
        assertEquals("Neutral gray must not shift under despill", neutralGray, keyed[1])
        assertEquals("Warm white must not shift under despill", warmWhite, keyed[2])

        // Anti-aliased edge pixel must have green spill suppressed to <= max(R, B).
        val despilledEdge = keyed[3]
        assertTrue("Edge pixel must remain partially visible", Color.alpha(despilledEdge) > 0)
        val edgeRbMax = maxOf(Color.red(despilledEdge), Color.blue(despilledEdge))
        assertTrue(
            "Despilled edge green (${Color.green(despilledEdge)}) must not exceed max(R,B) ($edgeRbMax)",
            Color.green(despilledEdge) <= edgeRbMax + 1,
        )
    }

    @Test
    fun toleranceClampingAndSensitivityAdjustmentPreserveMutedGreenAccents() {
        val clampedLow = ChromaKeyConfig(tolerance = -2f, softness = -1f, despillStrength = -0.5f).sanitized()
        assertEquals(SnapshotCapture.MIN_CHROMA_KEY_TOLERANCE, clampedLow.tolerance, 1e-5f)
        assertEquals(SnapshotCapture.MIN_CHROMA_KEY_SOFTNESS, clampedLow.softness, 1e-5f)
        assertEquals(0f, clampedLow.despillStrength, 1e-5f)

        val clampedHigh = ChromaKeyConfig(tolerance = 5f, softness = 3f, despillStrength = 2.5f).sanitized()
        assertEquals(SnapshotCapture.MAX_CHROMA_KEY_TOLERANCE, clampedHigh.tolerance, 1e-5f)
        assertEquals(SnapshotCapture.MAX_CHROMA_KEY_SOFTNESS, clampedHigh.softness, 1e-5f)
        assertEquals(1f, clampedHigh.despillStrength, 1e-5f)

        val nonFinite = ChromaKeyConfig(
            keyR = Float.NaN,
            keyG = Float.POSITIVE_INFINITY,
            keyB = Float.NEGATIVE_INFINITY,
            tolerance = Float.NaN,
            softness = Float.POSITIVE_INFINITY,
            despillStrength = Float.NaN,
        ).sanitized()
        assertEquals(SnapshotCapture.DEFAULT_CHROMA_KEY_TOLERANCE, nonFinite.tolerance, 1e-5f)
        assertEquals(SnapshotCapture.DEFAULT_CHROMA_KEY_SOFTNESS, nonFinite.softness, 1e-5f)
        assertEquals(SnapshotCapture.DEFAULT_CHROMA_KEY_DESPILL, nonFinite.despillStrength, 1e-5f)

        // Muted green eye/trim pixel stays opaque at lower sensitivity while pure chroma backdrop still keys out.
        val mutedGreenEye = Color.argb(255, 64, 128, 72)
        val chroma = chromaGreenArgb()
        val lowSensitivity = SnapshotCapture.keyChromaGreenPixels(
            intArrayOf(chroma, mutedGreenEye),
            ChromaKeyConfig(tolerance = 0.16f),
        )
        assertEquals(0, Color.alpha(lowSensitivity[0]))
        assertEquals(255, Color.alpha(lowSensitivity[1]))
    }

    @Suppress("DEPRECATION")
    @Test
    fun staticWebpCompressFormatFallsBackOnAndroid10AndUsesLosslessOnAndroid11Plus() {
        assertEquals(
            Bitmap.CompressFormat.WEBP,
            SnapshotCapture.resolveStaticWebpCompressFormat(sdkInt = Build.VERSION_CODES.Q),
        )
        assertEquals(
            Bitmap.CompressFormat.WEBP_LOSSLESS,
            SnapshotCapture.resolveStaticWebpCompressFormat(sdkInt = Build.VERSION_CODES.R),
        )
        assertEquals(
            Bitmap.CompressFormat.WEBP_LOSSLESS,
            SnapshotCapture.resolveStaticWebpCompressFormat(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM),
        )

        val bmp = createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            var capturedFormatApi29: Bitmap.CompressFormat? = null
            val bytes29 = SnapshotCapture.compressStaticWebpBitmap(
                encodeBitmap = bmp,
                sdkInt = Build.VERSION_CODES.Q,
                compressor = { _, fmt, _, out ->
                    capturedFormatApi29 = fmt
                    out.write(byteArrayOf(0x52, 0x49, 0x46, 0x46))
                    true
                },
            )
            assertNotNull(bytes29)
            assertEquals(Bitmap.CompressFormat.WEBP, capturedFormatApi29)

            var capturedFormatApi30: Bitmap.CompressFormat? = null
            val bytes30 = SnapshotCapture.compressStaticWebpBitmap(
                encodeBitmap = bmp,
                sdkInt = Build.VERSION_CODES.R,
                compressor = { _, fmt, _, out ->
                    capturedFormatApi30 = fmt
                    out.write(byteArrayOf(0x52, 0x49, 0x46, 0x46))
                    true
                },
            )
            assertNotNull(bytes30)
            assertEquals(Bitmap.CompressFormat.WEBP_LOSSLESS, capturedFormatApi30)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    @Test
    fun renderSnapshotBytesWithChromaKeyProducesTransparentRgbaPng() = runBlocking {
        val chroma = chromaGreenArgb()
        val avatarColor = Color.argb(255, 210, 160, 136)
        val bmp = createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(chroma)
            for (y in 20 until 44) {
                for (x in 20 until 44) {
                    bmp.setPixel(x, y, avatarColor)
                }
            }

            // Even if JPEG is requested, chromaKeyConfig forces lossless RGBA PNG.
            val pngBytes = SnapshotCapture.renderSnapshotBytes(
                bitmap = bmp,
                format = SnapshotFormat.JPEG,
                resolution = SnapshotResolution.NATIVE,
                chromaKeyConfig = ChromaKeyConfig.DEFAULT,
            )
            assertNotNull("Expected non-null PNG bytes", pngBytes)
            val bytes = pngBytes!!
            // PNG magic header: 89 50 4E 47
            assertEquals(0x89.toByte(), bytes[0])
            assertEquals(0x50.toByte(), bytes[1])
            assertEquals(0x4E.toByte(), bytes[2])
            assertEquals(0x47.toByte(), bytes[3])

            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertNotNull("Decoded PNG must not be null", decoded)
            try {
                assertEquals("Background corner must be transparent", 0, Color.alpha(decoded!!.getPixel(2, 2)))
                val centerPx = decoded.getPixel(32, 32)
                assertEquals("Opaque avatar center must retain alpha 255", 255, Color.alpha(centerPx))
                assertTrue(abs(Color.red(centerPx) - Color.red(avatarColor)) <= 2)
                assertTrue(abs(Color.green(centerPx) - Color.green(avatarColor)) <= 2)
                assertTrue(abs(Color.blue(centerPx) - Color.blue(avatarColor)) <= 2)
            } finally {
                decoded?.let { if (!it.isRecycled) it.recycle() }
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    @Test
    fun stickerWebpExportProducesValidTransparentWebpWithin512AndSavesToMediaStoreAndFileProvider() = runBlocking {
        val (context, provider) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_sticker_mediastore_", ".webp")
        val chroma = chromaGreenArgb()
        val avatarColor = Color.argb(255, 196, 148, 128)
        val bmp = createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(chroma)
            for (y in 120 until 420) {
                for (x in 320 until 640) {
                    bmp.setPixel(x, y, avatarColor)
                }
            }
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
            }

            val savedName = SnapshotCapture.saveStickerWebpToDevice(
                context = context,
                bitmap = bmp,
                framingMode = SnapshotFramingMode.FIT,
                chromaKeyConfig = ChromaKeyConfig.DEFAULT,
                fileNamePrefix = "Avatar Sticker",
            )
            assertNotNull("Sticker save should succeed", savedName)
            assertTrue("Saved sticker filename must end with .webp: $savedName", savedName!!.endsWith(".webp"))
            assertEquals(1, provider.insertedValues.size)
            assertEquals(
                AnimatedWebpEncoder.MIME_WEBP,
                provider.insertedValues.single().getAsString(MediaStore.Images.Media.MIME_TYPE),
            )
            val savedBytes = tempFile.readBytes()
            assertTrue("Saved WebP bytes must start with RIFF....WEBP", isRiffWebp(savedBytes))

            val decoded = BitmapFactory.decodeByteArray(savedBytes, 0, savedBytes.size)
            assertNotNull("Decoded WebP sticker must not be null", decoded)
            try {
                assertTrue("Sticker width must be <= 512 (was ${decoded!!.width})", decoded.width in 1..512)
                assertTrue("Sticker height must be <= 512 (was ${decoded.height})", decoded.height in 1..512)
                assertEquals("Sticker corner must be transparent", 0, Color.alpha(decoded.getPixel(4, 4)))
                assertEquals("Sticker center must be opaque", 255, Color.alpha(decoded.getPixel(decoded.width / 2, decoded.height / 2)))
            } finally {
                decoded?.let { if (!it.isRecycled) it.recycle() }
            }

            val prepared = SnapshotCapture.prepareShareStickerWebpFile(
                context = context,
                bitmap = bmp,
                framingMode = SnapshotFramingMode.CROP,
                chromaKeyConfig = ChromaKeyConfig.DEFAULT,
                fileNamePrefix = "Avatar Sticker",
            )
            assertNotNull("Prepared share sticker should not be null", prepared)
            assertEquals(AnimatedWebpEncoder.MIME_WEBP, prepared!!.mimeType)
            assertTrue("Shared file must exist", prepared.file.isFile)
            assertTrue("Shared file must end with .webp", prepared.file.name.endsWith(".webp"))
            assertTrue("Shared WebP must start with RIFF....WEBP", isRiffWebp(prepared.file.readBytes()))
            assertNotEquals("", prepared.uri.toString())
        } finally {
            val _ = tempFile.delete()
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun isRiffWebp(bytes: ByteArray): Boolean = bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() &&
        bytes[11] == 'P'.code.toByte()
}
