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
                    val payload = prepareOptional(name)
                    currentCoroutineContext().ensureActive()
                    if (attachOptional(engine, name, payload)) {
                        currentCoroutineContext().ensureActive()
                        warmOptionalVariant(engine, name)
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
