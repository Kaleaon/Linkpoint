package app.linkpoint.viewer.world

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Thread-safe, one-shot gate for Filament first-frame backend completion signaling.
 *
 * Ensures [onFirstFrameRendered] fires at most once when the backend finishes rendering the
 * first frame, releases the closure immediately afterward, and suppresses any late backend
 * callback once [markDestroyed] has been invoked during renderer teardown.
 */
internal class FirstFrameSignalGate {
    private val lock = Any()
    private var listener: (() -> Unit)? = null

    @Volatile var hasCompleted: Boolean = false
        private set

    private var destroyed: Boolean = false

    var onFirstFrameRendered: (() -> Unit)?
        get() = synchronized(lock) { listener }
        set(value) {
            val invokeNow = synchronized(lock) {
                if (destroyed) {
                    listener = null
                    null
                } else if (hasCompleted && value != null) {
                    listener = null
                    value
                } else {
                    listener = value
                    null
                }
            }
            invokeNow?.invoke()
        }

    /**
     * Record that Filament's backend completed a frame on the window SwapChain.
     *
     * Returns `true` if this call transitioned the gate to completed and dispatched any
     * registered listener, or `false` if already completed or destroyed.
     */
    fun onBackendFrameCompleted(): Boolean {
        val callback = synchronized(lock) {
            if (destroyed || hasCompleted) {
                return false
            }
            hasCompleted = true
            val current = listener
            listener = null
            current
        }
        callback?.invoke()
        return true
    }

    /** Suppress future first-frame callbacks and release any retained listener reference. */
    fun markDestroyed() {
        synchronized(lock) {
            destroyed = true
            listener = null
        }
    }
}

/**
 * Pure-Kotlin coordinator for staged renderer initialization and incremental optional material
 * attachment with structured coroutine cancellation.
 *
 * Used by `WorldScreen`'s `LaunchedEffect(renderEngineBackend, filamentGraphicsApi)` so backend
 * switching or leaving `WorldScreen` cleanly cancels in-flight background asset I/O, shader
 * compilation, and pending Filament variant warmup callbacks without touching Filament's
 * main-thread `Engine` off-thread or after disposal.
 */
internal object StagedMaterialPreloader {
    /**
     * Guard a staged renderer initialization attempt with a crash-recovery marker.
     *
     * When [shouldTrack] is true, [beginAttempt] is invoked synchronously before [block] runs.
     * Callers invoke the supplied `markAttemptComplete` callback only after optional material
     * staging and the first rendered frame complete, or immediately when falling back to a
     * non-Filament engine. If the coroutine is cancelled via [CancellationException] before
     * completion (for example, navigating away from `WorldScreen` or switching backends during
     * preload, staging, or while waiting for the first frame), [completeAttempt] is invoked so
     * normal cancellation never leaves a stale crash marker behind, whereas an uncaught native
     * crash / process death still leaves the marker intact for next-launch recovery.
     */
    suspend fun <T> withRenderAttemptGuard(
        shouldTrack: Boolean,
        beginAttempt: () -> Unit,
        completeAttempt: () -> Unit,
        block: suspend (markAttemptComplete: () -> Unit) -> T,
    ): T {
        var attemptActive = false
        if (shouldTrack) {
            beginAttempt()
            attemptActive = true
        }
        val markAttemptComplete: () -> Unit = {
            if (attemptActive) {
                attemptActive = false
                completeAttempt()
            }
        }
        return try {
            block(markAttemptComplete)
        } catch (e: CancellationException) {
            markAttemptComplete()
            throw e
        }
    }

    /**
     * Single entry point coordinating render-attempt crash-marker arming/disarming, `isActive`
     * viewport gating, staged optional material loading, non-Filament fallback short-circuiting,
     * and awaiting Filament's first backend-completed frame.
     *
     * - When [shouldTrack] is true, the marker is armed synchronously only if [isActive] is
     *   currently `true`. If `WorldScreen` is mounted with `isActive = false` (for example while
     *   Graphics Settings is open and `syncWorldRenderState` calls `renderer.stop()`), the marker
     *   is not armed until [isActive] transitions to `true`.
     * - If [isActive] transitions from `true` to `false` before optional staging and the first
     *   frame complete, the marker is disarmed immediately so normal process termination while
     *   hidden never triggers a false fallback to OpenGL ES.
     * - If [isActive] returns to `true` before the current engine finishes its first frame, the
     *   marker is re-armed and remains armed until both optional staging and the first backend
     *   frame complete.
     * - If [requiresFirstFrame] returns `false` (for example after falling back to OpenGL ES),
     *   the marker is disarmed immediately in [onEngineReady] without waiting for a first frame.
     */
    suspend fun <E> coordinateRenderAttempt(
        shouldTrack: Boolean,
        isActive: StateFlow<Boolean>,
        beginAttempt: () -> Unit,
        completeAttempt: () -> Unit,
        needsCorePreload: Boolean = false,
        shouldPreloadCore: () -> Boolean = { needsCorePreload },
        prepareAttempt: suspend () -> Unit = {},
        optionalNames: List<String> = Materials.OPTIONAL_MATERIAL_NAMES,
        resolveOptionalNames: () -> List<String> = { optionalNames },
        preloadCore: suspend () -> Map<String, PreparedMaterialPayload>,
        createEngine: (Map<String, PreparedMaterialPayload>?) -> E,
        requiresFirstFrame: (E) -> Boolean,
        attachFirstFrameListener: (E, () -> Unit) -> Unit,
        onEngineReady: (E) -> Unit,
        prepareOptional: suspend (String) -> PreparedMaterialPayload,
        attachOptional: (E, String, PreparedMaterialPayload) -> Boolean,
        warmOptionalVariant: (E, String) -> Unit = { _, _ -> },
        cancelPendingWarmups: (E) -> Unit = {},
        onOptionalFailure: (String, Throwable) -> Unit = { _, _ -> },
        onInitFailureFallback: ((Throwable) -> E)? = null,
    ): E {
        val markerLock = Any()
        var attemptArmed = false
        var attemptFinished = false

        fun armIfNeeded() {
            val shouldArm = synchronized(markerLock) {
                if (shouldTrack && !attemptFinished && !attemptArmed) {
                    attemptArmed = true
                    true
                } else {
                    false
                }
            }
            if (shouldArm) {
                beginAttempt()
            }
        }

        fun disarmIfArmed() {
            val shouldDisarm = synchronized(markerLock) {
                if (attemptArmed) {
                    attemptArmed = false
                    true
                } else {
                    false
                }
            }
            if (shouldDisarm) {
                completeAttempt()
            }
        }

        return withRenderAttemptGuard(
            shouldTrack = shouldTrack,
            beginAttempt = {
                if (isActive.value) {
                    armIfNeeded()
                }
            },
            completeAttempt = {
                disarmIfArmed()
            },
        ) { markAttemptComplete ->
            fun finishAttempt() {
                synchronized(markerLock) {
                    attemptFinished = true
                }
                markAttemptComplete()
            }

            coroutineScope {
                val activeWatcher = if (shouldTrack) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        isActive.collect { active ->
                            if (active) {
                                armIfNeeded()
                            } else {
                                disarmIfArmed()
                            }
                        }
                    }
                } else {
                    null
                }
                val firstFrameRendered = CompletableDeferred<Unit>()
                try {
                    currentCoroutineContext().ensureActive()
                    prepareAttempt()
                    val engine = initializeAndStageOptional(
                        needsCorePreload = shouldPreloadCore(),
                        optionalNames = resolveOptionalNames(),
                        preloadCore = preloadCore,
                        createEngine = createEngine,
                        onEngineReady = { activeEngine ->
                            if (requiresFirstFrame(activeEngine)) {
                                attachFirstFrameListener(activeEngine) {
                                    val _ = firstFrameRendered.complete(Unit)
                                }
                            } else {
                                finishAttempt()
                            }
                            onEngineReady(activeEngine)
                        },
                        shouldStageOptional = requiresFirstFrame,
                        prepareOptional = prepareOptional,
                        attachOptional = attachOptional,
                        warmOptionalVariant = warmOptionalVariant,
                        cancelPendingWarmups = cancelPendingWarmups,
                        onOptionalFailure = onOptionalFailure,
                    )
                    if (requiresFirstFrame(engine)) {
                        firstFrameRendered.await()
                        finishAttempt()
                    }
                    engine
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    val fallbackHandler = onInitFailureFallback ?: throw t
                    val fallbackEngine = fallbackHandler(t)
                    finishAttempt()
                    fallbackEngine
                } finally {
                    activeWatcher?.cancel()
                }
            }
        }
    }

    /**
     * Execute staged initialization:
     * 1. Preload core material payloads off-main-thread when [needsCorePreload] is true.
     * 2. Construct the engine on the caller's (main) dispatcher after verifying coroutine liveness.
     * 3. Publish the engine via [onEngineReady].
     * 4. Incrementally prepare and attach each optional material in [optionalNames], triggering
     *    background shader variant warmup via [warmOptionalVariant] immediately after each
     *    successful attach and cancelling pending warmup callbacks via [cancelPendingWarmups]
     *    if the coroutine is cancelled.
     */
    suspend fun <E> initializeAndStageOptional(
        needsCorePreload: Boolean,
        optionalNames: List<String> = Materials.OPTIONAL_MATERIAL_NAMES,
        preloadCore: suspend () -> Map<String, PreparedMaterialPayload>,
        createEngine: (Map<String, PreparedMaterialPayload>?) -> E,
        onEngineReady: (E) -> Unit,
        shouldStageOptional: (E) -> Boolean,
        prepareOptional: suspend (String) -> PreparedMaterialPayload,
        attachOptional: (E, String, PreparedMaterialPayload) -> Boolean,
        warmOptionalVariant: (E, String) -> Unit = { _, _ -> },
        cancelPendingWarmups: (E) -> Unit = {},
        onOptionalFailure: (String, Throwable) -> Unit = { _, _ -> },
    ): E {
        val corePayloads = if (needsCorePreload) {
            currentCoroutineContext().ensureActive()
            preloadCore()
        } else {
            null
        }
        currentCoroutineContext().ensureActive()
        val engine = createEngine(corePayloads)
        onEngineReady(engine)

        if (shouldStageOptional(engine)) {
            val _ = stageMissingMaterials(
                engine = engine,
                missingNames = optionalNames,
                prepareMaterial = prepareOptional,
                attachMaterial = attachOptional,
                warmMaterialVariant = warmOptionalVariant,
                cancelPendingWarmups = cancelPendingWarmups,
                onMaterialFailure = onOptionalFailure,
            )
        }
        return engine
    }

    /**
     * Incrementally prepare off-main-thread payloads, attach each material in [missingNames] on
     * the caller's dispatcher, and schedule background shader variant warmup immediately after
     * each successful attach. Returns the list of material names that were newly attached.
     *
     * Used both for initial optional material staging and for runtime [app.linkpoint.core.DeviceTier]
     * upgrades that enable previously skipped optional materials or `prim_mirror`.
     */
    suspend fun <E> stageMissingMaterials(
        engine: E,
        missingNames: List<String>,
        prepareMaterial: suspend (String) -> PreparedMaterialPayload,
        attachMaterial: (E, String, PreparedMaterialPayload) -> Boolean,
        warmMaterialVariant: (E, String) -> Unit = { _, _ -> },
        cancelPendingWarmups: (E) -> Unit = {},
        onMaterialFailure: (String, Throwable) -> Unit = { _, _ -> },
    ): List<String> {
        if (missingNames.isEmpty()) return emptyList()
        val attached = mutableListOf<String>()
        try {
            for (name in missingNames) {
                currentCoroutineContext().ensureActive()
                try {
                    val payload = prepareMaterial(name)
                    currentCoroutineContext().ensureActive()
                    if (attachMaterial(engine, name, payload)) {
                        attached += name
                        currentCoroutineContext().ensureActive()
                        warmMaterialVariant(engine, name)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // An optional or deferred material must never take the whole viewport
                    // down: skip it and keep staging the rest. The engine is already
                    // published and renders without this material.
                    onMaterialFailure(name, t)
                }
            }
        } catch (e: CancellationException) {
            cancelPendingWarmups(engine)
            throw e
        }
        return attached
    }
}
