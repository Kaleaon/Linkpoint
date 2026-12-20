package app.linkpoint.viewer.ui

import android.media.AudioDeviceInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.HeadTrackingStatus
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.voice.VoiceAudioRoute
import app.linkpoint.viewer.voice.VoiceAudioRouteKind
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class VoiceAudioRouteAndHeadTrackingUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun audioOutputChipsAndActiveHeadTrackingCardMeetTouchTargetsAndInvokeCallbacks() {
        val selectedRoutes = mutableListOf<Int>()
        var recenterCount = 0

        val btRoute = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            kind = VoiceAudioRouteKind.BLUETOOTH,
            productName = "Pixel Buds Pro",
        )
        val speakerRoute = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            kind = VoiceAudioRouteKind.SPEAKER,
        )
        val earpieceRoute = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            kind = VoiceAudioRouteKind.EARPIECE,
        )

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.DEFAULT,
            ) {
                VoiceAudioOutputAndHeadTrackingSection(
                    routingState = VoiceAudioRoutingState(
                        availableRoutes = listOf(speakerRoute, earpieceRoute, btRoute),
                        activeRoute = btRoute,
                    ),
                    headTrackingStatus = HeadTrackingStatus(
                        supportedByOs = true,
                        sensorAvailable = true,
                        active = true,
                    ),
                    headTrackedSpatialAudioEnabled = true,
                    onSelectRoute = { selectedRoutes += it },
                    onRecenterHeadTracking = { recenterCount++ },
                )
            }
        }

        val speakerChip = composeRule.onNodeWithTag("voice_audio_route_chip_speaker")
        val earpieceChip = composeRule.onNodeWithTag("voice_audio_route_chip_earpiece")
        val btChip = composeRule.onNodeWithTag("voice_audio_route_chip_bluetooth")
        val recenterButton = composeRule.onNodeWithTag("voice_head_tracking_recenter_button")

        speakerChip.assertIsDisplayed()
        earpieceChip.assertIsDisplayed()
        btChip.assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("voice_head_tracking_status")
            .assertIsDisplayed()
            .assertTextContains("Active on spatial earbuds")
        recenterButton.assertIsDisplayed().assertIsEnabled()

        // Verify >= 48.dp touch targets on all interactive controls.
        listOf(speakerChip, earpieceChip, btChip, recenterButton).forEach { node ->
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("Expected width >= 48.dp, got ${bounds.width}", bounds.width >= 48.dp)
            assertTrue("Expected height >= 48.dp, got ${bounds.height}", bounds.height >= 48.dp)
        }

        speakerChip.performClick()
        earpieceChip.performClick()
        recenterButton.performClick()

        assertEquals(
            listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE),
            selectedRoutes,
        )
        assertEquals(1, recenterCount)
    }

    @Test
    fun headTrackingCardPausesOnHandheldSpeakerAndDisablesRecenter() {
        val speakerRoute = VoiceAudioRoute(
            deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            kind = VoiceAudioRouteKind.SPEAKER,
        )

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.DEFAULT,
            ) {
                VoiceAudioOutputAndHeadTrackingSection(
                    routingState = VoiceAudioRoutingState(
                        availableRoutes = listOf(speakerRoute),
                        activeRoute = speakerRoute,
                    ),
                    headTrackingStatus = HeadTrackingStatus(
                        supportedByOs = true,
                        sensorAvailable = true,
                        active = true,
                    ),
                    headTrackedSpatialAudioEnabled = true,
                    onSelectRoute = {},
                    onRecenterHeadTracking = {},
                )
            }
        }

        composeRule.onNodeWithTag("voice_head_tracking_status")
            .assertIsDisplayed()
            .assertTextContains("Paused on handheld output")
        composeRule.onNodeWithTag("voice_head_tracking_recenter_button")
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }
}
