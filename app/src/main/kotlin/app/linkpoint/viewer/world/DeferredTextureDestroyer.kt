package app.linkpoint.viewer.world

import com.google.android.filament.Engine
import com.google.android.filament.Texture
import java.util.IdentityHashMap

/**
 * Pure-Kotlin frame-delayed texture destruction queue with O(1) double-destroy protection.
 *
 * Filament 1.81 executes rendering commands asynchronously on its backend thread across multiple
 * in-flight swapchain frames. Destroying an `FTexture` immediately after rebinding `MaterialInstance`,
 * `Skybox`, `IndirectLight`, or `RenderTarget` handles on the render thread can still race with
 * in-flight backend commands or trigger `Postcondition in handleCast:131 — use-after-free of Handle
 * with tag=FTexture` if the same texture is destroyed twice or still referenced by a queued frame.
 *
 * Consumers must:
 * 1. Rebind/detach every live `MaterialInstance`, `Skybox`, `IndirectLight`, and `RenderTarget`
 *    referencing the texture before calling [enqueue].
 * 2. Refuse to bind any texture where [isPendingDestroy] returns true.
 * 3. Call [onFrameCompleted] after each `Renderer.endFrame()` completes.
 * 4. Call [flushAll] after `Engine.flushAndWait()` (e.g. background trim) and during renderer
 *    teardown before `Engine.destroy()`.
 */
internal class DeferredTextureDestroyQueue<T : Any>(
    private val frameDelay: Int = DEFAULT_FRAME_DELAY,
    private val isAlive: (T) -> Boolean,
    private val destroy: (T) -> Unit,
) {
    private data class PendingEntry<T : Any>(
        val texture: T,
        val retireAfterFrame: Long,
    )

    private val queue = ArrayDeque<PendingEntry<T>>()
    private val pendingSet: MutableMap<T, Boolean> = IdentityHashMap()
    private var completedFrames: Long = 0L

    init {
        require(frameDelay >= 0) { "frameDelay must be non-negative (was $frameDelay)" }
    }

    /** Number of textures currently waiting for in-flight frames to complete before destruction. */
    val pendingCount: Int get() = pendingSet.size

    /** True while [texture] is queued for deferred destruction and must not be bound to any material. */
    fun isPendingDestroy(texture: T): Boolean = pendingSet.containsKey(texture)

    /**
     * Enqueue [texture] for destruction after [frameDelay] completed frames.
     * Returns false without enqueuing if [texture] is already destroyed or already pending.
     */
    fun enqueue(texture: T): Boolean {
        if (!isAlive(texture) || pendingSet.containsKey(texture)) return false
        pendingSet[texture] = true
        queue.addLast(PendingEntry(texture, completedFrames + frameDelay))
        return true
    }

    /**
     * Advance the completed-frame counter and destroy all queued textures whose frame delay has
     * elapsed. Returns the number of textures actually destroyed during this drain.
     */
    fun onFrameCompleted(): Int {
        completedFrames++
        var destroyedCount = 0
        while (queue.isNotEmpty() && queue.first().retireAfterFrame <= completedFrames) {
            val entry = queue.removeFirst()
            if (pendingSet.remove(entry.texture) != null && isAlive(entry.texture)) {
                destroy(entry.texture)
                destroyedCount++
            }
        }
        return destroyedCount
    }

    /**
     * Immediately destroy all remaining pending textures (safe after `engine.flushAndWait()` or
     * during final teardown once all referencing materials/skyboxes/targets are destroyed).
     */
    fun flushAll(): Int {
        var destroyedCount = 0
        while (queue.isNotEmpty()) {
            val entry = queue.removeFirst()
            if (pendingSet.remove(entry.texture) != null && isAlive(entry.texture)) {
                destroy(entry.texture)
                destroyedCount++
            }
        }
        pendingSet.clear()
        return destroyedCount
    }

    /**
     * Immediately destroy [texture] (deduplicating any pending queue entry) with double-destroy
     * protection. Intended for teardown or never-bound error-cleanup textures.
     */
    fun destroyImmediately(texture: T): Boolean {
        val _ = pendingSet.remove(texture)
        if (!isAlive(texture)) return false
        destroy(texture)
        return true
    }

    companion object {
        /**
         * Wait for 3 completed frames (matching Android's triple-buffered swapchain + Filament's
         * async backend command stream) before calling `engine.destroyTexture`.
         */
        const val DEFAULT_FRAME_DELAY = 3
    }
}

/**
 * Filament [Texture] lifetime coordinator backed by [DeferredTextureDestroyQueue].
 * Must be accessed strictly on the Filament render thread.
 */
class FilamentTextureDestroyer(
    private val engine: Engine,
    frameDelay: Int = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY,
) {
    private val queue = DeferredTextureDestroyQueue<Texture>(
        frameDelay = frameDelay,
        isAlive = { safeTextureNativeObject(it) != 0L },
        destroy = { tex ->
            if (safeTextureNativeObject(tex) != 0L) {
                engine.destroyTexture(tex)
            }
        },
    )

    /** Number of retired Filament textures currently awaiting safe destruction. */
    val pendingCount: Int get() = queue.pendingCount

    /** True while [texture] is retired and waiting for deferred destruction. */
    fun isPendingDestroy(texture: Texture): Boolean = queue.isPendingDestroy(texture)

    /** Schedule [texture] for deferred destruction after in-flight Filament frames complete. */
    fun enqueue(texture: Texture) {
        val _ = queue.enqueue(texture)
    }

    /** Advance the completed-frame watermark after `Renderer.endFrame()` and destroy aged textures. */
    fun onFrameCompleted() {
        val _ = queue.onFrameCompleted()
    }

    /** Destroy all pending textures immediately (call after `engine.flushAndWait()` or at teardown). */
    fun flushAll() {
        val _ = queue.flushAll()
    }

    /** Destroy [texture] immediately with double-destroy protection (teardown / never-bound cleanup). */
    fun destroyImmediately(texture: Texture) {
        val _ = queue.destroyImmediately(texture)
    }
}
