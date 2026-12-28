package app.linkpoint.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ChatComposerAssistTest {

    @Test
    fun historyBufferRecordsBoundedLinesAndSkipsConsecutiveDuplicates() {
        val buffer = ChatInputHistoryBuffer(maxEntries = 3)
        buffer.record("   ")
        assertEquals(0, buffer.size)

        buffer.record("first")
        buffer.record("first")
        buffer.record("second")
        buffer.record("third")
        buffer.record("fourth")

        assertEquals(listOf("second", "third", "fourth"), buffer.entries())
        // Non-consecutive duplicate is allowed again.
        buffer.record("second")
        assertEquals(listOf("third", "fourth", "second"), buffer.entries())
    }

    @Test
    fun historyBufferCyclesPreviousAndNextAndRestoresActiveDraft() {
        val buffer = ChatInputHistoryBuffer()
        buffer.record("/1 dance_sync start")
        buffer.record("Meet by the fountain")

        assertTrue(buffer.canRecallPrevious)
        assertFalse(buffer.canRecallNext)

        assertEquals("Meet by the fountain", buffer.recallPrevious("Hey @ari"))
        assertTrue(buffer.isRecalling)
        assertTrue(buffer.canRecallPrevious)
        assertTrue(buffer.canRecallNext)

        assertEquals("/1 dance_sync start", buffer.recallPrevious("ignored while recalling"))
        assertFalse(buffer.canRecallPrevious)
        assertTrue(buffer.canRecallNext)
        assertNull(buffer.recallPrevious("still at oldest"))

        assertEquals("Meet by the fountain", buffer.recallNext())
        assertEquals("Hey @ari", buffer.recallNext())
        assertFalse(buffer.isRecalling)
        assertFalse(buffer.canRecallNext)
        assertNull(buffer.recallNext())
    }

    @Test
    fun historyBufferCancelRecallResetsNavigationOnManualEdit() {
        val buffer = ChatInputHistoryBuffer()
        buffer.record("one")
        buffer.record("two")

        assertEquals("two", buffer.recallPrevious("draft"))
        buffer.cancelRecall()

        assertFalse(buffer.isRecalling)
        assertFalse(buffer.canRecallNext)
        assertEquals("two", buffer.recallPrevious("edited draft"))
        assertEquals("edited draft", buffer.recallNext())
    }

    @Test
    fun appendLinePureHelperEnforcesCapAndDeduplicatesConsecutive() {
        val step1 = ChatInputHistoryBuffer.appendLine(emptyList(), "hello", maxEntries = 2)
        val step2 = ChatInputHistoryBuffer.appendLine(step1, "hello", maxEntries = 2)
        val step3 = ChatInputHistoryBuffer.appendLine(step2, "world", maxEntries = 2)
        val step4 = ChatInputHistoryBuffer.appendLine(step3, "again", maxEntries = 2)
        val step5 = ChatInputHistoryBuffer.appendLine(step4, "   ", maxEntries = 2)

        assertEquals(listOf("world", "again"), step5)
    }

    @Test
    fun extractMentionQueryHandlesStartWhitespaceMultilineEmailsAndSelection() {
        assertEquals(
            MentionQuery(startIndex = 0, endIndex = 4, query = "ari"),
            ChatMentionMatcher.extractMentionQuery("@ari", cursorPosition = 4),
        )
        assertEquals(
            MentionQuery(startIndex = 4, endIndex = 8, query = "ari"),
            ChatMentionMatcher.extractMentionQuery("Hey @ari", cursorPosition = 8),
        )
        assertEquals(
            MentionQuery(startIndex = 4, endIndex = 5, query = ""),
            ChatMentionMatcher.extractMentionQuery("Hey @", cursorPosition = 5),
        )
        assertEquals(
            MentionQuery(startIndex = 4, endIndex = 12, query = "Aria Va"),
            ChatMentionMatcher.extractMentionQuery("Hey @Aria Va", cursorPosition = 12),
        )
        assertEquals(
            MentionQuery(startIndex = 7, endIndex = 11, query = "ari"),
            ChatMentionMatcher.extractMentionQuery("Line 1\n@ari", cursorPosition = 11),
        )
        // Embedded '@' (e.g. email address) is ignored.
        assertNull(ChatMentionMatcher.extractMentionQuery("user@example.com", cursorPosition = 16))
        // Non-collapsed selection suppresses mention queries.
        assertNull(ChatMentionMatcher.extractMentionQuery("Hey @ari", cursorPosition = 8, selectionStart = 4))
    }

    @Test
    fun matchCandidatesMatchesPrefixAndWordBoundarySortedByDistance() {
        val aria = MentionCandidate(UUID.randomUUID(), "Aria Vance", distanceMeters = 6.0)
        val arik = MentionCandidate(UUID.randomUUID(), "Arik Solis", distanceMeters = 14.0)
        val aris = MentionCandidate(UUID.randomUUID(), "Aris Thorne", distanceMeters = 28.0)
        val distantVance = MentionCandidate(UUID.randomUUID(), "Kira Vance", distanceMeters = 42.0)
        val unknown = MentionCandidate(UUID.randomUUID(), "—", distanceMeters = 2.0)
        val blank = MentionCandidate(UUID.randomUUID(), "   ", distanceMeters = 1.0)
        // Duplicate of aria with missing distance should deduplicate in favor of the closer distance.
        val ariaDup = MentionCandidate(aria.id, "Aria Vance", distanceMeters = null)

        val candidates = listOf(aris, distantVance, arik, unknown, blank, ariaDup, aria)

        val ariMatches = ChatMentionMatcher.matchCandidates("ari", candidates)
        assertEquals(listOf(aria, arik, aris), ariMatches)

        val vanceMatches = ChatMentionMatcher.matchCandidates("van", candidates)
        assertEquals(listOf(aria, distantVance), vanceMatches)

        val emptyMatches = ChatMentionMatcher.matchCandidates("", candidates)
        assertEquals(listOf(aria, arik, aris, distantVance), emptyMatches)

        // Multi-word partial query with trailing space still matches, while completed full name + space does not.
        assertEquals(listOf(aria), ChatMentionMatcher.matchCandidates("Aria ", candidates))
        assertTrue(ChatMentionMatcher.matchCandidates("Aria Vance ", candidates).isEmpty())
    }

    @Test
    fun applyMentionReplacesSpanAndAvoidsDoubleSpace() {
        val aria = MentionCandidate(UUID.randomUUID(), "Aria Vance", distanceMeters = 6.0)
        val queryAtEnd = MentionQuery(startIndex = 4, endIndex = 8, query = "ari")
        val endResult = ChatMentionMatcher.applyMention("Hey @ari", queryAtEnd, aria)
        assertEquals("Hey @Aria Vance ", endResult.text)
        assertEquals(endResult.text.length, endResult.cursorPosition)

        val queryMidSentence = MentionQuery(startIndex = 4, endIndex = 8, query = "ari")
        val midResult = ChatMentionMatcher.applyMention("Hey @ari meet by the dock", queryMidSentence, aria)
        assertEquals("Hey @Aria Vance meet by the dock", midResult.text)
        assertEquals("Hey @Aria Vance ".length, midResult.cursorPosition)
    }

    @Test
    fun shouldHandleHistoryKeyAllowsSingleLineAndCtrlMultilineOnly() {
        assertTrue(ChatMentionMatcher.shouldHandleHistoryKey("hello", isCtrlPressed = false))
        assertTrue(ChatMentionMatcher.shouldHandleHistoryKey("hello", isCtrlPressed = true))
        assertFalse(ChatMentionMatcher.shouldHandleHistoryKey("line 1\nline 2", isCtrlPressed = false))
        assertTrue(ChatMentionMatcher.shouldHandleHistoryKey("line 1\nline 2", isCtrlPressed = true))
    }
}
