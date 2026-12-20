package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.TranscriptJumpToBottomPill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class TranscriptJumpPillComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleMessages(range: IntRange, outgoingIds: Set<Int> = emptySet()): List<TranscriptMessage> = range.map { idx ->
        val outgoing = idx in outgoingIds
        TranscriptMessage(
            id = idx.toLong(),
            timestampMs = 1_700_000_000_000L + idx * 1_000L,
            outgoing = outgoing,
            isSystem = false,
            senderHeader = if (outgoing) "You" else "Resident $idx",
            bodyText = "Message body line #$idx with enough text to ensure multi-line height in transcript.",
            senderId = null,
            actionSenderName = if (outgoing) "You" else "Resident $idx",
            isObject = false,
            isHistorical = false,
        )
    }

    @Test
    fun fullJumpPillMeetsTouchTargetSemanticsAndShowsLocalizedUnreadCount() {
        var clicks = 0
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TranscriptJumpToBottomPill(
                    visible = true,
                    unreadBelowCount = 3,
                    onClick = { clicks++ },
                )
            }
        }

        val pill = composeRule.onNodeWithTag("transcript_jump_to_bottom_pill")
        val _ = pill.assertIsDisplayed()
        val _ = pill.assertWidthIsAtLeast(48.dp)
        val _ = pill.assertHeightIsAtLeast(48.dp)
        val _ = pill.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val _ = pill.assertContentDescriptionEquals("3 new messages below. Jump to latest.")
        val _ = pill.assertTextContains("3 new messages")
        val _ = pill.performClick()
        composeRule.waitForIdle()
        assertEquals(1, clicks)
    }

    @Test
    fun compactJumpPillRendersLinkpointBadgeAndMeetsTouchTarget() {
        var clicks = 0
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TranscriptJumpToBottomPill(
                    visible = true,
                    unreadBelowCount = 5,
                    onClick = { clicks++ },
                    compact = true,
                    testTag = "world_chat_jump_to_bottom_pill",
                )
            }
        }

        val pill = composeRule.onNodeWithTag("world_chat_jump_to_bottom_pill")
        val _ = pill.assertIsDisplayed()
        val _ = pill.assertWidthIsAtLeast(48.dp)
        val _ = pill.assertHeightIsAtLeast(48.dp)
        val _ = pill.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val _ = pill.assertContentDescriptionEquals("5 new messages below. Jump to latest.")
        val _ = pill.performClick()
        composeRule.waitForIdle()
        assertEquals(1, clicks)
    }

    @Test
    fun zeroUnreadJumpPillUsesBaseJumpContentDescriptionAndMeetsTouchTarget() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TranscriptJumpToBottomPill(
                    visible = true,
                    unreadBelowCount = 0,
                    onClick = {},
                )
            }
        }

        val pill = composeRule.onNodeWithTag("transcript_jump_to_bottom_pill")
        val _ = pill.assertIsDisplayed()
        val _ = pill.assertWidthIsAtLeast(48.dp)
        val _ = pill.assertHeightIsAtLeast(48.dp)
        val _ = pill.assertContentDescriptionEquals("Jump to latest messages")
    }

    @Test
    fun transcriptListPreservesScrollPositionWhileScrolledUpAndJumpsOnPillTap() {
        var messages by mutableStateOf(sampleMessages(1..25))
        val listState = LazyListState()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.width(360.dp).height(320.dp)) {
                    TranscriptList(
                        messages = messages,
                        emptyMessage = "Empty",
                        clipboardLabel = "Chat",
                        rowTestTagPrefix = "test_msg_",
                        modifier = Modifier.fillMaxSize(),
                        listState = listState,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Initially pinned to bottom
        composeRule.onNodeWithTag("transcript_jump_to_bottom_pill").assertDoesNotExist()

        // Scroll up to top of history
        composeRule.runOnIdle {
            listState.requestScrollToItem(0)
        }
        composeRule.waitForIdle()

        val pill = composeRule.onNodeWithTag("transcript_jump_to_bottom_pill")
        val _ = pill.assertIsDisplayed()

        // New incoming messages arrive while scrolled up -> viewport stays anchored at index 0
        composeRule.runOnUiThread {
            messages = sampleMessages(1..28)
        }
        composeRule.waitForIdle()

        assertEquals(0, listState.firstVisibleItemIndex)
        val _ = pill.assertTextContains("3 new messages")

        // Tapping the pill scrolls back to bottom and hides the pill
        val _ = pill.performClick()
        composeRule.waitForIdle()

        assertTrue(
            "Expected list to scroll near newest message after tapping jump pill",
            listState.firstVisibleItemIndex > 15,
        )
        composeRule.onNodeWithTag("transcript_jump_to_bottom_pill").assertDoesNotExist()
    }
}
