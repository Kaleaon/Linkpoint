package app.linkpoint.viewer.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.SavedVideoClip
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoRecordingState
import app.linkpoint.viewer.world.VideoResolution
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PhototoolsVideoUiComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun modeSwitchTogglesBetweenPhotoAndVideoControlsAndTriggersCallbacks() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var captureMode by mutableStateOf(PhototoolsCaptureMode.PHOTO)
        var selectedResolution by mutableStateOf(VideoResolution.HD_720P)
        var videoState by mutableStateOf(VideoRecordingSnapshot())
        var startClicks = 0
        var stopClicks = 0
        var sharedClip: SavedVideoClip? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                    captureMode = captureMode,
                    onSelectCaptureMode = { captureMode = it },
                    videoRecordingSupported = true,
                    videoRecordingState = videoState,
                    selectedVideoResolution = selectedResolution,
                    onSelectVideoResolution = { selectedResolution = it },
                    onStartVideoRecording = {
                        startClicks++
                        videoState = videoState.copy(
                            state = VideoRecordingState.RECORDING,
                            resolution = selectedResolution,
                            elapsedMs = 12_000L,
                        )
                    },
                    onStopVideoRecording = {
                        stopClicks++
                        videoState = videoState.copy(
                            state = VideoRecordingState.IDLE,
                            elapsedMs = 0L,
                            lastSavedClip = SavedVideoClip(
                                uri = Uri.parse("content://media/external/video/media/42"),
                                displayName = "Linkpoint_Ahern_20261215.mp4",
                                durationMs = 12_000L,
                                resolution = selectedResolution,
                                shareCaption = "Ahern\nhttps://maps.secondlife.com/secondlife/Ahern/128/128/25",
                            ),
                        )
                    },
                    onShareVideoClip = { sharedClip = it },
                )
            }
        }

        // Initially in Photo mode
        composeRule.onNodeWithTag("phototools_capture_2d").assertIsDisplayed()

        // Switch to Video mode
        composeRule.onNodeWithTag("phototools_mode_video").performClick()
        composeRule.waitForIdle()
        assertEquals(PhototoolsCaptureMode.VIDEO, captureMode)
        composeRule.onNodeWithTag("phototools_video_res_720p").assertIsDisplayed()
        composeRule.onNodeWithTag("phototools_video_res_1080p").assertIsDisplayed()
        composeRule.onNodeWithTag("phototools_video_timer", useUnmergedTree = true).assertIsDisplayed()

        // Select 1080p resolution
        composeRule.onNodeWithTag("phototools_video_res_1080p").performClick()
        composeRule.waitForIdle()
        assertEquals(VideoResolution.FHD_1080P, selectedResolution)

        // Start recording
        composeRule.onNodeWithTag("phototools_video_record_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(1, startClicks)
        composeRule.onNodeWithTag("phototools_video_timer", useUnmergedTree = true)
            .assertTextEquals("00:12")

        // Stop recording -> Share button appears
        composeRule.onNodeWithTag("phototools_video_record_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(1, stopClicks)
        composeRule.onNodeWithTag("phototools_video_share").assertIsDisplayed()
        composeRule.onNodeWithTag("phototools_video_share").performClick()
        composeRule.waitForIdle()
        assertEquals("Linkpoint_Ahern_20261215.mp4", sharedClip?.displayName)
    }

    @Test
    fun unsupportedBackendDisablesVideoRecordingControlsAndShowsNotice() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                    captureMode = PhototoolsCaptureMode.VIDEO,
                    videoRecordingSupported = false,
                )
            }
        }

        composeRule.onNodeWithTag("phototools_video_unsupported").assertIsDisplayed()
        composeRule.onNodeWithTag("phototools_video_record_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("phototools_video_res_720p").assertIsNotEnabled()
        composeRule.onNodeWithTag("phototools_video_res_1080p").assertIsNotEnabled()
    }
}
