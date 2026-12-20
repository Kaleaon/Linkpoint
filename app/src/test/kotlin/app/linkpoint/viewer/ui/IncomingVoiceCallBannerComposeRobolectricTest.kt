package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.math.abs

/**
 * Behavioral Robolectric Compose UI tests verifying responsive action layout, non-truncation,
 * reflow at enlarged font scales, 48dp touch targets, callbacks, and IntrinsicSize.Min safety
 * for [IncomingVoiceCallBanner].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w640dp-h960dp", application = TestLinkpointApp::class)
class IncomingVoiceCallBannerComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleCall(): IncomingVoiceCall = IncomingVoiceCall(
        callId = "call-1",
        sessionId = UUID(0x1111L, 0x2222L),
        callerId = UUID(0x3333L, 0x4444L),
        callerName = "Alice Linden",
        sessionName = "Alice Linden",
        isGroupCall = false,
    )

    private fun assertLabelNotTruncated(label: String, context: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        val _ = composeRule.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                val _ = action(layouts)
            }
        assertTrue("Expected text layout result for '$label' ($context)", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse(
            "Label '$label' must not ellipsize or clip ($context; size=${layout.size}, " +
                "lineRight=${layout.getLineRight(0)}, isLineEllipsized=${layout.isLineEllipsized(0)})",
            layout.isLineEllipsized(0) || layout.getLineRight(0) > layout.size.width.toFloat() + 0.5f,
        )
    }

    private fun assertNoOverlap(a: DpRect, b: DpRect, description: String) {
        val horizontalOverlap = a.left < b.right - 0.5.dp && b.left < a.right - 0.5.dp
        val verticalOverlap = a.top < b.bottom - 0.5.dp && b.top < a.bottom - 0.5.dp
        assertFalse(
            "Expected no overlap for $description: a=$a, b=$b",
            horizontalOverlap && verticalOverlap,
        )
    }

    @Test
    fun compactPhoneWidthsRenderWithoutTruncationAcrossDensitiesAt1xAnd1_3x() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val acceptLabel = app.getString(R.string.social_voice_call_accept)
        val declineLabel = app.getString(R.string.social_voice_call_decline)
        val silenceLabel = app.getString(R.string.social_voice_call_silence)

        var bannerWidth by mutableStateOf(340.dp)
        var densityProfile by mutableStateOf(DensityProfile.STANDARD)
        var fontScale by mutableFloatStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = LayoutPacks.DEFAULT.copy(
                        key = "banner_test_${densityProfile.name.lowercase()}",
                        densityProfile = densityProfile,
                    ),
                ) {
                    Box(modifier = Modifier.width(bannerWidth)) {
                        IncomingVoiceCallBanner(
                            call = sampleCall(),
                            onAccept = {},
                            onDecline = {},
                            isRinging = true,
                            onSilence = {},
                        )
                    }
                }
            }
        }

        // ChatScreen on 360dp phone (340dp banner) and VoiceControlsSheet (328dp banner)
        val bannerWidths = listOf(340.dp, 328.dp)
        val fontScales = listOf(1.0f, 1.3f)

        for (width in bannerWidths) {
            for (profile in DensityProfile.entries) {
                for (scale in fontScales) {
                    composeRule.runOnIdle {
                        bannerWidth = width
                        densityProfile = profile
                        fontScale = scale
                    }
                    composeRule.waitForIdle()

                    val ctx = "width=$width, density=$profile, fontScale=$scale"
                    val bannerBounds = composeRule.onNodeWithTag("voice_incoming_call_banner")
                        .assertIsDisplayed()
                        .getUnclippedBoundsInRoot()

                    val acceptNode = composeRule.onNodeWithTag("voice_incoming_accept_button")
                    val declineNode = composeRule.onNodeWithTag("voice_incoming_decline_button")
                    val silenceNode = composeRule.onNodeWithTag("voice_incoming_silence_button")

                    val _ = acceptNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    val _ = declineNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    val _ = silenceNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

                    val acceptBounds = acceptNode.getUnclippedBoundsInRoot()
                    val declineBounds = declineNode.getUnclippedBoundsInRoot()
                    val silenceBounds = silenceNode.getUnclippedBoundsInRoot()

                    assertNoOverlap(acceptBounds, declineBounds, "accept/decline ($ctx)")
                    assertNoOverlap(acceptBounds, silenceBounds, "accept/silence ($ctx)")
                    assertNoOverlap(declineBounds, silenceBounds, "decline/silence ($ctx)")

                    assertLabelNotTruncated(acceptLabel, ctx)
                    assertLabelNotTruncated(declineLabel, ctx)
                    assertLabelNotTruncated(silenceLabel, ctx)

                    // Accept and Decline stay on the primary row, and Silence wraps cleanly below on 360dp phones.
                    assertTrue(
                        "Accept and Decline should share the primary row ($ctx): accept=$acceptBounds, decline=$declineBounds",
                        abs((acceptBounds.top - declineBounds.top).value) <= 1f,
                    )
                    assertTrue(
                        "Silence should wrap below Accept/Decline on 360dp phones ($ctx): accept=$acceptBounds, silence=$silenceBounds",
                        silenceBounds.top >= acceptBounds.bottom - 0.5.dp,
                    )
                    // All buttons remain inside the banner's horizontal bounds.
                    assertTrue(
                        "Buttons must stay inside banner bounds ($ctx): banner=$bannerBounds, silence=$silenceBounds",
                        acceptBounds.right <= bannerBounds.right + 0.5.dp &&
                            declineBounds.right <= bannerBounds.right + 0.5.dp &&
                            silenceBounds.right <= bannerBounds.right + 0.5.dp,
                    )
                }
            }
        }
    }

    @Test
    fun wideViewportKeepsAllThreeRingingButtonsOnSingleRowAt1x() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val acceptLabel = app.getString(R.string.social_voice_call_accept)
        val declineLabel = app.getString(R.string.social_voice_call_decline)
        val silenceLabel = app.getString(R.string.social_voice_call_silence)

        var bannerWidth by mutableStateOf(580.dp)
        var densityProfile by mutableStateOf(DensityProfile.COMFORTABLE)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.0f),
            ) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = LayoutPacks.DEFAULT.copy(
                        key = "banner_wide_${densityProfile.name.lowercase()}",
                        densityProfile = densityProfile,
                    ),
                ) {
                    Box(modifier = Modifier.width(bannerWidth)) {
                        IncomingVoiceCallBanner(
                            call = sampleCall(),
                            onAccept = {},
                            onDecline = {},
                            isRinging = true,
                            onSilence = {},
                        )
                    }
                }
            }
        }

        // 600dp viewport: ChatScreen (~580dp banner) and VoiceControlsSheet (~568dp banner)
        for (width in listOf(580.dp, 568.dp)) {
            for (profile in DensityProfile.entries) {
                composeRule.runOnIdle {
                    bannerWidth = width
                    densityProfile = profile
                }
                composeRule.waitForIdle()

                val ctx = "wide width=$width, density=$profile"
                val acceptBounds = composeRule.onNodeWithTag("voice_incoming_accept_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
                val declineBounds = composeRule.onNodeWithTag("voice_incoming_decline_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
                val silenceBounds = composeRule.onNodeWithTag("voice_incoming_silence_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()

                assertTrue(
                    "All three buttons should stay on a single horizontal row ($ctx): " +
                        "accept=$acceptBounds, decline=$declineBounds, silence=$silenceBounds",
                    abs((acceptBounds.top - declineBounds.top).value) <= 1f &&
                        abs((acceptBounds.top - silenceBounds.top).value) <= 1f,
                )
                assertNoOverlap(acceptBounds, declineBounds, "wide accept/decline ($ctx)")
                assertNoOverlap(declineBounds, silenceBounds, "wide decline/silence ($ctx)")

                assertLabelNotTruncated(acceptLabel, ctx)
                assertLabelNotTruncated(declineLabel, ctx)
                assertLabelNotTruncated(silenceLabel, ctx)
            }
        }
    }

    @Test
    fun extremeFontScale2xReflowsButtonsCleanlyWithoutClippingOrOverlap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val acceptLabel = app.getString(R.string.social_voice_call_accept)
        val declineLabel = app.getString(R.string.social_voice_call_decline)
        val silenceLabel = app.getString(R.string.social_voice_call_silence)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = LayoutPacks.DEFAULT.copy(
                        key = "banner_2x_comfortable",
                        densityProfile = DensityProfile.COMFORTABLE,
                    ),
                ) {
                    // 360dp phone with VoiceControlsSheet inset -> 328dp banner
                    Box(modifier = Modifier.width(328.dp)) {
                        IncomingVoiceCallBanner(
                            call = sampleCall(),
                            onAccept = {},
                            onDecline = {},
                            isRinging = true,
                            onSilence = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag("voice_incoming_call_banner")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val acceptBounds = composeRule.onNodeWithTag("voice_incoming_accept_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val declineBounds = composeRule.onNodeWithTag("voice_incoming_decline_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val silenceBounds = composeRule.onNodeWithTag("voice_incoming_silence_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()

        assertNoOverlap(acceptBounds, declineBounds, "2.0x accept/decline")
        assertNoOverlap(acceptBounds, silenceBounds, "2.0x accept/silence")
        assertNoOverlap(declineBounds, silenceBounds, "2.0x decline/silence")

        assertLabelNotTruncated(acceptLabel, "328dp 2.0x")
        assertLabelNotTruncated(declineLabel, "328dp 2.0x")
        assertLabelNotTruncated(silenceLabel, "328dp 2.0x")

        assertTrue(
            "Decline must reflow onto a separate row below Accept at 2.0x font scale: accept=$acceptBounds, decline=$declineBounds",
            declineBounds.top >= acceptBounds.bottom - 0.5.dp,
        )
        assertTrue(
            "Silence must reflow onto a separate row below Decline at 2.0x font scale: decline=$declineBounds, silence=$silenceBounds",
            silenceBounds.top >= declineBounds.bottom - 0.5.dp,
        )
        assertTrue(
            "Buttons must remain inside banner bounds at 2.0x: banner=$bannerBounds",
            acceptBounds.right <= bannerBounds.right + 0.5.dp &&
                declineBounds.right <= bannerBounds.right + 0.5.dp &&
                silenceBounds.right <= bannerBounds.right + 0.5.dp,
        )
    }

    @Test
    fun nonRingingBannerSharesPrimaryRowEvenlyAndFiresCallbacks() {
        var acceptClicks = 0
        var declineClicks = 0
        var silenceClicks = 0
        var ringing by mutableStateOf(false)
        var silenceHandler by mutableStateOf<(() -> Unit)?>(value = { silenceClicks++ })
        var resolvedCardPadding = 0.dp

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.DEFAULT.copy(
                    key = "banner_non_ringing",
                    densityProfile = DensityProfile.COMFORTABLE,
                ),
            ) {
                resolvedCardPadding = LocalLinkpointLook.current.densityTokens.cardPadding
                Box(modifier = Modifier.width(340.dp)) {
                    IncomingVoiceCallBanner(
                        call = sampleCall(),
                        onAccept = { acceptClicks++ },
                        onDecline = { declineClicks++ },
                        isRinging = ringing,
                        onSilence = silenceHandler,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("voice_incoming_silence_button").assertDoesNotExist()

        val bannerBounds = composeRule.onNodeWithTag("voice_incoming_call_banner")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val acceptNode = composeRule.onNodeWithTag("voice_incoming_accept_button")
        val declineNode = composeRule.onNodeWithTag("voice_incoming_decline_button")

        val acceptBounds = acceptNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val declineBounds = declineNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "Accept and Decline must share the primary row: accept=$acceptBounds, decline=$declineBounds",
            abs((acceptBounds.top - declineBounds.top).value) <= 1f,
        )
        assertTrue(
            "Accept and Decline should share width evenly: accept=${acceptBounds.width}, decline=${declineBounds.width}",
            abs((acceptBounds.width - declineBounds.width).value) <= 2f,
        )
        // Banner uses densityTokens.cardPadding on each side; Accept+Decline+gap should span the inner width.
        val expectedInnerWidth = bannerBounds.width - (resolvedCardPadding * 2)
        val spannedWidth = declineBounds.right - acceptBounds.left
        assertTrue(
            "Primary row should span the full inner banner width: expected=$expectedInnerWidth, actual=$spannedWidth",
            abs((expectedInnerWidth - spannedWidth).value) <= 2f,
        )

        val _ = acceptNode.performClick()
        val _ = declineNode.performClick()
        assertEquals(1, acceptClicks)
        assertEquals(1, declineClicks)
        assertEquals(0, silenceClicks)

        // When isRinging is true but onSilence is null, Silence remains hidden and Accept/Decline share row 1.
        composeRule.runOnIdle {
            ringing = true
            silenceHandler = null
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_incoming_silence_button").assertDoesNotExist()
        val acceptNullSilenceBounds = acceptNode.getUnclippedBoundsInRoot()
        val declineNullSilenceBounds = declineNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Accept and Decline must still share row 1 when onSilence is null",
            abs((acceptNullSilenceBounds.top - declineNullSilenceBounds.top).value) <= 1f &&
                abs((acceptNullSilenceBounds.width - declineNullSilenceBounds.width).value) <= 2f,
        )

        composeRule.runOnIdle { silenceHandler = { silenceClicks++ } }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("voice_incoming_silence_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, silenceClicks)
    }

    @Test
    fun bannerMeasuresSafelyInsideIntrinsicSizeMinAndLcarsTheme() {
        var useIntrinsicWidth by mutableStateOf(false)
        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.LCARS,
            ) {
                val containerModifier = if (useIntrinsicWidth) {
                    Modifier.width(IntrinsicSize.Min)
                } else {
                    Modifier
                        .width(340.dp)
                        .height(IntrinsicSize.Min)
                        .padding(horizontal = 4.dp)
                }
                Box(modifier = containerModifier) {
                    IncomingVoiceCallBanner(
                        call = sampleCall(),
                        onAccept = {},
                        onDecline = {},
                        isRinging = true,
                        onSilence = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("voice_incoming_call_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("voice_incoming_accept_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("voice_incoming_decline_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("voice_incoming_silence_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeRule.runOnIdle { useIntrinsicWidth = true }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("voice_incoming_call_banner").assertIsDisplayed()
    }
}
