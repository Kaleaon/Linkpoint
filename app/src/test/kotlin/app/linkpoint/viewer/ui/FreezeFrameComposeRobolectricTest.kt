package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoRecordingState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w412dp-h915dp")
class FreezeFrameComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun phototoolsFreezeFrameChipRemainsReachableAcrossAllTabsAndTogglesState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var frozen by mutableStateOf(false)
        var recordingState by mutableStateOf(VideoRecordingSnapshot())

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = CameraRig(),
                        freezeFrameEnabled = frozen,
                        onToggleFreezeFrame = { frozen = it },
                        videoRecordingState = recordingState,
                    )
                }
            }
        }

        val tabs = listOf(
            "phototools_tab_capture",
            "phototools_tab_environment",
            "phototools_tab_look",
            "phototools_tab_camera",
        )
        for (tabTag in tabs) {
            val _ = composeRule.onNodeWithTag(tabTag).performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("phototools_freeze_frame")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
        }

        // Toggle Freeze Frame on from the pinned capture bar.
        val _ = composeRule.onNodeWithTag("phototools_freeze_frame")
            .assertTextContains("Freeze Frame")
            .performClick()
        composeRule.waitForIdle()
        assertTrue(frozen)
        val _ = composeRule.onNodeWithTag("phototools_freeze_frame")
            .assertTextContains("Freeze Frame (On)")

        // While video recording is active, Freeze Frame chip is disabled.
        recordingState = VideoRecordingSnapshot(state = VideoRecordingState.RECORDING)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_freeze_frame").assertIsNotEnabled()
    }

    @Test
    fun worldFrozenBannerDisplaysLabelAndOneTapResumeButton() {
        var resumed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldFrozenBanner(
                    onResume = { resumed = true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_frozen_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("World Frozen").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_frozen_resume_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue(resumed)
    }

    @Test
    fun snapshotPreviewSheetExposesFreezeFrameSwitchAlongsideHideHud() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        var frozen by mutableStateOf(false)
        var hideHud by mutableStateOf(false)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        SnapshotPreviewSheet(
                            host = host,
                            rawBitmap = bitmap,
                            selectedFormat = SnapshotFormat.PNG,
                            selectedResolution = SnapshotResolution.NATIVE,
                            hideHudBeforeCapture = hideHud,
                            retaking = false,
                            onSelectFormat = {},
                            onSelectResolution = {},
                            onHideHudBeforeCaptureChange = { hideHud = it },
                            freezeFrameEnabled = frozen,
                            onFreezeFrameEnabledChange = { frozen = it },
                            onRetake = {},
                            onDismiss = {},
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("snapshot_preview_hide_hud_toggle")
                .performScrollTo()
                .assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("snapshot_preview_freeze_frame_toggle")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertIsOff()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertTrue(frozen)
            val _ = composeRule.onNodeWithTag("snapshot_preview_freeze_frame_toggle")
                .assertIsOn()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertFalse(frozen)
            val _ = composeRule.onNodeWithTag("snapshot_preview_freeze_frame_toggle")
                .assertIsOff()
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
