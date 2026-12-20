package app.linkpoint.viewer.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.net.toUri
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.VoiceCallAcceptActivity
import app.linkpoint.viewer.data.Prefs
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Constants and pure-Kotlin action dispatch for Lumiya-style WebRTC voice call notifications:
 * - High-priority incoming call `CallStyle` notifications on a dedicated ringtone channel (`voice_incoming_call_v2`)
 *   with `FLAG_INSISTENT` looping audio and Accept/Decline actions.
 * - Ongoing active-call notification actions (Mute/Unmute, Hang Up) and tap-to-open Voice UI.
 */
object VoiceCallNotifications {
    private const val TAG = "VoiceCallNotifications"

    internal const val LEGACY_CHANNEL_INCOMING_CALL = "voice_incoming_call"
    const val DEFAULT_INCOMING_CALL_CHANNEL_REVISION = Prefs.DEFAULT_INCOMING_VOICE_CALL_CHANNEL_REVISION
    const val CHANNEL_INCOMING_CALL = "voice_incoming_call_v2"
    const val CHANNEL_ACTIVE_CALL = "voice_active_call"
    const val CHANNEL_MISSED_CALL = "voice_missed_call"
    internal const val LEGACY_CHANNEL_MISSED_CALL = CHANNEL_MISSED_CALL
    const val DEFAULT_MISSED_CALL_CHANNEL_REVISION = Prefs.DEFAULT_MISSED_VOICE_CALL_CHANNEL_REVISION

    /** Returns the versioned incoming voice call channel ID (`voice_incoming_call_v<revision>`). */
    fun incomingCallChannelId(revision: Int = DEFAULT_INCOMING_CALL_CHANNEL_REVISION): String = "${LEGACY_CHANNEL_INCOMING_CALL}_v${revision.coerceAtLeast(DEFAULT_INCOMING_CALL_CHANNEL_REVISION)}"

    /** Returns the versioned missed voice call channel ID (`voice_missed_call_v<revision>`). */
    fun missedCallChannelId(revision: Int = DEFAULT_MISSED_CALL_CHANNEL_REVISION): String = "${LEGACY_CHANNEL_MISSED_CALL}_v${revision.coerceAtLeast(DEFAULT_MISSED_CALL_CHANNEL_REVISION)}"

    /** Dedicated ID well outside ViewerService (1) and message notifications (2000..3023). */
    const val NOTIFICATION_ID_INCOMING_CALL = 4101
    const val NOTIFICATION_ID_MISSED_CALL_BASE = 4200

    const val ACTION_ACCEPT_INCOMING_CALL = "app.linkpoint.viewer.action.VOICE_ACCEPT_CALL"
    const val ACTION_REJECT_INCOMING_CALL = "app.linkpoint.viewer.action.VOICE_REJECT_CALL"
    const val ACTION_CALL_BACK_MISSED_CALL = "app.linkpoint.viewer.action.VOICE_CALL_BACK"
    const val ACTION_TOGGLE_MUTE = "app.linkpoint.viewer.action.VOICE_TOGGLE_MUTE"
    const val ACTION_TOGGLE_SPEAKER = "app.linkpoint.viewer.action.VOICE_TOGGLE_SPEAKER"
    const val ACTION_HANG_UP = "app.linkpoint.viewer.action.VOICE_HANG_UP"
    const val ACTION_OPEN_VOICE_UI = "app.linkpoint.viewer.action.VOICE_OPEN_UI"

    const val EXTRA_CALL_ID = "voice_call_id"
    const val EXTRA_OPEN_VOICE_UI = "open_voice_ui"
    const val EXTRA_VOICE_SESSION_ID = "voice_session_id"
    const val EXTRA_VOICE_CALLER_ID = "voice_caller_id"
    const val EXTRA_VOICE_CALL_LABEL = "voice_call_label"
    const val EXTRA_VOICE_IS_GROUP_CALL = "voice_is_group_call"

    private const val REQUEST_CODE_OPEN_VOICE_UI = 4100
    private const val REQUEST_CODE_ACCEPT_CALL = 4102
    private const val REQUEST_CODE_REJECT_CALL = 4103
    private const val REQUEST_CODE_TOGGLE_MUTE = 4104
    private const val REQUEST_CODE_HANG_UP = 4105
    private const val REQUEST_CODE_TOGGLE_SPEAKER = 4106
    private const val REQUEST_CODE_CALL_BACK_BASE = 4200

    internal data class ActiveVoiceCallNotification(
        val call: IncomingVoiceCall,
        val channelRevision: Int,
        val toneUri: String? = null,
    )

    @Volatile
    internal var activeIncomingCall: ActiveVoiceCallNotification? = null

    internal val activeMissedCalls = ConcurrentHashMap<String, ActiveVoiceCallNotification>()

    internal fun clearTrackedNotificationsForTest() {
        activeIncomingCall = null
        activeMissedCalls.clear()
    }

    fun openVoiceUiIntent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION_OPEN_VOICE_UI
        putExtra(EXTRA_OPEN_VOICE_UI, true)
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    fun openVoiceUiPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_CODE_OPEN_VOICE_UI,
        openVoiceUiIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun acceptIncomingCallPendingIntent(
        context: Context,
        callId: String,
    ): PendingIntent {
        val normalizedCallId = callId.trim()
        require(normalizedCallId.isNotEmpty()) { "callId must not be blank" }
        val intent = Intent(context, VoiceCallAcceptActivity::class.java).apply {
            action = ACTION_ACCEPT_INCOMING_CALL
            putExtra(EXTRA_CALL_ID, normalizedCallId)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_ACCEPT_CALL,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun actionBroadcastPendingIntent(
        context: Context,
        action: String,
        callId: String? = null,
    ): PendingIntent {
        val requestCode = when (action) {
            ACTION_ACCEPT_INCOMING_CALL -> REQUEST_CODE_ACCEPT_CALL
            ACTION_REJECT_INCOMING_CALL -> REQUEST_CODE_REJECT_CALL
            ACTION_TOGGLE_MUTE -> REQUEST_CODE_TOGGLE_MUTE
            ACTION_TOGGLE_SPEAKER -> REQUEST_CODE_TOGGLE_SPEAKER
            ACTION_HANG_UP -> REQUEST_CODE_HANG_UP
            else -> REQUEST_CODE_OPEN_VOICE_UI
        }
        val intent = Intent(context, VoiceCallActionReceiver::class.java).apply {
            this.action = action
            if (callId != null) putExtra(EXTRA_CALL_ID, callId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun buildIncomingChannelSettingsIntent(
        packageName: String,
        revision: Int = DEFAULT_INCOMING_CALL_CHANNEL_REVISION,
    ): Intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, incomingCallChannelId(revision))
    }

    fun buildMissedChannelSettingsIntent(
        packageName: String,
        revision: Int = DEFAULT_MISSED_CALL_CHANNEL_REVISION,
    ): Intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, missedCallChannelId(revision))
    }

    fun ensureChannels(
        context: Context,
        nm: NotificationManager,
        incomingRevision: Int? = null,
        incomingToneUri: String? = null,
        missedRevision: Int? = null,
        missedToneUri: String? = null,
        onIncomingRevisionUpdated: (Int) -> Unit = {},
        onMissedRevisionUpdated: (Int) -> Unit = {},
    ) {
        val localized = LocalizedContextProvider.wrap(context)
        val resolvedRevision = (
            incomingRevision ?: runCatching { Prefs(context).incomingVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
            ).coerceAtLeast(DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
        val resolvedToneUri = if (incomingRevision != null) {
            incomingToneUri
        } else {
            incomingToneUri ?: runCatching { Prefs(context).incomingVoiceCallRingtoneUri }.getOrNull()
        }
        val resolvedMissedRevision = (
            missedRevision ?: runCatching { Prefs(context).missedVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_MISSED_CALL_CHANNEL_REVISION)
            ).coerceAtLeast(DEFAULT_MISSED_CALL_CHANNEL_REVISION)
        val resolvedMissedToneUri = if (missedRevision != null) {
            missedToneUri
        } else {
            missedToneUri ?: runCatching { Prefs(context).missedVoiceCallToneUri }.getOrNull()
        }

        val incomingRotated = !currentIncomingCallChannelSoundMatches(context, resolvedRevision, resolvedToneUri)
        if (incomingRotated) {
            val nextRevision = resolvedRevision + 1
            val _ = runCatching { Prefs(context).incomingVoiceCallChannelRevision = nextRevision }
            val _ = rotateIncomingCallChannel(
                context = context,
                previousRevision = resolvedRevision,
                newRevision = nextRevision,
                toneUri = resolvedToneUri,
            )
            (context.applicationContext as? LinkpointApp)?.hostOrNull?.syncIncomingVoiceCallChannelRevision(nextRevision)
            onIncomingRevisionUpdated(nextRevision)
        }

        val missedRotated = !currentMissedCallChannelSoundMatches(context, resolvedMissedRevision, resolvedMissedToneUri)
        if (missedRotated) {
            val nextMissedRevision = resolvedMissedRevision + 1
            val _ = runCatching { Prefs(context).missedVoiceCallChannelRevision = nextMissedRevision }
            val _ = rotateMissedCallChannel(
                context = context,
                previousRevision = resolvedMissedRevision,
                newRevision = nextMissedRevision,
                toneUri = resolvedMissedToneUri,
            )
            (context.applicationContext as? LinkpointApp)?.hostOrNull?.syncMissedVoiceCallChannelRevision(nextMissedRevision)
            onMissedRevisionUpdated(nextMissedRevision)
        }

        val incoming = if (incomingRotated) {
            null
        } else {
            createIncomingCallChannel(
                localized = localized,
                channelId = incomingCallChannelId(resolvedRevision),
                toneUri = resolvedToneUri,
                priorChannel = null,
            )
        }
        val active = NotificationChannel(
            CHANNEL_ACTIVE_CALL,
            localized.getString(R.string.voice_active_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val missed = if (missedRotated) {
            null
        } else {
            createMissedCallChannel(
                localized = localized,
                channelId = missedCallChannelId(resolvedMissedRevision),
                toneUri = resolvedMissedToneUri,
                priorChannel = null,
            )
        }
        registerVoiceCallChannels(
            deleteLegacyChannel = { legacyId -> nm.deleteNotificationChannel(legacyId) },
            createIncomingChannel = { if (incoming != null) nm.createNotificationChannel(incoming) },
            createActiveChannel = { nm.createNotificationChannel(active) },
            createMissedChannel = { if (missed != null) nm.createNotificationChannel(missed) },
            deleteLegacyMissedChannel = { legacyId -> nm.deleteNotificationChannel(legacyId) },
        )
    }

    /**
     * Rotates the missed voice call Android `NotificationChannel` from [previousRevision] to
     * [newRevision] with [toneUri] and `USAGE_NOTIFICATION`, preserving user OS customizations
     * and deleting the superseded channel ID.
     */
    fun rotateMissedCallChannel(
        context: Context,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
    ): String {
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java)
            ?: return missedCallChannelId(newRevision)
        val priorId = missedCallChannelId(previousRevision)
        val priorChannel = runCatching {
            nm.getNotificationChannel(priorId) ?: nm.getNotificationChannel(LEGACY_CHANNEL_MISSED_CALL)
        }.getOrNull()
        val nextId = rotateMissedCallChannel(
            previousRevision = previousRevision,
            nextRevision = newRevision,
            toneUri = toneUri,
            deleteChannel = { oldId -> nm.deleteNotificationChannel(oldId) },
            createChannel = { versionedId, uri ->
                nm.createNotificationChannel(
                    createMissedCallChannel(
                        localized = localized,
                        channelId = versionedId,
                        toneUri = uri,
                        priorChannel = priorChannel,
                    ),
                )
            },
        )
        val _ = runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_MISSED_CALL) }
        return nextId
    }

    /**
     * Returns `true` when the active missed voice call `NotificationChannel` at [revision]
     * already matches the expected notification sound for [expectedToneUri] (or when OS channel
     * inspection is unavailable).
     */
    fun currentMissedCallChannelSoundMatches(
        context: Context,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return true
        val channelId = missedCallChannelId(revision)
        val existing = runCatching { nm.getNotificationChannel(channelId) }.getOrNull() ?: return true
        if (!Prefs.isSilentNotificationTone(expectedToneUri)) {
            val expectedRawUri = Prefs.normalizeNotificationToneUri(expectedToneUri)?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            if (expectedRawUri != null && existing.sound == expectedRawUri) {
                return true
            }
        }
        val expectedSound = resolveMissedCallSoundUri(context, expectedToneUri)
        return existing.sound == expectedSound
    }

    /**
     * Rotates the incoming voice call Android `NotificationChannel` from [previousRevision] to
     * [newRevision] with [toneUri] and `USAGE_NOTIFICATION_RINGTONE`, preserving user OS
     * customizations and deleting the superseded channel ID.
     */
    fun rotateIncomingCallChannel(
        context: Context,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
    ): String {
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java)
            ?: return incomingCallChannelId(newRevision)
        val priorId = incomingCallChannelId(previousRevision)
        val priorChannel = runCatching { nm.getNotificationChannel(priorId) }.getOrNull()
        return rotateIncomingCallChannel(
            previousRevision = previousRevision,
            nextRevision = newRevision,
            toneUri = toneUri,
            deleteChannel = { oldId -> nm.deleteNotificationChannel(oldId) },
            createChannel = { versionedId, uri ->
                nm.createNotificationChannel(
                    createIncomingCallChannel(
                        localized = localized,
                        channelId = versionedId,
                        toneUri = uri,
                        priorChannel = priorChannel,
                    ),
                )
            },
        )
    }

    /**
     * Returns `true` when the active incoming voice call `NotificationChannel` at [revision]
     * already matches the expected ringtone sound for [expectedToneUri] (or when OS channel
     * inspection is unavailable).
     */
    fun currentIncomingCallChannelSoundMatches(
        context: Context,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return true
        val channelId = incomingCallChannelId(revision)
        val existing = runCatching { nm.getNotificationChannel(channelId) }.getOrNull() ?: return true
        if (!Prefs.isSilentNotificationTone(expectedToneUri)) {
            val expectedRawUri = Prefs.normalizeNotificationToneUri(expectedToneUri)?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            if (expectedRawUri != null && existing.sound == expectedRawUri) {
                return true
            }
        }
        val expectedSound = resolveIncomingRingtoneSoundUri(context, expectedToneUri)
        return existing.sound == expectedSound
    }

    private fun createIncomingCallChannel(
        localized: Context,
        channelId: String,
        toneUri: String?,
        priorChannel: NotificationChannel?,
    ): NotificationChannel {
        val ringtoneAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val importance = priorChannel?.importance ?: NotificationManager.IMPORTANCE_HIGH
        return NotificationChannel(
            channelId,
            localized.getString(R.string.voice_incoming_channel),
            importance,
        ).apply {
            if (priorChannel != null) {
                val shouldVibrate = priorChannel.shouldVibrate()
                enableVibration(shouldVibrate)
                val pattern = priorChannel.vibrationPattern
                if (shouldVibrate && pattern != null && pattern.isNotEmpty()) {
                    vibrationPattern = pattern.copyOf()
                }
                lightColor = priorChannel.lightColor
                enableLights(priorChannel.shouldShowLights())
                lockscreenVisibility = priorChannel.lockscreenVisibility
                setShowBadge(priorChannel.canShowBadge())
                setBypassDnd(priorChannel.canBypassDnd())
            } else {
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            if (Prefs.isSilentNotificationTone(toneUri)) {
                setSound(null, null)
            } else {
                setSound(resolveIncomingRingtoneSoundUri(localized, toneUri), ringtoneAudioAttributes)
            }
        }
    }

    internal fun resolveIncomingRingtoneSoundUri(
        context: Context,
        toneUri: String?,
    ): Uri? {
        if (Prefs.isSilentNotificationTone(toneUri)) return null
        val defaultUri = runCatching {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        }.getOrNull() ?: Settings.System.DEFAULT_RINGTONE_URI
        val normalized = Prefs.normalizeNotificationToneUri(toneUri) ?: return defaultUri
        val parsed = runCatching { normalized.toUri() }.getOrNull() ?: return defaultUri
        val playable = runCatching { RingtoneManager.getRingtone(context, parsed) != null }.getOrDefault(false)
        return if (playable) parsed else defaultUri
    }

    private fun createMissedCallChannel(
        localized: Context,
        channelId: String,
        toneUri: String?,
        priorChannel: NotificationChannel?,
    ): NotificationChannel {
        val notificationAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val importance = priorChannel?.importance ?: NotificationManager.IMPORTANCE_DEFAULT
        return NotificationChannel(
            channelId,
            localized.getString(R.string.voice_missed_channel),
            importance,
        ).apply {
            if (priorChannel != null) {
                val shouldVibrate = priorChannel.shouldVibrate()
                enableVibration(shouldVibrate)
                val pattern = priorChannel.vibrationPattern
                if (shouldVibrate && pattern != null && pattern.isNotEmpty()) {
                    vibrationPattern = pattern.copyOf()
                }
                lightColor = priorChannel.lightColor
                enableLights(priorChannel.shouldShowLights())
                lockscreenVisibility = priorChannel.lockscreenVisibility
                setShowBadge(priorChannel.canShowBadge())
                setBypassDnd(priorChannel.canBypassDnd())
            } else {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            if (Prefs.isSilentNotificationTone(toneUri)) {
                setSound(null, null)
            } else {
                setSound(resolveMissedCallSoundUri(localized, toneUri), notificationAudioAttributes)
            }
        }
    }

    internal fun resolveMissedCallSoundUri(
        context: Context,
        toneUri: String?,
    ): Uri? {
        if (Prefs.isSilentNotificationTone(toneUri)) return null
        val defaultUri = runCatching {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }.getOrNull() ?: Settings.System.DEFAULT_NOTIFICATION_URI
        val normalized = Prefs.normalizeNotificationToneUri(toneUri) ?: return defaultUri
        val parsed = runCatching { normalized.toUri() }.getOrNull() ?: return defaultUri
        val playable = runCatching { RingtoneManager.getRingtone(context, parsed) != null }.getOrDefault(false)
        return if (playable) parsed else defaultUri
    }

    fun canPostNotifications(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

    fun buildIncomingCallNotification(
        context: Context,
        call: IncomingVoiceCall,
        channelRevision: Int? = null,
        onlyAlertOnce: Boolean = false,
    ): Notification {
        val localized = LocalizedContextProvider.wrap(context)
        val activeChannelId = incomingCallChannelId(
            channelRevision ?: runCatching { Prefs(context).incomingVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_INCOMING_CALL_CHANNEL_REVISION),
        )
        val text = formatIncomingCallNotificationText(
            call = call,
            incomingCallTitle = localized.getString(R.string.voice_incoming_call_title),
            incomingGroupCallTitle = localized.getString(R.string.voice_incoming_group_call_title),
        )
        val caller = Person.Builder()
            .setName(text.title)
            .setImportant(true)
            .build()
        val acceptPending = acceptIncomingCallPendingIntent(
            context = context,
            callId = call.callId,
        )
        val rejectPending = actionBroadcastPendingIntent(
            context = context,
            action = ACTION_REJECT_INCOMING_CALL,
            callId = call.callId,
        )
        val notification = NotificationCompat.Builder(localized, activeChannelId)
            .setContentTitle(text.title)
            .setContentText(text.subtitle)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(openVoiceUiPendingIntent(context))
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, rejectPending, acceptPending))
            .build()
        if (!onlyAlertOnce) {
            notification.flags = notification.flags or Notification.FLAG_INSISTENT
        }
        return notification
    }

    fun showIncomingCall(
        context: Context,
        call: IncomingVoiceCall,
        channelRevision: Int? = null,
        toneUri: String? = null,
    ): Boolean {
        if (!canPostNotifications(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val resolvedRevision = (
            channelRevision ?: runCatching { Prefs(context).incomingVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
            ).coerceAtLeast(DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
        val resolvedToneUri = if (channelRevision != null) {
            toneUri
        } else {
            toneUri ?: runCatching { Prefs(context).incomingVoiceCallRingtoneUri }.getOrNull()
        }
        var activeRevision = resolvedRevision
        ensureChannels(
            context = context,
            nm = nm,
            incomingRevision = resolvedRevision,
            incomingToneUri = resolvedToneUri,
            onIncomingRevisionUpdated = { activeRevision = it },
        )
        val posted = routeIncomingCallNotification(
            isServiceAvailable = { ViewerService.isRunning && ViewerService.activeInstance != null },
            buildCallStyle = { buildIncomingCallNotification(context, call, channelRevision = activeRevision) },
            showInService = { notification -> ViewerService.showIncomingCallNotification(notification) },
            buildFallback = { buildIncomingCallFallbackNotification(context, call, channelRevision = activeRevision) },
            postFallback = { notification ->
                nm.notify(NOTIFICATION_ID_INCOMING_CALL, notification)
                true
            },
        )
        if (posted) {
            activeIncomingCall = ActiveVoiceCallNotification(
                call = call,
                channelRevision = activeRevision,
                toneUri = resolvedToneUri,
            )
        }
        return posted
    }

    fun dismissIncomingCall(context: Context) {
        activeIncomingCall = null
        val _ = ViewerService.dismissIncomingCallNotification()
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val _ = runCatching { nm.cancel(NOTIFICATION_ID_INCOMING_CALL) }
    }

    /**
     * Builds a `NotificationCompat.CallStyle.forOngoingCall` style for an active voice call
     * so ongoing notifications stay aligned with Jetpack `core-telecom` call presentation.
     */
    fun buildOngoingCallStyle(
        callerName: CharSequence,
        hangUpPending: PendingIntent,
    ): NotificationCompat.CallStyle {
        val resolvedName = callerName.toString().trim().ifEmpty { "Voice Call" }
        val caller = Person.Builder()
            .setName(resolvedName)
            .setImportant(true)
            .build()
        return NotificationCompat.CallStyle.forOngoingCall(caller, hangUpPending)
    }

    /**
     * Synchronizes incoming-call notification visibility with Telecom call state so answering,
     * rejecting, or disconnecting via Bluetooth headset, Android Auto, or Wear OS dismisses any
     * stale incoming call alert immediately.
     */
    fun syncWithTelecomState(
        context: Context,
        telecomCallActive: Boolean,
        incomingCallPending: Boolean,
    ) {
        if (telecomCallActive || !incomingCallPending) {
            dismissIncomingCall(context)
        }
    }

    /**
     * Builds a standard high-priority incoming-call notification without `CallStyle` for use
     * when [ViewerService] is unavailable so Android 14+ does not reject the alert.
     */
    fun buildIncomingCallFallbackNotification(
        context: Context,
        call: IncomingVoiceCall,
        channelRevision: Int? = null,
        onlyAlertOnce: Boolean = false,
    ): Notification {
        val localized = LocalizedContextProvider.wrap(context)
        val activeChannelId = incomingCallChannelId(
            channelRevision ?: runCatching { Prefs(context).incomingVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_INCOMING_CALL_CHANNEL_REVISION),
        )
        val text = formatIncomingCallNotificationText(
            call = call,
            incomingCallTitle = localized.getString(R.string.voice_incoming_call_title),
            incomingGroupCallTitle = localized.getString(R.string.voice_incoming_group_call_title),
        )
        val acceptPending = acceptIncomingCallPendingIntent(
            context = context,
            callId = call.callId,
        )
        val rejectPending = actionBroadcastPendingIntent(
            context = context,
            action = ACTION_REJECT_INCOMING_CALL,
            callId = call.callId,
        )
        val notification = NotificationCompat.Builder(localized, activeChannelId)
            .setContentTitle(text.title)
            .setContentText(text.subtitle)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(openVoiceUiPendingIntent(context))
            .addAction(
                android.R.drawable.ic_menu_call,
                localized.getString(R.string.social_voice_call_accept),
                acceptPending,
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                localized.getString(R.string.social_voice_call_decline),
                rejectPending,
            )
            .build()
        if (!onlyAlertOnce) {
            notification.flags = notification.flags or Notification.FLAG_INSISTENT
        }
        return notification
    }

    internal fun routeIncomingCallNotification(
        isServiceAvailable: () -> Boolean,
        buildCallStyle: () -> Notification,
        showInService: (Notification) -> Boolean,
        buildFallback: () -> Notification,
        postFallback: (Notification) -> Boolean,
        logWarning: (String, Throwable?) -> Unit = { message, error ->
            val _ = runCatching {
                if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
            }
        },
    ): Boolean {
        if (isServiceAvailable()) {
            val hosted = runCatching {
                showInService(buildCallStyle())
            }.getOrElse { error ->
                logWarning("ViewerService incoming CallStyle promotion failed; falling back", error)
                false
            }
            if (hosted) return true
        }
        return runCatching {
            val posted = postFallback(buildFallback())
            if (!posted) {
                logWarning("Failed to post incoming call notification via ViewerService and fallback", null)
            }
            posted
        }.getOrElse { error ->
            logWarning("Failed to post incoming call notification via ViewerService and fallback", error)
            false
        }
    }

    /** Deterministic notification ID for a missed voice call keyed by session ID. */
    fun missedCallNotificationId(sessionKey: String): Int = NOTIFICATION_ID_MISSED_CALL_BASE + ((sessionKey.hashCode() and 0x7FFF) % 1000)

    /** Builds a non-exported trampoline PendingIntent that starts a return call for a missed voice call. */
    fun callBackMissedCallPendingIntent(
        context: Context,
        call: IncomingVoiceCall,
    ): PendingIntent {
        val sessionKey = call.sessionId.toString()
        val intent = Intent(context, VoiceCallAcceptActivity::class.java).apply {
            action = ACTION_CALL_BACK_MISSED_CALL
            putExtra(EXTRA_VOICE_SESSION_ID, sessionKey)
            call.callerId?.let { putExtra(EXTRA_VOICE_CALLER_ID, it.toString()) }
            putExtra(EXTRA_VOICE_CALL_LABEL, call.label)
            putExtra(EXTRA_VOICE_IS_GROUP_CALL, call.isGroupCall)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val requestCode = REQUEST_CODE_CALL_BACK_BASE + ((sessionKey.hashCode() and 0x7FFF) % 1000)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Builds a dismissible, non-ongoing missed-call notification with a Call Back action. */
    fun buildMissedCallNotification(
        context: Context,
        call: IncomingVoiceCall,
        channelRevision: Int? = null,
        onlyAlertOnce: Boolean = false,
    ): Notification {
        val localized = LocalizedContextProvider.wrap(context)
        val activeChannelId = missedCallChannelId(
            channelRevision ?: runCatching { Prefs(context).missedVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_MISSED_CALL_CHANNEL_REVISION),
        )
        val text = formatMissedCallNotificationText(
            call = call,
            missedCallTitle = localized.getString(R.string.voice_missed_call_title),
            missedGroupCallTitle = localized.getString(R.string.voice_missed_group_call_title),
        )
        return NotificationCompat.Builder(localized, activeChannelId)
            .setContentTitle(text.title)
            .setContentText(text.subtitle)
            .setSmallIcon(android.R.drawable.sym_call_missed)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(openVoiceUiPendingIntent(context))
            .addAction(
                android.R.drawable.ic_menu_call,
                localized.getString(R.string.voice_action_call_back),
                callBackMissedCallPendingIntent(context, call),
            )
            .build()
    }

    internal data class VoiceCallNotificationText(
        val title: String,
        val subtitle: String,
    )

    internal fun formatIncomingCallNotificationText(
        call: IncomingVoiceCall,
        incomingCallTitle: String,
        incomingGroupCallTitle: String,
    ): VoiceCallNotificationText {
        val displayTitle = when {
            call.isGroupCall && call.sessionName.isNotBlank() -> call.sessionName
            call.callerName.isNotBlank() && call.callerName != "—" -> call.callerName
            call.sessionName.isNotBlank() -> call.sessionName
            else -> incomingCallTitle
        }
        val subtitle = if (call.isGroupCall) {
            val caller = call.callerName.takeIf { it.isNotBlank() && it != "—" }
            if (caller != null) {
                "$incomingGroupCallTitle · $caller"
            } else {
                incomingGroupCallTitle
            }
        } else {
            incomingCallTitle
        }
        return VoiceCallNotificationText(title = displayTitle, subtitle = subtitle)
    }

    internal fun formatMissedCallNotificationText(
        call: IncomingVoiceCall,
        missedCallTitle: String,
        missedGroupCallTitle: String,
    ): VoiceCallNotificationText {
        val displayTitle = when {
            call.isGroupCall && call.sessionName.isNotBlank() -> call.sessionName
            call.callerName.isNotBlank() && call.callerName != "—" -> call.callerName
            call.sessionName.isNotBlank() -> call.sessionName
            else -> missedCallTitle
        }
        val title = if (call.isGroupCall) missedGroupCallTitle else missedCallTitle
        val contentText = if (call.isGroupCall) {
            val caller = call.callerName.takeIf { it.isNotBlank() && it != "—" }
            if (caller != null) "$displayTitle · $caller" else displayTitle
        } else {
            displayTitle
        }
        return VoiceCallNotificationText(title = title, subtitle = contentText)
    }

    /** Posts a dismissible missed-call notification when OS notifications are permitted. */
    fun showMissedCall(
        context: Context,
        call: IncomingVoiceCall,
        channelRevision: Int? = null,
        toneUri: String? = null,
    ): Boolean {
        if (!canPostNotifications(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!runCatching { nm.areNotificationsEnabled() }.getOrDefault(true)) return false
        val resolvedRevision = (
            channelRevision ?: runCatching { Prefs(context).missedVoiceCallChannelRevision }
                .getOrDefault(DEFAULT_MISSED_CALL_CHANNEL_REVISION)
            ).coerceAtLeast(DEFAULT_MISSED_CALL_CHANNEL_REVISION)
        val resolvedToneUri = if (channelRevision != null) {
            toneUri
        } else {
            toneUri ?: runCatching { Prefs(context).missedVoiceCallToneUri }.getOrNull()
        }
        var activeRevision = resolvedRevision
        ensureChannels(
            context = context,
            nm = nm,
            missedRevision = resolvedRevision,
            missedToneUri = resolvedToneUri,
            onMissedRevisionUpdated = { activeRevision = it },
        )
        val notification = buildMissedCallNotification(context, call, channelRevision = activeRevision)
        val posted = runCatching {
            nm.notify(missedCallNotificationId(call.sessionId.toString()), notification)
            true
        }.getOrDefault(false)
        if (posted) {
            activeMissedCalls[call.sessionId.toString()] = ActiveVoiceCallNotification(
                call = call,
                channelRevision = activeRevision,
                toneUri = resolvedToneUri,
            )
        }
        return posted
    }

    /** Cancels a posted missed-call notification for [sessionId]. */
    fun dismissMissedCall(context: Context, sessionId: String) {
        val _ = activeMissedCalls.remove(sessionId)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val _ = runCatching { nm.cancel(missedCallNotificationId(sessionId)) }
    }

    /**
     * Silently re-posts any currently active incoming-call or missed-call notifications using
     * [LocalizedContextProvider.wrap] with `onlyAlertOnce = true` so active alerts update to the
     * new app locale without ringing, vibrating, or popping a second heads-up banner.
     */
    fun refreshActiveNotifications(context: Context) {
        val trackedIncoming = activeIncomingCall
        val trackedMissed = activeMissedCalls.entries.toList()
        if (trackedIncoming == null && trackedMissed.isEmpty()) return
        if (!canPostNotifications(context)) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val activeIds = try {
            nm.activeNotifications?.map { it.id }?.toSet()
        } catch (_: Exception) {
            // Ignore getActiveNotifications() security or binder failures on restricted OEM ROMs.
            return
        } ?: return

        val host = (context.applicationContext as? LinkpointApp)?.hostOrNull
        if (host != null) {
            ensureChannels(
                context = context,
                nm = nm,
                incomingRevision = host.incomingVoiceCallChannelRevision.value,
                incomingToneUri = host.incomingVoiceCallRingtoneUri.value,
                missedRevision = host.missedVoiceCallChannelRevision.value,
                missedToneUri = host.missedVoiceCallToneUri.value,
            )
        } else {
            ensureChannels(context, nm)
        }

        if (trackedIncoming != null) {
            if (NOTIFICATION_ID_INCOMING_CALL !in activeIds) {
                activeIncomingCall = null
            } else {
                val _ = routeIncomingCallNotification(
                    isServiceAvailable = { ViewerService.isRunning && ViewerService.activeInstance != null },
                    buildCallStyle = {
                        buildIncomingCallNotification(
                            context = context,
                            call = trackedIncoming.call,
                            channelRevision = trackedIncoming.channelRevision,
                            onlyAlertOnce = true,
                        )
                    },
                    showInService = { notification -> ViewerService.showIncomingCallNotification(notification) },
                    buildFallback = {
                        buildIncomingCallFallbackNotification(
                            context = context,
                            call = trackedIncoming.call,
                            channelRevision = trackedIncoming.channelRevision,
                            onlyAlertOnce = true,
                        )
                    },
                    postFallback = { notification ->
                        nm.notify(NOTIFICATION_ID_INCOMING_CALL, notification)
                        true
                    },
                )
            }
        }

        for ((sessionId, missed) in trackedMissed) {
            val notifId = missedCallNotificationId(sessionId)
            if (notifId !in activeIds) {
                val _ = activeMissedCalls.remove(sessionId)
            } else {
                val notification = buildMissedCallNotification(
                    context = context,
                    call = missed.call,
                    channelRevision = missed.channelRevision,
                    onlyAlertOnce = true,
                )
                val _ = runCatching { nm.notify(notifId, notification) }
            }
        }
    }

    /** Pure parser for Call Back intent extras so callback routing is deterministically unit-testable. */
    internal fun parseCallBackRequest(
        sessionIdRaw: String?,
        callerIdRaw: String?,
        labelRaw: String?,
        isGroupCall: Boolean,
    ): MissedVoiceCallCallbackRequest? {
        val sessionId = sessionIdRaw?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: return null
        val callerId = callerIdRaw?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val label = labelRaw?.trim()?.takeIf { it.isNotEmpty() } ?: "Voice Call"
        return MissedVoiceCallCallbackRequest(
            sessionId = sessionId,
            callerId = callerId,
            label = label,
            isGroupCall = isGroupCall,
        )
    }
}

/** Parsed callback request extracted from a missed-call notification Call Back intent. */
internal data class MissedVoiceCallCallbackRequest(
    val sessionId: UUID,
    val callerId: UUID?,
    val label: String,
    val isGroupCall: Boolean,
)

/**
 * Pure-Kotlin dispatcher for voice notification action broadcasts so Accept, Reject, Mute, and
 * Hang Up flows can be verified deterministically in JVM unit tests.
 */
internal class VoiceCallActionDispatcher(
    private val onAccept: (callId: String) -> Unit,
    private val onReject: (callId: String?) -> Unit,
    private val onToggleMute: () -> Unit,
    private val onHangUp: () -> Unit,
    private val onDismissIncomingNotification: () -> Unit,
    private val onToggleSpeaker: () -> Unit = {},
) {
    fun dispatch(action: String?, callId: String?): Boolean = when (action) {
        VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL -> {
            val normalizedCallId = callId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            onDismissIncomingNotification()
            onAccept(normalizedCallId)
            true
        }

        VoiceCallNotifications.ACTION_REJECT_INCOMING_CALL -> {
            onDismissIncomingNotification()
            onReject(callId)
            true
        }

        VoiceCallNotifications.ACTION_TOGGLE_MUTE -> {
            onToggleMute()
            true
        }

        VoiceCallNotifications.ACTION_TOGGLE_SPEAKER -> {
            onToggleSpeaker()
            true
        }

        VoiceCallNotifications.ACTION_HANG_UP -> {
            onHangUp()
            true
        }

        else -> false
    }
}

/**
 * Registers the current voice call notification channels (`voice_incoming_call_v2`,
 * `voice_active_call`, and `voice_missed_call`) and deletes the retired `voice_incoming_call`
 * channel so existing installs receive the updated ringtone audio attributes.
 */
internal fun registerVoiceCallChannels(
    deleteLegacyChannel: (String) -> Unit,
    createIncomingChannel: () -> Unit,
    createActiveChannel: () -> Unit,
    createMissedChannel: () -> Unit = {},
    deleteLegacyMissedChannel: (String) -> Unit = {},
) {
    try {
        deleteLegacyChannel(VoiceCallNotifications.LEGACY_CHANNEL_INCOMING_CALL)
    } catch (_: Exception) {
        // Ignore OEM NotificationManager failures when cleaning up the retired legacy channel.
    }
    try {
        deleteLegacyMissedChannel(VoiceCallNotifications.LEGACY_CHANNEL_MISSED_CALL)
    } catch (_: Exception) {
        // Ignore OEM NotificationManager failures when cleaning up the retired legacy missed-call channel.
    }
    createIncomingChannel()
    createActiveChannel()
    createMissedChannel()
}

/**
 * Pure-Kotlin helper rotating the incoming voice call channel ID from [previousRevision] to
 * [nextRevision] with [toneUri], creating the new revision before deleting the superseded ID.
 */
internal fun rotateIncomingCallChannel(
    previousRevision: Int,
    nextRevision: Int,
    toneUri: String?,
    deleteChannel: (String) -> Unit,
    createChannel: (String, String?) -> Unit,
): String {
    val priorId = VoiceCallNotifications.incomingCallChannelId(previousRevision)
    val nextId = VoiceCallNotifications.incomingCallChannelId(nextRevision)
    createChannel(nextId, toneUri)
    if (priorId != nextId) {
        try {
            deleteChannel(priorId)
        } catch (_: Exception) {
            // Ignore OEM NotificationManager failures when deleting prior channel revision.
        }
    }
    return nextId
}

/**
 * Pure-Kotlin helper rotating the missed voice call channel ID from [previousRevision] to
 * [nextRevision] with [toneUri], creating the new revision before deleting the superseded ID.
 */
internal fun rotateMissedCallChannel(
    previousRevision: Int,
    nextRevision: Int,
    toneUri: String?,
    deleteChannel: (String) -> Unit,
    createChannel: (String, String?) -> Unit,
): String {
    val priorId = VoiceCallNotifications.missedCallChannelId(previousRevision)
    val nextId = VoiceCallNotifications.missedCallChannelId(nextRevision)
    createChannel(nextId, toneUri)
    if (priorId != nextId) {
        try {
            deleteChannel(priorId)
        } catch (_: Exception) {
            // Ignore OEM NotificationManager failures when deleting prior channel revision.
        }
    }
    return nextId
}

/**
 * Handles Accept, Reject, Mute/Unmute, and Hang Up actions tapped directly from Linkpoint's
 * incoming and active WebRTC voice call notifications.
 */
class VoiceCallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val callId = intent.getStringExtra(VoiceCallNotifications.EXTRA_CALL_ID)
        if (action == VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL && callId.isNullOrBlank()) {
            return
        }
        val app = context.applicationContext as? LinkpointApp
        val host = app?.hostOrNull
        val dispatcher = VoiceCallActionDispatcher(
            onAccept = { id -> host?.acceptIncomingVoiceCall(id) },
            onReject = { id -> host?.rejectIncomingVoiceCall(id) },
            onToggleMute = { host?.toggleVoiceMute() },
            onHangUp = { host?.hangUpVoiceCall() },
            onDismissIncomingNotification = { VoiceCallNotifications.dismissIncomingCall(context) },
            onToggleSpeaker = {
                val _ = host?.toggleVoiceSpeakerphone()
            },
        )
        val _ = dispatcher.dispatch(action, callId)
    }
}
