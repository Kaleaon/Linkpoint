package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupSessionParticipant
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GroupRosterModerationComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun buildGroupRosterParticipantsMergesSilentLiveMembersAndSortsModeratorsFirst() {
        val groupId = UUID.randomUUID()
        val selfId = UUID.randomUUID()
        val modId = UUID.randomUUID()
        val silentId = UUID.randomUUID()
        val pastSpeakerId = UUID.randomUUID()

        val liveParticipants = mapOf(
            selfId to GroupSessionParticipant(selfId, "Avery Vance", isModerator = true),
            modId to GroupSessionParticipant(modId, "Kira Solis", isModerator = true),
            silentId to GroupSessionParticipant(silentId, "—", isModerator = false, isTextMuted = true),
        )
        val lines = listOf(
            GroupChatEntry(
                id = 1L,
                groupId = groupId,
                fromId = pastSpeakerId,
                fromName = "Aaron Past",
                text = "Earlier message",
                timestampMs = 1_000L,
            ),
        )
        val knownNames = mapOf(silentId to "Devon Park")

        val roster = buildGroupRosterParticipants(
            lines = lines,
            friends = emptyList(),
            nearby = listOf(NearbyAvatar(id = silentId, name = "Devon Park", x = 10, y = 10, z = 25, distance = 8.0)),
            contacts = emptyList(),
            mutedIds = emptySet(),
            selfId = selfId,
            liveParticipants = liveParticipants,
            knownNames = knownNames,
        )

        assertEquals(4, roster.size)
        // Moderators first, alphabetically: Avery Vance, Kira Solis
        assertEquals(selfId, roster[0].id)
        assertTrue(roster[0].isModerator)
        assertEquals(modId, roster[1].id)
        assertTrue(roster[1].isModerator)
        // Next: live silent member resolved via knownNames
        assertEquals(silentId, roster[2].id)
        assertEquals("Devon Park", roster[2].name)
        assertTrue(roster[2].isLiveSessionMember)
        assertEquals(0, roster[2].messageCount)
        assertTrue(roster[2].isTextMuted)
        // Finally: offline past speaker
        assertEquals(pastSpeakerId, roster[3].id)
        assertFalse(roster[3].isLiveSessionMember)
    }

    @Test
    fun moderatorRosterSupportsFiltersInlineMuteTogglesOverflowMenuAndProtectsSelf() {
        val selfId = UUID.randomUUID()
        val modId = UUID.randomUUID()
        val textMutedId = UUID.randomUUID()
        val voiceMutedId = UUID.randomUUID()
        val silentId = UUID.randomUUID()

        val participants = listOf(
            GroupRosterParticipant(
                id = selfId,
                name = "Avery Vance",
                isOnline = true,
                isNearby = false,
                isFriend = false,
                isSavedContact = false,
                isBlocked = false,
                isSelf = true,
                messageCount = 1,
                isModerator = true,
                isLiveSessionMember = true,
            ),
            GroupRosterParticipant(
                id = modId,
                name = "Kira Solis",
                isOnline = true,
                isNearby = false,
                isFriend = false,
                isSavedContact = false,
                isBlocked = false,
                isSelf = false,
                messageCount = 2,
                isModerator = true,
                isLiveSessionMember = true,
            ),
            GroupRosterParticipant(
                id = textMutedId,
                name = "Marcus Thorne",
                isOnline = true,
                isNearby = false,
                isFriend = false,
                isSavedContact = false,
                isBlocked = false,
                isSelf = false,
                messageCount = 1,
                isTextMuted = true,
                isLiveSessionMember = true,
            ),
            GroupRosterParticipant(
                id = voiceMutedId,
                name = "Nadia Chen",
                isOnline = true,
                isNearby = true,
                isFriend = false,
                isSavedContact = false,
                isBlocked = false,
                isSelf = false,
                messageCount = 1,
                isVoiceMuted = true,
                isLiveSessionMember = true,
            ),
            GroupRosterParticipant(
                id = silentId,
                name = "Devon Park",
                isOnline = true,
                isNearby = false,
                isFriend = false,
                isSavedContact = false,
                isBlocked = false,
                isSelf = false,
                messageCount = 0,
                isLiveSessionMember = true,
            ),
        )

        val muteCalls = mutableListOf<Triple<UUID, Boolean, Boolean>>()
        val blockCalls = mutableListOf<Triple<UUID, String, Boolean>>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupRosterPanel(
                    groupName = "Builders Guild",
                    participants = participants,
                    onClose = {},
                    onOpenProfile = { _, _ -> },
                    onToggleBlock = { id, name, blocked -> blockCalls += Triple(id, name, blocked) },
                    canModerate = true,
                    onToggleGroupMute = { id, textMuted, voiceMuted ->
                        muteCalls += Triple(id, textMuted, voiceMuted)
                    },
                )
            }
        }

        // All 5 participants visible initially, including silent member (scroll list for 5th row)
        val _ = composeRule.onNodeWithTag("group_roster_row_$selfId").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Text muted · Online").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roster_list")
            .performScrollToNode(hasTestTag("group_roster_row_$silentId"))
        val _ = composeRule.onNodeWithTag("group_roster_row_$silentId").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Silent in session · Online").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Voice muted · Nearby").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roster_list")
            .performScrollToNode(hasTestTag("group_roster_row_$selfId"))

        // Self row exposes profile only, never mute or block
        val _ = composeRule.onNodeWithTag("group_roster_profile_$selfId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_roster_mute_text_$selfId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_roster_mute_voice_$selfId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_roster_more_$selfId").assertDoesNotExist()

        // Touch target >= 48dp on inline moderator mute toggles (scroll rows back into composition)
        val _ = composeRule.onNodeWithTag("group_roster_list")
            .performScrollToNode(hasTestTag("group_roster_row_$voiceMutedId"))
        val _ = composeRule.onNodeWithTag("group_roster_list")
            .performScrollToNode(hasTestTag("group_roster_row_$textMutedId"))
        val _ = composeRule.onNodeWithTag("group_roster_mute_text_$textMutedId")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("group_roster_mute_voice_$voiceMutedId")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Tapping text mute unmutes Marcus (was textMuted=true, voiceMuted=false)
        val _ = composeRule.onNodeWithTag("group_roster_mute_text_$textMutedId").performClick()
        assertEquals(listOf(Triple(textMutedId, false, false)), muteCalls)

        // Tapping voice mute mutes Kira (was textMuted=false, voiceMuted=false)
        val _ = composeRule.onNodeWithTag("group_roster_list")
            .performScrollToNode(hasTestTag("group_roster_row_$modId"))
        val _ = composeRule.onNodeWithTag("group_roster_mute_voice_$modId").performClick()
        assertEquals(Triple(modId, false, true), muteCalls.last())

        // Overflow menu exposes personal Block action separately from moderation
        val _ = composeRule.onNodeWithTag("group_roster_more_$modId").performClick()
        val _ = composeRule.onNodeWithTag("group_roster_block_$modId").performClick()
        assertEquals(listOf(Triple(modId, "Kira Solis", false)), blockCalls)

        // Moderators filter chip narrows to moderators only
        val _ = composeRule.onNodeWithTag("group_roster_filter_moderators").performClick()
        val _ = composeRule.onNodeWithTag("group_roster_row_$selfId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roster_row_$modId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_roster_row_$silentId").assertDoesNotExist()

        // Muted filter chip narrows to muted participants only
        val _ = composeRule.onNodeWithTag("group_roster_filter_muted").performClick()
        val _ = composeRule.onNodeWithTag("group_roster_row_$textMutedId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roster_row_$voiceMutedId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_roster_row_$modId").assertDoesNotExist()
    }

    @Test
    fun nonModeratorSeesLiveStatusWithoutGroupModerationButtonsAndKeepsPersonalActions() {
        val targetId = UUID.randomUUID()
        val participants = listOf(
            GroupRosterParticipant(
                id = targetId,
                name = "Marcus Thorne",
                isOnline = true,
                isNearby = false,
                isFriend = false,
                isSavedContact = false,
                isBlocked = false,
                isSelf = false,
                messageCount = 1,
                isModerator = true,
                isTextMuted = true,
                isLiveSessionMember = true,
            ),
        )
        var profileOpened = false
        var blockToggled = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupRosterPanel(
                    groupName = "Builders Guild",
                    participants = participants,
                    onClose = {},
                    onOpenProfile = { _, _ -> profileOpened = true },
                    onToggleBlock = { _, _, _ -> blockToggled = true },
                    canModerate = false,
                )
            }
        }

        val _ = composeRule.onNodeWithText("Moderator · Text muted · Online").assertIsDisplayed()
        composeRule.onNodeWithTag("group_roster_mute_text_$targetId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_roster_mute_voice_$targetId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_roster_more_$targetId").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("group_roster_profile_$targetId").performClick()
        val _ = composeRule.onNodeWithTag("group_roster_block_$targetId").performClick()
        assertTrue(profileOpened)
        assertTrue(blockToggled)
    }

    @Test
    fun moderationErrorBannerDisplaysAndDismissesCleanly() {
        var errorMessage by mutableStateOf<String?>("The simulator rejected the group mute update.")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupRosterPanel(
                    groupName = "Builders Guild",
                    participants = emptyList(),
                    onClose = {},
                    onOpenProfile = { _, _ -> },
                    onToggleBlock = { _, _, _ -> },
                    canModerate = true,
                    moderationError = errorMessage,
                    onDismissError = { errorMessage = null },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_roster_error_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("The simulator rejected the group mute update.").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roster_error_dismiss").performClick()
        composeRule.onNodeWithTag("group_roster_error_banner").assertDoesNotExist()
    }
}
