package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.VideoResolution
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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
            composeRule.onNodeWithTag("phototools_res_native").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_res_hd_1080p").performScrollTo().assertIsDisplayed()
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

    @Test
    fun studioLightThermalCapNoticeNeedsLightOnAndCapActive() {
        assertTrue(
            shouldShowStudioLightThermalCapNotice(
                studioLightEnabled = true,
                thermalCapActive = true,
            ),
        )
        assertFalse(
            shouldShowStudioLightThermalCapNotice(
                studioLightEnabled = true,
                thermalCapActive = false,
            ),
        )
        assertFalse(
            shouldShowStudioLightThermalCapNotice(
                studioLightEnabled = false,
                thermalCapActive = true,
            ),
        )
        assertFalse(
            shouldShowStudioLightThermalCapNotice(
                studioLightEnabled = false,
                thermalCapActive = false,
            ),
        )
    }

    @Test
    fun phototoolsDrawerTogglesLensVignetteAndRevealsSliders() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousLook = host.cinematicLook.value
        host.updateCinematicLook(CinematicLookSettings.DEFAULT)
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = null,
                        captureMode = PhototoolsCaptureMode.PHOTO,
                    )
                }
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("phototools_vignette_switch").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("phototools_vignette_midpoint").assertDoesNotExist()
            composeRule.onNodeWithTag("phototools_vignette_roundness").assertDoesNotExist()
            composeRule.onNodeWithTag("phototools_vignette_feather").assertDoesNotExist()

            val _ = composeRule.onNodeWithTag("phototools_vignette_switch").performClick()
            composeRule.waitForIdle()

            assertTrue(host.cinematicLook.value.vignetteEnabled)
            val _ = composeRule.onNodeWithTag("phototools_vignette_midpoint").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("phototools_vignette_roundness").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("phototools_vignette_feather").performScrollTo().assertIsDisplayed()
        } finally {
            host.updateCinematicLook(previousLook)
        }
    }
}
