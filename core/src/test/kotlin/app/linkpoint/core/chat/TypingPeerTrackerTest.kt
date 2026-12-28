package app.linkpoint.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TypingPeerTrackerTest {
    private val peer = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val other = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Test
    fun startExpiresAfterTimeoutWithoutStop() {
        val tracker = TypingPeerTracker(timeoutMs = 20_000L)
        val deadline = tracker.noteStart(peer, nowMs = 1_000L)
        assertEquals(21_000L, deadline)
        assertTrue(tracker.expireDue(nowMs = 20_999L).isEmpty())
        assertEquals(setOf(peer), tracker.expireDue(nowMs = 21_000L))
        assertTrue(tracker.expireDue(nowMs = 99_000L).isEmpty())
    }

    @Test
    fun repeatedStartRefreshesDeadline() {
        val tracker = TypingPeerTracker(timeoutMs = 20_000L)
        tracker.noteStart(peer, nowMs = 0L)
        tracker.noteStart(peer, nowMs = 15_000L)
        assertTrue(tracker.expireDue(nowMs = 20_000L).isEmpty())
        assertEquals(setOf(peer), tracker.expireDue(nowMs = 35_000L))
    }

    @Test
    fun stopForgetsPeerBeforeExpiry() {
        val tracker = TypingPeerTracker(timeoutMs = 20_000L)
        tracker.noteStart(peer, nowMs = 0L)
        tracker.noteStop(peer)
        assertTrue(tracker.expireDue(nowMs = 99_000L).isEmpty())
    }

    @Test
    fun peersExpireIndependentlyAndClearForgetsAll() {
        val tracker = TypingPeerTracker(timeoutMs = 20_000L)
        tracker.noteStart(peer, nowMs = 0L)
        tracker.noteStart(other, nowMs = 10_000L)
        assertEquals(setOf(peer), tracker.expireDue(nowMs = 20_000L))
        tracker.clear()
        assertTrue(tracker.expireDue(nowMs = 99_000L).isEmpty())
    }
}
