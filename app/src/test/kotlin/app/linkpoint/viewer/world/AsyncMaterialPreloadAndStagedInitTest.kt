package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.scene.RenderTierPolicy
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
    fun `material catalog partitions 17 core and 6 optional materials without overlap`() {
        assertEquals(17, Materials.CORE_MATERIAL_NAMES.size)
        assertEquals(6, Materials.OPTIONAL_MATERIAL_NAMES.size)
        val overlap = Materials.CORE_MATERIAL_NAMES.intersect(Materials.OPTIONAL_MATERIAL_NAMES.toSet())
        assertTrue("Core and optional material lists must be disjoint: $overlap", overlap.isEmpty())
        assertTrue("Core materials must include prim_mask", "prim_mask" in Materials.CORE_MATERIAL_NAMES)
        assertTrue("Core materials must include prim_lit_blend", "prim_lit_blend" in Materials.CORE_MATERIAL_NAMES)
        assertTrue("Core materials must include prim_lit_blend_2pass", "prim_lit_blend_2pass" in Materials.CORE_MATERIAL_NAMES)
        assertTrue("Core materials must include prim_blend_2pass", "prim_blend_2pass" in Materials.CORE_MATERIAL_NAMES)
        assertEquals(
            setOf(
                "beacon",
                "aurora_sky",
                "god_rays",
                "weather_precip",
                "probe_ggx_prefilter",
                "avatar_silhouette",
            ),
            Materials.OPTIONAL_MATERIAL_NAMES.toSet(),
        )

        val constrainedCore = Materials.selectCoreStartupMaterialNames(DeviceTier.CONSTRAINED)
        assertEquals(14, constrainedCore.size)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS in constrainedCore)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND in constrainedCore)
        assertFalse(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS in constrainedCore)
        assertEquals(Materials.CORE_MATERIAL_NAMES, Materials.selectCoreStartupMaterialNames(DeviceTier.STANDARD))
        assertEquals(Materials.CORE_MATERIAL_NAMES, Materials.selectCoreStartupMaterialNames(DeviceTier.HIGH_END))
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
                assertEquals(17, preloaded?.size)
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
            "WorldScreen must preload tier-filtered core material payloads off main thread with targetApi",
            worldScreen.contains(
                "MobileMaterialCompiler.prepareCoreMaterialPayloads(\n" +
                    "                    ctx,\n" +
                    "                    names = Materials.selectCoreStartupMaterialNames(host.deviceTier),\n" +
                    "                    targetApi = preFlightTargetApi,\n" +
                    "                )",
            ),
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
    fun `variant warmup masks target active scene variants, unlit masks, skinning, SSR, and VSM`() {
        val expectedSceneMask =
            Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING or
                Material.UserVariantFilterBit.DYNAMIC_LIGHTING or
                Material.UserVariantFilterBit.SHADOW_RECEIVER or
                Material.UserVariantFilterBit.FOG
        val expectedSkinnedMask = expectedSceneMask or Material.UserVariantFilterBit.SKINNING
        val expectedUnlitFogMask = Material.UserVariantFilterBit.FOG
        val expectedUnlitSkinnedMask = Material.UserVariantFilterBit.FOG or Material.UserVariantFilterBit.SKINNING
        val litOnlyBits =
            Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING or
                Material.UserVariantFilterBit.DYNAMIC_LIGHTING or
                Material.UserVariantFilterBit.SHADOW_RECEIVER or
                Material.UserVariantFilterBit.SSR or
                Material.UserVariantFilterBit.VSM
        val alwaysUnusedBits =
            Material.UserVariantFilterBit.STE or
                Material.UserVariantFilterBit.MOTION_VECTORS

        assertEquals(
            listOf(
                "prim_lit",
                "prim_lit_mask",
                "prim_lit_blend",
                "prim_lit_blend_2pass",
                "prim",
                "prim_mask",
                "prim_blend",
                "prim_blend_2pass",
                "terrain",
                "sky",
                "water",
                "water_lit",
                "clouds",
                "prim_mirror",
            ),
            MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES,
        )
        assertEquals(expectedSceneMask, MaterialVariantWarmupCoordinator.SCENE_VARIANT_MASK)
        assertEquals(expectedSkinnedMask, MaterialVariantWarmupCoordinator.SKINNED_SCENE_VARIANT_MASK)
        assertEquals(0, MaterialVariantWarmupCoordinator.UNLIT_BASE_VARIANT_MASK)
        assertEquals(expectedUnlitFogMask, MaterialVariantWarmupCoordinator.UNLIT_FOG_VARIANT_MASK)
        assertEquals(expectedUnlitSkinnedMask, MaterialVariantWarmupCoordinator.UNLIT_SKINNED_VARIANT_MASK)

        for (litSkinnedVsmName in listOf("prim_lit", "prim_lit_mask", "prim_lit_blend", "prim_lit_blend_2pass")) {
            val maskNoSsrNoVsm = MaterialVariantWarmupCoordinator.variantMaskFor(litSkinnedVsmName, ssrEnabled = false, vsmEnabled = false)
            assertEquals("Lit skinned material $litSkinnedVsmName must include SKINNING", expectedSkinnedMask, maskNoSsrNoVsm)
            assertEquals("Lit skinned material $litSkinnedVsmName must omit SSR when disabled", 0, maskNoSsrNoVsm and Material.UserVariantFilterBit.SSR)
            assertEquals("Lit skinned material $litSkinnedVsmName must omit VSM when disabled", 0, maskNoSsrNoVsm and Material.UserVariantFilterBit.VSM)
            assertEquals("Lit skinned material $litSkinnedVsmName must omit unused bits", 0, maskNoSsrNoVsm and alwaysUnusedBits)

            val maskSsr = MaterialVariantWarmupCoordinator.variantMaskFor(litSkinnedVsmName, ssrEnabled = true, vsmEnabled = false)
            assertEquals(
                "Lit skinned material $litSkinnedVsmName must add SSR when enabled",
                expectedSkinnedMask or Material.UserVariantFilterBit.SSR,
                maskSsr,
            )

            val maskVsm = MaterialVariantWarmupCoordinator.variantMaskFor(litSkinnedVsmName, ssrEnabled = false, vsmEnabled = true)
            assertEquals(
                "Lit skinned material $litSkinnedVsmName must add VSM when enabled",
                expectedSkinnedMask or Material.UserVariantFilterBit.VSM,
                maskVsm,
            )

            val maskSsrAndVsm = MaterialVariantWarmupCoordinator.variantMaskFor(litSkinnedVsmName, ssrEnabled = true, vsmEnabled = true)
            assertEquals(
                "Lit skinned material $litSkinnedVsmName must add SSR and VSM when both enabled",
                expectedSkinnedMask or Material.UserVariantFilterBit.SSR or Material.UserVariantFilterBit.VSM,
                maskSsrAndVsm,
            )
        }

        for (litStaticName in listOf("terrain", "prim_mirror", "unknown_lit_material")) {
            val maskNoSsrNoVsm = MaterialVariantWarmupCoordinator.variantMaskFor(litStaticName, ssrEnabled = false, vsmEnabled = false)
            assertEquals("Lit static material $litStaticName must use active scene mask", expectedSceneMask, maskNoSsrNoVsm)
            assertEquals("Lit static material $litStaticName must not include SKINNING", 0, maskNoSsrNoVsm and Material.UserVariantFilterBit.SKINNING)
            assertEquals("Lit static material $litStaticName must omit VSM when disabled", 0, maskNoSsrNoVsm and Material.UserVariantFilterBit.VSM)
            assertEquals("Lit static material $litStaticName must omit unused bits", 0, maskNoSsrNoVsm and alwaysUnusedBits)

            val maskSsr = MaterialVariantWarmupCoordinator.variantMaskFor(litStaticName, ssrEnabled = true, vsmEnabled = false)
            assertEquals(
                "Lit static material $litStaticName must add SSR when enabled",
                expectedSceneMask or Material.UserVariantFilterBit.SSR,
                maskSsr,
            )

            val maskVsm = MaterialVariantWarmupCoordinator.variantMaskFor(litStaticName, ssrEnabled = false, vsmEnabled = true)
            assertEquals(
                "Lit static material $litStaticName must add VSM when enabled",
                expectedSceneMask or Material.UserVariantFilterBit.VSM,
                maskVsm,
            )

            val maskSsrAndVsm = MaterialVariantWarmupCoordinator.variantMaskFor(litStaticName, ssrEnabled = true, vsmEnabled = true)
            assertEquals(
                "Lit static material $litStaticName must add SSR and VSM when both enabled",
                expectedSceneMask or Material.UserVariantFilterBit.SSR or Material.UserVariantFilterBit.VSM,
                maskSsrAndVsm,
            )
        }

        for (unlitSkinnedName in listOf("prim", "prim_mask", "prim_blend", "prim_blend_2pass")) {
            val mask = MaterialVariantWarmupCoordinator.variantMaskFor(unlitSkinnedName, ssrEnabled = true, vsmEnabled = true)
            assertEquals("Unlit skinned prim $unlitSkinnedName must warm FOG | SKINNING only", expectedUnlitSkinnedMask, mask)
            assertEquals("Unlit skinned prim $unlitSkinnedName must omit lit/shadow/SSR/VSM bits", 0, mask and litOnlyBits)
            assertEquals("Unlit skinned prim $unlitSkinnedName must omit unused bits", 0, mask and alwaysUnusedBits)
        }

        for (domeName in listOf("sky", "clouds", "stars", "aurora_sky", "god_rays", "underwater", "probe_ggx_prefilter")) {
            val mask = MaterialVariantWarmupCoordinator.variantMaskFor(domeName, ssrEnabled = true, vsmEnabled = true)
            assertEquals("Unlit dome/self-scattering material $domeName must use base mask 0", 0, mask)
        }

        for (unlitWorldName in listOf("water", "weather_precip", "beacon", "particle", "particle_add", "flat")) {
            val mask = MaterialVariantWarmupCoordinator.variantMaskFor(unlitWorldName, ssrEnabled = true, vsmEnabled = true)
            assertEquals("Unlit world material $unlitWorldName must warm FOG only", expectedUnlitFogMask, mask)
            assertEquals("Unlit world material $unlitWorldName must omit lit/shadow/SSR/VSM bits", 0, mask and litOnlyBits)
            assertEquals("Unlit world material $unlitWorldName must omit SKINNING", 0, mask and Material.UserVariantFilterBit.SKINNING)
        }

        assertEquals(
            Material.UserVariantFilterBit.VSM or Material.UserVariantFilterBit.STE,
            MobileMaterialCompiler.mapVariantFilterMask(listOf("vsm", "stereo")),
        )
        assertEquals(
            Material.UserVariantFilterBit.SHADOW_RECEIVER or
                Material.UserVariantFilterBit.SKINNING or
                Material.UserVariantFilterBit.FOG or
                Material.UserVariantFilterBit.VSM or
                Material.UserVariantFilterBit.SSR or
                Material.UserVariantFilterBit.STE,
            MobileMaterialCompiler.mapVariantFilterMask(listOf("shadowReceiver", "skinning", "fog", "vsm", "ssr", "ste")),
        )
        assertEquals(0, MobileMaterialCompiler.mapVariantFilterMask(emptyList()))
    }

    @Test
    fun `variantMaskFor strips shadow and skinning bits when backend gates them off`() {
        val shadowAndVsmBits = Material.UserVariantFilterBit.SHADOW_RECEIVER or Material.UserVariantFilterBit.VSM
        val skinningBit = Material.UserVariantFilterBit.SKINNING

        for (litSkinnedName in listOf("prim_lit", "prim_lit_mask", "prim_lit_blend", "prim_lit_blend_2pass")) {
            val noShadows = MaterialVariantWarmupCoordinator.variantMaskFor(
                name = litSkinnedName,
                ssrEnabled = true,
                vsmEnabled = true,
                allowShadows = false,
                allowSkinning = true,
            )
            assertEquals("$litSkinnedName must strip SHADOW_RECEIVER and VSM when allowShadows=false", 0, noShadows and shadowAndVsmBits)
            assertTrue("$litSkinnedName must preserve SKINNING when allowSkinning=true", (noShadows and skinningBit) != 0)
            assertTrue("$litSkinnedName must preserve SSR when ssrEnabled=true", (noShadows and Material.UserVariantFilterBit.SSR) != 0)

            val noSkinning = MaterialVariantWarmupCoordinator.variantMaskFor(
                name = litSkinnedName,
                ssrEnabled = false,
                vsmEnabled = true,
                allowShadows = true,
                allowSkinning = false,
            )
            assertEquals("$litSkinnedName must strip SKINNING when allowSkinning=false", 0, noSkinning and skinningBit)
            assertTrue("$litSkinnedName must preserve SHADOW_RECEIVER when allowShadows=true", (noSkinning and Material.UserVariantFilterBit.SHADOW_RECEIVER) != 0)

            val neither = MaterialVariantWarmupCoordinator.variantMaskFor(
                name = litSkinnedName,
                ssrEnabled = false,
                vsmEnabled = true,
                allowShadows = false,
                allowSkinning = false,
            )
            assertEquals("$litSkinnedName must strip shadow/VSM/skinning when both disallowed", 0, neither and (shadowAndVsmBits or skinningBit))
            assertEquals(
                "$litSkinnedName with no shadows/skinning/SSR must keep DIRECTIONAL_LIGHTING | DYNAMIC_LIGHTING | FOG",
                Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING or
                    Material.UserVariantFilterBit.DYNAMIC_LIGHTING or
                    Material.UserVariantFilterBit.FOG,
                neither,
            )
        }

        for (litStaticName in listOf("terrain", "prim_mirror", "water_lit")) {
            val noShadows = MaterialVariantWarmupCoordinator.variantMaskFor(
                name = litStaticName,
                ssrEnabled = false,
                vsmEnabled = true,
                allowShadows = false,
                allowSkinning = false,
            )
            assertEquals("$litStaticName must strip SHADOW_RECEIVER and VSM when allowShadows=false", 0, noShadows and shadowAndVsmBits)
            assertEquals(
                "$litStaticName must keep DIRECTIONAL_LIGHTING | DYNAMIC_LIGHTING | FOG",
                Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING or
                    Material.UserVariantFilterBit.DYNAMIC_LIGHTING or
                    Material.UserVariantFilterBit.FOG,
                noShadows,
            )
        }

        for (unlitSkinnedName in listOf("prim", "prim_mask", "prim_blend", "prim_blend_2pass", "avatar_silhouette")) {
            val noSkinning = MaterialVariantWarmupCoordinator.variantMaskFor(
                name = unlitSkinnedName,
                allowShadows = false,
                allowSkinning = false,
            )
            assertEquals("$unlitSkinnedName must strip SKINNING when allowSkinning=false", 0, noSkinning and skinningBit)
            assertEquals("$unlitSkinnedName must keep FOG only when allowSkinning=false", Material.UserVariantFilterBit.FOG, noSkinning)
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

    @Test
    fun `pruneStaleCache removes old Filament versions, inactive graphics APIs, and tmp files`() {
        val cacheDir = Files.createTempDirectory("filamat_prune_test").toFile()
        try {
            val ver = MobileMaterialCompiler.FILAMENT_VERSION
            val activeOpengl = File(cacheDir, "beacon_opengl_v${ver}_aaaa1111bbbb2222.filamat").apply {
                writeBytes(ByteArray(128) { 1 })
            }
            val inactiveVulkan = File(cacheDir, "beacon_vulkan_v${ver}_cccc3333dddd4444.filamat").apply {
                writeBytes(ByteArray(128) { 2 })
            }
            val oldVersion = File(cacheDir, "beacon_opengl_v1.50.0_eeee5555ffff6666.filamat").apply {
                writeBytes(ByteArray(128) { 3 })
            }
            val legacyUntagged = File(cacheDir, "beacon_v${ver}_1111222233334444.filamat").apply {
                writeBytes(ByteArray(128) { 4 })
            }
            val strayTmp = File(cacheDir, "beacon_opengl_v${ver}_aaaa1111bbbb2222.filamat.tmp").apply {
                writeBytes(ByteArray(64) { 5 })
            }

            val deleted = MobileMaterialCompiler.pruneStaleCache(
                cacheDir = cacheDir,
                activeTargetApiName = "OPENGL",
            )

            assertEquals(4, deleted)
            assertTrue("Active API + current Filament version binary must remain", activeOpengl.exists())
            assertFalse("Inactive Vulkan binary must be pruned", inactiveVulkan.exists())
            assertFalse("Older Filament version binary must be pruned", oldVersion.exists())
            assertFalse("Legacy untagged binary must be pruned", legacyUntagged.exists())
            assertFalse("Leftover .tmp file must be pruned", strayTmp.exists())
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `writeCacheAtomically enforces LRU byte cap by file modification time`() {
        val cacheDir = Files.createTempDirectory("filamat_lru_cap_test").toFile()
        try {
            val compiledA = ByteArray(100) { 1 }
            val compiledB = ByteArray(100) { 2 }
            val compiledC = ByteArray(100) { 3 }

            val matA = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "mat_a",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { sampleMatSource("mat_a") },
                compileSource = { compiledA },
                maxCacheBytes = 220L,
            )
            val fileA = File(matA.cacheFilePath!!)
            val _ = fileA.setLastModified(1_000_000L)

            val matB = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "mat_b",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { sampleMatSource("mat_b") },
                compileSource = { compiledB },
                maxCacheBytes = 220L,
            )
            val fileB = File(matB.cacheFilePath!!)
            val _ = fileB.setLastModified(2_000_000L)

            assertTrue(fileA.exists())
            assertTrue(fileB.exists())

            // Writing mat_c pushes total to 300B > 220B; oldest mtime (mat_a) must be evicted.
            val matC = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "mat_c",
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { sampleMatSource("mat_c") },
                compileSource = { compiledC },
                maxCacheBytes = 220L,
            )
            val fileC = File(matC.cacheFilePath!!)

            assertFalse("Oldest cached .filamat (mat_a) must be evicted by LRU byte cap", fileA.exists())
            assertTrue("More recent cached .filamat (mat_b) must remain", fileB.exists())
            assertTrue("Newly written .filamat (mat_c) must remain", fileC.exists())
            val totalBytes = cacheDir.listFiles()?.sumOf { it.length() } ?: 0L
            assertTrue("filamat_cache total ($totalBytes B) must stay within 220 B cap", totalBytes <= 220L)
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
