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
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileNotFoundException
import kotlin.io.encoding.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnapshotCaptureLoadUriTest {

    private class FakePhotoPickerProvider : ContentProvider() {
        var openFileBehavior: (Uri, Int) -> ParcelFileDescriptor? = { _, _ -> null }
        var openCalls: Int = 0
            private set

        override fun onCreate(): Boolean = true

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            openCalls += 1
            return openFileBehavior(uri, openCalls)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "image/png"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private fun setupFakeProvider(): Triple<Context, FakePhotoPickerProvider, Uri> {
        val info = ProviderInfo().apply { authority = TEST_AUTHORITY }
        val provider = Robolectric.buildContentProvider(FakePhotoPickerProvider::class.java)
            .create(info)
            .get()
        val appContext = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val uri = Uri.parse("content://$TEST_AUTHORITY/media/1")
        return Triple(appContext, provider, uri)
    }

    private fun writeTempPng(width: Int, height: Int, color: Int = Color.rgb(64, 128, 192)): File {
        val file = File.createTempFile("linkpoint_uri_snapshot_", ".png")
        val bmp = createBitmap(width, height)
        try {
            bmp.eraseColor(color)
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    @Test
    fun loadSnapshotFromUriDecodesValidImageAndPreservesContract() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        val imageFile = writeTempPng(width = 320, height = 180)
        try {
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(imageFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

            assertNotNull("Valid image URI must decode successfully", snapshot)
            val result = snapshot!!
            assertEquals(320, result.width)
            assertEquals(180, result.height)
            assertEquals("image/jpeg", result.mimeType)
            assertEquals("Attached Image", result.sourceLabel)
            assertTrue("JPEG payload must be non-empty", result.jpegBytes.isNotEmpty())
            assertTrue(
                "Thumbnail data URI must be a JPEG data URI",
                result.thumbnailDataUri.startsWith("data:image/jpeg;base64,"),
            )
            val thumbB64 = result.thumbnailDataUri.substringAfter("base64,")
            assertTrue("Thumbnail base64 must not contain line breaks", !thumbB64.contains('\n') && !thumbB64.contains('\r'))
            val decodedThumbBytes = Base64.Mime.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(thumbB64)
            val decodedThumbBmp = BitmapFactory.decodeByteArray(decodedThumbBytes, 0, decodedThumbBytes.size)
            assertNotNull("Decoded thumbnail bytes must be a valid JPEG bitmap", decodedThumbBmp)
            decodedThumbBmp?.recycle()
            assertEquals(2, provider.openCalls)

            val decoded = BitmapFactory.decodeByteArray(result.jpegBytes, 0, result.jpegBytes.size)
            assertNotNull("Encoded JPEG bytes must be decodable", decoded)
            assertEquals(320, decoded.width)
            assertEquals(180, decoded.height)
            decoded.recycle()
        } finally {
            imageFile.delete()
        }
    }

    @Test
    fun loadSnapshotFromUriDownsamplesOversizedImageWithinMaxEdge() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        val imageFile = writeTempPng(width = 2560, height = 1280)
        try {
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(imageFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val snapshot = SnapshotCapture.loadSnapshotFromUri(
                context = context,
                uri = uri,
                maxEdgePx = 640,
            )

            assertNotNull("Oversized image URI must decode and downsample", snapshot)
            val result = snapshot!!
            assertEquals(640, result.width)
            assertEquals(320, result.height)
            assertEquals("Attached Image", result.sourceLabel)
            assertTrue(result.jpegBytes.isNotEmpty())
            assertEquals(2, provider.openCalls)
        } finally {
            imageFile.delete()
        }
    }

    @Test
    fun loadSnapshotFromUriReturnsNullForCorruptImageBytes() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        val corruptFile = File.createTempFile("linkpoint_uri_corrupt_", ".bin")
        try {
            corruptFile.writeBytes("not a valid image payload".toByteArray(Charsets.UTF_8))
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(corruptFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

            assertNull("Corrupt image bytes must return null", snapshot)
            assertEquals(1, provider.openCalls)
        } finally {
            corruptFile.delete()
        }
    }

    @Test
    fun loadSnapshotFromUriReturnsNullWhenStreamIsNull() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        provider.openFileBehavior = { _, _ -> null }

        val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

        assertNull("Null input stream must return null", snapshot)
    }

    @Test
    fun loadSnapshotFromUriReturnsNullWhenOpenThrowsSecurityException() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        provider.openFileBehavior = { _, _ -> throw SecurityException("Permission denied") }

        val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

        assertNull("SecurityException on bounds pass must return null", snapshot)
    }

    @Test
    fun loadSnapshotFromUriReturnsNullWhenPermissionRevokedBeforeDecodePass() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        val imageFile = writeTempPng(width = 160, height = 120)
        try {
            provider.openFileBehavior = { _, callNumber ->
                if (callNumber == 1) {
                    ParcelFileDescriptor.open(imageFile, ParcelFileDescriptor.MODE_READ_ONLY)
                } else {
                    throw SecurityException("URI permission revoked")
                }
            }

            val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

            assertNull("SecurityException on decode pass must return null", snapshot)
            assertEquals(2, provider.openCalls)
        } finally {
            imageFile.delete()
        }
    }

    @Test
    fun loadSnapshotFromUriReturnsNullWhenOpenThrowsFileNotFoundException() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        provider.openFileBehavior = { _, _ -> throw FileNotFoundException("Missing photo") }

        val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

        assertNull("FileNotFoundException must return null", snapshot)
    }

    @Test
    fun loadSnapshotFromUriReturnsNullWhenOpenThrowsIllegalArgumentException() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        provider.openFileBehavior = { _, _ -> throw IllegalArgumentException("Invalid URI") }

        val snapshot = SnapshotCapture.loadSnapshotFromUri(context, uri)

        assertNull("IllegalArgumentException must return null", snapshot)
    }

    @Test
    fun loadSnapshotFromUriRethrowsCancellationException() = runBlocking {
        val (context, provider, uri) = setupFakeProvider()
        provider.openFileBehavior = { _, _ -> throw CancellationException("Cancelled") }

        try {
            val _ = SnapshotCapture.loadSnapshotFromUri(context, uri)
            fail("Expected CancellationException to be rethrown")
        } catch (expected: CancellationException) {
            assertEquals("Cancelled", expected.message)
        }
    }

    companion object {
        private const val TEST_AUTHORITY = "app.linkpoint.test.photopicker"
    }
}
