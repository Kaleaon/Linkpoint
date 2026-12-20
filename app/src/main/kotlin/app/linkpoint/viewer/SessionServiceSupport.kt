package app.linkpoint.viewer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import app.linkpoint.core.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Foreground service capability flags resolved in pure Kotlin and mapped to Android
 * [android.content.pm.ServiceInfo] constants behind API-level checks in [ViewerService].
 */
enum class ForegroundServiceCapability {
    REMOTE_MESSAGING,
    DATA_SYNC,
    MEDIA_PLAYBACK,
    MICROPHONE,
}

/**
 * Resolves the required foreground service capabilities for [sdkInt].
 *
 * On Android 14+ (API 34+), [ForegroundServiceCapability.REMOTE_MESSAGING] is used as the
 * primary type for persistent Second Life / OpenSimulator chat & session connections so the
 * service is not subject to Android 15's 6-hour `dataSync` cap. Older API 29-33 devices fall
 * back to [ForegroundServiceCapability.DATA_SYNC].
 */
internal fun resolveForegroundServiceCapabilities(
    sdkInt: Int,
    voiceActive: Boolean,
    mediaActive: Boolean,
    hasRecordAudioPermission: Boolean,
): Set<ForegroundServiceCapability> {
    val result = linkedSetOf<ForegroundServiceCapability>()
    if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        result += ForegroundServiceCapability.REMOTE_MESSAGING
    } else {
        result += ForegroundServiceCapability.DATA_SYNC
    }
    if (mediaActive) {
        result += ForegroundServiceCapability.MEDIA_PLAYBACK
    }
    if (voiceActive && hasRecordAudioPermission && sdkInt >= Build.VERSION_CODES.R) {
        result += ForegroundServiceCapability.MICROPHONE
    }
    return result
}

/**
 * Localized string templates for [ConnectionNotificationInfo], keeping pure JVM formatting
 * deterministic while allowing Android callers to load values from XML resources via
 * [LocalizedContextProvider].
 */
data class ConnectionNotificationStrings(
    val appName: String = "Linkpoint",
    val connectedFallbackTitle: String = "Linkpoint is connected",
    val titleConnectedGrid: (appName: String, gridName: String) -> String = { app, grid -> "$app · $grid" },
    val titleConnectingGrid: (appName: String, gridName: String) -> String = { app, grid -> "$app · Connecting to $grid" },
    val titleConnecting: (appName: String) -> String = { app -> "$app · Connecting" },
    val titleReconnectingGrid: (appName: String, gridName: String) -> String = { app, grid -> "$app · Reconnecting ($grid)" },
    val titleReconnecting: (appName: String) -> String = { app -> "$app · Reconnecting" },
    val titleDisconnecting: (appName: String) -> String = { app -> "$app · Disconnecting" },
    val statusRegion: (regionName: String) -> String = { region -> "Region: $region" },
    val statusConnected: String = "Connected",
    val statusConnectingRegion: (regionName: String) -> String = { region -> "Connecting to $region…" },
    val statusConnectingGrid: String = "Connecting to grid…",
    val statusReconnectingRegion: (regionName: String) -> String = { region -> "Reconnecting to $region…" },
    val statusReconnecting: String = "Reconnecting…",
    val statusDisconnecting: String = "Disconnecting…",
    val statusDisconnected: String = "Disconnected",
    val statusAudioMuted: String = "World audio muted",
    val statusVoiceActive: String = "Voice active",
    val statusMusicPlaying: String = "Music playing",
) {
    companion object {
        fun fromContext(context: Context): ConnectionNotificationStrings {
            val localized = LocalizedContextProvider.wrap(context)
            return ConnectionNotificationStrings(
                appName = localized.getString(R.string.app_name),
                connectedFallbackTitle = localized.getString(R.string.service_title),
                titleConnectedGrid = { app, grid ->
                    localized.getString(R.string.service_title_connected_grid, app, grid)
                },
                titleConnectingGrid = { app, grid ->
                    localized.getString(R.string.service_title_connecting_grid, app, grid)
                },
                titleConnecting = { app ->
                    localized.getString(R.string.service_title_connecting, app)
                },
                titleReconnectingGrid = { app, grid ->
                    localized.getString(R.string.service_title_reconnecting_grid, app, grid)
                },
                titleReconnecting = { app ->
                    localized.getString(R.string.service_title_reconnecting, app)
                },
                titleDisconnecting = { app ->
                    localized.getString(R.string.service_title_disconnecting, app)
                },
                statusRegion = { region ->
                    localized.getString(R.string.service_status_region, region)
                },
                statusConnected = localized.getString(R.string.service_status_connected),
                statusConnectingRegion = { region ->
                    localized.getString(R.string.service_status_connecting_region, region)
                },
                statusConnectingGrid = localized.getString(R.string.service_status_connecting_grid),
                statusReconnectingRegion = { region ->
                    localized.getString(R.string.service_status_reconnecting_region, region)
                },
                statusReconnecting = localized.getString(R.string.service_status_reconnecting),
                statusDisconnecting = localized.getString(R.string.service_status_disconnecting),
                statusDisconnected = localized.getString(R.string.service_status_disconnected),
                statusAudioMuted = localized.getString(R.string.service_status_audio_muted),
                statusVoiceActive = localized.getString(R.string.service_status_voice_active),
                statusMusicPlaying = localized.getString(R.string.service_status_music_playing),
            )
        }
    }
}

/**
 * Lumiya `OnlineNotificationInfo`-inspired immutable model that formats the ongoing
 * foreground service notification title and status line from live grid/region state.
 */
data class ConnectionNotificationInfo(
    val connectionState: ConnectionState = ConnectionState.CONNECTED,
    val gridName: String? = null,
    val regionName: String? = null,
    val voiceActive: Boolean = false,
    val mediaActive: Boolean = false,
    val nowPlaying: String? = null,
    val statusOverride: String? = null,
    val masterMuted: Boolean = false,
) {
    fun formatTitle(
        appName: String = "Linkpoint",
        connectedFallbackTitle: String? = null,
        strings: ConnectionNotificationStrings = ConnectionNotificationStrings(
            appName = appName,
            connectedFallbackTitle = connectedFallbackTitle?.trim()?.takeIf { it.isNotBlank() }
                ?: "${appName.trim().ifBlank { "Linkpoint" }} is connected",
        ),
    ): String {
        val cleanApp = appName.trim().ifBlank { strings.appName.trim().ifBlank { "Linkpoint" } }
        val cleanGrid = gridName?.trim()?.takeIf { it.isNotBlank() }
        val fallbackConnected = connectedFallbackTitle?.trim()?.takeIf { it.isNotBlank() }
            ?: strings.connectedFallbackTitle
        return when (connectionState) {
            ConnectionState.CONNECTED -> if (cleanGrid != null) strings.titleConnectedGrid(cleanApp, cleanGrid) else fallbackConnected
            ConnectionState.CONNECTING -> if (cleanGrid != null) strings.titleConnectingGrid(cleanApp, cleanGrid) else strings.titleConnecting(cleanApp)
            ConnectionState.RECONNECTING -> if (cleanGrid != null) strings.titleReconnectingGrid(cleanApp, cleanGrid) else strings.titleReconnecting(cleanApp)
            ConnectionState.LOGGING_OUT -> strings.titleDisconnecting(cleanApp)
            ConnectionState.DISCONNECTED -> cleanApp
        }
    }

    fun formatTitle(strings: ConnectionNotificationStrings): String = formatTitle(
        appName = strings.appName,
        connectedFallbackTitle = strings.connectedFallbackTitle,
        strings = strings,
    )

    fun formatContentText(strings: ConnectionNotificationStrings = ConnectionNotificationStrings()): String {
        val cleanRegion = regionName?.trim()?.takeIf { it.isNotBlank() }
        val cleanStatus = statusOverride?.trim()?.takeIf { it.isNotBlank() }
        val cleanNowPlaying = nowPlaying?.trim()?.takeIf { it.isNotBlank() }
        val primary = cleanStatus ?: when (connectionState) {
            ConnectionState.CONNECTED -> if (cleanRegion != null) strings.statusRegion(cleanRegion) else strings.statusConnected
            ConnectionState.CONNECTING -> if (cleanRegion != null) strings.statusConnectingRegion(cleanRegion) else strings.statusConnectingGrid
            ConnectionState.RECONNECTING -> if (cleanRegion != null) strings.statusReconnectingRegion(cleanRegion) else strings.statusReconnecting
            ConnectionState.LOGGING_OUT -> strings.statusDisconnecting
            ConnectionState.DISCONNECTED -> strings.statusDisconnected
        }
        val parts = buildList {
            add(primary)
            if (masterMuted) add(strings.statusAudioMuted)
            if (voiceActive) add(strings.statusVoiceActive)
            if (mediaActive && !masterMuted) add(cleanNowPlaying ?: strings.statusMusicPlaying)
        }
        return parts.joinToString(" • ")
    }
}

/**
 * Tracks visible UI Activity count so the application-scoped session layer can accurately
 * observe foreground/background transitions without dropping the session on Activity stop,
 * pause, or configuration recreation.
 */
class SessionLifecycleTracker(
    initialVisibleCount: Int = 0,
    private val onTransition: ((inForeground: Boolean) -> Unit)? = null,
) {
    private val lock = Any()
    private val _visibleActivityCount = MutableStateFlow(initialVisibleCount.coerceAtLeast(0))
    val visibleActivityCount: StateFlow<Int> = _visibleActivityCount.asStateFlow()

    private val _inPictureInPicture = MutableStateFlow(false)
    val inPictureInPicture: StateFlow<Boolean> = _inPictureInPicture.asStateFlow()

    private val _appInForeground = MutableStateFlow(initialVisibleCount > 0)
    val appInForeground: StateFlow<Boolean> = _appInForeground.asStateFlow()

    fun onActivityStarted() {
        val transitionedTo = synchronized(lock) {
            val prevForeground = _appInForeground.value
            val next = _visibleActivityCount.value + 1
            _visibleActivityCount.value = next
            val nextForeground = next > 0 || _inPictureInPicture.value
            if (nextForeground != prevForeground) {
                _appInForeground.value = nextForeground
                nextForeground
            } else {
                null
            }
        }
        if (transitionedTo != null) {
            onTransition?.invoke(transitionedTo)
        }
    }

    fun onActivityStopped() {
        val transitionedTo = synchronized(lock) {
            val prevForeground = _appInForeground.value
            val next = (_visibleActivityCount.value - 1).coerceAtLeast(0)
            _visibleActivityCount.value = next
            val nextForeground = next > 0 || _inPictureInPicture.value
            if (nextForeground != prevForeground) {
                _appInForeground.value = nextForeground
                nextForeground
            } else {
                null
            }
        }
        if (transitionedTo != null) {
            onTransition?.invoke(transitionedTo)
        }
    }

    /**
     * Keeps the session in foreground (skipping `AgentPause`) while a Picture-in-Picture
     * 3D viewport window is visible, and resumes normal background throttling once PiP closes
     * and no UI Activity remains started.
     */
    fun setPictureInPicture(inPip: Boolean) {
        val transitionedTo = synchronized(lock) {
            val prevForeground = _appInForeground.value
            _inPictureInPicture.value = inPip
            val nextForeground = _visibleActivityCount.value > 0 || inPip
            if (nextForeground != prevForeground) {
                _appInForeground.value = nextForeground
                nextForeground
            } else {
                null
            }
        }
        if (transitionedTo != null) {
            onTransition?.invoke(transitionedTo)
        }
    }

    companion object {
        /**
         * Determines whether the foreground service and active session resources should be torn
         * down. Sessions stay alive across backgrounding, active handshakes, reconnects, and
         * scheduled auto-reconnect windows; teardown occurs only on explicit user disconnect or
         * unrecoverable disconnect when auto-reconnect will not run.
         */
        fun shouldStopService(
            state: ConnectionState,
            willAutoReconnect: Boolean,
            explicitDisconnect: Boolean,
        ): Boolean {
            if (explicitDisconnect) return true
            return state == ConnectionState.DISCONNECTED && !willAutoReconnect
        }
    }
}

/** Minimal abstraction over Android [WifiManager.WifiLock] for JVM unit testing. */
interface WifiLockHandle {
    val isHeld: Boolean
    fun acquire()
    fun release()
}

/** Minimal abstraction over Android [PowerManager.WakeLock] for JVM unit testing. */
interface WakeLockHandle {
    val isHeld: Boolean
    fun acquire(timeoutMs: Long)
    fun release()
}

/**
 * Coordinates Android `WifiLock` (bound to `keep_wifi_on` and active session state) and a
 * safely bounded-timeout `PowerManager.PARTIAL_WAKE_LOCK` scoped to reconnect windows and
 * critical background handshakes.
 */
class PowerAndWifiLockManager(
    private val wifiLockFactory: () -> WifiLockHandle?,
    private val wakeLockFactory: () -> WakeLockHandle?,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lock = Any()
    private var wifiLock: WifiLockHandle? = null
    private var wakeLock: WakeLockHandle? = null
    private var wakeLockDeadlineMs: Long = Long.MIN_VALUE
    private val activeWakeReasons = linkedMapOf<String, Int>()

    val isWifiLockHeld: Boolean
        get() = synchronized(lock) { wifiLock?.isHeld == true }

    val isWakeLockHeld: Boolean
        get() = synchronized(lock) { wakeLock?.isHeld == true }

    val activeWakeLockReasons: Set<String>
        get() = synchronized(lock) { activeWakeReasons.keys.toSet() }

    /**
     * Acquires the Wi-Fi lock iff [sessionActive] is true and either [voiceContinuityActive] is
     * active or [keepWifiOn] is enabled while the session is not idle-paused (`!agentPaused`) or
     * actively logging in / reconnecting ([reconnectActive]); otherwise releases it immediately.
     */
    fun syncWifiLock(
        keepWifiOn: Boolean,
        sessionActive: Boolean,
        agentPaused: Boolean = false,
        voiceContinuityActive: Boolean = false,
        reconnectActive: Boolean = false,
    ) {
        synchronized(lock) {
            val want = sessionActive && (voiceContinuityActive || (keepWifiOn && (!agentPaused || reconnectActive)))
            if (want) {
                val handle = wifiLock ?: runCatching { wifiLockFactory() }.getOrNull()?.also { wifiLock = it }
                if (handle != null && !handle.isHeld) {
                    val _ = runCatching { handle.acquire() }
                }
            } else {
                releaseWifiLockLocked()
            }
        }
    }

    /**
     * Acquires a bounded-timeout `PARTIAL_WAKE_LOCK` for [reason] (e.g. reconnect window or
     * background login handshake). Timeout is clamped to [MIN_WAKE_LOCK_TIMEOUT_MS]..[MAX_WAKE_LOCK_TIMEOUT_MS]
     * so the wake lock can never be held indefinitely. Overlapping acquires for the same [reason]
     * are reference-counted so releasing one caller does not drop the wake lock while another
     * caller for the same [reason] is still active, and a shorter overlapping acquire will not
     * truncate a longer active wake lock deadline.
     */
    fun acquireHandshakeWakeLock(
        reason: String,
        timeoutMs: Long = DEFAULT_WAKE_LOCK_TIMEOUT_MS,
    ) {
        val cleanReason = reason.trim().ifBlank { "handshake" }
        val boundedTimeoutMs = timeoutMs.coerceIn(MIN_WAKE_LOCK_TIMEOUT_MS, MAX_WAKE_LOCK_TIMEOUT_MS)
        synchronized(lock) {
            activeWakeReasons[cleanReason] = (activeWakeReasons[cleanReason] ?: 0) + 1
            val handle = wakeLock ?: runCatching { wakeLockFactory() }.getOrNull()?.also { wakeLock = it }
            if (handle != null) {
                val candidateDeadlineMs = clockMs() + boundedTimeoutMs
                if (!handle.isHeld || candidateDeadlineMs > wakeLockDeadlineMs) {
                    val acquired = runCatching { handle.acquire(boundedTimeoutMs) }.isSuccess
                    if (acquired) {
                        wakeLockDeadlineMs = candidateDeadlineMs
                    }
                }
            }
        }
    }

    /** Releases one reference for [reason]; releases the underlying wake lock when no reasons remain. */
    fun releaseHandshakeWakeLock(reason: String) {
        val cleanReason = reason.trim().ifBlank { "handshake" }
        synchronized(lock) {
            val count = activeWakeReasons[cleanReason] ?: 0
            if (count <= 1) {
                activeWakeReasons.remove(cleanReason)
            } else {
                activeWakeReasons[cleanReason] = count - 1
            }
            if (activeWakeReasons.isEmpty()) {
                releaseWakeLockLocked()
            }
        }
    }

    /** Runs [block] while holding a bounded-timeout wake lock for [reason], releasing in `finally`. */
    suspend inline fun <T> withWakeLock(
        reason: String,
        timeoutMs: Long = DEFAULT_WAKE_LOCK_TIMEOUT_MS,
        block: () -> T,
    ): T {
        acquireHandshakeWakeLock(reason, timeoutMs)
        return try {
            block()
        } finally {
            releaseHandshakeWakeLock(reason)
        }
    }

    /** Unconditionally releases both Wi-Fi and partial wake locks. */
    fun releaseAll() {
        synchronized(lock) {
            activeWakeReasons.clear()
            releaseWakeLockLocked()
            releaseWifiLockLocked()
        }
    }

    private fun releaseWifiLockLocked() {
        wifiLock?.let { handle ->
            if (handle.isHeld) {
                val _ = runCatching { handle.release() }
            }
        }
        wifiLock = null
    }

    private fun releaseWakeLockLocked() {
        wakeLock?.let { handle ->
            if (handle.isHeld) {
                val _ = runCatching { handle.release() }
            }
        }
        wakeLock = null
        wakeLockDeadlineMs = Long.MIN_VALUE
    }

    companion object {
        const val MIN_WAKE_LOCK_TIMEOUT_MS = 5_000L
        const val DEFAULT_WAKE_LOCK_TIMEOUT_MS = 60_000L
        const val MAX_WAKE_LOCK_TIMEOUT_MS = 120_000L

        private const val WIFI_LOCK_TAG = "Linkpoint:GridWifiLock"
        private const val WAKE_LOCK_TAG = "Linkpoint:ReconnectWakeLock"

        fun create(context: Context): PowerAndWifiLockManager {
            val appCtx = context.applicationContext
            return PowerAndWifiLockManager(
                wifiLockFactory = {
                    val wm = appCtx.getSystemService(WifiManager::class.java) ?: return@PowerAndWifiLockManager null
                    val nativeLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WIFI_LOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                    object : WifiLockHandle {
                        override val isHeld: Boolean get() = nativeLock.isHeld
                        override fun acquire() = nativeLock.acquire()
                        override fun release() = nativeLock.release()
                    }
                },
                wakeLockFactory = {
                    val pm = appCtx.getSystemService(PowerManager::class.java) ?: return@PowerAndWifiLockManager null
                    val nativeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                    object : WakeLockHandle {
                        override val isHeld: Boolean get() = nativeLock.isHeld
                        override fun acquire(timeoutMs: Long) = nativeLock.acquire(timeoutMs)
                        override fun release() = nativeLock.release()
                    }
                },
                clockMs = SystemClock::elapsedRealtime,
            )
        }
    }
}

internal const val SESSION_RECONNECTING_WAKE_LOCK_REASON = "session_reconnecting"
internal const val DOZE_EXIT_WAKE_LOCK_REASON = "doze_exit_probe"
internal const val DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS = 15_000L

/**
 * Coordinates Doze-exit / maintenance-window recovery:
 * 1. Immediately wakes any stalled [app.linkpoint.core.net.AutoReconnectController] backoff delay.
 * 2. When a session is `CONNECTED` or `RECONNECTING`, evicts idle HTTP connections, runs a
 *    coalesced circuit liveness probe, and—when online—triggers voice handover and parcel audio
 *    reconnect under a bounded [PowerAndWifiLockManager.withWakeLock] timeout.
 */
internal class DozeExitRecoveryCoordinator(
    private val scope: CoroutineScope,
    private val connectionStateProvider: () -> ConnectionState,
    private val wakeAutoReconnect: () -> Unit,
    private val withWakeLock: suspend (reason: String, timeoutMs: Long, block: suspend () -> Unit) -> Unit,
    private val probeSession: suspend () -> Unit,
    private val onDozeExitBreadcrumb: (ConnectionState) -> Unit = {},
    private val isOnlineProvider: () -> Boolean = { true },
    private val onEvictHttpConnections: () -> Unit = {},
    private val onVoiceHandover: () -> Unit = {},
    private val onParcelAudioReconnect: suspend () -> Unit = {},
) {
    private val probeLock = Any()
    private var activeProbeJob: kotlinx.coroutines.Job? = null

    fun onDozeExited() {
        val state = connectionStateProvider()
        onDozeExitBreadcrumb(state)
        wakeAutoReconnect()
        if (state != ConnectionState.CONNECTED && state != ConnectionState.RECONNECTING) return
        synchronized(probeLock) {
            if (activeProbeJob?.isActive == true) return
            activeProbeJob = scope.launch {
                val _ = runCatching {
                    withWakeLock(DOZE_EXIT_WAKE_LOCK_REASON, DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS) {
                        onEvictHttpConnections()
                        probeSession()
                        if (isOnlineProvider()) {
                            onVoiceHandover()
                            onParcelAudioReconnect()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Keeps the `"session_reconnecting"` wake lock balanced across [ConnectionState] and connectivity
 * transitions: acquires once upon entering [ConnectionState.RECONNECTING] while [isOnline] is
 * `true`, and releases immediately when [isOnline] becomes `false` or on any transition to
 * [ConnectionState.CONNECTED], [ConnectionState.DISCONNECTED], [ConnectionState.LOGGING_OUT], or
 * [ConnectionState.CONNECTING].
 */
internal fun syncReconnectWakeLockForState(
    state: ConnectionState,
    isOnline: Boolean,
    currentlyHeld: Boolean,
    locks: PowerAndWifiLockManager,
): Boolean = when {
    state == ConnectionState.RECONNECTING && isOnline -> {
        if (!currentlyHeld) {
            locks.acquireHandshakeWakeLock(SESSION_RECONNECTING_WAKE_LOCK_REASON)
        }
        true
    }

    else -> {
        if (currentlyHeld) {
            locks.releaseHandshakeWakeLock(SESSION_RECONNECTING_WAKE_LOCK_REASON)
        }
        false
    }
}
