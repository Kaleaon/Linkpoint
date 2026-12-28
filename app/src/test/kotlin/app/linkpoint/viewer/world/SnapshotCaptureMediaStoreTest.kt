package app.linkpoint.viewer.world

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SnapshotCaptureMediaStoreTest {

    private class FakeMediaStoreProvider : ContentProvider() {
        val insertedValues = mutableListOf<ContentValues>()
        val updatedValues = mutableListOf<Pair<Uri, ContentValues>>()
        val deletedUris = mutableListOf<Uri>()
        var nextId: Long = 1L
        var openFileBehavior: (Uri) -> ParcelFileDescriptor? = { null }
        var updateBehavior: ((Uri, ContentValues?) -> Int)? = null

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            values?.let { insertedValues.add(ContentValues(it)) }
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            updateBehavior?.let { return it(uri, values) }
            values?.let { updatedValues.add(uri to ContentValues(it)) }
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deletedUris.add(uri)
            return 1
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? = openFileBehavior(uri)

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

    @Test
    fun saveImageToMediaStoreDeletesPendingUriWhenOpenOutputStreamReturnsNull() {
        val (context, provider) = setupFakeMediaStore()
        provider.openFileBehavior = { null }

        val result = SnapshotCapture.saveImageToMediaStore(
            context = context,
            imageBytes = byteArrayOf(1, 2, 3, 4),
            fileName = "null_stream.jpg",
            mimeType = "image/jpeg",
        )

        assertNull(result)
        assertEquals(1, provider.insertedValues.size)
        assertEquals(1, provider.insertedValues.single().getAsInteger(MediaStore.Images.Media.IS_PENDING))
        assertEquals(1, provider.deletedUris.size)
        assertTrue(provider.updatedValues.isEmpty())
    }

    @Test
    fun saveImageToMediaStoreDeletesPendingUriWhenUpdateThrows() {
        val (context, provider) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_snapshot_update_throws_", ".jpg")
        try {
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
            }
            provider.updateBehavior = { _, _ -> throw IllegalStateException("MediaStore update failed") }

            val result = SnapshotCapture.saveImageToMediaStore(
                context = context,
                imageBytes = byteArrayOf(1, 2, 3, 4),
                fileName = "update_throws.jpg",
                mimeType = "image/jpeg",
            )

            assertNull(result)
            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.deletedUris.size)
            assertTrue(provider.updatedValues.isEmpty())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun saveImageToMediaStoreDeletesPendingUriWhenWriteThrows() {
        val (context, provider) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_snapshot_readonly_", ".jpg")
        try {
            // Return a read-only file descriptor so openOutputStream() succeeds but write() throws IOException.
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val result = SnapshotCapture.saveImageToMediaStore(
                context = context,
                imageBytes = byteArrayOf(1, 2, 3, 4),
                fileName = "write_throws.jpg",
                mimeType = "image/jpeg",
            )

            assertNull(result)
            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.deletedUris.size)
            assertTrue(provider.updatedValues.isEmpty())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun saveImageToMediaStoreWritesBytesAndClearsIsPendingOnSuccess() {
        val (context, provider) = setupFakeMediaStore()
        val tempFile = File.createTempFile("linkpoint_snapshot_test_", ".jpg")
        try {
            provider.openFileBehavior = {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
            }
            val payload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x42, 0x7F)

            val result = SnapshotCapture.saveImageToMediaStore(
                context = context,
                imageBytes = payload,
                fileName = "success.jpg",
                mimeType = "image/jpeg",
            )

            assertEquals("success.jpg", result?.fileName)
            assertEquals(
                Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "1"),
                result?.contentUri,
            )
            assertArrayEquals(payload, tempFile.readBytes())
            assertEquals(1, provider.insertedValues.size)
            assertEquals(1, provider.insertedValues.single().getAsInteger(MediaStore.Images.Media.IS_PENDING))
            assertEquals(1, provider.updatedValues.size)
            assertEquals(0, provider.updatedValues.single().second.getAsInteger(MediaStore.Images.Media.IS_PENDING))
            assertTrue(provider.deletedUris.isEmpty())
        } finally {
            tempFile.delete()
        }
    }
}
