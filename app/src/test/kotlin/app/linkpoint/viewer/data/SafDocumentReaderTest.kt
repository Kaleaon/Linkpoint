package app.linkpoint.viewer.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SafDocumentReaderTest {

    private class FakeSafReadProvider : ContentProvider() {
        var openFileCount: Int = 0
        var queryBehavior: (Uri) -> Cursor? = { null }
        var openFileBehavior: (Uri, String) -> ParcelFileDescriptor? = { _, _ -> null }

        override fun onCreate(): Boolean = true

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            openFileCount++
            return openFileBehavior(uri, mode)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = queryBehavior(uri)

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private fun setupFakeSafProvider(): Pair<Context, FakeSafReadProvider> {
        val info = ProviderInfo().apply { authority = TEST_AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakeSafReadProvider::class.java)
            .create(info)
            .get()
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        return appContext to provider
    }

    private fun metadataCursor(
        displayName: String?,
        size: Long?,
    ): Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
        addRow(arrayOf<Any?>(displayName, size))
    }

    @Test
    fun readDocumentReturnsSuccessWithDisplayNameAndExactBytes() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_read_ok_", ".glb")
        try {
            val payload = ByteArray(20 * 1024) { idx -> (idx % 251).toByte() }
            backingFile.writeBytes(payload)

            provider.queryBehavior = { metadataCursor("chair.glb", payload.size.toLong()) }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val result = SafDocumentReader.readDocument(context, TEST_URI)

            assertTrue("Expected Success, got $result", result is SafDocumentReadResult.Success)
            val success = result as SafDocumentReadResult.Success
            assertEquals("chair.glb", success.displayName)
            assertArrayEquals(payload, success.bytes)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentHandlesEmptyStream() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_read_empty_", ".dae")
        try {
            backingFile.writeBytes(ByteArray(0))
            provider.queryBehavior = { metadataCursor("empty.dae", 0L) }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val result = SafDocumentReader.readDocument(context, TEST_URI)

            assertTrue("Expected Success, got $result", result is SafDocumentReadResult.Success)
            val success = result as SafDocumentReadResult.Success
            assertEquals("empty.dae", success.displayName)
            assertEquals(0, success.bytes.size)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentFallsBackToUriPathSegmentWhenQueryThrowsSecurityException() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_read_sec_", ".gltf")
        try {
            val payload = "{}".toByteArray(Charsets.UTF_8)
            backingFile.writeBytes(payload)

            provider.queryBehavior = { throw SecurityException("metadata permission denied") }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val result = SafDocumentReader.readDocument(context, TEST_URI)

            assertTrue("Expected Success, got $result", result is SafDocumentReadResult.Success)
            val success = result as SafDocumentReadResult.Success
            assertEquals("model.dae", success.displayName)
            assertArrayEquals(payload, success.bytes)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentFallsBackToDefaultNameWhenQueryAndPathMissing() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_read_noname_", ".bin")
        try {
            val payload = byteArrayOf(1, 2, 3)
            backingFile.writeBytes(payload)

            provider.queryBehavior = { throw SecurityException("no metadata") }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val bareUri = "content://$TEST_AUTHORITY".toUri()
            val result = SafDocumentReader.readDocument(context, bareUri)

            assertTrue("Expected Success, got $result", result is SafDocumentReadResult.Success)
            val success = result as SafDocumentReadResult.Success
            assertEquals(SafDocumentReader.DEFAULT_FALLBACK_DISPLAY_NAME, success.displayName)
            assertArrayEquals(payload, success.bytes)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentReturnsUnreadableWhenOpenInputStreamThrowsFileNotFoundException() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("offline.dae", 128L) }
        provider.openFileBehavior = { _, _ ->
            throw FileNotFoundException("virtual cloud document unavailable offline")
        }

        val result = SafDocumentReader.readDocument(context, TEST_URI)

        assertTrue("Expected Unreadable, got $result", result is SafDocumentReadResult.Unreadable)
        val unreadable = result as SafDocumentReadResult.Unreadable
        assertEquals("offline.dae", unreadable.displayName)
        assertTrue(
            "Expected FileNotFoundException cause, got ${unreadable.cause}",
            unreadable.cause is FileNotFoundException,
        )
    }

    @Test
    fun readDocumentReturnsUnreadableWhenOpenInputStreamThrowsSecurityException() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("private.dae", 128L) }
        provider.openFileBehavior = { _, _ ->
            throw SecurityException("URI permission revoked")
        }

        val result = SafDocumentReader.readDocument(context, TEST_URI)

        assertTrue("Expected Unreadable, got $result", result is SafDocumentReadResult.Unreadable)
        val unreadable = result as SafDocumentReadResult.Unreadable
        assertTrue(
            "Expected SecurityException cause, got ${unreadable.cause}",
            unreadable.cause is SecurityException,
        )
    }

    @Test
    fun readDocumentReturnsUnreadableWhenOpenInputStreamThrowsIllegalArgumentException() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("bad.dae", 128L) }
        provider.openFileBehavior = { _, _ ->
            throw IllegalArgumentException("unsupported document URI")
        }

        val result = SafDocumentReader.readDocument(context, TEST_URI)

        assertTrue("Expected Unreadable, got $result", result is SafDocumentReadResult.Unreadable)
        val unreadable = result as SafDocumentReadResult.Unreadable
        assertTrue(
            "Expected IllegalArgumentException cause, got ${unreadable.cause}",
            unreadable.cause is IllegalArgumentException,
        )
    }

    @Test
    fun readDocumentReturnsUnreadableWhenStreamReadThrowsIoException() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("broken.bin", 16L) }
        val failingStream = object : InputStream() {
            override fun read(): Int = throw IOException("simulated I/O failure")
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("simulated I/O failure")
        }
        Shadows.shadowOf(context.contentResolver).registerInputStream(TEST_URI, failingStream)

        val result = SafDocumentReader.readDocument(context, TEST_URI)

        assertTrue("Expected Unreadable, got $result", result is SafDocumentReadResult.Unreadable)
        val unreadable = result as SafDocumentReadResult.Unreadable
        assertTrue(
            "Expected IOException cause, got ${unreadable.cause}",
            unreadable.cause is IOException,
        )
        assertEquals("simulated I/O failure", unreadable.message)
    }

    @Test
    fun readDocumentReturnsUnreadableWhenOpenInputStreamReturnsNull() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("virtual.gdoc", null) }
        provider.openFileBehavior = { _, _ -> null }

        val result = SafDocumentReader.readDocument(context, TEST_URI)

        assertTrue("Expected Unreadable, got $result", result is SafDocumentReadResult.Unreadable)
    }

    @Test
    fun readDocumentRejectsOversizedReportedMetadataWithoutOpeningStream() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("huge.glb", 1024L) }

        val result = SafDocumentReader.readDocument(
            context = context,
            uri = TEST_URI,
            maxBytes = 512L,
        )

        assertTrue("Expected TooLarge, got $result", result is SafDocumentReadResult.TooLarge)
        val tooLarge = result as SafDocumentReadResult.TooLarge
        assertEquals("huge.glb", tooLarge.displayName)
        assertEquals(512L, tooLarge.maxBytes)
        assertEquals(1024L, tooLarge.reportedBytes)
        assertEquals(0, provider.openFileCount)
    }

    @Test
    fun readDocumentRejectsOversizedStreamWhenMetadataSizeIsUnknown() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_read_big_", ".glb")
        try {
            backingFile.writeBytes(ByteArray(20 * 1024) { 0x42 })
            provider.queryBehavior = { metadataCursor("unknown_size.glb", -1L) }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val result = SafDocumentReader.readDocument(
                context = context,
                uri = TEST_URI,
                maxBytes = 10 * 1024L,
            )

            assertTrue("Expected TooLarge, got $result", result is SafDocumentReadResult.TooLarge)
            val tooLarge = result as SafDocumentReadResult.TooLarge
            assertEquals("unknown_size.glb", tooLarge.displayName)
            assertEquals(10 * 1024L, tooLarge.maxBytes)
            assertEquals(null, tooLarge.reportedBytes)
            assertEquals(1, provider.openFileCount)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentRethrowsCancellationExceptionFromQuery() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { throw CancellationException("cancelled during query") }

        try {
            val _ = SafDocumentReader.readDocument(context, TEST_URI)
            fail("Expected CancellationException to be rethrown")
        } catch (ce: CancellationException) {
            assertEquals("cancelled during query", ce.message)
        }
    }

    @Test
    fun readDocumentRethrowsCancellationExceptionFromOpenInputStream() {
        val (context, provider) = setupFakeSafProvider()
        provider.queryBehavior = { metadataCursor("cancel.glb", 16L) }
        provider.openFileBehavior = { _, _ -> throw CancellationException("cancelled during open") }

        try {
            val _ = SafDocumentReader.readDocument(context, TEST_URI)
            fail("Expected CancellationException to be rethrown")
        } catch (ce: CancellationException) {
            assertEquals("cancelled during open", ce.message)
        }
    }

    @Test
    fun readDocumentReadsLocalFileUriWithOverrideDisplayName() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val stagedFile = File.createTempFile("linkpoint_saf_staged_", ".png")
        try {
            val payload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            stagedFile.writeBytes(payload)

            val result = SafDocumentReader.readDocument(
                context = context,
                uri = Uri.fromFile(stagedFile),
                overrideDisplayName = "shared_photo.png",
            )

            assertTrue("Expected Success, got $result", result is SafDocumentReadResult.Success)
            val success = result as SafDocumentReadResult.Success
            assertEquals("shared_photo.png", success.displayName)
            assertArrayEquals(payload, success.bytes)
        } finally {
            val _ = stagedFile.delete()
        }
    }

    companion object {
        private const val TEST_AUTHORITY = "app.linkpoint.viewer.test.saf.read"
        private val TEST_URI: Uri = "content://$TEST_AUTHORITY/document/model.dae".toUri()
    }
}
