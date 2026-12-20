package app.linkpoint.viewer.world

/**
 * Pure-Kotlin, zero-allocation pacing guard for Filament's `Renderer.beginFrame()`.
 *
 * When Filament's backend thread or GPU falls behind (or when a Vulkan driver fails
 * `vkQueueSubmit`, which in Filament 1.82.0 leaks an age in `CommandBufferAgeCounter`),
 * `Renderer.beginFrame()` returns `false` and internally submits a `skipFrame()` command.
 * Calling `beginFrame()` on every 60–120 Hz Choreographer VSync tick during a stall adds
 * unnecessary command-buffer churn and accelerates exhaustion of Filament Vulkan's 90-age
 * window (`MAX_ACTIVE = 90`).
 *
 * This guard introduces a bounded VSync-tick cooldown after consecutive skipped frames and
 * resets immediately on the first accepted `beginFrame()`, so normal rendering has zero
 * overhead while stalled GPUs get breathing room to drain in-flight command buffers.
 */
internal class FilamentBeginFrameBackoff {
    var consecutiveSkippedFrames: Long = 0L
        private set

    var remainingCooldownTicks: Int = 0
        private set

    var deferredTickCount: Long = 0L
        private set

    /**
     * Returns `true` when the caller may invoke `renderer.beginFrame()` on the current
     * Choreographer VSync tick, or `false` when a backoff cooldown tick is active.
     *
     * Panorama cubemap capture bypasses cooldown so multi-face captures do not stall.
     */
    fun shouldAttemptBeginFrame(bypassForCapture: Boolean = false): Boolean {
        if (bypassForCapture) return true
        if (remainingCooldownTicks > 0) {
            remainingCooldownTicks--
            deferredTickCount++
            return false
        }
        return true
    }

    /** Record that `renderer.beginFrame()` returned `true` and clear any active backoff. */
    fun onBeginFrameAccepted() {
        consecutiveSkippedFrames = 0L
        remainingCooldownTicks = 0
    }

    /** Record that `renderer.beginFrame()` returned `false` and arm bounded cooldown ticks. */
    fun onBeginFrameSkipped() {
        consecutiveSkippedFrames++
        remainingCooldownTicks = cooldownTicksForConsecutiveSkips(consecutiveSkippedFrames)
    }

    /** Clear all backoff state on lifecycle boundaries (`start()`, `stop()`, surface changes). */
    fun reset() {
        consecutiveSkippedFrames = 0L
        remainingCooldownTicks = 0
    }

    /**
     * Returns `true` when optional multi-pass offscreen or secondary-swapchain work
     * (such as sky GGX prefilter ticks or secondary external mirror frames) should be
     * deferred to avoid overloading a saturated GPU command queue.
     */
    fun shouldDeferOptionalWork(gpuFallenBehind: Boolean): Boolean = gpuFallenBehind || consecutiveSkippedFrames > 0L

    companion object {
        internal const val MAX_COOLDOWN_TICKS: Int = 3

        internal fun cooldownTicksForConsecutiveSkips(consecutiveSkips: Long): Int = when {
            consecutiveSkips <= 1L -> 0
            consecutiveSkips <= 3L -> 1
            consecutiveSkips <= 5L -> 2
            else -> MAX_COOLDOWN_TICKS
        }
    }
}
