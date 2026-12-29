package app.linkpoint.viewer.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioRecord
import android.media.AudioTrack
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.camera.core.ImageCapture
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.audio.MicPcmCaptureBuffer
import app.linkpoint.core.image.LocalTextureEntry
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Offline Robolectric Compose UI and unit tests verifying:
 * 1. `AssetUploadScreen` exposes `Capture Camera` under the Image tab and `Record Mic` under the
 *    Sound tab with accessible `>= 48.dp` touch targets.
 * 2. Promoting a session Local Texture pre-fills `AssetUploadScreen` and displays the promotion banner.
 * 3. `CameraTextureCaptureDialog` binds once per lens/retry, does not rebind on `captureBusy` or
 *    `tilePreviewEnabled`, renders a busy Snap state, and recovers from bind errors via inline Retry.
 * 4. `AssetUploadCaptureDialogs` encodes PNG off the main thread and recycles the bitmap in `finally`.
 * 5. `MicSoundRecorderDialog` surfaces negative read codes, empty captures, and uninitialized
 *    `AudioTrack` errors, reports playback progress, confirms discard, and encodes WAV off-main-thread.
 * 6. `LocalTexturePickerSheet` guards imports while busy, renders fixed `44.dp` thumbnail slots,
 *    supports timed Undo on removal, and stays open with an error when apply returns `false`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class CameraMicLocalTextureComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun uploadStudioShowsCaptureCameraAndRecordMicButtons() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AssetUploadScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()

        // Switch to Image tab -> Capture Camera button appears alongside Photo Picker & Files
        composeRule.onNodeWithTag("upload_kind_image").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("upload_capture_camera_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("upload_pick_photo_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Switch to Sound tab -> Record Mic button appears alongside File Picker
        composeRule.onNodeWithTag("upload_kind_sound").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("upload_record_mic_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("upload_pick_file_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun uploadStudioPreFillsLocalTexturePromotionBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val pngBytes = LocalTextureBitmapHelper.encodeBitmapToPngBytes(
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
        )
        val (entry, _) = host.session.localTextures.register(
            displayName = "Mossy Stone",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x55 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        try {
            host.promoteLocalTextureToUpload(entry.id)
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    AssetUploadScreen(host = host)
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("upload_local_texture_promoted_banner").assertIsDisplayed()
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun cameraCaptureDialogBindsOnceAndSupportsRetryAndBusyIndicator() {
        val bindCalls = AtomicInteger(0)
        var pendingSnapSuccess: ((Bitmap) -> Unit)? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CameraTextureCaptureDialog(
                    onCaptured = { _, _ -> },
                    onDismiss = {},
                    cameraBinder = { _, _, _, onBound, onError ->
                        val attempt = bindCalls.incrementAndGet()
                        if (attempt == 1) {
                            onError("Simulated camera bind failure")
                        } else {
                            onBound(ImageCapture.Builder().build())
                        }
                    },
                    onSnapAction = { _, onSuccess, _ ->
                        pendingSnapSuccess = onSuccess
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // First bind fails -> error text and inline Retry button are shown, Snap is disabled.
        assertEquals(1, bindCalls.get())
        composeRule.onNodeWithTag("camera_capture_error").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_capture_retry_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("camera_capture_snap_btn").assertIsNotEnabled()

        // Clicking Retry clears the error and re-attempts binding once.
        composeRule.onNodeWithTag("camera_capture_retry_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(2, bindCalls.get())
        assertEquals(0, composeRule.onAllNodesWithTag("camera_capture_error").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("camera_capture_snap_btn").assertIsEnabled()

        // Tapping Snap enters captureBusy without rebinding CameraX.
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("camera_capture_snap_btn").performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertEquals(2, bindCalls.get())
            composeRule.onNodeWithTag("camera_capture_snap_busy", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("camera_capture_snap_btn").assertIsNotEnabled()

            // Delivering captured bitmap clears captureBusy so we can resume autoAdvance.
            val captured = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            composeRule.runOnUiThread {
                pendingSnapSuccess?.invoke(captured)
            }
            composeRule.mainClock.advanceTimeBy(100L)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("camera_capture_tile_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("camera_capture_tile_grid").assertIsDisplayed()
        assertEquals(2, bindCalls.get())
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun assetUploadCaptureDialogsEncodesPngOffMainThreadAndRecyclesBitmap() {
        val capturedBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val encodeStarted = CountDownLatch(1)
        val allowEncodeFinish = CountDownLatch(1)
        val ranOnMainThread = AtomicBoolean(true)
        var deliveredBytes: ByteArray? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AssetUploadCaptureDialogs(
                    showCameraCaptureDialog = true,
                    showMicRecordDialog = false,
                    onCameraCaptured = { bytes, _ -> deliveredBytes = bytes },
                    onDismissCamera = {},
                    onMicRecorded = { _, _ -> },
                    onDismissMic = {},
                    initialCameraBitmap = capturedBitmap,
                    pngEncoder = { bmp ->
                        ranOnMainThread.set(Looper.myLooper() == Looper.getMainLooper())
                        encodeStarted.countDown()
                        val _ = allowEncodeFinish.await(5, TimeUnit.SECONDS)
                        LocalTextureBitmapHelper.encodeBitmapToPngBytes(bmp)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("camera_capture_use_btn").performClick()
            assertTrue("PNG encoding did not start", encodeStarted.await(5, TimeUnit.SECONDS))
            composeRule.mainClock.advanceTimeByFrame()

            // While encoding on Dispatchers.Default, busy indicator is shown and button is disabled.
            composeRule.onNodeWithTag("camera_capture_use_busy", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("camera_capture_use_btn").assertIsNotEnabled()

            allowEncodeFinish.countDown()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) { deliveredBytes != null }

        assertFalse("PNG encoding must run off the main thread", ranOnMainThread.get())
        assertTrue("Captured bitmap must be recycled in finally", capturedBitmap.isRecycled)
        assertTrue("Encoded PNG bytes should be non-empty", deliveredBytes!!.isNotEmpty())
    }

    @Test
    fun micCaptureAndPlaybackLoopsValidateErrorsAndReportProgress() = runBlocking {
        // Negative AudioRecord.read code returns failure.
        val bufferForError = MicPcmCaptureBuffer()
        val readErr = captureMicPcmLoop(
            captureBuffer = bufferForError,
            isRecordingActive = { true },
            readChunk = { AudioRecord.ERROR_INVALID_OPERATION },
            readErrorMessage = { code -> "Read failed ($code)" },
            emptyCaptureMessage = "Empty capture",
            onProgress = { _, _, _ -> },
        )
        assertTrue(readErr.isFailure)
        assertEquals("Read failed (${AudioRecord.ERROR_INVALID_OPERATION})", readErr.exceptionOrNull()?.message)

        // Zero-sample capture returns failure.
        val bufferForEmpty = MicPcmCaptureBuffer()
        val emptyErr = captureMicPcmLoop(
            captureBuffer = bufferForEmpty,
            isRecordingActive = { false },
            readChunk = { 0 },
            readErrorMessage = { code -> "Read failed ($code)" },
            emptyCaptureMessage = "Empty capture",
            onProgress = { _, _, _ -> },
        )
        assertTrue(emptyErr.isFailure)
        assertEquals("Empty capture", emptyErr.exceptionOrNull()?.message)

        // Uninitialized AudioTrack returns failure without invoking play().
        val pcm = ShortArray(4096) { 1000 }
        var playInvoked = false
        val uninitErr = playMicPcmLoop(
            pcm = pcm,
            trackState = AudioTrack.STATE_UNINITIALIZED,
            isPlaybackActive = { true },
            startPlay = { playInvoked = true },
            writeChunk = { _, _, count -> count },
            playbackFailedMessage = "Playback failed",
            onProgress = {},
        )
        assertTrue(uninitErr.isFailure)
        assertFalse(playInvoked)

        // Initialized AudioTrack publishes progress up to 1.0f.
        val progressValues = mutableListOf<Float>()
        val ok = playMicPcmLoop(
            pcm = pcm,
            trackState = AudioTrack.STATE_INITIALIZED,
            isPlaybackActive = { true },
            startPlay = { playInvoked = true },
            writeChunk = { _, _, count -> count },
            playbackFailedMessage = "Playback failed",
            onProgress = { progressValues.add(it) },
        )
        assertTrue(ok.isSuccess)
        assertTrue(playInvoked)
        assertEquals(2, progressValues.size)
        assertEquals(0.5f, progressValues[0], 0.01f)
        assertEquals(1.0f, progressValues[1], 0.01f)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun micDialogConfirmsDiscardSurfacesErrorsAndEncodesWavOffMainThread() {
        val samplePcm = ShortArray(4410) { 1200 }
        var dismissed = false
        val wavEncodeStarted = CountDownLatch(1)
        val allowWavFinish = CountDownLatch(1)
        val ranOnMainThread = AtomicBoolean(true)
        var recordedWav: ByteArray? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                MicSoundRecorderDialog(
                    onRecorded = { bytes, _ -> recordedWav = bytes },
                    onDismiss = { dismissed = true },
                    initialRecordedPcm = samplePcm,
                    playbackRunner = { _, _, _ ->
                        Result.failure(IllegalStateException("AudioTrack unavailable"))
                    },
                    wavEncoder = { pcm ->
                        ranOnMainThread.set(Looper.myLooper() == Looper.getMainLooper())
                        wavEncodeStarted.countDown()
                        val _ = allowWavFinish.await(5, TimeUnit.SECONDS)
                        MicPcmCaptureBuffer.encodePcm16MonoToWav(pcm)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Playback error surfaces recorderError.
        composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_error").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("mic_record_error").assertIsDisplayed()

        // Closing with an unsaved clip asks for confirmation; Keep Recording keeps dialog open.
        composeRule.onNodeWithTag("mic_record_cancel_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mic_record_discard_keep_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertFalse(dismissed)

        // Encoding WAV runs off the main thread and displays busy state.
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("mic_record_use_btn").performClick()
            assertTrue("WAV encoding did not start", wavEncodeStarted.await(5, TimeUnit.SECONDS))
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("mic_record_use_busy", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("mic_record_use_btn").assertIsNotEnabled()

            allowWavFinish.countDown()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) { recordedWav != null }
        assertFalse("WAV encoding must run off the main thread", ranOnMainThread.get())
        assertNotNull(recordedWav)
        assertTrue(recordedWav!!.size > 44)

        // Confirming discard invokes onDismiss.
        composeRule.onNodeWithTag("mic_record_cancel_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mic_record_discard_confirm_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerSheetRendersActionsAndHandlesApplyAndUpload() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val pngBytes = LocalTextureBitmapHelper.encodeBitmapToPngBytes(
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
        )
        val (entry, _) = host.session.localTextures.register(
            displayName = "Wood Plank",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x77 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        var appliedEntry: LocalTextureEntry? = null
        var promotedId: UUID? = null
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    LocalTexturePickerSheet(
                        host = host,
                        onApplyLocalTexture = {
                            appliedEntry = it
                            true
                        },
                        onPromoteToUpload = { promotedId = it },
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("local_texture_pick_photo_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("local_texture_capture_camera_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("local_texture_thumb_${entry.id}")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(44.dp)

            composeRule.onNodeWithTag("local_texture_apply_btn").performClick()
            composeRule.waitForIdle()
            assertEquals(entry.id, appliedEntry?.id)

            composeRule.onNodeWithTag("local_texture_upload_btn").performClick()
            composeRule.waitForIdle()
            assertEquals(entry.id, promotedId)
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerSheetKeepsOpenOnApplyFailureAndSupportsUndoAndBusyGuard() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val pngBytes = LocalTextureBitmapHelper.encodeBitmapToPngBytes(
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
        )
        val (entry, _) = host.session.localTextures.register(
            displayName = "Brick Wall",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x44 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        var dismissed = false
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    LocalTexturePickerSheet(
                        host = host,
                        onApplyLocalTexture = { false },
                        onPromoteToUpload = {},
                        onDismiss = { dismissed = true },
                        undoTimeoutMs = 5_000L,
                    )
                }
            }
            composeRule.waitForIdle()

            // Returning false from apply keeps the sheet open and displays error banner.
            composeRule.onNodeWithTag("local_texture_apply_btn").performClick()
            composeRule.waitForIdle()
            assertFalse(dismissed)
            composeRule.onNodeWithTag("local_texture_picker_error").assertIsDisplayed()

            // Removing defers host.removeLocalTexture and shows Undo banner.
            composeRule.onNodeWithTag("local_texture_remove_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("local_texture_undo_banner").assertIsDisplayed()
            composeRule.onNodeWithTag("local_texture_undo_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            assertEquals(1, host.session.localTextures.activeEntries.value.size)

            // Tapping Undo restores the entry without evicting it.
            composeRule.onNodeWithTag("local_texture_undo_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("local_texture_entry_${entry.id}").assertIsDisplayed()
            assertEquals(1, host.session.localTextures.activeEntries.value.size)

            // Removing again and closing commits the pending deletion.
            composeRule.onNodeWithTag("local_texture_remove_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("local_texture_picker_close").performClick()
            composeRule.waitForIdle()
            assertTrue(dismissed)
            assertTrue(host.session.localTextures.activeEntries.value.isEmpty())
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun constrainedRegisterBitmapCapsTo256WithoutResidentPngAndPromotesLazily() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val constrainedRegistry = LocalTextureRegistry.forDeviceTier(DeviceTier.CONSTRAINED)
        val source1024 = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
        try {
            val (entry, _) = LocalTextureBitmapHelper.registerBitmap(
                registry = constrainedRegistry,
                bitmap = source1024,
                displayName = "Constrained Photo",
            )
            assertEquals(256, entry.width)
            assertEquals(256, entry.height)
            assertEquals(0, entry.pngBytes.size)
            assertTrue(constrainedRegistry.totalResidentBytes <= LocalTextureRegistry.CONSTRAINED_MAX_TOTAL_BYTES)

            // Thumbnail rasterizes from RGBA8 mip chain sized to 44dp target without needing pngBytes.
            val thumb = LocalTextureBitmapHelper.createThumbnailBitmap(entry, targetSizePx = 88)
            assertNotNull(thumb)
            assertTrue(thumb!!.width <= 88 && thumb.height <= 88)
            thumb.recycle()

            // Lazy PNG encoding supplies valid PNG bytes for Upload Studio promotion.
            val lazyPng = LocalTextureBitmapHelper.encodeTextureDataToPngBytes(entry.textureData)
            assertTrue("Lazy PNG bytes must be non-empty", lazyPng.isNotEmpty())

            // Promote an entry with empty pngBytes into Upload Studio and verify the promotion banner renders.
            val (sessionEntry, _) = host.session.localTextures.register(
                displayName = "Lazy Upload",
                width = 16,
                height = 16,
                rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x66 },
                hasAlpha = false,
                pngBytes = ByteArray(0),
            )
            assertEquals(0, sessionEntry.pngBytes.size)
            host.promoteLocalTextureToUpload(sessionEntry.id)
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    AssetUploadScreen(host = host)
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("upload_local_texture_promoted_banner").assertIsDisplayed()
        } finally {
            if (!source1024.isRecycled) source1024.recycle()
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerSheetDisablesImportControlsWhileBusy() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    LocalTexturePickerSheet(
                        host = host,
                        onApplyLocalTexture = { true },
                        onPromoteToUpload = {},
                        onDismiss = {},
                        initialImporting = true,
                    )
                }
            }
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithTag("local_texture_import_progress").assertIsDisplayed()
            composeRule.onNodeWithTag("local_texture_pick_photo_btn").assertIsNotEnabled()
            composeRule.onNodeWithTag("local_texture_capture_camera_btn").assertIsNotEnabled()
            composeRule.onNodeWithTag("local_texture_picker_close").assertIsNotEnabled()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun uploadStudioShowsCameraUnavailableWithoutPromptWhenFeatureAbsent() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AssetUploadScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("upload_kind_image").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_capture_camera_btn").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("upload_parse_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.upload_camera_unavailable))
        composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun uploadStudioCameraPermanentDenialOpensSettingsAndAutoResumesOnGrant() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        host.markCameraPermissionRequested()

        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    AssetUploadScreen(host = host)
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("upload_kind_image").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_capture_camera_btn").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.camera_permission_recovery_texture_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("camera_permission_open_settings_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), started.data)

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_capture_cancel_btn").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun uploadStudioMicPermanentDenialOpensSettingsAndAutoResumesOnGrant() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        host.markMicrophonePermissionRequested()

        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    AssetUploadScreen(host = host)
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("upload_kind_sound").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_record_mic_btn").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.mic_permission_recovery_sound_upload_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("mic_permission_open_settings_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), started.data)

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("mic_record_cancel_btn").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerShowsCameraUnavailableWithoutPromptWhenFeatureAbsent() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LocalTexturePickerSheet(
                    host = app.host,
                    onApplyLocalTexture = { true },
                    onPromoteToUpload = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_texture_capture_camera_btn").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_texture_picker_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.upload_camera_unavailable))
        composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerCameraPermanentDenialOpensSettingsAndAutoResumesOnGrant() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        host.markCameraPermissionRequested()

        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    LocalTexturePickerSheet(
                        host = host,
                        onApplyLocalTexture = { true },
                        onPromoteToUpload = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_texture_capture_camera_btn").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("camera_permission_open_settings_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), started.data)

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_capture_cancel_btn").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun uploadStudioAndLocalTextureDismissingRecoveryPreservesFallbackErrors() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        host.markCameraPermissionRequested()
        host.markMicrophonePermissionRequested()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AssetUploadScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Camera recovery dismiss -> upload_camera_permission_denied
        val _ = composeRule.onNodeWithTag("upload_kind_image").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_capture_camera_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("camera_permission_dismiss_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_parse_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.upload_camera_permission_denied))

        // Mic recovery dismiss -> upload_mic_permission_denied
        val _ = composeRule.onNodeWithTag("upload_kind_sound").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_record_mic_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_permission_dismiss_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("upload_parse_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.upload_mic_permission_denied))
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerDismissingRecoveryPreservesFallbackError() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        host.markCameraPermissionRequested()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LocalTexturePickerSheet(
                    host = host,
                    onApplyLocalTexture = { true },
                    onPromoteToUpload = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_texture_capture_camera_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("camera_permission_dismiss_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_texture_picker_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.upload_camera_permission_denied))
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun cameraCaptureDialogKeepsErrorVisibleWithoutRebindingAndAllowsRetry() {
        var bindCount = 0
        var captureAttempt = 0
        val retryBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val fakeBinder: CameraSessionBinder = { _, _, _, _, _, onBound, _ ->
            bindCount++
            onBound(
                object : CameraCaptureHandle {
                    override fun takePicture(
                        onSuccess: (Bitmap) -> Unit,
                        onError: (Throwable) -> Unit,
                    ) {
                        captureAttempt++
                        if (captureAttempt == 1) {
                            onError(IllegalStateException("Capture failed"))
                        } else {
                            onSuccess(retryBitmap)
                        }
                    }
                },
            )
            val unbind: () -> Unit = {}
            unbind
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CameraTextureCaptureDialog(
                    onCaptured = { _, _ -> },
                    onDismiss = {},
                    cameraSessionBinder = fakeBinder,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, bindCount)
        composeRule.onNodeWithTag("camera_capture_snap_btn")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        // Error stays visible, CameraX does not rebind, and Snap remains enabled for retry.
        composeRule.onNodeWithTag("camera_capture_error")
            .assertIsDisplayed()
            .assertTextEquals("Capture failed")
        assertEquals(1, bindCount)
        composeRule.onNodeWithTag("camera_capture_snap_btn")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("camera_capture_preview_surface").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_capture_error").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun cameraCaptureDialogDisablesSnapOnBindFailureWithoutRebinding() {
        var bindCount = 0
        val failingBinder: CameraSessionBinder = { _, _, _, _, _, _, onError ->
            bindCount++
            onError(IllegalStateException("No camera available"))
            val unbind: () -> Unit = {}
            unbind
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CameraTextureCaptureDialog(
                    onCaptured = { _, _ -> },
                    onDismiss = {},
                    cameraSessionBinder = failingBinder,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, bindCount)
        composeRule.onNodeWithTag("camera_capture_error")
            .assertIsDisplayed()
            .assertTextEquals("No camera available")
        composeRule.onNodeWithTag("camera_capture_snap_btn").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun cameraCaptureDialogRecyclesPreviewBitmapOnRetakeAndDismiss() {
        val firstBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val secondBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        var bindCount = 0
        var unbindCount = 0
        var captureCount = 0
        var showDialog by mutableStateOf(true)

        val fakeBinder: CameraSessionBinder = { _, _, _, _, _, onBound, _ ->
            bindCount++
            onBound(
                object : CameraCaptureHandle {
                    override fun takePicture(
                        onSuccess: (Bitmap) -> Unit,
                        onError: (Throwable) -> Unit,
                    ) {
                        captureCount++
                        onSuccess(if (captureCount == 1) firstBitmap else secondBitmap)
                    }
                },
            )
            val unbind: () -> Unit = { unbindCount++ }
            unbind
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (showDialog) {
                    CameraTextureCaptureDialog(
                        onCaptured = { _, _ -> },
                        onDismiss = { showDialog = false },
                        cameraSessionBinder = fakeBinder,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Snap first photo -> preview displayed, bitmap live.
        composeRule.onNodeWithTag("camera_capture_snap_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("camera_capture_preview_surface").assertIsDisplayed()
        assertFalse(firstBitmap.isRecycled)

        // Tap Retake -> first bitmap is recycled and viewfinder rebinds.
        composeRule.onNodeWithTag("camera_capture_retake_btn").performClick()
        composeRule.waitForIdle()
        assertTrue("Retake must recycle unconfirmed preview bitmap", firstBitmap.isRecycled)
        assertEquals(2, bindCount)
        assertEquals(1, unbindCount)

        // Snap second photo, then dismiss dialog -> second bitmap is recycled.
        composeRule.onNodeWithTag("camera_capture_snap_btn").performClick()
        composeRule.waitForIdle()
        assertFalse(secondBitmap.isRecycled)

        composeRule.onNodeWithTag("camera_capture_cancel_btn").performClick()
        composeRule.waitForIdle()
        assertTrue("Dismissing dialog must recycle unconfirmed preview bitmap", secondBitmap.isRecycled)
        assertEquals(2, unbindCount)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun cameraCaptureDialogTransfersOwnershipOnUsePhotoAndRecyclesLateDelivery() {
        val confirmedBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        var deliveredBitmap: Bitmap? = null
        var showDialog by mutableStateOf(true)

        val confirmBinder: CameraSessionBinder = { _, _, _, _, _, onBound, _ ->
            onBound(
                object : CameraCaptureHandle {
                    override fun takePicture(
                        onSuccess: (Bitmap) -> Unit,
                        onError: (Throwable) -> Unit,
                    ) {
                        onSuccess(confirmedBitmap)
                    }
                },
            )
            val unbind: () -> Unit = {}
            unbind
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (showDialog) {
                    CameraTextureCaptureDialog(
                        onCaptured = { bmp, _ ->
                            deliveredBitmap = bmp
                            showDialog = false
                        },
                        onDismiss = { showDialog = false },
                        cameraSessionBinder = confirmBinder,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("camera_capture_snap_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("camera_capture_use_btn").performClick()
        composeRule.waitForIdle()

        try {
            assertSame(confirmedBitmap, deliveredBitmap)
            assertFalse("Confirmed bitmap ownership transfers to caller without recycling", confirmedBitmap.isRecycled)
        } finally {
            if (!confirmedBitmap.isRecycled) confirmedBitmap.recycle()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun cameraCaptureDialogRecyclesLateBitmapDeliveredAfterDispose() {
        var pendingSuccess: ((Bitmap) -> Unit)? = null
        var showDialog by mutableStateOf(true)

        val deferredBinder: CameraSessionBinder = { _, _, _, _, _, onBound, _ ->
            onBound(
                object : CameraCaptureHandle {
                    override fun takePicture(
                        onSuccess: (Bitmap) -> Unit,
                        onError: (Throwable) -> Unit,
                    ) {
                        pendingSuccess = onSuccess
                    }
                },
            )
            val unbind: () -> Unit = {}
            unbind
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (showDialog) {
                    CameraTextureCaptureDialog(
                        onCaptured = { _, _ -> },
                        onDismiss = { showDialog = false },
                        cameraSessionBinder = deferredBinder,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("camera_capture_snap_btn").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Dismiss dialog while capture is still in flight.
            composeRule.onNodeWithTag("camera_capture_cancel_btn").performClick()
            composeRule.mainClock.advanceTimeByFrame()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        val lateBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        pendingSuccess?.invoke(lateBitmap)
        assertTrue("Bitmap delivered after dialog disposal must be recycled", lateBitmap.isRecycled)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerSheetExposesEntityQualifiedRowActionsAndBlankFallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val pngBytes = LocalTextureBitmapHelper.encodeBitmapToPngBytes(
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
        )
        val (woodEntry, _) = host.session.localTextures.register(
            displayName = "Wood Plank",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x77 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        val (stoneEntry, _) = host.session.localTextures.register(
            displayName = "Mossy Stone",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x55 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        val (blankEntry, _) = host.session.localTextures.register(
            displayName = "   ",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x33 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        val applyLabel = app.getString(R.string.world_build_studio_local_texture_apply)
        val uploadLabel = app.getString(R.string.world_build_studio_local_texture_upload)
        val removeLabel = app.getString(R.string.world_build_studio_local_texture_remove)
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    LocalTexturePickerSheet(
                        host = host,
                        onApplyLocalTexture = { true },
                        onPromoteToUpload = {},
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()

            val woodRow = hasAnyAncestor(hasTestTag("local_texture_entry_${woodEntry.id}"))
            composeRule.onNode(hasTestTag("local_texture_apply_btn") and woodRow)
                .assertContentDescriptionEquals("$applyLabel, Wood Plank")
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNode(hasTestTag("local_texture_upload_btn") and woodRow)
                .assertContentDescriptionEquals("$uploadLabel, Wood Plank")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNode(hasTestTag("local_texture_remove_btn") and woodRow)
                .assertContentDescriptionEquals("$removeLabel, Wood Plank")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)

            val stoneRow = hasAnyAncestor(hasTestTag("local_texture_entry_${stoneEntry.id}"))
            composeRule.onNode(hasTestTag("local_texture_apply_btn") and stoneRow)
                .assertContentDescriptionEquals("$applyLabel, Mossy Stone")
            composeRule.onNode(hasTestTag("local_texture_upload_btn") and stoneRow)
                .assertContentDescriptionEquals("$uploadLabel, Mossy Stone")
            composeRule.onNode(hasTestTag("local_texture_remove_btn") and stoneRow)
                .assertContentDescriptionEquals("$removeLabel, Mossy Stone")

            val blankRow = hasAnyAncestor(hasTestTag("local_texture_entry_${blankEntry.id}"))
            composeRule.onNode(hasTestTag("local_texture_apply_btn") and blankRow)
                .assertContentDescriptionEquals("$applyLabel, ${blankEntry.displayName}")
            composeRule.onNode(hasTestTag("local_texture_upload_btn") and blankRow)
                .assertContentDescriptionEquals("$uploadLabel, ${blankEntry.displayName}")
            composeRule.onNode(hasTestTag("local_texture_remove_btn") and blankRow)
                .assertContentDescriptionEquals("$removeLabel, ${blankEntry.displayName}")

            assertEquals(
                applyLabel,
                AccessibleControlsDefaults.formatEntityActionLabel(applyLabel, "   "),
            )
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    fun registerUriEnforcesStreamByteCapAndSubsamplesAgainstTierMaxDimension() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val constrainedRegistry = LocalTextureRegistry.forDeviceTier(DeviceTier.CONSTRAINED)

        // Subsample calculation targets tier maxDimension (256) rather than hardcoded 2048.
        assertEquals(4, LocalTextureBitmapHelper.computeSubsampleSize(1024, 1024, constrainedRegistry.maxDimension))
        assertEquals(8, LocalTextureBitmapHelper.computeSubsampleSize(2048, 2048, constrainedRegistry.maxDimension))
        assertEquals(1, LocalTextureBitmapHelper.computeSubsampleSize(1024, 1024, LocalTextureRegistry.MAX_DIMENSION))

        val tempFile = File.createTempFile("local-tex-uri-test", ".png", app.cacheDir)
        try {
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            tempFile.writeBytes(LocalTextureBitmapHelper.encodeBitmapToPngBytes(bmp))
            bmp.recycle()
            val uri = Uri.fromFile(tempFile)

            // Reject when file exceeds maxInputBytes.
            val rejected = LocalTextureBitmapHelper.registerUri(
                context = app,
                registry = constrainedRegistry,
                uri = uri,
                displayName = "Too Big",
                maxInputBytes = 16L,
            )
            assertNull("Oversized URI stream must be rejected", rejected)

            // Succeed when within maxInputBytes.
            val accepted = LocalTextureBitmapHelper.registerUri(
                context = app,
                registry = constrainedRegistry,
                uri = uri,
                displayName = "Valid File",
                maxInputBytes = 1024L * 1024L,
            )
            assertNotNull("Valid URI within byte cap must register", accepted)
            assertEquals(0, accepted!!.first.pngBytes.size)
        } finally {
            val _ = tempFile.delete()
        }
    }

    @Test
    fun viewerHostTrimMemoryTrimsLocalTexturesAndRestoresBoundFaces() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalServerTex = UUID.fromString("12345678-1234-1234-1234-123456789abc")
        val primLocalId = 9001L
        try {
            host.clearAllLocalTextures()
            val te = TextureEntry(
                default = FaceAppearance(originalServerTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                faces = mapOf(0 to FaceAppearance(originalServerTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)),
            )
            host.session.scene.putForTest(
                SimObject(
                    localId = primLocalId,
                    fullId = UUID.randomUUID(),
                    parentId = 0L,
                    position = Vec3(128f, 128f, 25f),
                    scale = Vec3(1f, 1f, 1f),
                    textures = te,
                ),
            )
            val targetCount = (host.session.localTextures.maxEntries / 2) + 2
            val registered = (0 until targetCount).map { idx ->
                val (e, _) = host.session.localTextures.register(
                    displayName = "Trim $idx",
                    width = 32,
                    height = 32,
                    rgbaBottomUp = ByteArray(32 * 32 * 4) { 0x44 },
                    hasAlpha = false,
                )
                e
            }
            assertTrue(host.session.localTextures.bindFace(primLocalId, 0, registered.last().id, originalServerTex))
            host.session.scene.updateObjectLocal(primLocalId) { obj ->
                val cur = obj.textures!!
                obj.copy(textures = cur.withFace(0, cur.face(0).copy(textureId = registered.last().id)))
            }

            // NORMAL trim halves entry count.
            host.trimMemory(MemoryTrimTier.NORMAL)
            assertEquals(host.session.localTextures.maxEntries / 2, host.session.localTextures.size)

            // AGGRESSIVE trim clears all local textures and restores bound prim face locally.
            host.trimMemory(MemoryTrimTier.AGGRESSIVE)
            assertEquals(0, host.session.localTextures.size)
            assertEquals(originalServerTex, host.session.scene.get(primLocalId)!!.textures!!.face(0).textureId)
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerSheetAnnouncesRemovalEmptyAndErrorLiveRegions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val pngBytes = LocalTextureBitmapHelper.encodeBitmapToPngBytes(
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
        )
        val _ = host.session.localTextures.register(
            displayName = "Wood Plank",
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x77 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        val unavailablePickerOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ): Unit = throw ActivityNotFoundException("No photo picker in test")
            }
        }
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides unavailablePickerOwner) {
                        LocalTexturePickerSheet(
                            host = host,
                            onApplyLocalTexture = { true },
                            onPromoteToUpload = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("local_texture_remove_btn").performClick()
            composeRule.waitForIdle()

            val expectedNotice = app.getString(
                R.string.world_build_studio_local_texture_removed_status,
                "Wood Plank",
            )
            composeRule.onNodeWithTag("local_texture_picker_status")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            val noticeText = composeRule.onNodeWithTag("local_texture_picker_status")
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
            assertEquals(expectedNotice, noticeText)

            composeRule.onNodeWithTag("local_texture_picker_empty")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

            composeRule.onNodeWithTag("local_texture_pick_photo_btn").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("local_texture_picker_status").assertDoesNotExist()
            composeRule.onNodeWithTag("local_texture_picker_error")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
            val errorText = composeRule.onNodeWithTag("local_texture_picker_error")
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
            assertTrue(errorText.isNotBlank())
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun localTexturePickerSheetRestoresFocusToCameraTriggerAfterDialogDismissal() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    LocalTexturePickerSheet(
                        host = host,
                        onApplyLocalTexture = { true },
                        onPromoteToUpload = {},
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("local_texture_capture_camera_btn").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("camera_capture_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("camera_capture_cancel_btn").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("camera_capture_dialog").assertDoesNotExist()
            composeRule.onNodeWithTag("local_texture_capture_camera_btn").assertIsFocused()
        } finally {
            host.clearAllLocalTextures()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun localTexturePickerSheetCompactWidthStandardDensityKeepsMetadataReadableAndUnclipped() {
        assertLocalTexturePickerCompactLayout(
            layout = LayoutPacks.byKey("terminal"),
            fontScale = 1.5f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun localTexturePickerSheetCompactWidthComfortableDensityKeepsMetadataReadableAndUnclipped() {
        assertLocalTexturePickerCompactLayout(
            layout = LayoutPacks.byKey("swiss"),
            fontScale = 1.5f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun localTexturePickerSheetCompactWidthSpineDecoratedPackKeepsMetadataReadableAndUnclipped() {
        assertLocalTexturePickerCompactLayout(
            layout = LayoutPacks.byKey("lcars"),
            fontScale = 1.5f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun cameraTextureCaptureDialogCompactWidthEnlargedFontScaleKeepsControlsUnclipped() {
        assertCameraCapturePreviewCompactLayout(
            layout = LayoutPacks.DEFAULT,
            fontScale = 1.5f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun cameraTextureCaptureDialogSpineDecoratedPackKeepsControlsUnclipped() {
        assertCameraCapturePreviewCompactLayout(
            layout = LayoutPacks.byKey("lcars"),
            fontScale = 1.5f,
        )
    }

    private fun assertLocalTexturePickerCompactLayout(
        layout: LayoutPack,
        fontScale: Float,
    ) {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val longName = "Victorian_Cobblestone_Diffuse_4096x4096_Final"
        val pngBytes = LocalTextureBitmapHelper.encodeBitmapToPngBytes(
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
        )
        val (entry, _) = host.session.localTextures.register(
            displayName = longName,
            width = 16,
            height = 16,
            rgbaBottomUp = ByteArray(16 * 16 * 4) { 0x66 },
            hasAlpha = false,
            pngBytes = pngBytes,
        )
        try {
            composeRule.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
                ) {
                    LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                        LocalTexturePickerSheet(
                            host = host,
                            onApplyLocalTexture = { true },
                            onPromoteToUpload = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val sheetBounds = composeRule.onNodeWithTag("local_texture_picker_sheet").getBoundsInRoot()
            val pickBtn = composeRule.onNodeWithTag("local_texture_pick_photo_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val captureBtn = composeRule.onNodeWithTag("local_texture_capture_camera_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            val pickBounds = pickBtn.getUnclippedBoundsInRoot()
            val captureBounds = captureBtn.getUnclippedBoundsInRoot()
            assertTrue(
                "Pick Photo should stay within sheet bounds (${layout.key}): $pickBounds vs $sheetBounds",
                pickBounds.left >= sheetBounds.left - 0.5.dp && pickBounds.right <= sheetBounds.right + 0.5.dp,
            )
            assertTrue(
                "Capture Camera should stay within sheet bounds (${layout.key}): $captureBounds vs $sheetBounds",
                captureBounds.left >= sheetBounds.left - 0.5.dp && captureBounds.right <= sheetBounds.right + 0.5.dp,
            )

            val entryBounds = composeRule.onNodeWithTag("local_texture_entry_${entry.id}")
                .assertIsDisplayed()
                .getBoundsInRoot()
            val nameBounds = composeRule.onNodeWithText(longName)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Metadata filename column should be at least 200dp wide (${layout.key}), got ${nameBounds.width}",
                nameBounds.width >= 200.dp,
            )
            val badgeBounds = composeRule.onNodeWithText("Local Preview", substring = true)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Badge text should stay within entry card bounds (${layout.key}): $badgeBounds vs $entryBounds",
                badgeBounds.left >= entryBounds.left - 0.5.dp && badgeBounds.right <= entryBounds.right + 0.5.dp,
            )

            val applyBtn = composeRule.onNodeWithTag("local_texture_apply_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val uploadBtn = composeRule.onNodeWithTag("local_texture_upload_btn")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            val removeBtn = composeRule.onNodeWithTag("local_texture_remove_btn")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)

            val applyBounds = applyBtn.getUnclippedBoundsInRoot()
            val uploadBounds = uploadBtn.getUnclippedBoundsInRoot()
            val removeBounds = removeBtn.getUnclippedBoundsInRoot()
            assertTrue(
                "Apply button should be placed on tier 2 below metadata (${layout.key}): $applyBounds vs $nameBounds",
                applyBounds.top >= nameBounds.bottom,
            )
            for ((label, bounds) in listOf(
                "Apply" to applyBounds,
                "Upload Texture" to uploadBounds,
                "Remove" to removeBounds,
            )) {
                assertTrue(
                    "$label should stay within entry card bounds (${layout.key}): $bounds vs $entryBounds",
                    bounds.left >= entryBounds.left - 0.5.dp && bounds.right <= entryBounds.right + 0.5.dp,
                )
            }
        } finally {
            host.clearAllLocalTextures()
        }
    }

    private fun assertCameraCapturePreviewCompactLayout(
        layout: LayoutPack,
        fontScale: Float,
    ) {
        val sampleBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            composeRule.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
                ) {
                    LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                        CameraTextureCaptureDialog(
                            onCaptured = { _, _ -> },
                            onDismiss = {},
                            initialCapturedBitmap = sampleBitmap,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val dialogBounds = composeRule.onNodeWithTag("camera_capture_dialog")
                .assertIsDisplayed()
                .getBoundsInRoot()
            val tileToggle = composeRule.onNodeWithTag("camera_capture_tile_toggle")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val retakeBtn = composeRule.onNodeWithTag("camera_capture_retake_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            val tileBounds = tileToggle.getUnclippedBoundsInRoot()
            val retakeBounds = retakeBtn.getUnclippedBoundsInRoot()
            assertTrue(
                "2x2 Tile Preview chip should stay within dialog bounds (${layout.key}): $tileBounds vs $dialogBounds",
                tileBounds.left >= dialogBounds.left - 0.5.dp && tileBounds.right <= dialogBounds.right + 0.5.dp,
            )
            assertTrue(
                "Retake button should stay within dialog bounds (${layout.key}): $retakeBounds vs $dialogBounds",
                retakeBounds.left >= dialogBounds.left - 0.5.dp && retakeBounds.right <= dialogBounds.right + 0.5.dp,
            )

            tileToggle.performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("camera_capture_tile_grid").assertIsDisplayed()
        } finally {
            if (!sampleBitmap.isRecycled) sampleBitmap.recycle()
        }
    }
}
