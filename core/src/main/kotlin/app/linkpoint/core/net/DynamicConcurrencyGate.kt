package app.linkpoint.core.net

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Thread-safe, coroutine-friendly concurrency gate whose permit ceiling can be adjusted at
 * runtime without cancelling or failing in-flight permit holders.
 *
 * - Lowering [maxPermits] applies only to subsequent acquisitions; already-running holders
 *   finish normally and release their permits.
 * - Raising [maxPermits] immediately wakes queued waiters up to the new ceiling.
 * - Every acquired permit is guaranteed to be released even across concurrent limit changes
 *   or coroutine cancellation.
 */
internal class DynamicConcurrencyGate(initialLimit: Int) {
    private val lock = Any()

    @Volatile
    private var _maxPermits: Int = initialLimit.coerceAtLeast(1)

    private var inUse: Int = 0
    private val waiters = ArrayDeque<CancellableContinuation<Unit>>()

    /** Current permit ceiling enforced on new acquisitions. */
    val maxPermits: Int
        get() = _maxPermits

    /** Number of permits currently held by active coroutines. */
    val activePermits: Int
        get() = synchronized(lock) { inUse }

    /**
     * Update the permit ceiling at runtime. Never cancels or fails active holders; lowering the
     * ceiling constrains subsequent acquisitions while raising it wakes queued waiters.
     */
    fun updateLimit(newLimit: Int) {
        val clamped = newLimit.coerceAtLeast(1)
        val toResume = ArrayList<CancellableContinuation<Unit>>()
        synchronized(lock) {
            _maxPermits = clamped
            drainWaitersLocked(toResume)
        }
        resumeAll(toResume)
    }

    suspend fun acquire() {
        val acquiredImmediately = synchronized(lock) {
            if (inUse < _maxPermits && waiters.isEmpty()) {
                inUse++
                true
            } else {
                false
            }
        }
        if (acquiredImmediately) return

        suspendCancellableCoroutine<Unit> { cont ->
            var grantedImmediately = false
            synchronized(lock) {
                if (inUse < _maxPermits && waiters.isEmpty()) {
                    inUse++
                    grantedImmediately = true
                } else {
                    waiters.addLast(cont)
                }
            }
            if (grantedImmediately) {
                cont.resume(Unit) { _, _, _ -> release() }
            } else {
                cont.invokeOnCancellation {
                    synchronized(lock) {
                        val _ = waiters.remove(cont)
                    }
                }
            }
        }
    }

    fun release() {
        val toResume = ArrayList<CancellableContinuation<Unit>>()
        synchronized(lock) {
            check(inUse > 0) { "DynamicConcurrencyGate.release() called without an acquired permit" }
            inUse--
            drainWaitersLocked(toResume)
        }
        resumeAll(toResume)
    }

    suspend inline fun <T> withPermit(block: () -> T): T {
        acquire()
        return try {
            block()
        } finally {
            release()
        }
    }

    private fun drainWaitersLocked(out: MutableList<CancellableContinuation<Unit>>) {
        while (inUse < _maxPermits && waiters.isNotEmpty()) {
            val next = waiters.removeFirst()
            if (next.isActive) {
                inUse++
                out += next
            }
        }
    }

    private fun resumeAll(continuations: List<CancellableContinuation<Unit>>) {
        for (cont in continuations) {
            cont.resume(Unit) { _, _, _ -> release() }
        }
    }
}
