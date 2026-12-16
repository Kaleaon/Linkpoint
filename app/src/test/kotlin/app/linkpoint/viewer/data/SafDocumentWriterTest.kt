package app.linkpoint.viewer.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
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
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SafDocumentWriterTest {

    private class FakeSafDocumentProvider : ContentProvider() {
        val openedModes = mutableListOf<Pair<Uri, String>>()
        var openFileBehavior: (Uri, String) -> ParcelFileDescriptor? = { _, _ -> null }

        override fun onCreate(): Boolean = true

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            openedModes.add(uri to mode)
            return openFileBehavior(uri, mode)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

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

    private fun setupFakeSafProvider(): Pair<Context, FakeSafDocumentProvider> {
        val info = ProviderInfo().apply { authority = TEST_AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakeSafDocumentProvider::class.java)
            .create(info)
            .get()
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        return appContext to provider
    }

    private fun openBackingFileForMode(
        file: File,
        mode: String,
    ): ParcelFileDescriptor {
        val flags = when (mode) {
            "wt" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
            "w" -> ParcelFileDescriptor.MODE_WRITE_ONLY
            "r" -> ParcelFileDescriptor.MODE_READ_ONLY
            else -> ParcelFileDescriptor.parseMode(mode)
        }
        return ParcelFileDescriptor.open(file, flags)
    }

    @Test
    fun writeBytesOverwritingLongerFileUsesWtModeAndTruncatesTrailingBytes() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_truncate_", ".bin")
        try {
            val initialPayload = ByteArray(1024) { idx -> (idx % 251).toByte() }
            backingFile.writeBytes(initialPayload)
            assertEquals(1024L, backingFile.length())

            provider.openFileBehavior = { _, mode -> openBackingFileForMode(backingFile, mode) }

            val newPayload = ByteArray(64) { idx -> (0xA0 + idx).toByte() }
            val result = SafDocumentWriter.writeBytes(context, TEST_URI, newPayload)

            assertTrue("Expected writeBytes to succeed, got $result", result.isSuccess)
            assertEquals(listOf(TEST_URI to "wt"), provider.openedModes)
            val actualBytes = backingFile.readBytes()
            assertEquals(64, actualBytes.size)
            assertArrayEquals(newPayload, actualBytes)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun writeTextOverwritingLongerFileUsesWtModeAndTruncatesTrailingBytes() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_text_", ".md")
        try {
            backingFile.writeText("X".repeat(1024), Charsets.UTF_8)
            assertEquals(1024L, backingFile.length())

            provider.openFileBehavior = { _, mode -> openBackingFileForMode(backingFile, mode) }

            val shortText = "# Short export\nAll clean.\n"
            val result = SafDocumentWriter.writeText(
                context = context,
                uri = TEST_URI,
                content = shortText,
            )

            assertTrue("Expected writeText to succeed, got $result", result.isSuccess)
            assertEquals(listOf(TEST_URI to "wt"), provider.openedModes)
            assertEquals(shortText, backingFile.readText(Charsets.UTF_8))
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun writeStreamReturnsWriterResultAndTruncatesBackingFile() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_stream_", ".txt")
        try {
            backingFile.writeBytes(ByteArray(1024) { 0x5A })
            provider.openFileBehavior = { _, mode -> openBackingFileForMode(backingFile, mode) }

            val text = "line1\nline2\n"
            val result = SafDocumentWriter.writeStream(context, TEST_URI) { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                2
            }

            assertEquals(Result.success(2), result)
            assertEquals(listOf(TEST_URI to "wt"), provider.openedModes)
            assertEquals(text, backingFile.readText(Charsets.UTF_8))
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun writeBytesReturnsFailureWhenOpenOutputStreamReturnsNull() {
        val (context, provider) = setupFakeSafProvider()
        provider.openFileBehavior = { _, _ -> null }

        val result = SafDocumentWriter.writeBytes(
            context = context,
            uri = TEST_URI,
            bytes = byteArrayOf(1, 2, 3),
            openErrorMessage = "Custom open failure",
        )

        assertTrue(result.isFailure)
        assertEquals("Custom open failure", result.exceptionOrNull()?.message)
        assertEquals(listOf(TEST_URI to "wt"), provider.openedModes)
    }

    @Test
    fun writeBytesReturnsFailureWhenWriteThrowsIoException() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_readonly_", ".bin")
        try {
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val result = SafDocumentWriter.writeBytes(context, TEST_URI, byteArrayOf(1, 2, 3, 4))

            assertTrue(result.isFailure)
            assertTrue(
                "Expected IOException, got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is IOException,
            )
            assertEquals(listOf(TEST_URI to "wt"), provider.openedModes)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun writeStreamRethrowsCancellationException() {
        val (context, provider) = setupFakeSafProvider()
        val backingFile = File.createTempFile("linkpoint_saf_cancel_", ".bin")
        try {
            provider.openFileBehavior = { _, mode -> openBackingFileForMode(backingFile, mode) }

            try {
                val _ = SafDocumentWriter.writeStream<Unit>(context, TEST_URI) {
                    throw CancellationException("user cancelled export")
                }
                fail("Expected CancellationException to be rethrown")
            } catch (ce: CancellationException) {
                assertEquals("user cancelled export", ce.message)
            }
        } finally {
            val _ = backingFile.delete()
        }
    }

    companion object {
        private const val TEST_AUTHORITY = "app.linkpoint.viewer.test.saf"
        private val TEST_URI: Uri = "content://$TEST_AUTHORITY/document/export.bin".toUri()
    }
}
