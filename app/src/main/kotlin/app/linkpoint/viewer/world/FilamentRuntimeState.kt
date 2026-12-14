package app.linkpoint.viewer.world

/**
 * Process-wide lifecycle status of native Filament (`libfilament-jni.so`) initialization.
 *
 * Tracked independently of [app.linkpoint.viewer.LinkpointApp] so pure-Kotlin probes and
 * downstream 3D renderer entry points (`RenderBackendProbe`, `WorldScreen`, `PlanetScreen`)
 * can degrade gracefully to OpenGL ES or a safe UI fallback if `Filament.init()` failed
 * during `Application.onCreate`.
 */
enum class FilamentInitStatus {
    /** `Filament.init()` has not been attempted in this process (e.g., JVM unit tests). */
    NOT_ATTEMPTED,

    /** `Filament.init()` completed successfully. */
    INITIALIZED,

    /** `Filament.init()` threw an error or exception (e.g., `UnsatisfiedLinkError`). */
    FAILED,
}

object FilamentRuntimeState {
    @Volatile
    var status: FilamentInitStatus = FilamentInitStatus.NOT_ATTEMPTED
        private set

    @Volatile
    var initError: Throwable? = null
        private set

    val isInitialized: Boolean
        get() = status == FilamentInitStatus.INITIALIZED

    val hasFailed: Boolean
        get() = status == FilamentInitStatus.FAILED

    fun markInitialized() {
        initError = null
        status = FilamentInitStatus.INITIALIZED
    }

    fun markFailed(error: Throwable) {
        initError = error
        status = FilamentInitStatus.FAILED
    }

    internal fun resetForTesting() {
        initError = null
        status = FilamentInitStatus.NOT_ATTEMPTED
    }
}
