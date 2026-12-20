package app.linkpoint.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Uniquely identifies a simulator destination for region handoff deduplication across transports.
 */
internal data class RegionHandoffTarget(
    val ip: String,
    val port: Int,
    val seedCapability: String,
)

/**
 * Kind of simulator handoff submitted to [RegionHandoffCoordinator].
 */
internal enum class RegionHandoffKind {
    CROSSED_REGION,
    TELEPORT_FINISH,
}

/**
 * Transport channel that delivered the handoff notification.
 */
internal enum class RegionHandoffTransport {
    EVENT_QUEUE,
    UDP,
}

/**
 * Reason a duplicate handoff notification was suppressed by [RegionHandoffCoordinator].
 */
internal enum class RegionHandoffSuppressionReason {
    IN_FLIGHT,
    ALREADY_ACTIVE,
}

/**
 * Decision returned by [RegionHandoffCoordinator.submit].
 */
internal sealed class RegionHandoffDecision {
    /** Handoff was accepted and launched as [job]. */
    data class Started(
        val job: Job,
        val cancelledPriorTarget: RegionHandoffTarget?,
    ) : RegionHandoffDecision()

    /** Handoff matched the in-flight or already-active destination and was ignored. */
    data class Suppressed(
        val reason: RegionHandoffSuppressionReason,
    ) : RegionHandoffDecision()
}

/**
 * Execution handle passed to a handoff block so a failed attempt can release its in-flight slot
 * immediately before scheduling or dispatching any retry request.
 */
internal class RegionHandoffExecution internal constructor(
    private val clearInFlightAction: () -> Unit,
) {
    /** Clears this attempt's in-flight slot if it is still the current generation. */
    fun clearInFlight() {
        clearInFlightAction()
    }
}

/**
 * Single-owner coordinator that deduplicates and serializes simulator handoffs (`CrossedRegion`
 * and `TeleportFinish`) arriving over both EventQueue and UDP transports.
 *
 * Destinations are keyed by `(ip, port, seedCapability)` and tracked across both in-flight and
 * already-entered active states under one lock:
 * - Duplicate arrivals matching the in-flight destination, or matching the active destination
 *   while no handoff is in flight, are suppressed without touching `switchLock`, scene state,
 *   or single-use `seedCapability` URLs.
 * - Arrivals for a legitimately different destination cancel any superseded in-flight handoff
 *   before launching the new handoff on the provided session [CoroutineScope]. This includes
 *   crossing back to the recorded active destination while a handoff away from it is still
 *   in flight: the active record is stale until that handoff completes, so suppressing the
 *   cross-back would strand the session in the destination it is being told to leave (the
 *   reliable packet is acked and deduped by sequence, so it is never redelivered).
 * - Failed or cancelled handoffs clear only their own in-flight slot so a later retry to the
 *   same destination can proceed cleanly.
 * - Only the current handoff generation may update the active destination or clear the in-flight
 *   slot on completion; a superseded handoff never overwrites the active destination even if its
 *   block returns `true`.
 */
internal class RegionHandoffCoordinator {
    private val lock = Any()
    private var activeTarget: RegionHandoffTarget? = null
    private var inFlightTarget: RegionHandoffTarget? = null
    private var inFlightJob: Job? = null
    private var inFlightGeneration: Long = 0L
    private var resetGeneration: Long = 0L

    /** Records the currently entered simulator destination (e.g. after initial login). */
    fun recordActiveDestination(target: RegionHandoffTarget) {
        synchronized(lock) {
            activeTarget = target
        }
    }

    /** Current active (completed) destination, for diagnostics and testing. */
    fun activeDestination(): RegionHandoffTarget? = synchronized(lock) { activeTarget }

    /** Current in-flight destination, for diagnostics and testing. */
    fun inFlightDestination(): RegionHandoffTarget? = synchronized(lock) { inFlightTarget }

    /**
     * Submits a simulator handoff for [target].
     *
     * Never blocks on `switchLock` or joins prior jobs; any superseded in-flight job is cancelled
     * asynchronously before the new coroutine starts on [scope].
     *
     * [block] must return `true` if the simulator entry succeeded, or `false` if it failed
     * (e.g. caught a handshake timeout/exception internally). Throwing an exception or
     * [kotlinx.coroutines.CancellationException] is also treated as an unsuccessful handoff and
     * clears the in-flight slot. Only the current generation updates the active destination or
     * clears the in-flight slot on completion; superseded handoffs never update the active
     * destination even if [block] returns `true`.
     */
    fun submit(
        scope: CoroutineScope,
        target: RegionHandoffTarget,
        onAccepted: (() -> Unit)? = null,
        block: suspend (RegionHandoffExecution) -> Boolean,
    ): RegionHandoffDecision {
        var priorJobToCancel: Job? = null
        var cancelledPriorTarget: RegionHandoffTarget? = null
        var launchedJob: Job? = null

        synchronized(lock) {
            if (inFlightTarget == target) {
                return RegionHandoffDecision.Suppressed(RegionHandoffSuppressionReason.IN_FLIGHT)
            }
            // Only suppress as already-active when nothing else is in flight. While a handoff
            // to a different destination is in flight, activeTarget still names the origin we
            // are leaving; a handoff back to it is a genuine cross-back, not a duplicate.
            if (activeTarget == target && inFlightTarget == null) {
                return RegionHandoffDecision.Suppressed(RegionHandoffSuppressionReason.ALREADY_ACTIVE)
            }

            priorJobToCancel = inFlightJob
            cancelledPriorTarget = inFlightTarget
            val myGeneration = ++inFlightGeneration
            val myResetGeneration = resetGeneration
            inFlightTarget = target

            val execution = RegionHandoffExecution {
                synchronized(lock) {
                    if (inFlightGeneration == myGeneration) {
                        inFlightTarget = null
                        inFlightJob = null
                    }
                }
            }

            val job = scope.launch(start = CoroutineStart.LAZY) {
                var succeeded = false
                try {
                    succeeded = block(execution)
                } finally {
                    synchronized(lock) {
                        if (inFlightGeneration == myGeneration) {
                            if (succeeded && resetGeneration == myResetGeneration) {
                                activeTarget = target
                            }
                            inFlightTarget = null
                            inFlightJob = null
                        }
                    }
                }
            }
            inFlightJob = job
            launchedJob = job
        }

        onAccepted?.invoke()
        priorJobToCancel?.cancel()
        val job = launchedJob!!
        val _ = job.start()
        return RegionHandoffDecision.Started(
            job = job,
            cancelledPriorTarget = cancelledPriorTarget,
        )
    }

    /**
     * Cancels any active in-flight handoff job and waits for it to finish.
     * Used by tests (e.g. [ViewerSession.cancelRegionCrossingForTesting]).
     */
    suspend fun cancelInFlightAndJoin() {
        val job = synchronized(lock) { inFlightJob }
        job?.cancel()
        job?.join()
    }

    /**
     * Clears all coordinator state (active destination, in-flight destination, and in-flight job)
     * during session disconnect/logout cleanup. Cancels and returns any in-flight [Job] so the
     * caller can join it if desired.
     */
    fun reset(): Job? {
        val jobToCancel = synchronized(lock) {
            val job = inFlightJob
            activeTarget = null
            inFlightTarget = null
            inFlightJob = null
            inFlightGeneration++
            resetGeneration++
            job
        }
        jobToCancel?.cancel()
        return jobToCancel
    }
}
