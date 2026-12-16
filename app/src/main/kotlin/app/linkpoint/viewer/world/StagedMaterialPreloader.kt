package app.linkpoint.viewer.world

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Pure-Kotlin coordinator for staged renderer initialization and incremental optional material
 * attachment with structured coroutine cancellation.
 *
 * Used by `WorldScreen`'s `LaunchedEffect(renderEngineBackend)` so backend switching or leaving
 * `WorldScreen` cleanly cancels in-flight background asset I/O, shader compilation, and pending
 * Filament variant warmup callbacks without touching Filament's main-thread `Engine` off-thread
 * or after disposal.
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
            try {
                for (name in optionalNames) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val payload = prepareOptional(name)
                        currentCoroutineContext().ensureActive()
                        if (attachOptional(engine, name, payload)) {
                            currentCoroutineContext().ensureActive()
                            warmOptionalVariant(engine, name)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        // An optional material must never take the whole viewport
                        // down: skip it and keep staging the rest. The engine is
                        // already published and renders without this material.
                        onOptionalFailure(name, t)
                    }
                }
            } catch (e: CancellationException) {
                cancelPendingWarmups(engine)
                throw e
            }
        }
        return engine
    }
}
