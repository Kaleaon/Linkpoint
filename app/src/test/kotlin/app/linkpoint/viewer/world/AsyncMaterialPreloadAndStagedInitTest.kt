package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.viewer.world.gles.GlesProgram
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderLibrary
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import com.google.android.filament.Material
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for async material payload preparation, staged optional material attachment,
 * rapid backend-switch cancellation, deferred WeatherRenderer/RefractionPass setup, and
 * staged OpenGL ES shader compilation.
 */
class AsyncMaterialPreloadAndStagedInitTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun sampleMatSource(name: String): String = """
        material {
            name : $name,
            shadingModel : unlit,
            blending : opaque,
        }
        fragment {
            void material(inout MaterialInputs material) {
                prepareMaterial(material);
                material.baseColor = vec4(1.0);
            }
        }
    """.trimIndent()

    @Test
    fun `material catalog partitions 14 core and 4 optional materials without overlap`() {
        assertEquals(14, Materials.CORE_MATERIAL_NAMES.size)
        assertEquals(4, Materials.OPTIONAL_MATERIAL_NAMES.size)
        val overlap = Materials.CORE_MATERIAL_NAMES.intersect(Materials.OPTIONAL_MATERIAL_NAMES.toSet())
        assertTrue("Core and optional material lists must be disjoint: $overlap", overlap.isEmpty())
        assertTrue("Core materials must include prim_lit_blend", "prim_lit_blend" in Materials.CORE_MATERIAL_NAMES)
        assertEquals(
            setOf(
                "beacon",
                "aurora_sky",
                "god_rays",
                "weather_precip",
            ),
            Materials.OPTIONAL_MATERIAL_NAMES.toSet(),
        )
    }

    @Test
    fun `prepareMaterialPayload prefers bundled filamat asset over mat compilation`() {
        val cacheDir = Files.createTempDirectory("filamat_asset_test").toFile()
        try {
            val assetBytes = ByteArray(64) { (it + 1).toByte() }
            var compiledCalled = false
            val payload = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "beacon",
                cacheDir = cacheDir,
                readAssetBytes = { path -> if (path == "materials/beacon.filamat") assetBytes else null },
                readAssetText = { sampleMatSource("beacon") },
                compileSource = {
                    compiledCalled = true
                    ByteArray(64)
                },
            )

            assertFalse("Compiler must not run when precompiled .filamat asset exists", compiledCalled)
            assertEquals("beacon", payload.name)
            assertEquals(MobileMaterialCompiler.SOURCE_ASSET, payload.source)
            assertArrayEquals(assetBytes, payload.bytes)
            assertNull(payload.error)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `prepareMaterialPayload compiles mat source once, caches atomically, and hits disk cache on warm start`() {
        val cacheDir = Files.createTempDirectory("filamat_cache_test").toFile()
        try {
            // Seed an outdated hash file that should be pruned on new compile.
            val staleFile = File(cacheDir, "beacon_v${MobileMaterialCompiler.FILAMENT_VERSION}_0000000000000000.filamat")
            staleFile.writeBytes(ByteArray(48) { 9 })

            val compiledBytes = ByteArray(96) { (it * 3).toByte() }
            val compileCount = AtomicInteger(0)
            val matSrc = sampleMatSource("beacon")

            val cold = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "beacon",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { path -> if (path == "materials/beacon.mat") matSrc else null },
                compileSource = { parsed ->
                    assertEquals("beacon", parsed.name)
                    compileCount.incrementAndGet()
                    compiledBytes
                },
            )

            assertEquals(1, compileCount.get())
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_COMPILED, cold.source)
            assertArrayEquals(compiledBytes, cold.bytes)
            assertNotNull(cold.cacheFilePath)
            assertTrue("New cache file must exist on disk", File(cold.cacheFilePath!!).isFile)
            assertFalse("Stale cache file must be pruned", staleFile.exists())

            // Second call must hit disk cache with zero compilation.
            val warm = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "beacon",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { path -> if (path == "materials/beacon.mat") matSrc else null },
                compileSource = {
                    compileCount.incrementAndGet()
                    compiledBytes
                },
            )

            assertEquals(1, compileCount.get())
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_CACHE, warm.source)
            assertArrayEquals(compiledBytes, warm.bytes)

            // skipDiskCache = true forces clean recompilation (corrupted cache recovery path).
            val recompiled = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "beacon",
                skipDiskCache = true,
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { path -> if (path == "materials/beacon.mat") matSrc else null },
                compileSource = {
                    compileCount.incrementAndGet()
                    compiledBytes
                },
            )
            assertEquals(2, compileCount.get())
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_COMPILED, recompiled.source)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `prepareMaterialPayload handles missing assets, compile errors, and rethrows CancellationException`() {
        val cacheDir = Files.createTempDirectory("filamat_err_test").toFile()
        val prevFailureHook = MobileMaterialCompiler.onCompileFailure
        try {
            val missing = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "nonexistent",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { null },
                compileSource = { ByteArray(48) },
            )
            assertNull(missing.bytes)
            assertEquals(MobileMaterialCompiler.SOURCE_MISSING, missing.source)
            assertNotNull(missing.error)

            var failureNotified: String? = null
            MobileMaterialCompiler.onCompileFailure = { name, _ -> failureNotified = name }
            val failed = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "broken_mat",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { sampleMatSource("broken_mat") },
                compileSource = { throw IllegalStateException("shader syntax error") },
            )
            assertNull(failed.bytes)
            assertEquals(MobileMaterialCompiler.SOURCE_FALLBACK, failed.source)
            assertEquals("broken_mat", failureNotified)
            assertTrue(failed.error?.contains("shader syntax error") == true)

            var caughtCancel = false
            try {
                MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                    name = "cancelled_mat",
                    cacheDir = cacheDir,
                    readAssetBytes = { null },
                    readAssetText = { sampleMatSource("cancelled_mat") },
                    compileSource = { throw CancellationException("backend switched") },
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
            assertTrue("CancellationException must propagate rather than falling back", caughtCancel)
        } finally {
            MobileMaterialCompiler.onCompileFailure = prevFailureHook
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `staged preloader builds engine from core payloads and attaches optional materials incrementally`() = runBlocking {
        val events = mutableListOf<String>()
        val attached = mutableListOf<String>()
        val corePayloadMap = Materials.CORE_MATERIAL_NAMES.associateWith { name ->
            PreparedMaterialPayload(name, ByteArray(16) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 1L)
        }

        val engine = StagedMaterialPreloader.initializeAndStageOptional(
            needsCorePreload = true,
            preloadCore = {
                events += "preloadCore"
                corePayloadMap
            },
            createEngine = { preloaded ->
                assertEquals(14, preloaded?.size)
                events += "createEngine"
                "filament-engine"
            },
            onEngineReady = {
                events += "engineReady"
            },
            shouldStageOptional = { true },
            prepareOptional = { name ->
                events += "prepare:$name"
                PreparedMaterialPayload(name, ByteArray(16) { 2 }, MobileMaterialCompiler.SOURCE_ASSET, 1L)
            },
            attachOptional = { _, name, payload ->
                assertNotNull(payload.bytes)
                attached += name
                events += "attach:$name"
                true
            },
        )

        assertEquals("filament-engine", engine)
        assertEquals(listOf("preloadCore", "createEngine", "engineReady"), events.take(3))
        assertEquals(Materials.OPTIONAL_MATERIAL_NAMES, attached)
    }

    @Test
    fun `rapid backend switching cancels in-flight core and optional preloads cleanly`() = runBlocking {
        // 1. Cancel during core preload -> engine is never created.
        val coreStarted = CompletableDeferred<Unit>()
        val coreRelease = CompletableDeferred<Unit>()
        var orphanEngineCreated = false

        val coreJob = launch(Dispatchers.Default) {
            StagedMaterialPreloader.initializeAndStageOptional<String>(
                needsCorePreload = true,
                preloadCore = {
                    coreStarted.complete(Unit)
                    coreRelease.await()
                    emptyMap()
                },
                createEngine = {
                    orphanEngineCreated = true
                    "orphan"
                },
                onEngineReady = {},
                shouldStageOptional = { true },
                prepareOptional = { PreparedMaterialPayload(it, null, MobileMaterialCompiler.SOURCE_MISSING, 0L) },
                attachOptional = { _, _, _ -> false },
            )
        }
        coreStarted.await()
        coreJob.cancel()
        coreJob.join()
        assertFalse("Cancelled core preload must not construct an orphan engine", orphanEngineCreated)

        // 2. Cancel mid-way through optional material staging -> stops attaching further materials.
        val firstOptionalAttached = CompletableDeferred<Unit>()
        val secondOptionalBlocked = CompletableDeferred<Unit>()
        val attachedBeforeCancel = mutableListOf<String>()

        val optionalJob = launch(Dispatchers.Default) {
            StagedMaterialPreloader.initializeAndStageOptional<String>(
                needsCorePreload = true,
                preloadCore = { emptyMap() },
                createEngine = { "filament-v1" },
                onEngineReady = {},
                shouldStageOptional = { true },
                prepareOptional = { name ->
                    if (name == Materials.OPTIONAL_MATERIAL_NAMES[1]) {
                        secondOptionalBlocked.complete(Unit)
                        delay(5_000L)
                    }
                    PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
                },
                attachOptional = { _, name, _ ->
                    attachedBeforeCancel += name
                    if (name == Materials.OPTIONAL_MATERIAL_NAMES[0]) {
                        firstOptionalAttached.complete(Unit)
                    }
                    true
                },
            )
        }
        firstOptionalAttached.await()
        secondOptionalBlocked.await()
        optionalJob.cancel()
        optionalJob.join()

        assertEquals(listOf(Materials.OPTIONAL_MATERIAL_NAMES[0]), attachedBeforeCancel)

        // 3. Switching to OpenGL ES skips core Filament payload preload and optional staging.
        var glesCorePreloaded = false
        var glesOptionalPrepared = false
        val glesEngine = async {
            StagedMaterialPreloader.initializeAndStageOptional(
                needsCorePreload = false,
                preloadCore = {
                    glesCorePreloaded = true
                    emptyMap()
                },
                createEngine = { preloaded ->
                    assertNull(preloaded)
                    "gles-engine"
                },
                onEngineReady = {},
                shouldStageOptional = { false },
                prepareOptional = {
                    glesOptionalPrepared = true
                    PreparedMaterialPayload(it, null, MobileMaterialCompiler.SOURCE_MISSING, 0L)
                },
                attachOptional = { _, _, _ -> false },
            )
        }.await()

        assertEquals("gles-engine", glesEngine)
        assertFalse(glesCorePreloaded)
        assertFalse(glesOptionalPrepared)
    }

    @Test
    fun `GlesShaderLibrary compiles only core shaders initially and budgets deferred shaders per frame`() {
        assertEquals(
            listOf(
                GlesShaderProgramId.SKY,
                GlesShaderProgramId.TERRAIN,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_UNLIT,
            ),
            GlesShaderLibrary.CORE_PROGRAMS,
        )
        assertEquals(
            GlesShaderProgramId.entries.size - GlesShaderLibrary.CORE_PROGRAMS.size,
            GlesShaderLibrary.DEFERRED_PROGRAMS.size,
        )
        assertEquals(
            GlesShaderProgramId.entries.toSet(),
            (GlesShaderLibrary.CORE_PROGRAMS + GlesShaderLibrary.DEFERRED_PROGRAMS).toSet(),
        )

        val compiledOrder = mutableListOf<GlesShaderProgramId>()
        var nextHandle = 100
        val lib = GlesShaderLibrary(
            preferEs3 = true,
            compilerDelegate = { id ->
                compiledOrder += id
                if (id == GlesShaderProgramId.GOD_RAYS) {
                    null to MaterialCompileRecord(id.programName, "glsl_300_es", 128, 2L, error = "simulated driver error")
                } else {
                    GlesProgram(id, nextHandle++, "glsl_300_es", GlesShaderCatalog.MAX_GPU_BONES_ES3) to
                        MaterialCompileRecord(id.programName, "glsl_300_es", 256, 1L, error = null)
                }
            },
        )

        // Stage 1: surfaceCreated compiles only the 4 core shaders.
        lib.compileCore()
        assertEquals(GlesShaderLibrary.CORE_PROGRAMS, compiledOrder)
        assertTrue(lib.hasPendingDeferredPrograms)
        assertEquals(4, lib.compileRecords().size)
        // Non-compiling helpers must not trigger deferred shader compilation.
        assertNull(lib.peek(GlesShaderProgramId.RIGGED_MESH))
        assertEquals(GlesShaderCatalog.MAX_GPU_BONES_ES3, lib.maxBonesForRiggedMesh())
        assertEquals(4, compiledOrder.size)

        // Stage 2: Frame 1 allows at most 2 lazy compiles (on-demand + warmup combined).
        lib.beginFrame(maxCompilesPerFrame = 2)
        assertNotNull(lib[GlesShaderProgramId.WATER])
        assertNotNull(lib[GlesShaderProgramId.RIGGED_MESH])
        // Third deferred shader in the same frame is deferred to the next frame.
        assertNull(lib[GlesShaderProgramId.HUD])
        assertEquals(0, lib.warmUpNext(maxPrograms = 1))
        assertEquals(6, compiledOrder.size)

        // Stage 3: Drain remaining deferred shaders at <= 2 per frame.
        var frames = 0
        while (lib.hasPendingDeferredPrograms && frames < 10) {
            lib.beginFrame(maxCompilesPerFrame = 2)
            val before = compiledOrder.size
            lib.warmUpNext(maxPrograms = 2)
            val compiledThisFrame = compiledOrder.size - before
            assertTrue("Per-frame compiles ($compiledThisFrame) must not exceed budget 2", compiledThisFrame in 1..2)
            frames++
        }
        val totalShaders = GlesShaderProgramId.entries.size
        assertFalse(lib.hasPendingDeferredPrograms)
        assertEquals(totalShaders, compiledOrder.size)
        assertEquals(totalShaders, lib.compileRecords().size)

        // Failed GOD_RAYS shader is memoized and not retried on subsequent frames.
        lib.beginFrame(maxCompilesPerFrame = 2)
        assertNull(lib[GlesShaderProgramId.GOD_RAYS])
        assertEquals(totalShaders, compiledOrder.size)
        val godRaysRecord = lib.compileRecords().first { it.name == GlesShaderProgramId.GOD_RAYS.programName }
        assertEquals("simulated driver error", godRaysRecord.error)
    }

    @Test
    fun `source contracts enforce async WorldScreen init, deferred GPU setup, and staged GLES init`() {
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val weatherRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WeatherRenderer.kt")
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")

        // WorldScreen uses async LaunchedEffect(renderEngineBackend) instead of synchronous remember(renderEngineBackend).
        assertFalse(
            "WorldScreen must not synchronously construct engines inside remember(renderEngineBackend)",
            worldScreen.contains("val engineSelection = remember(renderEngineBackend)"),
        )
        assertTrue(
            "WorldScreen must initialize engines asynchronously in LaunchedEffect(renderEngineBackend, filamentGraphicsApi)",
            worldScreen.contains("LaunchedEffect(renderEngineBackend, filamentGraphicsApi)"),
        )
        assertTrue(
            "WorldScreen must preload core material payloads off main thread with targetApi",
            worldScreen.contains("MobileMaterialCompiler.prepareCoreMaterialPayloads(ctx, targetApi = preFlightTargetApi)"),
        )
        assertTrue(
            "WorldScreen must prepare optional materials asynchronously with targetApi",
            worldScreen.contains("MobileMaterialCompiler.prepareOptionalMaterialPayload(ctx, name, targetApi = activeTargetApi)"),
        )

        // WeatherRenderer defers GPU buffer allocation out of init into ensureInitialized().
        assertFalse(
            "WeatherRenderer must not eagerly allocate GPU buffers in init",
            weatherRenderer.contains("init {"),
        )
        assertTrue(
            "WeatherRenderer must lazily allocate buffers inside ensureInitialized()",
            weatherRenderer.contains("private fun ensureInitialized(): Boolean"),
        )

        // WorldRenderer defers stereo RefractionPass instances until stereo preview is active.
        assertTrue(
            "WorldRenderer must declare nullable stereo refraction passes",
            worldRenderer.contains("private var refractionPassLeft: RefractionPass? = null") &&
                worldRenderer.contains("private var refractionPassRight: RefractionPass? = null"),
        )
        assertTrue(
            "WorldRenderer must lazily create stereo refraction passes in ensureStereoRefractionPasses()",
            worldRenderer.contains("private fun ensureStereoRefractionPasses()"),
        )

        // GlesWorldRenderer compiles only core shaders in ensureGlInitialized().
        assertFalse(
            "GlesWorldRenderer must not call eager compileAll() in ensureGlInitialized()",
            glesRenderer.contains("it.compileAll()"),
        )
        assertTrue(
            "GlesWorldRenderer must call staged compileCore() in ensureGlInitialized()",
            glesRenderer.contains("it.compileCore()"),
        )
    }

    @Test
    fun `staged GLES core init reduces initial shader compile work by 67 percent vs eager compileAll`() {
        val simulatedCompileMs = 2L
        var eagerCount = 0
        val eagerLib = GlesShaderLibrary(
            preferEs3 = true,
            compilerDelegate = { id ->
                eagerCount++
                GlesProgram(id, eagerCount, "glsl_300_es", GlesShaderCatalog.MAX_GPU_BONES_ES3) to
                    MaterialCompileRecord(id.programName, "glsl_300_es", 256, simulatedCompileMs, null)
            },
        )
        eagerLib.compileAll()

        var stagedCount = 0
        val stagedLib = GlesShaderLibrary(
            preferEs3 = true,
            compilerDelegate = { id ->
                stagedCount++
                GlesProgram(id, stagedCount, "glsl_300_es", GlesShaderCatalog.MAX_GPU_BONES_ES3) to
                    MaterialCompileRecord(id.programName, "glsl_300_es", 256, simulatedCompileMs, null)
            },
        )
        stagedLib.compileCore()

        assertEquals(GlesShaderProgramId.entries.size, eagerCount)
        assertEquals(4, stagedCount)
        assertTrue("Staged core init must compile strictly fewer shaders than eager compileAll", stagedCount * 3 <= eagerCount)
    }

    @Test
    fun `variant warmup masks target active scene variants and add skinning only for skinned materials`() {
        val expectedSceneMask =
            Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING or
                Material.UserVariantFilterBit.DYNAMIC_LIGHTING or
                Material.UserVariantFilterBit.SHADOW_RECEIVER or
                Material.UserVariantFilterBit.FOG
        val expectedSkinnedMask = expectedSceneMask or Material.UserVariantFilterBit.SKINNING
        val unusedBits =
            Material.UserVariantFilterBit.VSM or
                Material.UserVariantFilterBit.SSR or
                Material.UserVariantFilterBit.STE or
                Material.UserVariantFilterBit.MOTION_VECTORS

        assertEquals(
            listOf("prim_lit", "prim_lit_mask", "prim_lit_blend", "terrain", "sky"),
            MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES,
        )
        assertEquals(expectedSceneMask, MaterialVariantWarmupCoordinator.SCENE_VARIANT_MASK)
        assertEquals(expectedSkinnedMask, MaterialVariantWarmupCoordinator.SKINNED_SCENE_VARIANT_MASK)

        for (primName in listOf("prim_lit", "prim_lit_mask", "prim_lit_blend", "prim", "prim_blend")) {
            val mask = MaterialVariantWarmupCoordinator.variantMaskFor(primName)
            assertEquals("Unified prim material $primName must include SKINNING", expectedSkinnedMask, mask)
            assertEquals("Unified prim material $primName must not include unused variant bits", 0, mask and unusedBits)
        }

        for (nonSkinnedName in listOf("terrain", "sky", "beacon", "aurora_sky", "god_rays", "weather_precip")) {
            val mask = MaterialVariantWarmupCoordinator.variantMaskFor(nonSkinnedName)
            assertEquals("Non-skinned material $nonSkinnedName must use active scene variant mask", expectedSceneMask, mask)
            assertEquals("Non-skinned material $nonSkinnedName must not include unused variant bits", 0, mask and unusedBits)
            assertEquals("Non-skinned material $nonSkinnedName must not include SKINNING", 0, mask and Material.UserVariantFilterBit.SKINNING)
        }
    }

    @Test
    fun `warmup coordinator tracks completions and suppresses pending or late callbacks after disposal`() {
        val coordinator = MaterialVariantWarmupCoordinator()
        val pendingCallbacks = mutableListOf<Runnable>()
        val removedCallbacks = mutableListOf<Runnable>()
        val reportedProgress = mutableListOf<Pair<Int, Int>>()

        // Schedule 3 warmups.
        for (name in listOf("prim_lit", "prim_lit_mask", "prim_lit_blend")) {
            val scheduled = coordinator.schedule(
                name = name,
                variantMask = MaterialVariantWarmupCoordinator.variantMaskFor(name),
                cancelAction = { runnable -> removedCallbacks += runnable },
                enqueueCompile = { _, callback -> pendingCallbacks += callback },
                onCompleted = { completed, total -> reportedProgress += completed to total },
            )
            assertTrue(scheduled)
        }
        assertEquals(3, coordinator.scheduledCount)
        assertEquals(0, coordinator.completedCount)

        // Complete the first warmup while alive.
        pendingCallbacks[0].run()
        assertEquals(1, coordinator.completedCount)
        assertEquals(listOf(1 to 3), reportedProgress)

        // Cancel / dispose before remaining 2 callbacks fire.
        coordinator.cancelAll()
        assertTrue(coordinator.isCancelled)
        assertEquals("Only the 2 still-pending callbacks must be removed on cancelAll", 2, removedCallbacks.size)
        assertEquals(listOf(pendingCallbacks[1], pendingCallbacks[2]), removedCallbacks)

        // Late-firing native callbacks after disposal must be no-ops.
        pendingCallbacks[1].run()
        pendingCallbacks[2].run()
        assertEquals(1, coordinator.completedCount)
        assertEquals(listOf(1 to 3), reportedProgress)

        // Scheduling new warmups after disposal must be rejected cleanly.
        var compileInvokedAfterDispose = false
        val scheduledAfterDispose = coordinator.schedule(
            name = "sky",
            variantMask = MaterialVariantWarmupCoordinator.SCENE_VARIANT_MASK,
            enqueueCompile = { _, _ -> compileInvokedAfterDispose = true },
        )
        assertFalse(scheduledAfterDispose)
        assertFalse(compileInvokedAfterDispose)
        assertEquals(3, coordinator.scheduledCount)
    }

    @Test
    fun `warmup coordinator rolls back scheduled count when Material compile throws IllegalStateException`() {
        val coordinator = MaterialVariantWarmupCoordinator()
        var errorCaptured: String? = null
        val scheduled = coordinator.schedule(
            name = "prim_lit",
            variantMask = MaterialVariantWarmupCoordinator.SCENE_VARIANT_MASK,
            enqueueCompile = { _, _ -> throw IllegalStateException("material already destroyed") },
            onError = { name, _ -> errorCaptured = name },
        )
        assertFalse(scheduled)
        assertEquals("prim_lit", errorCaptured)
        assertEquals(0, coordinator.scheduledCount)
        assertEquals(0, coordinator.completedCount)
    }

    @Test
    fun `staged preloader warms optional variants only after successful attach and cancels pending warmups on cancellation`() = runBlocking {
        // 1. Successful attach triggers warmOptionalVariant in order; failed attach does not.
        val events = mutableListOf<String>()
        val warmed = mutableListOf<String>()
        var cancelledCount = 0

        val _ = StagedMaterialPreloader.initializeAndStageOptional(
            needsCorePreload = false,
            optionalNames = listOf("aurora_sky", "beacon", "god_rays"),
            preloadCore = { emptyMap() },
            createEngine = { "filament-engine" },
            onEngineReady = {},
            shouldStageOptional = { true },
            prepareOptional = { name ->
                PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
            },
            attachOptional = { _, name, _ ->
                events += "attach:$name"
                name != "beacon"
            },
            warmOptionalVariant = { _, name ->
                events += "warm:$name"
                warmed += name
            },
            cancelPendingWarmups = { cancelledCount++ },
        )

        assertEquals(listOf("aurora_sky", "god_rays"), warmed)
        assertEquals(
            listOf(
                "attach:aurora_sky",
                "warm:aurora_sky",
                "attach:beacon",
                "attach:god_rays",
                "warm:god_rays",
            ),
            events,
        )
        assertEquals(0, cancelledCount)

        // 2. Cancelling mid-staging invokes cancelPendingWarmups on the engine.
        val firstWarmed = CompletableDeferred<Unit>()
        val secondBlocked = CompletableDeferred<Unit>()
        val warmedBeforeCancel = mutableListOf<String>()
        var cancelledEngine: String? = null

        val job = launch(Dispatchers.Default) {
            val _ = StagedMaterialPreloader.initializeAndStageOptional(
                needsCorePreload = false,
                optionalNames = listOf("aurora_sky", "god_rays"),
                preloadCore = { emptyMap() },
                createEngine = { "filament-v2" },
                onEngineReady = {},
                shouldStageOptional = { true },
                prepareOptional = { name ->
                    if (name == "god_rays") {
                        secondBlocked.complete(Unit)
                        delay(5_000L)
                    }
                    PreparedMaterialPayload(name, ByteArray(8) { 1 }, MobileMaterialCompiler.SOURCE_ASSET, 0L)
                },
                attachOptional = { _, _, _ -> true },
                warmOptionalVariant = { _, name ->
                    warmedBeforeCancel += name
                    firstWarmed.complete(Unit)
                },
                cancelPendingWarmups = { eng ->
                    cancelledEngine = eng
                },
            )
        }
        firstWarmed.await()
        secondBlocked.await()
        job.cancel()
        job.join()

        assertEquals(listOf("aurora_sky"), warmedBeforeCancel)
        assertEquals("filament-v2", cancelledEngine)
    }

    @Test
    fun `source contracts verify core and optional shader variant warmup wiring and disposal safety`() {
        val materialsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        val worldRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val worldScreenSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue(
            "Materials must define warmCoreVariants helper",
            materialsSrc.contains("fun warmCoreVariants("),
        )
        assertTrue(
            "Materials must call Material.compile with CompilerPriorityQueue.HIGH",
            materialsSrc.contains("material.compile(Material.CompilerPriorityQueue.HIGH, mask, handler, callback)"),
        )
        assertTrue(
            "Materials.destroy must cancel pending warmup callbacks",
            materialsSrc.contains("cancelPendingWarmups()"),
        )
        assertTrue(
            "WorldRenderer must warm core variants during init",
            worldRendererSrc.contains("warmCoreMaterialVariants()"),
        )
        assertTrue(
            "WorldRenderer.destroy must cancel pending material warmups",
            worldRendererSrc.contains("cancelPendingMaterialWarmups()"),
        )
        assertTrue(
            "WorldRenderer diagnostics must report shaderVariantsWarmed",
            worldRendererSrc.contains("shaderVariantsWarmed = materials.warmedVariantCount"),
        )
        assertTrue(
            "WorldScreen must wire warmOptionalVariant into StagedMaterialPreloader",
            worldScreenSrc.contains("warmOptionalVariant = { (engine, _), name ->"),
        )
        assertTrue(
            "WorldScreen must wire cancelPendingWarmups into StagedMaterialPreloader",
            worldScreenSrc.contains("cancelPendingWarmups = { (engine, _) ->"),
        )
    }
}
