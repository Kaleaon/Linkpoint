package app.linkpoint.core

import app.linkpoint.core.appearance.AppearanceBakeCoordinator
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

internal const val DEFAULT_TEST_UDP_LINK_REPLY_TIMEOUT_MS: Long = 100L
internal const val DEFAULT_TEST_UDP_FOLDER_FETCH_TIMEOUT_MS: Long = 100L
internal const val DEFAULT_TEST_LOGOUT_TIMEOUT_MS: Long = 100L
internal const val DEFAULT_TEST_APPEARANCE_BAKE_RETRY_BASE_DELAY_MS: Long = 50L

/**
 * Shared test factory for [ViewerSession] that defaults to [EndpointPolicy.ALLOW_LOCAL] and short,
 * positive timeouts so non-live `:core` unit tests do not stall for seconds on unmocked UDP replies
 * or logout waits while still avoiding zero-millisecond race flakiness on slower CI runners.
 */
internal fun createTestViewerSession(
    http: Http,
    scope: CoroutineScope,
    circuitFactory: ((CoroutineScope, String, Int) -> Circuit)? = null,
    clock: () -> Long = System::currentTimeMillis,
    monotonicClock: () -> Long = { System.nanoTime() / 1_000_000L },
    handshakeTimeoutMs: Long = 30_000L,
    silenceTimeoutMs: Long = 60_000L,
    watchdogIntervalMs: Long = 5_000L,
    assetDiskCache: DiskByteCache? = null,
    networkMonitor: NetworkMonitor? = null,
    errorRecoveryManager: ErrorRecoveryManager? = null,
    teleportTimeoutMs: Long = 45_000L,
    reconnectProbeMs: Long = 3_000L,
    eventQueueBaseBackoffMs: Long = 1_000L,
    backgroundPauseDelayMs: Long = 10_000L,
    foregroundIdleUpdateIntervalMs: Long = 1_000L,
    backgroundIdleUpdateIntervalMs: Long = 2_000L,
    appearanceBakeDebounceMs: Long = AppearanceBakeCoordinator.DEFAULT_DEBOUNCE_MS,
    appearanceBakeRetryBaseDelayMs: Long = DEFAULT_TEST_APPEARANCE_BAKE_RETRY_BASE_DELAY_MS,
    endpointPolicy: EndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
    settleDelay: suspend (Long) -> Unit = { delay(it) },
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    logoutTimeoutMs: Long = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
    udpLinkReplyTimeoutMs: Long = DEFAULT_TEST_UDP_LINK_REPLY_TIMEOUT_MS,
    udpFolderFetchTimeoutMs: Long = DEFAULT_TEST_UDP_FOLDER_FETCH_TIMEOUT_MS,
): ViewerSession {
    require(udpLinkReplyTimeoutMs > 0L) { "udpLinkReplyTimeoutMs must be positive" }
    require(udpFolderFetchTimeoutMs > 0L) { "udpFolderFetchTimeoutMs must be positive" }
    require(logoutTimeoutMs > 0L) { "logoutTimeoutMs must be positive" }
    require(appearanceBakeRetryBaseDelayMs > 0L) { "appearanceBakeRetryBaseDelayMs must be positive" }
    return ViewerSession(
        http = http,
        scope = scope,
        circuitFactory = circuitFactory,
        clock = clock,
        monotonicClock = monotonicClock,
        handshakeTimeoutMs = handshakeTimeoutMs,
        silenceTimeoutMs = silenceTimeoutMs,
        watchdogIntervalMs = watchdogIntervalMs,
        assetDiskCache = assetDiskCache,
        networkMonitor = networkMonitor,
        errorRecoveryManager = errorRecoveryManager,
        teleportTimeoutMs = teleportTimeoutMs,
        reconnectProbeMs = reconnectProbeMs,
        eventQueueBaseBackoffMs = eventQueueBaseBackoffMs,
        backgroundPauseDelayMs = backgroundPauseDelayMs,
        foregroundIdleUpdateIntervalMs = foregroundIdleUpdateIntervalMs,
        backgroundIdleUpdateIntervalMs = backgroundIdleUpdateIntervalMs,
        appearanceBakeDebounceMs = appearanceBakeDebounceMs,
        appearanceBakeRetryBaseDelayMs = appearanceBakeRetryBaseDelayMs,
        endpointPolicy = endpointPolicy,
        settleDelay = settleDelay,
        deviceTier = deviceTier,
        logoutTimeoutMs = logoutTimeoutMs,
    ).apply {
        this.udpLinkReplyTimeoutMs = udpLinkReplyTimeoutMs
        this.udpFolderFetchTimeoutMs = udpFolderFetchTimeoutMs
    }
}
