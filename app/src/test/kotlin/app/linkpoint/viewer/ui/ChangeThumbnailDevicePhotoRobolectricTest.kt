package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.viewer.BoundedBitmapDecoder
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChangeThumbnailDevicePhotoRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakePhotoContentProvider : ContentProvider() {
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

    private enum class QuadrantColor {
        RED,
        GREEN,
        BLUE,
        YELLOW,
    }

    private fun setupFakeProvider(authority: String): Triple<TestLinkpointApp, FakePhotoContentProvider, Uri> {
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(FakePhotoContentProvider::class.java)
            .create(info)
            .get()
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val uri = "content://$authority/photo/1".toUri()
        return Triple(app, provider, uri)
    }

    private fun createQuadrantBitmap(
        width: Int,
        height: Int,
    ): Bitmap {
        val bmp = createBitmap(width, height)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { style = Paint.Style.FILL }
        val halfW = width / 2f
        val halfH = height / 2f

        paint.color = Color.RED
        canvas.drawRect(0f, 0f, halfW, halfH, paint)

        paint.color = Color.GREEN
        canvas.drawRect(halfW, 0f, width.toFloat(), halfH, paint)

        paint.color = Color.BLUE
        canvas.drawRect(0f, halfH, halfW, height.toFloat(), paint)

        paint.color = Color.YELLOW
        canvas.drawRect(halfW, halfH, width.toFloat(), height.toFloat(), paint)

        return bmp
    }

    private fun writeQuadrantJpegWithExif(
        width: Int,
        height: Int,
        orientation: Int,
    ): File {
        val file = File.createTempFile("linkpoint_thumb_exif_", ".jpg")
        val bmp = createQuadrantBitmap(width, height)
        try {
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 95, out))
            }
        } finally {
            bmp.recycle()
        }
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        return file
    }

    private fun writeQuadrantPng(
        width: Int,
        height: Int,
    ): File {
        val file = File.createTempFile("linkpoint_thumb_png_", ".png")
        val bmp = createQuadrantBitmap(width, height)
        try {
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    private fun classifyPixel(pixel: Int): QuadrantColor {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        return when {
            r > 180 && g > 180 && b < 100 -> QuadrantColor.YELLOW
            r > 180 && g < 100 && b < 100 -> QuadrantColor.RED
            r < 100 && g > 180 && b < 100 -> QuadrantColor.GREEN
            r < 100 && g < 100 && b > 180 -> QuadrantColor.BLUE
            else -> error("Unexpected quadrant pixel RGB=($r, $g, $b)")
        }
    }

    private fun assertQuadrants(
        bitmap: Bitmap,
        topLeft: QuadrantColor,
        topRight: QuadrantColor,
        bottomLeft: QuadrantColor,
        bottomRight: QuadrantColor,
    ) {
        val xLeft = bitmap.width / 4
        val xRight = (bitmap.width * 3) / 4
        val yTop = bitmap.height / 4
        val yBottom = (bitmap.height * 3) / 4
        assertEquals("Top-left quadrant mismatch", topLeft, classifyPixel(bitmap.getPixel(xLeft, yTop)))
        assertEquals("Top-right quadrant mismatch", topRight, classifyPixel(bitmap.getPixel(xRight, yTop)))
        assertEquals("Bottom-left quadrant mismatch", bottomLeft, classifyPixel(bitmap.getPixel(xLeft, yBottom)))
        assertEquals("Bottom-right quadrant mismatch", bottomRight, classifyPixel(bitmap.getPixel(xRight, yBottom)))
    }

    @Test
    fun decodeOrientedDeviceThumbnailAppliesAllExifOrientationsCorrectly() {
        val (app, provider, uri) = setupFakeProvider("app.linkpoint.test.thumb.exif.all")

        data class OrientationCase(
            val orientation: Int,
            val expectPortrait: Boolean,
            val tl: QuadrantColor,
            val tr: QuadrantColor,
            val bl: QuadrantColor,
            val br: QuadrantColor,
        )

        val cases = listOf(
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_NORMAL,
                expectPortrait = false,
                tl = QuadrantColor.RED,
                tr = QuadrantColor.GREEN,
                bl = QuadrantColor.BLUE,
                br = QuadrantColor.YELLOW,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_ROTATE_90,
                expectPortrait = true,
                tl = QuadrantColor.BLUE,
                tr = QuadrantColor.RED,
                bl = QuadrantColor.YELLOW,
                br = QuadrantColor.GREEN,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_ROTATE_180,
                expectPortrait = false,
                tl = QuadrantColor.YELLOW,
                tr = QuadrantColor.BLUE,
                bl = QuadrantColor.GREEN,
                br = QuadrantColor.RED,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_ROTATE_270,
                expectPortrait = true,
                tl = QuadrantColor.GREEN,
                tr = QuadrantColor.YELLOW,
                bl = QuadrantColor.RED,
                br = QuadrantColor.BLUE,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                expectPortrait = false,
                tl = QuadrantColor.GREEN,
                tr = QuadrantColor.RED,
                bl = QuadrantColor.YELLOW,
                br = QuadrantColor.BLUE,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_FLIP_VERTICAL,
                expectPortrait = false,
                tl = QuadrantColor.BLUE,
                tr = QuadrantColor.YELLOW,
                bl = QuadrantColor.RED,
                br = QuadrantColor.GREEN,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_TRANSPOSE,
                expectPortrait = true,
                tl = QuadrantColor.RED,
                tr = QuadrantColor.BLUE,
                bl = QuadrantColor.GREEN,
                br = QuadrantColor.YELLOW,
            ),
            OrientationCase(
                orientation = ExifInterface.ORIENTATION_TRANSVERSE,
                expectPortrait = true,
                tl = QuadrantColor.YELLOW,
                tr = QuadrantColor.GREEN,
                bl = QuadrantColor.BLUE,
                br = QuadrantColor.RED,
            ),
        )

        for (case in cases) {
            val file = writeQuadrantJpegWithExif(width = 400, height = 200, orientation = case.orientation)
            var result: Bitmap? = null
            try {
                provider.openFileBehavior = { _, _ ->
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                result = decodeOrientedDeviceThumbnail(app.contentResolver, uri)
                assertNotNull("Expected decoded bitmap for orientation ${case.orientation}", result)
                val bmp = requireNotNull(result)
                assertFalse("Returned bitmap must not be recycled", bmp.isRecycled)
                assertTrue("Width ${bmp.width} must fit within MAX_THUMB_WIDTH", bmp.width <= OutfitLookbookStore.MAX_THUMB_WIDTH)
                assertTrue("Height ${bmp.height} must fit within MAX_THUMB_HEIGHT", bmp.height <= OutfitLookbookStore.MAX_THUMB_HEIGHT)
                if (case.expectPortrait) {
                    assertTrue(
                        "Orientation ${case.orientation} should produce portrait (${bmp.width}x${bmp.height})",
                        bmp.height > bmp.width,
                    )
                } else {
                    assertTrue(
                        "Orientation ${case.orientation} should produce landscape (${bmp.width}x${bmp.height})",
                        bmp.width > bmp.height,
                    )
                }
                assertQuadrants(bmp, case.tl, case.tr, case.bl, case.br)
            } finally {
                if (result != null && !result.isRecycled) {
                    result.recycle()
                }
                val _ = file.delete()
            }
        }
    }

    @Test
    fun decodeOrientedDeviceThumbnailSwapsDecodeBoundsFor90And270Rotations() {
        val (app, provider, uri) = setupFakeProvider("app.linkpoint.test.thumb.exif.bounds")
        val rotated90File = writeQuadrantJpegWithExif(
            width = 1280,
            height = 960,
            orientation = ExifInterface.ORIENTATION_ROTATE_90,
        )
        val normalFile = writeQuadrantJpegWithExif(
            width = 1280,
            height = 960,
            orientation = ExifInterface.ORIENTATION_NORMAL,
        )
        var rotatedResult: Bitmap? = null
        var normalResult: Bitmap? = null
        try {
            val recordedBounds = mutableListOf<Pair<Int, Int>>()
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(rotated90File, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            rotatedResult = decodeOrientedDeviceThumbnail(
                contentResolver = app.contentResolver,
                uri = uri,
                decodeUri = { resolver, targetUri, maxW, maxH ->
                    val _ = recordedBounds.add(maxW to maxH)
                    BoundedBitmapDecoder.decodeUri(
                        contentResolver = resolver,
                        uri = targetUri,
                        maxWidthPx = maxW,
                        maxHeightPx = maxH,
                        preserveMinimumResolution = true,
                    )
                },
            )
            assertEquals(
                listOf(OutfitLookbookStore.MAX_THUMB_HEIGHT to OutfitLookbookStore.MAX_THUMB_WIDTH),
                recordedBounds,
            )
            val portrait = requireNotNull(rotatedResult)
            assertEquals(240, portrait.width)
            assertEquals(320, portrait.height)

            recordedBounds.clear()
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(normalFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            normalResult = decodeOrientedDeviceThumbnail(
                contentResolver = app.contentResolver,
                uri = uri,
                decodeUri = { resolver, targetUri, maxW, maxH ->
                    val _ = recordedBounds.add(maxW to maxH)
                    BoundedBitmapDecoder.decodeUri(
                        contentResolver = resolver,
                        uri = targetUri,
                        maxWidthPx = maxW,
                        maxHeightPx = maxH,
                        preserveMinimumResolution = true,
                    )
                },
            )
            assertEquals(
                listOf(OutfitLookbookStore.MAX_THUMB_WIDTH to OutfitLookbookStore.MAX_THUMB_HEIGHT),
                recordedBounds,
            )
            val landscape = requireNotNull(normalResult)
            assertEquals(256, landscape.width)
            assertEquals(192, landscape.height)
        } finally {
            if (rotatedResult != null && !rotatedResult.isRecycled) rotatedResult.recycle()
            if (normalResult != null && !normalResult.isRecycled) normalResult.recycle()
            val _ = rotated90File.delete()
            val _ = normalFile.delete()
        }
    }

    @Test
    fun decodeOrientedDeviceThumbnailHandlesPngWithoutExifAndUnreadableExifStreams() {
        val (app, provider, uri) = setupFakeProvider("app.linkpoint.test.thumb.exif.fallback")
        val pngFile = writeQuadrantPng(width = 320, height = 160)
        var pngResult: Bitmap? = null
        var fallbackResult: Bitmap? = null
        try {
            // PNG has no EXIF orientation header -> defaults to NORMAL
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(pngFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            pngResult = decodeOrientedDeviceThumbnail(app.contentResolver, uri)
            val pngBmp = requireNotNull(pngResult)
            assertEquals(256, pngBmp.width)
            assertEquals(128, pngBmp.height)
            assertQuadrants(
                pngBmp,
                topLeft = QuadrantColor.RED,
                topRight = QuadrantColor.GREEN,
                bottomLeft = QuadrantColor.BLUE,
                bottomRight = QuadrantColor.YELLOW,
            )

            // First open (EXIF read) throws IOException; subsequent opens (decode) succeed
            val exifCall = provider.openCalls + 1
            provider.openFileBehavior = { _, callCount ->
                if (callCount == exifCall) {
                    throw FileNotFoundException("EXIF stream unavailable")
                } else {
                    ParcelFileDescriptor.open(pngFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            }
            fallbackResult = decodeOrientedDeviceThumbnail(app.contentResolver, uri)
            val fallbackBmp = requireNotNull(fallbackResult)
            assertEquals(256, fallbackBmp.width)
            assertEquals(128, fallbackBmp.height)

            // Direct readExifOrientation fallbacks for SecurityException, IllegalArgumentException, null stream
            provider.openFileBehavior = { _, _ -> throw SecurityException("Denied") }
            assertEquals(ExifInterface.ORIENTATION_NORMAL, readExifOrientation(app.contentResolver, uri))

            provider.openFileBehavior = { _, _ -> throw IllegalArgumentException("Bad URI") }
            assertEquals(ExifInterface.ORIENTATION_NORMAL, readExifOrientation(app.contentResolver, uri))

            provider.openFileBehavior = { _, _ -> null }
            assertEquals(ExifInterface.ORIENTATION_NORMAL, readExifOrientation(app.contentResolver, uri))
        } finally {
            if (pngResult != null && !pngResult.isRecycled) pngResult.recycle()
            if (fallbackResult != null && !fallbackResult.isRecycled) fallbackResult.recycle()
            val _ = pngFile.delete()
        }
    }

    @Test
    fun decodeOrientedDeviceThumbnailRecyclesIntermediatesOnSuccessAndFailure() {
        val (app, provider, uri) = setupFakeProvider("app.linkpoint.test.thumb.exif.recycle")
        val rotatedFile = writeQuadrantJpegWithExif(
            width = 400,
            height = 200,
            orientation = ExifInterface.ORIENTATION_ROTATE_90,
        )
        var finalBitmap: Bitmap? = null
        try {
            provider.openFileBehavior = { _, _ ->
                ParcelFileDescriptor.open(rotatedFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            // 1. Success path: sampled -> rotated -> downscaled; both intermediates must be recycled
            val sampledSuccess = createQuadrantBitmap(400, 200)
            var rotatedSuccess: Bitmap? = null
            finalBitmap = decodeOrientedDeviceThumbnail(
                contentResolver = app.contentResolver,
                uri = uri,
                decodeUri = { _, _, _, _ -> sampledSuccess },
                downscale = { oriented, maxW, maxH ->
                    rotatedSuccess = oriented
                    OutfitLookbookStore.downscaleThumbnail(oriented, maxW, maxH)
                },
            )
            assertNotNull(finalBitmap)
            assertNotNull(rotatedSuccess)
            assertTrue("Sampled bitmap must be recycled after rotation", sampledSuccess.isRecycled)
            assertTrue("Rotated intermediate must be recycled after downscale", requireNotNull(rotatedSuccess).isRecycled)
            assertFalse("Returned thumbnail must stay live", requireNotNull(finalBitmap).isRecycled)

            // 2. Exception path during downscale: both sampled and rotated must be recycled
            val sampledOnError = createQuadrantBitmap(400, 200)
            var rotatedOnError: Bitmap? = null
            try {
                val _ = decodeOrientedDeviceThumbnail(
                    contentResolver = app.contentResolver,
                    uri = uri,
                    decodeUri = { _, _, _, _ -> sampledOnError },
                    downscale = { oriented, _, _ ->
                        rotatedOnError = oriented
                        throw CancellationException("Simulated cancellation during downscale")
                    },
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // expected
            }
            assertTrue("Sampled bitmap must be recycled on cancellation", sampledOnError.isRecycled)
            assertTrue("Rotated intermediate must be recycled on cancellation", requireNotNull(rotatedOnError).isRecycled)
        } finally {
            if (finalBitmap != null && !finalBitmap.isRecycled) finalBitmap.recycle()
            val _ = rotatedFile.delete()
        }
    }

    @Test
    fun devicePhotoPickerUsesPickVisualMediaImageOnlyAndShowsUnavailableBannerOnActivityNotFound() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = UUID.fromString("00000000-0000-4000-8000-000000003001"),
            parentId = UUID.fromString("00000000-0000-4000-8000-000000003002"),
            name = "Photo Picker Outfit",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )
        var launchedContract: ActivityResultContract<*, *>? = null
        var launchedInput: Any? = null
        val failingRegistryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    launchedContract = contract
                    launchedInput = input
                    throw ActivityNotFoundException("No system photo picker installed")
                }
            }
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides failingRegistryOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    ChangeThumbnailSheet(
                        host = app.host,
                        target = ChangeThumbnailTarget.OutfitFolder(outfit),
                        onDismiss = {},
                        onStatusMessage = { _, _ -> },
                        aisSupportedOverride = true,
                        onRequestUploadQuote = { name ->
                            AssetUploadQuote(
                                assetType = "texture",
                                inventoryType = "texture",
                                assetTypeCode = 0,
                                invTypeCode = 0,
                                folderId = UUID.randomUUID(),
                                name = name,
                                description = "Thumbnail",
                                nextOwnerMask = 0x7FFFFFFF,
                                uploaderUrl = "https://sim.example.test/upload/picker",
                                uploadPrice = 10,
                            )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("change_thumbnail_source_device").performClick()
        composeRule.waitForIdle()

        assertTrue(
            "Expected PickVisualMedia contract but got $launchedContract",
            launchedContract is ActivityResultContracts.PickVisualMedia,
        )
        val request = launchedInput as? PickVisualMediaRequest
        assertNotNull("Expected PickVisualMediaRequest input", request)
        assertEquals(
            ActivityResultContracts.PickVisualMedia.ImageOnly,
            requireNotNull(request).mediaType,
        )
        val _ = composeRule.onNodeWithTag("change_thumbnail_inline_status")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.picker_photo_unavailable))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun devicePhotoPickerIgnoresCancelledNullUriWithoutErrorBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = UUID.fromString("00000000-0000-4000-8000-000000003003"),
            parentId = UUID.fromString("00000000-0000-4000-8000-000000003002"),
            name = "Cancelled Picker Outfit",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )
        val quoteRequests = AtomicInteger(0)
        val cancellingRegistryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    val _ = dispatchResult(requestCode, null)
                }
            }
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides cancellingRegistryOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    ChangeThumbnailSheet(
                        host = app.host,
                        target = ChangeThumbnailTarget.OutfitFolder(outfit),
                        onDismiss = {},
                        onStatusMessage = { _, _ -> },
                        aisSupportedOverride = true,
                        onRequestUploadQuote = { name ->
                            val _ = quoteRequests.incrementAndGet()
                            AssetUploadQuote(
                                assetType = "texture",
                                inventoryType = "texture",
                                assetTypeCode = 0,
                                invTypeCode = 0,
                                folderId = UUID.randomUUID(),
                                name = name,
                                description = "Thumbnail",
                                nextOwnerMask = 0x7FFFFFFF,
                                uploaderUrl = "https://sim.example.test/upload/cancel",
                                uploadPrice = 10,
                            )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("change_thumbnail_source_device").performClick()
        composeRule.waitForIdle()

        assertEquals(0, quoteRequests.get())
        assertTrue(
            composeRule.onAllNodesWithTag("change_thumbnail_inline_status")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }
}
