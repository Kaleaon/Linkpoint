package app.linkpoint.viewer

import app.linkpoint.core.model.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class QuickReplyToastControllerTest {
    private fun candidate(
        kind: QuickReplyToastKind = QuickReplyToastKind.PRIVATE_IM,
        conversationKey: String = "im:11111111-1111-1111-1111-111111111111",
        timestampMs: Long = 100_000L,
    ) = QuickReplyToastCandidate(
        kind = kind,
        conversationKey = conversationKey,
        senderId = "sender-1",
        messageTimestampMs = timestampMs,
    )

    private fun context(nowMs: Long = 100_000L) = QuickReplyToastContext(
        nowMs = nowMs,
        appInForeground = true,
        doNotDisturb = false,
    )

    private fun offer(
        controller: QuickReplyToastController,
        conversationKey: String = "im:11111111-1111-1111-1111-111111111111",
        nowMs: Long = 100_000L,
        text: String = "hello",
        kind: QuickReplyToastKind = QuickReplyToastKind.PRIVATE_IM,
    ) = controller.offer(
        candidate(kind, conversationKey, nowMs),
        title = "Resident",
        text = text,
        context = context(nowMs),
    )

    @Test
    fun showPresentsToastAndSuppressionPresentsNothing() {
        val controller = QuickReplyToastController()
        val shown = offer(controller)
        assertEquals(QuickReplyToastAction.SHOW, shown.decision.action)
        assertEquals(1, controller.items.value.size)
        assertEquals("hello", controller.items.value.single().latestText)
        assertEquals(100_000L + QuickReplyToastPolicy.TOAST_TTL_MS, controller.nextExpiryMs())

        val suppressed = controller.offer(
            candidate(),
            title = "Resident",
            text = "again",
            context = context().copy(doNotDisturb = true),
        )
        assertEquals(QuickReplyToastAction.SUPPRESS, suppressed.decision.action)
        assertNull(suppressed.item)
        assertEquals(1, controller.items.value.size)
    }

    @Test
    fun repeatInsideWindowCoalescesIntoVisibleToast() {
        val controller = QuickReplyToastController()
        offer(controller, text = "first")
        val key = controller.items.value.single().coalesceKey
        controller.setDraft(key, "typing")
        val folded = offer(controller, nowMs = 101_000L, text = "second")
        assertEquals(QuickReplyToastAction.COALESCE_INTO_VISIBLE, folded.decision.action)
        val item = controller.items.value.single()
        assertEquals(2, item.messageCount)
        assertEquals("second", item.latestText)
        assertEquals("typing", item.draft)
        assertEquals(101_000L + QuickReplyToastPolicy.TOAST_TTL_MS, item.expiresAtMs)
    }

    @Test
    fun repeatAfterWindowStillFoldsInsteadOfDuplicatingCard() {
        val controller = QuickReplyToastController()
        offer(controller, text = "first")
        val again = offer(controller, nowMs = 105_000L, text = "later")
        assertEquals(QuickReplyToastAction.SHOW, again.decision.action)
        assertEquals(1, controller.items.value.size)
        assertEquals(2, controller.items.value.single().messageCount)
        assertEquals("later", controller.items.value.single().latestText)
    }

    @Test
    fun capEvictsOldestUnprotectedToast() {
        val controller = QuickReplyToastController()
        offer(controller, conversationKey = "im:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        offer(controller, conversationKey = "im:bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", nowMs = 100_500L)
        val third = offer(
            controller,
            conversationKey = "group:cccccccc-cccc-cccc-cccc-cccccccccccc",
            nowMs = 101_000L,
            kind = QuickReplyToastKind.GROUP_IM,
        )
        assertEquals(QuickReplyToastPolicy.MAX_VISIBLE_TOASTS, controller.items.value.size)
        assertEquals(
            "im:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
            third.evicted?.conversationKey,
        )
        assertFalse(third.droppedForProtectedCap)
    }

    @Test
    fun capNeverEvictsToastBeingAnswered() {
        val controller = QuickReplyToastController()
        offer(controller, conversationKey = "im:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        offer(controller, conversationKey = "im:bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", nowMs = 100_500L)
        val keys = controller.items.value.map { it.coalesceKey }
        controller.setDraft(keys[0], "half a reply")
        controller.setReplyFocused(keys[1], focused = true, nowMs = 100_600L)
        val third = offer(
            controller,
            conversationKey = "im:cccccccc-cccc-cccc-cccc-cccccccccccc",
            nowMs = 101_000L,
        )
        assertTrue(third.droppedForProtectedCap)
        assertNull(third.item)
        assertEquals(keys, controller.items.value.map { it.coalesceKey })
        assertEquals("half a reply", controller.items.value[0].draft)
    }

    @Test
    fun expirySkipsFocusedAndDraftToastsAndUnfocusGrantsGrace() {
        val controller = QuickReplyToastController()
        offer(controller)
        val key = controller.items.value.single().coalesceKey
        controller.setReplyFocused(key, focused = true, nowMs = 101_000L)
        assertTrue(controller.pruneExpired(200_000L).isEmpty())
        assertNull(controller.nextExpiryMs())

        controller.setReplyFocused(key, focused = false, nowMs = 200_000L)
        assertEquals(
            200_000L + QuickReplyToastController.UNFOCUS_GRACE_MS,
            controller.nextExpiryMs(),
        )
        assertTrue(controller.pruneExpired(202_999L).isEmpty())
        assertEquals(1, controller.pruneExpired(203_000L).size)
        assertTrue(controller.items.value.isEmpty())
    }

    @Test
    fun dismissedToastRepresentsOnRepeatInsideWindow() {
        val controller = QuickReplyToastController()
        offer(controller, text = "first")
        val key = controller.items.value.single().coalesceKey
        assertTrue(controller.dismiss(key))
        assertFalse(controller.dismiss(key))
        val again = offer(controller, nowMs = 101_000L, text = "second")
        assertEquals(QuickReplyToastAction.SHOW, again.decision.action)
        assertEquals(1, controller.items.value.single().messageCount)
    }

    @Test
    fun clearDropsEverything() {
        val controller = QuickReplyToastController()
        offer(controller)
        controller.clear()
        assertTrue(controller.items.value.isEmpty())
        assertNull(controller.nextExpiryMs())
    }

    @Test
    fun sharedDraftStoreHydratesDraftPausesExpiryAndSurvivesDismiss() {
        val peerId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val draftStore = ChatDraftStore()
        draftStore.setDraft(ChatDraftKey.Im(peerId), "already typing")
        val controller = QuickReplyToastController(draftStore = draftStore)

        val shown = controller.offer(
            candidate = candidate(conversationKey = "im:$peerId"),
            title = "Ada",
            text = "ping",
            context = context(nowMs = 100_000L),
            replyTargetId = peerId,
        )
        val item = shown.item!!
        assertEquals("already typing", item.draft)
        assertTrue(item.expiryPaused)
        assertNull(controller.nextExpiryMs())
        assertTrue(controller.pruneExpired(500_000L).isEmpty())

        // Editing updates ChatDraftStore and clears transient sendError
        controller.setSendError(item.coalesceKey, QuickReplySendFailure.Offline)
        assertEquals(QuickReplySendFailure.Offline, controller.items.value.single().sendError)
        controller.setDraft(item.coalesceKey, "updated draft")
        assertEquals("updated draft", draftStore.draftFor(ChatDraftKey.Im(peerId)))
        assertNull(controller.items.value.single().sendError)

        // Dismiss preserves draft in ChatDraftStore
        assertTrue(controller.dismiss(item.coalesceKey))
        assertEquals("updated draft", draftStore.draftFor(ChatDraftKey.Im(peerId)))

        // Re-showing hydrates the preserved draft; clearDraft clears ChatDraftStore
        val reshow = controller.offer(
            candidate = candidate(conversationKey = "im:$peerId", timestampMs = 105_000L),
            title = "Ada",
            text = "ping 2",
            context = context(nowMs = 105_000L),
            replyTargetId = peerId,
        )
        val reshowItem = reshow.item!!
        assertEquals("updated draft", reshowItem.draft)
        controller.clearDraft(reshowItem.coalesceKey)
        assertEquals("", draftStore.draftFor(ChatDraftKey.Im(peerId)))
        assertEquals("", controller.items.value.single().draft)
    }

    @Test
    fun evaluateQuickReplySendReturnsTypedOutcomesForAllFailureAndSuccessCases() {
        val peerId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val baseItem = QuickReplyToastItem(
            coalesceKey = "PRIVATE_IM\u0000im:$peerId",
            kind = QuickReplyToastKind.PRIVATE_IM,
            conversationKey = "im:$peerId",
            title = "Ada",
            latestText = "hi",
            firstShownAtMs = 100L,
            lastShownAtMs = 100L,
            expiresAtMs = 10_100L,
            replyTargetId = peerId,
            replyPeerName = "Ada Resident",
        )

        // Missing target
        assertEquals(
            QuickReplySendFailure.MissingTarget,
            evaluateQuickReplySend(
                item = baseItem.copy(replyTargetId = null),
                text = "hello",
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = false,
                canSendIm = { true },
                dispatch = { _, _, _, _ -> },
            ),
        )

        // Empty message
        assertEquals(
            QuickReplySendResult.EmptyMessage,
            evaluateQuickReplySend(
                item = baseItem,
                text = "   ",
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = false,
                canSendIm = { true },
                dispatch = { _, _, _, _ -> },
            ),
        )

        // Offline
        assertEquals(
            QuickReplySendFailure.Offline,
            evaluateQuickReplySend(
                item = baseItem,
                text = "hello",
                connectionState = ConnectionState.CONNECTING,
                rlvaEnabled = false,
                canSendIm = { true },
                dispatch = { _, _, _, _ -> },
            ),
        )

        // RLVa @sendim lock when enabled
        assertEquals(
            QuickReplySendFailure.RlvaRestricted,
            evaluateQuickReplySend(
                item = baseItem,
                text = "hello",
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = true,
                canSendIm = { false },
                dispatch = { _, _, _, _ -> },
            ),
        )

        // RLVa disabled ignores lock
        var dispatched: Triple<QuickReplyToastKind, UUID, String>? = null
        assertEquals(
            QuickReplySendResult.Sent,
            evaluateQuickReplySend(
                item = baseItem,
                text = "  hello  ",
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = false,
                canSendIm = { false },
                dispatch = { kind, target, clean, _ -> dispatched = Triple(kind, target, clean) },
            ),
        )
        assertEquals(Triple(QuickReplyToastKind.PRIVATE_IM, peerId, "hello"), dispatched)

        // Transport exception
        val transportResult = evaluateQuickReplySend(
            item = baseItem,
            text = "hello",
            connectionState = ConnectionState.CONNECTED,
            rlvaEnabled = false,
            canSendIm = { true },
            dispatch = { _, _, _, _ -> throw IllegalStateException("circuit closed") },
        )
        assertTrue(transportResult is QuickReplySendFailure.TransportError)
        assertEquals("circuit closed", (transportResult as QuickReplySendFailure.TransportError).detail)

        // Proactive availability helper matches offline / RLVa / missing target / available
        assertEquals(
            QuickReplySendFailure.Offline,
            resolveQuickReplyAvailabilityFailure(baseItem, ConnectionState.DISCONNECTED, false) { true },
        )
        assertEquals(
            QuickReplySendFailure.RlvaRestricted,
            resolveQuickReplyAvailabilityFailure(baseItem, ConnectionState.CONNECTED, true) { false },
        )
        assertEquals(
            QuickReplySendFailure.MissingTarget,
            resolveQuickReplyAvailabilityFailure(baseItem.copy(replyTargetId = null), ConnectionState.CONNECTED, false) { true },
        )
        assertNull(
            resolveQuickReplyAvailabilityFailure(baseItem, ConnectionState.CONNECTED, true) { true },
        )
    }
}
