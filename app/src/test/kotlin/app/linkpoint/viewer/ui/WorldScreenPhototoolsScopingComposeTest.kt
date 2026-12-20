package app.linkpoint.viewer.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.DofFocusMode
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SavedVideoClip
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoRecordingState
import app.linkpoint.viewer.world.VideoResolution
import app.linkpoint.viewer.world.VideoStopReason
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w480dp-h1400dp")
class WorldScreenPhototoolsScopingComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun closedPhototoolsDoesNotSubscribeToFocusDistanceOrRecomposeRootOnAutofocusRecordingAndReplay() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val videoFlow = MutableStateFlow(VideoRecordingSnapshot())
        val focusDistanceFlow = MutableStateFlow(4.0f)

        var phototoolsOpen by mutableStateOf(false)
        var freezeFrameEnabled = true
        var captureStatus: String? = null
        val haptics = mutableListOf<HapticEffect>()
        var rootRecompositions = 0

        composeRule.setContent {
            rootRecompositions++
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldVideoRecordingSideEffects(
                    videoRecordingStateFlow = videoFlow,
                    context = app,
                    isFreezeFrameEnabled = { freezeFrameEnabled },
                    onDisableFreezeFrame = { freezeFrameEnabled = false },
                    getCaptureStatus = { captureStatus },
                    onCaptureStatusChange = { captureStatus = it },
                    onHaptic = { haptics += it },
                )
                if (phototoolsOpen) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = CameraRig(),
                        videoRecordingSupported = true,
                        videoRecordingStateFlow = videoFlow,
                        liveDofFocusDistanceMetersFlow = focusDistanceFlow,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals("Initial composition must run root once", 1, rootRecompositions)
        assertEquals(
            "Closed PhototoolsDrawer must not subscribe to live focus distance",
            0,
            focusDistanceFlow.subscriptionCount.value,
        )

        // Autofocus updates while PhototoolsDrawer is closed must not recompose root.
        repeat(10) { frame ->
            focusDistanceFlow.value = 2.0f + frame * 0.75f
            composeRule.waitForIdle()
        }
        assertEquals(
            "Autofocus emissions must not recompose root while PhototoolsDrawer is closed",
            1,
            rootRecompositions,
        )
        assertEquals(0, focusDistanceFlow.subscriptionCount.value)

        // Start recording -> side effects disable freeze-frame and update status once, then per-frame ticks do not recompose root.
        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.RECORDING,
            resolution = VideoResolution.HD_720P,
            elapsedMs = 0L,
            encodedFrames = 0,
        )
        composeRule.waitForIdle()
        assertFalse("Recording start must disable freeze-frame", freezeFrameEnabled)
        assertTrue("Recording start must update captureStatus", !captureStatus.isNullOrBlank())
        assertEquals("Recording start transition must not recompose root", 1, rootRecompositions)

        repeat(10) { frame ->
            videoFlow.value = videoFlow.value.copy(
                elapsedMs = (frame + 1) * 1_000L,
                encodedFrames = (frame + 1) * 30,
            )
            composeRule.waitForIdle()
        }
        assertEquals(
            "Per-frame video recording ticks must not recompose root while PhototoolsDrawer is closed",
            1,
            rootRecompositions,
        )

        // Stop recording with saved clip -> side effects update status and trigger confirm haptic.
        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.IDLE,
            resolution = VideoResolution.HD_720P,
            lastStopReason = VideoStopReason.USER_STOPPED,
            lastSavedClip = SavedVideoClip(
                uri = Uri.parse("content://media/external/video/media/99"),
                displayName = "Linkpoint_Scoped.mp4",
                durationMs = 10_000L,
                resolution = VideoResolution.HD_720P,
                shareCaption = "Ahern",
            ),
        )
        composeRule.waitForIdle()
        assertTrue(
            "Saved clip status must mention clip displayName",
            captureStatus?.contains("Linkpoint_Scoped.mp4") == true,
        )
        assertEquals(listOf(HapticEffect.CONFIRM), haptics)
        assertEquals(1, rootRecompositions)

        // Armed instant replay buffer ticks must not recompose root.
        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.ARMED_REPLAY,
            resolution = VideoResolution.HD_720P,
            replayBufferedMs = 0L,
            replayBufferedBytes = 0L,
        )
        composeRule.waitForIdle()
        repeat(10) { frame ->
            videoFlow.value = videoFlow.value.copy(
                replayBufferedMs = (frame + 1) * 1_000L,
                replayBufferedBytes = (frame + 1) * 128_000L,
            )
            composeRule.waitForIdle()
        }
        assertEquals(
            "Per-frame armed instant replay ticks must not recompose root while PhototoolsDrawer is closed",
            1,
            rootRecompositions,
        )

        // Recording error transition must still report status and reject haptic without recomposing root.
        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.ERROR,
            errorMessage = "encoder_unavailable",
        )
        composeRule.waitForIdle()
        assertTrue(
            "Error transition must surface error detail in captureStatus",
            captureStatus?.contains("encoder_unavailable") == true,
        )
        assertEquals(listOf(HapticEffect.CONFIRM, HapticEffect.REJECT), haptics)
        assertEquals(1, rootRecompositions)
    }

    @Test
    fun openPhototoolsScopesFocusDistanceToAutoDofOnlyWithoutRecomposingRoot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setBatterySaverEnabled(false)
        host.updateRenderBackendStatus(
            RenderBackendStatus(
                requestedBackend = RenderEngineBackend.FILAMENT,
                activeBackend = RenderEngineBackend.FILAMENT,
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
            ),
        )
        host.updateCinematicLook(CinematicLookSettings.DEFAULT)

        val focusDistanceFlow = MutableStateFlow(3.2f)
        var rootRecompositions = 0

        composeRule.setContent {
            rootRecompositions++
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = CameraRig(),
                    liveDofFocusDistanceMetersFlow = focusDistanceFlow,
                )
            }
        }
        composeRule.waitForIdle()

        val initialRootCount = rootRecompositions
        assertEquals(
            "Capture tab must not subscribe to live focus distance",
            0,
            focusDistanceFlow.subscriptionCount.value,
        )

        // Switch to Look tab with DoF still OFF -> still zero subscriptions.
        val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
        composeRule.waitForIdle()
        assertEquals(
            "Look tab with DoF disabled must not subscribe to live focus distance",
            0,
            focusDistanceFlow.subscriptionCount.value,
        )

        focusDistanceFlow.value = 4.7f
        composeRule.waitForIdle()
        assertEquals(initialRootCount, rootRecompositions)

        // Enable DoF (AUTO mode) -> subscribes inside PhototoolsDofControls only.
        val _ = composeRule.onNodeWithTag("phototools_dof_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(DofFocusMode.AUTO, host.cinematicLook.value.dofFocusMode)
        assertEquals(
            "AUTO DoF must subscribe to live focus distance",
            1,
            focusDistanceFlow.subscriptionCount.value,
        )
        val rootAfterDofEnabled = rootRecompositions
        val _ = composeRule.onNodeWithTag("phototools_dof_distance_readout")
            .performScrollTo()
            .assertTextEquals(app.getString(R.string.world_phototools_dof_distance_meters, 4.7f))

        // Live autofocus updates refresh the DoF readout without recomposing root.
        focusDistanceFlow.value = 8.3f
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_dof_distance_readout")
            .assertTextEquals(app.getString(R.string.world_phototools_dof_distance_meters, 8.3f))
        assertEquals(
            "Autofocus distance updates must not recompose parent root scope",
            rootAfterDofEnabled,
            rootRecompositions,
        )

        // Lock Focus unsubscribes from live focus distance and freezes display at 8.3 m.
        val _ = composeRule.onNodeWithTag("phototools_dof_lock_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(DofFocusMode.LOCKED, host.cinematicLook.value.dofFocusMode)
        assertEquals(
            "LOCKED DoF must unsubscribe from live focus distance",
            0,
            focusDistanceFlow.subscriptionCount.value,
        )

        focusDistanceFlow.value = 14.9f
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_dof_distance_readout")
            .assertTextEquals(app.getString(R.string.world_phototools_dof_distance_meters, 8.3f))
        assertEquals(rootAfterDofEnabled, rootRecompositions)

        // Manual mode also keeps zero subscriptions.
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_manual").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(DofFocusMode.MANUAL, host.cinematicLook.value.dofFocusMode)
        assertEquals(
            "MANUAL DoF must not subscribe to live focus distance",
            0,
            focusDistanceFlow.subscriptionCount.value,
        )
    }

    @Test
    fun openPhototoolsScopesRecordingAndReplayTicksWithoutRecomposingRoot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val videoFlow = MutableStateFlow(VideoRecordingSnapshot())
        var captureMode by mutableStateOf(PhototoolsCaptureMode.PHOTO)
        var rootRecompositions = 0

        composeRule.setContent {
            rootRecompositions++
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                    captureMode = captureMode,
                    onSelectCaptureMode = { captureMode = it },
                    videoRecordingSupported = true,
                    videoRecordingStateFlow = videoFlow,
                )
            }
        }
        composeRule.waitForIdle()
        val rootInPhotoMode = rootRecompositions

        // In PHOTO mode, per-frame recording and replay ticks must not recompose root.
        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.RECORDING,
            elapsedMs = 1_000L,
            encodedFrames = 30,
        )
        composeRule.waitForIdle()
        repeat(5) { idx ->
            videoFlow.value = videoFlow.value.copy(
                elapsedMs = (idx + 2) * 1_000L,
                encodedFrames = (idx + 2) * 30,
            )
            composeRule.waitForIdle()
        }
        assertEquals(
            "Recording ticks in PHOTO mode must not recompose parent root scope",
            rootInPhotoMode,
            rootRecompositions,
        )

        // Switch to VIDEO mode: timer and replay status update live without recomposing root.
        val _ = composeRule.onNodeWithTag("phototools_mode_video").performClick()
        composeRule.waitForIdle()
        assertEquals(PhototoolsCaptureMode.VIDEO, captureMode)
        val rootInVideoMode = rootRecompositions

        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.RECORDING,
            elapsedMs = 5_000L,
            encodedFrames = 150,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_video_timer", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("00:05")

        videoFlow.value = videoFlow.value.copy(elapsedMs = 14_000L, encodedFrames = 420)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_video_timer", useUnmergedTree = true)
            .assertTextEquals("00:14")
        assertEquals(
            "Recording ticks in VIDEO mode must not recompose parent root scope",
            rootInVideoMode,
            rootRecompositions,
        )

        // Armed replay ticks update replay buffer status without recomposing root.
        videoFlow.value = VideoRecordingSnapshot(
            state = VideoRecordingState.ARMED_REPLAY,
            replayBufferedMs = 4_000L,
            replayBufferedBytes = 256_000L,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_video_replay_status")
            .performScrollTo()
            .assertTextEquals(app.getString(R.string.phototools_video_replay_status, 4))

        videoFlow.value = videoFlow.value.copy(
            replayBufferedMs = 11_000L,
            replayBufferedBytes = 704_000L,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_video_replay_status")
            .assertTextEquals(app.getString(R.string.phototools_video_replay_status, 11))
        assertEquals(
            "Armed instant replay ticks in VIDEO mode must not recompose parent root scope",
            rootInVideoMode,
            rootRecompositions,
        )
    }
}
