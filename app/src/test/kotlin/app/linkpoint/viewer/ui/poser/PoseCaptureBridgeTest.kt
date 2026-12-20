package app.linkpoint.viewer.ui.poser

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PoseCaptureBridgeTest {

    private class FakePosePhotoProvider : ContentProvider() {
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

        override fun getType(uri: Uri): String? = "image/jpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private fun setupFakeProvider(authority: String): Triple<TestLinkpointApp, FakePosePhotoProvider, Uri> {
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(FakePosePhotoProvider::class.java)
            .create(info)
            .get()
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val uri = "content://$authority/photo/1".toUri()
        return Triple(app, provider, uri)
    }

    private fun writeJpegWithExifOrientation(orientation: Int): File {
        val file = File.createTempFile("linkpoint_pose_exif_", ".jpg")
        val bmp = createBitmap(128, 96)
        try {
            bmp.eraseColor(Color.rgb(90, 140, 210))
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, out))
            }
        } finally {
            bmp.recycle()
        }
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        return file
    }

    @Test
    fun exifOrientationToRotationDegreesMapsAllStandardOrientations() {
        assertEquals(0, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_UNDEFINED))
        assertEquals(0, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_NORMAL))
        assertEquals(0, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_FLIP_HORIZONTAL))
        assertEquals(0, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_FLIP_VERTICAL))
        assertEquals(90, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(90, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_TRANSPOSE))
        assertEquals(180, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(270, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_ROTATE_270))
        assertEquals(270, PoseCaptureBridge.exifOrientationToRotationDegrees(ExifInterface.ORIENTATION_TRANSVERSE))
    }

    @Test
    fun readExifRotationDegreesReadsExifFromUriAndFallsBackToZeroOnErrors() {
        val (app, provider, uri) = setupFakeProvider("app.linkpoint.test.pose.exif")
        val cases = listOf(
            ExifInterface.ORIENTATION_NORMAL to 0,
            ExifInterface.ORIENTATION_ROTATE_90 to 90,
            ExifInterface.ORIENTATION_ROTATE_180 to 180,
            ExifInterface.ORIENTATION_ROTATE_270 to 270,
        )
        for ((orientation, expectedDegrees) in cases) {
            val file = writeJpegWithExifOrientation(orientation)
            try {
                provider.openFileBehavior = { _, _ ->
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                assertEquals(
                    expectedDegrees,
                    PoseCaptureBridge.readExifRotationDegrees(app.contentResolver, uri),
                )
            } finally {
                val _ = file.delete()
            }
        }

        provider.openFileBehavior = { _, _ -> throw SecurityException("Denied") }
        assertEquals(0, PoseCaptureBridge.readExifRotationDegrees(app.contentResolver, uri))

        provider.openFileBehavior = { _, _ -> throw FileNotFoundException("Missing") }
        assertEquals(0, PoseCaptureBridge.readExifRotationDegrees(app.contentResolver, uri))
    }

    @Test
    fun detectPoseFromUriReturnsFailureCleanlyWhenBoundedDecodeFails() = runBlocking {
        val (app, provider, uri) = setupFakeProvider("app.linkpoint.test.pose.failure")
        val corruptFile = File.createTempFile("linkpoint_pose_corrupt_", ".jpg")
        val validFile = writeJpegWithExifOrientation(ExifInterface.ORIENTATION_ROTATE_90)
        try {
            corruptFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))

            // Corrupt stream -> zero-dimension bounds -> Result.failure(IOException)
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(corruptFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val corruptResult = PoseCaptureBridge.detectPoseFromUri(app, uri)
            assertTrue("Corrupt image URI must return Result.failure", corruptResult.isFailure)
            assertTrue(corruptResult.exceptionOrNull() is IOException)
            assertNull(corruptResult.exceptionOrNull()?.message)

            // SecurityException -> Result.failure(IOException)
            provider.openFileBehavior = { _, _ ->
                throw SecurityException("Permission revoked")
            }
            val deniedResult = PoseCaptureBridge.detectPoseFromUri(app, uri)
            assertTrue("SecurityException URI must return Result.failure", deniedResult.isFailure)
            assertTrue(deniedResult.exceptionOrNull() is IOException)

            // Second open rejected -> Result.failure(IOException)
            val firstCall = provider.openCalls + 1
            provider.openFileBehavior = { _, callCount ->
                if (callCount == firstCall) {
                    ParcelFileDescriptor.open(validFile, ParcelFileDescriptor.MODE_READ_ONLY)
                } else {
                    throw FileNotFoundException("Provider rejected second open")
                }
            }
            val secondOpenResult = PoseCaptureBridge.detectPoseFromUri(app, uri)
            assertTrue("Second-open failure must return Result.failure", secondOpenResult.isFailure)
            assertTrue(secondOpenResult.exceptionOrNull() is IOException)
        } finally {
            val _ = corruptFile.delete()
            val _ = validFile.delete()
        }
    }
}
