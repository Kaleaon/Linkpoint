package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.voice.VoiceCaptionError
import app.linkpoint.viewer.voice.VoiceCaptionSegment
import app.linkpoint.viewer.voice.VoiceCaptionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class VoiceLiveCaptionUiRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun captionOverlayRendersTwoSpeakerAttributedLinesAndMeetsTouchTargets() {
        var copyClicks = 0
        var saveClicks = 0
        var hideClicks = 0

        val state = VoiceCaptionState(
            supported = true,
            enabled = true,
            active = true,
            segments = listOf(
                VoiceCaptionSegment(
                    id = 1L,
                    speakerId = UUID.randomUUID(),
                    speakerName = "Alice Linden",
                    text = "First earlier line",
                    timestampMs = 1_000L,
                    isFinal = true,
                ),
                VoiceCaptionSegment(
                    id = 2L,
                    speakerId = UUID.randomUUID(),
                    speakerName = "Bob Builder",
                    text = "Meet at the sandbox plaza",
                    timestampMs = 2_000L,
                    isFinal = true,
                ),
            ),
            partialSegment = VoiceCaptionSegment(
                id = 3L,
                speakerId = UUID.randomUUID(),
                speakerName = "Carol Resident",
                text = "On my way there now",
                timestampMs = 3_000L,
                isFinal = false,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VoiceLiveCaptionOverlayContent(
                    state = state,
                    onCopyTranscript = { copyClicks++ },
                    onSaveTranscript = { saveClicks++ },
                    onHideCaptions = { hideClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("voice_live_caption_overlay").assertIsDisplayed()
        // Only the latest 2 lines (id=2 finalized + id=3 partial) are rendered in the compact overlay.
        composeRule.onNodeWithTag("voice_caption_line_1").assertDoesNotExist()
        composeRule.onNodeWithTag("voice_caption_line_2").assertIsDisplayed()
        composeRule.onNodeWithTag("voice_caption_line_3").assertIsDisplayed()
        composeRule.onNodeWithText("Bob Builder: Meet at the sandbox plaza", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Carol Resident: On my way there now", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag("voice_captions_copy_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithTag("voice_captions_save_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithTag("voice_captions_hide_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, copyClicks)
        assertEquals(1, saveClicks)
        assertEquals(1, hideClicks)
    }

    @Test
    fun mixerSectionHidesLiveCaptionsToggleWhenUnsupported() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VoiceLiveCaptionsMixerSection(
                    state = VoiceCaptionState(supported = false, enabled = false),
                    feedbackMessage = null,
                    onToggleEnabled = {},
                    onCopyTranscript = {},
                    onSaveTranscript = {},
                    onClearTranscript = {},
                )
            }
        }

        composeRule.onNodeWithTag("voice_live_captions_switch").assertDoesNotExist()
    }

    @Test
    fun mixerSectionShowsToggleAndTranscriptActionsWhenSupported() {
        var toggledTo: Boolean? = null
        var copyClicks = 0
        var saveClicks = 0
        var clearClicks = 0

        val state = VoiceCaptionState(
            supported = true,
            enabled = false,
            segments = listOf(
                VoiceCaptionSegment(
                    id = 1L,
                    speakerId = UUID.randomUUID(),
                    speakerName = "Alice Linden",
                    text = "Hello world",
                    timestampMs = 1_000L,
                    isFinal = true,
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VoiceLiveCaptionsMixerSection(
                    state = state,
                    feedbackMessage = null,
                    onToggleEnabled = { toggledTo = it },
                    onCopyTranscript = { copyClicks++ },
                    onSaveTranscript = { saveClicks++ },
                    onClearTranscript = { clearClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("voice_live_captions_switch")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, toggledTo)

        composeRule.onNodeWithTag("voice_mixer_captions_copy_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("voice_mixer_captions_save_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("voice_mixer_captions_clear_button").assertIsDisplayed().performClick()

        assertEquals(1, copyClicks)
        assertEquals(1, saveClicks)
        assertEquals(1, clearClicks)
    }

    @Test
    fun captionOverlayRendersLocalizedResourceForEveryErrorVariant() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var currentError by mutableStateOf<VoiceCaptionError?>(VoiceCaptionError.LANGUAGE_UNAVAILABLE)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VoiceLiveCaptionOverlayContent(
                    state = VoiceCaptionState(
                        supported = true,
                        enabled = true,
                        active = true,
                        error = currentError,
                    ),
                    onCopyTranscript = {},
                    onSaveTranscript = {},
                    onHideCaptions = {},
                )
            }
        }

        val expectedByError = listOf(
            VoiceCaptionError.LANGUAGE_UNAVAILABLE to R.string.social_voice_captions_error_language_unavailable,
            VoiceCaptionError.RECOGNIZER_BUSY to R.string.social_voice_captions_error_recognizer_busy,
            VoiceCaptionError.AUDIO_INTERRUPTED to R.string.social_voice_captions_error_audio_interrupted,
            VoiceCaptionError.UNAVAILABLE to R.string.social_voice_captions_error_unavailable,
        )

        for ((error, resId) in expectedByError) {
            composeRule.runOnIdle { currentError = error }
            composeRule.onNodeWithTag("voice_captions_error")
                .assertIsDisplayed()
                .assertTextEquals(context.getString(resId))
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "ja", application = TestLinkpointApp::class)
    fun captionOverlayRendersJapaneseLocalizedErrorString() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VoiceLiveCaptionOverlayContent(
                    state = VoiceCaptionState(
                        supported = true,
                        enabled = true,
                        active = true,
                        error = VoiceCaptionError.LANGUAGE_UNAVAILABLE,
                    ),
                    onCopyTranscript = {},
                    onSaveTranscript = {},
                    onHideCaptions = {},
                )
            }
        }

        composeRule.onNodeWithTag("voice_captions_error")
            .assertIsDisplayed()
            .assertTextEquals("端末内の音声言語パックが利用できません。")
    }
}
