package app.linkpoint.core

import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CoroutineScope

/** Fast test defaults for [ViewerSession] loopback unit tests. */
const val FAST_APPEARANCE_BAKE_DEBOUNCE_MS: Long = 10L
const val FAST_APPEARANCE_BAKE_RETRY_BASE_DELAY_MS: Long = 5L
const val FAST_UDP_LINK_REPLY_TIMEOUT_MS: Long = 25L
const val FAST_UDP_FOLDER_FETCH_TIMEOUT_MS: Long = 25L
const val FAST_RLVA_COF_SYNC_TIMEOUT_MS: Long = 25L
const val FAST_UDP_INVENTORY_CREATE_TIMEOUT_MS: Long = 25L
const val FAST_UDP_INVENTORY_UPDATE_TIMEOUT_MS: Long = 25L
const val FAST_LOGOUT_TIMEOUT_MS: Long = 50L

/**
 * Configures fast loopback test timeouts on an existing [ViewerSession] so unmocked UDP
 * fallbacks and logout teardown fail fast instead of waiting on production timeout defaults.
 *
 * Callers testing a specific timeout threshold can override individual properties inside [configure].
 */
fun ViewerSession.applyFastTestTimeouts(configure: ViewerSession.() -> Unit = {}): ViewerSession = apply {
    udpLinkReplyTimeoutMs = FAST_UDP_LINK_REPLY_TIMEOUT_MS
    udpFolderFetchTimeoutMs = FAST_UDP_FOLDER_FETCH_TIMEOUT_MS
    rlvaCofSyncTimeoutMs = FAST_RLVA_COF_SYNC_TIMEOUT_MS
    udpInventoryCreateTimeoutMs = FAST_UDP_INVENTORY_CREATE_TIMEOUT_MS
    udpInventoryUpdateTimeoutMs = FAST_UDP_INVENTORY_UPDATE_TIMEOUT_MS
    logoutTimeoutMs = FAST_LOGOUT_TIMEOUT_MS
    configure()
}

/**
 * Creates a [ViewerSession] configured for fast loopback unit tests with
 * [EndpointPolicy.ALLOW_LOCAL], short appearance bake debounce/retry delays, short UDP inventory
 * waits, and a short logout timeout.
 *
 * Production defaults remain untouched for release builds and `:core:liveTest`.
 */
fun fastTestViewerSession(
    http: Http,
    scope: CoroutineScope,
    appearanceBakeDebounceMs: Long = FAST_APPEARANCE_BAKE_DEBOUNCE_MS,
    appearanceBakeRetryBaseDelayMs: Long = FAST_APPEARANCE_BAKE_RETRY_BASE_DELAY_MS,
    endpointPolicy: EndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
    configure: ViewerSession.() -> Unit = {},
): ViewerSession = ViewerSession(
    http = http,
    scope = scope,
    endpointPolicy = endpointPolicy,
    appearanceBakeDebounceMs = appearanceBakeDebounceMs,
    appearanceBakeRetryBaseDelayMs = appearanceBakeRetryBaseDelayMs,
).applyFastTestTimeouts(configure)
