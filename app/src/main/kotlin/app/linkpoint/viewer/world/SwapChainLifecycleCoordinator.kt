package app.linkpoint.viewer.world

/**
 * Coordinates Filament `SwapChain` creation, bounded-flush teardown, and deferred reclamation
 * so `SurfaceHolder.Callback.surfaceDestroyed` never blocks the Android main thread past the
 * 5-second input ANR threshold when the Filament backend thread is temporarily stalled, while
 * still ensuring the backend destroys the EGL surface before `surfaceDestroyed` returns.
 *
 * In Filament (1.81.1), `Engine.destroySwapChain(sc)` enqueues destruction asynchronously onto
 * the backend command stream rather than executing `eglDestroySurface` synchronously on the
 * calling thread. By probing `Engine.flushAndWait(timeoutNanos)` before `destroySwapChain(sc)`
 * and issuing a second bounded `Engine.flushAndWait(timeoutNanos)` immediately after:
 * - On the normal path, in-flight frames finish within [surfaceDestroyFlushTimeoutNanos],
 *   [destroySwapChain] enqueues teardown, and the post-destroy flush ensures the backend thread
 *   executes `eglDestroySurface` and releases dequeued buffers before `surfaceDestroyed` returns
 *   (worst-case combined wait remains well below Android's 5-second input ANR threshold).
 * - If the backend is stalled beyond [surfaceDestroyFlushTimeoutNanos], [windowSwapChain] is
 *   cleared immediately (so no subsequent `doFrame` can submit work to it) and destruction is
 *   deferred to a lightweight main-thread retry loop until a short probe confirms the backend
 *   has drained. Filament's `createSwapChain(Surface)` retains an `ANativeWindow` reference
 *   until `destroySwapChain` runs, preventing native use-after-free while avoiding an ANR.
 *
 * All methods must be called on the Filament engine thread (the Android main thread).
 */
internal class SwapChainLifecycleCoordinator<T : Any>(
    private val flushAndWait: (timeoutNanos: Long) -> Boolean,
    private val destroySwapChain: (T) -> Unit,
    private val scheduleDeferredDrain: (delayMs: Long) -> Unit = {},
    private val cancelDeferredDrain: () -> Unit = {},
    private val surfaceDestroyFlushTimeoutNanos: Long = DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS,
    private val probeFlushTimeoutNanos: Long = DEFAULT_PROBE_FLUSH_TIMEOUT_NS,
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
) {
    var windowSwapChain: T? = null
        private set

    var externalSwapChain: T? = null
        private set

    var headlessSwapChain: T? = null
        private set

    private val pendingDestroy = ArrayDeque<T>()
    private var drainScheduled = false

    val pendingDestroyCount: Int
        get() = pendingDestroy.size

    val hasPendingDestroy: Boolean
        get() = pendingDestroy.isNotEmpty()

    val hasAnySwapChain: Boolean
        get() = windowSwapChain != null ||
            externalSwapChain != null ||
            headlessSwapChain != null ||
            pendingDestroy.isNotEmpty()

    /**
     * Handles `SurfaceHolder.Callback.surfaceCreated`. Retires any active headless (or stale
     * window) SwapChain with bounded flush waits, opportunistically drains pending destructions,
     * and creates the new window SwapChain.
     */
    fun onSurfaceCreated(createWindowSwapChain: () -> T): T {
        retireHeadlessSwapChain()
        windowSwapChain?.let { previous ->
            windowSwapChain = null
            retireSwapChain(previous, surfaceDestroyFlushTimeoutNanos)
        }
        if (pendingDestroy.isNotEmpty()) {
            drainPending(probeFlushTimeoutNanos)
        }
        return createWindowSwapChain().also { windowSwapChain = it }
    }

    /**
     * Handles `SurfaceHolder.Callback.surfaceDestroyed`.
     *
     * Clears [windowSwapChain] immediately so no future frame can target it. Returns `true` if
     * the SwapChain was destroyed synchronously (or none was active), or `false` if destruction
     * was deferred because the backend thread did not drain within [surfaceDestroyFlushTimeoutNanos].
     */
    fun onSurfaceDestroyed(): Boolean {
        val current = windowSwapChain ?: return true
        windowSwapChain = null
        return retireSwapChain(current, surfaceDestroyFlushTimeoutNanos)
    }

    /**
     * Handles secondary external `Presentation` `SurfaceHolder.Callback.surfaceCreated`.
     * Retires any active headless (or stale external) SwapChain with bounded flush waits,
     * opportunistically drains pending destructions, and creates the new [externalSwapChain].
     */
    fun onExternalSurfaceCreated(createExternalSwapChain: () -> T): T {
        retireHeadlessSwapChain()
        externalSwapChain?.let { previous ->
            externalSwapChain = null
            retireSwapChain(previous, surfaceDestroyFlushTimeoutNanos)
        }
        if (pendingDestroy.isNotEmpty()) {
            drainPending(probeFlushTimeoutNanos)
        }
        return createExternalSwapChain().also { externalSwapChain = it }
    }

    /**
     * Handles secondary external `Presentation` `SurfaceHolder.Callback.surfaceDestroyed` or
     * external display hot-unplug teardown.
     *
     * Clears [externalSwapChain] immediately so no future frame can target it. Returns `true` if
     * the SwapChain was destroyed synchronously (or none was active), or `false` if destruction
     * was deferred because the backend thread did not drain within [surfaceDestroyFlushTimeoutNanos].
     */
    fun onExternalSurfaceDestroyed(): Boolean {
        val current = externalSwapChain ?: return true
        externalSwapChain = null
        return retireSwapChain(current, surfaceDestroyFlushTimeoutNanos)
    }

    /**
     * Lazily ensures a 1x1 headless SwapChain for background warmup when no window or external
     * SwapChain is attached. Returns `null` if a window or external SwapChain is active or
     * creation fails.
     */
    fun ensureHeadlessSwapChain(createHeadlessSwapChain: () -> T?): T? {
        if (windowSwapChain != null || externalSwapChain != null) return null
        headlessSwapChain?.let { return it }
        return createHeadlessSwapChain().also { headlessSwapChain = it }
    }

    /**
     * Retires the headless SwapChain (if any) using a short bounded flush so toggling background
     * warmup or returning to the 3D surface never stalls the UI thread.
     */
    fun retireHeadlessSwapChain(): Boolean {
        val current = headlessSwapChain ?: return true
        headlessSwapChain = null
        return retireSwapChain(current, probeFlushTimeoutNanos)
    }

    /**
     * Attempts to reclaim any deferred SwapChains in FIFO order. Returns the number of
     * SwapChains destroyed on this call.
     */
    fun drainPending(timeoutNanos: Long = probeFlushTimeoutNanos): Int {
        drainScheduled = false
        if (pendingDestroy.isEmpty()) return 0
        if (!flushAndWait(timeoutNanos)) {
            scheduleDrainIfNeeded()
            return 0
        }
        var destroyedCount = 0
        while (pendingDestroy.isNotEmpty()) {
            val stale = pendingDestroy.removeFirst()
            destroySwapChain(stale)
            destroyedCount++
        }
        if (destroyedCount > 0) {
            val _ = flushAndWait(timeoutNanos)
        }
        cancelDeferredDrain()
        return destroyedCount
    }

    /**
     * Final teardown called from `WorldRenderer.destroy()` after a bounded `engine.flushAndWait(timeoutNanos)`.
     * Destroys all active and deferred SwapChains synchronously before `engine.destroy()`.
     */
    fun destroyAll() {
        cancelDeferredDrain()
        drainScheduled = false
        headlessSwapChain?.let { destroySwapChain(it) }
        headlessSwapChain = null
        externalSwapChain?.let { destroySwapChain(it) }
        externalSwapChain = null
        windowSwapChain?.let { destroySwapChain(it) }
        windowSwapChain = null
        while (pendingDestroy.isNotEmpty()) {
            destroySwapChain(pendingDestroy.removeFirst())
        }
    }

    /**
     * Emergency teardown called from `WorldRenderer.destroy()` when `engine.flushAndWait` timed
     * out because Filament's backend thread is wedged. Cancels deferred drains and clears all
     * SwapChain references without calling `destroySwapChain`, which would synchronously block the
     * main thread forever in native `Engine.nDestroySwapChain` -> `FSwapChain::terminate()`.
     */
    fun abandonAll() {
        cancelDeferredDrain()
        drainScheduled = false
        headlessSwapChain = null
        externalSwapChain = null
        windowSwapChain = null
        pendingDestroy.clear()
    }

    private fun retireSwapChain(sc: T, flushTimeoutNanos: Long): Boolean {
        if (pendingDestroy.isEmpty() && flushAndWait(flushTimeoutNanos)) {
            destroySwapChain(sc)
            val _ = flushAndWait(flushTimeoutNanos)
            return true
        }
        pendingDestroy.addLast(sc)
        scheduleDrainIfNeeded()
        return false
    }

    private fun scheduleDrainIfNeeded() {
        if (!drainScheduled && pendingDestroy.isNotEmpty()) {
            drainScheduled = true
            scheduleDeferredDrain(retryDelayMs)
        }
    }

    companion object {
        /**
         * Bounded flush budget during `surfaceDestroyed`: generous enough for normal/heavy frames
         * to finish synchronously while staying well below Android's 5.0 s input ANR threshold.
         */
        const val DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS: Long = 1_200_000_000L

        /** Short probe timeout used when retiring headless SwapChains or draining deferred queues. */
        const val DEFAULT_PROBE_FLUSH_TIMEOUT_NS: Long = 2_000_000L

        /** Retry cadence on the main Handler while waiting for a stalled backend thread to drain. */
        const val DEFAULT_RETRY_DELAY_MS: Long = 50L
    }
}

/**
 * Tracks the single Filament `SwapChain` that currently holds the one-shot first-frame completion
 * callback so teardown paths clear the callback strictly before `Engine.destroySwapChain` runs and
 * only when the SwapChain being destroyed matches the registered one.
 */
internal class FirstFrameSwapChainCallbackTracker<T : Any>(
    private val attachCallback: (T) -> Unit,
    private val detachCallback: (T) -> Unit,
    private val cancelPendingRunnable: () -> Unit = {},
) {
    var activeSwapChain: T? = null
        private set

    fun attachIfNeeded(swapChain: T) {
        if (activeSwapChain === swapChain) return
        clear()
        attachCallback(swapChain)
        activeSwapChain = swapChain
    }

    fun clear() {
        cancelPendingRunnable()
        activeSwapChain?.let(detachCallback)
        activeSwapChain = null
    }

    fun clearIfMatches(swapChain: T): Boolean {
        if (activeSwapChain !== swapChain) return false
        clear()
        return true
    }
}
