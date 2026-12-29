package app.linkpoint.core.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** Result of a single full auto-reconnect login attempt. */
enum class ReconnectAttemptResult {
    /** Session is connected again; stop auto-reconnect and return to [AutoReconnectState.Idle]. */
    CONNECTED,

    /** Attempt failed transiently; continue backoff and try again up to `maxAttempts`. */
    RETRY,

    /** Attempt cannot be retried automatically (e.g. MFA required, auth rejected, or user cancelled). */
    ABORT,
}

/** Observable state of Lumiya-style bounded exponential-backoff auto-reconnect. */
sealed class AutoReconnectState {
    data object Idle : AutoReconnectState()
    data class WaitingForNetwork(val attempt: Int, val maxAttempts: Int) : AutoReconnectState()
    data class Scheduled(val attempt: Int, val maxAttempts: Int, val delayMs: Long) : AutoReconnectState()
    data class Attempting(val attempt: Int, val maxAttempts: Int) : AutoReconnectState()
    data class Exhausted(val attempts: Int) : AutoReconnectState()

    val isActive: Boolean
        get() = this is WaitingForNetwork || this is Scheduled || this is Attempting
}

/**
 * Coordinates bounded exponential-backoff reconnection after unexpected disconnects.
 *
 * - Pauses automatically while [networkMonitor] reports offline and resumes as soon as connectivity returns.
 * - Wakes early from a scheduled backoff delay if [networkMonitor]'s `networkGeneration` advances
 *   (e.g. Wi-Fi <-> cellular handover or connectivity restore).
 * - Stops immediately on [cancel], [ReconnectAttemptResult.CONNECTED], or [ReconnectAttemptResult.ABORT].
 */
class AutoReconnectController(
    private val scope: CoroutineScope,
    private val networkMonitor: NetworkMonitor,
    private val maxAttempts: Int = 10,
    private val baseDelayMs: Long = 2_000L,
    private val maxDelayMs: Long = 30_000L,
    private val delayCalculator: ((attempt: Int) -> Long)? = null,
) {
    private val _state = MutableStateFlow<AutoReconnectState>(AutoReconnectState.Idle)
    val state: StateFlow<AutoReconnectState> = _state.asStateFlow()

    private val wakeGeneration = MutableStateFlow(0L)
    private val lock = Any()
    private var job: Job? = null

    val isActive: Boolean
        get() = _state.value.isActive

    /** Computes capped exponential backoff for 1-based [attempt]: base, 2*base, 4*base, ... <= maxDelayMs. */
    fun computeBackoffMs(attempt: Int): Long {
        delayCalculator?.let { return it(attempt) }
        if (baseDelayMs <= 0L) return 0L
        val shift = (attempt - 1).coerceIn(0, 20)
        val scaled = baseDelayMs * (1L shl shift)
        return minOf(scaled, maxDelayMs.coerceAtLeast(baseDelayMs))
    }

    /**
     * Starts a bounded auto-reconnect loop if one is not already running.
     *
     * [shouldContinue] is re-checked before and after every wait so explicit logout or toggling
     * auto-reconnect off halts the loop immediately.
     */
    fun start(
        shouldContinue: () -> Boolean,
        onAttemptStarting: (attempt: Int, maxAttempts: Int) -> Unit = { _, _ -> },
        attemptReconnect: suspend (attempt: Int) -> ReconnectAttemptResult,
        onExhausted: (attempts: Int) -> Unit = {},
    ): Boolean {
        synchronized(lock) {
            if (job?.isActive == true) return false
            job = scope.launch {
                val self = coroutineContext[Job]
                try {
                    for (attempt in 1..maxAttempts) {
                        if (!shouldContinue()) {
                            val _ = publishTerminalState(self, AutoReconnectState.Idle)
                            return@launch
                        }
                        if (!networkMonitor.isOnline.value) {
                            _state.value = AutoReconnectState.WaitingForNetwork(attempt, maxAttempts)
                            networkMonitor.isOnline.first { it }
                            if (!shouldContinue()) {
                                val _ = publishTerminalState(self, AutoReconnectState.Idle)
                                return@launch
                            }
                        }
                        val backoffMs = computeBackoffMs(attempt)
                        if (backoffMs > 0L) {
                            val startGen = networkMonitor.networkGeneration.value
                            val startWakeGen = wakeGeneration.value
                            _state.value = AutoReconnectState.Scheduled(attempt, maxAttempts, backoffMs)
                            awaitDelayOrNetworkChange(backoffMs, startGen, startWakeGen)
                            if (!shouldContinue()) {
                                val _ = publishTerminalState(self, AutoReconnectState.Idle)
                                return@launch
                            }
                            if (!networkMonitor.isOnline.value) {
                                _state.value = AutoReconnectState.WaitingForNetwork(attempt, maxAttempts)
                                networkMonitor.isOnline.first { it }
                                if (!shouldContinue()) {
                                    val _ = publishTerminalState(self, AutoReconnectState.Idle)
                                    return@launch
                                }
                            }
                        }
                        _state.value = AutoReconnectState.Attempting(attempt, maxAttempts)
                        onAttemptStarting(attempt, maxAttempts)
                        when (attemptReconnect(attempt)) {
                            ReconnectAttemptResult.CONNECTED,
                            ReconnectAttemptResult.ABORT,
                            -> {
                                val _ = publishTerminalState(self, AutoReconnectState.Idle)
                                return@launch
                            }

                            ReconnectAttemptResult.RETRY -> Unit
                        }
                    }
                    if (publishTerminalState(self, AutoReconnectState.Exhausted(maxAttempts))) {
                        onExhausted(maxAttempts)
                    }
                } catch (e: CancellationException) {
                    // Only reset state if this job is still the registered one (or
                    // cancel() already cleared it): a successor started after
                    // cancel() must not have its Scheduled/Attempting state
                    // clobbered by this job's late cancellation handler.
                    synchronized(lock) {
                        if (job == null || job === self) {
                            job = null
                            _state.value = AutoReconnectState.Idle
                        }
                    }
                    throw e
                }
            }
            return true
        }
    }

    /**
     * Publishes a terminal [state] and unregisters the finishing job atomically under
     * [lock]. Observers that see Idle/Exhausted can therefore [start] a new loop
     * immediately: without this, the state was published while the old job was still
     * completing, so a prompt restart saw `job.isActive == true`, returned false,
     * and the new loop silently never ran.
     */
    private fun publishTerminalState(self: Job?, state: AutoReconnectState): Boolean = synchronized(lock) {
        if (job !== self) return false
        job = null
        _state.value = state
        true
    }

    /** Cancels any active reconnect loop and resets state to [AutoReconnectState.Idle]. */
    fun cancel() {
        synchronized(lock) {
            job?.cancel()
            job = null
            _state.value = AutoReconnectState.Idle
        }
    }

    /** Clears [AutoReconnectState.Exhausted] back to [AutoReconnectState.Idle]. */
    fun resetIfExhausted() {
        if (_state.value is AutoReconnectState.Exhausted) {
            _state.value = AutoReconnectState.Idle
        }
    }

    /**
     * Wakes any currently scheduled backoff delay immediately (e.g. when Android exits Doze
     * or opens a maintenance window while a reconnect backoff was suspended during deep sleep).
     */
    fun wakeScheduledBackoff() {
        synchronized(lock) {
            wakeGeneration.value += 1L
        }
    }

    private suspend fun awaitDelayOrNetworkChange(delayMs: Long, startGen: Long, startWakeGen: Long) {
        val delayJob = scope.launch { delay(delayMs) }
        val netJob = scope.launch {
            combine(networkMonitor.networkGeneration, networkMonitor.isOnline) { gen, online ->
                gen > startGen && online
            }.first { it }
        }
        val wakeJob = scope.launch {
            combine(wakeGeneration, networkMonitor.isOnline) { gen, online ->
                gen > startWakeGen && online
            }.first { it }
        }
        try {
            select<Unit> {
                delayJob.onJoin {}
                netJob.onJoin {}
                wakeJob.onJoin {}
            }
        } finally {
            delayJob.cancel()
            netJob.cancel()
            wakeJob.cancel()
        }
    }
}
