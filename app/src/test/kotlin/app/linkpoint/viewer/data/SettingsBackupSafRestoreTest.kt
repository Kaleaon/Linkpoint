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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SettingsBackupSafRestoreTest {

    private class FakeBackupSafProvider : ContentProvider() {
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

        override fun getType(uri: Uri): String? = SettingsBackupCodec.MIME_TYPE_JSON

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

    private fun setupFakeProvider(): Pair<Context, FakeBackupSafProvider> {
        val info = ProviderInfo().apply { authority = TEST_AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakeBackupSafProvider::class.java)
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
    fun readDocumentWithBackupCapReadsAndDecodesValidBackupJson() {
        val (context, provider) = setupFakeProvider()
        val document = SettingsBackupDocument(
            schemaVersion = SettingsBackupCodec.CURRENT_SCHEMA_VERSION,
            exportedAtUtc = "2026-12-16T12:00:00Z",
            appVersion = "1.0.0",
            categories = mapOf(
                SettingsCategory.GRAPHICS_PHOTOTOOLS to mapOf(
                    "draw_distance_meters" to TypedPrefValue.FloatVal(128f),
                ),
            ),
        )
        val payload = SettingsBackupCodec.encode(document).toByteArray(Charsets.UTF_8)
        val backingFile = File.createTempFile("linkpoint_backup_valid_", ".json")
        try {
            backingFile.writeBytes(payload)
            provider.queryBehavior = { metadataCursor("linkpoint-settings.json", payload.size.toLong()) }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val readResult = SafDocumentReader.readDocument(
                context = context,
                uri = TEST_URI,
                maxBytes = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES,
            )

            assertTrue("Expected Success, got $readResult", readResult is SafDocumentReadResult.Success)
            val success = readResult as SafDocumentReadResult.Success
            val parsed = SettingsBackupCodec.decode(success.bytes.toString(Charsets.UTF_8))
            assertTrue("Expected valid backup decode, got $parsed", parsed is SettingsBackupParseResult.Success)
            val decoded = (parsed as SettingsBackupParseResult.Success).document
            assertEquals(
                TypedPrefValue.FloatVal(128f),
                decoded.categories[SettingsCategory.GRAPHICS_PHOTOTOOLS]?.get("draw_distance_meters"),
            )
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentWithBackupCapRejectsOversizedMetadataWithoutOpeningStream() {
        val (context, provider) = setupFakeProvider()
        val oversizedBytes = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES + 1L
        provider.queryBehavior = { metadataCursor("huge-backup.json", oversizedBytes) }

        val readResult = SafDocumentReader.readDocument(
            context = context,
            uri = TEST_URI,
            maxBytes = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES,
        )

        assertTrue("Expected TooLarge, got $readResult", readResult is SafDocumentReadResult.TooLarge)
        val tooLarge = readResult as SafDocumentReadResult.TooLarge
        assertEquals("huge-backup.json", tooLarge.displayName)
        assertEquals(SettingsBackupCodec.MAX_BACKUP_FILE_BYTES, tooLarge.maxBytes)
        assertEquals(oversizedBytes, tooLarge.reportedBytes)
        assertEquals(0, provider.openFileCount)
    }

    @Test
    fun readDocumentWithBackupCapRejectsOversizedStreamWithoutSizeMetadata() {
        val (context, provider) = setupFakeProvider()
        val backingFile = File.createTempFile("linkpoint_backup_oversized_", ".txt")
        try {
            val oversizedSize = (SettingsBackupCodec.MAX_BACKUP_FILE_BYTES + 16L * 1024L).toInt()
            backingFile.writeBytes(ByteArray(oversizedSize) { 'a'.code.toByte() })
            provider.queryBehavior = { metadataCursor("unbounded.txt", null) }
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val readResult = SafDocumentReader.readDocument(
                context = context,
                uri = TEST_URI,
                maxBytes = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES,
            )

            assertTrue("Expected TooLarge, got $readResult", readResult is SafDocumentReadResult.TooLarge)
            val tooLarge = readResult as SafDocumentReadResult.TooLarge
            assertEquals("unbounded.txt", tooLarge.displayName)
            assertEquals(SettingsBackupCodec.MAX_BACKUP_FILE_BYTES, tooLarge.maxBytes)
            assertEquals(null, tooLarge.reportedBytes)
            assertEquals(1, provider.openFileCount)
        } finally {
            val _ = backingFile.delete()
        }
    }

    @Test
    fun readDocumentWithBackupCapReturnsUnreadableForOfflineDocument() {
        val (context, provider) = setupFakeProvider()
        provider.queryBehavior = { metadataCursor("cloud-backup.json", 512L) }
        provider.openFileBehavior = { _, _ ->
            throw FileNotFoundException("document unavailable offline")
        }

        val readResult = SafDocumentReader.readDocument(
            context = context,
            uri = TEST_URI,
            maxBytes = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES,
        )

        assertTrue("Expected Unreadable, got $readResult", readResult is SafDocumentReadResult.Unreadable)
        val unreadable = readResult as SafDocumentReadResult.Unreadable
        assertEquals("cloud-backup.json", unreadable.displayName)
    }

    companion object {
        private const val TEST_AUTHORITY = "app.linkpoint.viewer.test.settings.backup.saf"
        private val TEST_URI: Uri = "content://$TEST_AUTHORITY/document/linkpoint-settings.json".toUri()
    }
}
