package app.linkpoint.viewer.ui

import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GroupListSortFilterTest {

    private val alphaId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val betaId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val gammaId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val deltaId = UUID.fromString("00000000-0000-0000-0000-000000000004")

    private val alpha = GroupInfo(id = alphaId, name = "Alpha Builders", acceptNotices = true)
    private val beta = GroupInfo(id = betaId, name = "Beta Explorers", acceptNotices = true)
    private val gamma = GroupInfo(id = gammaId, name = "Gamma Guild", acceptNotices = true)
    private val delta = GroupInfo(id = deltaId, name = "Delta Builders", acceptNotices = true)

    @Test
    fun emptyAndWhitespaceQueriesReturnAllGroupsSortedAlphabetically() {
        val input = listOf(gamma, alpha, delta, beta)
        val emptyResult = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "",
            sortMode = GroupListSortMode.ALPHABETICAL,
        )
        val whitespaceResult = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "   \t  ",
            sortMode = GroupListSortMode.ALPHABETICAL,
        )
        assertEquals(listOf(alpha, beta, delta, gamma), emptyResult)
        assertEquals(listOf(alpha, beta, delta, gamma), whitespaceResult)
    }

    @Test
    fun caseInsensitiveSubstringMatchFiltersGroups() {
        val input = listOf(alpha, beta, gamma, delta)
        val result = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "  bUiLdErS ",
            sortMode = GroupListSortMode.ALPHABETICAL,
        )
        assertEquals(listOf(alpha, delta), result)

        val noMatch = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "nonexistent",
            sortMode = GroupListSortMode.ALPHABETICAL,
        )
        assertTrue(noMatch.isEmpty())
    }

    @Test
    fun activeGroupPinningPlacesActiveGroupFirstOnlyWhenMatchingQuery() {
        val input = listOf(alpha, beta, gamma, delta)
        val pinnedEmptyQuery = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "",
            sortMode = GroupListSortMode.ALPHABETICAL,
            activeGroupId = gammaId,
            pinActiveGroup = true,
        )
        assertEquals(listOf(gamma, alpha, beta, delta), pinnedEmptyQuery)

        val pinnedMatchingQuery = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "builders",
            sortMode = GroupListSortMode.ALPHABETICAL,
            activeGroupId = deltaId,
            pinActiveGroup = true,
        )
        assertEquals(listOf(delta, alpha), pinnedMatchingQuery)

        val pinnedNonMatchingQuery = GroupListSortFilter.filterAndSort(
            groups = input,
            query = "builders",
            sortMode = GroupListSortMode.ALPHABETICAL,
            activeGroupId = gammaId,
            pinActiveGroup = true,
        )
        assertEquals(listOf(alpha, delta), pinnedNonMatchingQuery)
    }

    @Test
    fun activityTimestampTakesMaxOfLatestChatEntryAndLatestNotice() {
        val chat = mapOf(
            alphaId to listOf(
                chatEntry(1L, alphaId, 1_000L),
                chatEntry(2L, alphaId, 5_000L),
            ),
            betaId to listOf(
                chatEntry(3L, betaId, 2_000L),
            ),
        )
        val notices = listOf(
            notice(alphaId, 3_000L),
            notice(betaId, 8_000L),
            notice(gammaId, 4_000L),
        )

        assertEquals(5_000L, GroupListSortFilter.latestActivityTimestampMs(alphaId, chat, notices))
        assertEquals(8_000L, GroupListSortFilter.latestActivityTimestampMs(betaId, chat, notices))
        assertEquals(4_000L, GroupListSortFilter.latestActivityTimestampMs(gammaId, chat, notices))
        assertEquals(0L, GroupListSortFilter.latestActivityTimestampMs(deltaId, chat, notices))
    }

    @Test
    fun recentActivitySortsByNewestTimestampAndElevatesUnreadAndActiveSessionsAboveSilentGroups() {
        val chat = mapOf(
            alphaId to listOf(chatEntry(1L, alphaId, 1_000L)),
            gammaId to listOf(chatEntry(2L, gammaId, 3_000L)),
        )
        val notices = listOf(
            notice(alphaId, 5_000L), // alpha latest = 5000 (notice > chat)
        )
        // delta has an active session (no messages yet), beta is silent.
        val result = GroupListSortFilter.filterAndSort(
            groups = listOf(beta, delta, gamma, alpha),
            sortMode = GroupListSortMode.RECENT_ACTIVITY,
            activeSessions = setOf(deltaId),
            groupChat = chat,
            groupNotices = notices,
        )
        assertEquals(listOf(alpha, gamma, delta, beta), result)
    }

    @Test
    fun recentActivityElevatesUnreadWithoutLocalTranscriptAboveActiveSessionAndSilentGroups() {
        val result = GroupListSortFilter.filterAndSort(
            groups = listOf(alpha, beta, gamma, delta),
            sortMode = GroupListSortMode.RECENT_ACTIVITY,
            activeSessions = setOf(betaId),
            unreadNoticeCounts = mapOf(gammaId to 2),
        )
        // gamma (unread=2, active=true) > beta (session active=true) > alpha, delta (silent, alphabetical)
        assertEquals(listOf(gamma, beta, alpha, delta), result)
    }

    @Test
    fun unreadFirstPrioritizesCombinedChatAndNoticeUnreadsOverNewerReadActivity() {
        val chat = mapOf(
            alphaId to listOf(chatEntry(1L, alphaId, 9_000L)),
            betaId to listOf(chatEntry(2L, betaId, 2_000L)),
            gammaId to listOf(chatEntry(3L, gammaId, 1_000L)),
        )
        val result = GroupListSortFilter.filterAndSort(
            groups = listOf(alpha, beta, gamma, delta),
            sortMode = GroupListSortMode.UNREAD_FIRST,
            activeSessions = setOf(deltaId),
            groupChat = chat,
            unreadChatCounts = mapOf(betaId to 1, gammaId to 2),
            unreadNoticeCounts = mapOf(betaId to 3), // beta total = 4, gamma total = 2
        )
        // beta (4 unread) > gamma (2 unread) > delta (active session) > alpha (read, newer timestamp)
        assertEquals(listOf(beta, gamma, delta, alpha), result)
    }

    @Test
    fun alphabeticalTieBreakingAppliesAcrossEqualActivityGroups() {
        val c1 = GroupInfo(id = UUID.fromString("00000000-0000-0000-0000-000000000010"), name = "zeta", acceptNotices = true)
        val c2 = GroupInfo(id = UUID.fromString("00000000-0000-0000-0000-000000000011"), name = "Alpha", acceptNotices = true)
        val c3 = GroupInfo(id = UUID.fromString("00000000-0000-0000-0000-000000000012"), name = "middle", acceptNotices = true)

        val recentResult = GroupListSortFilter.filterAndSort(
            groups = listOf(c1, c2, c3),
            sortMode = GroupListSortMode.RECENT_ACTIVITY,
        )
        assertEquals(listOf(c2, c3, c1), recentResult)

        val unreadResult = GroupListSortFilter.filterAndSort(
            groups = listOf(c1, c2, c3),
            sortMode = GroupListSortMode.UNREAD_FIRST,
        )
        assertEquals(listOf(c2, c3, c1), unreadResult)
    }

    private fun chatEntry(id: Long, groupId: UUID, timestampMs: Long): GroupChatEntry = GroupChatEntry(
        id = id,
        groupId = groupId,
        fromId = UUID.randomUUID(),
        fromName = "Resident",
        text = "Hello",
        outgoing = false,
        timestampMs = timestampMs,
    )

    private fun notice(groupId: UUID, timestampMs: Long): GroupNotice = GroupNotice(
        id = UUID.randomUUID(),
        groupId = groupId,
        groupName = "Group",
        senderName = "Officer",
        subject = "Update",
        body = "Body",
        timestampMs = timestampMs,
    )
}
