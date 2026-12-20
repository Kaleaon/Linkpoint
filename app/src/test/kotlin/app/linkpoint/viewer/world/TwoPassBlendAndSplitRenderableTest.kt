package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterRenderLayers
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import com.google.android.filament.filamat.MaterialBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Behavioral unit tests for two-pass translucent materials (`prim_lit_blend_2pass`,
 * `prim_blend_2pass`), Battery Saver / `BudgetTier.CONSERVE` single-pass fallback,
 * blend shader path recognition, and mixed-face renderable splitting via
 * [WorldRenderOptimization.resolveSplitRenderablePlan] and
 * [WorldRenderOptimization.SplitRenderableLifecycle].
 */
class TwoPassBlendAndSplitRenderableTest {

    private fun materialsDir(): File {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("materials"),
            File("../materials"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found; tried: ${candidates.joinToString()}")
    }

    private fun expandedMat(name: String): String {
        val dir = materialsDir()
        val file = File(dir, name)
        assertTrue("$name missing under $dir", file.isFile)
        return MatFileParser.expandIncludes(file.readText()) { includePath ->
            File(File(dir, "include"), includePath).takeIf { it.isFile }?.readText()
                ?: File(dir, includePath).takeIf { it.isFile }?.readText()
        }
    }

    @Test
    fun `two-pass blend mat sources declare twoPassesTwoSides doubleSided true and preserve water fog`() {
        val litSrc = expandedMat("prim_lit_blend_2pass.mat")
        val litParsed = MatFileParser.parse(litSrc)
        assertEquals("prim_lit_blend_2pass", litParsed.name)
        assertEquals("lit", litParsed.shadingModel)
        assertEquals("transparent", litParsed.blending)
        assertEquals("twoPassesTwoSides", litParsed.transparency)
        assertEquals(
            MaterialBuilder.TransparencyMode.TWO_PASSES_TWO_SIDES,
            MobileMaterialCompiler.mapTransparencyMode(litParsed.transparency),
        )
        assertTrue("prim_lit_blend_2pass must declare doubleSided : true", litParsed.doubleSided)
        assertEquals("add", litParsed.postLightingBlending)
        assertEquals("screenspace", litParsed.reflections)
        assertTrue("prim_lit_blend_2pass must preserve specularAntiAliasing", litParsed.specularAntiAliasing)
        assertTrue("prim_lit_blend_2pass must preserve multiBounceAmbientOcclusion", litParsed.multiBounceAmbientOcclusion)
        assertTrue("prim_lit_blend_2pass must preserve uWaterFogColor", litSrc.contains("uWaterFogColor"))
        assertTrue("prim_lit_blend_2pass must preserve uWaterFogDensity", litSrc.contains("uWaterFogDensity"))

        val unlitSrc = expandedMat("prim_blend_2pass.mat")
        val unlitParsed = MatFileParser.parse(unlitSrc)
        assertEquals("prim_blend_2pass", unlitParsed.name)
        assertEquals("unlit", unlitParsed.shadingModel)
        assertEquals("transparent", unlitParsed.blending)
        assertEquals("twoPassesTwoSides", unlitParsed.transparency)
        assertEquals(
            MaterialBuilder.TransparencyMode.TWO_PASSES_TWO_SIDES,
            MobileMaterialCompiler.mapTransparencyMode(unlitParsed.transparency),
        )
        assertTrue("prim_blend_2pass must declare doubleSided : true", unlitParsed.doubleSided)
        assertTrue("prim_blend_2pass must preserve uWaterFogColor", unlitSrc.contains("uWaterFogColor"))
        assertTrue("prim_blend_2pass must preserve uWaterFogDensity", unlitSrc.contains("uWaterFogDensity"))
    }

    @Test
    fun `two-pass material routing selects two-pass only for double-sided world blend faces when allowed`() {
        // Lit blend routing
        assertEquals(
            "prim_lit_blend_2pass",
            Materials.selectLitBlendMaterialName(doubleSided = true, allowTwoPassBlend = true),
        )
        assertEquals(
            "prim_lit_blend",
            Materials.selectLitBlendMaterialName(doubleSided = false, allowTwoPassBlend = true),
        )
        assertEquals(
            "prim_lit_blend",
            Materials.selectLitBlendMaterialName(doubleSided = true, allowTwoPassBlend = false),
        )

        // Unlit routing (opaque, masked, single-pass blend, two-pass blend, HUD)
        assertEquals(
            "prim_blend_2pass",
            Materials.selectUnlitMaterialName(blend = true, masked = false, doubleSided = true, hud = false, allowTwoPassBlend = true),
        )
        assertEquals(
            "prim_blend",
            Materials.selectUnlitMaterialName(blend = true, masked = false, doubleSided = false, hud = false, allowTwoPassBlend = true),
        )
        assertEquals(
            "prim_blend",
            Materials.selectUnlitMaterialName(blend = true, masked = false, doubleSided = true, hud = false, allowTwoPassBlend = false),
        )
        assertEquals(
            "prim_blend",
            Materials.selectUnlitMaterialName(blend = true, masked = false, doubleSided = true, hud = true, allowTwoPassBlend = true),
        )
        assertEquals(
            "prim_mask",
            Materials.selectUnlitMaterialName(blend = true, masked = true, doubleSided = true, hud = false, allowTwoPassBlend = true),
        )
        assertEquals(
            "prim",
            Materials.selectUnlitMaterialName(blend = false, masked = false, doubleSided = true, hud = false, allowTwoPassBlend = true),
        )
    }

    @Test
    fun `two-pass blend falls back to single-pass under Battery Saver or BudgetTier CONSERVE`() {
        assertTrue(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            ),
        )
        assertTrue(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
            ),
        )
        assertFalse(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            ),
        )
        assertFalse(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            ),
        )
        assertFalse(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            ),
        )
    }

    @Test
    fun `lit and two-pass blend are gated by RenderTierPolicy CONSTRAINED and ThermalPressure ELEVATED`() {
        // CONSTRAINED disables both lit blending and two-pass blending even in BALANCED/FULL budget tiers.
        assertFalse(
            WorldRenderOptimization.isLitBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                tierPolicy = RenderTierPolicy.CONSTRAINED,
            ),
        )
        assertFalse(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                tierPolicy = RenderTierPolicy.CONSTRAINED,
                thermalPressure = ThermalPressure.NONE,
            ),
        )

        // STANDARD and HIGH_END keep lit and two-pass blending enabled under ThermalPressure.NONE.
        for (policy in listOf(RenderTierPolicy.STANDARD, RenderTierPolicy.HIGH_END)) {
            assertTrue(
                WorldRenderOptimization.isLitBlendAllowed(
                    batterySaverActive = false,
                    budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                    tierPolicy = policy,
                ),
            )
            assertTrue(
                WorldRenderOptimization.isTwoPassBlendAllowed(
                    batterySaverActive = false,
                    budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                    tierPolicy = policy,
                    thermalPressure = ThermalPressure.NONE,
                ),
            )
            // ThermalPressure.ELEVATED and THROTTLING disable two-pass blending while keeping lit blending allowed in BALANCED.
            for (pressure in listOf(ThermalPressure.ELEVATED, ThermalPressure.THROTTLING)) {
                assertFalse(
                    WorldRenderOptimization.isTwoPassBlendAllowed(
                        batterySaverActive = false,
                        budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                        tierPolicy = policy,
                        thermalPressure = pressure,
                    ),
                )
            }
        }

        // Battery Saver and CONSERVE still disable lit blending on STANDARD.
        assertFalse(
            WorldRenderOptimization.isLitBlendAllowed(
                batterySaverActive = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                tierPolicy = RenderTierPolicy.STANDARD,
            ),
        )
        assertFalse(
            WorldRenderOptimization.isLitBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
                tierPolicy = RenderTierPolicy.STANDARD,
            ),
        )
    }

    @Test
    fun `material cache keys separate two-pass from single-pass double-sided instances`() {
        val face = FaceAppearance(
            textureId = UUID(0L, 0L),
            color = floatArrayOf(1f, 1f, 1f, 0.5f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val unlit2Pass = UnlitMaterialKey.of(
            app = face,
            textureNative = 42L,
            blend = true,
            doubleSided = true,
            twoPassBlend = true,
            hud = false,
        )
        val unlit1PassDoubleSided = UnlitMaterialKey.of(
            app = face,
            textureNative = 42L,
            blend = true,
            doubleSided = true,
            twoPassBlend = false,
            hud = false,
        )
        val unlitHud = UnlitMaterialKey.of(
            app = face,
            textureNative = 42L,
            blend = true,
            doubleSided = true,
            twoPassBlend = true,
            hud = true,
        )
        assertTrue(unlit2Pass.twoPassBlend)
        assertFalse(unlit1PassDoubleSided.twoPassBlend)
        assertFalse("HUD must never request two-pass blend in cache key", unlitHud.twoPassBlend)
        assertNotEquals(unlit2Pass, unlit1PassDoubleSided)

        val doubleSidedPbr = ResolvedPbr(
            baseColor = floatArrayOf(1f, 1f, 1f, 0.5f),
            metallic = 0f,
            roughness = 0.5f,
            emissive = floatArrayOf(0f, 0f, 0f),
            alphaMode = AlphaMode.BLEND,
            alphaCutoff = 0.5f,
            doubleSided = true,
            textures = emptyMap(),
            transforms = emptyMap(),
        )
        val lit2Pass = LitMaterialKey.ofBlend(
            app = face,
            textureNative = 42L,
            resolved = doubleSidedPbr,
            khrBase = TextureTransform(),
            normalNative = 0L,
            khrNormal = TextureTransform(),
            mrNative = 0L,
            khrMr = TextureTransform(),
            emissiveNative = 0L,
            khrEmissive = TextureTransform(),
            emissiveMask = false,
            legacyNormalUv = false,
            twoPassBlend = true,
        )
        val lit1PassDoubleSided = LitMaterialKey.ofBlend(
            app = face,
            textureNative = 42L,
            resolved = doubleSidedPbr,
            khrBase = TextureTransform(),
            normalNative = 0L,
            khrNormal = TextureTransform(),
            mrNative = 0L,
            khrMr = TextureTransform(),
            emissiveNative = 0L,
            khrEmissive = TextureTransform(),
            emissiveMask = false,
            legacyNormalUv = false,
            twoPassBlend = false,
        )
        assertTrue(lit2Pass.twoPassBlend)
        assertFalse(lit1PassDoubleSided.twoPassBlend)
        assertNotEquals(lit2Pass, lit1PassDoubleSided)
    }

    @Test
    fun `two-pass shader paths are recognized as blend paths by optimization and camera-inside-alpha policies`() {
        assertTrue(WorldRenderOptimization.isBlendShaderPath(WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_2PASS))
        assertTrue(WorldRenderOptimization.isBlendShaderPath(WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND_2PASS))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim_lit"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim_lit_mask"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim"))

        // Blend tier transition triggers rebind for both two-pass paths.
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = false,
                appliedShaderPath = "prim_lit_blend_2pass",
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = false,
                allowLitBlend = true,
                appliedShaderPath = "prim_blend_2pass",
            ),
        )

        val guard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = true,
            staticHidden = false,
            faceAlpha = 1f,
            appliedShaderPath = "prim_lit_blend_2pass",
            appliedHighlightTransparent = false,
            appliedLitBlendAllowed = true,
            allowLitBlend = false,
        )
        assertTrue(guard.wantEarlyHighlight)
        assertTrue(guard.blendTierChanged)

        // Thermal transition flipping only allowTwoPassBlend triggers rebind on blend faces but skips prim_blend_highlight.
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedShaderPath = "prim_lit_blend_2pass",
                appliedTwoPassBlendAllowed = true,
                allowTwoPassBlend = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedShaderPath = "prim_lit_blend",
                appliedTwoPassBlendAllowed = false,
                allowTwoPassBlend = true,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedShaderPath = "prim_blend_highlight",
                appliedTwoPassBlendAllowed = true,
                allowTwoPassBlend = false,
            ),
        )

        // CameraInsideAlphaPolicy recognizes two-pass blend paths identically to single-pass.
        val eye = Vec3(10f, 10f, 10f)
        val center = Vec3(10f, 10f, 10f)
        val half = Vec3(2f, 2f, 2f)
        assertTrue(
            CameraInsideAlphaPolicy.shouldHide(
                arrayOf("prim_lit_blend_2pass", "prim_blend_2pass"),
                isAvatarOrAttachment = false,
                eye = eye,
                center = center,
                halfExtents = half,
                worldRot = Quat.IDENTITY,
            ),
        )
        assertFalse(
            CameraInsideAlphaPolicy.shouldHide(
                arrayOf("prim_lit", "prim_lit_blend_2pass"),
                isAvatarOrAttachment = false,
                eye = eye,
                center = center,
                halfExtents = half,
                worldRot = Quat.IDENTITY,
            ),
        )
    }

    @Test
    fun `resolveSplitRenderablePlan partitions mixed-face objects and preserves priority ordering`() {
        // Verify FilamentRenderPolicy priority ordering invariant: opaque (4) < water (5) < transparent (6)
        assertTrue(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD < FilamentRenderPolicy.PRIORITY_WATER)
        assertTrue(FilamentRenderPolicy.PRIORITY_WATER < FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)

        // All-opaque / masked -> single primary renderable
        val opaquePlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = arrayOf("prim_lit", "prim_lit_mask", "prim"),
        )
        assertFalse(opaquePlan.isMixed)
        assertArrayEquals(intArrayOf(0, 1, 2), opaquePlan.primaryFaceIndices)
        assertArrayEquals(IntArray(0), opaquePlan.blendFaceIndices)
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, opaquePlan.primaryPriority)
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, opaquePlan.primaryWaterLayerMaskValues)
        assertNull(opaquePlan.blendPriority)
        assertNull(opaquePlan.blendWaterLayerMaskValues)

        // All-blend (including 2-pass) -> single primary renderable at transparent priority & non-caster layer
        val allBlendPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = arrayOf("prim_lit_blend", "prim_lit_blend_2pass", "prim_blend_2pass"),
        )
        assertFalse(allBlendPlan.isMixed)
        assertArrayEquals(intArrayOf(0, 1, 2), allBlendPlan.primaryFaceIndices)
        assertArrayEquals(IntArray(0), allBlendPlan.blendFaceIndices)
        assertEquals(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES, allBlendPlan.primaryPriority)
        assertEquals(WaterRenderLayers.NON_CASTER_LAYER_VALUES, allBlendPlan.primaryWaterLayerMaskValues)
        assertNull(allBlendPlan.blendPriority)
        assertNull(allBlendPlan.blendWaterLayerMaskValues)

        // Mixed-face -> opaque primary + companion blend entity
        val mixedPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = arrayOf("prim_lit", "prim_lit_blend_2pass", "prim_lit_mask", "prim_blend"),
        )
        assertTrue(mixedPlan.isMixed)
        assertArrayEquals(intArrayOf(0, 2), mixedPlan.primaryFaceIndices)
        assertArrayEquals(intArrayOf(1, 3), mixedPlan.blendFaceIndices)
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, mixedPlan.primaryPriority)
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, mixedPlan.primaryWaterLayerMaskValues)
        assertEquals(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES, mixedPlan.blendPriority)
        assertEquals(WaterRenderLayers.NON_CASTER_LAYER_VALUES, mixedPlan.blendWaterLayerMaskValues)

        // Mirror preserves mirror layer ownership (null water layer mask) on primary, while companion blend stays non-caster
        val mirrorMixedPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = arrayOf("prim_mirror", "prim_lit_blend_2pass"),
            isMirror = true,
        )
        assertTrue(mirrorMixedPlan.isMixed)
        assertNull(mirrorMixedPlan.primaryWaterLayerMaskValues)
        assertEquals(WaterRenderLayers.NON_CASTER_LAYER_VALUES, mirrorMixedPlan.blendWaterLayerMaskValues)

        // HUD objects are never split and keep null water layer mask
        val hudMixedPlan = WorldRenderOptimization.resolveSplitRenderablePlan(
            shaderPaths = arrayOf("prim", "prim_blend"),
            hud = true,
        )
        assertFalse("HUD objects must not split into companion blend entities", hudMixedPlan.isMixed)
        assertArrayEquals(intArrayOf(0, 1), hudMixedPlan.primaryFaceIndices)
        assertArrayEquals(IntArray(0), hudMixedPlan.blendFaceIndices)
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, hudMixedPlan.primaryPriority)
        assertNull(hudMixedPlan.primaryWaterLayerMaskValues)
    }

    @Test
    fun `SplitRenderableLifecycle synchronizes companion entity across mixed transitions and cleans up without leaks`() {
        var nextEntityId = 100
        val liveEntities = linkedSetOf(1)
        val builtFaces = mutableMapOf<Int, IntArray>()
        val priorities = mutableMapOf<Int, Int>()
        val waterLayers = mutableMapOf<Int, Int?>()
        val inScene = mutableSetOf(1)
        val transformsApplied = mutableListOf<Int>()
        val bonesSynced = mutableListOf<Int>()
        var rebuildCount = 0

        val primaryEntity = 1
        var blendEntity = 0
        var primaryFaces = intArrayOf(0, 1)
        var blendFaces = IntArray(0)

        fun applySync(plan: WorldRenderOptimization.SplitRenderablePlan, hidden: Boolean = false): WorldRenderOptimization.SplitRenderableLifecycle.SyncResult {
            val result = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
                primaryEntity = primaryEntity,
                currentBlendEntity = blendEntity,
                currentPrimaryFaceIndices = primaryFaces,
                currentBlendFaceIndices = blendFaces,
                plan = plan,
                hiddenInScene = hidden,
                createCompanionEntity = {
                    val created = nextEntityId++
                    liveEntities += created
                    created
                },
                destroyCompanionEntity = { entity ->
                    assertTrue("Companion entity $entity must be live before destroy", liveEntities.remove(entity))
                    builtFaces.remove(entity)
                    priorities.remove(entity)
                    waterLayers.remove(entity)
                    inScene.remove(entity)
                },
                rebuildRenderable = { entity, faceIndices, priority, waterLayerMaskValues, addToScene ->
                    rebuildCount++
                    builtFaces[entity] = faceIndices.copyOf()
                    priorities[entity] = priority
                    waterLayers[entity] = waterLayerMaskValues
                    if (addToScene) inScene += entity else inScene -= entity
                },
                updatePriorityAndLayer = { entity, priority, waterLayerMaskValues ->
                    priorities[entity] = priority
                    waterLayers[entity] = waterLayerMaskValues
                },
                applyCompanionTransform = { entity -> transformsApplied += entity },
                syncSkinningBones = { entity -> bonesSynced += entity },
            )
            blendEntity = result.blendEntity
            primaryFaces = result.primaryFaceIndices
            blendFaces = result.blendFaceIndices
            return result
        }

        // 1. Transition from all-opaque [0, 1] -> mixed [0] opaque + [1] blend
        val mixedPlan = WorldRenderOptimization.resolveSplitRenderablePlan(arrayOf("prim_lit", "prim_lit_blend_2pass"))
        val r1 = applySync(mixedPlan)
        assertTrue(r1.rebuilt)
        assertEquals(100, blendEntity)
        assertEquals(setOf(1, 100), liveEntities)
        assertArrayEquals(intArrayOf(0), builtFaces[1])
        assertArrayEquals(intArrayOf(1), builtFaces[100])
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, priorities[1])
        assertEquals(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES, priorities[100])
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, waterLayers[1])
        assertEquals(WaterRenderLayers.NON_CASTER_LAYER_VALUES, waterLayers[100])
        assertEquals(listOf(100), transformsApplied)
        assertEquals(listOf(1, 100), bonesSynced)
        assertEquals(setOf(1, 100), inScene)

        // 2. Steady-state rebind with unchanged partition does not rebuild or allocate a new entity
        val rebuildsBefore = rebuildCount
        val r2 = applySync(mixedPlan)
        assertFalse(r2.rebuilt)
        assertEquals(rebuildsBefore, rebuildCount)
        assertEquals(100, blendEntity)

        // 3. forEachEntity visits both primary and companion entities (for transforms/visibility/shadows/AABBs)
        val visited = mutableListOf<Int>()
        WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(primaryEntity, blendEntity) { visited += it }
        assertEquals(listOf(1, 100), visited)

        // 4. Transition back to all-opaque destroys companion entity cleanly
        val opaquePlan = WorldRenderOptimization.resolveSplitRenderablePlan(arrayOf("prim_lit", "prim_lit"))
        val r3 = applySync(opaquePlan)
        assertTrue(r3.rebuilt)
        assertEquals(0, blendEntity)
        assertEquals(setOf(1), liveEntities)
        assertArrayEquals(intArrayOf(0, 1), builtFaces[1])
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, priorities[1])
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, waterLayers[1])

        // 5. Re-split while hiddenInScene = true keeps both entities detached from scene, then teardown destroys both
        val r4 = applySync(mixedPlan, hidden = true)
        assertTrue(r4.rebuilt)
        assertEquals(101, blendEntity)
        assertTrue("Hidden split entities must stay detached from scene", inScene.isEmpty())

        WorldRenderOptimization.SplitRenderableLifecycle.destroyEntities(primaryEntity, blendEntity) { entity ->
            assertTrue("Entity $entity must be live on teardown", liveEntities.remove(entity))
        }
        assertTrue("All entities must be destroyed with zero leaks", liveEntities.isEmpty())
    }
}
