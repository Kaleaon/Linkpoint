package app.linkpoint.viewer

import android.content.Context
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.VoiceCallNotifications

/**
 * Shared reconciliation entry point that compares existing Android `NotificationChannel` sounds
 * against persisted `notify_tone_*` preferences across all 12 customizable channels:
 * - 9 [BackgroundNotificationChannel] categories,
 * - 2 [VoiceCallNotifications] categories (incoming & missed voice calls), and
 * - 1 [UpdateNotifications] category (app updates).
 *
 * When an existing OS channel's sound differs from the resolved expected sound (for example,
 * after Android Auto Backup restores `notify_tone_*` without device-local `notify_channel_rev_*`
 * keys), this reconciler increments the device-local revision in [Prefs], rotates the channel
 * while preserving user OS customizations, and deletes the superseded channel ID.
 *
 * Every channel inspection and rotation is guarded with [runCatching] so unavailable system
 * services during restricted Auto Backup restore environments never throw or block.
 */
object NotificationChannelSoundReconciler {

    /** Summary of channels rotated during a reconciliation pass. */
    data class ReconciliationResult(
        val rotatedBackgroundChannels: Map<BackgroundNotificationChannel, Int> = emptyMap(),
        val rotatedIncomingVoiceRevision: Int? = null,
        val rotatedMissedVoiceRevision: Int? = null,
        val rotatedAppUpdatesRevision: Int? = null,
    ) {
        val totalRotated: Int
            get() = rotatedBackgroundChannels.size +
                (if (rotatedIncomingVoiceRevision != null) 1 else 0) +
                (if (rotatedMissedVoiceRevision != null) 1 else 0) +
                (if (rotatedAppUpdatesRevision != null) 1 else 0)
    }

    /**
     * Reconciles all 12 customizable notification channels against persisted [Prefs] tones.
     * Channels that have not yet been created on the OS are skipped without rotation.
     */
    fun reconcileAll(
        context: Context,
        prefs: Prefs = Prefs(context),
        onBackgroundChannelRevisionUpdated: (BackgroundNotificationChannel, Int) -> Unit = { _, _ -> },
        onIncomingVoiceRevisionUpdated: (Int) -> Unit = {},
        onMissedVoiceRevisionUpdated: (Int) -> Unit = {},
        onAppUpdatesRevisionUpdated: (Int) -> Unit = {},
    ): ReconciliationResult {
        val rotatedBackground = reconcileBackgroundChannels(
            context = context,
            prefs = prefs,
            onChannelRevisionUpdated = onBackgroundChannelRevisionUpdated,
        )
        val voiceAndUpdate = reconcileVoiceAndUpdateChannels(
            context = context,
            prefs = prefs,
            onIncomingVoiceRevisionUpdated = onIncomingVoiceRevisionUpdated,
            onMissedVoiceRevisionUpdated = onMissedVoiceRevisionUpdated,
            onAppUpdatesRevisionUpdated = onAppUpdatesRevisionUpdated,
        )
        return ReconciliationResult(
            rotatedBackgroundChannels = rotatedBackground,
            rotatedIncomingVoiceRevision = voiceAndUpdate.rotatedIncomingVoiceRevision,
            rotatedMissedVoiceRevision = voiceAndUpdate.rotatedMissedVoiceRevision,
            rotatedAppUpdatesRevision = voiceAndUpdate.rotatedAppUpdatesRevision,
        )
    }

    /**
     * Reconciles the 9 [BackgroundNotificationChannel] OS channels against persisted [Prefs] tones.
     */
    fun reconcileBackgroundChannels(
        context: Context,
        prefs: Prefs = Prefs(context),
        onChannelRevisionUpdated: (BackgroundNotificationChannel, Int) -> Unit = { _, _ -> },
    ): Map<BackgroundNotificationChannel, Int> {
        val rotated = LinkedHashMap<BackgroundNotificationChannel, Int>()
        val poster = AndroidBackgroundNotificationPoster(
            context = context,
            channelConfigProvider = backgroundNotificationChannelConfigProvider(prefs),
        )
        for (channel in BackgroundNotificationChannel.entries) {
            val _ = runCatching {
                val previousRevision = prefs.notificationChannelRevision(channel.channelId).coerceAtLeast(1)
                val expectedToneUri = prefs.notificationToneUri(channel.channelId)
                if (!poster.currentChannelSoundMatches(channel, previousRevision, expectedToneUri)) {
                    val nextRevision = previousRevision + 1
                    prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
                    poster.rotateChannel(
                        channel = channel,
                        previousRevision = previousRevision,
                        newRevision = nextRevision,
                        toneUri = expectedToneUri,
                    )
                    rotated[channel] = nextRevision
                    onChannelRevisionUpdated(channel, nextRevision)
                }
            }
        }
        return rotated
    }

    /**
     * Reconciles the 2 [VoiceCallNotifications] channels and 1 [UpdateNotifications] channel
     * against persisted [Prefs] tones.
     */
    fun reconcileVoiceAndUpdateChannels(
        context: Context,
        prefs: Prefs = Prefs(context),
        onIncomingVoiceRevisionUpdated: (Int) -> Unit = {},
        onMissedVoiceRevisionUpdated: (Int) -> Unit = {},
        onAppUpdatesRevisionUpdated: (Int) -> Unit = {},
    ): ReconciliationResult {
        var rotatedIncoming: Int? = null
        val _ = runCatching {
            val previousRevision = prefs.incomingVoiceCallChannelRevision
                .coerceAtLeast(VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
            val expectedToneUri = prefs.incomingVoiceCallRingtoneUri
            if (!VoiceCallNotifications.currentIncomingCallChannelSoundMatches(context, previousRevision, expectedToneUri)) {
                val nextRevision = previousRevision + 1
                prefs.incomingVoiceCallChannelRevision = nextRevision
                val _ = VoiceCallNotifications.rotateIncomingCallChannel(
                    context = context,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = expectedToneUri,
                )
                rotatedIncoming = nextRevision
                onIncomingVoiceRevisionUpdated(nextRevision)
            }
        }

        var rotatedMissed: Int? = null
        val _ = runCatching {
            val previousRevision = prefs.missedVoiceCallChannelRevision
                .coerceAtLeast(VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION)
            val expectedToneUri = prefs.missedVoiceCallToneUri
            if (!VoiceCallNotifications.currentMissedCallChannelSoundMatches(context, previousRevision, expectedToneUri)) {
                val nextRevision = previousRevision + 1
                prefs.missedVoiceCallChannelRevision = nextRevision
                val _ = VoiceCallNotifications.rotateMissedCallChannel(
                    context = context,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = expectedToneUri,
                )
                rotatedMissed = nextRevision
                onMissedVoiceRevisionUpdated(nextRevision)
            }
        }

        var rotatedUpdates: Int? = null
        val _ = runCatching {
            val previousRevision = prefs.appUpdatesChannelRevision
                .coerceAtLeast(UpdateNotifications.DEFAULT_CHANNEL_REVISION)
            val expectedToneUri = prefs.appUpdatesToneUri
            if (!UpdateNotifications.currentChannelSoundMatches(context, previousRevision, expectedToneUri)) {
                val nextRevision = previousRevision + 1
                prefs.appUpdatesChannelRevision = nextRevision
                val _ = UpdateNotifications.rotateChannel(
                    context = context,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = expectedToneUri,
                )
                rotatedUpdates = nextRevision
                onAppUpdatesRevisionUpdated(nextRevision)
            }
        }

        return ReconciliationResult(
            rotatedIncomingVoiceRevision = rotatedIncoming,
            rotatedMissedVoiceRevision = rotatedMissed,
            rotatedAppUpdatesRevision = rotatedUpdates,
        )
    }
}
