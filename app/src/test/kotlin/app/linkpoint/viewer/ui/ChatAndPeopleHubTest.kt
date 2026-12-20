package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Unit and source-contract tests for the Friends disclosure sheet, single Radar selection bar,
 * and Rich Chat Hub (SLurl landmark cards, inline teleport lure cards, thread switchers,
 * message action sheet, and session-derived group participant roster).
 */
class ChatAndPeopleHubTest {

    @Test
    fun extractSlurlDestinationsParsesExplicitSlurlsAndDeduplicates() {
        val text = buildString {
            append("Meet me at secondlife://Da%20Boom/128/128/25, or ")
            append("https://maps.secondlife.com/secondlife/Da%20Boom/128/128/25! ")
            append("Also check hop://grid.example.org:8002/Sandbox%20Island/64/192/30.")
        }

        val destinations = extractSlurlDestinations(text)
        assertEquals(2, destinations.size)

        assertEquals("Da Boom", destinations[0].region)
        assertEquals(128, destinations[0].x)
        assertEquals(128, destinations[0].y)
        assertEquals(25, destinations[0].z)

        assertEquals("Sandbox Island", destinations[1].region)
        assertEquals(64, destinations[1].x)
        assertEquals(192, destinations[1].y)
        assertEquals(30, destinations[1].z)
        assertEquals("grid.example.org:8002", destinations[1].gridHost)
    }

    @Test
    fun extractSlurlDestinationsIgnoresPlainChatAndNonSlurlUrls() {
        val text = "Hello! Visit https://example.com/path or talk about Da Boom/128/128/25 without scheme."
        assertTrue(extractSlurlDestinations(text).isEmpty())
        assertTrue(extractSlurlDestinations("   ").isEmpty())
    }

    @Test
    fun matchLuresForPeerMatchesByAgentIdOrFallbackName() {
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val lureById = PendingOffer.Lure(
            id = UUID.randomUUID(),
            fromName = "Alice Resident",
            text = "Join me at Da Boom",
            fromAgentId = peerA,
        )
        val lureByNameOnly = PendingOffer.Lure(
            id = UUID.randomUUID(),
            fromName = "alice resident",
            text = "Second invite",
            fromAgentId = Messages.NULL_UUID,
        )
        val lureOtherPeer = PendingOffer.Lure(
            id = UUID.randomUUID(),
            fromName = "Bob Resident",
            text = "Come over",
            fromAgentId = peerB,
        )
        val friendship = PendingOffer.Friend(
            id = UUID.randomUUID(),
            fromName = "Alice Resident",
            text = "Be my friend?",
            fromAgentId = peerA,
        )

        val matched = matchLuresForPeer(
            offers = listOf(lureById, lureByNameOnly, lureOtherPeer, friendship),
            peerId = peerA,
            peerName = "Alice Resident",
        )
        assertEquals(listOf(lureById, lureByNameOnly), matched)
    }

    @Test
    fun buildImThreadSummariesMergesMessagesLuresAndOpenPeer() {
        val selfId = UUID.randomUUID()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val openOnlyPeer = UUID.randomUUID()

        val ims = listOf(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = peerA,
                fromName = "Alice Resident",
                text = "Hey there!",
                sessionId = peerA,
                outgoing = false,
                timestampMs = 1_000L,
            ),
            ChatEntry(
                id = 2L,
                kind = ChatKind.IM,
                fromId = peerA,
                fromName = "Me",
                text = "On my way",
                sessionId = peerA,
                outgoing = true,
                timestampMs = 2_000L,
            ),
        )
        val offers = listOf(
            PendingOffer.Lure(
                id = UUID.randomUUID(),
                fromName = "Bob Resident",
                text = "TP to Sky Deck",
                fromAgentId = peerB,
            ),
        )

        val summaries = buildImThreadSummaries(
            ims = ims,
            offers = offers,
            openPeerId = openOnlyPeer,
            openPeerName = "Cara Resident",
            selfId = selfId,
        )

        assertEquals(3, summaries.size)
        assertEquals(openOnlyPeer, summaries[0].peerId)
        assertEquals(peerB, summaries[1].peerId)
        assertTrue(summaries[1].hasPendingLure)
        assertEquals(peerA, summaries[2].peerId)
        assertEquals("Alice Resident", summaries[2].peerName)
        assertEquals("On my way", summaries[2].preview)
        assertFalse(summaries[2].hasPendingLure)
    }

    @Test
    fun buildImThreadSummariesFiltersDismissedThreadsAndReopensOnNewerMessageOrLureOrOpen() {
        val selfId = UUID.randomUUID()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val peerC = UUID.randomUUID()

        val initialIms = listOf(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = peerA,
                fromName = "Alice Resident",
                text = "See you later",
                sessionId = peerA,
                outgoing = false,
                timestampMs = 2_000L,
            ),
            ChatEntry(
                id = 2L,
                kind = ChatKind.IM,
                fromId = peerB,
                fromName = "Bob Resident",
                text = "Still chatting",
                sessionId = peerB,
                outgoing = false,
                timestampMs = 2_500L,
            ),
            ChatEntry(
                id = 3L,
                kind = ChatKind.IM,
                fromId = peerC,
                fromName = "Cara Resident",
                text = "Old thread",
                sessionId = peerC,
                outgoing = false,
                timestampMs = 1_500L,
            ),
        )

        // Dismiss peerA at its latest timestamp and peerC after its latest timestamp.
        val dismissed = mapOf(peerA to 2_000L, peerC to 1_800L)
        val filtered = buildImThreadSummaries(
            ims = initialIms,
            offers = emptyList(),
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
            dismissedAtMs = dismissed,
        )
        assertEquals(listOf(peerB), filtered.map { it.peerId })

        // Opening a dismissed peer shows it immediately with its existing preview intact.
        val reopenedByOpen = buildImThreadSummaries(
            ims = initialIms,
            offers = emptyList(),
            openPeerId = peerA,
            openPeerName = "Alice Resident",
            selfId = selfId,
            dismissedAtMs = dismissed,
        )
        assertEquals(listOf(peerB, peerA), reopenedByOpen.map { it.peerId })
        assertEquals("See you later", reopenedByOpen.first { it.peerId == peerA }.preview)

        // A newer message from peerA reopens peerA automatically at the top.
        val withNewerMessage = initialIms + ChatEntry(
            id = 4L,
            kind = ChatKind.IM,
            fromId = peerA,
            fromName = "Alice Resident",
            text = "Back online!",
            sessionId = peerA,
            outgoing = false,
            timestampMs = 3_000L,
        )
        val reopenedByMessage = buildImThreadSummaries(
            ims = withNewerMessage,
            offers = emptyList(),
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
            dismissedAtMs = dismissed,
        )
        assertEquals(listOf(peerA, peerB), reopenedByMessage.map { it.peerId })
        assertEquals("Back online!", reopenedByMessage[0].preview)

        // A pending teleport lure from dismissed peerC reopens peerC automatically.
        val lureFromC = listOf(
            PendingOffer.Lure(
                id = UUID.randomUUID(),
                fromName = "Cara Resident",
                text = "TP here!",
                fromAgentId = peerC,
            ),
        )
        val reopenedByLure = buildImThreadSummaries(
            ims = initialIms,
            offers = lureFromC,
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
            dismissedAtMs = dismissed,
        )
        assertEquals(listOf(peerB, peerC), reopenedByLure.map { it.peerId })
        assertTrue(reopenedByLure.first { it.peerId == peerC }.hasPendingLure)
    }

    @Test
    fun buildGroupRosterParticipantsDerivesAndSortsFromSessionState() {
        val selfId = UUID.randomUUID()
        val onlineFriendId = UUID.randomUUID()
        val nearbyStrangerId = UUID.randomUUID()
        val offlineBlockedId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val lines = listOf(
            GroupChatEntry(id = 1L, groupId = groupId, fromId = offlineBlockedId, fromName = "Zed Offline", text = "hi", timestampMs = 1_000L),
            GroupChatEntry(id = 2L, groupId = groupId, fromId = nearbyStrangerId, fromName = "Beta Nearby", text = "yo", timestampMs = 2_000L),
            GroupChatEntry(id = 3L, groupId = groupId, fromId = onlineFriendId, fromName = "Alpha Friend", text = "welcome", timestampMs = 3_000L),
            GroupChatEntry(id = 4L, groupId = groupId, fromId = onlineFriendId, fromName = "Alpha Friend", text = "second msg", timestampMs = 4_000L),
            GroupChatEntry(id = 5L, groupId = groupId, fromId = Messages.NULL_UUID, fromName = "System", text = "notice", timestampMs = 5_000L),
        )
        val friends = listOf(
            Friend(id = onlineFriendId, name = "Alpha Friend", online = true, rightsGiven = FriendRights.ONLINE, rightsHas = FriendRights.ONLINE),
        )
        val nearby = listOf(
            NearbyAvatar(id = nearbyStrangerId, name = "Beta Nearby", x = 10, y = 10, z = 25, distance = 12.0),
        )
        val contacts = listOf(
            Contact(id = onlineFriendId.toString(), name = "Alpha Friend", savedAt = 1_000L, updatedAt = 1_000L),
        )

        val roster = buildGroupRosterParticipants(
            lines = lines,
            friends = friends,
            nearby = nearby,
            contacts = contacts,
            mutedIds = setOf(offlineBlockedId),
            selfId = selfId,
        )

        assertEquals(3, roster.size)
        // Both nearbyStrangerId and onlineFriendId are online; nearby sorts ahead of non-nearby online.
        assertEquals(nearbyStrangerId, roster[0].id)
        assertTrue(roster[0].isOnline)
        assertTrue(roster[0].isNearby)

        assertEquals(onlineFriendId, roster[1].id)
        assertTrue(roster[1].isOnline)
        assertTrue(roster[1].isFriend)
        assertTrue(roster[1].isSavedContact)
        assertEquals(2, roster[1].messageCount)

        assertEquals(offlineBlockedId, roster[2].id)
        assertFalse(roster[2].isOnline)
        assertTrue(roster[2].isBlocked)
    }

    @Test
    fun filterAndSortFriendsFiltersBySubViewAndQueryCaseInsensitively() {
        val aliceId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val bobId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val caraId = UUID.fromString("33333333-3333-3333-3333-abcdefabcdef")
        val unknownId = UUID.fromString("44444444-4444-4444-4444-444444444444")

        val friends = listOf(
            Friend(id = bobId, name = "Bob Resident", online = false, rightsGiven = 0, rightsHas = 0),
            Friend(id = aliceId, name = "Alice Resident", online = true, rightsGiven = 0, rightsHas = 0),
            Friend(id = caraId, name = "cara builder", online = null, rightsGiven = 0, rightsHas = 0),
            Friend(id = unknownId, name = null, online = true, rightsGiven = 0, rightsHas = 0),
        )

        assertEquals(
            listOf(aliceId, unknownId),
            filterAndSortFriends(friends, "online", "", FriendSortOrder.STATUS).map { it.id },
        )
        assertEquals(
            listOf(bobId, caraId),
            filterAndSortFriends(friends, "offline", "", FriendSortOrder.STATUS).map { it.id },
        )
        assertEquals(
            listOf(aliceId, unknownId, bobId, caraId),
            filterAndSortFriends(friends, "all", "", FriendSortOrder.STATUS).map { it.id },
        )
        assertEquals(
            listOf(aliceId),
            filterAndSortFriends(friends, "all", "  ALICE  ", FriendSortOrder.STATUS).map { it.id },
        )
        assertEquals(
            listOf(caraId),
            filterAndSortFriends(friends, "all", "ABCDEF", FriendSortOrder.STATUS).map { it.id },
        )
        assertTrue(
            filterAndSortFriends(friends, "online", "bob", FriendSortOrder.STATUS).isEmpty(),
        )
    }

    @Test
    fun filterAndSortFriendsSortsByStatusNameAscNameDescAndPlacesBlankOrNullNamesLast() {
        val zedId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val alphaId = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val betaId = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val blankId = UUID.fromString("00000000-0000-0000-0000-000000000004")
        val nullId = UUID.fromString("00000000-0000-0000-0000-000000000005")

        val friends = listOf(
            Friend(id = nullId, name = null, online = true, rightsGiven = 0, rightsHas = 0),
            Friend(id = alphaId, name = "alpha", online = false, rightsGiven = 0, rightsHas = 0),
            Friend(id = zedId, name = "Zed", online = true, rightsGiven = 0, rightsHas = 0),
            Friend(id = blankId, name = "   ", online = false, rightsGiven = 0, rightsHas = 0),
            Friend(id = betaId, name = "Beta", online = true, rightsGiven = 0, rightsHas = 0),
        )

        assertEquals(
            listOf(betaId, zedId, nullId, alphaId, blankId),
            filterAndSortFriends(friends, "all", "", FriendSortOrder.STATUS).map { it.id },
        )
        assertEquals(
            listOf(alphaId, betaId, zedId, blankId, nullId),
            filterAndSortFriends(friends, "all", "", FriendSortOrder.NAME_ASC).map { it.id },
        )
        assertEquals(
            listOf(zedId, betaId, alphaId, blankId, nullId),
            filterAndSortFriends(friends, "all", "", FriendSortOrder.NAME_DESC).map { it.id },
        )
    }

    @Test
    fun peopleScreensAdoptDisclosureSheetAndSingleRadarSelectionBar() {
        val peopleSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt").readText()

        // Friends disclosure sheet (bottom sheet on compact, side pane on >= 600.dp)
        assertTrue("FriendsScreen must expose friend_row_ rows", peopleSrc.contains("friend_row_"))
        assertTrue("FriendsScreen must render friend_detail_sheet", peopleSrc.contains("friend_detail_sheet"))
        assertTrue("FriendsScreen must use ThemedBottomSheet for compact viewports", peopleSrc.contains("ThemedBottomSheet("))
        assertTrue("FriendsScreen must use 600.dp split breakpoint", peopleSrc.contains("600.dp"))
        assertTrue("FriendsScreen detail sheet must wrap in ThemedToolPanel", peopleSrc.contains("ThemedToolPanel("))
        assertTrue(
            "FriendsScreen detail sheet must include all 3 FriendRights toggles",
            peopleSrc.contains("friend_right_online_") &&
                peopleSrc.contains("friend_right_map_") &&
                peopleSrc.contains("friend_right_modify_"),
        )

        // Radar single compact selection bar (no per-row inline buttons)
        assertFalse("RadarScreen must not render per-row radar_row_tp_ buttons", peopleSrc.contains("radar_row_tp_"))
        assertFalse("RadarScreen must not render per-row radar_block_ buttons", peopleSrc.contains("radar_block_"))
        assertTrue("RadarScreen must render radar_selected_action_bar", peopleSrc.contains("radar_selected_action_bar"))
        for (tag in listOf(
            "radar_action_teleport",
            "radar_action_offer",
            "radar_action_request",
            "radar_action_follow",
            "radar_action_lookat",
            "radar_action_walk",
            "radar_action_im",
            "radar_action_friend",
            "radar_action_pay",
            "radar_action_profile",
            "radar_action_block",
        )) {
            assertTrue("RadarScreen selection bar must expose $tag", peopleSrc.contains(tag))
        }
    }

    @Test
    fun chatHubAdoptsActionSheetThreadSwitchersRichCardsAndGroupRoster() {
        val chatSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        val richSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatRichContent.kt").readText()

        // Permanent per-message buttons removed
        assertFalse("ChatScreen must not render permanent chat_sender_profile_ buttons", chatSrc.contains("chat_sender_profile_"))
        assertFalse("ChatScreen must not render permanent group_sender_profile_ buttons", chatSrc.contains("group_sender_profile_"))

        // Message action sheet & tap/long-press interaction
        assertTrue("ChatScreen must wire audioCombinedClickable on chat messages", chatSrc.contains("audioCombinedClickable("))
        assertTrue("ChatScreen must render ChatMessageActionSheet", chatSrc.contains("ChatMessageActionSheet("))
        assertTrue(
            "ChatMessageActionSheet must expose Open Profile, Copy, and Block actions",
            richSrc.contains("chat_message_action_profile") &&
                richSrc.contains("chat_message_action_copy") &&
                richSrc.contains("chat_message_action_block"),
        )

        // Horizontal thread switcher strips
        assertTrue("Messages must render im_thread_switcher_strip", chatSrc.contains("im_thread_switcher_strip"))
        assertTrue("GroupsChat must render group_thread_switcher_strip", chatSrc.contains("group_thread_switcher_strip"))

        // SLurl LandmarkCard and PendingOffer.Lure LureCard
        assertTrue("ChatScreen must extract SLurls with extractSlurlDestinations", chatSrc.contains("extractSlurlDestinations("))
        assertTrue("ChatScreen must render LandmarkCard", chatSrc.contains("LandmarkCard("))
        assertTrue(
            "LandmarkCard must expose Teleport, View on Map, and Save actions",
            richSrc.contains("landmark_card_teleport") &&
                richSrc.contains("landmark_card_view_map") &&
                richSrc.contains("landmark_card_save"),
        )
        assertTrue("ChatScreen must match and render LureCard", chatSrc.contains("matchLuresForPeer(") && chatSrc.contains("LureCard("))
        assertTrue(
            "ChatScreen must wire LureCard to acceptOffer and declineOffer",
            chatSrc.contains("host.session.acceptOffer(") && chatSrc.contains("host.session.declineOffer("),
        )

        // Group participant roster
        assertTrue("GroupsChat must expose group_roster_toggle", chatSrc.contains("group_roster_toggle"))
        assertTrue("GroupsChat must derive roster via buildGroupRosterParticipants", chatSrc.contains("buildGroupRosterParticipants("))
        assertTrue(
            "GroupRosterPanel must expose profile and block actions",
            richSrc.contains("group_roster_sheet") &&
                richSrc.contains("group_roster_profile_") &&
                richSrc.contains("group_roster_block_"),
        )
    }

    @Test
    fun canSendImForMessageAllowsOnlyIncomingResidentMessagesWhenWiredAndEditable() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()

        val incomingResident = ChatEntry(
            id = 1L,
            kind = ChatKind.LOCAL,
            fromId = peerId,
            fromName = "Alice Resident",
            text = "Hello nearby",
            outgoing = false,
            timestampMs = 1_000L,
        ).toTranscriptMessage()
        assertTrue(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = incomingResident,
                selfId = selfId,
            ),
        )
        assertFalse(
            canSendImForMessage(
                readOnly = true,
                hasSendImHandler = true,
                msg = incomingResident,
                selfId = selfId,
            ),
        )
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = false,
                msg = incomingResident,
                selfId = selfId,
            ),
        )

        val outgoingMessage = ChatEntry(
            id = 2L,
            kind = ChatKind.LOCAL,
            fromId = selfId,
            fromName = "Me",
            text = "Hi!",
            outgoing = true,
            timestampMs = 2_000L,
        ).toTranscriptMessage()
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = outgoingMessage,
                selfId = selfId,
            ),
        )

        val selfAuthoredIncoming = ChatEntry(
            id = 3L,
            kind = ChatKind.LOCAL,
            fromId = selfId,
            fromName = "Me",
            text = "Echo",
            outgoing = false,
            timestampMs = 3_000L,
        ).toTranscriptMessage()
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = selfAuthoredIncoming,
                selfId = selfId,
            ),
        )

        val objectMessage = ChatEntry(
            id = 4L,
            kind = ChatKind.OBJECT_IM,
            fromId = peerId,
            fromName = "Tip Jar",
            text = "Thank you!",
            outgoing = false,
            timestampMs = 4_000L,
        ).toTranscriptMessage()
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = objectMessage,
                selfId = selfId,
            ),
        )

        val systemMessage = ChatEntry(
            id = 5L,
            kind = ChatKind.SYSTEM,
            fromId = peerId,
            fromName = "Second Life",
            text = "Region restarting",
            outgoing = false,
            timestampMs = 5_000L,
        ).toTranscriptMessage()
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = systemMessage,
                selfId = selfId,
            ),
        )

        val nullUuidMessage = ChatEntry(
            id = 6L,
            kind = ChatKind.LOCAL,
            fromId = Messages.NULL_UUID,
            fromName = "Unknown",
            text = "Broadcast",
            outgoing = false,
            timestampMs = 6_000L,
        ).toTranscriptMessage()
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = nullUuidMessage,
                selfId = selfId,
            ),
        )

        val incomingGroup = GroupChatEntry(
            id = 7L,
            groupId = UUID.randomUUID(),
            fromId = peerId,
            fromName = "Alice Resident",
            text = "Group hello",
            outgoing = false,
            timestampMs = 7_000L,
        ).toTranscriptMessage()
        assertTrue(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = incomingGroup,
                selfId = selfId,
            ),
        )

        val systemGroupNotice = GroupChatEntry(
            id = 8L,
            groupId = UUID.randomUUID(),
            fromId = Messages.NULL_UUID,
            fromName = "System",
            text = "Notice",
            outgoing = false,
            timestampMs = 8_000L,
        ).toTranscriptMessage()
        assertFalse(
            canSendImForMessage(
                readOnly = false,
                hasSendImHandler = true,
                msg = systemGroupNotice,
                selfId = selfId,
            ),
        )
    }

    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not find $relativePath from ${File(".").absolutePath}")
    }
}
