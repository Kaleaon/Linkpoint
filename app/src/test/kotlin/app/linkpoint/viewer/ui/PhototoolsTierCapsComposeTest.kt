package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.VideoResolution
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PhototoolsTierCapsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun phototoolsDrawerHidesHiRes2kAnd1080pVideoOnConstrainedTier() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        host._deviceTier.value = DeviceTier.CONSTRAINED
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = null,
                        captureMode = PhototoolsCaptureMode.PHOTO,
                        selectedResolution = SnapshotResolution.HI_RES_2K,
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("phototools_res_native").assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_res_hd_1080p").assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_res_hi_res_2k").assertDoesNotExist()
        } finally {
            host._deviceTier.value = previousTier
        }
    }

    @Test
    fun phototoolsDrawerVideoModeHides1080pAndShows480pOnConstrainedTier() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        host._deviceTier.value = DeviceTier.CONSTRAINED
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = null,
                        captureMode = PhototoolsCaptureMode.VIDEO,
                        videoRecordingSupported = true,
                        selectedVideoResolution = VideoResolution.FHD_1080P,
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("phototools_video_res_480p").assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_video_res_1080p").assertDoesNotExist()
        } finally {
            host._deviceTier.value = previousTier
        }
    }

    @Test
    fun snapshotPreviewSheetHidesHiRes2kOnConstrainedTierAndShowsItOnStandardTier() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        val bitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        host._deviceTier.value = DeviceTier.CONSTRAINED
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SnapshotPreviewSheet(
                        host = host,
                        rawBitmap = bitmap,
                        selectedFormat = SnapshotFormat.JPEG,
                        selectedResolution = SnapshotResolution.HI_RES_2K,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_res_hd_1080p").assertIsDisplayed()
            composeRule.onNodeWithTag("snapshot_preview_res_hi_res_2k").assertDoesNotExist()

            // Switching back to STANDARD exposes HI_RES_2K again.
            host._deviceTier.value = DeviceTier.STANDARD
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_res_hi_res_2k").assertIsDisplayed()
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
