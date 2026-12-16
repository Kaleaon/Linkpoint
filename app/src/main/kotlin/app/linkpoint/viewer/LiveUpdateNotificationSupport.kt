package app.linkpoint.viewer

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.model.TeleportSessionState

/**
 * Discrete cross-region teleport stages surfaced in Android 16+ Live Updates
 * [NotificationCompat.ProgressStyle] notifications.
 */
internal enum class TeleportLiveUpdateStage(
    val segmentIndex: Int,
    val defaultProgress: Int,
) {
    REQUESTING(segmentIndex = 0, defaultProgress = 17),
    HANDSHAKING(segmentIndex = 1, defaultProgress = 50),
    LOADING_REGION(segmentIndex = 2, defaultProgress = 85),
    ;

    fun label(context: Context): String {
        val localized = LocalizedContextProvider.wrap(context)
        return when (this) {
            REQUESTING -> localized.getString(R.string.service_teleport_stage_requesting)
            HANDSHAKING -> localized.getString(R.string.service_teleport_stage_handshaking)
            LOADING_REGION -> localized.getString(R.string.service_teleport_stage_loading_region)
        }
    }

    companion object {
        fun fromTeleportPhase(phase: TeleportPhase): TeleportLiveUpdateStage? = when (phase) {
            TeleportPhase.INITIATING -> REQUESTING
            TeleportPhase.CONTACTING, TeleportPhase.PREPARING -> HANDSHAKING
            TeleportPhase.ARRIVING -> LOADING_REGION
            TeleportPhase.COMPLETED, TeleportPhase.FAILED, TeleportPhase.CANCELLED -> null
        }
    }
}

/**
 * Immutable snapshot of an active cross-region teleport rendered as an Android 16+ Live Update.
 * Same-region jumps ([TeleportPresentationMode.SILENT_LOCAL]) and terminal phases map to `null`
 * so the Live Update chip collapses cleanly on arrival, cancellation, or failure.
 */
internal data class TeleportLiveUpdateState(
    val destination: String,
    val stage: TeleportLiveUpdateStage,
    val progressPercent: Int,
) {
    fun formatContentText(context: Context): String {
        val stageLabel = stage.label(context)
        val cleanDestination = destination.trim()
        return if (cleanDestination.isNotEmpty()) {
            "$stageLabel · $cleanDestination"
        } else {
            stageLabel
        }
    }

    companion object {
        fun fromSessionState(state: TeleportSessionState?): TeleportLiveUpdateState? {
            if (state == null || !state.active) return null
            if (state.presentationMode == TeleportPresentationMode.SILENT_LOCAL) return null
            val stage = TeleportLiveUpdateStage.fromTeleportPhase(state.phase) ?: return null
            val destination = state.regionName?.trim()?.takeIf { it.isNotBlank() }
                ?: state.destination.trim()
            val progress = if (state.stepPercent in 1..99) {
                state.stepPercent
            } else {
                stage.defaultProgress
            }
            return TeleportLiveUpdateState(
                destination = destination,
                stage = stage,
                progressPercent = progress,
            )
        }
    }
}

/**
 * Pure decision model for Android 16+ Live Updates promotion on [ViewerService] notifications.
 */
internal data class LiveUpdateNotificationSpec(
    val requestPromotedOngoing: Boolean,
    val shortCriticalText: String?,
    val teleportProgress: TeleportLiveUpdateState?,
) {
    companion object {
        val NONE = LiveUpdateNotificationSpec(
            requestPromotedOngoing = false,
            shortCriticalText = null,
            teleportProgress = null,
        )
    }
}

/**
 * Android 16+ (API 36 / Baklava) Live Updates helpers for [ViewerService].
 *
 * Promotes only time-sensitive active states (active voice calls and cross-region teleports)
 * when running on API 36+ and [NotificationManager.canPostPromotedNotifications] is enabled,
 * falling back cleanly to the standard ongoing [NotificationCompat] layout otherwise.
 */
internal object LiveUpdateNotificationSupport {
    const val MIN_PROMOTED_API_LEVEL: Int = Build.VERSION_CODES.BAKLAVA
    const val MAX_SHORT_CRITICAL_TEXT_LENGTH: Int = 7

    const val SHORT_TEXT_TELEPORT: String = "TP…"
    const val SHORT_TEXT_VOICE: String = "Voice"
    const val SHORT_TEXT_VOICE_CONNECTING: String = "Voice…"
    const val SHORT_TEXT_VOICE_MUTED: String = "Muted"
    const val SHORT_TEXT_VOICE_LISTEN_ONLY: String = "Listen"

    /** Three discrete segments: Requesting (34), Handshaking (33), Loading Region (33) = 100. */
    val TELEPORT_SEGMENT_LENGTHS: List<Int> = listOf(34, 33, 33)

    /** Milestone boundaries between Requesting -> Handshaking (34) and Handshaking -> Loading Region (67). */
    val TELEPORT_STAGE_POINTS: List<Int> = listOf(34, 67)

    private const val COLOR_STAGE_REQUESTING: Int = 0xFF38BDF8.toInt()
    private const val COLOR_STAGE_HANDSHAKING: Int = 0xFF818CF8.toInt()
    private const val COLOR_STAGE_LOADING: Int = 0xFF34D399.toInt()
    private const val COLOR_POINT_MILESTONE: Int = 0xFFFFFFFF.toInt()

    private val WHITESPACE_REGEX = Regex("""\s+""")

    /**
     * Normalizes and clamps [raw] to [maxLength] characters (using a single-character ellipsis
     * when truncated) so status-bar Live Update chips remain concise and legible.
     */
    fun formatShortCriticalText(
        raw: String?,
        maxLength: Int = MAX_SHORT_CRITICAL_TEXT_LENGTH,
    ): String? {
        if (raw == null || maxLength <= 0) return null
        val collapsed = raw.trim().replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty()) return null
        if (collapsed.length <= maxLength) return collapsed
        if (maxLength == 1) return "…"
        return collapsed.take(maxLength - 1).trimEnd() + "…"
    }

    /**
     * Runtime gate for Android 16+ promoted ongoing notifications.
     * Always returns `false` below API 36 or if the system service is unavailable.
     */
    fun canPostPromotedNotifications(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        if (sdkInt < MIN_PROMOTED_API_LEVEL) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
    }

    /**
     * Resolves whether the current [ViewerService] notification should be promoted as a
     * Live Update chip, reading localized status-bar chip strings from [context] (wrapped via
     * [LocalizedContextProvider.wrap]) and clamping them through [formatShortCriticalText].
     */
    fun resolveSpec(
        context: Context,
        sdkInt: Int,
        canPostPromoted: Boolean,
        voiceActive: Boolean,
        voiceConnecting: Boolean,
        voiceMuted: Boolean,
        hasRecordAudioPermission: Boolean,
        teleportState: TeleportLiveUpdateState?,
    ): LiveUpdateNotificationSpec {
        if (sdkInt < MIN_PROMOTED_API_LEVEL || !canPostPromoted) {
            return LiveUpdateNotificationSpec.NONE
        }
        if (!voiceActive && teleportState == null) {
            return LiveUpdateNotificationSpec.NONE
        }
        val localized = LocalizedContextProvider.wrap(context)
        return resolveSpec(
            sdkInt = sdkInt,
            canPostPromoted = canPostPromoted,
            voiceActive = voiceActive,
            voiceConnecting = voiceConnecting,
            voiceMuted = voiceMuted,
            hasRecordAudioPermission = hasRecordAudioPermission,
            teleportState = teleportState,
            teleportShortText = localized.getString(R.string.service_live_update_chip_teleport),
            voiceShortText = localized.getString(R.string.service_live_update_chip_voice),
            voiceConnectingShortText = localized.getString(R.string.service_live_update_chip_voice_connecting),
            voiceMutedShortText = localized.getString(R.string.service_live_update_chip_voice_muted),
            voiceListenOnlyShortText = localized.getString(R.string.service_live_update_chip_voice_listen_only),
        )
    }

    /**
     * Resolves whether the current [ViewerService] notification should be promoted as a
     * Live Update chip, along with its concise status-bar chip text and optional teleport
     * [NotificationCompat.ProgressStyle] payload.
     */
    fun resolveSpec(
        sdkInt: Int,
        canPostPromoted: Boolean,
        voiceActive: Boolean,
        voiceConnecting: Boolean,
        voiceMuted: Boolean,
        hasRecordAudioPermission: Boolean,
        teleportState: TeleportLiveUpdateState?,
        teleportShortText: String = SHORT_TEXT_TELEPORT,
        voiceShortText: String = SHORT_TEXT_VOICE,
        voiceConnectingShortText: String = SHORT_TEXT_VOICE_CONNECTING,
        voiceMutedShortText: String = SHORT_TEXT_VOICE_MUTED,
        voiceListenOnlyShortText: String = SHORT_TEXT_VOICE_LISTEN_ONLY,
    ): LiveUpdateNotificationSpec {
        if (sdkInt < MIN_PROMOTED_API_LEVEL || !canPostPromoted) {
            return LiveUpdateNotificationSpec.NONE
        }
        if (voiceActive) {
            val rawShortText = when {
                voiceConnecting -> voiceConnectingShortText
                !hasRecordAudioPermission -> voiceListenOnlyShortText
                voiceMuted -> voiceMutedShortText
                else -> voiceShortText
            }
            return LiveUpdateNotificationSpec(
                requestPromotedOngoing = true,
                shortCriticalText = formatShortCriticalText(rawShortText),
                teleportProgress = null,
            )
        }
        if (teleportState != null) {
            return LiveUpdateNotificationSpec(
                requestPromotedOngoing = true,
                shortCriticalText = formatShortCriticalText(teleportShortText),
                teleportProgress = teleportState,
            )
        }
        return LiveUpdateNotificationSpec.NONE
    }

    /**
     * Builds a 3-stage [NotificationCompat.ProgressStyle] (Requesting, Handshaking, Loading Region)
     * with discrete milestone points for cross-region teleport Live Updates.
     */
    fun buildTeleportProgressStyle(teleport: TeleportLiveUpdateState): NotificationCompat.ProgressStyle {
        val segmentColors = listOf(
            COLOR_STAGE_REQUESTING,
            COLOR_STAGE_HANDSHAKING,
            COLOR_STAGE_LOADING,
        )
        val segments = TELEPORT_SEGMENT_LENGTHS.mapIndexed { index, length ->
            NotificationCompat.ProgressStyle.Segment(length)
                .setId(index)
                .setColor(segmentColors[index])
        }
        val points = TELEPORT_STAGE_POINTS.mapIndexed { index, position ->
            NotificationCompat.ProgressStyle.Point(position)
                .setId(index)
                .setColor(COLOR_POINT_MILESTONE)
        }
        return NotificationCompat.ProgressStyle()
            .setProgressSegments(segments)
            .setProgressPoints(points)
            .setProgress(teleport.progressPercent.coerceIn(0, 100))
            .setStyledByProgress(true)
    }

    /**
     * Applies Live Updates promotion attributes to [builder] when [spec.requestPromotedOngoing]
     * is enabled, leaving [builder] completely unmodified on fallback.
     */
    fun applyLiveUpdate(
        builder: NotificationCompat.Builder,
        spec: LiveUpdateNotificationSpec,
    ) {
        if (!spec.requestPromotedOngoing) return
        val _ = builder.setRequestPromotedOngoing(true)
        spec.shortCriticalText?.let { shortText ->
            val _ = builder.setShortCriticalText(shortText)
        }
        spec.teleportProgress?.let { teleport ->
            val _ = builder.setCategory(NotificationCompat.CATEGORY_PROGRESS)
            val _ = builder.setStyle(buildTeleportProgressStyle(teleport))
        }
    }
}
