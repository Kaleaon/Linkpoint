package app.linkpoint.viewer.world

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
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
        assertFalse(initialStatus.fallbackOccurred)
        assertEquals(FilamentBackendApi.OPENGL_ES, initialStatus.activeFilamentApi)

        val verifiedCapability = coldCapability.copy(gpuRenderer = "Immortalis-G925")
        val verifiedStatus = RenderBackendProbe.mergeAsyncCapabilityRefresh(
            current = initialStatus,
            requestedBackend = RenderEngineBackend.FILAMENT,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = verifiedCapability,
        )
        assertFalse(verifiedStatus.fallbackOccurred)
        assertEquals(FilamentBackendApi.VULKAN, verifiedStatus.activeFilamentApi)
        assertEquals("Immortalis-G925", verifiedStatus.vulkanCapability.gpuRenderer)

        val denylistedCapability = coldCapability.copy(gpuRenderer = "SwiftShader")
        val refreshed = RenderBackendProbe.mergeAsyncCapabilityRefresh(
            current = verifiedStatus,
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
        val stagingFinished = CompletableDeferred<Unit>()
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = MutableStateFlow(true),
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = { marker = "" },
                needsCorePreload = false,
                optionalNames = listOf("water"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = {
                    markerSnapshots += "onEngineReady" to marker
                },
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
                    val _ = stagingFinished.complete(Unit)
                },
            )
        }

        stagingFinished.await()
        yield()
        markerSnapshots += "waitingForFirstFrame" to marker
        assertEquals(
            listOf(
                "onEngineReady" to "filament:vulkan",
                "prepareOptional:water" to "filament:vulkan",
                "attachOptional:water" to "filament:vulkan",
                "warmOptionalVariant:water" to "filament:vulkan",
                "waitingForFirstFrame" to "filament:vulkan",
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

        assertTrue(gate.onBackendFrameCompleted())
        job.join()
        assertEquals("", marker)
    }

    @Test
    fun renderAttemptGuardClearsMarkerOnCancellationWhileWaitingForFirstFrame() = runBlocking {
        var marker = ""
        var completeCalls = 0
        val stagingFinished = CompletableDeferred<Unit>()
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = MutableStateFlow(true),
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
                needsCorePreload = false,
                optionalNames = listOf("sky"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = { },
                prepareOptional = { name ->
                    PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                },
                attachOptional = { _, _, _ ->
                    val _ = stagingFinished.complete(Unit)
                    true
                },
            )
        }

        stagingFinished.await()
        yield()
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
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = MutableStateFlow(true),
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
                needsCorePreload = false,
                optionalNames = listOf("water", "terrain"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = { },
                prepareOptional = { name ->
                    PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                },
                attachOptional = { _, name, _ ->
                    if (name == "terrain") {
                        val _ = stagingFinished.complete(Unit)
                    }
                    true
                },
            )
        }

        stagingFinished.await()
        yield()
        assertEquals("filament:vulkan", marker)
        assertEquals(0, completeCalls)

        assertTrue(gate.onBackendFrameCompleted())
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
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = MutableStateFlow(true),
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
                needsCorePreload = false,
                optionalNames = listOf("water"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = { },
                prepareOptional = { name ->
                    val _ = optionalStarted.complete(Unit)
                    allowOptionalToFinish.await()
                    PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                },
                attachOptional = { _, _, _ -> true },
            )
        }

        optionalStarted.await()
        // First frame renders before optional staging finishes: marker must stay set until staging finishes.
        assertTrue(gate.onBackendFrameCompleted())
        yield()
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
        var firstFrameListenerAttached = false

        val engine = StagedMaterialPreloader.coordinateRenderAttempt(
            shouldTrack = true,
            isActive = MutableStateFlow(true),
            beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES) },
            completeAttempt = {
                completeCalls++
                marker = ""
            },
            needsCorePreload = false,
            optionalNames = listOf("water"),
            preloadCore = { emptyMap() },
            createEngine = { "gles_fallback" },
            requiresFirstFrame = { it == "filament" },
            attachFirstFrameListener = { _, _ -> firstFrameListenerAttached = true },
            onEngineReady = { },
            prepareOptional = { error("should not stage optional for GLES fallback") },
            attachOptional = { _, _, _ -> false },
        )

        assertEquals("gles_fallback", engine)
        assertFalse(firstFrameListenerAttached)
        assertEquals("", marker)
        assertEquals(1, completeCalls)
    }

    @Test
    fun inactiveMountedWorldScreenDoesNotArmMarkerUntilActiveThenGuardsFirstFrame() = runBlocking {
        var marker = ""
        var beginCalls = 0
        var completeCalls = 0
        val isActive = MutableStateFlow(false)
        val stagingFinished = CompletableDeferred<Unit>()
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = isActive,
                beginAttempt = {
                    beginCalls++
                    marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN)
                },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
                needsCorePreload = false,
                optionalNames = listOf("water"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = { },
                prepareOptional = { name ->
                    PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                },
                attachOptional = { _, _, _ ->
                    val _ = stagingFinished.complete(Unit)
                    true
                },
            )
        }

        stagingFinished.await()
        yield()
        // WorldScreen is mounted behind Graphics Settings (isActive = false): marker must stay disarmed.
        assertEquals("", marker)
        assertEquals(0, beginCalls)
        assertEquals(0, completeCalls)

        // Returning to WorldScreen arms the marker before the first visible Filament frame renders.
        isActive.value = true
        yield()
        assertEquals("filament:vulkan", marker)
        assertEquals(1, beginCalls)
        assertEquals(0, completeCalls)

        assertTrue(gate.onBackendFrameCompleted())
        job.join()
        assertEquals("", marker)
        assertEquals(1, beginCalls)
        assertEquals(1, completeCalls)
    }

    @Test
    fun activeToInactiveDisarmsMarkerBeforeFirstFrameAndRearmsWhenReturningActive() = runBlocking {
        var marker = ""
        var beginCalls = 0
        var completeCalls = 0
        val isActive = MutableStateFlow(true)
        val stagingFinished = CompletableDeferred<Unit>()
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = isActive,
                beginAttempt = {
                    beginCalls++
                    marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.OPENGL_ES)
                },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
                needsCorePreload = false,
                optionalNames = listOf("sky"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = { },
                prepareOptional = { name ->
                    PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                },
                attachOptional = { _, _, _ ->
                    val _ = stagingFinished.complete(Unit)
                    true
                },
            )
        }

        stagingFinished.await()
        yield()
        assertEquals("filament:opengl_es", marker)
        assertEquals(1, beginCalls)
        assertEquals(0, completeCalls)

        // Navigating to Graphics Settings sets isActive = false and calls renderer.stop(); marker must disarm.
        isActive.value = false
        yield()
        assertEquals("", marker)
        assertEquals(1, beginCalls)
        assertEquals(1, completeCalls)

        // Returning to WorldScreen before the first frame completes re-arms the marker.
        isActive.value = true
        yield()
        assertEquals("filament:opengl_es", marker)
        assertEquals(2, beginCalls)
        assertEquals(1, completeCalls)

        assertTrue(gate.onBackendFrameCompleted())
        job.join()
        assertEquals("", marker)
        assertEquals(2, beginCalls)
        assertEquals(2, completeCalls)
    }

    @Test
    fun cancellationAfterActiveToInactiveDisarmDoesNotDoubleComplete() = runBlocking {
        var marker = ""
        var completeCalls = 0
        val isActive = MutableStateFlow(true)
        val stagingFinished = CompletableDeferred<Unit>()
        val gate = FirstFrameSignalGate()

        val job = launch {
            val _ = StagedMaterialPreloader.coordinateRenderAttempt(
                shouldTrack = true,
                isActive = isActive,
                beginAttempt = { marker = RenderBackendProbe.encodeRenderAttemptMarker(FilamentGraphicsApi.VULKAN) },
                completeAttempt = {
                    completeCalls++
                    marker = ""
                },
                needsCorePreload = false,
                optionalNames = listOf("water"),
                preloadCore = { emptyMap() },
                createEngine = { "filament" },
                requiresFirstFrame = { it == "filament" },
                attachFirstFrameListener = { _, onRendered ->
                    gate.onFirstFrameRendered = onRendered
                },
                onEngineReady = { },
                prepareOptional = { name ->
                    PreparedMaterialPayload(name = name, bytes = byteArrayOf(1), source = "test", elapsedMs = 0)
                },
                attachOptional = { _, _, _ ->
                    val _ = stagingFinished.complete(Unit)
                    true
                },
            )
        }

        stagingFinished.await()
        yield()
        isActive.value = false
        yield()
        assertEquals("", marker)
        assertEquals(1, completeCalls)

        job.cancelAndJoin()
        assertEquals("", marker)
        assertEquals(1, completeCalls)
    }

    @Test
    fun firstFrameSignalGateFiresAtMostOnceAndSuppressesCallbacksAfterDestroy() {
        var fires = 0
        val gate = FirstFrameSignalGate()
        gate.onFirstFrameRendered = { fires++ }

        assertFalse(gate.hasCompleted)
        assertTrue(gate.onBackendFrameCompleted())
        assertTrue(gate.hasCompleted)
        assertEquals(1, fires)
        assertNull(gate.onFirstFrameRendered)

        // Subsequent backend frame completions are no-ops.
        assertFalse(gate.onBackendFrameCompleted())
        assertEquals(1, fires)

        // Destroyed gate suppresses any late backend frame callback and clears the listener.
        var destroyedFires = 0
        val destroyedGate = FirstFrameSignalGate()
        destroyedGate.onFirstFrameRendered = { destroyedFires++ }
        destroyedGate.markDestroyed()
        assertNull(destroyedGate.onFirstFrameRendered)
        assertFalse(destroyedGate.onBackendFrameCompleted())
        assertFalse(destroyedGate.hasCompleted)
        assertEquals(0, destroyedFires)

        // Attaching a listener after destroy is also suppressed.
        destroyedGate.onFirstFrameRendered = { destroyedFires++ }
        assertNull(destroyedGate.onFirstFrameRendered)
        assertEquals(0, destroyedFires)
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
