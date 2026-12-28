package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.classifyDeviceTier
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.FilamentQualityLevel
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FilamentSsrQualityPlan
import app.linkpoint.core.scene.FilamentTaaBoxType
import app.linkpoint.core.scene.FilamentTaaQualityPlan
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.ResolvedAlphaKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.WaterRenderLayers
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.SharedEffectsBudgetResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldRenderOptimizationTest {

    @Test
    fun `bounds clamping enforces Second Life mobile rendering limits`() {
        assertEquals(WorldRenderOptimization.MIN_DRAW_DISTANCE_METERS, WorldRenderOptimization.clampDrawDistance(8f), 0.001f)
        assertEquals(WorldRenderOptimization.MAX_DRAW_DISTANCE_METERS, WorldRenderOptimization.clampDrawDistance(1024f), 0.001f)
        assertEquals(256f, WorldRenderOptimization.clampDrawDistance(256f), 0.001f)

        assertEquals(WorldRenderOptimization.MIN_DRAWN_OBJECTS, WorldRenderOptimization.clampMaxObjects(50))
        assertEquals(WorldRenderOptimization.MAX_DRAWN_OBJECTS, WorldRenderOptimization.clampMaxObjects(9999))
        assertEquals(1200, WorldRenderOptimization.clampMaxObjects(1200))

        assertEquals(WorldRenderOptimization.MIN_LOD_FACTOR, WorldRenderOptimization.clampLodFactor(0.1f), 0.001f)
        assertEquals(WorldRenderOptimization.MAX_LOD_FACTOR, WorldRenderOptimization.clampLodFactor(8.0f), 0.001f)
        assertEquals(2.5f, WorldRenderOptimization.clampLodFactor(2.5f), 0.001f)
    }

    @Test
    fun `all 7 SL quality presets monotonically increase fidelity and round-trip through matchingPreset`() {
        assertEquals(7, GraphicsPreset.entries.size)
        assertEquals(GraphicsPreset.LOW, GraphicsPreset.byLevel(0))
        assertEquals(GraphicsPreset.ULTRA, GraphicsPreset.byLevel(6))
        assertEquals(GraphicsPreset.MID, GraphicsPreset.byKey("balanced"))

        for (i in 1 until GraphicsPreset.entries.size) {
            val prev = GraphicsPreset.entries[i - 1]
            val curr = GraphicsPreset.entries[i]
            assertEquals(i, curr.level)
            assertTrue("${curr.label} draw distance should exceed ${prev.label}", curr.drawDistanceMeters > prev.drawDistanceMeters)
            assertTrue("${curr.label} max objects should exceed ${prev.label}", curr.maxDrawnObjects > prev.maxDrawnObjects)
            assertTrue("${curr.label} LOD factor should exceed ${prev.label}", curr.lodFactor > prev.lodFactor)
            assertTrue("${curr.label} shadow detail should not regress", curr.shadowDetail >= prev.shadowDetail)
            assertTrue("${curr.label} bounce light should not regress", curr.bounceLightLevel >= prev.bounceLightLevel)
            assertTrue("${curr.label} adaptive exposure should not regress", !prev.adaptiveExposure || curr.adaptiveExposure)
            assertTrue(
                "${curr.label} Filament local lights should not regress",
                curr.maxFilamentLocalLights >= prev.maxFilamentLocalLights,
            )
            assertTrue(
                "${curr.label} GLES local lights should not regress",
                curr.maxGlesLocalLights >= prev.maxGlesLocalLights,
            )
            assertTrue(
                "${curr.label} particle cap should not regress",
                curr.maxParticles >= prev.maxParticles,
            )
            assertTrue(
                "${curr.label} weather drop cap should not regress",
                curr.maxWeatherDrops >= prev.maxWeatherDrops,
            )
            assertTrue(
                "${curr.label} anisotropy level should not regress",
                curr.anisotropyLevel >= prev.anisotropyLevel,
            )
            assertTrue(
                "${curr.label} terrain triplanar should not regress",
                !prev.terrainTriplanarEnabled || curr.terrainTriplanarEnabled,
            )
        }

        assertEquals(0f, GraphicsPreset.LOW.anisotropyLevel, 0.001f)
        assertEquals(2f, GraphicsPreset.LOW_MID.anisotropyLevel, 0.001f)
        assertEquals(4f, GraphicsPreset.MID.anisotropyLevel, 0.001f)
        assertEquals(4f, GraphicsPreset.MID_HIGH.anisotropyLevel, 0.001f)
        for (preset in listOf(GraphicsPreset.LOW, GraphicsPreset.LOW_MID, GraphicsPreset.MID, GraphicsPreset.MID_HIGH)) {
            assertFalse("${preset.label} should disable terrain triplanar", preset.terrainTriplanarEnabled)
        }
        for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
            assertEquals(8f, preset.anisotropyLevel, 0.001f)
            assertTrue("${preset.label} should enable terrain triplanar", preset.terrainTriplanarEnabled)
        }

        for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
            assertEquals(24, preset.maxFilamentLocalLights)
            assertEquals(8, preset.maxGlesLocalLights)
            assertEquals(1536, preset.maxParticles)
            assertEquals(1024, preset.maxWeatherDrops)
        }

        for (preset in GraphicsPreset.entries) {
            val snap = preset.toSnapshot()
            assertEquals(preset, WorldRenderOptimization.matchingPreset(snap))
            assertEquals(preset.level, WorldRenderOptimization.nearestPresetLevel(snap))
        }

        // Afterlight-study interior light: off through the recommended
        // Mid preset, tint + adaptation from Mid-High, strong at the top.
        assertEquals(0, GraphicsPreset.MID.bounceLightLevel)
        assertFalse(GraphicsPreset.MID.adaptiveExposure)
        assertEquals(1, GraphicsPreset.MID_HIGH.bounceLightLevel)
        assertTrue(GraphicsPreset.MID_HIGH.adaptiveExposure)
        assertEquals(2, GraphicsPreset.ULTRA.bounceLightLevel)

        val custom = GraphicsPreset.MID.toSnapshot().copy(drawDistanceMeters = 192f)
        assertNull(WorldRenderOptimization.matchingPreset(custom))
        val nearest = WorldRenderOptimization.nearestPresetLevel(custom)
        assertTrue(nearest in GraphicsPreset.MID.level..GraphicsPreset.HIGH.level)
    }

    @Test
    fun `SavedGraphicsPresetCodec round-trips named presets and clamps values`() {
        val rawPresets = listOf(
            SavedGraphicsPreset(
                name = "  Clubbing   Mode  ",
                snapshot = GraphicsPreset.LOW_MID.toSnapshot().copy(drawDistanceMeters = 72f, maxAvatarComplexity = 45_000),
            ),
            SavedGraphicsPreset(
                name = "Photography",
                snapshot = GraphicsPreset.ULTRA.toSnapshot().copy(drawDistanceMeters = 999f, lodFactor = 9.0f),
            ),
        )
        val encoded = SavedGraphicsPresetCodec.encode(rawPresets)
        val decoded = SavedGraphicsPresetCodec.decode(encoded)

        assertEquals(2, decoded.size)
        assertEquals("Clubbing Mode", decoded[0].name)
        assertEquals(72f, decoded[0].snapshot.drawDistanceMeters, 0.001f)
        assertEquals(45_000, decoded[0].snapshot.maxAvatarComplexity)

        assertEquals("Photography", decoded[1].name)
        assertEquals(WorldRenderOptimization.MAX_DRAW_DISTANCE_METERS, decoded[1].snapshot.drawDistanceMeters, 0.001f)
        assertEquals(WorldRenderOptimization.MAX_LOD_FACTOR, decoded[1].snapshot.lodFactor, 0.001f)
        assertTrue(SavedGraphicsPresetCodec.decode("not-json").isEmpty())
    }

    @Test
    fun `shouldCastShadows skips HUD, distant, tiny far props, and transparent prims`() {
        val opaqueFace = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val glassFace = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 0.15f), 1f, 1f, 0f)
        val opaquePrim = SimObject(localId = 1L, pcode = PCode.PRIM, textures = TextureEntry(opaqueFace, emptyMap()))
        val glassPrim = SimObject(localId = 2L, pcode = PCode.PRIM, textures = TextureEntry(glassFace, emptyMap()))
        val mixedPrim = SimObject(localId = 3L, pcode = PCode.PRIM, textures = TextureEntry(glassFace, mapOf(0 to opaqueFace)))
        val avatar = SimObject(localId = 4L, pcode = PCode.AVATAR)

        assertFalse(WorldRenderOptimization.shouldCastShadows(opaquePrim, hud = true, distanceMeters = 1f, boundingRadiusMeters = 1f, drawDistanceMeters = 160f))
        assertTrue(WorldRenderOptimization.shouldCastShadows(opaquePrim, hud = false, distanceMeters = 15f, boundingRadiusMeters = 1.2f, drawDistanceMeters = 160f))
        assertFalse(WorldRenderOptimization.shouldCastShadows(opaquePrim, hud = false, distanceMeters = 110f, boundingRadiusMeters = 3.0f, drawDistanceMeters = 160f))
        assertFalse(WorldRenderOptimization.shouldCastShadows(opaquePrim, hud = false, distanceMeters = 35f, boundingRadiusMeters = 0.15f, drawDistanceMeters = 160f))
        assertTrue(WorldRenderOptimization.shouldCastShadows(opaquePrim, hud = false, distanceMeters = 10f, boundingRadiusMeters = 0.15f, drawDistanceMeters = 160f))
        assertFalse(WorldRenderOptimization.shouldCastShadows(glassPrim, hud = false, distanceMeters = 8f, boundingRadiusMeters = 2.0f, drawDistanceMeters = 160f))
        assertTrue(WorldRenderOptimization.shouldCastShadows(mixedPrim, hud = false, distanceMeters = 8f, boundingRadiusMeters = 2.0f, drawDistanceMeters = 160f))
        assertTrue(WorldRenderOptimization.shouldCastShadows(avatar, hud = false, distanceMeters = 40f, boundingRadiusMeters = 1.0f, drawDistanceMeters = 160f))
        assertFalse(WorldRenderOptimization.shouldCastShadows(avatar, hud = false, distanceMeters = 120f, boundingRadiusMeters = 1.0f, drawDistanceMeters = 160f))
    }

    @Test
    fun `shouldCastShadows handles PBR AlphaMode BLEND, MASK, OPAQUE, mixed faces, and uncached fallback`() {
        val opaqueFace = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val glassFace = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 0.15f), 1f, 1f, 0f)
        val matA = java.util.UUID(0L, 1L)
        val matB = java.util.UUID(0L, 2L)

        // Fully AlphaMode.BLEND PBR object (even with opaque legacy TextureEntry default) skips shadows
        val pbrGlassMultiFace = SimObject(
            localId = 10L,
            pcode = PCode.PRIM,
            textures = TextureEntry(opaqueFace, emptyMap()),
            materialIds = listOf(matA, matB),
        )
        assertFalse(
            WorldRenderOptimization.shouldCastShadows(
                pbrGlassMultiFace,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { AlphaMode.BLEND },
            ),
        )

        // Fully AlphaMode.BLEND via override with no materialIds also skips shadows
        val pbrOverrideGlass = SimObject(
            localId = 11L,
            pcode = PCode.PRIM,
            textures = TextureEntry(opaqueFace, emptyMap()),
        )
        assertFalse(
            WorldRenderOptimization.shouldCastShadows(
                pbrOverrideGlass,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { AlphaMode.BLEND },
            ),
        )

        // Mixed opaque + AlphaMode.BLEND PBR object still casts shadows for its opaque face
        assertTrue(
            WorldRenderOptimization.shouldCastShadows(
                pbrGlassMultiFace,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { idx -> if (idx == 0) AlphaMode.BLEND else AlphaMode.OPAQUE },
            ),
        )

        // AlphaMode.MASK (foliage) and AlphaMode.OPAQUE cast shadows even when legacy alpha < 0.35
        val legacyGlassWithPbr = SimObject(
            localId = 12L,
            pcode = PCode.PRIM,
            textures = TextureEntry(glassFace, emptyMap()),
            materialIds = listOf(matA),
        )
        assertTrue(
            WorldRenderOptimization.shouldCastShadows(
                legacyGlassWithPbr,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { AlphaMode.MASK },
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldCastShadows(
                legacyGlassWithPbr,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { AlphaMode.OPAQUE },
            ),
        )

        // Mixed AlphaMode.BLEND + AlphaMode.MASK casts shadows for the masked face
        assertTrue(
            WorldRenderOptimization.shouldCastShadows(
                pbrGlassMultiFace,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { idx -> if (idx == 0) AlphaMode.BLEND else AlphaMode.MASK },
            ),
        )

        // Uncached PBR asset (pbrAlphaModeForFace returns null) falls back to legacy TextureEntry alpha
        assertTrue(
            WorldRenderOptimization.shouldCastShadows(
                pbrGlassMultiFace,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { null },
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldCastShadows(
                legacyGlassWithPbr,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { null },
            ),
        )

        // Mixed legacy glass + PBR blend on the only opaque legacy face skips shadows
        val legacyMixedOverriddenToBlend = SimObject(
            localId = 13L,
            pcode = PCode.PRIM,
            textures = TextureEntry(glassFace, mapOf(0 to opaqueFace)),
        )
        assertFalse(
            WorldRenderOptimization.shouldCastShadows(
                legacyMixedOverriddenToBlend,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { idx -> if (idx == 0) AlphaMode.BLEND else null },
            ),
        )

        // Single-face PBR blend override on an otherwise legacy-opaque multi-face prim still casts shadows
        val legacyOpaqueWithOneBlendFace = SimObject(
            localId = 14L,
            pcode = PCode.PRIM,
            textures = TextureEntry(opaqueFace, mapOf(0 to opaqueFace)),
        )
        assertTrue(
            WorldRenderOptimization.shouldCastShadows(
                legacyOpaqueWithOneBlendFace,
                hud = false,
                distanceMeters = 8f,
                boundingRadiusMeters = 2.0f,
                drawDistanceMeters = 160f,
                pbrAlphaModeForFace = { idx -> if (idx == 0) AlphaMode.BLEND else null },
            ),
        )
    }

    @Test
    fun `SplitRenderableLifecycle disables castShadows on companion blendEntity and all-blend primary transitions`() {
        assertTrue(
            WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                isCompanionBlendEntity = false,
                objectCastShadows = true,
            ),
        )
        assertFalse(
            WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                isCompanionBlendEntity = true,
                objectCastShadows = true,
            ),
        )
        assertFalse(
            WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                isCompanionBlendEntity = false,
                objectCastShadows = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                isCompanionBlendEntity = false,
                objectCastShadows = true,
                allFacesPbrBlend = true,
            ),
        )

        val primaryEntity = 1
        var blendEntity = 0
        var primaryFaces = intArrayOf(0, 1)
        var blendFaces = IntArray(0)
        val castShadowByEntity = mutableMapOf<Int, Boolean>()

        val mixedPlan = WorldRenderOptimization.resolveSplitRenderablePlan(arrayOf("prim_lit", "prim_lit_blend"))
        val mixedResult = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
            primaryEntity = primaryEntity,
            currentBlendEntity = blendEntity,
            currentPrimaryFaceIndices = primaryFaces,
            currentBlendFaceIndices = blendFaces,
            plan = mixedPlan,
            hiddenInScene = false,
            createCompanionEntity = { 2 },
            destroyCompanionEntity = { castShadowByEntity.remove(it) },
            rebuildRenderable = { entity, _, _, _, _ ->
                castShadowByEntity[entity] = WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                    isCompanionBlendEntity = entity != primaryEntity,
                    objectCastShadows = true,
                )
            },
            updatePriorityAndLayer = { _, _, _ -> },
            applyCompanionTransform = {},
            syncSkinningBones = {},
        )
        blendEntity = mixedResult.blendEntity
        primaryFaces = mixedResult.primaryFaceIndices
        blendFaces = mixedResult.blendFaceIndices

        assertEquals(true, castShadowByEntity[primaryEntity])
        assertEquals(false, castShadowByEntity[blendEntity])

        // Transitioning all faces to AlphaMode.BLEND collapses back to primaryEntity with castShadows = false
        val allBlendPlan = WorldRenderOptimization.resolveSplitRenderablePlan(arrayOf("prim_lit_blend", "prim_lit_blend"))
        val allBlendResult = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
            primaryEntity = primaryEntity,
            currentBlendEntity = blendEntity,
            currentPrimaryFaceIndices = primaryFaces,
            currentBlendFaceIndices = blendFaces,
            plan = allBlendPlan,
            hiddenInScene = false,
            createCompanionEntity = { 3 },
            destroyCompanionEntity = { castShadowByEntity.remove(it) },
            rebuildRenderable = { entity, _, _, _, _ ->
                castShadowByEntity[entity] = WorldRenderOptimization.SplitRenderableLifecycle.resolveEntityCastShadows(
                    isCompanionBlendEntity = entity != primaryEntity,
                    objectCastShadows = true,
                    allFacesPbrBlend = true,
                )
            },
            updatePriorityAndLayer = { _, _, _ -> },
            applyCompanionTransform = {},
            syncSkinningBones = {},
        )
        assertEquals(0, allBlendResult.blendEntity)
        assertEquals(false, castShadowByEntity[primaryEntity])
    }

    @Test
    fun `dynamicResolutionMinScale adapts to graphics budget tiers`() {
        assertEquals(0.60f, WorldRenderOptimization.dynamicResolutionMinScale(64f, 500), 0.001f)
        assertEquals(0.70f, WorldRenderOptimization.dynamicResolutionMinScale(160f, 1300), 0.001f)
        assertEquals(0.80f, WorldRenderOptimization.dynamicResolutionMinScale(320f, 2000), 0.001f)
    }

    @Test
    fun `battery saver forces reduced 3D render resolution scale and lightweight upscaling`() {
        val eco = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 512f,
            maxDrawnObjects = 2500,
            batterySaverEnabled = true,
        )
        assertTrue(eco.enabled)
        assertEquals(WorldRenderOptimization.BATTERY_SAVER_MIN_RES_SCALE, eco.minScale, 0.001f)
        assertEquals(WorldRenderOptimization.BATTERY_SAVER_MAX_RES_SCALE, eco.maxScale, 0.001f)
        assertFalse(eco.highQualityUpscaling)

        val normal = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 320f,
            maxDrawnObjects = 2000,
            batterySaverEnabled = false,
        )
        assertFalse(normal.enabled)
        assertEquals(0.80f, normal.minScale, 0.001f)
        assertEquals(1.0f, normal.maxScale, 0.001f)
        assertTrue(normal.highQualityUpscaling)
        assertFalse(normal.capOptionalPostFx)
    }

    @Test
    fun `resolveRenderResolutionProfile maps thermal headroom tiers to progressive scale and post-FX caps`() {
        val normal = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 320f,
            maxDrawnObjects = 2000,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.NORMAL,
        )
        assertFalse(normal.enabled)
        assertEquals(1.0f, normal.maxScale, 0.001f)
        assertTrue(normal.highQualityUpscaling)
        assertFalse(normal.capOptionalPostFx)

        // 0.75f..0.90f: step down dynamic resolution ceiling by 10% (0.90f) and cap optional post-FX.
        val preThrottle = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 320f,
            maxDrawnObjects = 2000,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
        )
        assertTrue(preThrottle.enabled)
        assertEquals(0.80f, preThrottle.minScale, 0.001f)
        assertEquals(WorldRenderOptimization.THERMAL_PRE_THROTTLE_MAX_RES_SCALE, preThrottle.maxScale, 0.001f)
        assertTrue(preThrottle.highQualityUpscaling)
        assertTrue(preThrottle.capOptionalPostFx)

        // >= 0.90f or THERMAL_STATUS_MODERATE: engage full thermal protection (reduced render scale + post-FX cap).
        val throttled = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 320f,
            maxDrawnObjects = 2000,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.THROTTLED,
        )
        assertTrue(throttled.enabled)
        assertEquals(WorldRenderOptimization.THERMAL_PROTECT_MIN_RES_SCALE, throttled.minScale, 0.001f)
        assertEquals(WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE, throttled.maxScale, 0.001f)
        assertFalse(throttled.highQualityUpscaling)
        assertTrue(throttled.capOptionalPostFx)
    }

    @Test
    fun `resolveRenderResolutionProfile applies governor bounds under GPU overload even when thermal tier is normal`() {
        val balanced = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 256f,
            maxDrawnObjects = 1800,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.NORMAL,
            governorMaxScale = 0.90f,
            governorMinScale = 0.60f,
        )
        assertTrue(balanced.enabled)
        assertEquals(0.60f, balanced.minScale, 0.001f)
        assertEquals(0.90f, balanced.maxScale, 0.001f)
        assertTrue(balanced.highQualityUpscaling)

        val conserve = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 256f,
            maxDrawnObjects = 1800,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.NORMAL,
            governorMaxScale = 0.72f,
            governorMinScale = 0.50f,
        )
        assertTrue(conserve.enabled)
        assertEquals(0.50f, conserve.minScale, 0.001f)
        assertEquals(0.72f, conserve.maxScale, 0.001f)
        assertFalse(conserve.highQualityUpscaling)
    }

    @Test
    fun `resolveEffectiveDrawDistanceMeters scales culling distance with 64m safety floor without mutating user range`() {
        assertEquals(256f, WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(256f, 1.0f), 0.001f)
        assertEquals(204.8f, WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(256f, 0.80f), 0.01f)
        assertEquals(153.6f, WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(256f, 0.60f), 0.01f)
        // Clamps above 64m floor when user draw distance >= 64m
        assertEquals(64f, WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(96f, 0.60f), 0.001f)
        assertEquals(64f, WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(64f, 0.60f), 0.001f)
        // Does not inflate draw distance if user explicitly chose < 64m
        assertEquals(48f, WorldRenderOptimization.resolveEffectiveDrawDistanceMeters(48f, 0.60f), 0.001f)
    }

    @Test
    fun `resolveEffectiveMaxDrawnObjects scales object cap with safety floor and handles invalid scales`() {
        // Standard default (1000) across FULL (1.0f), BALANCED (0.75f), CONSERVE (0.50f)
        assertEquals(1000, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, 1.0f))
        assertEquals(750, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, 0.75f))
        assertEquals(500, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, 0.50f))

        // DeviceTier.CONSTRAINED default (350) scales down without collapsing
        assertEquals(350, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(350, 1.0f))
        assertEquals(263, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(350, 0.75f))
        assertEquals(175, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(350, 0.50f))

        // MIN_DRAWN_OBJECTS (300) hits MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR (150) at CONSERVE and lower scales
        assertEquals(225, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(300, 0.75f))
        assertEquals(
            WorldRenderOptimization.MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(300, 0.50f),
        )
        assertEquals(
            WorldRenderOptimization.MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(300, 0.10f),
        )

        // Clamps out-of-range user cap before scaling
        assertEquals(
            WorldRenderOptimization.MIN_DRAWN_OBJECTS,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(50, 1.0f),
        )
        assertEquals(
            WorldRenderOptimization.MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(50, 0.50f),
        )
        assertEquals(1250, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(9999, 0.50f))

        // Invalid and extreme scale values are safely coerced
        assertEquals(
            WorldRenderOptimization.MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, 0.0f),
        )
        assertEquals(
            WorldRenderOptimization.MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, -0.5f),
        )
        assertEquals(
            WorldRenderOptimization.MIN_EFFECTIVE_DRAWN_OBJECTS_FLOOR,
            WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, Float.NEGATIVE_INFINITY),
        )
        assertEquals(1000, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, 1.5f))
        assertEquals(1000, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, Float.POSITIVE_INFINITY))
        assertEquals(1000, WorldRenderOptimization.resolveEffectiveMaxDrawnObjects(1000, Float.NaN))
    }

    @Test
    fun `resolveEffectiveMaxAvatarComplexity clamps constrained tier floors minimum and preserves unlimited`() {
        // STANDARD tier scales across FULL (1.0f), BALANCED (0.75f), CONSERVE (0.50f)
        assertEquals(120_000, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 1.0f, DeviceTier.STANDARD))
        assertEquals(90_000, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 0.75f, DeviceTier.STANDARD))
        assertEquals(60_000, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 0.50f, DeviceTier.STANDARD))

        // CONSTRAINED tier caps high user ceilings (120k, 350k) at DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity (35k)
        assertEquals(
            DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 1.0f, DeviceTier.CONSTRAINED),
        )
        assertEquals(
            DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(350_000, 1.0f, DeviceTier.CONSTRAINED),
        )
        assertEquals(26_250, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 0.75f, DeviceTier.CONSTRAINED))
        assertEquals(17_500, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(350_000, 0.50f, DeviceTier.CONSTRAINED))

        // Floors any positive scaled ceiling at AvatarComplexity.MIN_COMPLEXITY_LIMIT (15,000)
        assertEquals(
            app.linkpoint.core.scene.AvatarComplexity.MIN_COMPLEXITY_LIMIT,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(20_000, 0.50f, DeviceTier.CONSTRAINED),
        )
        assertEquals(
            app.linkpoint.core.scene.AvatarComplexity.MIN_COMPLEXITY_LIMIT,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(15_000, 0.50f, DeviceTier.STANDARD),
        )
        assertEquals(
            app.linkpoint.core.scene.AvatarComplexity.MIN_COMPLEXITY_LIMIT,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(10_000, 1.0f, DeviceTier.STANDARD),
        )

        // Preserves 0 (unlimited) across all tiers and scales
        assertEquals(0, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(0, 1.0f, DeviceTier.STANDARD))
        assertEquals(0, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(0, 0.50f, DeviceTier.CONSTRAINED))
        assertEquals(0, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(-1, 0.75f, DeviceTier.CONSTRAINED))

        // Handles NaN and out-of-range scales safely
        assertEquals(120_000, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, Float.NaN, DeviceTier.STANDARD))
        assertEquals(120_000, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 1.5f, DeviceTier.STANDARD))
        assertEquals(120_000, WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, Float.POSITIVE_INFINITY, DeviceTier.STANDARD))
        assertEquals(
            app.linkpoint.core.scene.AvatarComplexity.MIN_COMPLEXITY_LIMIT,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, 0.0f, DeviceTier.STANDARD),
        )
        assertEquals(
            app.linkpoint.core.scene.AvatarComplexity.MIN_COMPLEXITY_LIMIT,
            WorldRenderOptimization.resolveEffectiveMaxAvatarComplexity(120_000, Float.NEGATIVE_INFINITY, DeviceTier.STANDARD),
        )
    }

    @Test
    fun `reconcileEffectiveMaxAvatarComplexity notifies only when effective ceiling changes`() {
        var notifications = 0
        var lastNotified = -1

        // Initial sentinel does not fire a spurious change notification
        val initial = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = Int.MIN_VALUE,
            userMaxAvatarComplexity = 120_000,
            avatarComplexityScale = 1.0f,
            deviceTier = DeviceTier.STANDARD,
        ) {
            notifications++
            lastNotified = it
        }
        assertEquals(120_000, initial)
        assertEquals(0, notifications)

        // Same inputs do not notify
        val unchanged = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = initial,
            userMaxAvatarComplexity = 120_000,
            avatarComplexityScale = 1.0f,
            deviceTier = DeviceTier.STANDARD,
        ) {
            notifications++
            lastNotified = it
        }
        assertEquals(120_000, unchanged)
        assertEquals(0, notifications)

        // Runtime downgrade to CONSTRAINED + BALANCED changes effective ceiling and notifies
        val constrainedBalanced = WorldRenderOptimization.reconcileEffectiveMaxAvatarComplexity(
            previousEffectiveCeiling = unchanged,
            userMaxAvatarComplexity = 120_000,
            avatarComplexityScale = 0.75f,
            deviceTier = DeviceTier.CONSTRAINED,
        ) {
            notifications++
            lastNotified = it
        }
        assertEquals(26_250, constrainedBalanced)
        assertEquals(1, notifications)
        assertEquals(26_250, lastNotified)
    }

    @Test
    fun `battery saver caps Choreographer frame pacing to 30 FPS on 60Hz 90Hz and 120Hz displays`() {
        for (refreshHz in listOf(60, 90, 120)) {
            val vsyncNs = 1_000_000_000L / refreshHz
            var lastRendered = 0L
            var renderedCount = 0
            for (tick in 1..refreshHz) {
                val t = tick * vsyncNs
                if (WorldRenderOptimization.shouldRenderFrame(t, lastRendered, batterySaverEnabled = true)) {
                    renderedCount++
                    lastRendered = t
                }
            }
            assertEquals("Expected 30 FPS cap on ${refreshHz}Hz display", 30, renderedCount)
        }

        // Disabled mode renders every frame without throttling.
        assertTrue(WorldRenderOptimization.shouldRenderFrame(16_666_666L, 1_000_000L, batterySaverEnabled = false))
        // 360° panorama cubemap capture bypasses 30 FPS cap.
        assertTrue(
            WorldRenderOptimization.shouldRenderFrame(
                frameTimeNanos = 16_666_666L,
                lastRenderedFrameNanos = 1_000_000L,
                batterySaverEnabled = true,
                capturingCubemap = true,
            ),
        )
    }

    @Test
    fun `avatarStreamingPriorityTier prioritizes own avatar then nearby avatars ahead of world prims`() {
        val selfAvatar = WorldRenderOptimization.avatarStreamingPriorityTier(
            isAvatar = true,
            isSelfAvatar = true,
            isBodyAttachment = false,
            isSelfAttachment = false,
            distSq = 25f,
        )
        val selfAttachment = WorldRenderOptimization.avatarStreamingPriorityTier(
            isAvatar = false,
            isSelfAvatar = false,
            isBodyAttachment = true,
            isSelfAttachment = true,
            distSq = 25f,
        )
        val nearbyOtherAvatar = WorldRenderOptimization.avatarStreamingPriorityTier(
            isAvatar = true,
            isSelfAvatar = false,
            isBodyAttachment = false,
            isSelfAttachment = false,
            distSq = 15f * 15f,
        )
        val nearbyOtherAttachment = WorldRenderOptimization.avatarStreamingPriorityTier(
            isAvatar = false,
            isSelfAvatar = false,
            isBodyAttachment = true,
            isSelfAttachment = false,
            distSq = 20f * 20f,
        )
        val distantOtherAvatar = WorldRenderOptimization.avatarStreamingPriorityTier(
            isAvatar = true,
            isSelfAvatar = false,
            isBodyAttachment = false,
            isSelfAttachment = false,
            distSq = 60f * 60f,
        )
        val nearbyWorldPrim = WorldRenderOptimization.avatarStreamingPriorityTier(
            isAvatar = false,
            isSelfAvatar = false,
            isBodyAttachment = false,
            isSelfAttachment = false,
            distSq = 2f * 2f,
        )

        assertEquals(0, selfAvatar)
        assertEquals(0, selfAttachment)
        assertEquals(1, nearbyOtherAvatar)
        assertEquals(1, nearbyOtherAttachment)
        assertEquals(2, distantOtherAvatar)
        assertEquals(2, nearbyWorldPrim)
    }

    @Test
    fun `syncIntervalNanos speeds up while streaming assets and slows down when idle`() {
        assertEquals(WorldRenderOptimization.STREAMING_SYNC_INTERVAL_NS, WorldRenderOptimization.syncIntervalNanos(hasPendingStreams = true))
        assertEquals(WorldRenderOptimization.IDLE_SYNC_INTERVAL_NS, WorldRenderOptimization.syncIntervalNanos(hasPendingStreams = false))
        assertTrue(WorldRenderOptimization.syncIntervalNanos(true) < WorldRenderOptimization.syncIntervalNanos(false))
    }

    @Test
    fun `GPU skinning eligibility keeps alpha, BoM, hidden, fullbright, and PBR faces on GPU when skinned shaders are ready`() {
        // Opaque non-alpha face stays on GPU skinning.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
            ),
        )
        // BoM classic alpha-wearable (all-zero alpha with RGB skin) renders opaque on GPU skinning.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = true,
                textureHasAlpha = true,
                textureFullyTransparent = true,
            ),
        )
        // Alpha-cutout hair / eyelashes / partial BoM cutout stay on GPU skinning when masked shader is ready.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = true,
                textureFullyTransparent = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = true,
                textureHasAlpha = true,
                textureFullyTransparent = false,
            ),
        )
        // Hidden (IMG_INVISIBLE), fullbright, and translucent alpha stay on GPU skinning when unlit skinned shader is ready.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = true,
                isBom = true,
                textureHasAlpha = false,
                textureFullyTransparent = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = true,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 0.5f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
            ),
        )

        // Fallback to CPU skinning only when the corresponding skinned shader variant failed to compile.
        // Partial-alpha BoM without an explicit mask mode routes to lit alpha blending (`prim_lit_skinned_blend`),
        // falling back to `prim_unlit_skinned`, and only requires CPU skinning when both are unavailable.
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = true,
                textureHasAlpha = true,
                textureFullyTransparent = false,
                hasMaskedSkinnedShader = true,
                hasUnlitSkinnedShader = false,
                hasBlendSkinnedShader = false,
            ),
        )
        // Explicit legacy PRIM_ALPHA_MODE_MASK routes to the masked skinned shader.
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 1f, isInvisible = false, isBom = true,
                textureHasAlpha = true, textureFullyTransparent = false,
                legacyAlphaMode = LegacyAlphaMode.MASK,
                legacyAlphaCutoff = 128f / 255f,
                hasMaskedSkinnedShader = false,
                hasUnlitSkinnedShader = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = true,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                hasUnlitSkinnedShader = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 0.5f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                hasUnlitSkinnedShader = false,
                hasBlendSkinnedShader = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 0.5f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                hasUnlitSkinnedShader = false,
                hasBlendSkinnedShader = false,
            ),
        )

        // Whole-mesh gate rejects partially rigged meshes or previously fallen-back entities.
        assertTrue(
            WorldRenderOptimization.canUseOpaqueGpuSkinning(
                gpuSkinningEnabled = true,
                materialReady = true,
                cpuSkinRequired = false,
                boneCount = 26,
                allFacesRigged = true,
                anyFaceRequiresCpu = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.canUseOpaqueGpuSkinning(
                gpuSkinningEnabled = true,
                materialReady = true,
                cpuSkinRequired = false,
                boneCount = 26,
                allFacesRigged = false,
                anyFaceRequiresCpu = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.canUseOpaqueGpuSkinning(
                gpuSkinningEnabled = true,
                materialReady = true,
                cpuSkinRequired = true,
                boneCount = 26,
                allFacesRigged = true,
                anyFaceRequiresCpu = false,
            ),
        )
        // Publish #648: on software OpenGL ES the Filament skinning variant
        // exceeds the 256-vector vertex uniform budget and aborts, so even a
        // fully rigged mesh with GPU skinning enabled must fall back to CPU
        // skinning there; supported renderers keep the GPU path.
        assertFalse(
            WorldRenderOptimization.canUseOpaqueGpuSkinning(
                gpuSkinningEnabled = true,
                materialReady = true,
                cpuSkinRequired = false,
                boneCount = 159,
                allFacesRigged = true,
                anyFaceRequiresCpu = false,
                gpuSkinningSupported = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.canUseOpaqueGpuSkinning(
                gpuSkinningEnabled = true,
                materialReady = true,
                cpuSkinRequired = false,
                boneCount = 159,
                allFacesRigged = true,
                anyFaceRequiresCpu = false,
                gpuSkinningSupported = true,
            ),
        )
        // Publish #649: on software OpenGL ES shadow mapping hangs the
        // process under the translator, so every picked shadow detail
        // resolves to 0 there; supported renderers keep the picked detail.
        assertEquals(
            0,
            WorldRenderOptimization.resolveEffectiveShadowDetail(
                shadowDetail = 2,
                shadowsSupported = false,
            ),
        )
        assertEquals(
            0,
            WorldRenderOptimization.resolveEffectiveShadowDetail(
                shadowDetail = 3,
                shadowsSupported = false,
            ),
        )
        assertEquals(
            2,
            WorldRenderOptimization.resolveEffectiveShadowDetail(
                shadowDetail = 2,
                shadowsSupported = true,
            ),
        )
        assertEquals(
            0,
            WorldRenderOptimization.resolveEffectiveShadowDetail(
                shadowDetail = 0,
                shadowsSupported = true,
            ),
        )
        // glTF PBR OPAQUE, MASK, and BLEND stay on GPU skinning when masked/unlit skinned shaders exist.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.OPAQUE,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.MASK,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.BLEND,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.MASK,
                hasMaskedSkinnedShader = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false,
                alpha = 1f,
                isInvisible = false,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.BLEND,
                hasUnlitSkinnedShader = false,
                hasBlendSkinnedShader = false,
            ),
        )
        // Non-PBR hidden faces (alpha <= 0.01 or fully transparent non-BoM texture with null alphaMode)
        // require the masked skinned shader, not the unlit skinned shader.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 0f, isInvisible = false, isBom = false,
                textureHasAlpha = false, textureFullyTransparent = false,
                alphaMode = null,
                hasMaskedSkinnedShader = true,
                hasUnlitSkinnedShader = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 0f, isInvisible = false, isBom = false,
                textureHasAlpha = false, textureFullyTransparent = false,
                alphaMode = null,
                hasMaskedSkinnedShader = false,
                hasUnlitSkinnedShader = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 1f, isInvisible = false, isBom = false,
                textureHasAlpha = true, textureFullyTransparent = true,
                alphaMode = null,
                hasMaskedSkinnedShader = false,
                hasUnlitSkinnedShader = true,
            ),
        )
        // Non-PBR translucent BoM face requires unlit skinned shader, while opaque/cutout BoM
        // is evaluated before fullbright so it matches WorldRenderer's BoM dispatch order.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 0.5f, isInvisible = false, isBom = true,
                textureHasAlpha = false, textureFullyTransparent = false,
                alphaMode = null,
                hasMaskedSkinnedShader = false,
                hasUnlitSkinnedShader = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 0.5f, isInvisible = false, isBom = true,
                textureHasAlpha = false, textureFullyTransparent = false,
                alphaMode = null,
                hasMaskedSkinnedShader = true,
                hasUnlitSkinnedShader = false,
                hasBlendSkinnedShader = false,
            ),
        )
        // Fullbright BoM face routes to the unlit skinned shader under the unified alpha policy.
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = true, alpha = 1f, isInvisible = false, isBom = true,
                textureHasAlpha = true, textureFullyTransparent = false,
                alphaMode = null,
                hasMaskedSkinnedShader = false,
                hasUnlitSkinnedShader = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = true, alpha = 1f, isInvisible = false, isBom = true,
                textureHasAlpha = true, textureFullyTransparent = false,
                alphaMode = null,
                hasMaskedSkinnedShader = true,
                hasUnlitSkinnedShader = false,
            ),
        )
        // PBR AlphaMode.MASK with glow > 0 stays on MASKED_LIT (matching LitMaterial.litVariant + prim_lit_mask uGlow).
        assertTrue(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 1f, isInvisible = false, isBom = false,
                textureHasAlpha = false, textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.MASK,
                glow = 0.25f,
                hasMaskedSkinnedShader = false,
                hasUnlitSkinnedShader = true,
            ),
        )
        assertFalse(
            WorldRenderOptimization.faceRequiresCpuSkinning(
                fullbright = false, alpha = 1f, isInvisible = false, isBom = false,
                textureHasAlpha = false, textureFullyTransparent = false,
                alphaMode = app.linkpoint.core.scene.AlphaMode.MASK,
                glow = 0.25f,
                hasMaskedSkinnedShader = true,
                hasUnlitSkinnedShader = false,
            ),
        )
    }

    @Test
    fun `shouldHideTransparentFace hides invisible and zero-alpha faces while preserving BoM and PBR opaque rules`() {
        // Built-in invisible textures (IMG_INVISIBLE / TEXTURE_TRANSPARENT) hide non-opaque faces in world view,
        // while explicit glTF PBR AlphaMode.OPAQUE takes precedence and never hides.
        assertTrue(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = true,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = null,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = true,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = app.linkpoint.core.scene.AlphaMode.BLEND,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = true,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = app.linkpoint.core.scene.AlphaMode.MASK,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = true,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = app.linkpoint.core.scene.AlphaMode.OPAQUE,
            ),
        )
        // Zero-alpha world prims (e.g. invisible collision spheres / poseballs / shields) hide cleanly.
        assertTrue(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 0f,
                isBom = false,
                pbrAlphaMode = null,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 0.005f,
                isBom = true,
                pbrAlphaMode = null,
            ),
        )
        // Semi-transparent glass / water stays visible (rendered via premultiplied prim_blend).
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 0.35f,
                isBom = false,
                pbrAlphaMode = null,
            ),
        )
        // Decoded all-zero-alpha texture hides non-BoM prims, but stays visible on BoM meshes
        // (classic alpha wearables clear alpha while keeping baked skin in RGB).
        assertTrue(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = null,
                textureFullyTransparent = true,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 1f,
                isBom = true,
                pbrAlphaMode = null,
                textureFullyTransparent = true,
            ),
        )
        // Explicit glTF PBR AlphaMode.OPAQUE ignores alpha channels.
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 0f,
                isBom = false,
                pbrAlphaMode = app.linkpoint.core.scene.AlphaMode.OPAQUE,
                textureFullyTransparent = true,
            ),
        )
        // HUDs are handled by the HUD blend path instead of world-space masked discard.
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = true,
                isInvisibleTexture = true,
                alpha = 0f,
                isBom = false,
                pbrAlphaMode = null,
                textureFullyTransparent = true,
            ),
        )
        // Legacy PRIM_ALPHA_MODE_NONE and EMISSIVE ignore texture alpha so fully transparent textures do not hide.
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = null,
                textureFullyTransparent = true,
                legacyAlphaMode = LegacyAlphaMode.NONE,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = false,
                alpha = 1f,
                isBom = false,
                pbrAlphaMode = null,
                textureFullyTransparent = true,
                legacyAlphaMode = LegacyAlphaMode.EMISSIVE,
            ),
        )
    }

    @Test
    fun `faceRequiresCpuSkinning agrees with Filament shader selection and GLES alpha policy across all mode combinations`() {
        val pbrModes: List<AlphaMode?> = listOf(null, AlphaMode.OPAQUE, AlphaMode.BLEND, AlphaMode.MASK)
        val legacyModes: List<LegacyAlphaMode?> = listOf(
            null,
            LegacyAlphaMode.NONE,
            LegacyAlphaMode.BLEND,
            LegacyAlphaMode.MASK,
            LegacyAlphaMode.EMISSIVE,
        )
        for (isBom in listOf(false, true)) {
            for (pbrMode in pbrModes) {
                for (legacyMode in legacyModes) {
                    for (texHasAlpha in listOf(false, true)) {
                        for (texFullyTransparent in listOf(false, true)) {
                            if (!texHasAlpha && texFullyTransparent) continue
                            for (fullbright in listOf(false, true)) {
                                for (glow in listOf(0f, 0.3f)) {
                                    val resolved = AlphaResolver.resolve(
                                        hud = false,
                                        isInvisibleTexture = false,
                                        faceAlpha = 1f,
                                        isBom = isBom,
                                        textureHasAlpha = texHasAlpha,
                                        textureFullyTransparent = texFullyTransparent,
                                        pbrAlphaMode = pbrMode,
                                        pbrAlphaCutoff = 0.42f,
                                        legacyAlphaMode = legacyMode,
                                        legacyAlphaCutoff = 100f / 255f,
                                    )
                                    val filamentShader = WorldRenderOptimization.selectFilamentFaceShader(
                                        resolvedAlpha = resolved,
                                        fullbright = fullbright,
                                        glow = glow,
                                        hud = false,
                                    )
                                    val expectedNeedsMask = filamentShader == WorldRenderOptimization.FilamentFaceShader.HIDDEN ||
                                        filamentShader == WorldRenderOptimization.FilamentFaceShader.MASKED_LIT
                                    val expectedNeedsUnlit = filamentShader == WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE ||
                                        filamentShader == WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK ||
                                        filamentShader == WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND
                                    val expectedNeedsBlendOrUnlit = filamentShader == WorldRenderOptimization.FilamentFaceShader.BLEND_LIT

                                    val reqWhenNoMask = WorldRenderOptimization.faceRequiresCpuSkinning(
                                        fullbright = fullbright,
                                        alpha = 1f,
                                        isInvisible = false,
                                        isBom = isBom,
                                        textureHasAlpha = texHasAlpha,
                                        textureFullyTransparent = texFullyTransparent,
                                        alphaMode = pbrMode,
                                        glow = glow,
                                        hasMaskedSkinnedShader = false,
                                        hasUnlitSkinnedShader = true,
                                        legacyAlphaMode = legacyMode,
                                        legacyAlphaCutoff = 100f / 255f,
                                        pbrAlphaCutoff = 0.42f,
                                    )
                                    val reqWhenNoUnlit = WorldRenderOptimization.faceRequiresCpuSkinning(
                                        fullbright = fullbright,
                                        alpha = 1f,
                                        isInvisible = false,
                                        isBom = isBom,
                                        textureHasAlpha = texHasAlpha,
                                        textureFullyTransparent = texFullyTransparent,
                                        alphaMode = pbrMode,
                                        glow = glow,
                                        hasMaskedSkinnedShader = true,
                                        hasUnlitSkinnedShader = false,
                                        legacyAlphaMode = legacyMode,
                                        legacyAlphaCutoff = 100f / 255f,
                                        pbrAlphaCutoff = 0.42f,
                                    )
                                    val reqWhenNoBlendOrUnlit = WorldRenderOptimization.faceRequiresCpuSkinning(
                                        fullbright = fullbright,
                                        alpha = 1f,
                                        isInvisible = false,
                                        isBom = isBom,
                                        textureHasAlpha = texHasAlpha,
                                        textureFullyTransparent = texFullyTransparent,
                                        alphaMode = pbrMode,
                                        glow = glow,
                                        hasMaskedSkinnedShader = true,
                                        hasUnlitSkinnedShader = false,
                                        legacyAlphaMode = legacyMode,
                                        legacyAlphaCutoff = 100f / 255f,
                                        pbrAlphaCutoff = 0.42f,
                                        hasBlendSkinnedShader = false,
                                    )
                                    val ctx = "isBom=$isBom pbr=$pbrMode legacy=$legacyMode hasAlpha=$texHasAlpha fullTrans=$texFullyTransparent fb=$fullbright glow=$glow"
                                    assertEquals("Mask shader agreement failed for $ctx", expectedNeedsMask, reqWhenNoMask)
                                    assertEquals("Unlit shader agreement failed for $ctx", expectedNeedsUnlit, reqWhenNoUnlit)
                                    assertEquals(
                                        "Lit-blend fallback agreement failed for $ctx",
                                        expectedNeedsUnlit || expectedNeedsBlendOrUnlit,
                                        reqWhenNoBlendOrUnlit,
                                    )
                                    if (resolved.kind == app.linkpoint.core.scene.ResolvedAlphaKind.MASK) {
                                        val expectedMaskShader = if (fullbright) {
                                            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK
                                        } else {
                                            WorldRenderOptimization.FilamentFaceShader.MASKED_LIT
                                        }
                                        assertEquals(
                                            "MASK shader routing mismatch for $ctx",
                                            expectedMaskShader,
                                            filamentShader,
                                        )
                                    }
                                    if (resolved.kind == app.linkpoint.core.scene.ResolvedAlphaKind.BLEND && !fullbright) {
                                        assertEquals(
                                            "Non-fullbright BLEND should route to BLEND_LIT when allowed for $ctx",
                                            WorldRenderOptimization.FilamentFaceShader.BLEND_LIT,
                                            filamentShader,
                                        )
                                        assertEquals(
                                            "Battery Saver / Low-tier override must fall back to UNLIT_BLEND for $ctx",
                                            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
                                            WorldRenderOptimization.selectFilamentFaceShader(
                                                resolvedAlpha = resolved,
                                                fullbright = fullbright,
                                                glow = glow,
                                                hud = false,
                                                allowLitBlend = false,
                                            ),
                                        )
                                    }

                                    // Verify GLES draw-item alpha flags match the exact same ResolvedFaceAlpha decision.
                                    val glesHidden = WorldRenderOptimization.shouldHideTransparentFace(
                                        hud = false,
                                        isInvisibleTexture = false,
                                        alpha = 1f,
                                        isBom = isBom,
                                        pbrAlphaMode = pbrMode,
                                        textureFullyTransparent = texFullyTransparent,
                                        legacyAlphaMode = legacyMode,
                                    )
                                    assertEquals("Hidden parity failed for $ctx", resolved.kind == ResolvedAlphaKind.HIDDEN, glesHidden)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `shouldEmitParticles enforces mouselook self-hide, JellyDoll, layer toggles, 3D distance, and isolation`() {
        val defaultFilter = RenderDebugFilter()
        // Self attachment in mouselook is hidden by default hideSelfInMouselook = true.
        assertFalse(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 10L,
                filter = defaultFilter,
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
                ownerJellyDolled = false,
                distSq = 4f,
                maxDistanceMeters = 96f,
            ),
        )
        // Other avatar's JellyDolled attachment suppresses particles.
        assertFalse(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 11L,
                filter = defaultFilter,
                isAttachment = true,
                isSelfAttachment = false,
                isMesh = false,
                isSculpt = false,
                isPrim = true,
                isMouselook = false,
                ownerJellyDolled = true,
                distSq = 16f,
                maxDistanceMeters = 96f,
            ),
        )
        // Z-distance exceeding maxDistanceMeters (even when XY=0) is rejected.
        assertFalse(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 12L,
                filter = defaultFilter,
                isAttachment = false,
                isSelfAttachment = false,
                isMesh = false,
                isSculpt = false,
                isPrim = true,
                isMouselook = false,
                ownerJellyDolled = false,
                distSq = 120f * 120f,
                maxDistanceMeters = 96f,
            ),
        )
        // Layer toggle (showPrims = false) hides prim particle emitters.
        assertFalse(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 12L,
                filter = defaultFilter.copy(showPrims = false),
                isAttachment = false,
                isSelfAttachment = false,
                isMesh = false,
                isSculpt = false,
                isPrim = true,
                isMouselook = false,
                ownerJellyDolled = false,
                distSq = 16f,
                maxDistanceMeters = 96f,
            ),
        )
        // Isolated emitter renders even if mouselook self-hide and showParticles=false are set.
        assertTrue(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 10L,
                filter = defaultFilter.copy(showParticles = false, isolatedLocalId = 10L),
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
                ownerJellyDolled = true,
                distSq = 10_000f,
                maxDistanceMeters = 32f,
            ),
        )
    }

    @Test
    fun `shouldEmitParticles allows held body attachments and blocks head-region attachments in HIDE_HEAD_ONLY mouselook`() {
        val hideHeadFilter = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY)

        // Held Right Hand (6) weapon/tool attachment continues emitting particles in Mouselook.
        assertTrue(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 100L,
                filter = hideHeadFilter,
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
                ownerJellyDolled = false,
                distSq = 1f,
                maxDistanceMeters = 64f,
                attachmentPoint = 6,
            ),
        )
        // Torso Chest (1) attachment continues emitting particles in Mouselook.
        assertTrue(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 101L,
                filter = hideHeadFilter,
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = false,
                isSculpt = false,
                isPrim = true,
                isMouselook = true,
                ownerJellyDolled = false,
                distSq = 1f,
                maxDistanceMeters = 64f,
                attachmentPoint = 1,
            ),
        )
        // Head-region Skull (2) and Mouth (11) attachments are suppressed in HIDE_HEAD_ONLY Mouselook.
        for (headSlot in listOf(2, 11, 17, 47, 52)) {
            assertFalse(
                "Expected head-region slot $headSlot particles to be suppressed in HIDE_HEAD_ONLY Mouselook",
                WorldRenderOptimization.shouldEmitParticles(
                    localId = 102L,
                    filter = hideHeadFilter,
                    isAttachment = true,
                    isSelfAttachment = true,
                    isMesh = true,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = true,
                    ownerJellyDolled = false,
                    distSq = 1f,
                    maxDistanceMeters = 64f,
                    attachmentPoint = headSlot,
                ),
            )
        }
        // isolatedLocalId still overrides HIDE_HEAD_ONLY for a head-region emitter.
        assertTrue(
            WorldRenderOptimization.shouldEmitParticles(
                localId = 102L,
                filter = hideHeadFilter.copy(isolatedLocalId = 102L),
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
                ownerJellyDolled = false,
                distSq = 1f,
                maxDistanceMeters = 64f,
                attachmentPoint = 2,
            ),
        )
    }

    @Test
    fun `unified core Filament materials parse cleanly without skinning variantFilter and pack tangents`() {
        val materialsDir = listOfNotNull(
            System.getProperty("linkpoint.materials.dir")?.let { java.io.File(it) },
            java.io.File("materials"),
            java.io.File("../materials"),
        ).firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found")
        fun readExpanded(name: String): String {
            val raw = java.io.File(materialsDir, name).readText()
            return app.linkpoint.core.scene.MatFileParser.expandIncludes(raw) { includePath ->
                java.io.File(java.io.File(materialsDir, "include"), includePath).takeIf { it.isFile }?.readText()
                    ?: java.io.File(materialsDir, includePath).takeIf { it.isFile }?.readText()
            }
        }

        val expectedKhrParams = listOf(
            "uKhrXform",
            "uKhrRotation",
            "uKhrNormalXform",
            "uKhrNormalRotation",
            "uKhrMrXform",
            "uKhrMrRotation",
            "uKhrEmissiveXform",
            "uKhrEmissiveRotation",
        )
        val litCorePrimNames = setOf(
            "prim_lit.mat",
            "prim_lit_mask.mat",
            "prim_lit_blend.mat",
            "prim_lit_blend_2pass.mat",
        )
        val corePrimNames = listOf(
            "prim_lit.mat",
            "prim_lit_mask.mat",
            "prim_lit_blend.mat",
            "prim_lit_blend_2pass.mat",
            "prim.mat",
            "prim_mask.mat",
            "prim_blend.mat",
        )
        for (name in corePrimNames) {
            val expanded = readExpanded(name)
            val parsed = app.linkpoint.core.scene.MatFileParser.parse(expanded)
            assertFalse(
                "$name must not strip Filament skinning variants via variantFilter",
                parsed.variantFilter.any { it.equals("skinning", ignoreCase = true) },
            )
            assertTrue(
                "$name must strip unused stereo variants via variantFilter",
                parsed.variantFilter.any { it.equals("stereo", ignoreCase = true) },
            )
            if (name in litCorePrimNames) {
                assertFalse(
                    "$name must retain vsm variants so PCSS soft shadows do not fail with missing variants",
                    parsed.variantFilter.any { it.equals("vsm", ignoreCase = true) },
                )
            } else {
                assertTrue(
                    "$name must strip unused vsm variants via variantFilter",
                    parsed.variantFilter.any { it.equals("vsm", ignoreCase = true) },
                )
            }
            assertEquals(name.removeSuffix(".mat"), parsed.name)
            assertTrue("$name requires uv0 & tangents", "uv0" in parsed.requires && "tangents" in parsed.requires)
            assertTrue("$name declares uGlow", parsed.parameters.any { it.name == "uGlow" })
            if (name in litCorePrimNames) {
                for (param in expectedKhrParams) {
                    assertTrue("$name missing $param", parsed.parameters.any { it.name == param })
                }
            }
        }
        for (litWorldMat in listOf("terrain.mat", "prim_mirror.mat")) {
            val parsed = app.linkpoint.core.scene.MatFileParser.parse(readExpanded(litWorldMat))
            assertFalse(
                "$litWorldMat must retain vsm variants for PCSS soft shadows",
                parsed.variantFilter.any { it.equals("vsm", ignoreCase = true) },
            )
            assertTrue(
                "$litWorldMat must keep skinning and stereo in variantFilter",
                parsed.variantFilter.any { it.equals("skinning", ignoreCase = true) } &&
                    parsed.variantFilter.any { it.equals("stereo", ignoreCase = true) },
            )
        }

        val maskMat = app.linkpoint.core.scene.MatFileParser.parse(readExpanded("prim_lit_mask.mat"))
        assertEquals("lit", maskMat.shadingModel)
        assertEquals("masked", maskMat.blending)

        val blendLitMat = app.linkpoint.core.scene.MatFileParser.parse(readExpanded("prim_lit_blend.mat"))
        assertEquals("lit", blendLitMat.shadingModel)
        assertEquals("transparent", blendLitMat.blending)
        assertEquals(false, blendLitMat.depthWrite)

        val unlitMaskMat = app.linkpoint.core.scene.MatFileParser.parse(readExpanded("prim_mask.mat"))
        assertEquals("unlit", unlitMaskMat.shadingModel)
        assertEquals("masked", unlitMaskMat.blending)
        assertTrue(unlitMaskMat.parameters.any { it.name == "uFullbright" })

        val unlitBlendMat = app.linkpoint.core.scene.MatFileParser.parse(readExpanded("prim_blend.mat"))
        assertEquals("unlit", unlitBlendMat.shadingModel)
        assertEquals("transparent", unlitBlendMat.blending)
        assertTrue(unlitBlendMat.parameters.any { it.name == "uFullbright" })

        // Verify pure-Kotlin tangent-frame quaternion packing produces unit-length SNORM16 quaternions.
        val normals = listOf(
            Triple(0f, 0f, 1f),
            Triple(0f, 0f, -1f),
            Triple(1f, 0f, 0f),
            Triple(0f, 1f, 0f),
            Triple(0.57735f, 0.57735f, 0.57735f),
            Triple(0f, 0f, 0f),
        )
        val qBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        for ((nx, ny, nz) in normals) {
            qBuf.clear()
            Geometry.packNormalToTangentQuatShort4(nx, ny, nz, qBuf)
            qBuf.flip()
            val qx = qBuf.short / 32767f
            val qy = qBuf.short / 32767f
            val qz = qBuf.short / 32767f
            val qw = qBuf.short / 32767f
            val norm = kotlin.math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
            assertEquals("Quaternion norm for ($nx,$ny,$nz)", 1f, norm, 0.01f)
        }

        // Verify persistent direct buffer packing for Filament and pooled staging buffer packing for GLES.
        val face = app.linkpoint.core.scene.MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
            normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            indices = intArrayOf(0, 1, 2),
        )
        val filamentBuf = java.nio.ByteBuffer.allocateDirect(face.vertexCount * Geometry.STRIDE).order(java.nio.ByteOrder.nativeOrder())
        val (center, half) = Geometry.packDynamicVerticesInto(face, filamentBuf)
        assertEquals(face.vertexCount * Geometry.STRIDE, filamentBuf.remaining())
        assertEquals(0.5f, center[0], 1e-5f)
        assertEquals(0.5f, half[0], 1e-5f)

        val pool = NativeBufferPool()
        val firstSlab = pool.acquire(face.vertexCount * 32)
        app.linkpoint.viewer.world.gles.GlesGeometryBuilder.packStaticVerticesInto(face, firstSlab)
        assertEquals(face.vertexCount * 32, firstSlab.remaining())
        pool.release(firstSlab)

        val secondSlab = pool.acquire(face.vertexCount * 32)
        assertTrue("NativeBufferPool must reuse released direct staging slab", firstSlab === secondSlab)
        pool.release(secondSlab)
    }

    @Test
    fun `GLES packRigged matches fillRiggedVertices on pooled slabs with joint clamping, weight fallback, and empty faces`() {
        val face = app.linkpoint.core.scene.MeshFace(
            faceIndex = 2,
            positions = floatArrayOf(
                -1f, 0f, 0.5f,
                3f, 2f, -0.5f,
                1f, -2f, 1.5f,
            ),
            normals = floatArrayOf(
                0f, 0f, 1f,
                1f, 0f, 0f,
                0f, 1f, 0f,
            ),
            uvs = floatArrayOf(
                0f,
                0f,
                1f,
                0.5f,
                0.5f,
                1f,
            ),
            indices = intArrayOf(0, 1, 2),
            skinJoints = intArrayOf(
                -4, 2, 99, 5, // negative and oversized joints clamped to 0..5
                0, 1, 2, 3,
                4, 5, 6, -1,
            ),
            skinWeights = floatArrayOf(
                -0.5f, 1.5f, 0.5f, 0f, // negative clamped to 0, remaining (1.5, 0.5) normalized to (0.75, 0.25)
                0f, 0f, 0f, 0f, // sum <= 1e-5f falls back to (1, 0, 0, 0)
                1e-6f, -2f, 0f, 0f, // sum <= 1e-5f falls back to (1, 0, 0, 0)
            ),
        )
        val maxBoneIndex = 5
        val expectedBytes = face.vertexCount * app.linkpoint.viewer.world.gles.GlesGeometryBuilder.RIGGED_STRIDE

        val packed = app.linkpoint.viewer.world.gles.GlesGeometryBuilder.packRigged(face, maxBoneIndex)
        assertTrue("packRigged should pack valid rigged face", packed != null)
        packed!!
        assertEquals(expectedBytes, packed.vertexBuffer.remaining())
        assertTrue(packed.isRigged)

        val pool = NativeBufferPool()
        val slab = pool.acquire(expectedBytes)
        // Advance position/limit before calling fillRiggedVertices to verify data.clear() + data.flip().
        slab.position(16)
        slab.limit(32)
        val (slabCenter, slabHalf) = app.linkpoint.viewer.world.gles.GlesGeometryBuilder.fillRiggedVertices(
            face,
            maxBoneIndex,
            slab,
        )
        assertEquals(0, slab.position())
        assertEquals(expectedBytes, slab.remaining())
        assertEquals(packed.boundsCenter, slabCenter)
        assertEquals(packed.boundsHalfExtents, slabHalf)

        // Verify byte-for-byte parity between packRigged and fillRiggedVertices.
        val packedBytes = ByteArray(expectedBytes)
        packed.vertexBuffer.duplicate().get(packedBytes)
        val slabBytes = ByteArray(expectedBytes)
        slab.duplicate().get(slabBytes)
        assertTrue("packRigged and fillRiggedVertices must emit identical bytes", packedBytes.contentEquals(slabBytes))

        // Verify joint clamping and weight normalization/fallback in packed floats.
        val floats = slab.duplicate().order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        // Vertex 0: joints at floats [8..11], weights at floats [12..15]
        assertEquals(0f, floats.get(8), 1e-6f)
        assertEquals(2f, floats.get(9), 1e-6f)
        assertEquals(5f, floats.get(10), 1e-6f)
        assertEquals(5f, floats.get(11), 1e-6f)
        assertEquals(0f, floats.get(12), 1e-6f)
        assertEquals(0.75f, floats.get(13), 1e-6f)
        assertEquals(0.25f, floats.get(14), 1e-6f)
        assertEquals(0f, floats.get(15), 1e-6f)

        // Vertex 1 (offset 16 floats): zero weights fall back to (1, 0, 0, 0)
        assertEquals(1f, floats.get(16 + 12), 1e-6f)
        assertEquals(0f, floats.get(16 + 13), 1e-6f)
        assertEquals(0f, floats.get(16 + 14), 1e-6f)
        assertEquals(0f, floats.get(16 + 15), 1e-6f)

        // Vertex 2 (offset 32 floats): sub-threshold weights fall back to (1, 0, 0, 0) and joints clamped
        assertEquals(4f, floats.get(32 + 8), 1e-6f)
        assertEquals(5f, floats.get(32 + 9), 1e-6f)
        assertEquals(5f, floats.get(32 + 10), 1e-6f)
        assertEquals(0f, floats.get(32 + 11), 1e-6f)
        assertEquals(1f, floats.get(32 + 12), 1e-6f)
        assertEquals(0f, floats.get(32 + 13), 1e-6f)
        assertEquals(0f, floats.get(32 + 14), 1e-6f)
        assertEquals(0f, floats.get(32 + 15), 1e-6f)

        // Verify negative maxBoneIndex clamps all joints to 0 and slab reuse works cleanly.
        pool.release(slab)
        val reusedSlab = pool.acquire(expectedBytes)
        assertTrue("NativeBufferPool must reuse released rigged staging slab", slab === reusedSlab)
        app.linkpoint.viewer.world.gles.GlesGeometryBuilder.fillRiggedVertices(face, maxBoneIndex = -3, data = reusedSlab)
        assertEquals(expectedBytes, reusedSlab.remaining())
        val negMaxFloats = reusedSlab.duplicate().order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        for (v in 0 until face.vertexCount) {
            for (j in 0 until 4) {
                assertEquals(0f, negMaxFloats.get(v * 16 + 8 + j), 1e-6f)
            }
        }
        pool.release(reusedSlab)

        // Verify empty faces return null from packRigged.
        val emptyVerticesFace = app.linkpoint.core.scene.MeshFace(
            faceIndex = 0,
            positions = FloatArray(0),
            normals = FloatArray(0),
            uvs = FloatArray(0),
            indices = intArrayOf(0, 1, 2),
        )
        assertNull(app.linkpoint.viewer.world.gles.GlesGeometryBuilder.packRigged(emptyVerticesFace, maxBoneIndex))

        val emptyIndicesFace = app.linkpoint.core.scene.MeshFace(
            faceIndex = face.faceIndex,
            positions = face.positions,
            normals = face.normals,
            uvs = face.uvs,
            indices = IntArray(0),
            skinJoints = face.skinJoints,
            skinWeights = face.skinWeights,
        )
        assertNull(app.linkpoint.viewer.world.gles.GlesGeometryBuilder.packRigged(emptyIndicesFace, maxBoneIndex))
    }

    @Test
    fun `graphics presets and codec preserve anti-aliasing, SSAO, and SSR fields`() {
        assertEquals(AntiAliasingMode.NONE, GraphicsPreset.LOW.antiAliasingMode)
        assertEquals(SsaoQuality.OFF, GraphicsPreset.LOW.ssaoQuality)
        assertFalse(GraphicsPreset.LOW.ssrEnabled)

        assertEquals(AntiAliasingMode.FXAA, GraphicsPreset.MID.antiAliasingMode)
        assertEquals(SsaoQuality.MEDIUM, GraphicsPreset.MID.ssaoQuality)
        assertFalse(GraphicsPreset.MID.ssrEnabled)

        assertEquals(AntiAliasingMode.TAA, GraphicsPreset.HIGH.antiAliasingMode)
        assertEquals(SsaoQuality.HIGH, GraphicsPreset.HIGH.ssaoQuality)
        assertTrue(GraphicsPreset.HIGH.ssrEnabled)

        assertEquals(AntiAliasingMode.TAA, GraphicsPreset.ULTRA.antiAliasingMode)
        assertEquals(SsaoQuality.HIGH, GraphicsPreset.ULTRA.ssaoQuality)
        assertTrue(GraphicsPreset.ULTRA.ssrEnabled)

        // Customizing any of AA, SSAO, or SSR breaks exact preset matching.
        assertNull(WorldRenderOptimization.matchingPreset(GraphicsPreset.MID.toSnapshot().copy(antiAliasingMode = AntiAliasingMode.MSAA_4X)))
        assertNull(WorldRenderOptimization.matchingPreset(GraphicsPreset.MID.toSnapshot().copy(ssaoQuality = SsaoQuality.HIGH)))
        assertNull(WorldRenderOptimization.matchingPreset(GraphicsPreset.MID.toSnapshot().copy(ssrEnabled = true)))

        // Codec round-trips explicit AA, SSAO, and SSR fields.
        val photoPreset = SavedGraphicsPreset(
            name = "Photo Ultra",
            snapshot = GraphicsPreset.MID.toSnapshot().copy(
                antiAliasingMode = AntiAliasingMode.MSAA_4X,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
            ),
        )
        val decoded = SavedGraphicsPresetCodec.decode(SavedGraphicsPresetCodec.encode(listOf(photoPreset)))
        assertEquals(1, decoded.size)
        assertEquals(AntiAliasingMode.MSAA_4X, decoded[0].snapshot.antiAliasingMode)
        assertEquals(SsaoQuality.HIGH, decoded[0].snapshot.ssaoQuality)
        assertTrue(decoded[0].snapshot.ssrEnabled)

        // Legacy JSON without aa/ssao/ssr keys falls back to safe RECOMMENDED defaults.
        val legacyJson = """[{"name":"Legacy","draw":128,"objs":1000,"lod":1.25,"dynRes":true,"shadows":1,"shadowScale":1.0,"glow":true,"skyIbl":true,"gpuSkin":true,"vram":256,"arc":120000}]"""
        val legacyDecoded = SavedGraphicsPresetCodec.decode(legacyJson)
        assertEquals(1, legacyDecoded.size)
        assertEquals(AntiAliasingMode.DEFAULT, legacyDecoded[0].snapshot.antiAliasingMode)
        assertEquals(SsaoQuality.DEFAULT, legacyDecoded[0].snapshot.ssaoQuality)
        assertFalse(legacyDecoded[0].snapshot.ssrEnabled)
    }

    @Test
    fun `resolveQualityPostOptions maps quality tiers and disables SSAO, TAA, MSAA, and SSR under Battery Saver or thermal throttling`() {
        // Low: AA off, SSAO off, SSR off, does not force post-processing.
        val low = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.LOW.antiAliasingMode,
            ssaoQuality = GraphicsPreset.LOW.ssaoQuality,
            ssrEnabled = GraphicsPreset.LOW.ssrEnabled,
            dynamicSkyIbl = GraphicsPreset.LOW.dynamicSkyIbl,
        )
        assertFalse(low.fxaaEnabled)
        assertFalse(low.taaEnabled)
        assertEquals(1, low.msaaSampleCount)
        assertFalse(low.ssaoEnabled)
        assertFalse(low.ssrEnabled)
        assertFalse(low.requiresPostProcessing)

        // Medium: FXAA, SSAO half-res (0.5f), SSR off.
        val mid = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.MID.antiAliasingMode,
            ssaoQuality = GraphicsPreset.MID.ssaoQuality,
            ssrEnabled = GraphicsPreset.MID.ssrEnabled,
            dynamicSkyIbl = GraphicsPreset.MID.dynamicSkyIbl,
        )
        assertTrue(mid.fxaaEnabled)
        assertTrue(mid.ssaoEnabled)
        assertEquals(0.5f, mid.ssaoResolution, 0.001f)
        assertFalse(mid.ssrEnabled)

        // High/Ultra: TAA + full-res SSAO (1.0f) + SSR when Dynamic Sky IBL is active.
        val high = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH.ssaoQuality,
            ssrEnabled = GraphicsPreset.HIGH.ssrEnabled,
            dynamicSkyIbl = true,
            postProcessingActive = true,
        )
        assertFalse(high.fxaaEnabled)
        assertTrue(high.taaEnabled)
        assertEquals(1, high.msaaSampleCount)
        assertTrue(high.ssaoEnabled)
        assertEquals(1.0f, high.ssaoResolution, 0.001f)
        assertTrue(high.ssrEnabled)
        assertTrue(high.requiresPostProcessing)
        assertTrue(high.ssrThickness > 0f && high.ssrMaxDistance > 0f && high.ssrStride >= 1f)

        // SSR stays off when Dynamic Sky IBL is disabled.
        val noIbl = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = false,
        )
        assertFalse(noIbl.ssrEnabled)
        assertFalse(noIbl.requiresPostProcessing)

        // Explicit MSAA 4x and TAA fallback when post-processing is off.
        val msaa = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.MSAA_4X,
            ssaoQuality = SsaoQuality.OFF,
            ssrEnabled = false,
            dynamicSkyIbl = true,
            postProcessingActive = false,
        )
        assertEquals(4, msaa.msaaSampleCount)
        assertFalse(msaa.taaEnabled)
        assertFalse(msaa.fxaaEnabled)

        val taaWithoutPost = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.MEDIUM,
            ssrEnabled = false,
            dynamicSkyIbl = true,
            postProcessingActive = false,
        )
        assertFalse(taaWithoutPost.taaEnabled)
        assertEquals(4, taaWithoutPost.msaaSampleCount)
        assertTrue(taaWithoutPost.requiresPostProcessing)

        // Battery Saver forces SSAO, TAA, MSAA, and SSR off.
        val batterySaver = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            batterySaverEnabled = true,
        )
        assertFalse(batterySaver.taaEnabled)
        assertEquals(1, batterySaver.msaaSampleCount)
        assertFalse(batterySaver.ssaoEnabled)
        assertEquals(SsaoQuality.OFF, batterySaver.ssaoQuality)
        assertFalse(batterySaver.ssrEnabled)
        assertFalse(batterySaver.requiresPostProcessing)

        // Thermal throttling also forces SSAO, TAA, MSAA, and SSR off.
        val thermal = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.MSAA_4X,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            thermalThrottling = true,
        )
        assertFalse(thermal.taaEnabled)
        assertEquals(1, thermal.msaaSampleCount)
        assertFalse(thermal.ssaoEnabled)
        assertFalse(thermal.ssrEnabled)
        assertFalse(thermal.requiresPostProcessing)
    }

    @Test
    fun `resolveRenderResolutionProfile enables FSR 1_0 ULTRA with sharpness on high-quality profiles and falls back to LOW linear when throttled`() {
        val highUltra = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            maxDrawnObjects = GraphicsPreset.ULTRA.maxDrawnObjects,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.NORMAL,
        )
        assertTrue(highUltra.enabled)
        assertTrue(highUltra.highQualityUpscaling)
        assertEquals(app.linkpoint.core.scene.FilamentQualityLevel.ULTRA, highUltra.upscalingQuality)
        assertEquals(WorldRenderOptimization.DEFAULT_FSR_SHARPNESS, highUltra.upscalingSharpness, 0.001f)

        val preThrottle = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = GraphicsPreset.HIGH.drawDistanceMeters,
            maxDrawnObjects = GraphicsPreset.HIGH.maxDrawnObjects,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
        )
        assertTrue(preThrottle.enabled)
        assertTrue(preThrottle.highQualityUpscaling)
        assertEquals(app.linkpoint.core.scene.FilamentQualityLevel.ULTRA, preThrottle.upscalingQuality)
        assertEquals(WorldRenderOptimization.DEFAULT_FSR_SHARPNESS, preThrottle.upscalingSharpness, 0.001f)

        val batterySaver = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            maxDrawnObjects = GraphicsPreset.ULTRA.maxDrawnObjects,
            batterySaverEnabled = true,
        )
        assertFalse(batterySaver.highQualityUpscaling)
        assertEquals(app.linkpoint.core.scene.FilamentQualityLevel.LOW, batterySaver.upscalingQuality)
        assertEquals(0f, batterySaver.upscalingSharpness, 0.001f)

        val severeThermal = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            maxDrawnObjects = GraphicsPreset.ULTRA.maxDrawnObjects,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.THROTTLED,
        )
        assertFalse(severeThermal.highQualityUpscaling)
        assertEquals(app.linkpoint.core.scene.FilamentQualityLevel.LOW, severeThermal.upscalingQuality)
        assertEquals(0f, severeThermal.upscalingSharpness, 0.001f)
    }

    @Test
    fun `resolveQualityPostOptions enables TAA upscaling only when TAA and dynamic resolution run together without FSR 1_0`() {
        val taaWithDynRes = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.MEDIUM,
            ssrEnabled = false,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            dynamicResolutionActive = true,
            fsrUpscalingActive = false,
        )
        assertTrue(taaWithDynRes.taaEnabled)
        assertTrue(taaWithDynRes.taaUpscalingEnabled)
        assertEquals(WorldRenderOptimization.DEFAULT_TAA_UPSCALING_FACTOR, taaWithDynRes.taaUpscalingFactor, 0.001f)

        val taaWithDynResAndFsr = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.MEDIUM,
            ssrEnabled = false,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            dynamicResolutionActive = true,
            fsrUpscalingActive = true,
        )
        assertTrue(taaWithDynResAndFsr.taaEnabled)
        assertFalse(taaWithDynResAndFsr.taaUpscalingEnabled)
        assertEquals(WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR, taaWithDynResAndFsr.taaUpscalingFactor, 0.001f)

        val taaWithoutDynRes = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.MEDIUM,
            ssrEnabled = false,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            dynamicResolutionActive = false,
        )
        assertTrue(taaWithoutDynRes.taaEnabled)
        assertFalse(taaWithoutDynRes.taaUpscalingEnabled)
        assertEquals(WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR, taaWithoutDynRes.taaUpscalingFactor, 0.001f)

        val fxaaWithDynRes = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.LOW,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            postProcessingActive = true,
            dynamicResolutionActive = true,
        )
        assertFalse(fxaaWithDynRes.taaEnabled)
        assertFalse(fxaaWithDynRes.taaUpscalingEnabled)
        assertEquals(WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR, fxaaWithDynRes.taaUpscalingFactor, 0.001f)

        val taaThrottled = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            batterySaverEnabled = true,
            dynamicResolutionActive = true,
        )
        assertFalse(taaThrottled.taaEnabled)
        assertFalse(taaThrottled.taaUpscalingEnabled)
        assertEquals(WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR, taaThrottled.taaUpscalingFactor, 0.001f)
    }

    @Test
    fun `resolveQualityPostOptions activates guard band whenever Bloom, SSAO, or SSR is enabled and disables it when off or throttled`() {
        val allOff = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.OFF,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            postProcessingActive = true,
            bloomEnabled = false,
        )
        assertFalse(allOff.guardBandEnabled)

        val bloomOnly = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.OFF,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            postProcessingActive = true,
            bloomEnabled = true,
        )
        assertTrue(bloomOnly.guardBandEnabled)

        val ssaoOnly = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.LOW,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            postProcessingActive = true,
            bloomEnabled = false,
        )
        assertTrue(ssaoOnly.guardBandEnabled)

        val ssrOnly = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.OFF,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            bloomEnabled = false,
        )
        assertTrue(ssrOnly.guardBandEnabled)

        // Preset tier matrix: Low has all three off -> guard band off; High/Ultra have SSAO/SSR/Bloom -> guard band on.
        val lowPreset = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.LOW.antiAliasingMode,
            ssaoQuality = GraphicsPreset.LOW.ssaoQuality,
            ssrEnabled = GraphicsPreset.LOW.ssrEnabled,
            dynamicSkyIbl = GraphicsPreset.LOW.dynamicSkyIbl,
            postProcessingActive = true,
            bloomEnabled = GraphicsPreset.LOW.glowOn,
        )
        assertFalse(lowPreset.guardBandEnabled)

        val highPreset = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH.ssaoQuality,
            ssrEnabled = GraphicsPreset.HIGH.ssrEnabled,
            dynamicSkyIbl = GraphicsPreset.HIGH.dynamicSkyIbl,
            postProcessingActive = true,
            bloomEnabled = GraphicsPreset.HIGH.glowOn,
        )
        assertTrue(highPreset.guardBandEnabled)

        val ultraPreset = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.ULTRA.antiAliasingMode,
            ssaoQuality = GraphicsPreset.ULTRA.ssaoQuality,
            ssrEnabled = GraphicsPreset.ULTRA.ssrEnabled,
            dynamicSkyIbl = GraphicsPreset.ULTRA.dynamicSkyIbl,
            postProcessingActive = true,
            bloomEnabled = GraphicsPreset.ULTRA.glowOn,
        )
        assertTrue(ultraPreset.guardBandEnabled)

        // Battery Saver and severe thermal throttling force guard band off even if Bloom was requested.
        val batterySaver = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            batterySaverEnabled = true,
            bloomEnabled = true,
        )
        assertFalse(batterySaver.guardBandEnabled)

        val thermalThrottled = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            thermalThrottling = true,
            bloomEnabled = true,
        )
        assertFalse(thermalThrottled.guardBandEnabled)
    }

    private fun readWorldSource(fileName: String): String {
        val candidates = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/world/$fileName"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/world/$fileName"),
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test
    fun `WorldRenderer configures Filament AA, SSAO, and SSR options via syncQualityPostOptions`() {
        val src = readWorldSource("WorldRenderer.kt")
        assertTrue("WorldRenderer must define syncQualityPostOptions", src.contains("private fun syncQualityPostOptions()"))
        assertTrue("WorldRenderer must map FSR 1.0 to View.QualityLevel.ULTRA", src.contains("FilamentQualityLevel.ULTRA -> View.QualityLevel.ULTRA"))
        assertTrue("WorldRenderer must configure opts.sharpness", src.contains("opts.sharpness = profile.upscalingSharpness"))
        assertTrue("WorldRenderer must configure view.antiAliasing", src.contains("view.antiAliasing ="))
        assertTrue("WorldRenderer must configure view.temporalAntiAliasingOptions", src.contains("view.temporalAntiAliasingOptions ="))
        assertTrue("WorldRenderer must configure taa.upscaling", src.contains("taa.upscaling ="))
        assertTrue("WorldRenderer must configure view.multiSampleAntiAliasingOptions", src.contains("view.multiSampleAntiAliasingOptions ="))
        assertTrue("WorldRenderer must configure view.ambientOcclusionOptions", src.contains("view.ambientOcclusionOptions ="))
        assertTrue("WorldRenderer must configure view.screenSpaceReflectionsOptions", src.contains("view.screenSpaceReflectionsOptions ="))
        assertTrue("WorldRenderer must configure view.guardBandOptions", src.contains("view.guardBandOptions ="))
        assertTrue("WorldRenderer syncGlow must keep post-processing active for TAA/SSR", src.contains("|| qualityRequiresPost"))
    }

    @Test
    fun `WorldRenderer gates main View post-processing on software GL with unified HDR ColorGrading and Generic neutral tone mapper while RefractionPass stays off`() {
        val rendererSrc = readWorldSource("WorldRenderer.kt")
        // Publish #646 (403ffa68) gated the whole Filament post-processing
        // stage off on software OpenGL ES renderers, whose post-processing
        // programs abort the process; Publish #648's unit job failed this
        // test's old unconditional `= true` scrape. Pin the gate in both
        // directions instead: never hard-coded on (software GL would abort)
        // and never hard-coded off (real GPUs/Vulkan keep post-processing
        // and the linear-to-sRGB encode).
        assertFalse(
            "WorldRenderer must never hard-disable view.isPostProcessingEnabled on the main View",
            rendererSrc.contains("view.isPostProcessingEnabled = false"),
        )
        assertFalse(
            "WorldRenderer must never hard-enable view.isPostProcessingEnabled on the main View, bypassing the software-GL gate",
            rendererSrc.contains("view.isPostProcessingEnabled = true"),
        )
        assertTrue(
            "WorldRenderer must resolve postProcessingSupported from the software-GL probe, with Vulkan always supported",
            "activeFilamentApi != FilamentBackendApi.OPENGL_ES" in rendererSrc &&
                "RenderBackendProbe.isPostProcessingSupportedOnOpenGlEs(context)" in rendererSrc,
        )
        assertTrue(
            "WorldRenderer must initialize view.isPostProcessingEnabled = postProcessingSupported",
            rendererSrc.contains("view.isPostProcessingEnabled = postProcessingSupported"),
        )
        assertTrue(
            "WorldRenderer must gate view.isScreenSpaceRefractionEnabled on postProcessingSupported with the post stage",
            rendererSrc.contains("view.isScreenSpaceRefractionEnabled = postProcessingSupported"),
        )
        assertTrue(
            "WorldRenderer sync must thread postProcessingSupported into resolveMainViewPostProcessingEnabled and apply its result to the main View",
            "postProcessingSupported = postProcessingSupported," in rendererSrc &&
                "view.isPostProcessingEnabled = targetPostProcessingEnabled" in rendererSrc,
        )
        assertTrue(
            "resolveMainViewPostProcessingEnabled must stay true on a supported renderer with all optional passes off so Filament encodes linear world output to sRGB",
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = false,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = false,
                filamentViewRequiresPostProcessing = false,
                postProcessingSupported = true,
            ),
        )
        assertFalse(
            "resolveMainViewPostProcessingEnabled must stay false on software GL even with every optional pass requesting post-processing",
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = true,
                colorGradingActive = true,
                dofEnabled = true,
                taaOrSsrRequired = true,
                filamentViewRequiresPostProcessing = true,
                linearOutputRequiresSrgbEncode = true,
                postProcessingSupported = false,
            ),
        )
        assertFalse(
            "WorldRenderer must not fall back to linearPassThroughColorGrading",
            rendererSrc.contains("linearPassThroughColorGrading"),
        )
        assertTrue(
            "WorldRenderer must cache a neutral HDR fallback ColorGrading",
            rendererSrc.contains("neutralFallbackColorGrading") &&
                rendererSrc.contains("view.colorGrading = neutralFallbackColorGrading"),
        )
        assertTrue("WorldRenderer must configure view.dithering", rendererSrc.contains("view.dithering ="))
        assertTrue("WorldRenderer must configure view.shadowType from resolveViewQuality", rendererSrc.contains("FilamentRenderPolicy.resolveViewQuality("))
        assertTrue(
            "WorldRenderer must map ToneMapperCurve.NEUTRAL to ToneMapper.Generic()",
            rendererSrc.contains("ToneMapperCurve.NEUTRAL -> ToneMapper.Generic()"),
        )
        assertTrue(
            "WorldRenderer must preserve explicit ToneMapperCurve.LINEAR selection",
            rendererSrc.contains("ToneMapperCurve.LINEAR -> ToneMapper.Linear()"),
        )
        assertTrue(
            "WorldRenderer must route adaptive exposure to camera.setExposure via resolveCameraExposure and gate qualityPostDirty without folding adaptiveExposureEv into ColorGrading",
            "camera.setExposure(" in rendererSrc &&
                "FilamentRenderPolicy.resolveCameraExposure(" in rendererSrc &&
                "FilamentRenderPolicy.applyAdaptiveExposure(" !in rendererSrc &&
                "WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(" in rendererSrc,
        )
        assertTrue(
            "WorldRenderer must always enable sRGB gamut mapping regardless of grade.active or display gamut",
            rendererSrc.contains(".gamutMapping(true)"),
        )
        assertTrue(
            "WorldRenderer must keep planarMirrorPass and localProbeCapturePass at fixed baseline exposure",
            "planarMirrorPass.setExposure(" !in rendererSrc &&
                "localProbeCapturePass.setExposure(" !in rendererSrc,
        )

        val refractionSrc = readWorldSource("RefractionPass.kt")
        assertTrue(
            "RefractionPass must keep view.isPostProcessingEnabled = false",
            refractionSrc.contains("view.isPostProcessingEnabled = false"),
        )

        val planarMirrorSrc = readWorldSource("PlanarMirrorPass.kt")
        assertTrue(
            "PlanarMirrorPass must keep camera.setExposure fixed at FilamentRenderPolicy 1.0 baseline constants without setExposure, apply oblique clipping via setCustomProjection with setProjection fallback, and keep offscreen view flags",
            "camera.setExposure(" in planarMirrorSrc &&
                "FilamentRenderPolicy.DEFAULT_CAMERA_APERTURE_FSTOP" in planarMirrorSrc &&
                "FilamentRenderPolicy.BASELINE_CAMERA_SHUTTER_SPEED_SECONDS" in planarMirrorSrc &&
                "FilamentRenderPolicy.BASELINE_CAMERA_SENSITIVITY_ISO" in planarMirrorSrc &&
                "fun setExposure(" !in planarMirrorSrc &&
                "PlanarMirrorMath.buildPerspectiveProjectionMatrix(" in planarMirrorSrc &&
                "PlanarMirrorMath.buildObliqueProjectionMatrix(" in planarMirrorSrc &&
                "camera.setCustomProjection(" in planarMirrorSrc &&
                "camera.setProjection(" in planarMirrorSrc &&
                "view.isPostProcessingEnabled = false" in planarMirrorSrc &&
                "view.isShadowingEnabled = false" in planarMirrorSrc &&
                "view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, false)" in planarMirrorSrc,
        )

        val localProbeSrc = readWorldSource("LocalProbeCapturePass.kt")
        assertTrue(
            "LocalProbeCapturePass must keep camera.setExposure fixed at FilamentRenderPolicy 1.0 baseline constants and keep post-processing, shadows, and MIRROR_LAYER off",
            "camera.setExposure(" in localProbeSrc &&
                "FilamentRenderPolicy.DEFAULT_CAMERA_APERTURE_FSTOP" in localProbeSrc &&
                "FilamentRenderPolicy.BASELINE_CAMERA_SHUTTER_SPEED_SECONDS" in localProbeSrc &&
                "FilamentRenderPolicy.BASELINE_CAMERA_SENSITIVITY_ISO" in localProbeSrc &&
                "fun setExposure(" !in localProbeSrc &&
                "view.isPostProcessingEnabled = false" in localProbeSrc &&
                "view.isShadowingEnabled = false" in localProbeSrc &&
                "view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, false)" in localProbeSrc,
        )
    }

    @Test
    fun `resolveColorGradingOutputProfile upgrades LUT precision and enforces sRGB output with safe fallbacks`() {
        // Wide-gamut OLED display with standard EEP rendering -> HIGH LUT + honest sRGB + temporal dithering.
        val wideDefault = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = true,
        )
        assertEquals(ColorGradingLutQuality.HIGH, wideDefault.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, wideDefault.outputColorSpace)
        assertFalse(wideDefault.wideColorGamutEnabled)
        assertTrue(wideDefault.temporalDitheringEnabled)

        // Wide-gamut OLED display with Phototools grading active -> ULTRA LUT + honest sRGB.
        val widePhototools = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
        )
        assertEquals(ColorGradingLutQuality.ULTRA, widePhototools.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, widePhototools.outputColorSpace)
        assertFalse(widePhototools.wideColorGamutEnabled)
        assertTrue(widePhototools.temporalDitheringEnabled)

        // Non-wide-gamut display -> keeps HIGH/ULTRA LUT precision but falls back to sRGB.
        val srgbDefault = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = false,
        )
        assertEquals(ColorGradingLutQuality.HIGH, srgbDefault.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, srgbDefault.outputColorSpace)
        assertFalse(srgbDefault.wideColorGamutEnabled)
        assertTrue(srgbDefault.temporalDitheringEnabled)

        val srgbPhototools = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = false,
        )
        assertEquals(ColorGradingLutQuality.ULTRA, srgbPhototools.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, srgbPhototools.outputColorSpace)
        assertFalse(srgbPhototools.wideColorGamutEnabled)
        assertTrue(srgbPhototools.temporalDitheringEnabled)

        // In-app Battery Saver -> falls back to MEDIUM LUT and sRGB even on wide-gamut + Phototools.
        val appBatterySaver = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
            batterySaverEnabled = true,
        )
        assertEquals(ColorGradingLutQuality.MEDIUM, appBatterySaver.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, appBatterySaver.outputColorSpace)
        assertFalse(appBatterySaver.wideColorGamutEnabled)
        assertFalse(appBatterySaver.temporalDitheringEnabled)

        // OS Power Save mode -> falls back to MEDIUM LUT and sRGB.
        val osPowerSave = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
            osPowerSaveMode = true,
        )
        assertEquals(ColorGradingLutQuality.MEDIUM, osPowerSave.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, osPowerSave.outputColorSpace)
        assertFalse(osPowerSave.wideColorGamutEnabled)
        assertFalse(osPowerSave.temporalDitheringEnabled)

        // Thermal throttling -> falls back to MEDIUM LUT and sRGB.
        val thermalThrottled = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
            thermalThrottling = true,
        )
        assertEquals(ColorGradingLutQuality.MEDIUM, thermalThrottled.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, thermalThrottled.outputColorSpace)
        assertFalse(thermalThrottled.wideColorGamutEnabled)
        assertFalse(thermalThrottled.temporalDitheringEnabled)

        // Thermal headroom PRE_THROTTLE / THROTTLED -> falls back to MEDIUM LUT and sRGB.
        for (tier in listOf(ThermalHeadroomTier.PRE_THROTTLE, ThermalHeadroomTier.THROTTLED)) {
            val headroomConstrained = WorldRenderOptimization.resolveColorGradingOutputProfile(
                phototoolsGradingActive = true,
                displayWideColorGamut = true,
                thermalTier = tier,
            )
            assertEquals(ColorGradingLutQuality.MEDIUM, headroomConstrained.lutQuality)
            assertEquals(DisplayOutputColorSpace.SRGB, headroomConstrained.outputColorSpace)
            assertFalse(headroomConstrained.wideColorGamutEnabled)
            assertFalse(headroomConstrained.temporalDitheringEnabled)
        }

        // CONSTRAINED hardware tier -> falls back to MEDIUM LUT and sRGB even on wide-gamut displays.
        val constrainedDevice = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(ColorGradingLutQuality.MEDIUM, constrainedDevice.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, constrainedDevice.outputColorSpace)
        assertFalse(constrainedDevice.wideColorGamutEnabled)
        assertFalse(constrainedDevice.temporalDitheringEnabled)

        // HIGH_END hardware tier -> keeps HIGH LUT and temporal dithering while staying on sRGB output.
        val highEndDevice = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = true,
            deviceTier = DeviceTier.HIGH_END,
        )
        assertEquals(ColorGradingLutQuality.HIGH, highEndDevice.lutQuality)
        assertEquals(DisplayOutputColorSpace.SRGB, highEndDevice.outputColorSpace)
        assertFalse(highEndDevice.wideColorGamutEnabled)
        assertTrue(highEndDevice.temporalDitheringEnabled)
    }

    @Test
    fun `dof-only look selects HIGH LUT and bloom or dof edits leave ColorGradingBuildKey unchanged`() {
        val neutralGrade = app.linkpoint.core.scene.CinematicLook.resolve(
            app.linkpoint.core.scene.CinematicLookSettings.DEFAULT,
        )
        val dofOnlyGrade = app.linkpoint.core.scene.CinematicLook.resolve(
            app.linkpoint.core.scene.CinematicLookSettings(
                dofEnabled = true,
                dofFocusDistanceMeters = 12.0f,
                dofApertureFStop = 1.8f,
            ),
        )
        assertTrue(dofOnlyGrade.active)
        assertFalse(dofOnlyGrade.colorGradingActive)

        val neutralProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = neutralGrade.colorGradingActive,
            displayWideColorGamut = true,
        )
        val dofProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = dofOnlyGrade.colorGradingActive,
            displayWideColorGamut = true,
        )
        assertEquals(ColorGradingLutQuality.HIGH, neutralProfile.lutQuality)
        assertEquals(ColorGradingLutQuality.HIGH, dofProfile.lutQuality)

        val neutralKey = WorldRenderOptimization.buildColorGradingKey(
            grade = neutralGrade,
            lutQuality = neutralProfile.lutQuality,
            wideColorGamutEnabled = neutralProfile.wideColorGamutEnabled,
        )
        val dofKey = WorldRenderOptimization.buildColorGradingKey(
            grade = dofOnlyGrade,
            lutQuality = dofProfile.lutQuality,
            wideColorGamutEnabled = dofProfile.wideColorGamutEnabled,
        )
        assertEquals(
            "Enabling DoF and changing focus distance/aperture must not change ColorGradingBuildKey",
            neutralKey,
            dofKey,
        )

        for (focusMode in app.linkpoint.core.scene.DofFocusMode.entries) {
            val modeGrade = app.linkpoint.core.scene.CinematicLook.resolve(
                app.linkpoint.core.scene.CinematicLookSettings(
                    dofEnabled = true,
                    dofFocusMode = focusMode,
                    dofFocusDistanceMeters = 3.4f,
                    dofApertureFStop = 2.8f,
                ),
            )
            val modeKey = WorldRenderOptimization.buildColorGradingKey(
                grade = modeGrade,
                lutQuality = dofProfile.lutQuality,
                wideColorGamutEnabled = dofProfile.wideColorGamutEnabled,
            )
            assertEquals(
                "Switching DoF focus mode to $focusMode must not trigger ColorGrading LUT rebuild",
                neutralKey,
                modeKey,
            )
        }

        // Bloom slider edits change FilamentPostProcessPlan without altering ColorGradingBuildKey.
        val bloomLow = app.linkpoint.core.scene.FilamentRenderPolicy.resolvePostProcess(
            glowOn = true,
            auroraSettings = app.linkpoint.core.env.AuroraRenderSettings(bloomStrength = 0.2f),
            auroraFrame = null,
            toneMapper = dofOnlyGrade.toneMapper,
        )
        val bloomHigh = app.linkpoint.core.scene.FilamentRenderPolicy.resolvePostProcess(
            glowOn = true,
            auroraSettings = app.linkpoint.core.env.AuroraRenderSettings(bloomStrength = 0.85f),
            auroraFrame = null,
            toneMapper = dofOnlyGrade.toneMapper,
        )
        assertTrue("Bloom strength edit must change post-process plan", bloomLow != bloomHigh)
        val afterBloomKey = WorldRenderOptimization.buildColorGradingKey(
            grade = dofOnlyGrade,
            lutQuality = dofProfile.lutQuality,
            wideColorGamutEnabled = dofProfile.wideColorGamutEnabled,
        )
        assertEquals(neutralKey, afterBloomKey)
    }

    @Test
    fun `resolveInteractiveColorGradingLutQuality defers ULTRA during rapid drags and never promotes MEDIUM`() {
        val settleWindowNs = WorldRenderOptimization.COLOR_GRADING_ULTRA_SETTLE_WINDOW_NANOS

        // First-frame initialization builds immediately at ULTRA without waiting for the settle window.
        assertEquals(
            ColorGradingLutQuality.ULTRA,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = ColorGradingLutQuality.ULTRA,
                hasAppliedColorGrading = false,
                nowNanos = 1_000_000_000L,
                lastGradingInputChangeNanos = null,
            ),
        )

        // Rapid slider drags stay capped at HIGH while edits occur inside the settle window.
        var lastChangeNs = 1_000_000_000L
        assertEquals(
            ColorGradingLutQuality.HIGH,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = ColorGradingLutQuality.ULTRA,
                hasAppliedColorGrading = true,
                nowNanos = lastChangeNs,
                lastGradingInputChangeNanos = lastChangeNs,
            ),
        )
        assertEquals(
            ColorGradingLutQuality.HIGH,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = ColorGradingLutQuality.ULTRA,
                hasAppliedColorGrading = true,
                nowNanos = lastChangeNs + settleWindowNs - 1L,
                lastGradingInputChangeNanos = lastChangeNs,
            ),
        )

        // Another drag tick resets the settle window.
        lastChangeNs += 100_000_000L
        assertEquals(
            ColorGradingLutQuality.HIGH,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = ColorGradingLutQuality.ULTRA,
                hasAppliedColorGrading = true,
                nowNanos = lastChangeNs + 150_000_000L,
                lastGradingInputChangeNanos = lastChangeNs,
            ),
        )

        // Once inputs stay stable past the settle window, promote to ULTRA.
        assertEquals(
            ColorGradingLutQuality.ULTRA,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = ColorGradingLutQuality.ULTRA,
                hasAppliedColorGrading = true,
                nowNanos = lastChangeNs + settleWindowNs,
                lastGradingInputChangeNanos = lastChangeNs,
            ),
        )

        // Battery saver / constrained tier / thermal throttling MEDIUM must never promote to HIGH or ULTRA.
        val mediumProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
            batterySaverEnabled = true,
        )
        assertEquals(ColorGradingLutQuality.MEDIUM, mediumProfile.lutQuality)
        assertEquals(
            ColorGradingLutQuality.MEDIUM,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = mediumProfile.lutQuality,
                hasAppliedColorGrading = true,
                nowNanos = lastChangeNs + settleWindowNs * 5L,
                lastGradingInputChangeNanos = lastChangeNs,
            ),
        )
        assertEquals(
            ColorGradingLutQuality.MEDIUM,
            WorldRenderOptimization.resolveInteractiveColorGradingLutQuality(
                requestedLutQuality = mediumProfile.lutQuality,
                hasAppliedColorGrading = false,
                nowNanos = lastChangeNs,
                lastGradingInputChangeNanos = null,
            ),
        )
    }

    @Test
    fun `WorldRenderer, DevicePowerDisplayMonitor, and MainActivity wire LUT precision and Display P3 wide gamut`() {
        fun readSrc(relPath: String): String = listOf(
            java.io.File(relPath),
            java.io.File("app/$relPath"),
        ).first { it.isFile }.readText()

        val worldRenderer = readSrc("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(
            "WorldRenderer must resolve ColorGradingOutputProfile in syncGlow",
            worldRenderer.contains("WorldRenderOptimization.resolveColorGradingOutputProfile("),
        )
        assertTrue(
            "WorldRenderer must configure ColorGrading.Builder.quality(...)",
            worldRenderer.contains(".quality(lutQuality)"),
        )
        assertTrue(
            "WorldRenderer must map ColorGrading.QualityLevel.HIGH, ULTRA, and MEDIUM",
            worldRenderer.contains("ColorGrading.QualityLevel.HIGH") &&
                worldRenderer.contains("ColorGrading.QualityLevel.ULTRA") &&
                worldRenderer.contains("ColorGrading.QualityLevel.MEDIUM"),
        )
        assertTrue(
            "WorldRenderer must pass SwapChainFlags.CONFIG_DEFAULT when creating the window SwapChain",
            worldRenderer.contains("engine.createSwapChain(holder.surface, SwapChainFlags.CONFIG_DEFAULT)"),
        )

        val monitor = readSrc("src/main/kotlin/app/linkpoint/viewer/world/DevicePowerDisplayMonitor.kt")
        assertTrue(
            "DevicePowerDisplayMonitor must probe Display.isWideColorGamut",
            monitor.contains("display?.isWideColorGamut"),
        )

        val mainActivity = readSrc("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt")
        assertTrue(
            "MainActivity must probe Display.isWideColorGamut",
            mainActivity.contains("isWideColorGamut"),
        )
        assertTrue(
            "MainActivity must configure ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT and fallback COLOR_MODE_DEFAULT",
            mainActivity.contains("ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT") &&
                mainActivity.contains("ActivityInfo.COLOR_MODE_DEFAULT"),
        )
    }

    @Test
    fun `graphics presets assign texture resolution tiers and codec defaults legacy presets to 512`() {
        assertEquals(256, GraphicsPreset.LOW.maxTextureDimension)
        assertEquals(512, GraphicsPreset.LOW_MID.maxTextureDimension)
        assertEquals(512, GraphicsPreset.MID.maxTextureDimension)
        assertEquals(512, GraphicsPreset.MID_HIGH.maxTextureDimension)
        assertEquals(1024, GraphicsPreset.HIGH.maxTextureDimension)
        assertEquals(1024, GraphicsPreset.HIGH_ULTRA.maxTextureDimension)
        assertEquals(1024, GraphicsPreset.ULTRA.maxTextureDimension)

        assertEquals(128, WorldRenderOptimization.clampMaxTextureDimension(64))
        assertEquals(128, WorldRenderOptimization.clampMaxTextureDimension(128))
        assertEquals(256, WorldRenderOptimization.clampMaxTextureDimension(200))
        assertEquals(256, WorldRenderOptimization.clampMaxTextureDimension(256))
        assertEquals(512, WorldRenderOptimization.clampMaxTextureDimension(384))
        assertEquals(512, WorldRenderOptimization.clampMaxTextureDimension(512))
        assertEquals(1024, WorldRenderOptimization.clampMaxTextureDimension(1024))
        assertEquals(1024, WorldRenderOptimization.clampMaxTextureDimension(4096))

        // Overriding maxTextureDimension breaks exact preset match.
        val customTex = GraphicsPreset.MID.toSnapshot().copy(maxTextureDimension = 1024)
        assertNull(WorldRenderOptimization.matchingPreset(customTex))
        assertFalse(GraphicsPreset.MID.toSnapshot().approxEquals(customTex))

        // Codec round-trips maxTextureDimension.
        val encoded = SavedGraphicsPresetCodec.encode(
            listOf(
                SavedGraphicsPreset("LowTex", GraphicsPreset.LOW.toSnapshot().copy(maxTextureDimension = 128)),
                SavedGraphicsPreset("UltraTex", GraphicsPreset.ULTRA.toSnapshot()),
            ),
        )
        val decoded = SavedGraphicsPresetCodec.decode(encoded)
        assertEquals(2, decoded.size)
        assertEquals(128, decoded[0].snapshot.maxTextureDimension)
        assertEquals(1024, decoded[1].snapshot.maxTextureDimension)

        // Legacy saved preset JSON without maxTexDim defaults to 512.
        val legacyJson = """[{"name":"Legacy","draw":128.0,"objs":1000,"lod":1.25,"dynRes":true,"shadows":1,"shadowScale":0.75,"glow":true,"skyIbl":true,"gpuSkin":true,"vram":256,"arc":120000}]"""
        val legacyDecoded = SavedGraphicsPresetCodec.decode(legacyJson)
        assertEquals(1, legacyDecoded.size)
        assertEquals(512, legacyDecoded[0].snapshot.maxTextureDimension)
    }

    @Test
    fun `canonical classifyDeviceTier maps constrained, standard, and high-end profiles to matching recommended presets`() {
        val gib = DeviceTierThresholds.BYTES_PER_GIB

        // Explicit Android Go / low-RAM flag -> CONSTRAINED -> GraphicsPreset.LOW
        val lowRamTier = classifyDeviceTier(
            DeviceHardwareProfile(
                isLowRamDevice = true,
                totalRamBytes = 4L * gib,
                memoryClassMb = 256,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 1,
            ),
        )
        assertEquals(DeviceTier.CONSTRAINED, lowRamTier)
        assertEquals(GraphicsPreset.LOW, GraphicsPreset.byKey(DeviceTierDefaults.forTier(lowRamTier).recommendedGraphicsPresetKey))

        // 4 GB budget phone -> CONSTRAINED -> GraphicsPreset.LOW
        val budget4GbTier = classifyDeviceTier(
            DeviceHardwareProfile(
                isLowRamDevice = false,
                totalRamBytes = 4L * gib,
                memoryClassMb = 256,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 1,
            ),
        )
        assertEquals(DeviceTier.CONSTRAINED, budget4GbTier)
        assertEquals(GraphicsPreset.LOW, GraphicsPreset.byKey(DeviceTierDefaults.forTier(budget4GbTier).recommendedGraphicsPresetKey))

        // Weak GPU on 6 GB phone -> CONSTRAINED -> GraphicsPreset.LOW
        val weakGpuTier = classifyDeviceTier(
            DeviceHardwareProfile(
                isLowRamDevice = false,
                totalRamBytes = 6L * gib,
                memoryClassMb = 256,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 1,
                gpuRenderer = "PowerVR Rogue GE8320",
            ),
        )
        assertEquals(DeviceTier.CONSTRAINED, weakGpuTier)
        assertEquals(GraphicsPreset.LOW, GraphicsPreset.byKey(DeviceTierDefaults.forTier(weakGpuTier).recommendedGraphicsPresetKey))

        // 6 GB mid-range phone -> STANDARD -> GraphicsPreset.MID
        val midRange6GbTier = classifyDeviceTier(
            DeviceHardwareProfile(
                isLowRamDevice = false,
                totalRamBytes = 6L * gib,
                memoryClassMb = 256,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 1,
                gpuRenderer = "Adreno (TM) 642L",
            ),
        )
        assertEquals(DeviceTier.STANDARD, midRange6GbTier)
        assertEquals(GraphicsPreset.MID, GraphicsPreset.byKey(DeviceTierDefaults.forTier(midRange6GbTier).recommendedGraphicsPresetKey))

        // 8+ GB flagship -> HIGH_END -> GraphicsPreset.HIGH
        val highEnd8GbTier = classifyDeviceTier(
            DeviceHardwareProfile(
                isLowRamDevice = false,
                totalRamBytes = 8L * gib,
                memoryClassMb = 512,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 3,
                gpuRenderer = "Adreno (TM) 740",
            ),
        )
        assertEquals(DeviceTier.HIGH_END, highEnd8GbTier)
        assertEquals(GraphicsPreset.HIGH, GraphicsPreset.byKey(DeviceTierDefaults.forTier(highEnd8GbTier).recommendedGraphicsPresetKey))

        // Unknown/zero hardware metrics fall back safely to STANDARD -> GraphicsPreset.MID
        val unknownTier = classifyDeviceTier(DeviceHardwareProfile())
        assertEquals(DeviceTier.STANDARD, unknownTier)
        assertEquals(GraphicsPreset.MID, GraphicsPreset.byKey(DeviceTierDefaults.forTier(unknownTier).recommendedGraphicsPresetKey))
    }

    @Test
    fun `GraphicsPreset LOW tightens budget and disables heavy passes while preserving HIGH and ULTRA`() {
        val low = GraphicsPreset.LOW
        assertEquals(AntiAliasingMode.NONE, low.antiAliasingMode)
        assertEquals(350, low.maxDrawnObjects)
        assertEquals(64, low.vramBudgetMb)
        assertEquals(35_000, low.maxAvatarComplexity)
        assertEquals(
            "DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity must stay aligned with GraphicsPreset.LOW.maxAvatarComplexity",
            low.maxAvatarComplexity,
            DeviceTierDefaults.CONSTRAINED.maxAvatarComplexity,
        )
        assertEquals(0, low.shadowDetail)
        assertEquals(SsaoQuality.OFF, low.ssaoQuality)
        assertFalse(low.glowOn)
        assertFalse(low.ssrEnabled)
        assertFalse(low.keepWorldSceneInBackground)
        assertFalse(low.predictiveTexturePreloading)
        assertFalse(low.auroraGodRaysEnabled)
        assertFalse(low.auroraSkyEnabled)

        val lowSnap = low.toSnapshot()
        assertEquals(AntiAliasingMode.NONE, lowSnap.antiAliasingMode)
        assertFalse(lowSnap.keepWorldSceneInBackground)
        assertFalse(lowSnap.predictiveTexturePreloading)
        assertFalse(lowSnap.auroraGodRaysEnabled)
        assertFalse(lowSnap.auroraSkyEnabled)

        val lowMid = GraphicsPreset.LOW_MID
        assertFalse(lowMid.keepWorldSceneInBackground)
        assertTrue(lowMid.predictiveTexturePreloading)
        assertFalse(lowMid.auroraGodRaysEnabled)
        assertFalse(lowMid.auroraSkyEnabled)

        // HIGH, HIGH_ULTRA, and ULTRA remain unchanged
        assertEquals(224f, GraphicsPreset.HIGH.drawDistanceMeters, 0.001f)
        assertEquals(1600, GraphicsPreset.HIGH.maxDrawnObjects)
        assertEquals(512, GraphicsPreset.HIGH.vramBudgetMb)
        assertEquals(AntiAliasingMode.TAA, GraphicsPreset.HIGH.antiAliasingMode)
        assertEquals(SsaoQuality.HIGH, GraphicsPreset.HIGH.ssaoQuality)
        assertTrue(GraphicsPreset.HIGH.ssrEnabled)
        assertTrue(GraphicsPreset.HIGH.keepWorldSceneInBackground)
        assertTrue(GraphicsPreset.HIGH.predictiveTexturePreloading)
        assertTrue(GraphicsPreset.HIGH.auroraGodRaysEnabled)
        assertTrue(GraphicsPreset.HIGH.auroraSkyEnabled)

        assertEquals(320f, GraphicsPreset.HIGH_ULTRA.drawDistanceMeters, 0.001f)
        assertEquals(2000, GraphicsPreset.HIGH_ULTRA.maxDrawnObjects)
        assertEquals(768, GraphicsPreset.HIGH_ULTRA.vramBudgetMb)

        assertEquals(512f, GraphicsPreset.ULTRA.drawDistanceMeters, 0.001f)
        assertEquals(2500, GraphicsPreset.ULTRA.maxDrawnObjects)
        assertEquals(1024, GraphicsPreset.ULTRA.vramBudgetMb)
        assertEquals(350_000, GraphicsPreset.ULTRA.maxAvatarComplexity)
        assertEquals(AntiAliasingMode.TAA, GraphicsPreset.ULTRA.antiAliasingMode)
        assertTrue(GraphicsPreset.ULTRA.ssrEnabled)
    }

    @Test
    fun `SavedGraphicsPresetCodec decodes legacy JSON without new toggles using safe defaults and round-trips new keys`() {
        val legacyJson = """
            [
              {
                "name": "Legacy Club",
                "draw": 96.0,
                "objs": 700,
                "lod": 1.0,
                "dynRes": true,
                "shadows": 0,
                "shadowScale": 0.75,
                "glow": false,
                "bounce": 0,
                "adaptExp": false,
                "skyIbl": true,
                "gpuSkin": true,
                "vram": 192,
                "arc": 80000,
                "aa": "fxaa",
                "ssao": "low",
                "ssr": false
              }
            ]
        """.trimIndent()

        val decodedLegacy = SavedGraphicsPresetCodec.decode(legacyJson)
        assertEquals(1, decodedLegacy.size)
        val legacySnap = decodedLegacy[0].snapshot
        assertEquals("Legacy Club", decodedLegacy[0].name)
        assertEquals(96f, legacySnap.drawDistanceMeters, 0.001f)
        assertTrue("Legacy preset should default keepWorldSceneInBackground to true", legacySnap.keepWorldSceneInBackground)
        assertTrue("Legacy preset should default predictiveTexturePreloading to true", legacySnap.predictiveTexturePreloading)
        assertTrue("Legacy preset should default auroraGodRaysEnabled to true", legacySnap.auroraGodRaysEnabled)
        assertTrue("Legacy preset should default auroraSkyEnabled to true", legacySnap.auroraSkyEnabled)
        assertTrue("Legacy preset should default pbrMaterialsEnabled to true", legacySnap.pbrMaterialsEnabled)

        // Round-trip a LOW preset where all five new toggles are false
        val encodedLow = SavedGraphicsPresetCodec.encode(
            listOf(SavedGraphicsPreset(name = "Ultra Low", snapshot = GraphicsPreset.LOW.toSnapshot())),
        )
        val decodedLow = SavedGraphicsPresetCodec.decode(encodedLow)
        assertEquals(1, decodedLow.size)
        assertTrue(GraphicsPreset.LOW.toSnapshot().approxEquals(decodedLow[0].snapshot))
        assertFalse(decodedLow[0].snapshot.keepWorldSceneInBackground)
        assertFalse(decodedLow[0].snapshot.predictiveTexturePreloading)
        assertFalse(decodedLow[0].snapshot.auroraGodRaysEnabled)
        assertFalse(decodedLow[0].snapshot.auroraSkyEnabled)
        assertFalse(decodedLow[0].snapshot.pbrMaterialsEnabled)
        assertFalse(
            GraphicsPreset.LOW.toSnapshot().approxEquals(
                GraphicsPreset.LOW.toSnapshot().copy(pbrMaterialsEnabled = true),
            ),
        )
        assertFalse(GraphicsPreset.LOW.pbrMaterialsEnabled)
        for (preset in listOf(
            GraphicsPreset.LOW_MID,
            GraphicsPreset.MID,
            GraphicsPreset.MID_HIGH,
            GraphicsPreset.HIGH,
            GraphicsPreset.HIGH_ULTRA,
            GraphicsPreset.ULTRA,
        )) {
            assertTrue("Expected ${preset.name} to enable PBR materials", preset.pbrMaterialsEnabled)
        }
    }

    @Test
    fun `DeviceTierDefaults CONSTRAINED matches GraphicsPreset LOW budgets without persisting keys`() {
        val constrained = DeviceTierDefaults.CONSTRAINED
        val low = GraphicsPreset.LOW
        assertEquals(low.key, constrained.recommendedGraphicsPresetKey)
        assertEquals(low.drawDistanceMeters, constrained.drawDistanceMeters, 0.001f)
        assertEquals(low.maxDrawnObjects, constrained.maxDrawnObjects)
        assertEquals(low.lodFactor, constrained.lodFactor, 0.001f)
        assertEquals(low.shadowDetail, constrained.shadowDetail)
        assertEquals(low.shadowResolutionScale, constrained.shadowResolutionScale, 0.001f)
        assertEquals(low.glowOn, constrained.glowOn)
        assertEquals(low.dynamicSkyIbl, constrained.dynamicSkyIbl)
        assertEquals(low.vramBudgetMb, constrained.vramBudgetMb)
        assertEquals(low.maxTextureDimension, constrained.maxTextureDimension)
        assertEquals(low.maxAvatarComplexity, constrained.maxAvatarComplexity)
        assertEquals(low.antiAliasingMode.key, constrained.antiAliasingModeKey)
        assertEquals(low.ssaoQuality.key, constrained.ssaoQualityKey)
        assertEquals(low.maxFilamentLocalLights, constrained.maxFilamentLocalLights)
        assertEquals(low.maxGlesLocalLights, constrained.maxGlesLocalLights)
        assertEquals(low.maxParticles, constrained.maxParticles)
        assertEquals(low.maxWeatherDrops, constrained.maxWeatherDrops)
        assertEquals(low.keepWorldSceneInBackground, constrained.keepWorldSceneInBackground)
        assertEquals(low.predictiveTexturePreloading, constrained.predictiveTexturePreloading)
        assertEquals(low.auroraGodRaysEnabled, constrained.auroraGodRaysEnabled)
        assertEquals(low.auroraSkyEnabled, constrained.auroraSkyEnabled)
        assertEquals(low.pbrMaterialsEnabled, constrained.pbrMaterialsEnabled)
    }

    @Test
    fun `shouldMarkQualityPostDirtyAfterGlowSync gates view quality resyncs on profile, bloom, dithering, or post requirement changes`() {
        val baseProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = true,
        )
        val ultraProfile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
        )
        // First sync (previous nulls) marks dirty.
        assertTrue(
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = null,
                nextColorGradingProfile = baseProfile,
                previousBloomEnabled = false,
                nextBloomEnabled = true,
                previousViewDithering = null,
                nextViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                previousQualityRequiresPost = false,
                nextQualityRequiresPost = true,
            ),
        )
        // Steady state (e.g. Phototools slider tweak within ULTRA LUT) does not mark dirty.
        assertFalse(
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = ultraProfile,
                nextColorGradingProfile = ultraProfile,
                previousBloomEnabled = true,
                nextBloomEnabled = true,
                previousViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                nextViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                previousQualityRequiresPost = true,
                nextQualityRequiresPost = true,
            ),
        )
        // Each individual tracked field change marks dirty.
        assertTrue(
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = baseProfile,
                nextColorGradingProfile = ultraProfile,
                previousBloomEnabled = true,
                nextBloomEnabled = true,
                previousViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                nextViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                previousQualityRequiresPost = true,
                nextQualityRequiresPost = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = baseProfile,
                nextColorGradingProfile = baseProfile,
                previousBloomEnabled = true,
                nextBloomEnabled = false,
                previousViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                nextViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                previousQualityRequiresPost = true,
                nextQualityRequiresPost = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = baseProfile,
                nextColorGradingProfile = baseProfile,
                previousBloomEnabled = true,
                nextBloomEnabled = true,
                previousViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                nextViewDithering = app.linkpoint.core.scene.FilamentDithering.NONE,
                previousQualityRequiresPost = true,
                nextQualityRequiresPost = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                previousColorGradingProfile = baseProfile,
                nextColorGradingProfile = baseProfile,
                previousBloomEnabled = true,
                nextBloomEnabled = true,
                previousViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                nextViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                previousQualityRequiresPost = false,
                nextQualityRequiresPost = true,
            ),
        )
    }

    @Test
    fun `dark-to-bright and bright-to-dark sweeps on Mid-High through Ultra build ColorGrading once and drive exposure via camera`() {
        val adaptivePresets = listOf(
            GraphicsPreset.MID_HIGH,
            GraphicsPreset.HIGH,
            GraphicsPreset.HIGH_ULTRA,
            GraphicsPreset.ULTRA,
        )
        for (preset in adaptivePresets) {
            assertTrue("${preset.label} must enable adaptive exposure", preset.adaptiveExposure)
            val adaptive = app.linkpoint.core.scene.AdaptiveExposure()
            val look = app.linkpoint.core.scene.CinematicLookSettings.DEFAULT
            val auroraSettings = app.linkpoint.core.env.AuroraRenderSettings()

            var appliedGrade: app.linkpoint.core.scene.ResolvedCinematicGrade? = null
            var appliedPlan: app.linkpoint.core.scene.FilamentPostProcessPlan? = null
            var appliedProfile: WorldRenderOptimization.ColorGradingOutputProfile? = null
            var appliedRequiresPost = false
            var appliedCameraExposure: app.linkpoint.core.scene.FilamentCameraExposurePlan? = null

            var colorGradingBuilds = 0
            var qualityPostDirtyMarks = 0
            var cameraExposureUpdates = 0

            fun simulateSyncStep(ambientLum: Float, lightLum: Float, dtSeconds: Float) {
                val ev = adaptive.update(
                    app.linkpoint.core.scene.exposureLuminanceProxy(
                        floatArrayOf(ambientLum, ambientLum, ambientLum),
                        floatArrayOf(lightLum, lightLum, lightLum),
                    ),
                    dtSeconds,
                )
                val camPlan = app.linkpoint.core.scene.FilamentRenderPolicy.resolveCameraExposure(
                    adaptiveExposureEnabled = preset.adaptiveExposure,
                    adaptiveExposureEv = ev,
                    dofEnabled = look.dofEnabled,
                    dofApertureFStop = look.dofApertureFStop,
                )
                if (app.linkpoint.core.scene.FilamentRenderPolicy.shouldUpdateCameraExposure(appliedCameraExposure, camPlan)) {
                    appliedCameraExposure = camPlan
                    cameraExposureUpdates++
                }

                val grade = app.linkpoint.core.scene.CinematicLook.resolve(look)
                val postPlan = app.linkpoint.core.scene.FilamentRenderPolicy.resolvePostProcess(
                    glowOn = preset.glowOn,
                    auroraSettings = auroraSettings,
                    auroraFrame = null,
                    toneMapper = grade.toneMapper,
                )
                val profile = WorldRenderOptimization.resolveColorGradingOutputProfile(
                    phototoolsGradingActive = grade.active,
                    displayWideColorGamut = true,
                )
                val requiresPost = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = preset.antiAliasingMode,
                    ssaoQuality = preset.ssaoQuality,
                    ssrEnabled = preset.ssrEnabled,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    postProcessingActive = true,
                ).requiresPostProcessing

                if (
                    appliedPlan != postPlan ||
                    appliedGrade != grade ||
                    appliedProfile != profile ||
                    appliedRequiresPost != requiresPost
                ) {
                    val prevProfile = appliedProfile
                    val prevRequiresPost = appliedRequiresPost
                    val prevBloom = appliedPlan?.bloomEnabled == true
                    val nextBloom = postPlan.bloomEnabled && postPlan.postProcessingEnabled
                    appliedPlan = postPlan
                    appliedGrade = grade
                    appliedProfile = profile
                    appliedRequiresPost = requiresPost
                    colorGradingBuilds++
                    if (
                        WorldRenderOptimization.shouldMarkQualityPostDirtyAfterGlowSync(
                            previousColorGradingProfile = prevProfile,
                            nextColorGradingProfile = profile,
                            previousBloomEnabled = prevBloom,
                            nextBloomEnabled = nextBloom,
                            previousViewDithering = if (prevProfile == null) null else app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                            nextViewDithering = app.linkpoint.core.scene.FilamentDithering.TEMPORAL,
                            previousQualityRequiresPost = prevRequiresPost,
                            nextQualityRequiresPost = requiresPost,
                        )
                    ) {
                        qualityPostDirtyMarks++
                    }
                }
            }

            // Initial baseline daylight sync
            simulateSyncStep(ambientLum = 0.35f, lightLum = 0.40f, dtSeconds = 1.0f)
            assertEquals("${preset.label}: initial ColorGrading build", 1, colorGradingBuilds)
            assertEquals("${preset.label}: initial qualityPostDirty mark", 1, qualityPostDirtyMarks)

            // Sweep into dark interior (exposure ramps up toward +1.0 EV)
            repeat(12) {
                simulateSyncStep(ambientLum = 0.04f, lightLum = 0.05f, dtSeconds = 1.0f)
            }
            val darkMultiplier = appliedCameraExposure!!.exposureMultiplier
            assertTrue("${preset.label}: dark interior should brighten camera exposure ($darkMultiplier)", darkMultiplier > 1.5f)

            // Sweep into bright daylight (exposure ramps down toward -1.2 EV)
            repeat(12) {
                simulateSyncStep(ambientLum = 1.4f, lightLum = 1.6f, dtSeconds = 1.0f)
            }
            val brightMultiplier = appliedCameraExposure.exposureMultiplier
            assertTrue("${preset.label}: bright exterior should darken camera exposure ($brightMultiplier)", brightMultiplier < 0.6f)

            assertEquals("${preset.label}: zero ColorGrading rebuilds during lighting ramp", 1, colorGradingBuilds)
            assertEquals("${preset.label}: zero extra qualityPostDirty marks during lighting ramp", 1, qualityPostDirtyMarks)
            assertTrue("${preset.label}: camera.setExposure updated multiple times during ramp", cameraExposureUpdates > 4)
        }
    }

    @Test
    fun `Phototools DoF aperture and manual exposure remain stable and additive during adaptive exposure ramp`() {
        val phototools = app.linkpoint.core.scene.CinematicLookSettings(
            dofEnabled = true,
            dofApertureFStop = 2.8f,
            dofFocusDistanceMeters = 6.0f,
            exposureEv = 0.5f,
        )
        val grade = app.linkpoint.core.scene.CinematicLook.resolve(phototools)
        assertTrue(grade.active)
        assertTrue(grade.dofEnabled)
        assertEquals(0.5f, grade.exposureEv, 0.0001f)
        val expectedCoc = grade.dofCocScale

        val darkCam = app.linkpoint.core.scene.FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = 0.75f,
            dofEnabled = phototools.dofEnabled,
            dofApertureFStop = phototools.dofApertureFStop,
        )
        val brightCam = app.linkpoint.core.scene.FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = -0.75f,
            dofEnabled = phototools.dofEnabled,
            dofApertureFStop = phototools.dofApertureFStop,
        )
        // Aperture and DoF CoC remain completely invariant across adaptive exposure changes.
        assertEquals(2.8f, darkCam.aperture, 0.0001f)
        assertEquals(2.8f, brightCam.aperture, 0.0001f)
        assertEquals(expectedCoc, app.linkpoint.core.scene.CinematicLook.resolve(phototools).dofCocScale, 0.0001f)
        // Combined linear exposure is additive in EV (manual ColorGrading 2^0.5 * camera 2^adaptiveEv).
        val combinedDark = Math.pow(2.0, grade.exposureEv.toDouble()).toFloat() * darkCam.exposureMultiplier
        val combinedBright = Math.pow(2.0, grade.exposureEv.toDouble()).toFloat() * brightCam.exposureMultiplier
        assertEquals(Math.pow(2.0, 1.25).toFloat(), combinedDark, 0.001f)
        assertEquals(Math.pow(2.0, -0.25).toFloat(), combinedBright, 0.001f)
    }

    @Test
    fun `resolveWorldViewAntiAliasing eliminates concurrent MSAA across Mid-High through Ultra presets`() {
        val unthrottled = FilamentPowerLoadPolicy()
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val midHighProfile = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = GraphicsPreset.MID_HIGH.antiAliasingMode,
                ssaoQuality = GraphicsPreset.MID_HIGH.ssaoQuality,
                ssrEnabled = GraphicsPreset.MID_HIGH.ssrEnabled,
                dynamicSkyIbl = GraphicsPreset.MID_HIGH.dynamicSkyIbl,
                postProcessingActive = true,
                deviceTier = tier,
            )
            val midHighAa = resolveWorldViewAntiAliasing(
                profile = midHighProfile,
                powerPolicy = unthrottled,
                deviceTier = tier,
            )
            assertTrue("MID_HIGH on $tier must enable FXAA", midHighAa.fxaaEnabled)
            assertFalse("MID_HIGH on $tier must disable TAA", midHighAa.taaEnabled)
            assertFalse("MID_HIGH on $tier must not run concurrent MSAA", midHighAa.msaaEnabled)
            assertEquals("MID_HIGH on $tier must keep msaaSampleCount = 1", 1, midHighAa.msaaSampleCount)

            for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
                val bilinearProfile = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = preset.antiAliasingMode,
                    ssaoQuality = preset.ssaoQuality,
                    ssrEnabled = preset.ssrEnabled,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    postProcessingActive = true,
                    dynamicResolutionActive = true,
                    fsrUpscalingActive = false,
                    deviceTier = tier,
                )
                val resolvedBilinearAa = resolveWorldViewAntiAliasing(
                    profile = bilinearProfile,
                    powerPolicy = unthrottled,
                    deviceTier = tier,
                )
                assertFalse("${preset.name} on $tier must not enable FXAA alongside TAA", resolvedBilinearAa.fxaaEnabled)
                assertTrue("${preset.name} on $tier must enable TAA", resolvedBilinearAa.taaEnabled)
                assertEquals(
                    WorldRenderOptimization.DEFAULT_TAA_UPSCALING_FACTOR,
                    resolvedBilinearAa.taaUpscalingFactor,
                    0.001f,
                )
                assertFalse("${preset.name} on $tier must not run concurrent MSAA", resolvedBilinearAa.msaaEnabled)
                assertEquals("${preset.name} on $tier must keep msaaSampleCount = 1", 1, resolvedBilinearAa.msaaSampleCount)

                val fsrProfile = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = preset.antiAliasingMode,
                    ssaoQuality = preset.ssaoQuality,
                    ssrEnabled = preset.ssrEnabled,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    postProcessingActive = true,
                    dynamicResolutionActive = true,
                    fsrUpscalingActive = true,
                    deviceTier = tier,
                )
                val resolvedFsrAa = resolveWorldViewAntiAliasing(
                    profile = fsrProfile,
                    powerPolicy = unthrottled,
                    deviceTier = tier,
                )
                assertFalse("${preset.name} on $tier with FSR must not enable FXAA alongside TAA", resolvedFsrAa.fxaaEnabled)
                assertTrue("${preset.name} on $tier with FSR must keep TAA anti-aliasing enabled", resolvedFsrAa.taaEnabled)
                assertEquals(
                    WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR,
                    resolvedFsrAa.taaUpscalingFactor,
                    0.001f,
                )
                assertFalse("${preset.name} on $tier with FSR must not run concurrent MSAA", resolvedFsrAa.msaaEnabled)
                assertEquals("${preset.name} on $tier with FSR must keep msaaSampleCount = 1", 1, resolvedFsrAa.msaaSampleCount)
            }
        }
    }

    @Test
    fun `FSR 1_0 ULTRA and TAA upscaling never activate together for HIGH, HIGH_ULTRA, and ULTRA presets under BALANCED budget tier`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val governor = AdaptiveFrameGovernor(deviceTier = tier)
            val balancedBudget = governor.recordFrameTimeNanos(
                frameDurationNanos = 0L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )
            assertEquals(AdaptiveFrameGovernor.BudgetTier.BALANCED, balancedBudget.tier)
            val powerPolicy = balancedBudget.toFilamentPowerLoadPolicy()
            assertTrue("BALANCED tier must keep high view quality enabled", powerPolicy.allowHighViewQuality)

            for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
                val resProfile = WorldRenderOptimization.resolveRenderResolutionProfile(
                    dynamicResolutionEnabled = preset.dynamicResolutionEnabled,
                    drawDistanceMeters = preset.drawDistanceMeters,
                    maxDrawnObjects = preset.maxDrawnObjects,
                    batterySaverEnabled = false,
                    governorMaxScale = balancedBudget.dynamicResMaxScale,
                    governorMinScale = balancedBudget.dynamicResMinScale,
                    deviceTier = tier,
                )
                assertTrue("${preset.name} on $tier under BALANCED must enable dynamic resolution", resProfile.enabled)
                assertEquals(
                    "${preset.name} on $tier under BALANCED must use FSR 1.0 ULTRA upscaling",
                    FilamentQualityLevel.ULTRA,
                    resProfile.upscalingQuality,
                )
                assertEquals(
                    WorldRenderOptimization.DEFAULT_FSR_SHARPNESS,
                    resProfile.upscalingSharpness,
                    0.001f,
                )

                val fsrActive = resProfile.enabled && resProfile.upscalingQuality == FilamentQualityLevel.ULTRA
                val qualityPost = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = preset.antiAliasingMode,
                    ssaoQuality = preset.ssaoQuality,
                    ssrEnabled = preset.ssrEnabled,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    postProcessingActive = true,
                    batterySaverEnabled = powerPolicy.batterySaverEnabled,
                    thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.gpuOverloaded || powerPolicy.conserveMode,
                    dynamicResolutionActive = resProfile.enabled,
                    fsrUpscalingActive = fsrActive,
                    deviceTier = tier,
                )
                val resolvedAa = resolveWorldViewAntiAliasing(
                    profile = qualityPost,
                    powerPolicy = powerPolicy,
                    deviceTier = tier,
                )
                assertTrue("${preset.name} on $tier under BALANCED must keep TAA enabled", resolvedAa.taaEnabled)
                assertFalse(
                    "${preset.name} on $tier under BALANCED must disable TAA upscaling when FSR 1.0 ULTRA is active",
                    qualityPost.taaUpscalingEnabled,
                )
                assertEquals(
                    WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR,
                    resolvedAa.taaUpscalingFactor,
                    0.001f,
                )
                assertFalse(
                    "${preset.name} on $tier must never run FSR 1.0 ULTRA and TAA upscaling simultaneously",
                    resProfile.upscalingQuality == FilamentQualityLevel.ULTRA &&
                        resolvedAa.taaUpscalingFactor > WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR,
                )
            }
        }
    }

    @Test
    fun `resolveWorldViewAntiAliasing keeps MSAA_4X, NONE, and TAA fallback mutually exclusive`() {
        val unthrottled = FilamentPowerLoadPolicy()
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val msaaProfile = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.MSAA_4X,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                postProcessingActive = true,
                deviceTier = tier,
            )
            val msaaAa = resolveWorldViewAntiAliasing(
                profile = msaaProfile,
                powerPolicy = unthrottled,
                deviceTier = tier,
            )
            assertFalse("MSAA_4X on $tier must not enable FXAA", msaaAa.fxaaEnabled)
            assertFalse("MSAA_4X on $tier must not enable TAA", msaaAa.taaEnabled)
            assertEquals(
                WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR,
                msaaAa.taaUpscalingFactor,
                0.001f,
            )
            assertTrue("MSAA_4X on $tier must enable MSAA", msaaAa.msaaEnabled)
            assertEquals("MSAA_4X on $tier must use 4x MSAA", 4, msaaAa.msaaSampleCount)

            val noneProfile = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.NONE,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                postProcessingActive = true,
                deviceTier = tier,
            )
            val noneAa = resolveWorldViewAntiAliasing(
                profile = noneProfile,
                powerPolicy = unthrottled,
                deviceTier = tier,
            )
            assertFalse("NONE on $tier must disable FXAA", noneAa.fxaaEnabled)
            assertFalse("NONE on $tier must disable TAA", noneAa.taaEnabled)
            assertFalse("NONE on $tier must disable MSAA", noneAa.msaaEnabled)
            assertEquals("NONE on $tier must keep msaaSampleCount = 1", 1, noneAa.msaaSampleCount)

            val taaNoPostProfile = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                postProcessingActive = false,
                deviceTier = tier,
            )
            val taaFallbackAa = resolveWorldViewAntiAliasing(
                profile = taaNoPostProfile,
                powerPolicy = unthrottled,
                deviceTier = tier,
            )
            assertFalse("TAA fallback on $tier must not enable FXAA", taaFallbackAa.fxaaEnabled)
            assertFalse("TAA fallback on $tier must disable TAA", taaFallbackAa.taaEnabled)
            assertTrue("TAA fallback on $tier must enable MSAA", taaFallbackAa.msaaEnabled)
            assertEquals("TAA fallback on $tier must use 4x MSAA", 4, taaFallbackAa.msaaSampleCount)
        }
    }

    @Test
    fun `resolveWorldViewAntiAliasing disables TAA and MSAA on constrained devices and throttled policies`() {
        val throttledCases = listOf(
            "CONSTRAINED" to (DeviceTier.CONSTRAINED to FilamentPowerLoadPolicy()),
            "batterySaver" to (DeviceTier.HIGH_END to FilamentPowerLoadPolicy(batterySaverEnabled = true)),
            "gpuOverloaded" to (DeviceTier.HIGH_END to FilamentPowerLoadPolicy(gpuOverloaded = true)),
            "thermalThrottling" to (DeviceTier.HIGH_END to FilamentPowerLoadPolicy(thermalThrottling = true)),
            "conserveMode" to (DeviceTier.STANDARD to FilamentPowerLoadPolicy(conserveMode = true)),
        )

        for ((label, caseConfig) in throttledCases) {
            val (tier, powerPolicy) = caseConfig
            for (mode in listOf(AntiAliasingMode.TAA, AntiAliasingMode.MSAA_4X, AntiAliasingMode.FXAA, AntiAliasingMode.NONE)) {
                val profile = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = mode,
                    ssaoQuality = SsaoQuality.HIGH,
                    ssrEnabled = true,
                    dynamicSkyIbl = true,
                    postProcessingActive = true,
                    batterySaverEnabled = powerPolicy.batterySaverEnabled,
                    thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.gpuOverloaded || powerPolicy.conserveMode,
                    dynamicResolutionActive = true,
                    deviceTier = tier,
                )
                val resolvedAa = resolveWorldViewAntiAliasing(
                    profile = profile,
                    powerPolicy = powerPolicy,
                    deviceTier = tier,
                )
                assertEquals("$label ($mode) FXAA mismatch", mode == AntiAliasingMode.FXAA, resolvedAa.fxaaEnabled)
                assertFalse("$label ($mode) must disable TAA", resolvedAa.taaEnabled)
                assertEquals(
                    WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR,
                    resolvedAa.taaUpscalingFactor,
                    0.001f,
                )
                assertFalse("$label ($mode) must disable MSAA", resolvedAa.msaaEnabled)
                assertEquals("$label ($mode) must keep msaaSampleCount = 1", 1, resolvedAa.msaaSampleCount)
            }
        }

        // Also verify resolveWorldViewAntiAliasing enforces throttling even if passed an unthrottled profile.
        val unthrottledTaaProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            dynamicResolutionActive = true,
            deviceTier = DeviceTier.HIGH_END,
        )
        val clampedTaa = resolveWorldViewAntiAliasing(
            profile = unthrottledTaaProfile,
            powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
            deviceTier = DeviceTier.HIGH_END,
        )
        assertFalse(clampedTaa.taaEnabled)
        assertEquals(WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR, clampedTaa.taaUpscalingFactor, 0.001f)
        assertFalse(clampedTaa.msaaEnabled)
        assertEquals(1, clampedTaa.msaaSampleCount)

        val unthrottledMsaaProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.MSAA_4X,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            deviceTier = DeviceTier.HIGH_END,
        )
        val clampedMsaa = resolveWorldViewAntiAliasing(
            profile = unthrottledMsaaProfile,
            powerPolicy = FilamentPowerLoadPolicy(),
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertFalse(clampedMsaa.fxaaEnabled)
        assertFalse(clampedMsaa.taaEnabled)
        assertFalse(clampedMsaa.msaaEnabled)
        assertEquals(1, clampedMsaa.msaaSampleCount)
    }

    @Test
    fun `resolveRenderResolutionProfile enforces eco cap on GAME_MODE_BATTERY and preserves thermal protection on PERFORMANCE`() {
        val standard = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = false,
            gameMode = AndroidGameMode.STANDARD,
        )
        assertFalse(standard.enabled)
        assertEquals(1.0f, standard.maxScale, 0.001f)

        val battery = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = false,
            gameMode = AndroidGameMode.BATTERY,
        )
        assertTrue(battery.enabled)
        assertEquals(WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE, battery.maxScale, 0.001f)
        assertEquals(WorldRenderOptimization.THERMAL_PROTECT_MIN_RES_SCALE, battery.minScale, 0.001f)
        assertTrue(battery.capOptionalPostFx)

        val performance = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.NORMAL,
            gameMode = AndroidGameMode.PERFORMANCE,
        )
        assertFalse(performance.enabled)
        assertEquals(1.0f, performance.maxScale, 0.001f)

        val performanceThermal = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.THROTTLED,
            gameMode = AndroidGameMode.PERFORMANCE,
        )
        assertTrue(performanceThermal.enabled)
        assertEquals(WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE, performanceThermal.maxScale, 0.001f)
        assertTrue(performanceThermal.capOptionalPostFx)
    }

    @Test
    fun `resolveQualityPostOptions and WorldRenderer wiring resolve tier-aware HDR precision and full SSAO options`() {
        val unthrottled = FilamentPowerLoadPolicy()
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (preset in GraphicsPreset.entries) {
                val viewQuality = FilamentRenderPolicy.resolveViewQuality(
                    presetLevel = preset.level,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    deviceTier = tier,
                    powerPolicy = unthrottled,
                )
                val profile = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = preset.antiAliasingMode,
                    ssaoQuality = preset.ssaoQuality,
                    ssrEnabled = preset.ssrEnabled,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    postProcessingActive = true,
                    deviceTier = tier,
                    presetLevel = preset.level,
                )
                val resolvedHdr = resolveWorldViewHdrColorBufferQuality(
                    viewQuality = viewQuality,
                    profile = profile,
                    powerPolicy = unthrottled,
                    deviceTier = tier,
                )
                val resolvedSsao = resolveWorldViewSsaoOptions(
                    viewQuality = viewQuality,
                    profile = profile,
                    powerPolicy = unthrottled,
                    deviceTier = tier,
                )

                val expectHighHdr = preset.level >= GraphicsPreset.HIGH.level
                val expectedHdr = if (expectHighHdr) FilamentQualityLevel.HIGH else FilamentQualityLevel.MEDIUM
                assertEquals("${preset.name} on $tier profile HDR", expectedHdr, profile.hdrColorBufferQuality)
                assertEquals("${preset.name} on $tier view HDR", expectedHdr, resolvedHdr)

                val expectHalfResSsao = profile.ssaoEnabled && profile.ssaoResolution < 1.0f
                val expectedUpsampling = if (expectHalfResSsao) FilamentQualityLevel.HIGH else FilamentQualityLevel.LOW
                assertEquals("${preset.name} on $tier profile SSAO upsampling", expectedUpsampling, profile.ssaoUpsampling)
                assertEquals("${preset.name} on $tier view SSAO upsampling", expectedUpsampling, resolvedSsao.upsampling)

                val expectBentNormals = preset.level >= GraphicsPreset.HIGH.level
                assertEquals("${preset.name} on $tier profile bentNormals", expectBentNormals, profile.ssaoBentNormals)
                assertEquals("${preset.name} on $tier view bentNormals", expectBentNormals, resolvedSsao.bentNormals)

                val expectTriplanar = preset.level >= GraphicsPreset.HIGH.level
                assertEquals("${preset.name} on $tier profile terrainTriplanarEnabled", expectTriplanar, profile.terrainTriplanarEnabled)

                val directionalContactShadows = FilamentRenderPolicy.resolveSunContactShadowsEnabled(
                    shadowDetail = preset.shadowDetail,
                    sunShadowsActive = preset.shadowDetail >= 1,
                    deviceTier = tier,
                )
                assertFalse(
                    "${preset.name} on $tier must never enable both directional contact shadows and SSAO SSCT",
                    directionalContactShadows && resolvedSsao.ssctEnabled,
                )
                assertFalse("${preset.name} on $tier profile ssct must stay disabled when directional contact shadows own the pass", profile.ssaoSsctEnabled)
                assertFalse("${preset.name} on $tier view ssct must stay disabled when directional contact shadows own the pass", resolvedSsao.ssctEnabled)
                if (preset.level >= GraphicsPreset.HIGH.level) {
                    assertTrue("${preset.name} on $tier must keep directional contact shadows active", directionalContactShadows)
                } else {
                    assertFalse("${preset.name} on $tier must disable directional contact shadows", directionalContactShadows)
                }

                if (preset.level >= GraphicsPreset.HIGH_ULTRA.level) {
                    // When directional contact shadows are inactive (e.g. shadowDetail < 2), SSCT fallback stays mutually exclusive
                    // and retains conservative mobile defaults to prevent GPU stalls and shadow acne.
                    val fallbackViewQuality = FilamentRenderPolicy.resolveViewQuality(
                        presetLevel = preset.level,
                        dynamicSkyIbl = true,
                        deviceTier = tier,
                        powerPolicy = unthrottled,
                        directionalContactShadowsActive = false,
                    )
                    val fallbackProfile = WorldRenderOptimization.resolveQualityPostOptions(
                        antiAliasingMode = preset.antiAliasingMode,
                        ssaoQuality = preset.ssaoQuality,
                        ssrEnabled = preset.ssrEnabled,
                        dynamicSkyIbl = true,
                        postProcessingActive = true,
                        deviceTier = tier,
                        presetLevel = preset.level,
                        directionalContactShadowsActive = false,
                    )
                    val fallbackSsao = resolveWorldViewSsaoOptions(
                        viewQuality = fallbackViewQuality,
                        profile = fallbackProfile,
                        powerPolicy = unthrottled,
                        deviceTier = tier,
                        directionalContactShadowsActive = false,
                    )
                    assertTrue("${preset.name} on $tier fallback SSCT enabled when directional contact shadows off", fallbackSsao.ssctEnabled)
                    assertEquals(1, fallbackSsao.ssctRayCount)
                    assertEquals(4, fallbackSsao.ssctSampleCount)
                    assertTrue(fallbackSsao.ssctLightConeRad in 0.25f..0.75f)
                    assertTrue(fallbackSsao.ssctShadowDistance in 0.1f..0.3f)
                    assertTrue(fallbackSsao.ssctContactDistanceMax in 0.25f..1.0f)
                    assertTrue(fallbackSsao.ssctIntensity in 0.3f..0.8f)
                    assertTrue(fallbackSsao.ssctDepthBias >= 0.01f)
                    assertTrue(fallbackSsao.ssctDepthSlopeBias >= 0.01f)
                }
            }
        }

        // Constrained tier and all throttle states force MEDIUM HDR and disable upsampling, bent normals, and SSCT.
        val constrainedAndThrottledCases = listOf(
            "CONSTRAINED" to (DeviceTier.CONSTRAINED to FilamentPowerLoadPolicy()),
            "batterySaver" to (DeviceTier.HIGH_END to FilamentPowerLoadPolicy(batterySaverEnabled = true)),
            "gpuOverloaded" to (DeviceTier.HIGH_END to FilamentPowerLoadPolicy(gpuOverloaded = true)),
            "thermalThrottling" to (DeviceTier.HIGH_END to FilamentPowerLoadPolicy(thermalThrottling = true)),
            "conserveMode" to (DeviceTier.STANDARD to FilamentPowerLoadPolicy(conserveMode = true)),
        )
        for ((label, caseConfig) in constrainedAndThrottledCases) {
            val (tier, powerPolicy) = caseConfig
            val viewQuality = FilamentRenderPolicy.resolveViewQuality(
                presetLevel = GraphicsPreset.ULTRA.level,
                dynamicSkyIbl = true,
                deviceTier = tier,
                powerPolicy = powerPolicy,
            )
            val profile = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = GraphicsPreset.ULTRA.antiAliasingMode,
                ssaoQuality = GraphicsPreset.ULTRA.ssaoQuality,
                ssrEnabled = GraphicsPreset.ULTRA.ssrEnabled,
                dynamicSkyIbl = true,
                postProcessingActive = true,
                batterySaverEnabled = powerPolicy.batterySaverEnabled,
                thermalThrottling = powerPolicy.thermalThrottling || powerPolicy.conserveMode,
                deviceTier = tier,
                gpuOverloaded = powerPolicy.gpuOverloaded,
                presetLevel = GraphicsPreset.ULTRA.level,
            )
            val resolvedHdr = resolveWorldViewHdrColorBufferQuality(
                viewQuality = viewQuality,
                profile = profile,
                powerPolicy = powerPolicy,
                deviceTier = tier,
            )
            val resolvedSsao = resolveWorldViewSsaoOptions(
                viewQuality = viewQuality,
                profile = profile,
                powerPolicy = powerPolicy,
                deviceTier = tier,
            )

            assertEquals("$label profile HDR must be MEDIUM", FilamentQualityLevel.MEDIUM, profile.hdrColorBufferQuality)
            assertEquals("$label view HDR must be MEDIUM", FilamentQualityLevel.MEDIUM, resolvedHdr)
            assertFalse("$label profile SSAO must be disabled", profile.ssaoEnabled)
            assertFalse("$label view SSAO must be disabled", resolvedSsao.enabled)
            assertEquals("$label profile upsampling must be LOW", FilamentQualityLevel.LOW, profile.ssaoUpsampling)
            assertEquals("$label view upsampling must be LOW", FilamentQualityLevel.LOW, resolvedSsao.upsampling)
            assertFalse("$label profile bentNormals must be disabled", profile.ssaoBentNormals)
            assertFalse("$label view bentNormals must be disabled", resolvedSsao.bentNormals)
            assertFalse("$label profile ssct must be disabled", profile.ssaoSsctEnabled)
            assertFalse("$label view ssct must be disabled", resolvedSsao.ssctEnabled)
            assertFalse("$label profile terrainTriplanarEnabled must be disabled", profile.terrainTriplanarEnabled)
        }

        // Dirty-tracking equality: identical inputs produce equal profiles/plans, while HDR/SSCT transitions differ.
        val highProfileA = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH.ssaoQuality,
            ssrEnabled = GraphicsPreset.HIGH.ssrEnabled,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.HIGH_END,
            presetLevel = GraphicsPreset.HIGH.level,
        )
        val highProfileB = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH.ssaoQuality,
            ssrEnabled = GraphicsPreset.HIGH.ssrEnabled,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.HIGH_END,
            presetLevel = GraphicsPreset.HIGH.level,
        )
        val highUltraProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH_ULTRA.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH_ULTRA.ssaoQuality,
            ssrEnabled = GraphicsPreset.HIGH_ULTRA.ssrEnabled,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.HIGH_END,
            presetLevel = GraphicsPreset.HIGH_ULTRA.level,
        )
        assertEquals("Steady-state profiles must compare equal to avoid redundant JNI writes", highProfileA, highProfileB)
        assertTrue("HIGH -> HIGH_ULTRA SSCT transition must break equality so dirty tracking re-syncs", highProfileA != highUltraProfile)
    }

    @Test
    fun `resolveQualityPostOptions enables motion vectors with 0_08f feedback for TAA and falls back to 0_12f when unavailable`() {
        val taaSupported = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            motionVectorsSupported = true,
            stereoActive = false,
        )
        assertTrue("TAA with feature level >= 1 and mono view should enable motion vectors", taaSupported.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITH_MOTION_VECTORS,
            taaSupported.taaFeedback,
            1e-4f,
        )

        val taaUnsupportedFeatureLevel = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            motionVectorsSupported = false,
            stereoActive = false,
        )
        assertTrue("TAA itself remains enabled when motion vectors are unsupported", taaUnsupportedFeatureLevel.taaEnabled)
        assertFalse("Feature level < 1 must disable motion vectors", taaUnsupportedFeatureLevel.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            taaUnsupportedFeatureLevel.taaFeedback,
            1e-4f,
        )
        assertTrue(
            "Changing motionVectorsSupported must break profile equality for dirty tracking",
            taaSupported != taaUnsupportedFeatureLevel,
        )

        val taaStereo = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            motionVectorsSupported = true,
            stereoActive = true,
        )
        assertTrue("TAA remains enabled in stereo preview", taaStereo.taaEnabled)
        assertFalse("Stereo mode must disable motion vectors", taaStereo.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            taaStereo.taaFeedback,
            1e-4f,
        )
        assertTrue(
            "Toggling stereoActive must break profile equality for dirty tracking",
            taaSupported != taaStereo,
        )

        val taaNoPost = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = false,
            dynamicSkyIbl = true,
            postProcessingActive = false,
            motionVectorsSupported = true,
            stereoActive = false,
        )
        assertFalse(taaNoPost.taaEnabled)
        assertFalse(taaNoPost.taaMotionVectorsEnabled)
        assertEquals(4, taaNoPost.msaaSampleCount)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            taaNoPost.taaFeedback,
            1e-4f,
        )

        for (mode in listOf(AntiAliasingMode.NONE, AntiAliasingMode.FXAA, AntiAliasingMode.MSAA_4X)) {
            val nonTaa = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = mode,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                postProcessingActive = true,
                motionVectorsSupported = true,
                stereoActive = false,
            )
            assertFalse("$mode must keep motion vectors disabled", nonTaa.taaMotionVectorsEnabled)
            assertEquals(
                WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
                nonTaa.taaFeedback,
                1e-4f,
            )
        }

        val throttledProfiles = listOf(
            "batterySaver" to WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                batterySaverEnabled = true,
                motionVectorsSupported = true,
            ),
            "thermalThrottling" to WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                thermalThrottling = true,
                motionVectorsSupported = true,
            ),
            "gpuOverloaded" to WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                gpuOverloaded = true,
                motionVectorsSupported = true,
            ),
            "CONSTRAINED" to WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                deviceTier = DeviceTier.CONSTRAINED,
                motionVectorsSupported = true,
            ),
        )
        for ((label, profile) in throttledProfiles) {
            assertFalse("$label must disable TAA", profile.taaEnabled)
            assertFalse("$label must disable motion vectors", profile.taaMotionVectorsEnabled)
            assertEquals(
                WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
                profile.taaFeedback,
                1e-4f,
            )
        }
    }

    @Test
    fun `resolveSsctLightDirection negates and normalizes active sun and moon vectors`() {
        val overhead = resolveSsctLightDirection(floatArrayOf(0f, 0f, 1f))
        assertEquals(0f, overhead[0], 1e-6f)
        assertEquals(0f, overhead[1], 1e-6f)
        assertEquals(-1f, overhead[2], 1e-6f)

        val scaledSun = resolveSsctLightDirection(floatArrayOf(3f, 4f, 0f))
        assertEquals(-0.6f, scaledSun[0], 1e-5f)
        assertEquals(-0.8f, scaledSun[1], 1e-5f)
        assertEquals(0f, scaledSun[2], 1e-5f)
        val scaledLen = kotlin.math.sqrt(
            scaledSun[0] * scaledSun[0] + scaledSun[1] * scaledSun[1] + scaledSun[2] * scaledSun[2],
        )
        assertEquals(1f, scaledLen, 1e-5f)

        val angledMoon = resolveSsctLightDirection(floatArrayOf(-0.4f, 0.3f, 0.85f))
        val expectedLen = kotlin.math.sqrt(0.4 * 0.4 + 0.3 * 0.3 + 0.85 * 0.85).toFloat()
        assertEquals(0.4f / expectedLen, angledMoon[0], 1e-5f)
        assertEquals(-0.3f / expectedLen, angledMoon[1], 1e-5f)
        assertEquals(-0.85f / expectedLen, angledMoon[2], 1e-5f)
    }

    @Test
    fun `resolveSsctLightDirection falls back to downward Z for degenerate vectors`() {
        val degenerateInputs = listOf(
            "empty" to floatArrayOf(),
            "short" to floatArrayOf(1f, 0f),
            "zero" to floatArrayOf(0f, 0f, 0f),
            "near-zero" to floatArrayOf(1e-8f, -1e-8f, 1e-8f),
            "NaN" to floatArrayOf(Float.NaN, 0f, 1f),
            "positive-infinity" to floatArrayOf(Float.POSITIVE_INFINITY, 0f, 1f),
            "negative-infinity" to floatArrayOf(0f, Float.NEGATIVE_INFINITY, 1f),
        )
        for ((label, input) in degenerateInputs) {
            val resolved = resolveSsctLightDirection(input)
            assertEquals("$label fallback X", 0f, resolved[0], 1e-6f)
            assertEquals("$label fallback Y", 0f, resolved[1], 1e-6f)
            assertEquals("$label fallback Z", -1f, resolved[2], 1e-6f)
        }
    }

    @Test
    fun `shouldUpdateSsctLightDirection applies hysteresis around 0_999 dot threshold`() {
        val base = floatArrayOf(0f, 0f, -1f)

        assertTrue("Null applied vector must trigger update", shouldUpdateSsctLightDirection(null, base))
        assertTrue("Short applied vector must trigger update", shouldUpdateSsctLightDirection(floatArrayOf(0f, 0f), base))
        assertTrue("Short candidate vector must trigger update", shouldUpdateSsctLightDirection(base, floatArrayOf(0f, 0f)))
        assertTrue("Non-finite vector must trigger update", shouldUpdateSsctLightDirection(base, floatArrayOf(Float.NaN, 0f, -1f)))

        assertFalse("Identical unit vector must not trigger update", shouldUpdateSsctLightDirection(base, floatArrayOf(0f, 0f, -1f)))

        // ~1 degree tilt: cos(1 deg) ~= 0.99985 >= 0.999 -> skip update.
        val smallAngleRad = Math.toRadians(1.0)
        val smallDrift = floatArrayOf(
            kotlin.math.sin(smallAngleRad).toFloat(),
            0f,
            -kotlin.math.cos(smallAngleRad).toFloat(),
        )
        assertFalse(
            "Small 1-degree drift above 0.999 dot threshold must not trigger update",
            shouldUpdateSsctLightDirection(base, smallDrift),
        )

        // ~3 degree tilt: cos(3 deg) ~= 0.99863 < 0.999 -> trigger update.
        val largeAngleRad = Math.toRadians(3.0)
        val largeDrift = floatArrayOf(
            kotlin.math.sin(largeAngleRad).toFloat(),
            0f,
            -kotlin.math.cos(largeAngleRad).toFloat(),
        )
        assertTrue(
            "3-degree movement below 0.999 dot threshold must trigger update",
            shouldUpdateSsctLightDirection(base, largeDrift),
        )

        // Opposite hemisphere flip (e.g. sun setting and moon rising) must trigger update.
        val opposite = floatArrayOf(0f, 0f, 1f)
        assertTrue(
            "Sun-to-moon direction flip must trigger update",
            shouldUpdateSsctLightDirection(base, opposite),
        )
    }

    @Test
    fun `isBlendShaderPath recognizes prim_blend_highlight alongside standard blend shaders`() {
        assertTrue(WorldRenderOptimization.isBlendShaderPath("prim_blend"))
        assertTrue(WorldRenderOptimization.isBlendShaderPath("prim_lit_blend"))
        assertTrue(WorldRenderOptimization.isBlendShaderPath("prim_blend_highlight"))

        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim_lit"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim_lit_mask"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim_mask"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("prim_mirror"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("hidden"))
        assertFalse(WorldRenderOptimization.isBlendShaderPath("hidden_water_prim"))
    }

    @Test
    fun `shouldRebindForBlendTierChange skips prim_blend_highlight on allowLitBlend transitions`() {
        assertFalse(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = false,
                appliedShaderPath = "prim_blend_highlight",
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = false,
                allowLitBlend = true,
                appliedShaderPath = "prim_blend_highlight",
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = false,
                appliedShaderPath = "prim_lit_blend",
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = false,
                allowLitBlend = true,
                appliedShaderPath = "prim_blend",
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedShaderPath = "prim_lit_blend",
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = true,
                allowLitBlend = false,
                appliedShaderPath = "prim_lit",
            ),
        )
    }

    @Test
    fun `shouldHighlightTransparentFace unifies eligibility across opaque, masked, NONE, PBR blend, and hidden faces`() {
        // Highlight disabled, HUD, and mirror probes never highlight.
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = false,
                faceAlpha = 0.5f,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                hud = true,
                faceAlpha = 0.5f,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                isMirror = true,
                faceAlpha = 0.5f,
            ),
        )

        // Plain opaque prim does not highlight.
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = false,
            ),
        )

        // Alpha-masked foliage (glTF PBR MASK and legacy MASK) with alpha-channel texture does not highlight when lit.
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                pbrAlphaMode = AlphaMode.MASK,
                fullbright = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                legacyAlphaMode = LegacyAlphaMode.MASK,
                fullbright = false,
            ),
        )
        // Fullbright MASK routes to UNLIT_MASK (prim_mask) in Filament, so it does not highlight.
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                pbrAlphaMode = AlphaMode.MASK,
                fullbright = true,
            ),
        )

        // AlphaMode.OPAQUE and LegacyAlphaMode.NONE / EMISSIVE ignore texture alpha and do not highlight.
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                pbrAlphaMode = AlphaMode.OPAQUE,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                legacyAlphaMode = LegacyAlphaMode.NONE,
            ),
        )
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                legacyAlphaMode = LegacyAlphaMode.EMISSIVE,
            ),
        )

        // Clear-alpha BoM skin stays opaque and does not highlight.
        assertFalse(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                isBom = true,
                textureHasAlpha = true,
                textureFullyTransparent = true,
            ),
        )

        // Blended PBR glass with faceAlpha == 1f and no texture alpha still highlights consistently.
        assertTrue(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = false,
                pbrAlphaMode = AlphaMode.BLEND,
            ),
        )

        // Translucent faceAlpha < 0.99f, alpha-bearing prim texture, and hidden faces all highlight.
        assertTrue(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 0.5f,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                isInvisibleTexture = true,
                faceAlpha = 1.0f,
            ),
        )
        assertTrue(
            WorldRenderOptimization.shouldHighlightTransparentFace(
                highlightTransparent = true,
                faceAlpha = 1.0f,
                textureHasAlpha = true,
                textureFullyTransparent = true,
            ),
        )
    }

    @Test
    fun `resolveEntityBlendRenderState assigns transparent priority and water caster masks across highlight toggles`() {
        // Hidden-only or translucent-only entity with Highlight Transparent enabled.
        val highlightedAll = WorldRenderOptimization.resolveEntityBlendRenderState(
            shaderPaths = arrayOf("prim_blend_highlight", "prim_blend_highlight"),
            isMirror = false,
        )
        assertTrue(highlightedAll.hasBlend)
        assertTrue(highlightedAll.allBlend)
        assertEquals(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES, highlightedAll.priority)
        assertEquals(WaterRenderLayers.NON_CASTER_LAYER_VALUES, highlightedAll.waterLayerMaskValues)

        // Disabling Highlight Transparent on a hidden-only entity restores opaque priority and caster mask.
        val hiddenDisabled = WorldRenderOptimization.resolveEntityBlendRenderState(
            shaderPaths = arrayOf("hidden", "hidden"),
            isMirror = false,
        )
        assertFalse(hiddenDisabled.hasBlend)
        assertFalse(hiddenDisabled.allBlend)
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, hiddenDisabled.priority)
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, hiddenDisabled.waterLayerMaskValues)

        // Mixed opaque + highlighted entity uses transparent priority but remains a water caster.
        val mixed = WorldRenderOptimization.resolveEntityBlendRenderState(
            shaderPaths = arrayOf("prim_lit", "prim_blend_highlight"),
            isMirror = false,
        )
        assertTrue(mixed.hasBlend)
        assertFalse(mixed.allBlend)
        assertEquals(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES, mixed.priority)
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, mixed.waterLayerMaskValues)

        // Mirror reflection probes preserve their dedicated mirror layer ownership.
        val mirror = WorldRenderOptimization.resolveEntityBlendRenderState(
            shaderPaths = arrayOf("prim_blend_highlight"),
            isMirror = true,
        )
        assertTrue(mirror.hasBlend)
        assertTrue(mirror.allBlend)
        assertEquals(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES, mirror.priority)
        assertNull(mirror.waterLayerMaskValues)

        // Empty shader paths default to opaque world priority and caster layer.
        val empty = WorldRenderOptimization.resolveEntityBlendRenderState(
            shaderPaths = emptyArray(),
            isMirror = false,
        )
        assertFalse(empty.hasBlend)
        assertFalse(empty.allBlend)
        assertEquals(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD, empty.priority)
        assertEquals(WaterRenderLayers.CASTER_LAYER_VALUES, empty.waterLayerMaskValues)
    }

    @Test
    fun `live maxTextureDimension preserves LOW for customized 256px snapshots and matches HIGH through ULTRA at 1024px`() {
        val lowExact = GraphicsPreset.LOW.toSnapshot()
        assertEquals(GraphicsPreset.LOW, WorldRenderOptimization.matchingPreset(lowExact))
        assertEquals(GraphicsPreset.LOW.level, WorldRenderOptimization.nearestPresetLevel(lowExact))
        assertNull(
            "Omitting 256px maxTextureDimension (falling back to 512px) breaks exact LOW match",
            WorldRenderOptimization.matchingPreset(
                lowExact.copy(maxTextureDimension = WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION),
            ),
        )

        val customizedLow256 = lowExact.copy(
            drawDistanceMeters = 80f,
            maxDrawnObjects = 550,
            dynamicSkyIbl = true,
        )
        assertNull(WorldRenderOptimization.matchingPreset(customizedLow256))
        assertEquals(
            GraphicsPreset.LOW.level,
            WorldRenderOptimization.nearestPresetLevel(customizedLow256),
        )
        assertEquals(
            "Defaulting to 512px biases the same customized LOW snapshot toward LOW_MID",
            GraphicsPreset.LOW_MID.level,
            WorldRenderOptimization.nearestPresetLevel(
                customizedLow256.copy(maxTextureDimension = WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION),
            ),
        )

        for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
            val snapshot1024 = preset.toSnapshot()
            assertEquals(1024, snapshot1024.maxTextureDimension)
            assertEquals(preset, WorldRenderOptimization.matchingPreset(snapshot1024))
            assertEquals(preset.level, WorldRenderOptimization.nearestPresetLevel(snapshot1024))
            assertNull(
                "${preset.name} must not exact-match when maxTextureDimension falls back to 512px",
                WorldRenderOptimization.matchingPreset(
                    snapshot1024.copy(maxTextureDimension = WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION),
                ),
            )
        }
    }

    @Test
    fun `resolveWorldViewAntiAliasing propagates motion vectors and feedback and clamps them when throttled`() {
        val unthrottledTaa = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            motionVectorsSupported = true,
            stereoActive = false,
        )
        val resolvedSupported = resolveWorldViewAntiAliasing(
            profile = unthrottledTaa,
            powerPolicy = FilamentPowerLoadPolicy(),
            deviceTier = DeviceTier.HIGH_END,
        )
        assertTrue(resolvedSupported.taaEnabled)
        assertTrue(resolvedSupported.taaMotionVectorsEnabled)
        assertFalse(resolvedSupported.fxaaEnabled)
        assertFalse(resolvedSupported.msaaEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITH_MOTION_VECTORS,
            resolvedSupported.taaFeedback,
            1e-4f,
        )

        val fallbackProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            motionVectorsSupported = false,
            stereoActive = false,
        )
        val resolvedFallback = resolveWorldViewAntiAliasing(
            profile = fallbackProfile,
            powerPolicy = FilamentPowerLoadPolicy(),
            deviceTier = DeviceTier.HIGH_END,
        )
        assertTrue(resolvedFallback.taaEnabled)
        assertFalse(resolvedFallback.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            resolvedFallback.taaFeedback,
            1e-4f,
        )

        val clampedByPower = resolveWorldViewAntiAliasing(
            profile = unthrottledTaa,
            powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
            deviceTier = DeviceTier.HIGH_END,
        )
        assertFalse(clampedByPower.taaEnabled)
        assertFalse(clampedByPower.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            clampedByPower.taaFeedback,
            1e-4f,
        )

        val clampedByTier = resolveWorldViewAntiAliasing(
            profile = unthrottledTaa,
            powerPolicy = FilamentPowerLoadPolicy(),
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertFalse(clampedByTier.taaEnabled)
        assertFalse(clampedByTier.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            clampedByTier.taaFeedback,
            1e-4f,
        )
    }

    @Test
    fun `unified live-cap snapshot keeps SharedEffectsBudgetResolver, resolveAnisotropyLevel, and FilamentRenderPolicy aligned`() {
        val fullGovernorBudget = AdaptiveFrameGovernor().currentSnapshot

        val customizedLow256 = GraphicsPreset.LOW.toSnapshot().copy(
            drawDistanceMeters = 80f,
            maxDrawnObjects = 550,
            dynamicSkyIbl = true,
        )
        val resolvedLowPreset = GraphicsPreset.byLevel(WorldRenderOptimization.nearestPresetLevel(customizedLow256))
        assertEquals(GraphicsPreset.LOW, resolvedLowPreset)

        val lowEffects = SharedEffectsBudgetResolver.resolve(
            preset = resolvedLowPreset,
            deviceTier = DeviceTier.STANDARD,
            drawDistanceMeters = customizedLow256.drawDistanceMeters,
            governorBudget = fullGovernorBudget,
        )
        assertEquals(GraphicsPreset.LOW.maxFilamentLocalLights, lowEffects.maxFilamentLocalLights)
        assertEquals(GraphicsPreset.LOW.maxGlesLocalLights, lowEffects.maxGlesLocalLights)
        assertEquals(GraphicsPreset.LOW.maxParticles, lowEffects.maxParticles)
        assertEquals(GraphicsPreset.LOW.maxWeatherDrops, lowEffects.maxWeatherDrops)

        val lowAnisotropy = WorldRenderOptimization.resolveAnisotropyLevel(resolvedLowPreset)
        assertEquals(0f, lowAnisotropy, 0.001f)

        val lowViewQuality = FilamentRenderPolicy.resolveViewQuality(
            presetLevel = resolvedLowPreset.level,
            dynamicSkyIbl = customizedLow256.dynamicSkyIbl,
            deviceTier = DeviceTier.STANDARD,
        )
        assertFalse(lowViewQuality.ssaoEnabled)
        assertEquals(0f, lowViewQuality.ssaoIntensity, 0.001f)

        for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
            val snap = preset.toSnapshot()
            val resolvedPreset = GraphicsPreset.byLevel(WorldRenderOptimization.nearestPresetLevel(snap))
            assertEquals(preset, resolvedPreset)

            val effects = SharedEffectsBudgetResolver.resolve(
                preset = resolvedPreset,
                deviceTier = DeviceTier.HIGH_END,
                drawDistanceMeters = snap.drawDistanceMeters,
                governorBudget = fullGovernorBudget,
            )
            assertEquals(preset.maxFilamentLocalLights, effects.maxFilamentLocalLights)
            assertEquals(preset.maxGlesLocalLights, effects.maxGlesLocalLights)
            assertEquals(preset.maxParticles, effects.maxParticles)
            assertEquals(preset.maxWeatherDrops, effects.maxWeatherDrops)

            assertEquals(8f, WorldRenderOptimization.resolveAnisotropyLevel(resolvedPreset), 0.001f)

            val viewQuality = FilamentRenderPolicy.resolveViewQuality(
                presetLevel = resolvedPreset.level,
                dynamicSkyIbl = snap.dynamicSkyIbl,
                deviceTier = DeviceTier.HIGH_END,
            )
            assertTrue("${preset.name} should enable SSR", viewQuality.ssrEnabled)
            assertTrue("${preset.name} should enable SSAO bent normals", viewQuality.ssaoBentNormals)
            assertFalse(
                "${preset.name} should disable redundant SSAO SSCT when directional contact shadows own the sun pass",
                viewQuality.ssaoSsctEnabled,
            )
        }
    }

    @Test
    fun `evaluateEarlyRefreshFaceGuard handles Highlight Transparent toggles across face types`() {
        // 1. staticHidden face: toggling Highlight Transparent on and off breaks early-exit equality.
        val staticHiddenOn = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = true,
            staticHidden = true,
            faceAlpha = 0f,
            appliedShaderPath = "hidden",
            appliedHighlightTransparent = false,
            appliedLitBlendAllowed = true,
            allowLitBlend = true,
        )
        assertTrue(staticHiddenOn.wantEarlyHighlight)
        assertFalse(staticHiddenOn.blendTierChanged)

        val staticHiddenOff = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = false,
            staticHidden = true,
            faceAlpha = 0f,
            appliedShaderPath = "prim_blend_highlight",
            appliedHighlightTransparent = true,
            appliedLitBlendAllowed = true,
            allowLitBlend = true,
        )
        assertFalse(staticHiddenOff.wantEarlyHighlight)
        assertFalse(staticHiddenOff.blendTierChanged)

        // 2. Semi-transparent non-staticHidden face (0.01 < alpha < 0.99): toggling on forces rebind.
        val semiTransparentOn = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = true,
            staticHidden = false,
            faceAlpha = 0.5f,
            appliedShaderPath = "prim_lit_blend",
            appliedHighlightTransparent = false,
            appliedLitBlendAllowed = true,
            allowLitBlend = true,
        )
        assertTrue(semiTransparentOn.wantEarlyHighlight)
        assertFalse(semiTransparentOn.blendTierChanged)

        val semiTransparentOff = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = false,
            staticHidden = false,
            faceAlpha = 0.5f,
            appliedShaderPath = "prim_blend_highlight",
            appliedHighlightTransparent = true,
            appliedLitBlendAllowed = true,
            allowLitBlend = true,
        )
        assertFalse(semiTransparentOff.wantEarlyHighlight)
        assertFalse(semiTransparentOff.blendTierChanged)

        // 3. Blended face with full face alpha (e.g. alpha-textured BoM hair / eyelashes / PBR BLEND).
        for (blendPath in listOf("prim_blend", "prim_lit_blend")) {
            val blendedOn = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = true,
                staticHidden = false,
                faceAlpha = 1f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
            )
            assertTrue("Expected highlight for $blendPath", blendedOn.wantEarlyHighlight)
            assertFalse(blendedOn.blendTierChanged)
        }

        // 4. Already-highlighted face (shader path is "prim_blend_highlight", faceAlpha == 1f):
        //    stays on the fast path while Highlight Transparent stays on, and rebinds when turned off.
        val highlightedSteady = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = true,
            staticHidden = false,
            faceAlpha = 1f,
            appliedShaderPath = "prim_blend_highlight",
            appliedHighlightTransparent = true,
            appliedLitBlendAllowed = true,
            allowLitBlend = true,
        )
        assertTrue(highlightedSteady.wantEarlyHighlight)
        assertFalse(highlightedSteady.blendTierChanged)

        val highlightedTurnedOff = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = false,
            staticHidden = false,
            faceAlpha = 1f,
            appliedShaderPath = "prim_blend_highlight",
            appliedHighlightTransparent = true,
            appliedLitBlendAllowed = true,
            allowLitBlend = true,
        )
        assertFalse(highlightedTurnedOff.wantEarlyHighlight)
        assertFalse(highlightedTurnedOff.blendTierChanged)

        // 5. Opaque face stays on the fast path whether Highlight Transparent is on or off.
        for (opaquePath in listOf("prim_lit", "prim", "prim_lit_mask")) {
            for (highlight in listOf(false, true)) {
                val opaqueGuard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                    highlightTransparent = highlight,
                    staticHidden = false,
                    faceAlpha = 1f,
                    appliedShaderPath = opaquePath,
                    appliedHighlightTransparent = false,
                    appliedLitBlendAllowed = true,
                    allowLitBlend = true,
                )
                assertFalse("Opaque $opaquePath should not highlight when highlight=$highlight", opaqueGuard.wantEarlyHighlight)
                assertFalse(opaqueGuard.blendTierChanged)
            }
        }
    }

    @Test
    fun `evaluateEarlyRefreshFaceGuard detects allowLitBlend tier changes on blended faces only`() {
        // Blended faces must bypass the early exit when allowLitBlend flips in either direction.
        for (blendPath in listOf("prim_lit_blend", "prim_blend")) {
            val downTier = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = true,
                allowLitBlend = false,
            )
            assertFalse(downTier.wantEarlyHighlight)
            assertTrue("Expected blendTierChanged on $blendPath when allowLitBlend true -> false", downTier.blendTierChanged)

            val upTier = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = false,
                allowLitBlend = true,
            )
            assertFalse(upTier.wantEarlyHighlight)
            assertTrue("Expected blendTierChanged on $blendPath when allowLitBlend false -> true", upTier.blendTierChanged)

            val steadyTier = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = false,
                allowLitBlend = false,
            )
            assertFalse(steadyTier.wantEarlyHighlight)
            assertFalse("Expected no blendTierChanged on $blendPath when allowLitBlend unchanged", steadyTier.blendTierChanged)
        }

        // Opaque and already-highlighted faces do not report blendTierChanged when allowLitBlend flips.
        for (nonBlendPath in listOf("prim_lit", "prim", "prim_lit_mask", "prim_blend_highlight", "hidden")) {
            val guard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = nonBlendPath == "prim_blend_highlight",
                staticHidden = nonBlendPath == "hidden",
                faceAlpha = 1f,
                appliedShaderPath = nonBlendPath,
                appliedHighlightTransparent = nonBlendPath == "prim_blend_highlight",
                appliedLitBlendAllowed = true,
                allowLitBlend = false,
            )
            assertFalse("Non-blend $nonBlendPath should not trigger blendTierChanged", guard.blendTierChanged)
        }
    }

    @Test
    fun `evaluateEarlyRefreshFaceGuard detects allowTwoPassBlend-only transitions on non-highlight blend faces`() {
        for (blendPath in listOf("prim_lit_blend_2pass", "prim_blend_2pass", "prim_lit_blend", "prim_blend")) {
            val downTwoPass = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedTwoPassBlendAllowed = true,
                allowTwoPassBlend = false,
            )
            assertFalse(downTwoPass.wantEarlyHighlight)
            assertTrue("Expected blendTierChanged on $blendPath when allowTwoPassBlend true -> false", downTwoPass.blendTierChanged)

            val upTwoPass = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedTwoPassBlendAllowed = false,
                allowTwoPassBlend = true,
            )
            assertFalse(upTwoPass.wantEarlyHighlight)
            assertTrue("Expected blendTierChanged on $blendPath when allowTwoPassBlend false -> true", upTwoPass.blendTierChanged)

            val steadyTwoPass = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = blendPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedTwoPassBlendAllowed = false,
                allowTwoPassBlend = false,
            )
            assertFalse(steadyTwoPass.wantEarlyHighlight)
            assertFalse("Expected no blendTierChanged on $blendPath when allowTwoPassBlend unchanged", steadyTwoPass.blendTierChanged)
        }

        for (skippedPath in listOf("prim_lit", "prim", "prim_lit_mask", "prim_blend_highlight", "hidden")) {
            val guard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = skippedPath == "prim_blend_highlight",
                staticHidden = skippedPath == "hidden",
                faceAlpha = 1f,
                appliedShaderPath = skippedPath,
                appliedHighlightTransparent = skippedPath == "prim_blend_highlight",
                appliedLitBlendAllowed = true,
                allowLitBlend = true,
                appliedTwoPassBlendAllowed = true,
                allowTwoPassBlend = false,
            )
            assertFalse("Skipped path $skippedPath should not trigger blendTierChanged on allowTwoPassBlend change", guard.blendTierChanged)
        }
    }

    @Test
    fun `resolveQualityPostOptions and resolveWorldViewAntiAliasing propagate shared TAA quality policy with FSR mutual exclusion and equality guard`() {
        // HIGH (4): preventFlickering + AABB_VARIANCE + calibrated varianceGamma, depthDisocclusion off.
        val highProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            presetLevel = GraphicsPreset.HIGH.level,
            deviceTier = DeviceTier.STANDARD,
        )
        val highAa = resolveWorldViewAntiAliasing(highProfile, deviceTier = DeviceTier.STANDARD)
        assertTrue(highAa.taaEnabled)
        assertTrue(highAa.taaPreventFlickering)
        assertEquals(FilamentTaaBoxType.AABB_VARIANCE, highAa.taaBoxType)
        assertEquals(FilamentRenderPolicy.HIGH_TAA_VARIANCE_GAMMA, highAa.taaVarianceGamma, 1e-4f)
        assertFalse(highAa.taaDepthDisocclusion)
        assertEquals(FilamentRenderPolicy.TAA_NATIVE_SHARPNESS, highAa.taaSharpness, 1e-4f)

        // HIGH_ULTRA (5) and ULTRA (6): depthDisocclusion enabled on non-constrained tiers.
        for (preset in listOf(GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
            val profile = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                presetLevel = preset.level,
                deviceTier = DeviceTier.HIGH_END,
            )
            val resolved = resolveWorldViewAntiAliasing(profile, deviceTier = DeviceTier.HIGH_END)
            assertTrue("${preset.name} must enable preventFlickering", resolved.taaPreventFlickering)
            assertEquals(FilamentTaaBoxType.AABB_VARIANCE, resolved.taaBoxType)
            assertTrue("${preset.name} must enable depthDisocclusion", resolved.taaDepthDisocclusion)
            assertTrue(
                "${preset.name} varianceGamma must stay in [0.6, 1.25]",
                resolved.taaVarianceGamma in FilamentRenderPolicy.MIN_TAA_VARIANCE_GAMMA..FilamentRenderPolicy.MAX_TAA_VARIANCE_GAMMA,
            )
            assertEquals(FilamentRenderPolicy.TAA_NATIVE_SHARPNESS, resolved.taaSharpness, 1e-4f)
        }

        // Dynamic resolution without FSR 1.0 enables 1.25f TAA upscaling and upscaling sharpness.
        val taaUpscaleProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            dynamicResolutionActive = true,
            fsrUpscalingActive = false,
            presetLevel = GraphicsPreset.ULTRA.level,
            deviceTier = DeviceTier.HIGH_END,
        )
        val taaUpscaleAa = resolveWorldViewAntiAliasing(taaUpscaleProfile, deviceTier = DeviceTier.HIGH_END)
        assertEquals(WorldRenderOptimization.DEFAULT_TAA_UPSCALING_FACTOR, taaUpscaleAa.taaUpscalingFactor, 1e-4f)
        assertEquals(FilamentRenderPolicy.TAA_UPSCALING_SHARPNESS, taaUpscaleAa.taaSharpness, 1e-4f)

        // FSR 1.0 active: TAA sharpness MUST be 0.0f so it never double-sharpens with DynamicResolutionOptions.sharpness.
        val fsrProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            dynamicResolutionActive = true,
            fsrUpscalingActive = true,
            presetLevel = GraphicsPreset.ULTRA.level,
            deviceTier = DeviceTier.HIGH_END,
        )
        val fsrAa = resolveWorldViewAntiAliasing(fsrProfile, deviceTier = DeviceTier.HIGH_END)
        assertEquals(WorldRenderOptimization.DISABLED_TAA_UPSCALING_FACTOR, fsrAa.taaUpscalingFactor, 1e-4f)
        assertEquals(0.0f, fsrAa.taaSharpness, 1e-4f)
        assertTrue(fsrAa.taaPreventFlickering)
        assertTrue(fsrAa.taaDepthDisocclusion)

        // Unrelated SSAO, SSR, or bloom changes keep the resolved TAA plan identical (zero redundant TAA writes).
        val bloomOrSsaoChangedProfile = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.LOW,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            bloomEnabled = true,
            presetLevel = GraphicsPreset.HIGH.level,
            deviceTier = DeviceTier.STANDARD,
        )
        val bloomOrSsaoChangedAa = resolveWorldViewAntiAliasing(bloomOrSsaoChangedProfile, deviceTier = DeviceTier.STANDARD)
        assertFalse(
            "SSAO/SSR/bloom changes must not trigger view.temporalAntiAliasingOptions re-application",
            FilamentRenderPolicy.shouldUpdateTaaOptions(highAa.taaPlan, bloomOrSsaoChangedAa.taaPlan),
        )

        // Throttling or CONSTRAINED tier clamps resolved TAA plan back to DISABLED.
        val throttledAa = resolveWorldViewAntiAliasing(
            profile = taaUpscaleProfile,
            powerPolicy = FilamentPowerLoadPolicy(thermalThrottling = true),
            deviceTier = DeviceTier.HIGH_END,
        )
        assertEquals(FilamentTaaQualityPlan.DISABLED, throttledAa.taaPlan)

        val constrainedAa = resolveWorldViewAntiAliasing(
            profile = taaUpscaleProfile,
            powerPolicy = FilamentPowerLoadPolicy(),
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(FilamentTaaQualityPlan.DISABLED, constrainedAa.taaPlan)
    }

    @Test
    fun `fxaaSupported false disables FXAA without affecting TAA or MSAA resolution`() {
        // Publish #645: software OpenGL ES renderers must resolve FXAA off so the
        // view falls back to AntiAliasing.NONE instead of aborting in Filament.
        val unsupported = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.OFF,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            fxaaSupported = false,
        )
        assertFalse(unsupported.fxaaEnabled)
        assertFalse(unsupported.taaEnabled)
        assertEquals(1, unsupported.msaaSampleCount)

        val supported = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.OFF,
            ssrEnabled = false,
            dynamicSkyIbl = false,
        )
        assertTrue(supported.fxaaEnabled)

        val taaUnsupportedFxaa = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = false,
            dynamicSkyIbl = false,
            fxaaSupported = false,
        )
        assertFalse(taaUnsupportedFxaa.fxaaEnabled)
        assertTrue(taaUnsupportedFxaa.taaEnabled)
    }

    @Test
    fun `postProcessingSupported false disables post stage dynamic resolution and final-blit triggers`() {
        // Publish #646: Filament's blitLow post-processing program aborts on
        // software OpenGL ES renderers exactly like FXAA did in Publish #645, so
        // the whole post stage must resolve off there: no FXAA/TAA/MSAA/SSAO/SSR,
        // no guard band, no dynamic-resolution upscaling, and the main view must
        // not enable post-processing even for the linear-to-sRGB encode.
        val unsupported = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            bloomEnabled = true,
            postProcessingSupported = false,
        )
        assertFalse(unsupported.fxaaEnabled)
        assertFalse(unsupported.taaEnabled)
        assertEquals(1, unsupported.msaaSampleCount)
        assertFalse(unsupported.ssaoEnabled)
        assertFalse(unsupported.ssrEnabled)
        assertFalse(unsupported.guardBandEnabled)
        assertFalse(unsupported.requiresPostProcessing)

        val msaaUnsupported = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.MSAA_4X,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingSupported = false,
        )
        assertEquals(1, msaaUnsupported.msaaSampleCount)

        assertFalse(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = true,
                colorGradingActive = true,
                dofEnabled = true,
                taaOrSsrRequired = true,
                filamentViewRequiresPostProcessing = true,
                linearOutputRequiresSrgbEncode = true,
                postProcessingSupported = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = false,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = false,
                filamentViewRequiresPostProcessing = false,
                linearOutputRequiresSrgbEncode = true,
            ),
        )

        // Dynamic resolution stays off at native scale even when PiP, thermal,
        // battery, tier-forced, and governor scaling would otherwise engage it.
        val resolution = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = true,
            pictureInPictureMode = true,
            thermalTier = ThermalHeadroomTier.THROTTLED,
            governorMaxScale = 0.72f,
            governorMinScale = 0.50f,
            deviceTier = DeviceTier.CONSTRAINED,
            dynamicResolutionSupported = false,
        )
        assertFalse(resolution.enabled)
        assertEquals(1.0f, resolution.minScale, 0.001f)
        assertEquals(1.0f, resolution.maxScale, 0.001f)
        assertFalse(resolution.highQualityUpscaling)
    }

    @Test
    fun `unsupported software OpenGL ES gates off static instancing`() {
        val opaqueFace = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val opaquePrim = SimObject(localId = 101L, pcode = PCode.PRIM, textures = TextureEntry(opaqueFace, emptyMap()))

        // Real hardware GPUs / Vulkan keep static instancing enabled.
        assertTrue(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = opaquePrim,
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
                staticInstancingSupported = true,
            ),
        )

        // Software OpenGL ES (e.g. SwiftShader 4.0.0.1 with GL_MAX_VERTEX_UNIFORM_VECTORS = 256)
        // disables static instancing so CONFIG_MAX_INSTANCES uniform arrays are never linked.
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = opaquePrim,
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
                staticInstancingSupported = false,
            ),
        )
    }

    @Test
    fun `resolveQualityPostOptions scales SSR ray parameters by preset and device tier in parity with FilamentRenderPolicy`() {
        // Exact parity with FilamentRenderPolicy.resolveViewQuality across all presets and active tiers.
        for (deviceTier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (preset in GraphicsPreset.entries) {
                val viewQuality = FilamentRenderPolicy.resolveViewQuality(
                    presetLevel = preset.level,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    deviceTier = deviceTier,
                )
                val postProfile = WorldRenderOptimization.resolveQualityPostOptions(
                    antiAliasingMode = preset.antiAliasingMode,
                    ssaoQuality = preset.ssaoQuality,
                    ssrEnabled = preset.ssrEnabled,
                    dynamicSkyIbl = preset.dynamicSkyIbl,
                    deviceTier = deviceTier,
                    presetLevel = preset.level,
                )
                assertEquals("${preset.name} on $deviceTier ssrEnabled", viewQuality.ssrEnabled, postProfile.ssrEnabled)
                assertEquals("${preset.name} on $deviceTier ssrThickness", viewQuality.ssrThickness, postProfile.ssrThickness, 1e-4f)
                assertEquals("${preset.name} on $deviceTier ssrBias", viewQuality.ssrBias, postProfile.ssrBias, 1e-4f)
                assertEquals("${preset.name} on $deviceTier ssrMaxDistance", viewQuality.ssrMaxDistance, postProfile.ssrMaxDistance, 1e-4f)
                assertEquals("${preset.name} on $deviceTier ssrStride", viewQuality.ssrStride, postProfile.ssrStride, 1e-4f)
            }
        }

        // Monotonic maxDistance growth across HIGH -> HIGH_ULTRA -> ULTRA and DeviceTier caps.
        val highStd = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH.ssaoQuality,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.STANDARD,
            presetLevel = GraphicsPreset.HIGH.level,
        )
        val highUltraStd = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH_ULTRA.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH_ULTRA.ssaoQuality,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.STANDARD,
            presetLevel = GraphicsPreset.HIGH_ULTRA.level,
        )
        val ultraStd = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.ULTRA.antiAliasingMode,
            ssaoQuality = GraphicsPreset.ULTRA.ssaoQuality,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.STANDARD,
            presetLevel = GraphicsPreset.ULTRA.level,
        )
        val highUltraHi = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.HIGH_ULTRA.antiAliasingMode,
            ssaoQuality = GraphicsPreset.HIGH_ULTRA.ssaoQuality,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.HIGH_END,
            presetLevel = GraphicsPreset.HIGH_ULTRA.level,
        )
        val ultraHi = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.ULTRA.antiAliasingMode,
            ssaoQuality = GraphicsPreset.ULTRA.ssaoQuality,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.HIGH_END,
            presetLevel = GraphicsPreset.ULTRA.level,
        )

        assertTrue(highStd.ssrMaxDistance < highUltraStd.ssrMaxDistance)
        assertTrue(highUltraStd.ssrMaxDistance < ultraStd.ssrMaxDistance)
        assertTrue(highUltraStd.ssrMaxDistance < highUltraHi.ssrMaxDistance)
        assertTrue(ultraStd.ssrMaxDistance < ultraHi.ssrMaxDistance)
        assertTrue(highUltraStd.ssrStride > highUltraHi.ssrStride)
        assertTrue(ultraStd.ssrStride > ultraHi.ssrStride)

        // Custom preset below HIGH with manual SSR toggle falls back to HIGH baseline.
        val customMidWithSsr = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.FXAA,
            ssaoQuality = SsaoQuality.MEDIUM,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.STANDARD,
            presetLevel = GraphicsPreset.MID.level,
        )
        assertTrue(customMidWithSsr.ssrEnabled)
        assertEquals(FilamentRenderPolicy.HIGH_SSR_MAX_DISTANCE, customMidWithSsr.ssrMaxDistance, 1e-4f)
        assertEquals(FilamentRenderPolicy.HIGH_SSR_THICKNESS, customMidWithSsr.ssrThickness, 1e-4f)
        assertEquals(FilamentRenderPolicy.HIGH_SSR_BIAS, customMidWithSsr.ssrBias, 1e-4f)
        assertEquals(FilamentRenderPolicy.HIGH_SSR_STRIDE, customMidWithSsr.ssrStride, 1e-4f)

        // All throttle guards, CONSTRAINED tier, missing dynamicSkyIbl, and unsupported post-processing
        // return FilamentSsrQualityPlan.DISABLED parameters.
        val disabledProfiles = listOf(
            WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                batterySaverEnabled = true,
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = GraphicsPreset.ULTRA.level,
            ),
            WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                gpuOverloaded = true,
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = GraphicsPreset.ULTRA.level,
            ),
            WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                thermalThrottling = true,
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = GraphicsPreset.ULTRA.level,
            ),
            WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                deviceTier = DeviceTier.CONSTRAINED,
                presetLevel = GraphicsPreset.ULTRA.level,
            ),
            WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = false,
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = GraphicsPreset.ULTRA.level,
            ),
            WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                postProcessingSupported = false,
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = GraphicsPreset.ULTRA.level,
            ),
        )
        for (profile in disabledProfiles) {
            assertFalse(profile.ssrEnabled)
            assertEquals(FilamentSsrQualityPlan.DISABLED.thickness, profile.ssrThickness, 1e-4f)
            assertEquals(FilamentSsrQualityPlan.DISABLED.bias, profile.ssrBias, 1e-4f)
            assertEquals(FilamentSsrQualityPlan.DISABLED.maxDistance, profile.ssrMaxDistance, 1e-4f)
            assertEquals(FilamentSsrQualityPlan.DISABLED.stride, profile.ssrStride, 1e-4f)
        }
    }

    @Test
    fun `isLitBlendAllowed and isTwoPassBlendAllowed gate on loaded deferred blend materials`() {
        val standard = RenderTierPolicy.STANDARD

        // Before async tier staging completes, all three deferred blend materials are null.
        val litBeforeStage = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = standard,
            primLitBlendReady = false,
        )
        assertFalse("Lit blend must stay disabled while prim_lit_blend is null", litBeforeStage)
        assertFalse(
            "Two-pass blend must stay disabled while prim_blend_2pass is null",
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                tierPolicy = standard,
                primBlend2PassReady = false,
                primLitBlend2PassReady = false,
                litBlendAllowed = litBeforeStage,
            ),
        )

        // Once prim_blend_2pass attaches while prim_lit_blend is still unloaded, unlit faces can
        // use two-pass blending while lit blend remains gated off.
        assertTrue(
            "Unlit two-pass blend should activate as soon as prim_blend_2pass attaches",
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                tierPolicy = standard,
                primBlend2PassReady = true,
                primLitBlend2PassReady = false,
                litBlendAllowed = false,
            ),
        )

        // Once prim_lit_blend attaches while prim_lit_blend_2pass is still null (or failed to compile),
        // lit single-pass blend activates while two-pass stays false so lit faces never claim 2pass.
        val litAfterPrimLit = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = standard,
            primLitBlendReady = true,
        )
        assertTrue(litAfterPrimLit)
        assertFalse(
            "Two-pass blend must stay disabled when lit blend is allowed but prim_lit_blend_2pass is null",
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                tierPolicy = standard,
                primBlend2PassReady = true,
                primLitBlend2PassReady = false,
                litBlendAllowed = litAfterPrimLit,
            ),
        )

        // If prim_blend_2pass failed to compile while lit materials succeeded, two-pass stays false
        // so unlit double-sided faces do not falsely report prim_blend_2pass.
        assertFalse(
            "Two-pass blend must stay disabled when prim_blend_2pass failed to compile",
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                tierPolicy = standard,
                primBlend2PassReady = false,
                primLitBlend2PassReady = true,
                litBlendAllowed = litAfterPrimLit,
            ),
        )

        // Once all three deferred blend materials are ready, both lit and two-pass blend are allowed.
        assertTrue(
            WorldRenderOptimization.isTwoPassBlendAllowed(
                batterySaverActive = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                tierPolicy = standard,
                primBlend2PassReady = true,
                primLitBlend2PassReady = true,
                litBlendAllowed = litAfterPrimLit,
            ),
        )
    }

    @Test
    fun `runtime tier upgrade guards keep faces on prim_blend until deferred shaders attach then rebind`() {
        val upgradedPolicy = RenderTierPolicy.STANDARD

        // Initial CONSTRAINED state: face bound on unlit single-pass prim_blend with both flags false.
        var appliedShaderPath = WorldRenderOptimization.SHADER_PATH_PRIM_BLEND
        var appliedLitBlendAllowed = false
        var appliedTwoPassBlendAllowed = false

        // Step 0: drainPendingDeviceTier upgrades deviceTier to STANDARD before async staging finishes.
        val preStageLit = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primLitBlendReady = false,
        )
        val preStageTwoPass = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primBlend2PassReady = false,
            primLitBlend2PassReady = false,
            litBlendAllowed = preStageLit,
        )
        assertFalse(preStageLit)
        assertFalse(preStageTwoPass)
        val preStageGuard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
            highlightTransparent = false,
            staticHidden = false,
            faceAlpha = 0.5f,
            appliedShaderPath = appliedShaderPath,
            appliedHighlightTransparent = false,
            appliedLitBlendAllowed = appliedLitBlendAllowed,
            allowLitBlend = preStageLit,
            appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
            allowTwoPassBlend = preStageTwoPass,
        )
        assertFalse(preStageGuard.blendTierChanged)
        assertFalse(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = preStageLit,
                appliedShaderPath = appliedShaderPath,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = preStageTwoPass,
            ),
        )
        // Cached flags stay false so the face is never locked onto prim_blend.
        appliedLitBlendAllowed = preStageLit
        appliedTwoPassBlendAllowed = preStageTwoPass
        assertFalse(appliedLitBlendAllowed)
        assertFalse(appliedTwoPassBlendAllowed)

        // Step 1: prim_blend_2pass attaches -> unlit double-sided faces upgrade to prim_blend_2pass.
        val step1Lit = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primLitBlendReady = false,
        )
        val step1TwoPass = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primBlend2PassReady = true,
            primLitBlend2PassReady = false,
            litBlendAllowed = step1Lit,
        )
        assertFalse(step1Lit)
        assertTrue(step1TwoPass)
        assertTrue(
            WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = appliedShaderPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = step1Lit,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = step1TwoPass,
            ).blendTierChanged,
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = step1Lit,
                appliedShaderPath = appliedShaderPath,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = step1TwoPass,
            ),
        )
        appliedShaderPath = Materials.selectUnlitMaterialName(
            blend = true,
            masked = false,
            doubleSided = true,
            allowTwoPassBlend = step1TwoPass,
            hud = false,
        )
        assertEquals(WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_2PASS, appliedShaderPath)
        appliedLitBlendAllowed = step1Lit
        appliedTwoPassBlendAllowed = step1TwoPass

        // Step 2: prim_lit_blend attaches -> lit faces upgrade to prim_lit_blend.
        val step2Lit = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primLitBlendReady = true,
        )
        val step2TwoPass = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primBlend2PassReady = true,
            primLitBlend2PassReady = false,
            litBlendAllowed = step2Lit,
        )
        assertTrue(step2Lit)
        assertFalse(step2TwoPass)
        assertTrue(
            WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = appliedShaderPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = step2Lit,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = step2TwoPass,
            ).blendTierChanged,
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = step2Lit,
                appliedShaderPath = appliedShaderPath,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = step2TwoPass,
            ),
        )
        appliedShaderPath = Materials.selectLitBlendMaterialName(
            doubleSided = true,
            allowTwoPassBlend = step2TwoPass,
        )
        assertEquals(WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND, appliedShaderPath)
        appliedLitBlendAllowed = step2Lit
        appliedTwoPassBlendAllowed = step2TwoPass

        // Step 3: prim_lit_blend_2pass attaches -> double-sided lit faces upgrade to prim_lit_blend_2pass.
        val step3Lit = WorldRenderOptimization.isLitBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primLitBlendReady = true,
        )
        val step3TwoPass = WorldRenderOptimization.isTwoPassBlendAllowed(
            batterySaverActive = false,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            tierPolicy = upgradedPolicy,
            primBlend2PassReady = true,
            primLitBlend2PassReady = true,
            litBlendAllowed = step3Lit,
        )
        assertTrue(step3Lit)
        assertTrue(step3TwoPass)
        assertTrue(
            WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = false,
                staticHidden = false,
                faceAlpha = 0.5f,
                appliedShaderPath = appliedShaderPath,
                appliedHighlightTransparent = false,
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = step3Lit,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = step3TwoPass,
            ).blendTierChanged,
        )
        assertTrue(
            WorldRenderOptimization.shouldRebindForBlendTierChange(
                appliedLitBlendAllowed = appliedLitBlendAllowed,
                allowLitBlend = step3Lit,
                appliedShaderPath = appliedShaderPath,
                appliedTwoPassBlendAllowed = appliedTwoPassBlendAllowed,
                allowTwoPassBlend = step3TwoPass,
            ),
        )
        appliedShaderPath = Materials.selectLitBlendMaterialName(
            doubleSided = true,
            allowTwoPassBlend = step3TwoPass,
        )
        assertEquals(WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND_2PASS, appliedShaderPath)

        // Opaque, masked, hidden, and highlight faces must never rebind on deferred blend attachment.
        for (skippedPath in listOf("prim", "prim_lit", "prim_mask", "prim_lit_mask", "hidden", WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_HIGHLIGHT)) {
            val guard = WorldRenderOptimization.evaluateEarlyRefreshFaceGuard(
                highlightTransparent = skippedPath == WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_HIGHLIGHT,
                staticHidden = skippedPath == "hidden",
                faceAlpha = 1f,
                appliedShaderPath = skippedPath,
                appliedHighlightTransparent = skippedPath == WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_HIGHLIGHT,
                appliedLitBlendAllowed = false,
                allowLitBlend = true,
                appliedTwoPassBlendAllowed = false,
                allowTwoPassBlend = true,
            )
            assertFalse("Path $skippedPath must not rebind on blend shader attach", guard.blendTierChanged)
            assertFalse(
                "Path $skippedPath must not rebind in post-texture guard",
                WorldRenderOptimization.shouldRebindForBlendTierChange(
                    appliedLitBlendAllowed = false,
                    allowLitBlend = true,
                    appliedShaderPath = skippedPath,
                    appliedTwoPassBlendAllowed = false,
                    allowTwoPassBlend = true,
                ),
            )
        }
    }

    @Test
    fun `color grading build key distinguishes AgX and PBR Neutral curves and ignores bloom and DoF edits`() {
        val keys = ToneMapperCurve.entries.map { curve ->
            WorldRenderOptimization.buildColorGradingKey(
                grade = CinematicLook.resolve(CinematicLookSettings(toneMapper = curve)),
                lutQuality = ColorGradingLutQuality.HIGH,
                wideColorGamutEnabled = false,
            )
        }
        assertEquals(ToneMapperCurve.entries.size, keys.toSet().size)

        val baseGrade = CinematicLook.resolve(
            CinematicLookSettings(
                toneMapper = ToneMapperCurve.AGX_PUNCHY,
                dofEnabled = true,
                dofApertureFStop = 2.8f,
                bloomAnamorphism = 1.0f,
                bloomLensFlare = false,
            ),
        )
        val tweakedBloomAndDof = CinematicLook.resolve(
            CinematicLookSettings(
                toneMapper = ToneMapperCurve.AGX_PUNCHY,
                dofEnabled = true,
                dofApertureFStop = 1.4f,
                bloomAnamorphism = 2.5f,
                bloomLensFlare = true,
            ),
        )
        val baseKey = WorldRenderOptimization.buildColorGradingKey(
            grade = baseGrade,
            lutQuality = ColorGradingLutQuality.ULTRA,
            wideColorGamutEnabled = true,
        )
        val tweakedKey = WorldRenderOptimization.buildColorGradingKey(
            grade = tweakedBloomAndDof,
            lutQuality = ColorGradingLutQuality.ULTRA,
            wideColorGamutEnabled = true,
        )
        assertEquals(baseKey, tweakedKey)
        assertTrue(baseKey.hasSameGradingInputs(tweakedKey))
    }
}
