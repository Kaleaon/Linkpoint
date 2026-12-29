package app.linkpoint.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickReplyToastPolicyTest {
    private fun candidate(
        kind: QuickReplyToastKind = QuickReplyToastKind.PRIVATE_IM,
        conversationKey: String = "im:11111111-1111-1111-1111-111111111111",
        timestampMs: Long = 100_000L,
        fromSelf: Boolean = false,
    ) = QuickReplyToastCandidate(
        kind = kind,
        conversationKey = conversationKey,
        senderId = "sender-1",
        messageTimestampMs = timestampMs,
        fromSelf = fromSelf,
    )

    private fun context(
        nowMs: Long = 100_000L,
        appInForeground: Boolean = true,
        doNotDisturb: Boolean = false,
        notificationsEnabled: Boolean = true,
        openConversationKey: String? = null,
        openBubbleConversationKeys: Set<String> = emptySet(),
        mutedConversationKeys: Set<String> = emptySet(),
        visibleCoalesceKeys: Set<String> = emptySet(),
        lastShownAtByCoalesceKey: Map<String, Long> = emptyMap(),
        visibleToastCount: Int = 0,
    ) = QuickReplyToastContext(
        nowMs = nowMs,
        appInForeground = appInForeground,
        doNotDisturb = doNotDisturb,
        notificationsEnabled = notificationsEnabled,
        openConversationKey = openConversationKey,
        openBubbleConversationKeys = openBubbleConversationKeys,
        mutedConversationKeys = mutedConversationKeys,
        visibleCoalesceKeys = visibleCoalesceKeys,
        lastShownAtByCoalesceKey = lastShownAtByCoalesceKey,
        visibleToastCount = visibleToastCount,
    )

    @Test
    fun foregroundPrivateImShowsWithExpiry() {
        val decision = QuickReplyToastPolicy.decide(candidate(), context())
        assertEquals(QuickReplyToastAction.SHOW, decision.action)
        assertEquals(null, decision.suppression)
        assertEquals(100_000L + QuickReplyToastPolicy.TOAST_TTL_MS, decision.expiresAtMs)
        assertFalse(decision.evictOldestVisible)
        assertTrue(decision.coalesceKey.contains("im:11111111"))
    }

    @Test
    fun suppressionsCoverDndBackgroundDisabledMutedAndSelf() {
        fun reason(
            c: QuickReplyToastCandidate = candidate(),
            ctx: QuickReplyToastContext,
        ) = QuickReplyToastPolicy.decide(c, ctx).suppression

        assertEquals(
            QuickReplyToastSuppression.DO_NOT_DISTURB,
            reason(ctx = context(doNotDisturb = true)),
        )
        assertEquals(
            QuickReplyToastSuppression.APP_IN_BACKGROUND,
            reason(ctx = context(appInForeground = false)),
        )
        assertEquals(
            QuickReplyToastSuppression.NOTIFICATIONS_DISABLED,
            reason(ctx = context(notificationsEnabled = false)),
        )
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_MUTED,
            reason(ctx = context(mutedConversationKeys = setOf(candidate().conversationKey))),
        )
        assertEquals(
            QuickReplyToastSuppression.FROM_SELF,
            reason(c = candidate(fromSelf = true), ctx = context()),
        )
        assertEquals(
            QuickReplyToastSuppression.BLANK_CONVERSATION_KEY,
            reason(c = candidate(conversationKey = "  "), ctx = context()),
        )
    }

    @Test
    fun openConversationAndOpenBubbleSuppressCaseInsensitively() {
        val group = candidate(
            kind = QuickReplyToastKind.GROUP_IM,
            conversationKey = "group:AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA",
        )
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_OPEN,
            QuickReplyToastPolicy.decide(
                group,
                context(openConversationKey = " group:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa "),
            ).suppression,
        )
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_OPEN_IN_BUBBLE,
            QuickReplyToastPolicy.decide(
                group,
                context(
                    openBubbleConversationKeys = setOf("group:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                ),
            ).suppression,
        )
        // A different conversation being open does not suppress this one.
        assertEquals(
            QuickReplyToastAction.SHOW,
            QuickReplyToastPolicy.decide(
                group,
                context(openConversationKey = "im:someone-else"),
            ).action,
        )
    }

    @Test
    fun staleReplaySuppressesButClockSkewDoesNot() {
        assertEquals(
            QuickReplyToastSuppression.STALE_MESSAGE,
            QuickReplyToastPolicy.decide(
                candidate(timestampMs = 100_000L - QuickReplyToastPolicy.STALE_MESSAGE_MS - 1),
                context(),
            ).suppression,
        )
        assertEquals(
            QuickReplyToastAction.SHOW,
            QuickReplyToastPolicy.decide(
                candidate(timestampMs = 100_000L - QuickReplyToastPolicy.STALE_MESSAGE_MS),
                context(),
            ).action,
        )
        assertEquals(
            QuickReplyToastAction.SHOW,
            QuickReplyToastPolicy.decide(candidate(timestampMs = 105_000L), context()).action,
        )
    }

    @Test
    fun repeatForSameConversationCoalescesOnlyWhileVisible() {
        val key = QuickReplyToastPolicy.coalesceKey(candidate())
        val coalesced = QuickReplyToastPolicy.decide(
            candidate(timestampMs = 101_000L),
            context(
                nowMs = 101_000L,
                visibleCoalesceKeys = setOf(key),
                lastShownAtByCoalesceKey = mapOf(key to 100_000L),
                visibleToastCount = 1,
            ),
        )
        assertEquals(QuickReplyToastAction.COALESCE_INTO_VISIBLE, coalesced.action)
        assertEquals(101_000L + QuickReplyToastPolicy.TOAST_TTL_MS, coalesced.expiresAtMs)

        // Same window but the matching toast is gone: present, never swallow.
        val reshown = QuickReplyToastPolicy.decide(
            candidate(timestampMs = 101_000L),
            context(
                nowMs = 101_000L,
                lastShownAtByCoalesceKey = mapOf(key to 100_000L),
            ),
        )
        assertEquals(QuickReplyToastAction.SHOW, reshown.action)

        // Visible but outside the window: a fresh toast.
        val fresh = QuickReplyToastPolicy.decide(
            candidate(timestampMs = 103_000L),
            context(
                nowMs = 103_000L,
                visibleCoalesceKeys = setOf(key),
                lastShownAtByCoalesceKey = mapOf(key to 100_000L),
                visibleToastCount = 1,
            ),
        )
        assertEquals(QuickReplyToastAction.SHOW, fresh.action)
    }

    @Test
    fun coalesceIdentityIsKindPlusConversation() {
        val im = QuickReplyToastPolicy.coalesceKey(candidate())
        val sameConversationOtherKind = QuickReplyToastPolicy.coalesceKey(
            candidate(kind = QuickReplyToastKind.CONFERENCE_IM),
        )
        val otherConversation = QuickReplyToastPolicy.coalesceKey(
            candidate(conversationKey = "im:22222222-2222-2222-2222-222222222222"),
        )
        assertTrue(im != sameConversationOtherKind)
        assertTrue(im != otherConversation)
        assertEquals(
            im,
            QuickReplyToastPolicy.coalesceKey(
                candidate(conversationKey = " IM:11111111-1111-1111-1111-111111111111 "),
            ),
        )
    }

    @Test
    fun fullVisibleCapRequestsEviction() {
        val decision = QuickReplyToastPolicy.decide(
            candidate(),
            context(visibleToastCount = QuickReplyToastPolicy.MAX_VISIBLE_TOASTS),
        )
        assertEquals(QuickReplyToastAction.SHOW, decision.action)
        assertTrue(decision.evictOldestVisible)
    }
}
