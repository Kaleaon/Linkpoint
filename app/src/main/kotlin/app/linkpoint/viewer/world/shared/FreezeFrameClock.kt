package app.linkpoint.viewer.world.shared

/**
 * Shared simulation clock and automatic-unfreeze policy used by both Filament
 * (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`) backends to implement
 * Firestorm / Official Second Life Viewer Freeze Frame parity.
 *
 * When [frozen] is `true`, [elapsedSeconds] and [envTimeSeconds] remain constant
 * and [advance] returns `0f` so local avatars, Animesh, flexi prims, texture
 * animations, water surfaces, weather, and particles stay paused while camera
 * controls, EEP sky/sun adjustments, shadows, and post-processing remain live.
 */
internal class FreezeFrameClock {
    var elapsedSeconds: Float = 0f
        private set

    var envTimeSeconds: Float = 0f
        private set

    private var wasFrozen: Boolean = false

    /**
     * Advance simulation clocks by [dtSeconds] when [frozen] is `false`.
     * Returns the effective simulation delta (`0f` while frozen).
     */
    fun advance(dtSeconds: Float, frozen: Boolean): Float {
        if (frozen) {
            wasFrozen = true
            return 0f
        }
        val clampedDt = if (dtSeconds.isFinite() && dtSeconds > 0f) dtSeconds else 0f
        elapsedSeconds += clampedDt
        envTimeSeconds += clampedDt
        return clampedDt
    }

    /**
     * Returns `true` exactly once when transitioning from frozen (`true`) back to
     * running (`false`), signalling the renderer to force a clean scene resync for
     * network updates accumulated while frozen.
     */
    fun consumeResumeEdge(frozen: Boolean): Boolean {
        if (frozen) {
            wasFrozen = true
            return false
        }
        if (wasFrozen) {
            wasFrozen = false
            return true
        }
        return false
    }

    companion object {
        /**
         * Returns `true` when an active Freeze Frame session must be automatically
         * cleared so the user is never stranded in a paused scene.
         */
        fun shouldAutoUnfreeze(
            regionChanged: Boolean = false,
            videoRecordingStarting: Boolean = false,
            teleportActive: Boolean = false,
            sessionDisconnected: Boolean = false,
        ): Boolean = regionChanged || videoRecordingStarting || teleportActive || sessionDisconnected
    }
}
