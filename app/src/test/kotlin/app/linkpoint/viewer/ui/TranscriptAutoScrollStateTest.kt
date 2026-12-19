package app.linkpoint.viewer.ui

import app.linkpoint.viewer.ui.components.TranscriptAutoScrollState
import app.linkpoint.viewer.ui.components.TranscriptScrollItem
import app.linkpoint.viewer.ui.components.computeIsAtBottom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAutoScrollStateTest {

    private fun incomingItems(range: IntRange): List<TranscriptScrollItem> = range.map { TranscriptScrollItem(id = it.toLong(), isOutgoing = false) }

    @Test
    fun initialLoadAndBottomPinnedArrivalsAutoScrollWithZeroUnread() {
        val state = TranscriptAutoScrollState()
        assertTrue(state.isAtBottom)
        assertFalse(state.showJumpPill)
        assertEquals(0, state.unreadBelowCount)

        // Initial load scrolls to bottom
        assertTrue(state.onItemsUpdated(incomingItems(1..5)))
        assertTrue(state.isAtBottom)
        assertEquals(0, state.unreadBelowCount)

        // Subsequent incoming arrival while pinned scrolls to bottom
        assertTrue(state.onItemsUpdated(incomingItems(1..6)))
        assertTrue(state.isAtBottom)
        assertEquals(0, state.unreadBelowCount)
    }

    @Test
    fun scrolledUpIncomingMessagesDoNotAutoScrollAndAccumulateUnreadCount() {
        val state = TranscriptAutoScrollState()
        assertTrue(state.onItemsUpdated(incomingItems(1..10)))

        // User scrolls up to read history
        state.onAtBottomChanged(false)
        assertFalse(state.isAtBottom)
        assertTrue(state.showJumpPill)
        assertEquals(0, state.unreadBelowCount)

        // Single incoming message arrives -> stays anchored, unread = 1
        assertFalse(state.onItemsUpdated(incomingItems(1..11)))
        assertFalse(state.isAtBottom)
        assertTrue(state.showJumpPill)
        assertEquals(1, state.unreadBelowCount)

        // Batch of 3 more incoming messages arrives -> stays anchored, unread = 4
        assertFalse(state.onItemsUpdated(incomingItems(1..14)))
        assertFalse(state.isAtBottom)
        assertEquals(4, state.unreadBelowCount)

        // Recomposition with unchanged items does not double-count
        assertFalse(state.onItemsUpdated(incomingItems(1..14)))
        assertEquals(4, state.unreadBelowCount)
    }

    @Test
    fun outgoingMessageWhileScrolledUpOverridesAutoScrollAndResetsUnread() {
        val state = TranscriptAutoScrollState()
        assertTrue(state.onItemsUpdated(incomingItems(1..10)))

        state.onAtBottomChanged(false)
        assertFalse(state.onItemsUpdated(incomingItems(1..12)))
        assertEquals(2, state.unreadBelowCount)

        // User sends an outgoing message while scrolled up
        val withOutgoing = incomingItems(1..12) + TranscriptScrollItem(id = 13L, isOutgoing = true)
        assertTrue(state.onItemsUpdated(withOutgoing))
        assertTrue(state.isAtBottom)
        assertFalse(state.showJumpPill)
        assertEquals(0, state.unreadBelowCount)
    }

    @Test
    fun queuedOutgoingMessageInsertedBeforeTrailingLureOverridesAutoScroll() {
        val state = TranscriptAutoScrollState()
        val initial = incomingItems(1..5) + TranscriptScrollItem(id = "lure_1", isOutgoing = false)
        assertTrue(state.onItemsUpdated(initial))

        state.onAtBottomChanged(false)
        assertFalse(state.isAtBottom)

        // Queued outgoing message inserted before trailing pending lure
        val withQueued = incomingItems(1..5) +
            TranscriptScrollItem(id = "queued_abc", isOutgoing = true) +
            TranscriptScrollItem(id = "lure_1", isOutgoing = false)
        assertTrue(state.onItemsUpdated(withQueued))
        assertTrue(state.isAtBottom)
        assertEquals(0, state.unreadBelowCount)
    }

    @Test
    fun cappedTwelveLineFeedTracksArrivalsByStableNewestId() {
        val state = TranscriptAutoScrollState()
        // Initial 12-line capped window [1..12]
        assertTrue(state.onItemsUpdated(incomingItems(1..12)))

        // User scrolls up inside WorldChatMiniFeed
        state.onAtBottomChanged(false)
        assertEquals(0, state.unreadBelowCount)

        // 1 new message arrives; cap keeps list size at 12 ([2..13])
        assertFalse(state.onItemsUpdated(incomingItems(2..13)))
        assertEquals(1, state.unreadBelowCount)

        // 3 more messages arrive; list size is still 12 ([5..16])
        assertFalse(state.onItemsUpdated(incomingItems(5..16)))
        assertEquals(4, state.unreadBelowCount)

        // Burst of 15 messages evicts previous newest ID completely ([20..31], size 12)
        assertFalse(state.onItemsUpdated(incomingItems(20..31)))
        assertEquals(16, state.unreadBelowCount)

        // Outgoing message at cap ([21..32] with 32 outgoing) overrides and resets badge
        val withOutgoing = incomingItems(21..31) + TranscriptScrollItem(id = 32L, isOutgoing = true)
        assertTrue(state.onItemsUpdated(withOutgoing))
        assertTrue(state.isAtBottom)
        assertEquals(0, state.unreadBelowCount)
    }

    @Test
    fun manualScrollToBottomAndJumpPillTapResetUnreadCount() {
        val state = TranscriptAutoScrollState()
        assertTrue(state.onItemsUpdated(incomingItems(1..8)))

        // Scroll up, accumulate 3 unread, then manually scroll back to bottom
        state.onAtBottomChanged(false)
        assertFalse(state.onItemsUpdated(incomingItems(1..11)))
        assertEquals(3, state.unreadBelowCount)

        state.onAtBottomChanged(true)
        assertTrue(state.isAtBottom)
        assertFalse(state.showJumpPill)
        assertEquals(0, state.unreadBelowCount)

        // Scroll up again, accumulate 2 unread, then tap jump pill
        state.onAtBottomChanged(false)
        assertFalse(state.onItemsUpdated(incomingItems(1..13)))
        assertEquals(2, state.unreadBelowCount)

        state.onJumpToBottom()
        assertTrue(state.isAtBottom)
        assertFalse(state.showJumpPill)
        assertEquals(0, state.unreadBelowCount)
    }

    @Test
    fun imeToggleScrollsOnlyWhenPinnedToBottom() {
        val state = TranscriptAutoScrollState()
        assertTrue(state.shouldScrollOnImeToggle())

        state.onAtBottomChanged(false)
        assertFalse(state.shouldScrollOnImeToggle())

        state.onAtBottomChanged(true)
        assertTrue(state.shouldScrollOnImeToggle())
    }

    @Test
    fun emptyListResetsTrackingState() {
        val state = TranscriptAutoScrollState()
        assertTrue(state.onItemsUpdated(incomingItems(1..5)))
        state.onAtBottomChanged(false)
        assertFalse(state.onItemsUpdated(incomingItems(1..7)))
        assertEquals(2, state.unreadBelowCount)

        assertFalse(state.onItemsUpdated(emptyList()))
        assertTrue(state.isAtBottom)
        assertEquals(0, state.unreadBelowCount)
    }

    @Test
    fun computeIsAtBottomRespectsCanScrollForwardAndViewportBounds() {
        // Empty list is at bottom
        assertTrue(
            computeIsAtBottom(
                totalItemsCount = 0,
                lastVisibleItemIndex = null,
                lastVisibleItemEndOffset = null,
                viewportEndOffset = 800,
                canScrollForward = false,
            ),
        )

        // Cannot scroll forward -> at bottom
        assertTrue(
            computeIsAtBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 19,
                lastVisibleItemEndOffset = 790,
                viewportEndOffset = 800,
                canScrollForward = false,
            ),
        )

        // Last item partially clipped beyond tolerance -> not at bottom
        assertFalse(
            computeIsAtBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 19,
                lastVisibleItemEndOffset = 840,
                viewportEndOffset = 800,
                canScrollForward = true,
            ),
        )

        // Earlier items visible -> not at bottom
        assertFalse(
            computeIsAtBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 12,
                lastVisibleItemEndOffset = 780,
                viewportEndOffset = 800,
                canScrollForward = true,
            ),
        )

        // Last item within 4px bottom tolerance -> at bottom
        assertTrue(
            computeIsAtBottom(
                totalItemsCount = 20,
                lastVisibleItemIndex = 19,
                lastVisibleItemEndOffset = 803,
                viewportEndOffset = 800,
                canScrollForward = true,
            ),
        )
    }
}
