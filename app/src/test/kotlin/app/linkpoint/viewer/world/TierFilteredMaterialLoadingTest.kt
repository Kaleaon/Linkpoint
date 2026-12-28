package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class TierFilteredMaterialLoadingTest {

    @Test
    fun `CONSTRAINED coordinateRenderAttempt stages and warms only enabled optional materials`() = runBlocking {
        val prepared = mutableListOf<String>()
        val attached = mutableListOf<String>()
        val warmed = mutableListOf<String>()
        val optionalNames = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED)
            .filterOptionalMaterialNames(Materials.OPTIONAL_MATERIAL_NAMES)

        val engine = StagedMaterialPreloader.coordinateRenderAttempt(
            shouldTrack = true,
            isActive = MutableStateFlow(true),
            beginAttempt = {},
            completeAttempt = {},
            needsCorePreload = false,
            optionalNames = optionalNames,
            preloadCore = { emptyMap() },
            createEngine = { "filament-constrained" },
            requiresFirstFrame = { true },
            attachFirstFrameListener = { _, onRendered -> onRendered() },
            onEngineReady = {},
            prepareOptional = { name ->
                prepared += name
                PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
            },
            attachOptional = { _, name, _ ->
                attached += name
                true
            },
            warmOptionalVariant = { _, name ->
                warmed += name
            },
        )

        assertEquals("filament-constrained", engine)
        assertEquals(listOf("beacon", "weather_precip", "avatar_silhouette"), prepared)
        assertEquals(listOf("beacon", "weather_precip", "avatar_silhouette"), attached)
        assertEquals(listOf("beacon", "weather_precip", "avatar_silhouette"), warmed)
        assertFalse(RenderTierPolicy.MATERIAL_AURORA_SKY in prepared)
        assertFalse(RenderTierPolicy.MATERIAL_GOD_RAYS in prepared)
        assertFalse(RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER in prepared)
    }

    @Test
    fun `coordinateRenderAttempt resolves optional materials after prepareAttempt downgrades tier to CONSTRAINED`() = runBlocking {
        var currentTier = DeviceTier.STANDARD
        val prepared = mutableListOf<String>()
        val attached = mutableListOf<String>()
        val warmed = mutableListOf<String>()

        val engine = StagedMaterialPreloader.coordinateRenderAttempt(
            shouldTrack = true,
            isActive = MutableStateFlow(true),
            beginAttempt = {},
            completeAttempt = {},
            needsCorePreload = false,
            prepareAttempt = {
                currentTier = DeviceTier.CONSTRAINED
            },
            resolveOptionalNames = {
                RenderTierPolicy.forTier(currentTier)
                    .filterOptionalMaterialNames(Materials.OPTIONAL_MATERIAL_NAMES)
            },
            preloadCore = { emptyMap() },
            createEngine = { "filament-downgraded-constrained" },
            requiresFirstFrame = { true },
            attachFirstFrameListener = { _, onRendered -> onRendered() },
            onEngineReady = {},
            prepareOptional = { name ->
                prepared += name
                PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
            },
            attachOptional = { _, name, _ ->
                attached += name
                true
            },
            warmOptionalVariant = { _, name ->
                warmed += name
            },
        )

        assertEquals("filament-downgraded-constrained", engine)
        assertEquals(listOf("beacon", "weather_precip", "avatar_silhouette"), prepared)
        assertEquals(listOf("beacon", "weather_precip", "avatar_silhouette"), attached)
        assertEquals(listOf("beacon", "weather_precip", "avatar_silhouette"), warmed)
        for (disabled in listOf(
            RenderTierPolicy.MATERIAL_AURORA_SKY,
            RenderTierPolicy.MATERIAL_GOD_RAYS,
            RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER,
        )) {
            assertFalse("$disabled must not be prepared after downgrade", disabled in prepared)
            assertFalse("$disabled must not be attached after downgrade", disabled in attached)
            assertFalse("$disabled must not be warmed after downgrade", disabled in warmed)
        }
    }

    @Test
    fun `Materials startup core and prim_mirror gating and warmCoreVariants filtering respect DeviceTier and isTwoPassBlendAllowed`() {
        assertFalse(Materials.shouldLoadPrimMirrorAtStartup(DeviceTier.CONSTRAINED))
        assertTrue(Materials.shouldLoadPrimMirrorAtStartup(DeviceTier.STANDARD))
        assertTrue(Materials.shouldLoadPrimMirrorAtStartup(DeviceTier.HIGH_END))

        val constrainedStartupCore = Materials.selectCoreStartupMaterialNames(DeviceTier.CONSTRAINED)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in constrainedStartupCore)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in constrainedStartupCore)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in constrainedStartupCore)
        assertTrue("prim_blend" in constrainedStartupCore)
        assertEquals(Materials.CORE_MATERIAL_NAMES.size - 3, constrainedStartupCore.size)
        assertEquals(Materials.CORE_MATERIAL_NAMES, Materials.selectCoreStartupMaterialNames(DeviceTier.STANDARD))
        assertEquals(Materials.CORE_MATERIAL_NAMES, Materials.selectCoreStartupMaterialNames(DeviceTier.HIGH_END))

        val constrainedNormalWarmups = Materials.selectCoreWarmupMaterialNames(
            deviceTier = DeviceTier.CONSTRAINED,
            allowTwoPassBlend = WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
            ),
        )
        assertFalse(
            "CONSTRAINED must omit prim_mirror from warmCoreVariants",
            RenderTierPolicy.MATERIAL_PRIM_MIRROR in constrainedNormalWarmups,
        )
        assertFalse(
            "CONSTRAINED must omit water_lit from warmCoreVariants",
            RenderTierPolicy.MATERIAL_WATER_LIT in constrainedNormalWarmups,
        )
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in constrainedNormalWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in constrainedNormalWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in constrainedNormalWarmups)

        val batterySaverAllowed = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = true,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertFalse(batterySaverAllowed)
        val batterySaverWarmups = Materials.selectCoreWarmupMaterialNames(
            deviceTier = DeviceTier.CONSTRAINED,
            allowTwoPassBlend = batterySaverAllowed,
        )
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_MIRROR in batterySaverWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_WATER_LIT in batterySaverWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in batterySaverWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in batterySaverWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in batterySaverWarmups)

        val conserveAllowed = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
        )
        assertFalse(conserveAllowed)
        val conserveWarmups = Materials.selectCoreWarmupMaterialNames(
            deviceTier = DeviceTier.STANDARD,
            allowTwoPassBlend = conserveAllowed,
        )
        assertTrue(RenderTierPolicy.MATERIAL_PRIM_MIRROR in conserveWarmups)
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in conserveWarmups)
        assertTrue(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in conserveWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in conserveWarmups)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in conserveWarmups)

        val standardFullWarmups = Materials.selectCoreWarmupMaterialNames(
            deviceTier = DeviceTier.STANDARD,
            allowTwoPassBlend = WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            ),
        )
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES)
        assertTrue(RenderTierPolicy.MATERIAL_WATER_LIT in Materials.TIER_STAGEABLE_MATERIAL_NAMES)
        assertEquals(MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES, standardFullWarmups)
        assertEquals(
            MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES,
            Materials.selectCoreWarmupMaterialNames(deviceTier = DeviceTier.HIGH_END),
        )
        assertFalse(
            "selectCoreWarmupMaterialNames must omit water_lit when hasWaterLit is false",
            RenderTierPolicy.MATERIAL_WATER_LIT in Materials.selectCoreWarmupMaterialNames(
                deviceTier = DeviceTier.STANDARD,
                hasWaterLit = false,
            ),
        )
    }

    @Test
    fun `runtime upgrade from CONSTRAINED to STANDARD stages missing optional, prim_mirror, and blend materials off main thread`() = runBlocking {
        val loaded = linkedSetOf("beacon", "weather_precip", "avatar_silhouette")
        val missing = RenderTierPolicy.forTier(DeviceTier.STANDARD).missingEnabledMaterials(
            candidateNames = Materials.TIER_STAGEABLE_MATERIAL_NAMES,
            loadedNames = loaded,
        )
        assertEquals(
            listOf(
                RenderTierPolicy.MATERIAL_AURORA_SKY,
                RenderTierPolicy.MATERIAL_GOD_RAYS,
                RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER,
                RenderTierPolicy.MATERIAL_PRIM_MIRROR,
                RenderTierPolicy.MATERIAL_WATER_LIT,
                RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
            ),
            missing,
        )

        val workerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "tier-upgrade-io-test") }
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "tier-upgrade-main-test") }
        val workerDispatcher = workerExecutor.asCoroutineDispatcher()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val prepareThread = AtomicReference<String?>()
        val attachThread = AtomicReference<String?>()
        val warmed = CopyOnWriteArrayList<String>()

        try {
            val attached = withContext(mainDispatcher) {
                StagedMaterialPreloader.stageMissingMaterials(
                    engine = "world-renderer",
                    missingNames = missing,
                    prepareMaterial = { name ->
                        withContext(workerDispatcher) {
                            prepareThread.compareAndSet(null, Thread.currentThread().name)
                            PreparedMaterialPayload(name, ByteArray(16) { 2 }, MobileMaterialCompiler.SOURCE_ASSET, 1L)
                        }
                    },
                    attachMaterial = { _, name, _ ->
                        attachThread.compareAndSet(null, Thread.currentThread().name)
                        loaded.add(name)
                    },
                    warmMaterialVariant = { _, name ->
                        warmed += name
                    },
                )
            }

            assertEquals(missing, attached)
            assertEquals(missing, warmed)
            assertEquals(Materials.TIER_STAGEABLE_MATERIAL_NAMES.toSet(), loaded)
            assertTrue(
                "prepareMaterial must run off the main thread, got ${prepareThread.get()}",
                prepareThread.get()?.startsWith("tier-upgrade-io-test") == true,
            )
            assertTrue(
                "attachMaterial must run on the main thread, got ${attachThread.get()}",
                attachThread.get()?.startsWith("tier-upgrade-main-test") == true,
            )
        } finally {
            workerDispatcher.close()
            mainDispatcher.close()
            workerExecutor.shutdownNow()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun `stageMissingMaterials isolates failures and cancels pending warmups on cancellation`() = runBlocking {
        val failures = mutableListOf<String>()
        val warmed = mutableListOf<String>()

        val attachedAfterFailure = StagedMaterialPreloader.stageMissingMaterials(
            engine = "world-renderer",
            missingNames = listOf(
                RenderTierPolicy.MATERIAL_AURORA_SKY,
                RenderTierPolicy.MATERIAL_GOD_RAYS,
                RenderTierPolicy.MATERIAL_PRIM_MIRROR,
            ),
            prepareMaterial = { name ->
                if (name == RenderTierPolicy.MATERIAL_GOD_RAYS) {
                    throw IllegalStateException("simulated compile failure")
                }
                PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
            },
            attachMaterial = { _, _, _ -> true },
            warmMaterialVariant = { _, name -> warmed += name },
            onMaterialFailure = { name, _ -> failures += name },
        )
        assertEquals(listOf(RenderTierPolicy.MATERIAL_GOD_RAYS), failures)
        assertEquals(
            listOf(RenderTierPolicy.MATERIAL_AURORA_SKY, RenderTierPolicy.MATERIAL_PRIM_MIRROR),
            attachedAfterFailure,
        )
        assertEquals(attachedAfterFailure, warmed)

        val startedSecond = CompletableDeferred<Unit>()
        var cancelledEngine: String? = null
        val job = launch(Dispatchers.Default) {
            val _ = StagedMaterialPreloader.stageMissingMaterials(
                engine = "world-renderer-cancel",
                missingNames = listOf(RenderTierPolicy.MATERIAL_AURORA_SKY, RenderTierPolicy.MATERIAL_PRIM_MIRROR),
                prepareMaterial = { name ->
                    if (name == RenderTierPolicy.MATERIAL_PRIM_MIRROR) {
                        val _ = startedSecond.complete(Unit)
                        delay(5_000L)
                    }
                    PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
                },
                attachMaterial = { _, _, _ -> true },
                cancelPendingWarmups = { eng -> cancelledEngine = eng },
            )
        }
        startedSecond.await()
        job.cancel()
        job.join()
        assertEquals("world-renderer-cancel", cancelledEngine)
    }

    @Test
    fun `PlanetMaterials scopes shader catalog to prim_lit and flat with DeviceTier-bounded cache ceilings`() {
        assertEquals(
            listOf("prim_lit", "flat"),
            PlanetMaterials.REQUIRED_MATERIAL_NAMES,
        )
        assertEquals(2, PlanetMaterials.REQUIRED_MATERIAL_NAMES.size)
        assertEquals(
            RenderTierPolicy.CONSTRAINED_MAX_LIT_INSTANCES,
            PlanetMaterials.litCacheCapFor(DeviceTier.CONSTRAINED),
        )
        assertEquals(
            RenderTierPolicy.STANDARD_MAX_LIT_INSTANCES,
            PlanetMaterials.litCacheCapFor(DeviceTier.STANDARD),
        )
        assertEquals(
            RenderTierPolicy.STANDARD_MAX_LIT_INSTANCES,
            PlanetMaterials.litCacheCapFor(DeviceTier.HIGH_END),
        )

        val retired = mutableListOf<Int>()
        val cache = BoundedMaterialCache<Int, Int>(
            maxEntries = PlanetMaterials.litCacheCapFor(DeviceTier.CONSTRAINED),
        ) { _, value ->
            retired += value
        }
        for (i in 0 until RenderTierPolicy.CONSTRAINED_MAX_LIT_INSTANCES + 10) {
            val _ = cache.getOrPut(i) { i }
        }
        assertEquals(RenderTierPolicy.CONSTRAINED_MAX_LIT_INSTANCES, cache.size)
        assertEquals(10, retired.size)
    }

    @Test
    fun `attachOptionalMaterial forceSync routing covers mirror and all three deferred blend shaders`() {
        for (resyncMaterial in listOf(
            RenderTierPolicy.MATERIAL_PRIM_MIRROR,
            RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
        )) {
            assertTrue(
                "$resyncMaterial must trigger forceSync on attach",
                WorldRenderOptimization.shouldForceSyncOnOptionalMaterialAttach(resyncMaterial),
            )
        }
        for (nonResyncMaterial in Materials.OPTIONAL_MATERIAL_NAMES + listOf("unknown_material")) {
            assertFalse(
                "$nonResyncMaterial should not trigger forceSync on attach",
                WorldRenderOptimization.shouldForceSyncOnOptionalMaterialAttach(nonResyncMaterial),
            )
        }
    }

    @Test
    fun `staged CONSTRAINED to STANDARD upgrade resyncs on each blend shader attach and tolerates partial compile failure`() = runBlocking {
        val loaded = linkedSetOf("beacon", "weather_precip", "avatar_silhouette")
        val missing = RenderTierPolicy.forTier(DeviceTier.STANDARD).missingEnabledMaterials(
            candidateNames = Materials.TIER_STAGEABLE_MATERIAL_NAMES,
            loadedNames = loaded,
        )
        val forceSyncEvents = mutableListOf<String>()
        val failed = mutableListOf<String>()

        val attached = StagedMaterialPreloader.stageMissingMaterials(
            engine = "world-renderer",
            missingNames = missing,
            prepareMaterial = { name ->
                if (name == RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS) {
                    throw IllegalStateException("simulated prim_lit_blend_2pass compile error")
                }
                PreparedMaterialPayload(name, ByteArray(16) { 3 }, MobileMaterialCompiler.SOURCE_ASSET, 1L)
            },
            attachMaterial = { _, name, _ ->
                loaded += name
                if (WorldRenderOptimization.shouldForceSyncOnOptionalMaterialAttach(name)) {
                    forceSyncEvents += name
                }
                true
            },
            onMaterialFailure = { name, _ -> failed += name },
        )

        assertEquals(listOf(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS), failed)
        assertEquals(
            listOf(
                RenderTierPolicy.MATERIAL_PRIM_MIRROR,
                RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
            ),
            forceSyncEvents,
        )
        assertTrue(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in attached)
        assertTrue(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in attached)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in attached)

        val litAllowed = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = RenderTierPolicy.STANDARD,
            primLitBlendReady = RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in loaded,
        )
        val twoPassAllowed = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = RenderTierPolicy.STANDARD,
            primBlend2PassReady = RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in loaded,
            primLitBlend2PassReady = RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in loaded,
            litBlendAllowed = litAllowed,
        )
        assertTrue("Lit blend should be enabled after prim_lit_blend attached", litAllowed)
        assertFalse("Two-pass blend must stay disabled when prim_lit_blend_2pass failed to compile", twoPassAllowed)
        assertEquals(
            WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND,
            Materials.selectLitBlendMaterialName(doubleSided = true, allowTwoPassBlend = twoPassAllowed),
        )
    }
}
