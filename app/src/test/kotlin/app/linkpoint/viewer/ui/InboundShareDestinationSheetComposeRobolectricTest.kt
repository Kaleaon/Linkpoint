package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.viewer.PendingInboundTextShare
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InboundShareDestinationSheetComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun destinationSheetRendersPreviewConversationsAndRoutesSelections() {
        val ariaId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        var selectedLocal = false
        var selectedIm: Pair<UUID, String>? = null
        var selectedGroup: Pair<UUID, String>? = null
        var selectedNotecard = false
        var dismissed = false

        val share = PendingInboundTextShare(
            text = "Meet at Caledon Oxbridge main plaza at 6 PM SLT!",
            sourceAppLabel = "Chrome",
        )
        val conversations = listOf(
            ShareConversationDestination.PrivateIm(
                id = ariaId,
                displayName = "Aria Vance",
                sortTimestampMs = 3_000L,
            ),
            ShareConversationDestination.GroupChat(
                id = groupId,
                displayName = "Builders Brewery",
                sortTimestampMs = 2_000L,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InboundShareDestinationSheetContent(
                    share = share,
                    conversations = conversations,
                    onSelectLocalChat = { selectedLocal = true },
                    onSelectIm = { id, name -> selectedIm = id to name },
                    onSelectGroup = { id, name -> selectedGroup = id to name },
                    onSaveAsNotecard = { selectedNotecard = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inbound_share_preview_card").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Shared from Chrome", substring = true).assertIsDisplayed()

        val localNode = composeRule.onNodeWithTag("inbound_share_dest_local")
        val _ = localNode.assertIsDisplayed()
        val _ = localNode.assertHeightIsAtLeast(48.dp)
        val _ = localNode.performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(selectedLocal)

        val imNode = composeRule.onNodeWithTag("inbound_share_dest_im_$ariaId")
        val _ = imNode.performScrollTo()
        val _ = imNode.assertIsDisplayed()
        val _ = imNode.assertHeightIsAtLeast(48.dp)
        val _ = imNode.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(ariaId to "Aria Vance", selectedIm)

        val groupNode = composeRule.onNodeWithTag("inbound_share_dest_group_$groupId")
        val _ = groupNode.performScrollTo()
        val _ = groupNode.assertIsDisplayed()
        val _ = groupNode.assertHeightIsAtLeast(48.dp)
        val _ = groupNode.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(groupId to "Builders Brewery", selectedGroup)

        val notecardNode = composeRule.onNodeWithTag("inbound_share_dest_notecard")
        val _ = notecardNode.performScrollTo()
        val _ = notecardNode.assertIsDisplayed()
        val _ = notecardNode.assertHeightIsAtLeast(48.dp)
        val _ = notecardNode.performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(selectedNotecard)

        val _ = composeRule.onNodeWithContentDescription("Close share sheet")
            .performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(dismissed)
    }

    @Test
    fun batchQueueStripRendersItemsWithTouchTargetsAndHandlesSelectionAndSkip() {
        var selectedIdx = -1
        var skipped = false
        val queue = listOf(
            QueuedUploadImage(id = 0, filePath = "/tmp/a.jpg", displayName = "skybox_1.jpg"),
            QueuedUploadImage(id = 1, filePath = "/tmp/b.png", displayName = "neon_sign.png"),
            QueuedUploadImage(
                id = 2,
                filePath = "/tmp/c.jpg",
                displayName = "done.jpg",
                status = QueuedUploadStatus.UPLOADED,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SharedImageBatchQueueStrip(
                    queue = queue,
                    activeIndex = 0,
                    thumbnails = emptyMap(),
                    busy = false,
                    onSelectIndex = { selectedIdx = it },
                    onSkipCurrent = { skipped = true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("upload_batch_queue_strip").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("upload_queue_progress_label").assertIsDisplayed()

        val item1 = composeRule.onNodeWithTag("upload_queue_item_1")
        val _ = item1.assertIsDisplayed()
        val _ = item1.assertHeightIsAtLeast(48.dp)
        val _ = item1.performClick()
        assertEquals(1, selectedIdx)

        val skipBtn = composeRule.onNodeWithTag("upload_queue_skip_btn")
        val _ = skipBtn.assertIsDisplayed()
        val _ = skipBtn.assertHeightIsAtLeast(48.dp)
        val _ = skipBtn.performClick()
        assertTrue(skipped)
    }

    @Test
    fun buildInboundShareConversationsOrdersByRecencyAndExcludesMutedPeers() {
        val activePeer = UUID.randomUUID()
        val mutedPeer = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val imThreads = listOf(
            ImThreadSummary(
                peerId = activePeer,
                peerName = "Aria Vance",
                preview = "See you soon",
                lastTimestampMs = 5_000L,
            ),
            ImThreadSummary(
                peerId = mutedPeer,
                peerName = "Muted User",
                preview = "Spam",
                lastTimestampMs = 9_000L,
            ),
        )
        val groupEntry = GroupChatEntry(
            id = 1L,
            groupId = groupId,
            fromId = UUID.randomUUID(),
            fromName = "Builder",
            text = "Workshop starts soon",
            timestampMs = 7_000L,
        )

        val result = buildInboundShareConversations(
            imThreads = imThreads,
            imsBySession = emptyMap(),
            selfId = null,
            knownNames = emptyMap(),
            friends = emptyList(),
            mutedIds = setOf(mutedPeer),
            groups = listOf(GroupInfo(id = groupId, name = "Builders Brewery", acceptNotices = true)),
            groupChat = mapOf(groupId to listOf(groupEntry)),
            activeGroupSessions = setOf(groupId),
        )

        assertEquals(2, result.size)
        assertTrue(result[0] is ShareConversationDestination.GroupChat)
        assertEquals("Builders Brewery", result[0].displayName)
        assertTrue(result[1] is ShareConversationDestination.PrivateIm)
        assertEquals("Aria Vance", result[1].displayName)
    }
}
