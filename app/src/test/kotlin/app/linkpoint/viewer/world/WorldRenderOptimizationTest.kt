package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ResolvedAlphaKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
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
        // Built-in invisible textures (IMG_INVISIBLE / TEXTURE_TRANSPARENT) always hide in world view.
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
                                    if (resolved.kind == app.linkpoint.core.scene.ResolvedAlphaKind.MASK && !fullbright) {
                                        assertEquals(
                                            "Non-fullbright MASK (including glowing) should route to MASKED_LIT for $ctx",
                                            WorldRenderOptimization.FilamentFaceShader.MASKED_LIT,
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
        val litCorePrimNames = setOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")
        val corePrimNames = listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat", "prim.mat", "prim_blend.mat")
        for (name in corePrimNames) {
            val expanded = readExpanded(name)
            assertFalse(
                "$name must not strip Filament skinning variants via variantFilter",
                Regex("""(?m)^\s*variantFilter\s*:""").containsMatchIn(expanded),
            )
            val parsed = app.linkpoint.core.scene.MatFileParser.parse(expanded)
            assertEquals(name.removeSuffix(".mat"), parsed.name)
            assertTrue("$name requires uv0 & tangents", "uv0" in parsed.requires && "tangents" in parsed.requires)
            assertTrue("$name declares uGlow", parsed.parameters.any { it.name == "uGlow" })
            if (name in litCorePrimNames) {
                for (param in expectedKhrParams) {
                    assertTrue("$name missing $param", parsed.parameters.any { it.name == param })
                }
            }
        }

        val maskMat = app.linkpoint.core.scene.MatFileParser.parse(readExpanded("prim_lit_mask.mat"))
        assertEquals("lit", maskMat.shadingModel)
        assertEquals("masked", maskMat.blending)

        val blendLitMat = app.linkpoint.core.scene.MatFileParser.parse(readExpanded("prim_lit_blend.mat"))
        assertEquals("lit", blendLitMat.shadingModel)
        assertEquals("transparent", blendLitMat.blending)
        assertEquals(false, blendLitMat.depthWrite)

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
        val filamentBuf = java.nio.ByteBuffer.allocateDirect(face.vertexCount * 28).order(java.nio.ByteOrder.nativeOrder())
        val (center, half) = Geometry.packDynamicVerticesInto(face, filamentBuf)
        assertEquals(face.vertexCount * 28, filamentBuf.remaining())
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
    fun `graphics presets and codec preserve anti-aliasing, SSAO, and SSR fields`() {
        assertEquals(AntiAliasingMode.FXAA, GraphicsPreset.LOW.antiAliasingMode)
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
        // Low: FXAA, SSAO off, SSR off, does not force post-processing.
        val low = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = GraphicsPreset.LOW.antiAliasingMode,
            ssaoQuality = GraphicsPreset.LOW.ssaoQuality,
            ssrEnabled = GraphicsPreset.LOW.ssrEnabled,
            dynamicSkyIbl = GraphicsPreset.LOW.dynamicSkyIbl,
        )
        assertTrue(low.fxaaEnabled)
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
    fun `WorldRenderer configures Filament AA, SSAO, and SSR options via syncQualityPostOptions`() {
        val candidates = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt"),
        )
        val src = candidates.first { it.isFile }.readText()
        assertTrue("WorldRenderer must define syncQualityPostOptions", src.contains("private fun syncQualityPostOptions()"))
        assertTrue("WorldRenderer must configure view.antiAliasing", src.contains("view.antiAliasing ="))
        assertTrue("WorldRenderer must configure view.temporalAntiAliasingOptions", src.contains("view.temporalAntiAliasingOptions ="))
        assertTrue("WorldRenderer must configure view.multiSampleAntiAliasingOptions", src.contains("view.multiSampleAntiAliasingOptions ="))
        assertTrue("WorldRenderer must configure view.ambientOcclusionOptions", src.contains("view.ambientOcclusionOptions ="))
        assertTrue("WorldRenderer must configure view.screenSpaceReflectionsOptions", src.contains("view.screenSpaceReflectionsOptions ="))
        assertTrue("WorldRenderer syncGlow must keep post-processing active for TAA/SSR", src.contains("|| qualityRequiresPost"))
    }

    @Test
    fun `WorldRenderer keeps main View post-processing enabled with linear pass-through grading and Generic neutral tone mapper while RefractionPass stays off`() {
        val rendererCandidates = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt"),
        )
        val rendererSrc = rendererCandidates.first { it.isFile }.readText()
        assertFalse(
            "WorldRenderer must never disable view.isPostProcessingEnabled on the main View",
            rendererSrc.contains("view.isPostProcessingEnabled = false"),
        )
        assertTrue("WorldRenderer must initialize view.isPostProcessingEnabled = true", rendererSrc.contains("view.isPostProcessingEnabled = true"))
        assertTrue("WorldRenderer must cache a linear pass-through ColorGrading", rendererSrc.contains("linearPassThroughColorGrading"))
        assertTrue("WorldRenderer must configure view.dithering", rendererSrc.contains("view.dithering ="))
        assertTrue("WorldRenderer must configure view.shadowType from resolveViewQuality", rendererSrc.contains("FilamentRenderPolicy.resolveViewQuality("))
        assertTrue(
            "WorldRenderer must map ToneMapperCurve.NEUTRAL to ToneMapper.Generic()",
            rendererSrc.contains("ToneMapperCurve.NEUTRAL -> ToneMapper.Generic()"),
        )

        val refractionCandidates = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/world/RefractionPass.kt"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/world/RefractionPass.kt"),
        )
        val refractionSrc = refractionCandidates.first { it.isFile }.readText()
        assertTrue(
            "RefractionPass must keep view.isPostProcessingEnabled = false",
            refractionSrc.contains("view.isPostProcessingEnabled = false"),
        )
    }

    @Test
    fun `resolveColorGradingOutputProfile upgrades LUT precision and enables Display P3 with safe fallbacks`() {
        // Wide-gamut OLED display with standard EEP rendering -> HIGH LUT + Display P3 + temporal dithering.
        val wideDefault = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = true,
        )
        assertEquals(ColorGradingLutQuality.HIGH, wideDefault.lutQuality)
        assertEquals(DisplayOutputColorSpace.DISPLAY_P3, wideDefault.outputColorSpace)
        assertTrue(wideDefault.wideColorGamutEnabled)
        assertTrue(wideDefault.temporalDitheringEnabled)

        // Wide-gamut OLED display with Phototools grading active -> ULTRA LUT + Display P3.
        val widePhototools = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = true,
            displayWideColorGamut = true,
        )
        assertEquals(ColorGradingLutQuality.ULTRA, widePhototools.lutQuality)
        assertEquals(DisplayOutputColorSpace.DISPLAY_P3, widePhototools.outputColorSpace)
        assertTrue(widePhototools.wideColorGamutEnabled)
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

        // HIGH_END hardware tier -> keeps ULTRA/HIGH LUT and Display P3 unchanged.
        val highEndDevice = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = true,
            deviceTier = DeviceTier.HIGH_END,
        )
        assertEquals(ColorGradingLutQuality.HIGH, highEndDevice.lutQuality)
        assertEquals(DisplayOutputColorSpace.DISPLAY_P3, highEndDevice.outputColorSpace)
        assertTrue(highEndDevice.wideColorGamutEnabled)
        assertTrue(highEndDevice.temporalDitheringEnabled)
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
}
