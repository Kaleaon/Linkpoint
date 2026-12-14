package app.linkpoint.core

import app.linkpoint.core.net.Circuit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Origin of a transport recovery request submitted to [TransportRecoveryCoordinator].
 */
enum class TransportRecoveryTrigger {
    /** OS network interface handover or connectivity restoration (e.g. Wi-Fi <-> cellular). */
    HANDOVER,

    /** Watchdog detected silence or unanswered keepalive pings on the active circuit. */
    WATCHDOG,

    /** Explicit manual recovery request (e.g. from ViewerHost retry action). */
    MANUAL,
}

/**
 * Outcome of a single serialized rebind-and-probe cycle executed by [TransportRecoveryCoordinator].
 */
enum class TransportRecoveryCycleResult {
    /** Active circuit answered on the rebound socket or no recovery was needed. */
    RECOVERED,

    /** Active probe window exited early because a higher-priority network handover arrived. */
    INTERRUPTED,

    /** Recovery escalated to session teardown/disconnect or session is no longer connected. */
    DISCONNECTED,
}

/**
 * Single-owner coordinator that serializes all transport rebind-and-probe cycles across handover
 * probes, watchdog timeouts, and manual recovery requests.
 *
 * Overlapping triggers are coalesced into a single pending re-probe flag so a second caller never
 * invokes [Circuit.rebind] concurrently (which would reset [Circuit.lastReceivedOnCurrentSocketAt]
 * while an active probe window is waiting for a simulator reply).
 */
internal class TransportRecoveryCoordinator {
    private val lock = Any()
    private val active = AtomicBoolean(false)
    private var pendingReprobe: Boolean = false
    private var pendingTrigger: TransportRecoveryTrigger? = null
    private var pendingTargetCircuit: Circuit? = null
    private var interruptActiveProbe: Boolean = false

    /** True while a single owner is currently running a transport recovery cycle. */
    val isActive: Boolean
        get() = active.get()

    /**
     * True when a pending network handover trigger arrived during the current probe window and
     * the active owner should break out of its wait loop to run the coalesced follow-up rebind.
     */
    fun shouldInterruptActiveProbe(): Boolean = synchronized(lock) { interruptActiveProbe }

    /** Clears any queued pending re-probe state during session teardown. */
    fun reset() {
        synchronized(lock) {
            pendingReprobe = false
            pendingTrigger = null
            pendingTargetCircuit = null
            interruptActiveProbe = false
        }
    }

    /**
     * Submits a transport recovery request for [trigger].
     *
     * If another cycle is already running, this request is coalesced into the single pending
     * re-probe flag and returns immediately without calling [runCycle]. Only the single active
     * owner executes [runCycle] sequentially until no actionable pending request remains.
     */
    suspend fun requestRecovery(
        trigger: TransportRecoveryTrigger,
        targetCircuit: Circuit? = null,
        runCycle: suspend (TransportRecoveryTrigger, Circuit?) -> TransportRecoveryCycleResult,
    ) {
        synchronized(lock) {
            pendingReprobe = true
            pendingTrigger = mergeTrigger(pendingTrigger, trigger)
            if (trigger == TransportRecoveryTrigger.WATCHDOG && pendingTargetCircuit == null) {
                pendingTargetCircuit = targetCircuit
            } else if (trigger != TransportRecoveryTrigger.WATCHDOG) {
                pendingTargetCircuit = null
            }
            if (active.get() && trigger == TransportRecoveryTrigger.HANDOVER) {
                interruptActiveProbe = true
            }
        }

        while (true) {
            val hasPending = synchronized(lock) { pendingReprobe }
            if (!hasPending) return
            if (!active.compareAndSet(false, true)) return

            try {
                while (true) {
                    val next = synchronized(lock) {
                        if (!pendingReprobe) {
                            null
                        } else {
                            val chosenTrigger = pendingTrigger ?: TransportRecoveryTrigger.HANDOVER
                            val chosenCircuit = pendingTargetCircuit
                            pendingReprobe = false
                            pendingTrigger = null
                            pendingTargetCircuit = null
                            interruptActiveProbe = false
                            chosenTrigger to chosenCircuit
                        }
                    } ?: break

                    val result = runCycle(next.first, next.second)
                    if (result == TransportRecoveryCycleResult.DISCONNECTED) {
                        reset()
                        break
                    }
                    if (result == TransportRecoveryCycleResult.RECOVERED) {
                        synchronized(lock) {
                            // A watchdog trigger that arrived while an active probe was already
                            // succeeding is now stale; avoid an unnecessary second rebind.
                            if (pendingReprobe && pendingTrigger == TransportRecoveryTrigger.WATCHDOG) {
                                pendingReprobe = false
                                pendingTrigger = null
                                pendingTargetCircuit = null
                                interruptActiveProbe = false
                            }
                        }
                    }
                }
            } finally {
                active.set(false)
            }
        }
    }

    private fun mergeTrigger(
        existing: TransportRecoveryTrigger?,
        incoming: TransportRecoveryTrigger,
    ): TransportRecoveryTrigger {
        if (existing == null) return incoming
        return if (priority(incoming) >= priority(existing)) incoming else existing
    }

    private fun priority(trigger: TransportRecoveryTrigger): Int = when (trigger) {
        TransportRecoveryTrigger.WATCHDOG -> 1
        TransportRecoveryTrigger.MANUAL -> 2
        TransportRecoveryTrigger.HANDOVER -> 3
    }
}
