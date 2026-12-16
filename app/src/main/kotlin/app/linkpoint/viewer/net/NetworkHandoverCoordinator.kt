package app.linkpoint.viewer.net

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
