package app.linkpoint.viewer

import android.Manifest
import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.RegionRestartState
import app.linkpoint.core.model.TeleportSessionState
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.audio.ParcelMediaDisplayMetadata
import app.linkpoint.viewer.calendar.EventReminderNotification
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.voice.VoiceCallNotifications

/**
 * Pure snapshot of [ViewerService]'s foreground notification and service-type decision,
 * separated for deterministic JVM unit testing of Android 11+/14+ microphone FGS lifecycle.
 */
internal data class ViewerForegroundState(
    val foregroundServiceType: Int,
    val microphonePromoted: Boolean,
    val showVoiceCallActions: Boolean,
    val muteActionLabel: String?,
    val contentTitle: String,
    val contentText: String,
    val speakerActionLabel: String? = null,
)

/**
 * Clean-room runtime Wi-Fi lock controller that observes `keep_wifi_on` preference updates
 * while the foreground service is alive, acquiring or releasing the lock without logout.
 */
internal class WifiLockController(
    private val isKeepWifiOn: () -> Boolean,
    private val registerListener: (SharedPreferences.OnSharedPreferenceChangeListener) -> Unit,
    private val unregisterListener: (SharedPreferences.OnSharedPreferenceChangeListener) -> Unit,
    private val acquireLock: () -> WifiLockHandle?,
) {
    private var lock: WifiLockHandle? = null
    private var started = false

    // Strong reference required because Android SharedPreferences stores listeners weakly.
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_KEEP_WIFI_ON || key == null) {
            sync()
        }
    }

    val isLockHeld: Boolean
        get() = lock?.isHeld == true

    fun start() {
        if (!started) {
            registerListener(prefListener)
            started = true
        }
        sync()
    }

    fun sync() {
        val want = isKeepWifiOn()
        if (want) {
            val handle = lock ?: acquireLock()?.also { lock = it }
            if (handle != null && !handle.isHeld) {
                val _ = runCatching { handle.acquire() }
            }
        } else {
            releaseLock()
        }
    }

    fun stop() {
        if (started) {
            val _ = runCatching { unregisterListener(prefListener) }
            started = false
        }
        releaseLock()
    }

    private fun releaseLock() {
        lock?.let { handle ->
            if (handle.isHeld) {
                val _ = runCatching { handle.release() }
            }
        }
        lock = null
    }
}

/**
 * Keeps the process (and so the UDP circuit, instant messages, parcel music/media streams, and
 * optional WebRTC voice call) alive while the resident is logged in or automatically reconnecting.
 *
 * Uses `remoteMessaging` on API 34+ (and `0` on API 26–33) so long background sessions do not hit
 * Android 15's 6-hour `dataSync` timeout. Optionally promotes `mediaPlayback` while music/media is
 * playing and `microphone` only while a live voice session is active, `RECORD_AUDIO` is granted,
 * and the app is foreground-eligible.
 *
 * Returns `START_NOT_STICKY` so OS process death does not restart an orphaned service or hold a
 * Wi-Fi lock without an active session. Ongoing status and voice/media updates use
 * [NotificationManager.notify] in place when backgrounded instead of calling
 * `startForegroundService` from the background, switching to active-call controls (Mute/Unmute &
 * Hang Up) while voice is live. Explicit logout or the Disconnect notification action stops the
 * service cleanly.
 */
open class ViewerService : Service() {
    private var prefs: Prefs? = null
    private var wifiLockController: WifiLockController? = null
    internal var fallbackLockManager: PowerAndWifiLockManager? = null
    private var disconnectFallbackHandler: Handler? = null
    private var disconnectFallbackRunnable: Runnable? = null
    private var liveUpdateCleanupHandler: Handler? = null
    private var regionRestartExpiryRunnable: Runnable? = null
    private var eventCountdownExpiryRunnable: Runnable? = null

    @Volatile
    internal var currentFgsType: Int = 0

    @Volatile
    internal var timedOutFgsTypes: Int = 0

    @SuppressLint("InlinedApi")
    internal fun isMicrophoneTimedOut(sdkInt: Int = currentSdkInt()): Boolean = sdkInt >= Build.VERSION_CODES.R && (timedOutFgsTypes and FGS_TYPE_MICROPHONE) != 0

    @SuppressLint("InlinedApi")
    internal fun isMediaPlaybackTimedOut(): Boolean = (timedOutFgsTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0

    internal fun clearTimedOutFgsTypes() {
        timedOutFgsTypes = 0
    }

    @Volatile
    internal var incomingCallRinging: Boolean = false

    @Volatile
    internal var lastConnectionState: ConnectionState = ConnectionState.CONNECTED

    @Volatile
    internal var lastGridName: String? = null

    @Volatile
    internal var lastRegionName: String? = null

    @Volatile
    internal var lastStatusText: String = DEFAULT_STATUS

    @Volatile
    internal var lastVoiceActive: Boolean = false

    @Volatile
    internal var lastVoiceConnecting: Boolean = false

    @Volatile
    internal var lastVoiceMuted: Boolean = false

    @Volatile
    internal var lastVoiceSpeakerOn: Boolean = false

    @Volatile
    internal var lastVoiceCallLabel: String? = null

    @Volatile
    internal var lastMediaActive: Boolean = false

    @Volatile
    internal var lastNowPlaying: String? = null

    @Volatile
    internal var lastMasterMuted: Boolean = false

    @Volatile
    internal var lastSpokenReadoutActive: Boolean = false

    @Volatile
    internal var lastSpokenReadoutMuted: Boolean = false

    @Volatile
    internal var lastOnlineFriendsCount: Int = 0

    @Volatile
    internal var lastUnreadImCount: Int = 0

    @Volatile
    internal var lastPresenceStatus: PresenceStatus = PresenceStatus.ONLINE

    @Volatile
    internal var lastTeleportState: TeleportLiveUpdateState? = null

    @Volatile
    internal var lastRegionRestartState: RegionRestartLiveUpdateState? = null

    @Volatile
    internal var lastBackgroundTaskState: BackgroundTaskLiveUpdateState? = null

    @Volatile
    internal var lastEventCountdownState: EventCountdownLiveUpdateState? = null

    inner class LocalBinder : Binder() {
        fun getService(): ViewerService = this@ViewerService

        fun resolveViewerHost(): ViewerHost? = resolveHost()
    }

    private val localBinder = LocalBinder()

    override fun onBind(intent: Intent?): IBinder = localBinder

    override fun onCreate() {
        super.onCreate()
        ensureWifiLockController().start()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the task away must not log the resident out:
        // the started foreground service keeps the session and notifications alive.
        super.onTaskRemoved(rootIntent)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        logWarning("onTimeout(startId=$startId, fgsType=$fgsType, currentFgsType=$currentFgsType)")
        if (!isRunning) {
            requestStopSelf(startId)
            return
        }
        val sdkInt = currentSdkInt()
        val baseType = computeBaseForegroundServiceType(sdkInt)
        // Compute remaining active types without ever re-adding a timed-out base type.
        val remainingType = currentFgsType and fgsType.inv()
        val baseTimedOut = baseType != 0 && (fgsType and baseType) != 0
        if (fgsType == 0 || baseTimedOut || remainingType == 0) {
            stopRunningServiceForTimeout(startId, timedOutFgsTypes = fgsType)
            return
        }
        val micTimedOut = sdkInt >= Build.VERSION_CODES.R && (fgsType and FGS_TYPE_MICROPHONE) != 0
        val mediaTimedOut = (fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0
        timedOutFgsTypes = timedOutFgsTypes or fgsType
        if (micTimedOut) {
            lastVoiceActive = false
            lastVoiceConnecting = false
            lastVoiceCallLabel = null
        }
        if (mediaTimedOut) {
            lastMediaActive = false
            lastNowPlaying = null
        }
        val wasIncomingCallRinging = incomingCallRinging
        if (wasIncomingCallRinging) {
            incomingCallRinging = false
        }
        val notification = buildNotification(
            context = this,
            statusText = lastStatusText,
            voiceActive = lastVoiceActive,
            mediaActive = lastMediaActive,
            nowPlaying = lastNowPlaying,
        )
        val promoted = applyForegroundNotification(
            notification = notification,
            requestedFgsType = remainingType,
            baseFgsType = baseType,
        )
        if (wasIncomingCallRinging) {
            cancelIncomingCallNotification()
        }
        if (!promoted) {
            stopRunningServiceForTimeout(startId, timedOutFgsTypes = fgsType)
            return
        }
        if (mediaTimedOut) {
            cancelMediaNotification()
            releaseMediaSession()
        }
        syncWifiLock()
        publishCurrentPresenceSnapshot()
        val _ = runCatching {
            invokeHostForegroundServiceTimeout(
                timedOutFgsTypes = fgsType,
                serviceStopped = false,
            )
        }.onFailure { e ->
            logWarning("Host timeout callback failed for type=$fgsType", e)
        }
    }

    private fun stopRunningServiceForTimeout(
        startId: Int,
        timedOutFgsTypes: Int = 0,
    ) {
        cancelDisconnectFallback()
        incomingCallRinging = false
        cancelIncomingCallNotification()
        cancelMediaNotification()
        releaseMediaSession()
        lastVoiceActive = false
        lastVoiceConnecting = false
        lastVoiceCallLabel = null
        lastMediaActive = false
        lastNowPlaying = null
        this.timedOutFgsTypes = 0
        isRunning = false
        if (activeInstance === this) {
            activeInstance = null
        }
        currentFgsType = 0
        clearCachedLiveUpdateStates()
        val _ = runCatching {
            invokeHostForegroundServiceTimeout(
                timedOutFgsTypes = timedOutFgsTypes,
                serviceStopped = true,
            )
        }.onFailure { e ->
            logWarning("Host full-stop timeout callback failed for type=$timedOutFgsTypes", e)
        }
        stopForegroundCompat(STOP_FOREGROUND_REMOVE)
        requestStopSelf(startId)
    }

    override fun onDestroy() {
        cancelDisconnectFallback()
        incomingCallRinging = false
        cancelIncomingCallNotification()
        cancelMediaNotification()
        releaseMediaSession()
        wifiLockController?.stop()
        wifiLockController = null
        prefs = null
        timedOutFgsTypes = 0
        isRunning = false
        if (activeInstance === this) {
            activeInstance = null
        }
        currentFgsType = 0
        clearCachedLiveUpdateStates()
        publishOfflinePresence()
        releaseLocks()
        fallbackLockManager = null
        super.onDestroy()
    }

    internal fun isSessionActive(): Boolean = lastConnectionState != ConnectionState.DISCONNECTED &&
        lastConnectionState != ConnectionState.LOGGING_OUT

    private fun isAgentPaused(): Boolean = resolveHost()?.session?.isAgentPaused?.value == true

    private fun isVoiceContinuityActive(): Boolean = resolveHost()?.session?.voice?.voiceContinuityActive?.value == true ||
        lastVoiceActive ||
        lastVoiceConnecting

    private fun isReconnectActive(): Boolean = resolveHost()?.isReconnectOrLoginActive() ?: (
        lastConnectionState == ConnectionState.CONNECTING ||
            lastConnectionState == ConnectionState.RECONNECTING
        )

    private fun ensureWifiLockController(): WifiLockController {
        wifiLockController?.let { return it }
        val store = prefs ?: Prefs(this).also { prefs = it }
        return WifiLockController(
            isKeepWifiOn = {
                isSessionActive() && (
                    isVoiceContinuityActive() ||
                        (store.keepWifiOn && (!isAgentPaused() || isReconnectActive()))
                    )
            },
            registerListener = { store.registerOnSharedPreferenceChangeListener(it) },
            unregisterListener = { store.unregisterOnSharedPreferenceChangeListener(it) },
            acquireLock = {
                object : WifiLockHandle {
                    override val isHeld: Boolean
                        get() = resolveLockManager()?.isWifiLockHeld == true

                    override fun acquire() {
                        resolveLockManager()?.syncWifiLock(
                            keepWifiOn = store.keepWifiOn,
                            sessionActive = isSessionActive(),
                            agentPaused = isAgentPaused(),
                            voiceContinuityActive = isVoiceContinuityActive(),
                            reconnectActive = isReconnectActive(),
                        )
                    }

                    override fun release() {
                        resolveLockManager()?.syncWifiLock(
                            keepWifiOn = false,
                            sessionActive = isSessionActive(),
                            agentPaused = isAgentPaused(),
                            voiceContinuityActive = false,
                            reconnectActive = false,
                        )
                    }
                }
            },
        ).also { wifiLockController = it }
    }

    private fun resolveHost(): ViewerHost? = (application as? LinkpointApp)?.hostOrNull

    internal open fun resolveHostEffectiveConnectionState(): ConnectionState? = resolveHost()?.effectiveConnectionState()

    private fun resolveLockManager(): PowerAndWifiLockManager? {
        resolveHost()?.let { return it.powerAndWifiLocks }
        return fallbackLockManager ?: runCatching { PowerAndWifiLockManager.create(this) }
            .getOrNull()
            ?.also { fallbackLockManager = it }
    }

    internal open fun currentSdkInt(): Int = Build.VERSION.SDK_INT

    internal open fun hasRecordAudioPermission(): Boolean = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    internal open fun canPostPromotedNotifications(): Boolean = LiveUpdateNotificationSupport.canPostPromotedNotifications(this, currentSdkInt())

    internal open fun currentTimeMillis(): Long = System.currentTimeMillis()

    internal open fun scheduleLiveUpdateCleanup(delayMs: Long, action: Runnable): Runnable {
        val handler = liveUpdateCleanupHandler ?: Handler(Looper.getMainLooper()).also {
            liveUpdateCleanupHandler = it
        }
        val _ = handler.postDelayed(action, delayMs.coerceAtLeast(1L))
        return action
    }

    internal open fun cancelLiveUpdateCleanup(runnable: Runnable?) {
        if (runnable != null) {
            liveUpdateCleanupHandler?.removeCallbacks(runnable)
        }
    }

    internal fun clearCachedLiveUpdateStates() {
        cancelLiveUpdateCleanup(regionRestartExpiryRunnable)
        regionRestartExpiryRunnable = null
        cancelLiveUpdateCleanup(eventCountdownExpiryRunnable)
        eventCountdownExpiryRunnable = null
        lastTeleportState = null
        lastRegionRestartState = null
        lastBackgroundTaskState = null
        lastEventCountdownState = null
    }

    private fun scheduleRegionRestartExpiry(restartState: RegionRestartLiveUpdateState?) {
        cancelLiveUpdateCleanup(regionRestartExpiryRunnable)
        regionRestartExpiryRunnable = null
        if (restartState == null) return
        val delayMs = (restartState.restartAtMs - currentTimeMillis()).coerceAtLeast(1L)
        val capturedTargetMs = restartState.restartAtMs
        regionRestartExpiryRunnable = scheduleLiveUpdateCleanup(
            delayMs = delayMs,
            action = Runnable {
                val current = lastRegionRestartState ?: return@Runnable
                if (current.restartAtMs != capturedTargetMs) return@Runnable
                lastRegionRestartState = null
                regionRestartExpiryRunnable = null
                if (!isRunning || incomingCallRinging) return@Runnable
                val notification = buildNotification(
                    context = this,
                    statusText = lastStatusText,
                    voiceActive = lastVoiceActive,
                    mediaActive = lastMediaActive,
                    nowPlaying = lastNowPlaying,
                )
                postNotificationInPlace(notification)
            },
        )
    }

    private fun scheduleEventCountdownExpiry(eventState: EventCountdownLiveUpdateState?) {
        cancelLiveUpdateCleanup(eventCountdownExpiryRunnable)
        eventCountdownExpiryRunnable = null
        if (eventState == null) return
        val delayMs = (eventState.startTimeUtcMs - currentTimeMillis()).coerceAtLeast(1L)
        val capturedReminderId = eventState.reminderId
        val capturedTargetMs = eventState.startTimeUtcMs
        eventCountdownExpiryRunnable = scheduleLiveUpdateCleanup(
            delayMs = delayMs,
            action = Runnable {
                val current = lastEventCountdownState ?: return@Runnable
                if (current.reminderId != capturedReminderId || current.startTimeUtcMs != capturedTargetMs) {
                    return@Runnable
                }
                lastEventCountdownState = null
                eventCountdownExpiryRunnable = null
                if (!isRunning || incomingCallRinging) return@Runnable
                val notification = buildNotification(
                    context = this,
                    statusText = lastStatusText,
                    voiceActive = lastVoiceActive,
                    mediaActive = lastMediaActive,
                    nowPlaying = lastNowPlaying,
                )
                postNotificationInPlace(notification)
            },
        )
    }

    internal open fun startForegroundCompat(notification: Notification, fgsType: Int) {
        startForegroundCompat(NOTIFICATION_ID, notification, fgsType)
    }

    internal open fun startForegroundCompat(
        notificationId: Int,
        notification: Notification,
        fgsType: Int,
    ) {
        ServiceCompat.startForeground(this, notificationId, notification, fgsType)
    }

    internal open fun stopForegroundCompat(flags: Int) {
        val _ = runCatching { stopForeground(flags) }
    }

    internal open fun postNotificationInPlace(notification: Notification) {
        val nm = getSystemService(NotificationManager::class.java)
        val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
    }

    internal open fun cancelIncomingCallNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        val _ = runCatching { nm?.cancel(VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL) }
    }

    internal open fun requestStopSelf(startId: Int) {
        stopSelf(startId)
    }

    internal open fun hasLiveHost(): Boolean = resolveHost() != null

    internal open fun invokeHostLogout() {
        resolveHost()?.logout()
    }

    internal open fun invokeHostForegroundServiceTimeout(
        timedOutFgsTypes: Int,
        serviceStopped: Boolean,
    ) {
        resolveHost()?.onForegroundServiceTimeout(
            timedOutFgsTypes = timedOutFgsTypes,
            serviceStopped = serviceStopped,
        )
    }

    internal open fun releaseLocks() {
        (resolveHost()?.powerAndWifiLocks ?: fallbackLockManager)?.releaseAll()
    }

    internal open fun releaseMediaSession() {
        resolveHost()?.parcelAudio?.releaseMediaSession()
    }

    internal open fun cancelMediaNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        val _ = runCatching { nm?.cancel(MEDIA_NOTIFICATION_ID) }
    }

    internal open fun invokeMediaPlayPause() {
        resolveHost()?.parcelAudio?.togglePlayPause()
    }

    internal open fun invokeMediaStop() {
        resolveHost()?.parcelAudio?.stopFromMediaControls()
    }

    internal open fun invokeSpokenReadoutSkip() {
        resolveHost()?.spokenReadout?.skipCurrent()
    }

    internal open fun invokeSpokenReadoutToggleMute(): Boolean = resolveHost()?.spokenReadout?.toggleMuted() ?: !lastSpokenReadoutMuted

    internal open fun publishOfflinePresence() {
        val _ = SessionPresenceStore.publish(this, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
    }

    internal open fun scheduleDisconnectFallback(delayMs: Long, action: Runnable) {
        cancelDisconnectFallback()
        val handler = disconnectFallbackHandler ?: Handler(Looper.getMainLooper()).also {
            disconnectFallbackHandler = it
        }
        disconnectFallbackRunnable = action
        val _ = handler.postDelayed(action, delayMs)
    }

    internal open fun cancelDisconnectFallback() {
        disconnectFallbackRunnable?.let { pending ->
            disconnectFallbackHandler?.removeCallbacks(pending)
        }
        disconnectFallbackRunnable = null
    }

    internal open fun logWarning(message: String, error: Throwable? = null) {
        val _ = runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }

    internal open fun syncWifiLock() {
        ensureWifiLockController().sync()
    }

    internal open fun buildNotification(
        context: Context,
        statusText: String,
        voiceActive: Boolean,
        mediaActive: Boolean,
        nowPlaying: String?,
    ): Notification = createSessionNotification(
        context = context,
        statusText = statusText,
        voiceActive = voiceActive,
        mediaActive = mediaActive,
        nowPlaying = nowPlaying,
        connectionState = lastConnectionState,
        gridName = lastGridName,
        regionName = lastRegionName,
        masterMuted = lastMasterMuted,
        spokenReadoutActive = lastSpokenReadoutActive,
        spokenReadoutMuted = lastSpokenReadoutMuted,
        voiceConnecting = lastVoiceConnecting,
        voiceMuted = lastVoiceMuted,
        voiceSpeakerOn = lastVoiceSpeakerOn,
        voiceCallLabel = lastVoiceCallLabel,
        hasRecordAudioPermission = hasRecordAudioPermission(),
        sdkInt = currentSdkInt(),
        teleportState = lastTeleportState,
        regionRestartState = lastRegionRestartState,
        backgroundTaskState = lastBackgroundTaskState,
        eventCountdownState = lastEventCountdownState,
        nowMs = currentTimeMillis(),
        canPostPromoted = canPostPromotedNotifications(),
    )

    internal fun applyForegroundNotification(
        notification: Notification,
        requestedFgsType: Int,
        baseFgsType: Int,
    ): Boolean {
        val sdkInt = currentSdkInt()
        val micFlag = if (sdkInt >= Build.VERSION_CODES.R) FGS_TYPE_MICROPHONE else 0
        val micStrippedType = if (micFlag != 0 && (requestedFgsType and micFlag) != 0) {
            requestedFgsType and micFlag.inv()
        } else {
            null
        }
        try {
            val appliedType = applyForegroundServiceWithFallback(
                sdkInt = sdkInt,
                requestedFgsType = requestedFgsType,
            ) { fgsType ->
                startForegroundCompat(notification, fgsType)
            }
            if (appliedType != requestedFgsType) {
                logWarning("startForeground rejected for type=$requestedFgsType; fell back to type=$appliedType")
            }
            currentFgsType = appliedType
            return true
        } catch (e: SecurityException) {
            logWarning("startForeground rejected for type=$requestedFgsType; falling back", e)
        } catch (e: IllegalStateException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                logWarning("startForeground not allowed from background for type=$requestedFgsType", e)
            } else {
                logWarning("startForeground failed with IllegalStateException for type=$requestedFgsType", e)
            }
        }

        if (requestedFgsType != baseFgsType && micStrippedType != baseFgsType) {
            try {
                startForegroundCompat(notification, baseFgsType)
                currentFgsType = baseFgsType
                return true
            } catch (e: SecurityException) {
                logWarning("Base startForeground rejected for type=$baseFgsType; using notify fallback", e)
            } catch (e: IllegalStateException) {
                logWarning("Base startForeground failed for type=$baseFgsType; using notify fallback", e)
            }
        }

        postNotificationInPlace(notification)
        return false
    }

    private fun activeForegroundServiceType(): Int = if (currentFgsType != 0) {
        currentFgsType
    } else {
        computeBaseForegroundServiceType(currentSdkInt())
    }

    private fun restoreSessionForegroundNotification(notification: Notification): Boolean {
        val fgsType = activeForegroundServiceType()
        return try {
            startForegroundCompat(NOTIFICATION_ID, notification, fgsType)
            true
        } catch (e: SecurityException) {
            logWarning("Failed to restore session foreground notification for type=$fgsType", e)
            postNotificationInPlace(notification)
            false
        } catch (e: IllegalStateException) {
            logWarning("Failed to restore session foreground notification for type=$fgsType", e)
            postNotificationInPlace(notification)
            false
        }
    }

    internal fun showIncomingCallInInstance(notification: Notification): Boolean {
        if (!isRunning) return false
        val fgsType = activeForegroundServiceType()
        return try {
            startForegroundCompat(
                VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL,
                notification,
                fgsType,
            )
            incomingCallRinging = true
            true
        } catch (e: SecurityException) {
            logWarning("Incoming call startForeground rejected for type=$fgsType", e)
            false
        } catch (e: IllegalStateException) {
            logWarning("Incoming call startForeground failed with IllegalStateException for type=$fgsType", e)
            false
        } catch (e: IllegalArgumentException) {
            logWarning("Incoming call startForeground rejected with IllegalArgumentException for type=$fgsType", e)
            false
        }
    }

    internal fun dismissIncomingCallInInstance(): Boolean {
        if (!incomingCallRinging) return false
        incomingCallRinging = false
        if (!isRunning) {
            cancelIncomingCallNotification()
            return false
        }
        val notification = buildNotification(
            context = this,
            statusText = lastStatusText,
            voiceActive = lastVoiceActive,
            mediaActive = lastMediaActive,
            nowPlaying = lastNowPlaying,
        )
        val restored = restoreSessionForegroundNotification(notification)
        cancelIncomingCallNotification()
        return restored
    }

    private fun stopColdOrRunningService(
        startId: Int,
        ensureForegroundIfCold: Boolean = true,
    ) {
        cancelDisconnectFallback()
        incomingCallRinging = false
        cancelIncomingCallNotification()
        cancelMediaNotification()
        releaseMediaSession()
        if (!isRunning && ensureForegroundIfCold) {
            val baseType = computeBaseForegroundServiceType(currentSdkInt())
            val notification = buildNotification(
                context = this,
                statusText = lastStatusText,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
            )
            val _ = runCatching { startForegroundCompat(notification, baseType) }
                .onFailure { e ->
                    logWarning("Minimal startForeground before stop failed for type=$baseType", e)
                }
        }
        timedOutFgsTypes = 0
        isRunning = false
        if (activeInstance === this) {
            activeInstance = null
        }
        currentFgsType = 0
        clearCachedLiveUpdateStates()
        stopForegroundCompat(STOP_FOREGROUND_REMOVE)
        requestStopSelf(startId)
    }

    internal fun updateVoiceAndMediaInInstance(
        statusText: String,
        voiceActive: Boolean,
        mediaActive: Boolean,
        nowPlaying: String?,
        foregroundEligible: Boolean,
        allowBackgroundMicrophonePromotion: Boolean = false,
        masterMuted: Boolean? = null,
        voiceConnecting: Boolean = false,
        voiceMuted: Boolean = false,
        voiceSpeakerOn: Boolean = false,
        voiceCallLabel: String? = null,
    ) {
        val sdkInt = currentSdkInt()
        if (foregroundEligible) {
            timedOutFgsTypes = 0
        }
        val micBlocked = !foregroundEligible && isMicrophoneTimedOut(sdkInt)
        val mediaBlocked = !foregroundEligible && isMediaPlaybackTimedOut()
        val effectiveVoiceActive = if (micBlocked) false else voiceActive
        val effectiveVoiceConnecting = if (micBlocked) false else voiceConnecting
        val effectiveVoiceCallLabel = if (micBlocked) null else voiceCallLabel
        val effectiveMediaActive = if (mediaBlocked) false else mediaActive
        val effectiveNowPlaying = if (mediaBlocked) null else nowPlaying

        lastStatusText = statusText
        lastVoiceActive = effectiveVoiceActive
        lastVoiceConnecting = effectiveVoiceConnecting
        lastVoiceMuted = voiceMuted
        lastVoiceSpeakerOn = voiceSpeakerOn
        lastVoiceCallLabel = effectiveVoiceCallLabel
        lastMediaActive = effectiveMediaActive
        lastNowPlaying = effectiveNowPlaying
        if (masterMuted != null) {
            lastMasterMuted = masterMuted
        }
        syncWifiLock()

        if (incomingCallRinging) {
            publishCurrentPresenceSnapshot()
            return
        }

        val notification = buildNotification(
            context = this,
            statusText = statusText,
            voiceActive = effectiveVoiceActive,
            mediaActive = effectiveMediaActive,
            nowPlaying = effectiveNowPlaying,
        )

        val baseType = computeBaseForegroundServiceType(sdkInt)
        val desiredType = computeForegroundServiceType(
            sdkInt = sdkInt,
            voiceActive = effectiveVoiceActive,
            hasMicPerm = hasRecordAudioPermission(),
            mediaActive = effectiveMediaActive,
            foregroundEligible = true,
        ) and timedOutFgsTypes.inv()

        if (!foregroundEligible) {
            val targetType = if (allowBackgroundMicrophonePromotion) {
                computeBackgroundTelecomMicrophonePromotionType(
                    sdkInt = sdkInt,
                    currentFgsType = currentFgsType,
                    desiredFgsType = desiredType,
                    baseFgsType = baseType,
                )
            } else {
                computeBackgroundDemotedForegroundServiceType(
                    sdkInt = sdkInt,
                    currentFgsType = currentFgsType,
                    desiredFgsType = desiredType,
                    baseFgsType = baseType,
                )
            }
            if (targetType != null) {
                val _ = applyForegroundNotification(
                    notification = notification,
                    requestedFgsType = targetType,
                    baseFgsType = baseType,
                )
            } else {
                postNotificationInPlace(notification)
            }
            return
        }

        val _ = applyForegroundNotification(
            notification = notification,
            requestedFgsType = desiredType,
            baseFgsType = baseType,
        )
        publishCurrentPresenceSnapshot()
    }

    internal fun publishCurrentPresenceSnapshot(forceImmediate: Boolean = false) {
        val snapshot = if (isRunning && lastConnectionState == ConnectionState.CONNECTED) {
            SessionPresenceSnapshot(
                connected = true,
                regionName = lastRegionName,
                onlineFriendsCount = lastOnlineFriendsCount,
                unreadImCount = lastUnreadImCount,
                voiceActive = lastVoiceActive,
                voiceMuted = lastVoiceMuted,
                presenceStatus = lastPresenceStatus,
            )
        } else {
            SessionPresenceSnapshot.OFFLINE
        }
        val _ = SessionPresenceStore.publish(this, snapshot, forceImmediate = forceImmediate)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_MEDIA_PLAY_PAUSE) {
            if (!isRunning && !hasLiveHost()) {
                stopColdOrRunningService(startId)
                return START_NOT_STICKY
            }
            invokeMediaPlayPause()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_MEDIA_STOP) {
            if (!isRunning && !hasLiveHost()) {
                stopColdOrRunningService(startId)
                return START_NOT_STICKY
            }
            invokeMediaStop()
            cancelMediaNotification()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_SPOKEN_READOUT_SKIP) {
            if (!isRunning && !hasLiveHost()) {
                stopColdOrRunningService(startId)
                return START_NOT_STICKY
            }
            invokeSpokenReadoutSkip()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_SPOKEN_READOUT_TOGGLE_MUTE) {
            if (!isRunning && !hasLiveHost()) {
                stopColdOrRunningService(startId)
                return START_NOT_STICKY
            }
            lastSpokenReadoutMuted = invokeSpokenReadoutToggleMute()
            if (isRunning && !incomingCallRinging) {
                val notification = buildNotification(
                    context = this,
                    statusText = lastStatusText,
                    voiceActive = lastVoiceActive,
                    mediaActive = lastMediaActive,
                    nowPlaying = lastNowPlaying,
                )
                postNotificationInPlace(notification)
            }
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_DISCONNECT) {
            val wasIncomingCallRinging = incomingCallRinging
            incomingCallRinging = false
            cancelMediaNotification()
            releaseMediaSession()
            if (!hasLiveHost()) {
                publishOfflinePresence()
                releaseLocks()
                stopColdOrRunningService(startId)
                return START_NOT_STICKY
            }
            lastConnectionState = ConnectionState.LOGGING_OUT
            lastStatusText = DISCONNECTING_STATUS
            lastVoiceActive = false
            lastVoiceConnecting = false
            lastMediaActive = false
            lastNowPlaying = null
            clearCachedLiveUpdateStates()
            val notification = buildNotification(
                context = this,
                statusText = DISCONNECTING_STATUS,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
            )
            if (isRunning) {
                if (wasIncomingCallRinging) {
                    val _ = restoreSessionForegroundNotification(notification)
                    cancelIncomingCallNotification()
                } else {
                    postNotificationInPlace(notification)
                }
            } else {
                val baseType = computeBaseForegroundServiceType(currentSdkInt())
                val promoted = applyForegroundNotification(
                    notification = notification,
                    requestedFgsType = baseType,
                    baseFgsType = baseType,
                )
                if (promoted) {
                    isRunning = true
                    activeInstance = this
                }
                if (wasIncomingCallRinging) {
                    cancelIncomingCallNotification()
                }
            }
            scheduleDisconnectFallback(DISCONNECT_FALLBACK_TIMEOUT_MS) {
                logWarning("Disconnect fallback timer fired after ${DISCONNECT_FALLBACK_TIMEOUT_MS}ms; stopping service")
                publishOfflinePresence()
                releaseLocks()
                stopColdOrRunningService(startId, ensureForegroundIfCold = false)
            }
            invokeHostLogout()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_TOGGLE_MASTER_MUTE) {
            val host = resolveHost()
            val hostEffectiveState = resolveHostEffectiveConnectionState()
            val sessionActive = isRunning || (
                hostEffectiveState?.let {
                    it != ConnectionState.DISCONNECTED && it != ConnectionState.LOGGING_OUT
                } == true
                )
            if (!sessionActive) {
                stopColdOrRunningService(startId)
                return START_NOT_STICKY
            }
            host?.toggleMasterMute()
            lastMasterMuted = host?.audioSettings?.value?.masterMuted ?: !lastMasterMuted
            lastConnectionState = resolveActionToggleMuteConnectionState(
                hostEffectiveState = hostEffectiveState,
                currentState = lastConnectionState,
            )
            host?.session?.region?.value?.name?.takeIf { it.isNotBlank() }?.let { lastRegionName = it }
            val notification = buildNotification(
                context = this,
                statusText = lastStatusText,
                voiceActive = lastVoiceActive,
                mediaActive = lastMediaActive,
                nowPlaying = lastNowPlaying,
            )
            if (isRunning) {
                if (!incomingCallRinging) {
                    postNotificationInPlace(notification)
                }
            } else {
                val baseType = computeBaseForegroundServiceType(currentSdkInt())
                val promoted = applyForegroundNotification(
                    notification = notification,
                    requestedFgsType = baseType,
                    baseFgsType = baseType,
                )
                if (promoted) {
                    isRunning = true
                    activeInstance = this
                    syncWifiLock()
                } else {
                    stopColdOrRunningService(startId, ensureForegroundIfCold = false)
                }
            }
            return START_NOT_STICKY
        }

        if (!hasActiveSession(intent)) {
            stopColdOrRunningService(startId)
            return START_NOT_STICKY
        }

        cancelDisconnectFallback()
        val safeIntent = intent!!
        val host = resolveHost()
        val stateName = safeIntent.getStringExtra(EXTRA_STATE)
        val connectionState = resolveServiceStartConnectionState(
            explicitStateName = stateName,
            hostEffectiveState = resolveHostEffectiveConnectionState(),
            fallbackState = if (isRunning) lastConnectionState else ConnectionState.CONNECTED,
        )
        val gridName = safeIntent.getStringExtra(EXTRA_GRID_NAME)?.takeIf { it.isNotBlank() }
        val regionName = safeIntent.getStringExtra(EXTRA_REGION_NAME)?.takeIf { it.isNotBlank() }
            ?: host?.session?.region?.value?.name?.takeIf { it.isNotBlank() }
        val voiceActive = safeIntent.getBooleanExtra(EXTRA_VOICE_ACTIVE, false)
        val voiceConnecting = safeIntent.getBooleanExtra(EXTRA_VOICE_CONNECTING, false)
        val voiceMuted = safeIntent.getBooleanExtra(EXTRA_VOICE_MUTED, false)
        val voiceSpeakerOn = safeIntent.getBooleanExtra(EXTRA_VOICE_SPEAKER_ON, false)
        val voiceCallLabel = safeIntent.getStringExtra(EXTRA_VOICE_CALL_LABEL)?.takeIf { it.isNotBlank() }
        val mediaActive = safeIntent.getBooleanExtra(EXTRA_MEDIA_ACTIVE, false)
        val nowPlaying = safeIntent.getStringExtra(EXTRA_NOW_PLAYING)?.takeIf { it.isNotBlank() }
        val statusText = safeIntent.getStringExtra(EXTRA_STATUS)?.takeIf { it.isNotBlank() } ?: DEFAULT_STATUS
        val foregroundEligible = safeIntent.getBooleanExtra(EXTRA_FOREGROUND_ELIGIBLE, false)
        val sdkInt = currentSdkInt()
        if (foregroundEligible) {
            timedOutFgsTypes = 0
        }
        val micBlocked = !foregroundEligible && isMicrophoneTimedOut(sdkInt)
        val mediaBlocked = !foregroundEligible && isMediaPlaybackTimedOut()
        val effectiveVoiceActive = if (micBlocked) false else voiceActive
        val effectiveVoiceConnecting = if (micBlocked) false else voiceConnecting
        val effectiveVoiceCallLabel = if (micBlocked) null else voiceCallLabel
        val effectiveMediaActive = if (mediaBlocked) false else mediaActive
        val effectiveNowPlaying = if (mediaBlocked) null else nowPlaying
        val masterMuted = if (safeIntent.hasExtra(EXTRA_MASTER_MUTED)) {
            safeIntent.getBooleanExtra(EXTRA_MASTER_MUTED, false)
        } else {
            host?.audioSettings?.value?.masterMuted ?: lastMasterMuted
        }
        val spokenReadoutActive = if (safeIntent.hasExtra(EXTRA_SPOKEN_READOUT_ACTIVE)) {
            safeIntent.getBooleanExtra(EXTRA_SPOKEN_READOUT_ACTIVE, false)
        } else {
            host?.audioSettings?.value?.spokenReadoutEnabled ?: lastSpokenReadoutActive
        }
        val spokenReadoutMuted = if (safeIntent.hasExtra(EXTRA_SPOKEN_READOUT_MUTED)) {
            safeIntent.getBooleanExtra(EXTRA_SPOKEN_READOUT_MUTED, false)
        } else {
            host?.spokenReadout?.state?.value?.isMuted ?: lastSpokenReadoutMuted
        }

        lastConnectionState = connectionState
        lastGridName = gridName
        lastRegionName = regionName
        lastStatusText = statusText
        lastVoiceActive = effectiveVoiceActive
        lastVoiceConnecting = effectiveVoiceConnecting
        lastVoiceMuted = voiceMuted
        lastVoiceSpeakerOn = voiceSpeakerOn
        lastVoiceCallLabel = effectiveVoiceCallLabel
        lastMediaActive = effectiveMediaActive
        lastNowPlaying = effectiveNowPlaying
        lastMasterMuted = masterMuted
        lastSpokenReadoutActive = spokenReadoutActive
        lastSpokenReadoutMuted = spokenReadoutMuted
        host?.let { h ->
            lastOnlineFriendsCount = h.session.friends.value.count { it.online == true }
            lastUnreadImCount = h.session.chatUnreadState.value.messagesTotal
            lastPresenceStatus = h.session.presenceConfig.value.status
        }

        if (isRunning && incomingCallRinging) {
            syncWifiLock()
            publishCurrentPresenceSnapshot(forceImmediate = true)
            return START_NOT_STICKY
        }

        val notification = buildNotification(
            context = this,
            statusText = statusText,
            voiceActive = effectiveVoiceActive,
            mediaActive = effectiveMediaActive,
            nowPlaying = effectiveNowPlaying,
        )

        val baseType = computeBaseForegroundServiceType(sdkInt)
        val fgsType = computeForegroundServiceType(
            sdkInt = sdkInt,
            voiceActive = effectiveVoiceActive,
            hasMicPerm = hasRecordAudioPermission(),
            mediaActive = effectiveMediaActive,
            foregroundEligible = foregroundEligible,
        ) and timedOutFgsTypes.inv()

        val promoted = applyForegroundNotification(
            notification = notification,
            requestedFgsType = fgsType,
            baseFgsType = baseType,
        )
        if (promoted || isRunning) {
            isRunning = true
            activeInstance = this
            syncWifiLock()
            publishCurrentPresenceSnapshot(forceImmediate = true)
        } else {
            stopColdOrRunningService(startId, ensureForegroundIfCold = false)
        }
        return START_NOT_STICKY
    }

    companion object {
        const val NOTIFICATION_ID = 1
        const val MEDIA_NOTIFICATION_ID = 4
        const val ACTION_TOGGLE_MASTER_MUTE = "app.linkpoint.viewer.action.TOGGLE_MASTER_MUTE"
        const val ACTION_DISCONNECT = "app.linkpoint.viewer.action.DISCONNECT"
        const val ACTION_MEDIA_PLAY_PAUSE = "app.linkpoint.viewer.action.MEDIA_PLAY_PAUSE"
        const val ACTION_MEDIA_STOP = "app.linkpoint.viewer.action.MEDIA_STOP"
        const val ACTION_SPOKEN_READOUT_SKIP = "app.linkpoint.viewer.action.SPOKEN_READOUT_SKIP"
        const val ACTION_SPOKEN_READOUT_TOGGLE_MUTE = "app.linkpoint.viewer.action.SPOKEN_READOUT_TOGGLE_MUTE"
        const val ACTION_OPEN_REGION_RESTART_EVACUATION = "app.linkpoint.viewer.action.OPEN_REGION_RESTART_EVACUATION"
        const val EXTRA_OPEN_REGION_RESTART_EVACUATION = "open_region_restart_evacuation"
        const val EXTRA_ACTIVE_SESSION = "active_session"
        const val EXTRA_STATE = "connection_state"
        const val EXTRA_GRID_NAME = "grid_name"
        const val EXTRA_REGION_NAME = "region_name"
        const val EXTRA_VOICE_ACTIVE = "voice_active"
        const val EXTRA_VOICE_CONNECTING = "voice_connecting"
        const val EXTRA_VOICE_MUTED = "voice_muted"
        const val EXTRA_VOICE_SPEAKER_ON = "voice_speaker_on"
        const val EXTRA_VOICE_CALL_LABEL = "voice_call_label"
        const val EXTRA_MEDIA_ACTIVE = "media_active"
        const val EXTRA_NOW_PLAYING = "now_playing"
        const val EXTRA_STATUS = "status"
        const val EXTRA_FOREGROUND_ELIGIBLE = "foreground_eligible"
        const val EXTRA_MASTER_MUTED = "master_muted"
        const val EXTRA_SPOKEN_READOUT_ACTIVE = "spoken_readout_active"
        const val EXTRA_SPOKEN_READOUT_MUTED = "spoken_readout_muted"
        internal const val DEFAULT_STATUS = "Connected"
        internal const val DISCONNECTING_STATUS = "Disconnecting…"
        internal const val DISCONNECT_FALLBACK_TIMEOUT_MS = 5_000L
        private const val REQUEST_CODE_TOGGLE_MUTE = 1001
        private const val REQUEST_CODE_MEDIA_PLAY_PAUSE = 1002
        private const val REQUEST_CODE_MEDIA_STOP = 1003
        private const val REQUEST_CODE_SPOKEN_READOUT_SKIP = 1004
        private const val REQUEST_CODE_SPOKEN_READOUT_TOGGLE_MUTE = 1005
        private const val REQUEST_CODE_EVACUATE = 1006
        private const val CHANNEL = "connection"
        private const val MEDIA_CHANNEL = "parcel_media"
        private const val TAG = "ViewerService"
        private const val REQ_RETURN = 10
        private const val REQ_DISCONNECT = 11

        @SuppressLint("InlinedApi")
        private const val FGS_TYPE_MICROPHONE = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE

        @Volatile
        var isRunning: Boolean = false
            internal set

        @Volatile
        internal var activeInstance: ViewerService? = null

        fun clearTimedOutTypes() {
            activeInstance?.clearTimedOutFgsTypes()
        }

        internal fun hasActiveSession(intent: Intent?): Boolean {
            if (intent == null) return false
            if (intent.getBooleanExtra(EXTRA_ACTIVE_SESSION, false)) return true
            if (!intent.getStringExtra(EXTRA_STATUS).isNullOrBlank()) return true
            val stateName = intent.getStringExtra(EXTRA_STATE)
            if (!stateName.isNullOrBlank() && stateName != ConnectionState.DISCONNECTED.name) return true
            return false
        }

        @SuppressLint("InlinedApi")
        internal fun computeBaseForegroundServiceType(sdkInt: Int): Int = if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        } else {
            0
        }

        @SuppressLint("InlinedApi")
        internal fun computeForegroundServiceType(
            sdkInt: Int,
            voiceActive: Boolean,
            hasMicPerm: Boolean,
            mediaActive: Boolean,
            foregroundEligible: Boolean,
        ): Int {
            var fgsType = computeBaseForegroundServiceType(sdkInt)
            if (mediaActive && foregroundEligible) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
            if (voiceActive && hasMicPerm && foregroundEligible && sdkInt >= Build.VERSION_CODES.R) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            return fgsType
        }

        /**
         * Returns the demoted foreground service type mask when a backgrounded update drops
         * `microphone` or `mediaPlayback` from [currentFgsType] without adding any new type,
         * or `null` when the notification should be posted in place without calling `startForeground`.
         */
        @SuppressLint("InlinedApi")
        internal fun computeBackgroundDemotedForegroundServiceType(
            sdkInt: Int,
            currentFgsType: Int,
            desiredFgsType: Int,
            baseFgsType: Int,
        ): Int? {
            val demotableMask = (if (sdkInt >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            val demotedType = (currentFgsType and desiredFgsType) or baseFgsType
            val dropsRestrictedType = ((currentFgsType and demotedType.inv()) and demotableMask) != 0
            val addsNewType = (demotedType and currentFgsType.inv()) != 0
            return if (dropsRestrictedType && !addsNewType) demotedType else null
        }

        /**
         * Returns the target foreground service type mask for a background Telecom `onAnswer`
         * promotion. Preserves already-active types that remain desired and drops any
         * no-longer-desired types, while allowing only [ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE]
         * to be newly added when present in [desiredFgsType]. Never adds
         * [ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK] without foreground eligibility.
         */
        @SuppressLint("InlinedApi")
        internal fun computeBackgroundTelecomMicrophonePromotionType(
            sdkInt: Int,
            currentFgsType: Int,
            desiredFgsType: Int,
            baseFgsType: Int,
        ): Int? {
            val micFlag = if (sdkInt >= Build.VERSION_CODES.R) FGS_TYPE_MICROPHONE else 0
            val promotedMic = desiredFgsType and micFlag
            val keptExisting = currentFgsType and desiredFgsType
            val targetType = keptExisting or baseFgsType or promotedMic
            val addsMic = (promotedMic and currentFgsType.inv()) != 0
            return if (addsMic) {
                targetType
            } else {
                computeBackgroundDemotedForegroundServiceType(
                    sdkInt = sdkInt,
                    currentFgsType = currentFgsType,
                    desiredFgsType = desiredFgsType,
                    baseFgsType = baseFgsType,
                )
            }
        }

        internal fun applyForegroundServiceWithFallback(
            sdkInt: Int,
            requestedFgsType: Int,
            startForeground: (Int) -> Unit,
        ): Int = try {
            startForeground(requestedFgsType)
            requestedFgsType
        } catch (e: RuntimeException) {
            if (e !is SecurityException && e !is IllegalStateException) {
                throw e
            }
            val micFlag = if (sdkInt >= Build.VERSION_CODES.R) {
                FGS_TYPE_MICROPHONE
            } else {
                0
            }
            if (micFlag != 0 && (requestedFgsType and micFlag) != 0) {
                val fallbackType = requestedFgsType and micFlag.inv()
                startForeground(fallbackType)
                fallbackType
            } else {
                throw e
            }
        }

        internal fun resolveForegroundServiceType(
            sdkInt: Int,
            voiceActive: Boolean,
            mediaActive: Boolean,
            hasRecordAudioPermission: Boolean,
        ): Int = computeForegroundServiceType(
            sdkInt = sdkInt,
            voiceActive = voiceActive,
            hasMicPerm = hasRecordAudioPermission,
            mediaActive = mediaActive,
            foregroundEligible = true,
        )

        internal fun computeForegroundState(
            sdkInt: Int,
            voiceActive: Boolean,
            voiceConnecting: Boolean,
            voiceMuted: Boolean,
            voiceCallLabel: String?,
            mediaActive: Boolean,
            nowPlaying: String?,
            statusText: String?,
            hasRecordAudioPermission: Boolean,
            defaultServiceTitle: String = "Linkpoint is connected",
            defaultVoiceTitle: String = "Voice call active",
            connectingText: String = "Connecting…",
            connectedText: String = "Connected",
            mutedText: String = "Muted",
            listenOnlyText: String = "Listen-only",
            muteActionLabel: String = "Mute",
            unmuteActionLabel: String = "Unmute",
            musicPlayingText: String = "Music playing",
            voiceSpeakerOn: Boolean = false,
            speakerActionLabel: String = "Speaker",
            earpieceActionLabel: String = "Earpiece",
        ): ViewerForegroundState {
            val fgsType = resolveForegroundServiceType(
                sdkInt = sdkInt,
                voiceActive = voiceActive,
                mediaActive = mediaActive,
                hasRecordAudioPermission = hasRecordAudioPermission,
            )
            val micPromoted = sdkInt >= Build.VERSION_CODES.R &&
                (fgsType and FGS_TYPE_MICROPHONE) != 0
            if (voiceActive) {
                val title = voiceCallLabel?.takeIf { it.isNotBlank() } ?: defaultVoiceTitle
                val parts = buildList {
                    add(if (voiceConnecting) connectingText else connectedText)
                    if (!hasRecordAudioPermission) {
                        add(listenOnlyText)
                    } else if (voiceMuted) {
                        add(mutedText)
                    }
                    if (mediaActive) add(nowPlaying ?: musicPlayingText)
                }
                return ViewerForegroundState(
                    foregroundServiceType = fgsType,
                    microphonePromoted = micPromoted,
                    showVoiceCallActions = true,
                    muteActionLabel = if (voiceMuted) unmuteActionLabel else muteActionLabel,
                    contentTitle = title,
                    contentText = parts.joinToString(" • "),
                    speakerActionLabel = if (voiceSpeakerOn) earpieceActionLabel else speakerActionLabel,
                )
            }
            val statusParts = buildList {
                add(statusText ?: connectedText)
                if (mediaActive) add(nowPlaying ?: musicPlayingText)
            }
            return ViewerForegroundState(
                foregroundServiceType = fgsType,
                microphonePromoted = false,
                showVoiceCallActions = false,
                muteActionLabel = null,
                contentTitle = defaultServiceTitle,
                contentText = statusParts.joinToString(" • "),
                speakerActionLabel = null,
            )
        }

        internal fun formatNotificationContentText(
            statusText: String?,
            voiceActive: Boolean,
            mediaActive: Boolean,
            nowPlaying: String?,
            defaultStatusText: String = DEFAULT_STATUS,
            voiceActiveText: String = "Voice active",
            musicPlayingText: String = "Music playing",
        ): String {
            val statusParts = buildList {
                add(statusText?.takeIf { it.isNotBlank() } ?: defaultStatusText)
                if (voiceActive) add(voiceActiveText)
                if (mediaActive) add(nowPlaying?.takeIf { it.isNotBlank() } ?: musicPlayingText)
            }
            return statusParts.joinToString(" • ")
        }

        fun ensureNotificationChannel(context: Context) {
            val localized = LocalizedContextProvider.wrap(context)
            val nm = localized.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    localized.getString(R.string.service_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    MEDIA_CHANNEL,
                    localized.getString(R.string.media_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
            val host = (context.applicationContext as? LinkpointApp)?.hostOrNull
            if (host != null) {
                VoiceCallNotifications.ensureChannels(
                    context = localized,
                    nm = nm,
                    incomingRevision = host.incomingVoiceCallChannelRevision.value,
                    incomingToneUri = host.incomingVoiceCallRingtoneUri.value,
                    missedRevision = host.missedVoiceCallChannelRevision.value,
                    missedToneUri = host.missedVoiceCallToneUri.value,
                )
            } else {
                VoiceCallNotifications.ensureChannels(localized, nm)
            }
        }

        @OptIn(UnstableApi::class)
        internal fun createMediaNotification(
            context: Context,
            mediaSession: MediaSession,
            metadata: ParcelMediaDisplayMetadata,
            isPlaying: Boolean,
        ): Notification {
            val localized = LocalizedContextProvider.wrap(context)
            ensureNotificationChannel(localized)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openPending = PendingIntent.getActivity(
                context,
                REQ_RETURN,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val playPauseIntent = Intent(context, ViewerService::class.java).setAction(ACTION_MEDIA_PLAY_PAUSE)
            val playPausePending = PendingIntent.getService(
                context,
                REQUEST_CODE_MEDIA_PLAY_PAUSE,
                playPauseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val stopIntent = Intent(context, ViewerService::class.java).setAction(ACTION_MEDIA_STOP)
            val stopPending = PendingIntent.getService(
                context,
                REQUEST_CODE_MEDIA_STOP,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val playPauseIcon = if (isPlaying) {
                android.R.drawable.ic_media_pause
            } else {
                android.R.drawable.ic_media_play
            }
            val playPauseLabel = localized.getString(
                if (isPlaying) R.string.media_action_pause else R.string.media_action_play,
            )
            val builder = NotificationCompat.Builder(localized, MEDIA_CHANNEL)
                .setContentTitle(metadata.title)
                .setSmallIcon(if (isPlaying) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
                .setContentIntent(openPending)
                .setOngoing(isPlaying)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(playPauseIcon, playPauseLabel, playPausePending)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    localized.getString(R.string.media_action_stop),
                    stopPending,
                )
                .setStyle(
                    MediaStyleNotificationHelper.MediaStyle(mediaSession)
                        .setShowActionsInCompactView(0, 1),
                )
            metadata.artist?.takeIf { it.isNotBlank() }?.let { val _ = builder.setContentText(it) }
            metadata.subtitle?.takeIf { it.isNotBlank() }?.let { val _ = builder.setSubText(it) }
            return builder.build()
        }

        /**
         * Publishes or dismisses the dedicated parcel audio `MediaStyle` notification while
         * leaving the main [ViewerService] session notification ([NOTIFICATION_ID]) intact.
         */
        fun syncMediaNotification(
            context: Context,
            mediaSession: MediaSession?,
            metadata: ParcelMediaDisplayMetadata?,
            isPlaying: Boolean,
            masterMuted: Boolean,
        ) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (mediaSession == null || metadata == null || masterMuted || activeInstance?.isMediaPlaybackTimedOut() == true) {
                val _ = runCatching { nm.cancel(MEDIA_NOTIFICATION_ID) }
                return
            }
            val notification = createMediaNotification(
                context = context,
                mediaSession = mediaSession,
                metadata = metadata,
                isPlaying = isPlaying,
            )
            val _ = runCatching { nm.notify(MEDIA_NOTIFICATION_ID, notification) }
        }

        fun refreshActiveNotification(context: Context) {
            if (!isRunning) return
            val _ = updateNotification(context = context)
        }

        internal fun createSessionNotification(
            context: Context,
            statusText: String?,
            voiceActive: Boolean,
            mediaActive: Boolean,
            nowPlaying: String?,
            connectionState: ConnectionState = ConnectionState.CONNECTED,
            gridName: String? = null,
            regionName: String? = null,
            masterMuted: Boolean = false,
            spokenReadoutActive: Boolean = false,
            spokenReadoutMuted: Boolean = false,
            voiceConnecting: Boolean = false,
            voiceMuted: Boolean = false,
            voiceSpeakerOn: Boolean = false,
            voiceCallLabel: String? = null,
            hasRecordAudioPermission: Boolean = true,
            sdkInt: Int = Build.VERSION.SDK_INT,
            teleportState: TeleportLiveUpdateState? = null,
            regionRestartState: RegionRestartLiveUpdateState? = null,
            backgroundTaskState: BackgroundTaskLiveUpdateState? = null,
            eventCountdownState: EventCountdownLiveUpdateState? = null,
            nowMs: Long = System.currentTimeMillis(),
            canPostPromoted: Boolean = LiveUpdateNotificationSupport.canPostPromotedNotifications(context, sdkInt),
        ): Notification {
            val localized = LocalizedContextProvider.wrap(context)
            ensureNotificationChannel(localized)
            val liveUpdateSpec = LiveUpdateNotificationSupport.resolveSpec(
                context = localized,
                sdkInt = sdkInt,
                canPostPromoted = canPostPromoted,
                voiceActive = voiceActive,
                voiceConnecting = voiceConnecting,
                voiceMuted = voiceMuted,
                hasRecordAudioPermission = hasRecordAudioPermission,
                teleportState = teleportState,
                regionRestartState = regionRestartState,
                backgroundTaskState = backgroundTaskState,
                eventCountdownState = eventCountdownState,
                nowMs = nowMs,
            )
            if (voiceActive) {
                val state = computeForegroundState(
                    sdkInt = sdkInt,
                    voiceActive = true,
                    voiceConnecting = voiceConnecting,
                    voiceMuted = voiceMuted,
                    voiceCallLabel = voiceCallLabel,
                    mediaActive = mediaActive,
                    nowPlaying = nowPlaying,
                    statusText = statusText,
                    hasRecordAudioPermission = hasRecordAudioPermission,
                    defaultServiceTitle = localized.getString(R.string.service_title),
                    defaultVoiceTitle = localized.getString(R.string.voice_active_call_default_title),
                    connectingText = localized.getString(R.string.voice_status_connecting),
                    connectedText = localized.getString(R.string.voice_status_connected),
                    mutedText = localized.getString(R.string.voice_status_muted),
                    listenOnlyText = localized.getString(R.string.voice_status_listen_only),
                    muteActionLabel = localized.getString(R.string.voice_action_mute),
                    unmuteActionLabel = localized.getString(R.string.voice_action_unmute),
                    musicPlayingText = localized.getString(R.string.service_status_music_playing),
                    voiceSpeakerOn = voiceSpeakerOn,
                    speakerActionLabel = localized.getString(R.string.voice_action_speaker),
                    earpieceActionLabel = localized.getString(R.string.voice_action_earpiece),
                )
                val hangUpPending = VoiceCallNotifications.actionBroadcastPendingIntent(context, VoiceCallNotifications.ACTION_HANG_UP)
                val builder = NotificationCompat.Builder(localized, VoiceCallNotifications.CHANNEL_ACTIVE_CALL)
                    .setContentTitle(state.contentTitle)
                    .setContentText(state.contentText)
                    .setSmallIcon(android.R.drawable.stat_sys_headset)
                    .setContentIntent(VoiceCallNotifications.openVoiceUiPendingIntent(context))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setStyle(
                        VoiceCallNotifications.buildOngoingCallStyle(
                            callerName = state.contentTitle,
                            hangUpPending = hangUpPending,
                        ),
                    )
                    .addAction(
                        if (voiceMuted) android.R.drawable.ic_lock_silent_mode_off else android.R.drawable.ic_lock_silent_mode,
                        state.muteActionLabel ?: localized.getString(R.string.voice_action_mute),
                        VoiceCallNotifications.actionBroadcastPendingIntent(context, VoiceCallNotifications.ACTION_TOGGLE_MUTE),
                    )
                    .addAction(
                        if (voiceSpeakerOn) android.R.drawable.stat_sys_headset else android.R.drawable.stat_sys_speakerphone,
                        state.speakerActionLabel ?: localized.getString(R.string.voice_action_speaker),
                        VoiceCallNotifications.actionBroadcastPendingIntent(context, VoiceCallNotifications.ACTION_TOGGLE_SPEAKER),
                    )
                LiveUpdateNotificationSupport.applyLiveUpdate(builder, liveUpdateSpec)
                return builder.build()
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val toggleMuteIntent = Intent(context, ViewerService::class.java).setAction(ACTION_TOGGLE_MASTER_MUTE)
            val toggleMutePi = PendingIntent.getService(
                context,
                REQUEST_CODE_TOGGLE_MUTE,
                toggleMuteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val muteActionIcon = if (masterMuted) {
                android.R.drawable.ic_lock_silent_mode_off
            } else {
                android.R.drawable.ic_lock_silent_mode
            }
            val muteActionLabel = localized.getString(
                if (masterMuted) R.string.service_action_unmute_audio else R.string.service_action_mute_audio,
            )
            val openPending = PendingIntent.getActivity(
                context,
                REQ_RETURN,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val disconnectIntent = Intent(context, ViewerService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            val disconnectPending = PendingIntent.getService(
                context,
                REQ_DISCONNECT,
                disconnectIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val statusOverride = statusText?.takeIf {
                it.isNotBlank() && it != DEFAULT_STATUS && it != DISCONNECTING_STATUS
            }
            val connStrings = ConnectionNotificationStrings.fromContext(localized)
            val info = ConnectionNotificationInfo(
                connectionState = connectionState,
                gridName = gridName,
                regionName = regionName,
                voiceActive = false,
                mediaActive = mediaActive,
                nowPlaying = nowPlaying,
                statusOverride = statusOverride,
                masterMuted = masterMuted,
            )
            val contentText = when (val payload = liveUpdateSpec.payload) {
                is LiveUpdatePayload.RegionRestart -> payload.state.formatContentText(localized)

                is LiveUpdatePayload.Teleport -> payload.state.formatContentText(localized)

                is LiveUpdatePayload.BackgroundTask -> payload.state.formatContentText(localized)

                is LiveUpdatePayload.EventCountdown -> payload.state.formatContentText(localized)

                is LiveUpdatePayload.Voice, null -> teleportState?.formatContentText(localized)
                    ?: info.formatContentText(connStrings)
            }
            val builder = NotificationCompat.Builder(localized, CHANNEL)
                .setContentTitle(info.formatTitle(connStrings))
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
            when (val payload = liveUpdateSpec.payload) {
                is LiveUpdatePayload.RegionRestart -> {
                    val evacuateIntent = Intent(context, MainActivity::class.java).apply {
                        action = ACTION_OPEN_REGION_RESTART_EVACUATION
                        putExtra(EXTRA_OPEN_REGION_RESTART_EVACUATION, true)
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    val evacuatePending = PendingIntent.getActivity(
                        context,
                        REQUEST_CODE_EVACUATE,
                        evacuateIntent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    val _ = builder
                        .addAction(
                            android.R.drawable.ic_menu_directions,
                            localized.getString(R.string.service_action_evacuate),
                            evacuatePending,
                        )
                        .addAction(
                            android.R.drawable.ic_menu_view,
                            localized.getString(R.string.service_action_return),
                            openPending,
                        )
                        .addAction(
                            android.R.drawable.ic_menu_close_clear_cancel,
                            localized.getString(R.string.service_action_disconnect),
                            disconnectPending,
                        )
                }

                is LiveUpdatePayload.EventCountdown -> {
                    val teleportNowPending = EventReminderNotification.buildTeleportNowPendingIntent(
                        context = context,
                        reminder = payload.state.toScheduledReminder(nowMs),
                    )
                    val _ = builder
                        .addAction(
                            android.R.drawable.ic_menu_directions,
                            localized.getString(R.string.event_reminder_action_teleport_now),
                            teleportNowPending,
                        )
                        .addAction(
                            android.R.drawable.ic_menu_view,
                            localized.getString(R.string.service_action_return),
                            openPending,
                        )
                        .addAction(
                            android.R.drawable.ic_menu_close_clear_cancel,
                            localized.getString(R.string.service_action_disconnect),
                            disconnectPending,
                        )
                }

                else -> {
                    if (spokenReadoutActive) {
                        val skipReadoutIntent = Intent(context, ViewerService::class.java).setAction(ACTION_SPOKEN_READOUT_SKIP)
                        val skipReadoutPi = PendingIntent.getService(
                            context,
                            REQUEST_CODE_SPOKEN_READOUT_SKIP,
                            skipReadoutIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        val toggleReadoutMuteIntent = Intent(context, ViewerService::class.java).setAction(ACTION_SPOKEN_READOUT_TOGGLE_MUTE)
                        val toggleReadoutMutePi = PendingIntent.getService(
                            context,
                            REQUEST_CODE_SPOKEN_READOUT_TOGGLE_MUTE,
                            toggleReadoutMuteIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        val readoutMuteIcon = if (spokenReadoutMuted) {
                            android.R.drawable.ic_lock_silent_mode_off
                        } else {
                            android.R.drawable.ic_lock_silent_mode
                        }
                        val readoutMuteLabel = localized.getString(
                            if (spokenReadoutMuted) R.string.service_action_unmute_readout else R.string.service_action_mute_readout,
                        )
                        val _ = builder
                            .addAction(
                                android.R.drawable.ic_media_next,
                                localized.getString(R.string.service_action_skip_readout),
                                skipReadoutPi,
                            )
                            .addAction(readoutMuteIcon, readoutMuteLabel, toggleReadoutMutePi)
                            .addAction(
                                android.R.drawable.ic_menu_close_clear_cancel,
                                localized.getString(R.string.service_action_disconnect),
                                disconnectPending,
                            )
                    } else {
                        val _ = builder
                            .addAction(muteActionIcon, muteActionLabel, toggleMutePi)
                            .addAction(
                                android.R.drawable.ic_menu_view,
                                localized.getString(R.string.service_action_return),
                                openPending,
                            )
                            .addAction(
                                android.R.drawable.ic_menu_close_clear_cancel,
                                localized.getString(R.string.service_action_disconnect),
                                disconnectPending,
                            )
                    }
                }
            }
            LiveUpdateNotificationSupport.applyLiveUpdate(builder, liveUpdateSpec)
            return builder.build()
        }

        /**
         * Updates the ongoing foreground service notification in place using
         * [NotificationManager.notify], avoiding `startForegroundService` calls from the background.
         * Returns `true` if the service is active and the update was dispatched.
         */
        fun updateNotification(
            context: Context,
            statusText: String? = null,
            voiceActive: Boolean? = null,
            mediaActive: Boolean? = null,
            nowPlaying: String? = null,
            connectionState: ConnectionState? = null,
            gridName: String? = null,
            regionName: String? = null,
            masterMuted: Boolean? = null,
            voiceConnecting: Boolean? = null,
            voiceMuted: Boolean? = null,
            voiceSpeakerOn: Boolean? = null,
            voiceCallLabel: String? = null,
            clearStatusText: Boolean = false,
            clearNowPlaying: Boolean = false,
            clearVoiceCallLabel: Boolean = false,
        ): Boolean {
            if (!isRunning) return false
            val instance = activeInstance
            val resolvedStatus = when {
                clearStatusText -> DEFAULT_STATUS
                statusText != null -> statusText.takeIf { it.isNotBlank() } ?: DEFAULT_STATUS
                else -> instance?.lastStatusText ?: DEFAULT_STATUS
            }
            val resolvedVoice = voiceActive ?: instance?.lastVoiceActive ?: false
            val resolvedVoiceConnecting = voiceConnecting ?: instance?.lastVoiceConnecting ?: false
            val resolvedVoiceMuted = voiceMuted ?: instance?.lastVoiceMuted ?: false
            val resolvedVoiceSpeakerOn = voiceSpeakerOn ?: instance?.lastVoiceSpeakerOn ?: false
            val resolvedVoiceCallLabel = when {
                clearVoiceCallLabel -> null
                voiceCallLabel != null -> voiceCallLabel.takeIf { it.isNotBlank() }
                else -> instance?.lastVoiceCallLabel
            }
            val resolvedMedia = mediaActive ?: instance?.lastMediaActive ?: false
            val resolvedNowPlaying = when {
                clearNowPlaying -> null
                nowPlaying != null -> nowPlaying.takeIf { it.isNotBlank() }
                else -> instance?.lastNowPlaying
            }
            val resolvedState = connectionState ?: instance?.lastConnectionState ?: ConnectionState.CONNECTED
            val resolvedGrid = gridName?.takeIf { it.isNotBlank() } ?: instance?.lastGridName
            val resolvedRegion = regionName?.takeIf { it.isNotBlank() } ?: instance?.lastRegionName
            val resolvedMasterMuted = masterMuted ?: instance?.lastMasterMuted ?: false

            if (instance != null) {
                val micBlocked = instance.isMicrophoneTimedOut()
                val mediaBlocked = instance.isMediaPlaybackTimedOut()
                val effectiveVoice = if (micBlocked) false else resolvedVoice
                val effectiveVoiceConnecting = if (micBlocked) false else resolvedVoiceConnecting
                val effectiveVoiceCallLabel = if (micBlocked) null else resolvedVoiceCallLabel
                val effectiveMedia = if (mediaBlocked) false else resolvedMedia
                val effectiveNowPlaying = if (mediaBlocked) null else resolvedNowPlaying

                instance.lastConnectionState = resolvedState
                instance.lastGridName = resolvedGrid
                instance.lastRegionName = resolvedRegion
                if (resolvedState == ConnectionState.DISCONNECTED || resolvedState == ConnectionState.LOGGING_OUT) {
                    instance.clearCachedLiveUpdateStates()
                } else {
                    val activeRestart = instance.lastRegionRestartState
                    if (activeRestart != null &&
                        !resolvedRegion.isNullOrBlank() &&
                        activeRestart.regionName.isNotBlank() &&
                        !activeRestart.regionName.equals(resolvedRegion, ignoreCase = true)
                    ) {
                        instance.lastRegionRestartState = null
                        instance.scheduleRegionRestartExpiry(null)
                    }
                }
                instance.lastStatusText = resolvedStatus
                instance.lastVoiceActive = effectiveVoice
                instance.lastVoiceConnecting = effectiveVoiceConnecting
                instance.lastVoiceMuted = resolvedVoiceMuted
                instance.lastVoiceSpeakerOn = resolvedVoiceSpeakerOn
                instance.lastVoiceCallLabel = effectiveVoiceCallLabel
                instance.lastMediaActive = effectiveMedia
                instance.lastNowPlaying = effectiveNowPlaying
                instance.lastMasterMuted = resolvedMasterMuted
                instance.syncWifiLock()
                if (instance.incomingCallRinging) {
                    instance.publishCurrentPresenceSnapshot()
                    return true
                }
                val notification = instance.buildNotification(
                    context = instance,
                    statusText = resolvedStatus,
                    voiceActive = effectiveVoice,
                    mediaActive = effectiveMedia,
                    nowPlaying = effectiveNowPlaying,
                )
                instance.postNotificationInPlace(notification)
                instance.publishCurrentPresenceSnapshot()
                return true
            }

            val notification = createSessionNotification(
                context = context,
                statusText = resolvedStatus,
                voiceActive = resolvedVoice,
                mediaActive = resolvedMedia,
                nowPlaying = resolvedNowPlaying,
                connectionState = resolvedState,
                gridName = resolvedGrid,
                regionName = resolvedRegion,
                masterMuted = resolvedMasterMuted,
                voiceConnecting = resolvedVoiceConnecting,
                voiceMuted = resolvedVoiceMuted,
                voiceSpeakerOn = resolvedVoiceSpeakerOn,
                voiceCallLabel = resolvedVoiceCallLabel,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
            return true
        }

        /**
         * Synchronizes commute spoken readout notification actions (Skip / Mute Readout) with the
         * running [ViewerService] notification in place.
         */
        fun syncSpokenReadout(
            context: Context,
            active: Boolean,
            muted: Boolean,
        ): Boolean {
            if (!isRunning) return false
            val instance = activeInstance
            if (instance != null) {
                if (instance.lastSpokenReadoutActive == active && instance.lastSpokenReadoutMuted == muted) {
                    return true
                }
                instance.lastSpokenReadoutActive = active
                instance.lastSpokenReadoutMuted = muted
                if (instance.incomingCallRinging) return true
                val notification = instance.buildNotification(
                    context = instance,
                    statusText = instance.lastStatusText,
                    voiceActive = instance.lastVoiceActive,
                    mediaActive = instance.lastMediaActive,
                    nowPlaying = instance.lastNowPlaying,
                )
                instance.postNotificationInPlace(notification)
                return true
            }
            val notification = createSessionNotification(
                context = context,
                statusText = DEFAULT_STATUS,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                spokenReadoutActive = active,
                spokenReadoutMuted = muted,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
            return true
        }

        /**
         * Synchronizes cross-region teleport progress with the running [ViewerService] notification
         * so Android 16+ devices surface a Live Update progress chip during teleports and collapse
         * cleanly to the standard ongoing notification when the teleport completes or cancels.
         */
        fun syncTeleportState(
            context: Context,
            teleportSession: TeleportSessionState?,
        ): Boolean {
            if (!isRunning) return false
            val resolvedTeleport = TeleportLiveUpdateState.fromSessionState(teleportSession)
            val instance = activeInstance
            if (instance != null) {
                if (instance.lastTeleportState == resolvedTeleport) return true
                instance.lastTeleportState = resolvedTeleport
                if (instance.incomingCallRinging) return true
                val notification = instance.buildNotification(
                    context = instance,
                    statusText = instance.lastStatusText,
                    voiceActive = instance.lastVoiceActive,
                    mediaActive = instance.lastMediaActive,
                    nowPlaying = instance.lastNowPlaying,
                )
                instance.postNotificationInPlace(notification)
                return true
            }
            val notification = createSessionNotification(
                context = context,
                statusText = DEFAULT_STATUS,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                teleportState = resolvedTeleport,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
            return true
        }

        /**
         * Synchronizes active simulator region restart countdown state with the running
         * [ViewerService] notification in place without calling `startForegroundService`.
         */
        fun syncRegionRestartState(
            context: Context,
            restartState: RegionRestartState?,
        ): Boolean {
            if (!isRunning) return false
            val instance = activeInstance
            val nowMs = instance?.currentTimeMillis() ?: System.currentTimeMillis()
            val resolvedRestart = RegionRestartLiveUpdateState.fromSessionState(restartState, nowMs)
            if (instance != null) {
                if (instance.lastRegionRestartState == resolvedRestart) return true
                instance.lastRegionRestartState = resolvedRestart
                instance.scheduleRegionRestartExpiry(resolvedRestart)
                if (instance.incomingCallRinging) return true
                val notification = instance.buildNotification(
                    context = instance,
                    statusText = instance.lastStatusText,
                    voiceActive = instance.lastVoiceActive,
                    mediaActive = instance.lastMediaActive,
                    nowPlaying = instance.lastNowPlaying,
                )
                instance.postNotificationInPlace(notification)
                return true
            }
            val notification = createSessionNotification(
                context = context,
                statusText = DEFAULT_STATUS,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                regionRestartState = resolvedRestart,
                nowMs = nowMs,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
            return true
        }

        /**
         * Synchronizes background box unpack or asset upload progress with the running
         * [ViewerService] notification in place without calling `startForegroundService`.
         */
        internal fun syncBackgroundTaskProgress(
            context: Context,
            taskState: BackgroundTaskLiveUpdateState?,
        ): Boolean {
            if (!isRunning) return false
            val instance = activeInstance
            if (instance != null) {
                if (instance.lastBackgroundTaskState == taskState) return true
                instance.lastBackgroundTaskState = taskState
                if (instance.incomingCallRinging) return true
                val notification = instance.buildNotification(
                    context = instance,
                    statusText = instance.lastStatusText,
                    voiceActive = instance.lastVoiceActive,
                    mediaActive = instance.lastMediaActive,
                    nowPlaying = instance.lastNowPlaying,
                )
                instance.postNotificationInPlace(notification)
                return true
            }
            val notification = createSessionNotification(
                context = context,
                statusText = DEFAULT_STATUS,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                backgroundTaskState = taskState,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
            return true
        }

        /**
         * Synchronizes a fired RSVP event reminder countdown with the running [ViewerService]
         * notification in place without calling `startForegroundService`.
         */
        fun syncEventReminderCountdown(
            context: Context,
            reminder: ScheduledEventReminder?,
        ): Boolean {
            if (!isRunning) return false
            val instance = activeInstance
            val nowMs = instance?.currentTimeMillis() ?: System.currentTimeMillis()
            val resolvedEvent = EventCountdownLiveUpdateState.fromReminder(reminder, nowMs)
            if (instance != null) {
                if (instance.lastEventCountdownState == resolvedEvent) return true
                instance.lastEventCountdownState = resolvedEvent
                instance.scheduleEventCountdownExpiry(resolvedEvent)
                if (instance.incomingCallRinging) return true
                val notification = instance.buildNotification(
                    context = instance,
                    statusText = instance.lastStatusText,
                    voiceActive = instance.lastVoiceActive,
                    mediaActive = instance.lastMediaActive,
                    nowPlaying = instance.lastNowPlaying,
                )
                instance.postNotificationInPlace(notification)
                return true
            }
            val notification = createSessionNotification(
                context = context,
                statusText = DEFAULT_STATUS,
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                eventCountdownState = resolvedEvent,
                nowMs = nowMs,
            )
            val nm = context.getSystemService(NotificationManager::class.java)
            val _ = runCatching { nm?.notify(NOTIFICATION_ID, notification) }
            return true
        }

        /**
         * Synchronizes voice and parcel media state with the running [ViewerService].
         * When [foregroundEligible] is `true`, safely promotes/demotes foreground service types on
         * the active service instance; when backgrounded, demotes any no-longer-needed microphone
         * or media playback types on the active instance and otherwise updates the notification in
         * place via [NotificationManager.notify] without calling `startForegroundService`.
         */
        fun syncMediaAndVoice(
            context: Context,
            statusText: String? = null,
            voiceActive: Boolean,
            mediaActive: Boolean,
            nowPlaying: String?,
            foregroundEligible: Boolean,
            allowBackgroundMicrophonePromotion: Boolean = false,
            masterMuted: Boolean? = null,
            voiceConnecting: Boolean = false,
            voiceMuted: Boolean = false,
            voiceSpeakerOn: Boolean = false,
            voiceCallLabel: String? = null,
        ): Boolean {
            if (!isRunning) return false
            val instance = activeInstance
            val resolvedStatus = statusText?.takeIf { it.isNotBlank() }
                ?: instance?.lastStatusText
                ?: DEFAULT_STATUS
            val resolvedNowPlaying = nowPlaying?.takeIf { it.isNotBlank() }

            if (instance != null) {
                instance.updateVoiceAndMediaInInstance(
                    statusText = resolvedStatus,
                    voiceActive = voiceActive,
                    mediaActive = mediaActive,
                    nowPlaying = resolvedNowPlaying,
                    foregroundEligible = foregroundEligible,
                    allowBackgroundMicrophonePromotion = allowBackgroundMicrophonePromotion,
                    masterMuted = masterMuted,
                    voiceConnecting = voiceConnecting,
                    voiceMuted = voiceMuted,
                    voiceSpeakerOn = voiceSpeakerOn,
                    voiceCallLabel = voiceCallLabel,
                )
                return true
            }

            return updateNotification(
                context = context,
                statusText = resolvedStatus,
                voiceActive = voiceActive,
                mediaActive = mediaActive,
                nowPlaying = resolvedNowPlaying,
                clearNowPlaying = resolvedNowPlaying == null,
                masterMuted = masterMuted,
                voiceConnecting = voiceConnecting,
                voiceMuted = voiceMuted,
                voiceSpeakerOn = voiceSpeakerOn,
                voiceCallLabel = voiceCallLabel,
                clearVoiceCallLabel = voiceCallLabel.isNullOrBlank(),
            )
        }

        /**
         * Presents an incoming voice call `CallStyle` notification as the active foreground
         * service notification on [VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL] using
         * [currentFgsType] (never adding new restricted background FGS types). Returns `true`
         * when hosted by the running service, or `false` if the service is unavailable or rejects
         * `startForeground`.
         */
        fun showIncomingCallNotification(notification: Notification): Boolean {
            if (!isRunning) return false
            val instance = activeInstance ?: return false
            return instance.showIncomingCallInInstance(notification)
        }

        /**
         * Dismisses a hosted incoming call notification and restores the regular session
         * foreground notification on [NOTIFICATION_ID]. Returns `true` when the service restored
         * [NOTIFICATION_ID].
         */
        fun dismissIncomingCallNotification(): Boolean {
            val instance = activeInstance ?: return false
            return instance.dismissIncomingCallInInstance()
        }

        /**
         * Publishes a compact, throttled [SessionPresenceSnapshot] into [SessionPresenceStore]
         * from the active [ViewerService] state (or [SessionPresenceSnapshot.OFFLINE] when disconnected).
         */
        fun publishPresenceSnapshot(
            context: Context,
            connectionState: ConnectionState,
            regionName: String?,
            onlineFriendsCount: Int,
            unreadImCount: Int,
            voiceActive: Boolean,
            voiceMuted: Boolean,
            presenceStatus: PresenceStatus,
            forceImmediate: Boolean = false,
        ): Boolean {
            val connected = isRunning && connectionState == ConnectionState.CONNECTED
            val instance = activeInstance
            val effectiveVoice = if (instance?.isMicrophoneTimedOut() == true) false else voiceActive
            if (instance != null) {
                instance.lastConnectionState = resolveActionToggleMuteConnectionState(
                    hostEffectiveState = instance.resolveHostEffectiveConnectionState() ?: connectionState,
                    currentState = instance.lastConnectionState,
                )
                instance.lastRegionName = regionName?.takeIf { it.isNotBlank() }
                instance.lastOnlineFriendsCount = onlineFriendsCount.coerceAtLeast(0)
                instance.lastUnreadImCount = unreadImCount.coerceAtLeast(0)
                instance.lastVoiceActive = effectiveVoice
                instance.lastVoiceMuted = voiceMuted
                instance.lastPresenceStatus = presenceStatus
            }
            val snapshot = if (connected) {
                SessionPresenceSnapshot(
                    connected = true,
                    regionName = regionName,
                    onlineFriendsCount = onlineFriendsCount,
                    unreadImCount = unreadImCount,
                    voiceActive = effectiveVoice,
                    voiceMuted = voiceMuted,
                    presenceStatus = presenceStatus,
                )
            } else {
                SessionPresenceSnapshot.OFFLINE
            }
            return SessionPresenceStore.publish(context, snapshot, forceImmediate = forceImmediate)
        }
    }
}

/**
 * Resolves the [ConnectionState] to retain on [ViewerService] during `ACTION_TOGGLE_MASTER_MUTE`
 * (and presence snapshot sync) so an active service never overwrites a resolved `RECONNECTING` or
 * `CONNECTING` state with raw [ConnectionState.DISCONNECTED].
 */
internal fun resolveActionToggleMuteConnectionState(
    hostEffectiveState: ConnectionState?,
    currentState: ConnectionState,
): ConnectionState = when (hostEffectiveState) {
    null, ConnectionState.DISCONNECTED -> currentState
    else -> hostEffectiveState
}

/**
 * Resolves the [ConnectionState] for [ViewerService.onStartCommand] from `EXTRA_STATE`, falling
 * back to [hostEffectiveState] (when active/non-disconnected) and finally [fallbackState] so
 * intents without `EXTRA_STATE` preserve resolved `RECONNECTING`/`CONNECTING` states instead of
 * falling back to raw [ConnectionState.DISCONNECTED].
 */
internal fun resolveServiceStartConnectionState(
    explicitStateName: String?,
    hostEffectiveState: ConnectionState?,
    fallbackState: ConnectionState = ConnectionState.CONNECTED,
): ConnectionState {
    val explicit = explicitStateName?.let { raw ->
        ConnectionState.entries.firstOrNull { it.name == raw }
    }
    if (explicit != null) return explicit
    if (hostEffectiveState != null && hostEffectiveState != ConnectionState.DISCONNECTED) {
        return hostEffectiveState
    }
    return fallbackState
}
