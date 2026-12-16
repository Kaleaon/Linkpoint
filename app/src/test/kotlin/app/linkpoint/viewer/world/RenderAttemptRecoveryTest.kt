package app.linkpoint.viewer.world

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral tests for the Filament render-attempt crash-recovery marker,
 * fallback status preservation across WorldScreen startup and async GPU
 * capability refresh, and staged optional-material failures staying non-fatal.
 */
class RenderAttemptRecoveryTest {

    @Test
    fun interruptedFilamentAttemptRecoversToGles() {
        val marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES)
        val detail = RenderBackendProbe.interruptedRenderAttemptDetail(
            marker = marker,
            persistedBackend = RenderEngineBackend.FILAMENT,
        )
        assertNotNull(detail)
        assertTrue(detail!!.contains("OpenGL ES"))
    }

    @Test
    fun noRecoveryWithoutMarkerOrAfterSwitchingToGles() {
        assertNull(
            RenderBackendProbe.interruptedRenderAttemptDetail(
                marker = "",
                persistedBackend = RenderEngineBackend.FILAMENT,
            ),
        )
        assertNull(
            RenderBackendProbe.interruptedRenderAttemptDetail(
                marker = null,
                persistedBackend = RenderEngineBackend.FILAMENT,
            ),
        )
        assertNull(
            RenderBackendProbe.interruptedRenderAttemptDetail(
                marker = "garbage",
                persistedBackend = RenderEngineBackend.FILAMENT,
            ),
        )
        assertNull(
            RenderBackendProbe.interruptedRenderAttemptDetail(
                marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN),
                persistedBackend = RenderEngineBackend.OPENGL_ES,
            ),
        )
    }

    @Test
    fun mergeRenderBackendStatusPreservesCrashRecoveryFallbackAcrossWorldScreenStartup() {
        val coldCapability = VulkanCapabilityInfo(
            supported = true,
            major = 1,
            minor = 3,
            patch = 0,
            hardwareLevel = 1,
            sdkInt = 35,
            gpuRenderer = "",
        )
        val crashRecoveryFallback = RenderBackendProbe.buildInitFailureFallback(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            error = IllegalStateException("previous Filament (OpenGL ES) start did not finish"),
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
            vulkanCapability = coldCapability,
        )
        val probedCapability = coldCapability.copy(gpuRenderer = "Immortalis-G925")
        val worldScreenGlesStatus = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.OPENGL_ES,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
            vulkanCapability = probedCapability,
        )

        val merged = RenderBackendProbe.mergeRenderBackendStatus(
            current = crashRecoveryFallback,
            incoming = worldScreenGlesStatus,
        )

        assertTrue(merged.fallbackOccurred)
        assertTrue(merged.showFallbackBanner)
        assertEquals(RenderEngineBackend.FILAMENT, merged.requestedBackend)
        assertEquals(RenderEngineBackend.OPENGL_ES, merged.activeBackend)
        assertEquals(crashRecoveryFallback.fallbackReason, merged.fallbackReason)
        assertEquals("Immortalis-G925", merged.vulkanCapability.gpuRenderer)
    }

    @Test
    fun mergeRenderBackendStatusPreservesDismissalStateWhileKeepingSettingsNotice() {
        val dismissedFallback = RenderBackendProbe.buildInitFailureFallback(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            error = IllegalStateException("previous Filament (OpenGL ES) start did not finish"),
        ).copy(noticeDismissed = true)
        val incomingGles = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.OPENGL_ES,
            glesMajor = 3,
            glesMinor = 2,
        )

        val merged = RenderBackendProbe.mergeRenderBackendStatus(
            current = dismissedFallback,
            incoming = incomingGles,
        )

        assertTrue(merged.fallbackOccurred)
        assertTrue(merged.noticeDismissed)
        assertFalse(merged.showFallbackBanner)
        assertEquals(dismissedFallback.fallbackReason, merged.fallbackReason)
    }

    @Test
    fun mergeRenderBackendStatusAllowsReplacingFallbackWhenFilamentSucceeds() {
        val fallback = RenderBackendProbe.buildInitFailureFallback(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            error = IllegalStateException("previous Filament (OpenGL ES) start did not finish"),
        )
        val filamentSuccess = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
        )

        val merged = RenderBackendProbe.mergeRenderBackendStatus(
            current = fallback,
            incoming = filamentSuccess,
        )

        assertFalse(merged.fallbackOccurred)
        assertNull(merged.fallbackReason)
        assertEquals(RenderEngineBackend.FILAMENT, merged.activeBackend)
    }

    @Test
    fun mergeAsyncCapabilityRefreshPreservesFallbackOnColdGpuCache() {
        val coldCapability = VulkanCapabilityInfo(
            supported = true,
            major = 1,
            minor = 3,
            patch = 0,
            hardwareLevel = 1,
            sdkInt = 35,
            gpuRenderer = "",
        )
        val crashRecoveryFallback = RenderBackendProbe.buildInitFailureFallback(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            error = IllegalStateException("previous Filament (OpenGL ES) start did not finish"),
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
            vulkanCapability = coldCapability,
        )
        val probedCapability = coldCapability.copy(gpuRenderer = "Immortalis-G925")

        val refreshed = RenderBackendProbe.mergeAsyncCapabilityRefresh(
            current = crashRecoveryFallback,
            requestedBackend = RenderEngineBackend.OPENGL_ES,
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = probedCapability,
        )

        assertTrue(refreshed.fallbackOccurred)
        assertTrue(refreshed.showFallbackBanner)
        assertEquals(RenderEngineBackend.FILAMENT, refreshed.requestedBackend)
        assertEquals(RenderEngineBackend.OPENGL_ES, refreshed.activeBackend)
        assertEquals(crashRecoveryFallback.fallbackReason, refreshed.fallbackReason)
        assertEquals("Immortalis-G925", refreshed.vulkanCapability.gpuRenderer)
    }

    @Test
    fun mergeAsyncCapabilityRefreshReevaluatesWhenNoFallbackIsActive() {
        val coldCapability = VulkanCapabilityInfo(
            supported = true,
            major = 1,
            minor = 3,
            patch = 0,
            hardwareLevel = 1,
            sdkInt = 35,
            gpuRenderer = "",
        )
        val initialStatus = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = coldCapability,
        )
        assertEquals(FilamentBackendApi.VULKAN, initialStatus.activeFilamentApi)

        val denylistedCapability = coldCapability.copy(gpuRenderer = "SwiftShader")
        val refreshed = RenderBackendProbe.mergeAsyncCapabilityRefresh(
            current = initialStatus,
            requestedBackend = RenderEngineBackend.FILAMENT,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = denylistedCapability,
        )

        assertFalse(refreshed.fallbackOccurred)
        assertEquals(FilamentBackendApi.OPENGL_ES, refreshed.activeFilamentApi)
        assertEquals("SwiftShader", refreshed.vulkanCapability.gpuRenderer)
    }

    @Test
    fun renderAttemptGuardClearsMarkerOnCoroutineCancellationDuringPreload() = runBlocking {
        var marker = ""
        val preloadStarted = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<Map<String, PreparedMaterialPayload>>()

        val job = launch {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES) },
                completeAttempt = { marker = "" },
            ) { markAttemptComplete ->
                val _ = StagedMaterialPreloader.initializeAndStageOptional(
                    needsCorePreload = true,
                    optionalNames = emptyList(),
                    preloadCore = {
                        val _ = preloadStarted.complete(Unit)
                        neverCompletes.await()
                    },
                    createEngine = { "engine" },
                    onEngineReady = { markAttemptComplete() },
                    shouldStageOptional = { false },
                    prepareOptional = { error("unused") },
                    attachOptional = { _, _, _ -> false },
                )
            }
        }

        preloadStarted.await()
        assertEquals("filament:opengl_es", marker)
        job.cancelAndJoin()
        assertEquals("", marker)
    }

    @Test
    fun renderAttemptGuardLeavesMarkerSetOnUncaughtCrashBeforeCompletion() = runBlocking {
        var marker = ""
        val thrown = runCatching {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = { marker = "" },
            ) { _ ->
                throw UnsatisfiedLinkError("simulated native crash before engine ready")
            }
        }.exceptionOrNull()

        assertTrue(thrown is UnsatisfiedLinkError)
        assertEquals("filament:vulkan", marker)
        assertNotNull(
            RenderBackendProbe.interruptedRenderAttemptDetail(
                marker = marker,
                persistedBackend = RenderEngineBackend.FILAMENT,
            ),
        )
    }

    @Test
    fun renderAttemptGuardIdempotentCompletionAndGlesNoOp() = runBlocking {
        var beginCalls = 0
        var completeCalls = 0

        val cancelledAfterReady = runCatching {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { beginCalls++ },
                completeAttempt = { completeCalls++ },
            ) { markAttemptComplete ->
                markAttemptComplete()
                throw CancellationException("disposed after engine ready")
            }
        }.exceptionOrNull()
        assertTrue(cancelledAfterReady is CancellationException)
        assertEquals(1, beginCalls)
        assertEquals(1, completeCalls)

        StagedMaterialPreloader.withRenderAttemptGuard(
            shouldTrack = false,
            beginAttempt = { beginCalls++ },
            completeAttempt = { completeCalls++ },
        ) { markAttemptComplete ->
            markAttemptComplete()
        }
        assertEquals(1, beginCalls)
        assertEquals(1, completeCalls)
    }

    @Test
    fun renderAttemptMarkerStaysSetDuringOptionalStagingAndBeforeFirstFrame() = runBlocking {
        var marker = ""
        val markerSnapshots = mutableListOf<Pair<String, String>>()
        val firstFrameRendered = CompletableDeferred<Unit>()

        val thrown = runCatching {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = { marker = "" },
            ) { markAttemptComplete ->
                val engine = StagedMaterialPreloader.initializeAndStageOptional(
                    needsCorePreload = false,
                    optionalNames = listOf("water"),
                    preloadCore = { emptyMap() },
                    createEngine = { "filament" },
                    onEngineReady = {
                        markerSnapshots += "onEngineReady" to marker
                    },
                    shouldStageOptional = { it == "filament" },
                    prepareOptional = { name ->
                        markerSnapshots += "prepareOptional:$name" to marker
                        PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                    },
                    attachOptional = { _, name, _ ->
                        markerSnapshots += "attachOptional:$name" to marker
                        true
                    },
                    warmOptionalVariant = { _, name ->
                        markerSnapshots += "warmOptionalVariant:$name" to marker
                    },
                )
                if (engine == "filament") {
                    markerSnapshots += "beforeFirstFrameAwait" to marker
                    val _ = firstFrameRendered.completeExceptionally(
                        UnsatisfiedLinkError("simulated native crash during SwapChain/first frame"),
                    )
                    firstFrameRendered.await()
                    markAttemptComplete()
                }
            }
        }.exceptionOrNull()

        assertTrue(thrown is UnsatisfiedLinkError)
        assertEquals(
            listOf(
                "onEngineReady" to "filament:vulkan",
                "prepareOptional:water" to "filament:vulkan",
                "attachOptional:water" to "filament:vulkan",
                "warmOptionalVariant:water" to "filament:vulkan",
                "beforeFirstFrameAwait" to "filament:vulkan",
            ),
            markerSnapshots,
        )
        assertEquals("filament:vulkan", marker)
        assertNotNull(
            RenderBackendProbe.interruptedRenderAttemptDetail(
                marker = marker,
                persistedBackend = RenderEngineBackend.FILAMENT,
            ),
        )
    }

    @Test
    fun renderAttemptGuardClearsMarkerOnCancellationWhileWaitingForFirstFrame() = runBlocking {
        var marker = ""
        var completeCalls = 0
        val waitingForFirstFrame = CompletableDeferred<Unit>()
        val firstFrameRendered = CompletableDeferred<Unit>()

        val job = launch {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
            ) { markAttemptComplete ->
                val engine = StagedMaterialPreloader.initializeAndStageOptional(
                    needsCorePreload = false,
                    optionalNames = listOf("sky"),
                    preloadCore = { emptyMap() },
                    createEngine = { "filament" },
                    onEngineReady = { },
                    shouldStageOptional = { it == "filament" },
                    prepareOptional = { name ->
                        PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                    },
                    attachOptional = { _, _, _ -> true },
                )
                if (engine == "filament") {
                    val _ = waitingForFirstFrame.complete(Unit)
                    firstFrameRendered.await()
                    markAttemptComplete()
                }
            }
        }

        waitingForFirstFrame.await()
        assertEquals("filament:opengl_es", marker)
        assertEquals(0, completeCalls)
        job.cancelAndJoin()
        assertEquals("", marker)
        assertEquals(1, completeCalls)
    }

    @Test
    fun renderAttemptMarkerClearsOnceAfterOptionalStagingThenFirstFrame() = runBlocking {
        var marker = ""
        var completeCalls = 0
        val stagingFinished = CompletableDeferred<Unit>()
        val firstFrameRendered = CompletableDeferred<Unit>()

        val job = launch {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
            ) { markAttemptComplete ->
                val engine = StagedMaterialPreloader.initializeAndStageOptional(
                    needsCorePreload = false,
                    optionalNames = listOf("water", "terrain"),
                    preloadCore = { emptyMap() },
                    createEngine = { "filament" },
                    onEngineReady = { },
                    shouldStageOptional = { it == "filament" },
                    prepareOptional = { name ->
                        PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                    },
                    attachOptional = { _, _, _ -> true },
                )
                if (engine == "filament") {
                    val _ = stagingFinished.complete(Unit)
                    firstFrameRendered.await()
                    markAttemptComplete()
                }
            }
        }

        stagingFinished.await()
        assertEquals("filament:vulkan", marker)
        assertEquals(0, completeCalls)

        val _ = firstFrameRendered.complete(Unit)
        job.join()
        assertEquals("", marker)
        assertEquals(1, completeCalls)
    }

    @Test
    fun renderAttemptMarkerClearsOnceWhenFirstFrameCompletesBeforeOptionalStagingEnds() = runBlocking {
        var marker = ""
        var completeCalls = 0
        val optionalStarted = CompletableDeferred<Unit>()
        val allowOptionalToFinish = CompletableDeferred<Unit>()
        val firstFrameRendered = CompletableDeferred<Unit>()

        val job = launch {
            StagedMaterialPreloader.withRenderAttemptGuard(
                shouldTrack = true,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
            ) { markAttemptComplete ->
                val engine = StagedMaterialPreloader.initializeAndStageOptional(
                    needsCorePreload = false,
                    optionalNames = listOf("water"),
                    preloadCore = { emptyMap() },
                    createEngine = { "filament" },
                    onEngineReady = { },
                    shouldStageOptional = { it == "filament" },
                    prepareOptional = { name ->
                        val _ = optionalStarted.complete(Unit)
                        allowOptionalToFinish.await()
                        PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                    },
                    attachOptional = { _, _, _ -> true },
                )
                if (engine == "filament") {
                    firstFrameRendered.await()
                    markAttemptComplete()
                }
            }
        }

        optionalStarted.await()
        // First frame renders before optional staging finishes: marker must stay set until staging finishes.
        val _ = firstFrameRendered.complete(Unit)
        assertEquals("filament:vulkan", marker)
        assertEquals(0, completeCalls)

        val _ = allowOptionalToFinish.complete(Unit)
        job.join()
        assertEquals("", marker)
        assertEquals(1, completeCalls)
    }

    @Test
    fun renderAttemptMarkerClearsImmediatelyOnNonFilamentFallback() = runBlocking {
        var marker = ""
        var completeCalls = 0
        val firstFrameRendered = CompletableDeferred<Unit>()

        StagedMaterialPreloader.withRenderAttemptGuard(
            shouldTrack = true,
            beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES) },
            completeAttempt = {
                completeCalls++
                marker = ""
            },
        ) { markAttemptComplete ->
            val engine = StagedMaterialPreloader.initializeAndStageOptional(
                needsCorePreload = false,
                optionalNames = listOf("water"),
                preloadCore = { emptyMap() },
                createEngine = { "gles_fallback" },
                onEngineReady = { activeEngine ->
                    if (activeEngine != "filament") {
                        markAttemptComplete()
                    }
                },
                shouldStageOptional = { it == "filament" },
                prepareOptional = { error("should not stage optional for GLES fallback") },
                attachOptional = { _, _, _ -> false },
            )
            if (engine == "filament") {
                firstFrameRendered.await()
                markAttemptComplete()
            }
        }

        assertEquals("", marker)
        assertEquals(1, completeCalls)
    }

    @Test
    fun optionalMaterialFailureDoesNotAbortStaging() = runBlocking {
        val attached = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val engine = StagedMaterialPreloader.initializeAndStageOptional(
            needsCorePreload = false,
            optionalNames = listOf("broken", "good"),
            preloadCore = { emptyMap() },
            createEngine = { "engine" },
            onEngineReady = { },
            shouldStageOptional = { true },
            prepareOptional = { name ->
                if (name == "broken") throw IllegalStateException("compile failed")
                PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
            },
            attachOptional = { _, name, _ ->
                attached += name
                true
            },
            onOptionalFailure = { name, _ -> failures += name },
        )
        assertEquals("engine", engine)
        assertEquals(listOf("broken"), failures)
        assertEquals(listOf("good"), attached)
    }
}
