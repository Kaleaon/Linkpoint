package app.linkpoint.core.voice

/**
 * Structured failure reason returned by voice signaling, channel-switch, microphone-rejoin,
 * and spatial-moderation operations so callers can surface specific recovery guidance instead
 * of discarding opaque `Boolean` flags.
 */
sealed interface VoiceFailure {
    val detail: String?

    /** A required region capability (e.g. `ChatSessionRequest`, `SpatialVoiceModerationRequest`) is absent. */
    data class MissingCapability(
        val capability: String,
        override val detail: String? = null,
    ) : VoiceFailure

    /** An HTTPS capability request or signaling exchange failed or was rejected by the simulator. */
    data class SignalingError(
        val httpCode: Int? = null,
        override val detail: String? = null,
    ) : VoiceFailure

    /** No active voice session, channel, or call state exists for the requested operation. */
    data class NoActiveSession(
        override val detail: String? = null,
    ) : VoiceFailure

    /** No platform WebRTC voice engine is installed on [VoiceController]. */
    data class MissingVoiceEngine(
        override val detail: String? = null,
    ) : VoiceFailure

    /** Microphone capture could not be acquired and the channel remained in listen-only mode. */
    data class ListenOnlyFallback(
        override val detail: String? = null,
    ) : VoiceFailure

    /** Core-layer diagnostic fallback message suitable for [VoiceController.reportFailure]. */
    fun toStatusMessage(): String = detail?.takeIf { it.isNotBlank() } ?: when (this) {
        is MissingCapability -> "$capability capability is not available in this region"
        is SignalingError -> httpCode?.let { "Voice signaling failed (HTTP $it)" } ?: "Voice signaling failed"
        is NoActiveSession -> "No active voice session"
        is MissingVoiceEngine -> "No voice engine installed"
        is ListenOnlyFallback -> "Microphone capture unavailable; staying in listen-only mode"
    }
}

/** Typed outcome of a user-initiated voice action. */
sealed interface VoiceActionResult {
    data object Success : VoiceActionResult

    data class Failure(val reason: VoiceFailure) : VoiceActionResult

    val isSuccess: Boolean get() = this is Success

    val failureOrNull: VoiceFailure? get() = (this as? Failure)?.reason
}

/** Converts a non-cancellation voice exception into a typed [VoiceFailure]. */
internal fun Throwable.toVoiceFailure(): VoiceFailure = when (this) {
    is VoiceException -> failure ?: VoiceFailure.SignalingError(
        httpCode = httpStatus,
        detail = message?.takeIf { it.isNotBlank() },
    )

    else -> VoiceFailure.SignalingError(
        detail = message?.takeIf { it.isNotBlank() },
    )
}
