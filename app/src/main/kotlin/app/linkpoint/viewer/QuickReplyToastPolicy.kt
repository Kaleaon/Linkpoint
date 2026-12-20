package app.linkpoint.viewer

/** Conversation flavour a foreground quick-reply toast can answer. */
enum class QuickReplyToastKind {
    PRIVATE_IM,
    GROUP_IM,
    CONFERENCE_IM,
}

/** What the host should do with an incoming IM/group message. */
enum class QuickReplyToastAction {
    /** Present a new floating quick-reply toast. */
    SHOW,

    /** Fold into the matching toast already on screen; do not present another. */
    COALESCE_INTO_VISIBLE,

    /** Present nothing; [QuickReplyToastDecision.suppression] says why. */
    SUPPRESS,
}

/** Why a quick-reply toast was not presented. */
enum class QuickReplyToastSuppression {
    BLANK_CONVERSATION_KEY,
    FROM_SELF,
    DO_NOT_DISTURB,
    APP_IN_BACKGROUND,
    NOTIFICATIONS_DISABLED,
    CONVERSATION_MUTED,
    CONVERSATION_OPEN,
    CONVERSATION_OPEN_IN_BUBBLE,
    STALE_MESSAGE,
}

/**
 * One incoming IM/group message considered for a foreground quick-reply toast.
 *
 * [conversationKey] uses the same identity the background notification path
 * already keys on (`im:<uuid>`, `group:<uuid>`, `conference:<uuid>`), so the
 * open-conversation and open-bubble sets the host maintains for background
 * suppression can be handed over unchanged.
 */
data class QuickReplyToastCandidate(
    val kind: QuickReplyToastKind,
    val conversationKey: String,
    val senderId: String? = null,
    val messageTimestampMs: Long,
    val fromSelf: Boolean = false,
)

/** Host state the decision is made against, sampled at message arrival. */
data class QuickReplyToastContext(
    val nowMs: Long,
    val appInForeground: Boolean,
    val doNotDisturb: Boolean,
    val notificationsEnabled: Boolean = true,
    val openConversationKey: String? = null,
    val openBubbleConversationKeys: Set<String> = emptySet(),
    val mutedConversationKeys: Set<String> = emptySet(),
    /** Coalesce keys of quick-reply toasts currently on screen. */
    val visibleCoalesceKeys: Set<String> = emptySet(),
    /** When a toast with each coalesce key was last presented. */
    val lastShownAtByCoalesceKey: Map<String, Long> = emptyMap(),
    val visibleToastCount: Int = 0,
)

/**
 * Outcome of [QuickReplyToastPolicy.decide]. [coalesceKey] and [expiresAtMs]
 * are only meaningful for [QuickReplyToastAction.SHOW] and
 * [QuickReplyToastAction.COALESCE_INTO_VISIBLE]; [evictOldestVisible] tells
 * the host the visible cap is full and the oldest toast must go first.
 */
data class QuickReplyToastDecision(
    val action: QuickReplyToastAction,
    val suppression: QuickReplyToastSuppression? = null,
    val coalesceKey: String = "",
    val expiresAtMs: Long = 0L,
    val evictOldestVisible: Boolean = false,
)

/**
 * Pure, JVM-testable suppression/coalescing policy for the foreground
 * IM/group quick-reply floating toast.
 *
 * Android today has no such toast: foreground IM/group arrivals are
 * sound/spoken only ([ForegroundAlertRouter]), and the background path
 * ([BackgroundNotificationManager]) suppresses under Do Not Disturb, while
 * the app is foregrounded, and for conversations open in a bubble. This
 * policy is the decision layer for the foreground counterpart, mirroring
 * those rules so the two paths never double-alert for one message:
 *
 * - Background arrivals belong to the notification path, never a toast.
 * - Do Not Disturb, disabled notifications, a muted conversation, the
 *   conversation already open on screen, or open in a bubble all suppress.
 * - A message too old to still be "incoming" (history replay after
 *   reconnect) never pops a toast.
 * - Repeat arrivals for one conversation inside the coalesce window fold
 *   into the visible toast for that conversation - identity is kind plus
 *   conversation, never display text, so identical wording from another
 *   conversation is a distinct toast. A repeat whose matching toast is no
 *   longer visible (dismissed, evicted, expired) is presented again rather
 *   than swallowed by the window.
 */
object QuickReplyToastPolicy {
    /** Visible quick-reply toasts cap, matching the alert-toast cap. */
    const val MAX_VISIBLE_TOASTS = 2

    /** Repeat arrivals for one conversation fold into its visible toast. */
    const val COALESCE_WINDOW_MS = 3_000L

    /**
     * How long a quick-reply toast stays up. Longer than the 6s alert
     * toast: the resident needs time to read and start a reply, and the
     * host pauses expiry while the reply field has focus.
     */
    const val TOAST_TTL_MS = 10_000L

    /** Arrivals older than this are replay/history, not live messages. */
    const val STALE_MESSAGE_MS = 30_000L

    /** Coalesce identity: kind plus conversation, never display text. */
    fun coalesceKey(candidate: QuickReplyToastCandidate): String = "${candidate.kind.name}\u0000${normalize(candidate.conversationKey)}"

    fun decide(
        candidate: QuickReplyToastCandidate,
        context: QuickReplyToastContext,
    ): QuickReplyToastDecision {
        val key = normalize(candidate.conversationKey)
        fun suppress(reason: QuickReplyToastSuppression) = QuickReplyToastDecision(
            action = QuickReplyToastAction.SUPPRESS,
            suppression = reason,
        )
        if (key.isEmpty()) return suppress(QuickReplyToastSuppression.BLANK_CONVERSATION_KEY)
        if (candidate.fromSelf) return suppress(QuickReplyToastSuppression.FROM_SELF)
        if (context.doNotDisturb) return suppress(QuickReplyToastSuppression.DO_NOT_DISTURB)
        if (!context.appInForeground) {
            return suppress(QuickReplyToastSuppression.APP_IN_BACKGROUND)
        }
        if (!context.notificationsEnabled) {
            return suppress(QuickReplyToastSuppression.NOTIFICATIONS_DISABLED)
        }
        if (key in context.mutedConversationKeys.mapTo(mutableSetOf(), ::normalize)) {
            return suppress(QuickReplyToastSuppression.CONVERSATION_MUTED)
        }
        if (key == context.openConversationKey?.let(::normalize)) {
            return suppress(QuickReplyToastSuppression.CONVERSATION_OPEN)
        }
        if (key in context.openBubbleConversationKeys.mapTo(mutableSetOf(), ::normalize)) {
            return suppress(QuickReplyToastSuppression.CONVERSATION_OPEN_IN_BUBBLE)
        }
        // A future timestamp is clock skew, not staleness; only age suppresses.
        if (context.nowMs - candidate.messageTimestampMs > STALE_MESSAGE_MS) {
            return suppress(QuickReplyToastSuppression.STALE_MESSAGE)
        }

        val coalesceKey = coalesceKey(candidate)
        val lastShown = context.lastShownAtByCoalesceKey[coalesceKey]
        if (lastShown != null &&
            context.nowMs - lastShown < COALESCE_WINDOW_MS &&
            coalesceKey in context.visibleCoalesceKeys
        ) {
            return QuickReplyToastDecision(
                action = QuickReplyToastAction.COALESCE_INTO_VISIBLE,
                coalesceKey = coalesceKey,
                expiresAtMs = context.nowMs + TOAST_TTL_MS,
            )
        }
        return QuickReplyToastDecision(
            action = QuickReplyToastAction.SHOW,
            coalesceKey = coalesceKey,
            expiresAtMs = context.nowMs + TOAST_TTL_MS,
            evictOldestVisible = context.visibleToastCount >= MAX_VISIBLE_TOASTS,
        )
    }

    private fun normalize(conversationKey: String): String = conversationKey.trim().lowercase()
}
