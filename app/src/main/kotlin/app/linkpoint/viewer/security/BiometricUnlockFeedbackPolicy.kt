package app.linkpoint.viewer.security

/** Terminal outcome of a saved-password biometric unlock attempt. */
enum class BiometricUnlockOutcome {
    /** Prompt succeeded and a saved password was found. */
    UNLOCKED,

    /** Unlock was attempted but no saved password exists for the account. */
    NOT_FOUND,

    /** The user cancelled the prompt. */
    CANCELLED,

    /** Biometric/device-credential authentication is not available. */
    UNAVAILABLE,

    /** The prompt failed (lockout, vendor error, or similar). */
    FAILED,
}

/** Localized message shown for a [BiometricUnlockFeedback]. */
enum class BiometricUnlockMessage {
    NOT_FOUND,
    CANCELLED,
    UNAVAILABLE,
    FAILED,
}

/** TalkBack live-region priority paired with a [BiometricUnlockFeedback]. */
enum class BiometricUnlockAnnouncement {
    POLITE,
    ASSERTIVE,
}

/** Visual tone paired with a [BiometricUnlockFeedback]. */
enum class BiometricUnlockBannerRole {
    STATUS,
    ERROR,
}

/**
 * Structured inline + TalkBack feedback for a [BiometricUnlockOutcome]:
 * which localized message to show, how urgently to announce it, whether
 * retrying immediately makes sense, whether the saved-password unlock
 * affordance should be hidden because nothing is stored, and whether
 * focus should move to the manual password field.
 */
data class BiometricUnlockFeedback(
    val message: BiometricUnlockMessage,
    val announcement: BiometricUnlockAnnouncement,
    val bannerRole: BiometricUnlockBannerRole,
    val canRetry: Boolean,
    val shouldClearSavedPasswordAvailability: Boolean,
    val shouldFocusPasswordField: Boolean,
)

/** Events that invalidate previously shown [BiometricUnlockFeedback]. */
enum class BiometricUnlockResetEvent {
    MANUAL_PASSWORD_EDIT,
    ACCOUNT_OR_GRID_CHANGED,
    CLEARED_SAVED_PASSWORD,
    UNLOCK_STARTED,
    LOGIN_OR_RECONNECT_SUBMITTED,
}

/**
 * Generation + in-flight guard for one saved-password unlock attempt at a time.
 * [begin] returns null while a prompt is already in flight (double-tap cannot
 * launch a second prompt); [complete] accepts a callback only for the current
 * generation and only while the form still shows the attempt's account, so a
 * stale prompt can never write another account's password or feedback.
 */
class BiometricUnlockAttemptGuard {
    private var generation = 0
    private var inFlightKey: String? = null

    fun begin(accountKey: String): Int? {
        if (inFlightKey != null) return null
        inFlightKey = accountKey
        return ++generation
    }

    fun complete(attemptGeneration: Int, currentAccountKey: String): Boolean {
        if (attemptGeneration != generation) return false
        val accepted = inFlightKey == currentAccountKey
        inFlightKey = null
        return accepted
    }
}

/**
 * Pure policy for saved-password biometric unlock feedback on the login
 * screen. Selecting a saved profile only populates the form; unlock is
 * always an explicit user action, never a side effect of selection.
 */
object BiometricUnlockFeedbackPolicy {
    /** Profile selection must never trigger a biometric prompt. */
    const val autoUnlockOnProfileSelection: Boolean = false

    /**
     * Classifies a prompt result. A successful prompt whose saved
     * password has vanished is [BiometricUnlockOutcome.NOT_FOUND], not
     * an unlock, so the stale unlock affordance can be cleared.
     */
    fun outcomeFor(
        result: BiometricAuthResult,
        storedPasswordFound: Boolean,
    ): BiometricUnlockOutcome = when (result) {
        BiometricAuthResult.Succeeded ->
            if (storedPasswordFound) {
                BiometricUnlockOutcome.UNLOCKED
            } else {
                BiometricUnlockOutcome.NOT_FOUND
            }

        BiometricAuthResult.Cancelled -> BiometricUnlockOutcome.CANCELLED

        is BiometricAuthResult.NotAvailable -> BiometricUnlockOutcome.UNAVAILABLE

        is BiometricAuthResult.Failed -> BiometricUnlockOutcome.FAILED
    }

    /** Feedback for [outcome], or null when the unlock succeeded. */
    fun feedbackFor(outcome: BiometricUnlockOutcome): BiometricUnlockFeedback? = when (outcome) {
        BiometricUnlockOutcome.UNLOCKED -> null

        BiometricUnlockOutcome.NOT_FOUND -> BiometricUnlockFeedback(
            message = BiometricUnlockMessage.NOT_FOUND,
            announcement = BiometricUnlockAnnouncement.ASSERTIVE,
            bannerRole = BiometricUnlockBannerRole.ERROR,
            canRetry = false,
            shouldClearSavedPasswordAvailability = true,
            shouldFocusPasswordField = true,
        )

        BiometricUnlockOutcome.CANCELLED -> BiometricUnlockFeedback(
            message = BiometricUnlockMessage.CANCELLED,
            announcement = BiometricUnlockAnnouncement.POLITE,
            bannerRole = BiometricUnlockBannerRole.STATUS,
            canRetry = true,
            shouldClearSavedPasswordAvailability = false,
            shouldFocusPasswordField = true,
        )

        BiometricUnlockOutcome.UNAVAILABLE -> BiometricUnlockFeedback(
            message = BiometricUnlockMessage.UNAVAILABLE,
            announcement = BiometricUnlockAnnouncement.ASSERTIVE,
            bannerRole = BiometricUnlockBannerRole.ERROR,
            canRetry = false,
            shouldClearSavedPasswordAvailability = false,
            shouldFocusPasswordField = true,
        )

        BiometricUnlockOutcome.FAILED -> BiometricUnlockFeedback(
            message = BiometricUnlockMessage.FAILED,
            announcement = BiometricUnlockAnnouncement.ASSERTIVE,
            bannerRole = BiometricUnlockBannerRole.ERROR,
            canRetry = true,
            shouldClearSavedPasswordAvailability = false,
            shouldFocusPasswordField = true,
        )
    }

    /**
     * Restores feedback persisted across rotation/process recreation from
     * its [BiometricUnlockMessage] name. Unknown or absent names restore
     * to no feedback rather than guessing a message.
     */
    fun feedbackForMessageName(name: String?): BiometricUnlockFeedback? = BiometricUnlockMessage.entries.firstOrNull { it.name == name }?.let { message ->
        BiometricUnlockOutcome.entries.firstNotNullOfOrNull { outcome ->
            feedbackFor(outcome)?.takeIf { it.message == message }
        }
    }

    /**
     * Next announce-once token for a genuinely new feedback. Tokens are
     * monotonic and never 0 (0 means "no feedback yet"), so a repeat of
     * the identical failure still gets a fresh token and re-announces,
     * while a banner restored with its old token does not.
     */
    fun nextAnnouncementToken(current: Long): Long = if (current == Long.MAX_VALUE || current < 0L) 1L else current + 1L

    /**
     * True only for feedback created in this composition instance: a
     * token equal to the one restored at first composition was already
     * announced before rotation/recreation and must not re-announce.
     */
    fun shouldAnnounce(token: Long, restoredToken: Long): Boolean = token != 0L && token != restoredToken

    /** Clears stale feedback on any reset event; feedback never survives one. */
    fun reduce(
        current: BiometricUnlockFeedback?,
        event: BiometricUnlockResetEvent,
    ): BiometricUnlockFeedback? = when (event) {
        BiometricUnlockResetEvent.MANUAL_PASSWORD_EDIT,
        BiometricUnlockResetEvent.ACCOUNT_OR_GRID_CHANGED,
        BiometricUnlockResetEvent.CLEARED_SAVED_PASSWORD,
        BiometricUnlockResetEvent.UNLOCK_STARTED,
        BiometricUnlockResetEvent.LOGIN_OR_RECONNECT_SUBMITTED,
        -> null
    }
}
