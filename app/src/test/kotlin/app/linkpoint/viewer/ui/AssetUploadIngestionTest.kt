package app.linkpoint.viewer.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.viewer.InboundShareParser
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class AssetUploadIngestionTest {

    private class CountingInputStream(private val totalSize: Int) : InputStream() {
        var bytesConsumed: Int = 0
            private set

        override fun read(): Int {
            if (bytesConsumed >= totalSize) return -1
            bytesConsumed++
            return 0x5A
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesConsumed >= totalSize) return -1
            val n = minOf(len, totalSize - bytesConsumed)
            for (i in 0 until n) {
                b[off + i] = 0x5A
            }
            bytesConsumed += n
            return n
        }
    }

    @Test
    fun readStreamBoundedEnforcesCapWithoutReadingPastLimit() {
        val stream = CountingInputStream(totalSize = 100_000)
        val result = AssetUploadLogic.readStreamBounded(stream, maxBytes = 4096L)
        assertTrue(result is BoundedReadResult.TooLarge)
        assertEquals(4096L, (result as BoundedReadResult.TooLarge).maxBytes)
        assertTrue(
            "Stream reader must stop immediately once maxBytes is exceeded (consumed=${stream.bytesConsumed})",
            stream.bytesConsumed <= 4097,
        )

        val exactStream = CountingInputStream(totalSize = 4096)
        val exactResult = AssetUploadLogic.readStreamBounded(exactStream, maxBytes = 4096L)
        assertTrue(exactResult is BoundedReadResult.Success)
        assertEquals(4096, (exactResult as BoundedReadResult.Success).bytes.size)

        val emptyResult = AssetUploadLogic.readStreamBounded(ByteArrayInputStream(ByteArray(0)), maxBytes = 4096L)
        assertEquals(BoundedReadResult.Empty, emptyResult)
    }

    @Test
    fun boundedInputStreamFlagsExceededAndStopsImmediately() {
        val backing = CountingInputStream(totalSize = 10_000)
        val bounded = BoundedInputStream(backing, maxBytes = 1024L)
        val buf = ByteArray(512)
        assertEquals(512, bounded.read(buf))
        assertEquals(512, bounded.read(buf))
        assertFalse(bounded.exceeded)
        assertEquals(1024L, bounded.bytesRead)

        try {
            val _ = bounded.read(buf)
            fail("Expected AssetTooLargeStreamException on byte 1025")
        } catch (ex: AssetTooLargeStreamException) {
            assertEquals(1024L, ex.maxBytes)
            assertTrue(bounded.exceeded)
            assertEquals(1025, backing.bytesConsumed)
        }
    }

    @Test
    fun readHeaderBytesReadsOnlyLeadingPrefix() {
        val backing = CountingInputStream(totalSize = 50_000)
        val header = AssetUploadLogic.readHeaderBytes(backing, maxHeaderBytes = 16)
        assertEquals(16, header.size)
        assertEquals(16, backing.bytesConsumed)
    }

    @Test
    fun perKindIngestionCapsMatchPolicy() {
        assertEquals(InboundShareParser.MAX_SHARED_IMAGE_BYTES, AssetUploadLogic.maxIngestionBytes(UploadAssetKind.IMAGE))
        for (kind in UploadAssetKind.entries) {
            assertTrue("Expected positive byte cap for $kind", AssetUploadLogic.maxIngestionBytes(kind) > 0L)
        }
    }

    @Test
    fun computeDecodeSampleSizeReturnsPowerOfTwoTargeting1024Px() {
        assertEquals(1, AssetUploadLogic.computeDecodeSampleSize(512, 512))
        assertEquals(1, AssetUploadLogic.computeDecodeSampleSize(1024, 1024))
        assertEquals(2, AssetUploadLogic.computeDecodeSampleSize(1025, 1024))
        assertEquals(2, AssetUploadLogic.computeDecodeSampleSize(2048, 2048))
        assertEquals(4, AssetUploadLogic.computeDecodeSampleSize(4000, 3000)) // 12 MP
        assertEquals(8, AssetUploadLogic.computeDecodeSampleSize(8000, 6000)) // 48 MP
        assertEquals(4, AssetUploadLogic.computeDecodeSampleSize(4096, 512))
        assertEquals(1, AssetUploadLogic.computeDecodeSampleSize(0, 0))

        for (dims in listOf(1200 to 900, 3024 to 4032, 4000 to 3000, 8000 to 6000, 12000 to 9000)) {
            val s = AssetUploadLogic.computeDecodeSampleSize(dims.first, dims.second)
            assertTrue("inSampleSize $s must be a power of two", s >= 1 && (s and (s - 1)) == 0)
            assertTrue("Subsampled width must be <= 1024", dims.first / s <= J2kEncoder.SL_MAX_TEXTURE_DIMENSION)
            assertTrue("Subsampled height must be <= 1024", dims.second / s <= J2kEncoder.SL_MAX_TEXTURE_DIMENSION)
        }
    }

    @Test
    fun headerOnlyInspectionAndEncodingPreserveOriginalDimensionsAndFormatLabel() {
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val webpHeader = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII)
        val j2cHeader = byteArrayOf(0xFF.toByte(), 0x4F.toByte(), 0xFF.toByte(), 0x51.toByte())

        assertEquals("JPEG", AssetUploadLogic.detectImageFormatLabel(jpegHeader, "photo.jpg"))
        assertEquals("PNG", AssetUploadLogic.detectImageFormatLabel(pngHeader, "sprite.png"))
        assertEquals("WebP", AssetUploadLogic.detectImageFormatLabel(webpHeader, "photo"))
        assertEquals("JPEG 2000 (.j2c)", AssetUploadLogic.detectImageFormatLabel(j2cHeader, "tex.j2c"))
        assertEquals(UploadAssetKind.IMAGE, AssetUploadLogic.detectKind("asset", webpHeader, UploadAssetKind.MESH))

        val rgb = ByteArray(16 * 16 * 3) { (it and 0xFF).toByte() }
        val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            headerBytes = jpegHeader,
            sourceByteSize = 5_432_100,
            fileName = "camera_12mp.jpg",
            widthPx = 16,
            heightPx = 16,
            components = 3,
            pixels = rgb,
            sourceWidthPx = 4000,
            sourceHeightPx = 3000,
        )

        assertEquals("JPEG", inspection.formatLabel)
        assertEquals(4000, inspection.widthPx)
        assertEquals(3000, inspection.heightPx)
        assertEquals(5_432_100, inspection.byteSize)
        assertFalse(inspection.isPowerOfTwo)
        assertTrue(inspection.wasResizedForPot)
        assertEquals(16, inspection.encodedWidthPx)
        assertEquals(16, inspection.encodedHeightPx)
        assertNotNull(inspection.encodedJ2cBytes)

        val decoded = J2kDecoder.decode(inspection.encodedJ2cBytes!!)
        assertEquals(16, decoded.width)
        assertEquals(16, decoded.height)
    }

    @Test
    fun imageUploadReadinessSucceedsWithNullRawBytes() {
        val rgb = ByteArray(16 * 16 * 3) { 42 }
        val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            headerBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
            sourceByteSize = 123_456,
            fileName = "photo.png",
            widthPx = 16,
            heightPx = 16,
            components = 3,
            pixels = rgb,
            sourceWidthPx = 4000,
            sourceHeightPx = 3000,
        )

        assertTrue(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.IMAGE,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = inspection,
                rawBytes = null,
                parseError = null,
            ),
        )

        val quote = AssetUploadQuote(
            assetType = "texture",
            inventoryType = "texture",
            assetTypeCode = 0,
            invTypeCode = 0,
            folderId = UUID.randomUUID(),
            name = "photo",
            description = "Uploaded from Linkpoint",
            nextOwnerMask = AssetUploadLogic.PERM_MOVE or AssetUploadLogic.PERM_COPY or AssetUploadLogic.PERM_TRANSFER,
            uploaderUrl = "https://sim.example.test/upload/texture",
            uploadPrice = 10,
            downloadCost = 0.0,
            physicsCost = 0.0,
            serverCost = 0.0,
        )

        assertTrue(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.IMAGE,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = inspection,
                rawBytes = null,
                parseError = null,
                quoteState = UploadQuoteState.Quoted(quote),
                balanceLinden = 100,
            ),
        )
    }

    @Test
    fun decodeAndEncodeImageFromUriSubsamplesLargeRasterAndPreservesOriginalDimensions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val tempFile = File.createTempFile("upload_test_large", ".png", app.cacheDir)
        try {
            val srcBitmap = Bitmap.createBitmap(2048, 1536, Bitmap.Config.ARGB_8888)
            try {
                srcBitmap.eraseColor(0xFF336699.toInt())
                FileOutputStream(tempFile).use { out ->
                    val _ = srcBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            } finally {
                srcBitmap.recycle()
            }

            val uri = Uri.fromFile(tempFile)
            val headerBytes = app.contentResolver.openInputStream(uri)!!.use {
                AssetUploadLogic.readHeaderBytes(it, maxHeaderBytes = 16)
            }

            val (inspection, preview) = decodeAndEncodeImageFromUri(
                contentResolver = app.contentResolver,
                uri = uri,
                fileName = "large_photo.png",
                headerBytes = headerBytes,
                reportedByteSize = tempFile.length(),
                options = J2kEncodeOptions(maxDimension = 64, resizeToPowerOfTwo = true),
            )
            try {
                assertEquals("PNG", inspection.formatLabel)
                assertEquals(2048, inspection.widthPx)
                assertEquals(1536, inspection.heightPx)
                assertEquals(64, inspection.encodedWidthPx)
                assertEquals(64, inspection.encodedHeightPx)
                assertTrue(inspection.wasResizedForPot)
                assertNotNull(inspection.encodedJ2cBytes)

                val decoded = J2kDecoder.decode(inspection.encodedJ2cBytes!!)
                assertEquals(64, decoded.width)
                assertEquals(64, decoded.height)

                assertNotNull(preview)
                assertFalse(preview!!.isRecycled)
                assertTrue(preview.width <= 512 && preview.height <= 512)
            } finally {
                if (preview != null && !preview.isRecycled) preview.recycle()
            }
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun decodeAndEncodeImageFromUriRejectsOversizedReportedSizeAndUnknownSizeStream() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val tempFile = File.createTempFile("upload_test_cap", ".png", app.cacheDir)
        try {
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bmp.eraseColor(0xFF224466.toInt())
                FileOutputStream(tempFile).use { out ->
                    val _ = bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            } finally {
                bmp.recycle()
            }

            val uri = Uri.fromFile(tempFile)
            val headerBytes = app.contentResolver.openInputStream(uri)!!.use {
                AssetUploadLogic.readHeaderBytes(it, maxHeaderBytes = 16)
            }

            // 1. Rejected immediately via reportedByteSize > maxBytes
            try {
                val _ = decodeAndEncodeImageFromUri(
                    contentResolver = app.contentResolver,
                    uri = uri,
                    fileName = "huge.png",
                    headerBytes = headerBytes,
                    reportedByteSize = AssetUploadLogic.MAX_IMAGE_INGESTION_BYTES + 1L,
                    maxBytes = AssetUploadLogic.MAX_IMAGE_INGESTION_BYTES,
                )
                fail("Expected AssetTooLargeStreamException when reportedByteSize exceeds cap")
            } catch (ex: AssetTooLargeStreamException) {
                assertEquals(AssetUploadLogic.MAX_IMAGE_INGESTION_BYTES, ex.maxBytes)
            }

            // 2. Rejected via BoundedInputStream when reportedByteSize is null (provider returned -1/null)
            val tinyCap = (tempFile.length() / 2L).coerceAtLeast(16L)
            try {
                val _ = decodeAndEncodeImageFromUri(
                    contentResolver = app.contentResolver,
                    uri = uri,
                    fileName = "unknown_size.png",
                    headerBytes = headerBytes,
                    reportedByteSize = null,
                    maxBytes = tinyCap,
                )
                fail("Expected AssetTooLargeStreamException when streaming bytes exceed cap")
            } catch (ex: AssetTooLargeStreamException) {
                assertEquals(tinyCap, ex.maxBytes)
            }
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun decodeAndEncodeImageFromUriPassesThroughRawJ2cAndEnforcesCap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val rgb = ByteArray(16 * 16 * 3) { (it * 7 and 0xFF).toByte() }
        val encoded = J2kEncoder.encode(16, 16, 3, rgb)
        val tempFile = File.createTempFile("upload_test_raw", ".j2c", app.cacheDir)
        try {
            tempFile.writeBytes(encoded.bytes)
            val uri = Uri.fromFile(tempFile)
            val headerBytes = encoded.bytes.copyOfRange(0, 4)

            val (inspection, preview) = decodeAndEncodeImageFromUri(
                contentResolver = app.contentResolver,
                uri = uri,
                fileName = "preencoded.j2c",
                headerBytes = headerBytes,
                reportedByteSize = tempFile.length(),
            )
            assertNull(preview)
            assertEquals("JPEG 2000 (.j2c)", inspection.formatLabel)
            assertEquals(16, inspection.widthPx)
            assertEquals(16, inspection.heightPx)
            assertArrayEquals(encoded.bytes, inspection.encodedJ2cBytes)

            val tooSmallCap = (encoded.bytes.size / 2L).coerceAtLeast(4L)
            try {
                val _ = decodeAndEncodeImageFromUri(
                    contentResolver = app.contentResolver,
                    uri = uri,
                    fileName = "preencoded.j2c",
                    headerBytes = headerBytes,
                    reportedByteSize = null,
                    maxBytes = tooSmallCap,
                )
                fail("Expected AssetTooLargeStreamException for oversized raw .j2c")
            } catch (ex: AssetTooLargeStreamException) {
                assertEquals(tooSmallCap, ex.maxBytes)
            }
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun queryPickedUriMetadataReadsDisplayNameAndHandlesUnknownSize() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val authority = "app.linkpoint.test.uploadmeta"
        val _ = Robolectric.setupContentProvider(FakeMetadataProvider::class.java, authority)

        val knownUri = Uri.parse("content://$authority/known")
        val known = queryPickedUriMetadata(app.contentResolver, knownUri)
        assertEquals("vacation_48mp.jpg", known.displayName)
        assertEquals(18_500_000L, known.reportedSizeBytes)

        val unknownNegativeUri = Uri.parse("content://$authority/unknown_negative")
        val unknownNeg = queryPickedUriMetadata(app.contentResolver, unknownNegativeUri)
        assertEquals("stream_photo.png", unknownNeg.displayName)
        assertNull(unknownNeg.reportedSizeBytes)

        val unknownNullUri = Uri.parse("content://$authority/unknown_null")
        val unknownNull = queryPickedUriMetadata(app.contentResolver, unknownNullUri)
        assertEquals("cloud_photo.webp", unknownNull.displayName)
        assertNull(unknownNull.reportedSizeBytes)
    }

    class FakeMetadataProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            when (uri.lastPathSegment) {
                "known" -> cursor.addRow(arrayOf<Any?>("vacation_48mp.jpg", 18_500_000L))
                "unknown_negative" -> cursor.addRow(arrayOf<Any?>("stream_photo.png", -1L))
                "unknown_null" -> cursor.addRow(arrayOf<Any?>("cloud_photo.webp", null))
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = null
    }
}
