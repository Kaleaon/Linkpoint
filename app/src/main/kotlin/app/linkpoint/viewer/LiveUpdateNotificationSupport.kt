package app.linkpoint.viewer

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import app.linkpoint.core.model.RegionRestartState
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.model.TeleportSessionState
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.ui.UiText
import app.linkpoint.viewer.ui.UploadQuoteState
import kotlin.math.ceil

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
 * Immutable snapshot of an active simulator region restart countdown promoted as an Android 16+
 * Live Update with a native chronometer countdown anchored to [restartAtMs].
 */
internal data class RegionRestartLiveUpdateState(
    val regionName: String,
    val restartAtMs: Long,
    val notificationId: String = "",
) {
    fun formatContentText(context: Context): String {
        val localized = LocalizedContextProvider.wrap(context)
        val prefix = localized.getString(R.string.service_region_restart_content)
        val cleanRegion = regionName.trim()
        return if (cleanRegion.isNotEmpty()) {
            "$prefix · $cleanRegion"
        } else {
            prefix
        }
    }

    fun formatShortChip(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val localized = LocalizedContextProvider.wrap(context)
        val remainingMs = (restartAtMs - nowMs).coerceAtLeast(0L)
        return if (remainingMs >= 60_000L) {
            val minutes = ceil(remainingMs / 60_000.0).toInt().coerceAtLeast(1)
            localized.getString(R.string.service_live_update_chip_region_restart_mins, minutes)
        } else {
            localized.getString(R.string.service_live_update_chip_region_restart_soon)
        }
    }

    fun formatDefaultShortChip(nowMs: Long = System.currentTimeMillis()): String {
        val remainingMs = (restartAtMs - nowMs).coerceAtLeast(0L)
        return if (remainingMs >= 60_000L) {
            val minutes = ceil(remainingMs / 60_000.0).toInt().coerceAtLeast(1)
            "Sim ${minutes}m"
        } else {
            LiveUpdateNotificationSupport.SHORT_TEXT_REGION_RESTART_SOON
        }
    }

    companion object {
        fun fromSessionState(
            state: RegionRestartState?,
            nowMs: Long = System.currentTimeMillis(),
        ): RegionRestartLiveUpdateState? {
            if (state == null) return null
            val targetMs = state.restartAtMs ?: return null
            if (targetMs <= nowMs) return null
            return RegionRestartLiveUpdateState(
                regionName = state.regionName.trim(),
                restartAtMs = targetMs,
                notificationId = state.notificationId,
            )
        }
    }
}

/**
 * Discrete 4-stage box unpack progress mapped to a 4-segment [NotificationCompat.ProgressStyle].
 */
internal enum class UnpackLiveUpdateStage(
    val segmentIndex: Int,
    val defaultProgress: Int,
) {
    REZ(segmentIndex = 0, defaultProgress = 12),
    INSPECT(segmentIndex = 1, defaultProgress = 38),
    COPY(segmentIndex = 2, defaultProgress = 63),
    VERIFY(segmentIndex = 3, defaultProgress = 88),
    ;

    fun label(context: Context): String {
        val localized = LocalizedContextProvider.wrap(context)
        return when (this) {
            REZ -> localized.getString(R.string.service_unpack_stage_rez)
            INSPECT -> localized.getString(R.string.service_unpack_stage_inspect)
            COPY -> localized.getString(R.string.service_unpack_stage_copy)
            VERIFY -> localized.getString(R.string.service_unpack_stage_verify)
        }
    }

    companion object {
        fun inferFromStepLabel(stepLabel: UiText): UnpackLiveUpdateStage = when (stepLabel) {
            is UiText.StringResource -> when (stepLabel.resId) {
                R.string.unpack_rezzing_box -> REZ
                R.string.unpack_reading_box_contents, R.string.unpack_reading_named_box_contents -> INSPECT
                R.string.unpack_verifying_inventory, R.string.unpack_verifying_progress, R.string.unpack_returning_box -> VERIFY
                else -> COPY
            }

            is UiText.PluralResource -> when (stepLabel.resId) {
                R.plurals.unpack_creating_folder_and_copying, R.plurals.unpack_copying_to_inventory -> COPY
                else -> VERIFY
            }

            is UiText.DynamicString -> COPY
        }
    }
}

/**
 * Discrete 2-stage `NewFileAgentInventory` upload progress mapped to a 2-segment
 * [NotificationCompat.ProgressStyle].
 */
internal enum class AssetUploadLiveUpdateStage(
    val segmentIndex: Int,
    val defaultProgress: Int,
) {
    PREPARING(segmentIndex = 0, defaultProgress = 25),
    UPLOADING(segmentIndex = 1, defaultProgress = 75),
    ;

    fun label(context: Context): String {
        val localized = LocalizedContextProvider.wrap(context)
        return when (this) {
            PREPARING -> localized.getString(R.string.service_upload_stage_preparing)
            UPLOADING -> localized.getString(R.string.service_upload_stage_uploading)
        }
    }
}

/**
 * Immutable snapshot of an active background box unpack or asset upload task rendered with
 * segmented [NotificationCompat.ProgressStyle]. Terminal states map to `null`.
 */
internal sealed interface BackgroundTaskLiveUpdateState {
    val itemName: String
    val progressPercent: Int

    fun formatContentText(context: Context): String

    data class BoxUnpack(
        override val itemName: String,
        val stage: UnpackLiveUpdateStage,
        override val progressPercent: Int = stage.defaultProgress,
    ) : BackgroundTaskLiveUpdateState {
        override fun formatContentText(context: Context): String {
            val stageLabel = stage.label(context)
            val cleanName = itemName.trim()
            return if (cleanName.isNotEmpty()) "$stageLabel · $cleanName" else stageLabel
        }
    }

    data class AssetUpload(
        override val itemName: String,
        val assetType: String,
        val stage: AssetUploadLiveUpdateStage = AssetUploadLiveUpdateStage.UPLOADING,
        override val progressPercent: Int = stage.defaultProgress,
    ) : BackgroundTaskLiveUpdateState {
        override fun formatContentText(context: Context): String {
            val stageLabel = stage.label(context)
            val cleanName = itemName.trim()
            return if (cleanName.isNotEmpty()) "$stageLabel · $cleanName" else stageLabel
        }
    }

    companion object {
        fun fromUnpackState(state: UnpackProgressState?): BoxUnpack? {
            if (state !is UnpackProgressState.Working) return null
            val stage = UnpackLiveUpdateStage.inferFromStepLabel(state.stepLabel)
            val progress = computeUnpackProgress(state.stepLabel, stage)
            return BoxUnpack(
                itemName = state.itemName.trim(),
                stage = stage,
                progressPercent = progress,
            )
        }

        fun fromUploadQuoteState(
            state: UploadQuoteState?,
            stage: AssetUploadLiveUpdateStage = AssetUploadLiveUpdateStage.UPLOADING,
        ): AssetUpload? {
            if (state !is UploadQuoteState.Uploading) return null
            return AssetUpload(
                itemName = state.quote.name.trim(),
                assetType = state.quote.assetType,
                stage = stage,
                progressPercent = stage.defaultProgress,
            )
        }

        private fun computeUnpackProgress(
            stepLabel: UiText,
            stage: UnpackLiveUpdateStage,
        ): Int {
            if (stepLabel is UiText.StringResource &&
                stepLabel.resId == R.string.unpack_verifying_progress &&
                stepLabel.args.size >= 2
            ) {
                val verified = (stepLabel.args[0] as? Number)?.toInt() ?: 0
                val expected = (stepLabel.args[1] as? Number)?.toInt() ?: 0
                if (expected > 0) {
                    val fraction = (verified.toFloat() / expected.toFloat()).coerceIn(0f, 1f)
                    return (75 + (fraction * 24f).toInt()).coerceIn(75, 99)
                }
            }
            if (stepLabel is UiText.StringResource && stepLabel.resId == R.string.unpack_returning_box) {
                return 96
            }
            return stage.defaultProgress
        }
    }
}

/**
 * Immutable snapshot of a fired RSVP event reminder whose [startTimeUtcMs] is still in the future.
 */
internal data class EventCountdownLiveUpdateState(
    val reminderId: String,
    val title: String,
    val regionName: String,
    val slurl: String,
    val startTimeUtcMs: Long,
    val gridScope: String = "",
    val numericId: Int = 0,
) {
    fun formatContentText(context: Context): String {
        val localized = LocalizedContextProvider.wrap(context)
        val cleanTitle = title.trim()
        val cleanRegion = regionName.trim().ifEmpty {
            localized.getString(R.string.event_reminder_unknown_region)
        }
        return if (cleanTitle.isNotEmpty()) "$cleanTitle · $cleanRegion" else cleanRegion
    }

    fun toScheduledReminder(nowMs: Long = System.currentTimeMillis()): ScheduledEventReminder = ScheduledEventReminder(
        id = reminderId,
        title = title,
        regionName = regionName,
        localX = 128,
        localY = 128,
        localZ = 25,
        slurl = slurl,
        startTimeUtcMs = startTimeUtcMs,
        endTimeUtcMs = startTimeUtcMs + 60L * 60_000L,
        leadTimeMinutes = 0,
        triggerAtUtcMs = nowMs,
        numericId = numericId,
        gridScope = gridScope,
    )

    companion object {
        fun fromReminder(
            reminder: ScheduledEventReminder?,
            nowMs: Long = System.currentTimeMillis(),
        ): EventCountdownLiveUpdateState? {
            if (reminder == null) return null
            if (reminder.startTimeUtcMs <= nowMs) return null
            return EventCountdownLiveUpdateState(
                reminderId = reminder.id,
                title = reminder.title.trim(),
                regionName = reminder.regionName.trim(),
                slurl = reminder.slurl.trim(),
                startTimeUtcMs = reminder.startTimeUtcMs,
                gridScope = reminder.gridScope.trim(),
                numericId = reminder.numericId,
            )
        }
    }
}

/**
 * Sealed Live Update payload ranked in strict priority order:
 * 1. [Voice]
 * 2. [RegionRestart]
 * 3. [Teleport]
 * 4. [BackgroundTask] (Box Unpack or Asset Upload)
 * 5. [EventCountdown]
 */
internal sealed interface LiveUpdatePayload {
    data class Voice(
        val connecting: Boolean,
        val muted: Boolean,
        val hasRecordAudioPermission: Boolean,
    ) : LiveUpdatePayload

    data class RegionRestart(
        val state: RegionRestartLiveUpdateState,
    ) : LiveUpdatePayload

    data class Teleport(
        val state: TeleportLiveUpdateState,
    ) : LiveUpdatePayload

    data class BackgroundTask(
        val state: BackgroundTaskLiveUpdateState,
    ) : LiveUpdatePayload

    data class EventCountdown(
        val state: EventCountdownLiveUpdateState,
    ) : LiveUpdatePayload
}

/**
 * Pure decision model for Android 16+ Live Updates promotion on [ViewerService] notifications.
 */
internal data class LiveUpdateNotificationSpec(
    val requestPromotedOngoing: Boolean,
    val shortCriticalText: String?,
    val payload: LiveUpdatePayload?,
) {
    /** Convenience accessor for active cross-region teleport progress payloads. */
    val teleportProgress: TeleportLiveUpdateState?
        get() = (payload as? LiveUpdatePayload.Teleport)?.state

    companion object {
        val NONE = LiveUpdateNotificationSpec(
            requestPromotedOngoing = false,
            shortCriticalText = null,
            payload = null,
        )
    }
}

/**
 * Android 16+ (API 36 / Baklava) priority-ranked Live Updates arbiter for [ViewerService].
 *
 * Promotes only time-sensitive active states in strict priority order:
 * Active Voice > Region Restart Countdown > Cross-Region Teleport > Box Unpack / Asset Upload > RSVP Event Countdown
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
    const val SHORT_TEXT_REGION_RESTART_SOON: String = "Sim <1m"
    const val SHORT_TEXT_UNPACK: String = "Unpack"
    const val SHORT_TEXT_UPLOAD: String = "Upload"
    const val SHORT_TEXT_EVENT: String = "Event"

    /** Three discrete segments: Requesting (34), Handshaking (33), Loading Region (33) = 100. */
    val TELEPORT_SEGMENT_LENGTHS: List<Int> = listOf(34, 33, 33)

    /** Milestone boundaries between Requesting -> Handshaking (34) and Handshaking -> Loading Region (67). */
    val TELEPORT_STAGE_POINTS: List<Int> = listOf(34, 67)

    /** Four discrete segments: Rez (25), Inspect (25), Copy (25), Verify (25) = 100. */
    val UNPACK_SEGMENT_LENGTHS: List<Int> = listOf(25, 25, 25, 25)

    /** Milestone boundaries between Rez -> Inspect (25), Inspect -> Copy (50), Copy -> Verify (75). */
    val UNPACK_STAGE_POINTS: List<Int> = listOf(25, 50, 75)

    /** Two discrete segments: Preparing (50), Uploading (50) = 100. */
    val UPLOAD_SEGMENT_LENGTHS: List<Int> = listOf(50, 50)

    /** Milestone boundary between Preparing -> Uploading (50). */
    val UPLOAD_STAGE_POINTS: List<Int> = listOf(50)

    private const val COLOR_STAGE_REQUESTING: Int = 0xFF38BDF8.toInt()
    private const val COLOR_STAGE_HANDSHAKING: Int = 0xFF818CF8.toInt()
    private const val COLOR_STAGE_LOADING: Int = 0xFF34D399.toInt()
    private const val COLOR_STAGE_VERIFYING: Int = 0xFF22C55E.toInt()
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
     * Resolves the winning Live Update spec in strict priority order using localized status-bar
     * chip strings read via [LocalizedContextProvider.wrap] and clamped through
     * [formatShortCriticalText].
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
        regionRestartState: RegionRestartLiveUpdateState? = null,
        backgroundTaskState: BackgroundTaskLiveUpdateState? = null,
        eventCountdownState: EventCountdownLiveUpdateState? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): LiveUpdateNotificationSpec {
        if (sdkInt < MIN_PROMOTED_API_LEVEL || !canPostPromoted) {
            return LiveUpdateNotificationSpec.NONE
        }
        val activeRestart = regionRestartState?.takeIf { it.restartAtMs > nowMs }
        val activeEvent = eventCountdownState?.takeIf { it.startTimeUtcMs > nowMs }
        if (!voiceActive && activeRestart == null && teleportState == null && backgroundTaskState == null && activeEvent == null) {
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
            regionRestartState = activeRestart,
            backgroundTaskState = backgroundTaskState,
            eventCountdownState = activeEvent,
            nowMs = nowMs,
            teleportShortText = localized.getString(R.string.service_live_update_chip_teleport),
            voiceShortText = localized.getString(R.string.service_live_update_chip_voice),
            voiceConnectingShortText = localized.getString(R.string.service_live_update_chip_voice_connecting),
            voiceMutedShortText = localized.getString(R.string.service_live_update_chip_voice_muted),
            voiceListenOnlyShortText = localized.getString(R.string.service_live_update_chip_voice_listen_only),
            regionRestartShortText = activeRestart?.formatShortChip(localized, nowMs)
                ?: localized.getString(R.string.service_live_update_chip_region_restart_soon),
            unpackShortText = localized.getString(R.string.service_live_update_chip_unpack),
            uploadShortText = localized.getString(R.string.service_live_update_chip_upload),
            eventShortText = localized.getString(R.string.service_live_update_chip_event),
        )
    }

    /**
     * Pure-JVM priority-ranked Live Update arbiter:
     * Active Voice > Region Restart Countdown > Cross-Region Teleport > Background Task > Event Countdown.
     */
    fun resolveSpec(
        sdkInt: Int,
        canPostPromoted: Boolean,
        voiceActive: Boolean,
        voiceConnecting: Boolean,
        voiceMuted: Boolean,
        hasRecordAudioPermission: Boolean,
        teleportState: TeleportLiveUpdateState?,
        regionRestartState: RegionRestartLiveUpdateState? = null,
        backgroundTaskState: BackgroundTaskLiveUpdateState? = null,
        eventCountdownState: EventCountdownLiveUpdateState? = null,
        nowMs: Long = System.currentTimeMillis(),
        teleportShortText: String = SHORT_TEXT_TELEPORT,
        voiceShortText: String = SHORT_TEXT_VOICE,
        voiceConnectingShortText: String = SHORT_TEXT_VOICE_CONNECTING,
        voiceMutedShortText: String = SHORT_TEXT_VOICE_MUTED,
        voiceListenOnlyShortText: String = SHORT_TEXT_VOICE_LISTEN_ONLY,
        regionRestartShortText: String? = null,
        unpackShortText: String = SHORT_TEXT_UNPACK,
        uploadShortText: String = SHORT_TEXT_UPLOAD,
        eventShortText: String = SHORT_TEXT_EVENT,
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
                payload = LiveUpdatePayload.Voice(
                    connecting = voiceConnecting,
                    muted = voiceMuted,
                    hasRecordAudioPermission = hasRecordAudioPermission,
                ),
            )
        }
        val activeRestart = regionRestartState?.takeIf { it.restartAtMs > nowMs }
        if (activeRestart != null) {
            val rawShortText = regionRestartShortText ?: activeRestart.formatDefaultShortChip(nowMs)
            return LiveUpdateNotificationSpec(
                requestPromotedOngoing = true,
                shortCriticalText = formatShortCriticalText(rawShortText),
                payload = LiveUpdatePayload.RegionRestart(activeRestart),
            )
        }
        if (teleportState != null) {
            return LiveUpdateNotificationSpec(
                requestPromotedOngoing = true,
                shortCriticalText = formatShortCriticalText(teleportShortText),
                payload = LiveUpdatePayload.Teleport(teleportState),
            )
        }
        if (backgroundTaskState != null) {
            val rawShortText = when (backgroundTaskState) {
                is BackgroundTaskLiveUpdateState.BoxUnpack -> unpackShortText
                is BackgroundTaskLiveUpdateState.AssetUpload -> uploadShortText
            }
            return LiveUpdateNotificationSpec(
                requestPromotedOngoing = true,
                shortCriticalText = formatShortCriticalText(rawShortText),
                payload = LiveUpdatePayload.BackgroundTask(backgroundTaskState),
            )
        }
        val activeEvent = eventCountdownState?.takeIf { it.startTimeUtcMs > nowMs }
        if (activeEvent != null) {
            return LiveUpdateNotificationSpec(
                requestPromotedOngoing = true,
                shortCriticalText = formatShortCriticalText(eventShortText),
                payload = LiveUpdatePayload.EventCountdown(activeEvent),
            )
        }
        return LiveUpdateNotificationSpec.NONE
    }

    /**
     * Generalized builder for segmented [NotificationCompat.ProgressStyle] notifications with
     * discrete milestone points.
     */
    fun buildSegmentedProgressStyle(
        segmentLengths: List<Int>,
        segmentColors: List<Int>,
        stagePoints: List<Int>,
        progressPercent: Int,
    ): NotificationCompat.ProgressStyle {
        val segments = segmentLengths.mapIndexed { index, length ->
            NotificationCompat.ProgressStyle.Segment(length)
                .setId(index)
                .setColor(segmentColors[index % segmentColors.size])
        }
        val points = stagePoints.mapIndexed { index, position ->
            NotificationCompat.ProgressStyle.Point(position)
                .setId(index)
                .setColor(COLOR_POINT_MILESTONE)
        }
        return NotificationCompat.ProgressStyle()
            .setProgressSegments(segments)
            .setProgressPoints(points)
            .setProgress(progressPercent.coerceIn(0, 100))
            .setStyledByProgress(true)
    }

    /**
     * Builds a 3-stage [NotificationCompat.ProgressStyle] (Requesting, Handshaking, Loading Region)
     * with discrete milestone points for cross-region teleport Live Updates.
     */
    fun buildTeleportProgressStyle(teleport: TeleportLiveUpdateState): NotificationCompat.ProgressStyle = buildSegmentedProgressStyle(
        segmentLengths = TELEPORT_SEGMENT_LENGTHS,
        segmentColors = listOf(
            COLOR_STAGE_REQUESTING,
            COLOR_STAGE_HANDSHAKING,
            COLOR_STAGE_LOADING,
        ),
        stagePoints = TELEPORT_STAGE_POINTS,
        progressPercent = teleport.progressPercent,
    )

    /**
     * Builds a 4-stage [NotificationCompat.ProgressStyle] for [BackgroundTaskLiveUpdateState.BoxUnpack]
     * (Rez, Inspect, Copy, Verify) or a 2-stage [NotificationCompat.ProgressStyle] for
     * [BackgroundTaskLiveUpdateState.AssetUpload] (Preparing, Uploading).
     */
    fun buildBackgroundTaskProgressStyle(task: BackgroundTaskLiveUpdateState): NotificationCompat.ProgressStyle = when (task) {
        is BackgroundTaskLiveUpdateState.BoxUnpack -> buildSegmentedProgressStyle(
            segmentLengths = UNPACK_SEGMENT_LENGTHS,
            segmentColors = listOf(
                COLOR_STAGE_REQUESTING,
                COLOR_STAGE_HANDSHAKING,
                COLOR_STAGE_LOADING,
                COLOR_STAGE_VERIFYING,
            ),
            stagePoints = UNPACK_STAGE_POINTS,
            progressPercent = task.progressPercent,
        )

        is BackgroundTaskLiveUpdateState.AssetUpload -> buildSegmentedProgressStyle(
            segmentLengths = UPLOAD_SEGMENT_LENGTHS,
            segmentColors = listOf(
                COLOR_STAGE_REQUESTING,
                COLOR_STAGE_LOADING,
            ),
            stagePoints = UPLOAD_STAGE_POINTS,
            progressPercent = task.progressPercent,
        )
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
        when (val payload = spec.payload) {
            is LiveUpdatePayload.Voice, null -> Unit

            is LiveUpdatePayload.RegionRestart -> {
                val _ = builder.setCategory(NotificationCompat.CATEGORY_STATUS)
                val _ = builder.setUsesChronometer(true)
                val _ = builder.setChronometerCountDown(true)
                val _ = builder.setWhen(payload.state.restartAtMs)
                val _ = builder.setShowWhen(true)
            }

            is LiveUpdatePayload.Teleport -> {
                val _ = builder.setCategory(NotificationCompat.CATEGORY_PROGRESS)
                val _ = builder.setStyle(buildTeleportProgressStyle(payload.state))
            }

            is LiveUpdatePayload.BackgroundTask -> {
                val _ = builder.setCategory(NotificationCompat.CATEGORY_PROGRESS)
                val _ = builder.setStyle(buildBackgroundTaskProgressStyle(payload.state))
            }

            is LiveUpdatePayload.EventCountdown -> {
                val _ = builder.setCategory(NotificationCompat.CATEGORY_EVENT)
                val _ = builder.setUsesChronometer(true)
                val _ = builder.setChronometerCountDown(true)
                val _ = builder.setWhen(payload.state.startTimeUtcMs)
                val _ = builder.setShowWhen(true)
            }
        }
    }
}
