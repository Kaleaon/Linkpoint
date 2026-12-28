package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.viewer.ui.components.SearchableTranscriptItem
import app.linkpoint.viewer.ui.components.TranscriptSearchField
import app.linkpoint.viewer.ui.components.TranscriptSearchState
import app.linkpoint.viewer.ui.components.computeTranscriptSearchMatches
import app.linkpoint.viewer.ui.components.findCaseInsensitiveRanges
import app.linkpoint.viewer.ui.components.formatSearchMatchCounter
import app.linkpoint.viewer.ui.components.matchesConferenceInboxQuery
import app.linkpoint.viewer.ui.components.matchesConferenceInviteInboxQuery
import app.linkpoint.viewer.ui.components.matchesImInboxQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TranscriptSearchTest {

    @Test
    fun findCaseInsensitiveRangesFindsLiteralNonOverlappingMatches() {
        assertEquals(emptyList<IntRange>(), findCaseInsensitiveRanges("Hello world", ""))
        assertEquals(emptyList<IntRange>(), findCaseInsensitiveRanges("Hello world", "   "))
        assertEquals(
            listOf(0..6, 12..18),
            findCaseInsensitiveRanges("Cordova and CORDOVA!", "cordova"),
        )
        // Regex metacharacters must be treated literally (regex out of scope).
        assertEquals(
            listOf(6..10),
            findCaseInsensitiveRanges("check [a-z] now", "[a-z]"),
        )
    }

    @Test
    fun computeMatchesCoversSenderHeadersBodiesAndTranslatedDisplayText() {
        val items = listOf(
            SearchableTranscriptItem(
                messageIndex = 0,
                messageId = 10L,
                senderHeader = "Elena Vance",
                displayBody = "Anyone around Cordova right now?",
            ),
            SearchableTranscriptItem(
                messageIndex = 1,
                messageId = 11L,
                senderHeader = "Marcus Cordova",
                displayBody = "Meet at secondlife://Sandbox Cordova/128/128/25",
            ),
            SearchableTranscriptItem(
                messageIndex = 2,
                messageId = 12L,
                senderHeader = "Elena Vance",
                displayBody = "Translated: heading to cordova pad",
            ),
        )

        val matches = computeTranscriptSearchMatches(items, "cordova")
        assertEquals(4, matches.size)
        assertEquals(0, matches[0].messageIndex)
        assertEquals(TranscriptSearchField.BODY, matches[0].field)
        assertEquals(1, matches[1].messageIndex)
        assertEquals(TranscriptSearchField.SENDER, matches[1].field)
        assertEquals(1, matches[2].messageIndex)
        assertEquals(TranscriptSearchField.BODY, matches[2].field)
        assertEquals(2, matches[3].messageIndex)
        assertEquals(TranscriptSearchField.BODY, matches[3].field)
    }

    @Test
    fun searchStateDefaultsToNewestMatchAndCyclesPreviousAndNext() {
        val items = listOf(
            SearchableTranscriptItem(0, 1L, "Alice", "Cordova one"),
            SearchableTranscriptItem(1, 2L, "Bob", "No hit here"),
            SearchableTranscriptItem(2, 3L, "Cara", "Cordova two"),
            SearchableTranscriptItem(3, 4L, "Dan", "Cordova three"),
        )
        val state = TranscriptSearchState()
        state.open()
        state.updateQuery("Cordova")
        val matches = computeTranscriptSearchMatches(items, state.query)
        state.syncMatches(matches)

        assertEquals(2, state.activeMatchIndex)
        assertEquals("3 / 3", formatSearchMatchCounter(state.activeMatchIndex, matches.size))

        state.previousMatch(matches.size)
        assertEquals(1, state.activeMatchIndex)
        assertEquals("2 / 3", formatSearchMatchCounter(state.activeMatchIndex, matches.size))

        state.previousMatch(matches.size)
        assertEquals(0, state.activeMatchIndex)
        assertEquals("1 / 3", formatSearchMatchCounter(state.activeMatchIndex, matches.size))

        // Wrap around from first to last.
        state.previousMatch(matches.size)
        assertEquals(2, state.activeMatchIndex)

        // Wrap around from last to first on Next.
        state.nextMatch(matches.size)
        assertEquals(0, state.activeMatchIndex)

        state.close()
        assertFalse(state.isOpen)
        assertEquals("", state.query)
        assertEquals(-1, state.activeMatchIndex)
        assertEquals("0 / 0", formatSearchMatchCounter(state.activeMatchIndex, 0))
    }

    @Test
    fun imInboxFilterMatchesResidentNameConferenceTitleParticipantAndPreview() {
        assertTrue(matchesImInboxQuery("alice", "Alice Resident", "Alice", "hello"))
        assertTrue(matchesImInboxQuery("slurl", "Bob", "Bob", "secondlife://Sandbox/128/128/25 slurl"))
        assertFalse(matchesImInboxQuery("cordova", "Bob", "Bob", "see you tomorrow"))

        val p1 = UUID.randomUUID()
        val p2 = UUID.randomUUID()
        val conf = ConferenceSession(
            sessionId = UUID.randomUUID(),
            title = "Builders Planning",
            participantIds = setOf(p1, p2),
            startedAtMs = 1000L,
        )
        val knownNames = mapOf(p1 to "Elena Vance", p2 to "Marcus Thorne")

        assertTrue(matchesConferenceInboxQuery("builders", conf, knownNames, null))
        assertTrue(matchesConferenceInboxQuery("marcus", conf, knownNames, null))
        assertTrue(matchesConferenceInboxQuery("skybox", conf, knownNames, "Elena: skybox ready"))
        assertFalse(matchesConferenceInboxQuery("unrelated", conf, knownNames, "Elena: skybox ready"))

        val invite = PendingOffer.ConferenceInvitation(
            id = UUID.randomUUID(),
            fromName = "Elena Vance",
            text = "Join our Cordova review",
            sessionId = UUID.randomUUID(),
            sessionName = "Cordova Review",
        )
        assertTrue(matchesConferenceInviteInboxQuery("elena", invite))
        assertTrue(matchesConferenceInviteInboxQuery("cordova", invite))
        assertFalse(matchesConferenceInviteInboxQuery("other", invite))
    }
}
