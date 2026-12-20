package app.linkpoint.viewer.net

import android.net.TrafficStats
import android.os.Process
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Debounces rapid [NetworkMonitor.networkGeneration] bursts and runs transport probe/rebind,
 * voice handover, and parcel audio reconnect as a single-flight coroutine job.
 *
 * When a newer network generation arrives while a previous handover is still debouncing or
 * in-flight, `collectLatest` cancels the superseded coroutine and awaits its `finally` cleanup
 * (including wake-lock release) before starting the next handover.
 */
internal class NetworkHandoverCoordinator(
    private val scope: CoroutineScope,
    private val networkMonitor: NetworkMonitor,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val connectionStateProvider: () -> ConnectionState,
    private val onHandoverBreadcrumb: (gen: Long, state: ConnectionState) -> Unit = { _, _ -> },
    private val withWakeLock: suspend (reason: String, block: suspend () -> Unit) -> Unit,
    private val onEvictHttpConnections: () -> Unit = {},
    private val probeOrReconnect: suspend () -> Unit,
    private val rebindTransport: suspend () -> Unit,
    private val onVoiceHandover: () -> Unit,
    private val onParcelAudioReconnect: suspend () -> Unit,
) {
    private val lock = Any()
    private var collectorJob: Job? = null

    fun start() {
        synchronized(lock) {
            if (collectorJob?.isActive == true) return
            val initialGeneration = networkMonitor.networkGeneration.value
            collectorJob =
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    networkMonitor.networkGeneration
                        .filter { gen -> gen > initialGeneration }
                        .collectLatest { gen ->
                            if (debounceMs > 0L) {
                                delay(debounceMs)
                            }
                            if (!networkMonitor.isOnline.value) return@collectLatest
                            executeHandover(gen)
                        }
                }
        }
    }

    fun stop() {
        synchronized(lock) {
            collectorJob?.cancel()
            collectorJob = null
        }
    }

    private suspend fun executeHandover(gen: Long) {
        val st = connectionStateProvider()
        when (st) {
            ConnectionState.CONNECTED -> {
                onHandoverBreadcrumb(gen, st)
                withWakeLock("network_handover") {
                    onEvictHttpConnections()
                    probeOrReconnect()
                    onVoiceHandover()
                    onParcelAudioReconnect()
                }
            }

            ConnectionState.RECONNECTING -> {
                onHandoverBreadcrumb(gen, st)
                withWakeLock("network_rebind") {
                    onEvictHttpConnections()
                    rebindTransport()
                    onVoiceHandover()
                    onParcelAudioReconnect()
                }
            }

            else -> Unit
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 300L
    }
}

/**
 * Tracks cumulative bytes transferred by this app UID while on a metered network during the
 * current session using Android's standard [TrafficStats] UID counters (no extra permissions).
 */
class MeteredSessionTrafficTracker(
    private val uidBytesProvider: () -> Long? = ::readCurrentUidTotalBytes,
) {
    private val lock = Any()
    private var lastTotalBytes: Long? = null
    private var lastSampledMetered: Boolean = false

    private val _meteredSessionBytes = MutableStateFlow(0L)

    /** Total bytes transferred (RX + TX) while on a metered network in the current session. */
    val meteredSessionBytes: StateFlow<Long> = _meteredSessionBytes.asStateFlow()

    /**
     * Samples current UID traffic counters and attributes any positive delta since the previous
     * sample to [meteredSessionBytes] when the previous interval was metered.
     *
     * Also updates whether subsequent traffic should be attributed to metered usage.
     */
    fun sample(isMeteredNow: Boolean): Long = synchronized(lock) {
        val currentTotal = runCatching { uidBytesProvider() }.getOrNull()?.takeIf { it >= 0L }
        val prevTotal = lastTotalBytes
        if (currentTotal != null) {
            if (prevTotal != null && lastSampledMetered && currentTotal > prevTotal) {
                _meteredSessionBytes.value += (currentTotal - prevTotal)
            }
            lastTotalBytes = currentTotal
        }
        lastSampledMetered = isMeteredNow
        _meteredSessionBytes.value
    }

    /** Resets the session metered byte counter and re-baselines [TrafficStats] to current totals. */
    fun resetSession(isMeteredNow: Boolean) {
        synchronized(lock) {
            lastTotalBytes = runCatching { uidBytesProvider() }.getOrNull()?.takeIf { it >= 0L }
            lastSampledMetered = isMeteredNow
            _meteredSessionBytes.value = 0L
        }
    }

    internal fun recordMeteredBytesForTest(bytes: Long) {
        synchronized(lock) {
            _meteredSessionBytes.value = (_meteredSessionBytes.value + bytes).coerceAtLeast(0L)
        }
    }

    companion object {
        internal fun readCurrentUidTotalBytes(): Long? {
            val uid = Process.myUid()
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
                return null
            }
            if (rx < 0L || tx < 0L) return null
            return rx + tx
        }
    }
}
