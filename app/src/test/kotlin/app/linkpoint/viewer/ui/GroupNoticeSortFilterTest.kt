package app.linkpoint.viewer.ui

import app.linkpoint.core.model.GroupNoticeSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

class GroupNoticeSortFilterTest {

    private val groupId = UUID.fromString("10000000-0000-0000-0000-000000000001")

    private val noticeOld = GroupNoticeSummary(
        groupId = groupId,
        noticeId = UUID.fromString("20000000-0000-0000-0000-000000000001"),
        timestamp = 1_700_000_100L,
        fromName = "Zara Resident",
        subject = "Beta Workshop",
        hasAttachment = true,
        assetType = 7, // Notecard
    )
    private val noticeMid = GroupNoticeSummary(
        groupId = groupId,
        noticeId = UUID.fromString("20000000-0000-0000-0000-000000000002"),
        timestamp = 1_700_000_500L,
        fromName = "Alice Builder",
        subject = "Gamma Party",
        hasAttachment = false,
        assetType = 0,
    )
    private val noticeNew = GroupNoticeSummary(
        groupId = groupId,
        noticeId = UUID.fromString("20000000-0000-0000-0000-000000000003"),
        timestamp = 1_700_000_900L,
        fromName = "Bob Officer",
        subject = "Alpha Maintenance",
        hasAttachment = true,
        assetType = 3, // Landmark
    )

    @Test
    fun emptyAndWhitespaceQueryReturnAllSortedByDateDescByDefault() {
        val input = listOf(noticeOld, noticeMid, noticeNew)
        val empty = GroupNoticeSortFilter.filterAndSort(input, query = "")
        val whitespace = GroupNoticeSortFilter.filterAndSort(input, query = "   \t ")
        assertEquals(listOf(noticeNew, noticeMid, noticeOld), empty)
        assertEquals(listOf(noticeNew, noticeMid, noticeOld), whitespace)
    }

    @Test
    fun queryMatchesSubjectAndSenderCaseInsensitively() {
        val input = listOf(noticeOld, noticeMid, noticeNew)
        val bySubject = GroupNoticeSortFilter.filterAndSort(input, query = "  wOrKsHoP ")
        assertEquals(listOf(noticeOld), bySubject)

        val bySender = GroupNoticeSortFilter.filterAndSort(input, query = "ALICE")
        assertEquals(listOf(noticeMid), bySender)

        val noMatch = GroupNoticeSortFilter.filterAndSort(input, query = "nonexistent")
        assertTrue(noMatch.isEmpty())
    }

    @Test
    fun attachmentsOnlyFiltersAndCombinesWithQuery() {
        val input = listOf(noticeOld, noticeMid, noticeNew)
        val attachments = GroupNoticeSortFilter.filterAndSort(
            notices = input,
            attachmentsOnly = true,
            sortMode = GroupNoticeSortMode.DATE_DESC,
        )
        assertEquals(listOf(noticeNew, noticeOld), attachments)

        val combined = GroupNoticeSortFilter.filterAndSort(
            notices = input,
            query = "alpha",
            attachmentsOnly = true,
        )
        assertEquals(listOf(noticeNew), combined)

        val excludedByAttachment = GroupNoticeSortFilter.filterAndSort(
            notices = input,
            query = "gamma",
            attachmentsOnly = true,
        )
        assertTrue(excludedByAttachment.isEmpty())
    }

    @Test
    fun allSortModesOrderPredictably() {
        val input = listOf(noticeMid, noticeOld, noticeNew)

        assertEquals(
            listOf(noticeNew, noticeMid, noticeOld),
            GroupNoticeSortFilter.filterAndSort(input, sortMode = GroupNoticeSortMode.DATE_DESC),
        )
        assertEquals(
            listOf(noticeOld, noticeMid, noticeNew),
            GroupNoticeSortFilter.filterAndSort(input, sortMode = GroupNoticeSortMode.DATE_ASC),
        )
        assertEquals(
            listOf(noticeNew, noticeOld, noticeMid),
            GroupNoticeSortFilter.filterAndSort(input, sortMode = GroupNoticeSortMode.SUBJECT_ASC),
        )
        assertEquals(
            listOf(noticeMid, noticeNew, noticeOld),
            GroupNoticeSortFilter.filterAndSort(input, sortMode = GroupNoticeSortMode.SENDER_ASC),
        )
    }

    @Test
    fun deterministicTieBreakingUsesTimestampThenSubjectThenSenderThenNoticeId() {
        val idA = UUID.fromString("30000000-0000-0000-0000-000000000001")
        val idB = UUID.fromString("30000000-0000-0000-0000-000000000002")
        val sameTsEarlierSubject = noticeOld.copy(noticeId = idB, timestamp = 1_700_000_500L, subject = "Alpha", fromName = "Bob")
        val sameTsLaterSubject = noticeOld.copy(noticeId = idA, timestamp = 1_700_000_500L, subject = "Beta", fromName = "Alice")

        assertEquals(
            listOf(sameTsEarlierSubject, sameTsLaterSubject),
            GroupNoticeSortFilter.filterAndSort(
                listOf(sameTsLaterSubject, sameTsEarlierSubject),
                sortMode = GroupNoticeSortMode.DATE_DESC,
            ),
        )

        val identicalA = sameTsEarlierSubject.copy(noticeId = idA)
        val identicalB = sameTsEarlierSubject.copy(noticeId = idB)
        assertEquals(
            listOf(identicalA, identicalB),
            GroupNoticeSortFilter.filterAndSort(
                listOf(identicalB, identicalA),
                sortMode = GroupNoticeSortMode.SUBJECT_ASC,
            ),
        )
    }

    @Test
    fun formatTimestampOmitsNonPositiveAndFormatsPositiveEpochSeconds() {
        assertNull(GroupNoticeSortFilter.formatTimestamp(0L, ZoneOffset.UTC, Locale.ROOT))
        assertNull(GroupNoticeSortFilter.formatTimestamp(-50L, ZoneOffset.UTC, Locale.ROOT))

        val formatted = GroupNoticeSortFilter.formatTimestamp(1_700_000_000L, ZoneOffset.UTC, Locale.ENGLISH)
        assertNotNull(formatted)
        assertTrue("Formatted timestamp must not be blank", formatted!!.isNotBlank())
    }
}
