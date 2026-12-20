package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class TeleportMessageDialogComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offerDialogSubmitsCustomMessageAndUpdatesInlineFriendPolicies() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var submitted: String? = null
        var autoAccept by mutableStateOf(false)
        var exemptBusy by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TeleportMessageDialog(
                    recipientName = "Elena Vance",
                    mode = TeleportMessageMode.OFFER,
                    isFriend = true,
                    autoAcceptFriendTp = autoAccept,
                    onAutoAcceptFriendTpChange = { autoAccept = it },
                    busyExemptFriendsFromTpDecline = exemptBusy,
                    onBusyExemptFriendsFromTpDeclineChange = { exemptBusy = it },
                    onConfirm = { submitted = it },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("teleport_message_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("teleport_message_recipient")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_teleport_dialog_recipient_friend, "Elena Vance"))
        val _ = composeRule.onNodeWithTag("teleport_message_confirm_btn").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("teleport_message_cancel_btn").assertHeightIsAtLeast(48.dp)

        // Toggle both friend policy switches inline
        val _ = composeRule.onNodeWithTag("teleport_dialog_auto_accept_friend_tp_switch").performClick()
        val _ = composeRule.onNodeWithTag("teleport_dialog_busy_exempt_friends_tp_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(autoAccept)
        assertTrue(exemptBusy)

        // Enter custom teleport message and confirm
        val input = composeRule.onNodeWithTag("teleport_message_input")
        input.performTextClearance()
        input.performTextInput("Join me at the gallery rooftop!")
        val _ = composeRule.onNodeWithTag("teleport_message_confirm_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("Join me at the gallery rooftop!", submitted)
    }

    @Test
    fun emptyInputFallsBackToModeDefaultForOfferAndRequest() {
        var submittedOffer: String? = null
        var mode by mutableStateOf(TeleportMessageMode.OFFER)
        var submittedRequest: String? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TeleportMessageDialog(
                    recipientName = "Marcus Thorne",
                    mode = mode,
                    onConfirm = { msg ->
                        if (mode == TeleportMessageMode.OFFER) {
                            submittedOffer = msg
                        } else {
                            submittedRequest = msg
                        }
                    },
                    onDismiss = {},
                )
            }
        }

        // Clear offer input -> falls back to "Join me"
        val offerInput = composeRule.onNodeWithTag("teleport_message_input")
        offerInput.performTextClearance()
        offerInput.performTextInput("   ")
        val _ = composeRule.onNodeWithTag("teleport_message_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals("Join me", submittedOffer)

        // Switch to REQUEST mode and clear input -> falls back to default request prompt
        mode = TeleportMessageMode.REQUEST
        composeRule.waitForIdle()
        val reqInput = composeRule.onNodeWithTag("teleport_message_input")
        reqInput.performTextClearance()
        val _ = composeRule.onNodeWithTag("teleport_message_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals("Could you send me a teleport?", submittedRequest)
    }

    @Test
    fun truncateTeleportMessageUtf8ClampsTo254BytesWithoutSplittingCodePoints() {
        val ascii = "a".repeat(300)
        val clampedAscii = truncateTeleportMessageUtf8(ascii)
        assertEquals(254, clampedAscii.toByteArray(Charsets.UTF_8).size)

        // 4-byte emoji repeated 70 times = 280 bytes -> should clamp to 63 emojis (252 bytes)
        val emojis = "\uD83D\uDE80".repeat(70)
        val clampedEmojis = truncateTeleportMessageUtf8(emojis)
        assertEquals(252, clampedEmojis.toByteArray(Charsets.UTF_8).size)
        assertEquals(63 * 2, clampedEmojis.length)
    }
}
