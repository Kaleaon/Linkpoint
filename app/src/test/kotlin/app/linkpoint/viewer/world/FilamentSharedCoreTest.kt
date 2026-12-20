package app.linkpoint.viewer.world

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.LegacyMaterialCodec
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.OverridePayload
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.world.shared.LocalLightBudgeter
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/**
 * Unit tests for the OpenGL ES -> Filament improvements and unified rendering core:
 * [NativeBufferPool], [TextureUploadBudget], [MaterialCacheKey]s, [RenderBackendProbe],
 * [LocalLightBudgeter], [SharedSceneCuller], [SharedAvatarPoseCoordinator], and engine/UI
 * wiring guardrails.
 */
class FilamentSharedCoreTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun nativeBufferPoolBucketsAndReusesPowerOfTwoSlabs() {
        val pool = NativeBufferPool(
            minSlabBytes = 1024,
            maxRetainedSlabBytes = 16 * 1024,
            maxTotalRetainedBytes = 32 * 1024L,
        )
        val first = pool.acquire(1500)
        assertTrue(first.isDirect)
        assertEquals(2048, first.capacity())
        assertEquals(1500, first.limit())
        assertEquals(0L, pool.hitCount)
        assertEquals(1L, pool.missCount)

        pool.release(first)
        assertEquals(1, pool.pooledCount)
        assertEquals(2048L, pool.pooledBytes)

        val second = pool.acquire(1800)
        assertSame(first, second)
        assertEquals(1800, second.limit())
        assertEquals(1L, pool.hitCount)
        assertEquals(1L, pool.missCount)
        assertEquals(0, pool.pooledCount)
    }

    @Test
    fun nativeBufferPoolBypassesOversizedSlabsAndEvictsOnCap() {
        val pool = NativeBufferPool(
            minSlabBytes = 1024,
            maxRetainedSlabBytes = 4096,
            maxTotalRetainedBytes = 4096L,
        )
        val oversized = pool.acquire(8192)
        assertEquals(8192, oversized.capacity())
        assertEquals(1L, pool.oversizedAllocations)
        pool.release(oversized)
        assertEquals(0, pool.pooledCount)

        val slabA = pool.acquire(4096)
        val slabB = pool.acquire(2048)
        pool.release(slabA)
        assertEquals(4096L, pool.pooledBytes)
        pool.release(slabB)
        assertTrue("Pool must stay within maxTotalRetainedBytes", pool.pooledBytes <= 4096L)
        assertEquals(2048L, pool.pooledBytes)

        pool.clear()
        assertEquals(0, pool.pooledCount)
        assertEquals(0L, pool.pooledBytes)
    }

    @Test
    fun nativeBufferPoolWithScratchReleasesEvenOnException() {
        val pool = NativeBufferPool(minSlabBytes = 1024, maxRetainedSlabBytes = 8192, maxTotalRetainedBytes = 16384L)
        val thrown = runCatching {
            pool.withScratch(1200) { buf ->
                assertEquals(1200, buf.limit())
                throw IllegalStateException("boom")
            }
        }.exceptionOrNull()
        assertNotNull(thrown)
        assertEquals(1, pool.pooledCount)
        assertEquals(2048L, pool.pooledBytes)
    }

    @Test
    fun textureUploadBudgetEnforcesCountAndByteCapsWithoutStarvingLargeTextures() {
        val budget = TextureUploadBudget(
            maxUploadsPerFrame = 4,
            maxPreloadUploadsPerFrame = 2,
            maxBytesPerFrame = 2L * 1024L * 1024L,
            maxTimeBudgetNs = 0L,
        )
        budget.beginFrame()

        // A single 4 MiB texture must still be admitted when uploadsThisFrame == 0 so it never starves.
        assertTrue(budget.canUpload(4L * 1024L * 1024L))
        budget.recordUpload(4L * 1024L * 1024L)
        assertFalse("Subsequent uploads must defer once byte cap is exceeded", budget.canUpload(1024L))
        assertFalse("Preloads must defer once byte cap is exceeded", budget.canPreload(1024L))
        budget.markDeferred()
        assertTrue(budget.deferredThisFrame)

        // Reset next frame and verify preload & count caps.
        budget.beginFrame()
        assertFalse(budget.deferredThisFrame)
        assertTrue(budget.canPreload(256L * 1024L))
        budget.recordUpload(256L * 1024L)
        assertTrue(budget.canPreload(256L * 1024L))
        budget.recordUpload(256L * 1024L)
        assertFalse("Preload cap reached at 2 uploads", budget.canPreload(256L * 1024L))
        assertTrue("Foreground upload still permitted under 4-upload cap", budget.canUpload(256L * 1024L))
    }

    @Test
    fun materialCacheKeysDistinguishOpaqueMaskedAndTransformState() {
        val texId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val faceA = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 0.5f, 0.25f, 1f),
            repeatU = 2f,
            repeatV = 3f,
            glow = 0.2f,
            offsetU = 0.1f,
            offsetV = -0.1f,
            rotation = 0.5f,
            fullbright = false,
        )
        val faceB = faceA.copy(color = floatArrayOf(1f, 0.5f, 0.25f, 1f))
        val faceGlow = faceA.copy(glow = 0.6f)

        val unlitA = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = false)
        val unlitB = UnlitMaterialKey.of(faceB, textureNative = 42L, blend = false)
        val unlitBlend = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = true)
        val unlitGlow = UnlitMaterialKey.of(faceGlow, textureNative = 42L, blend = false)

        assertEquals(unlitA, unlitB)
        val unlitDoubleSided = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = false, doubleSided = true)
        val unlitLinear = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = false, outputLinear = true)
        val unlitHud = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = false, outputLinear = false)
        val unlitHudFlag = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = false, outputLinear = false, hud = true)
        val unlitHudBlend = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = true, outputLinear = false, hud = true)
        assertEquals(unlitA.hashCode(), unlitB.hashCode())
        assertEquals(unlitA, unlitLinear)
        assertNotEquals(unlitLinear, unlitHud)
        assertNotEquals(unlitHud, unlitHudFlag)
        assertNotEquals(unlitBlend, unlitHudBlend)
        assertFalse(unlitA.hud)
        assertTrue(unlitHudFlag.hud)
        assertNotEquals(unlitA, unlitBlend)
        assertNotEquals(unlitA, unlitGlow)
        assertNotEquals(unlitA, unlitDoubleSided)

        val pbr = ResolvedPbr.resolve(null, null)
        val xform = TextureTransform()
        val shiftedXform = TextureTransform(offsetU = 0.25f)
        val unlitDefaultPbr = UnlitMaterialKey.of(faceA, textureNative = 42L, blend = false, pbr = pbr, khrBase = xform)
        val unlitTintedR = UnlitMaterialKey.of(
            faceA,
            textureNative = 42L,
            blend = false,
            pbr = pbr.copy(baseColor = floatArrayOf(0.5f, 1f, 1f, 1f)),
        )
        val unlitTintedG = UnlitMaterialKey.of(
            faceA,
            textureNative = 42L,
            blend = false,
            pbr = pbr.copy(baseColor = floatArrayOf(1f, 0.5f, 1f, 1f)),
        )
        val unlitTintedB = UnlitMaterialKey.of(
            faceA,
            textureNative = 42L,
            blend = false,
            pbr = pbr.copy(baseColor = floatArrayOf(1f, 1f, 0.5f, 1f)),
        )
        val unlitTintedA = UnlitMaterialKey.of(
            faceA,
            textureNative = 42L,
            blend = true,
            pbr = pbr.copy(baseColor = floatArrayOf(1f, 1f, 1f, 0.4f)),
        )
        val unlitKhrShifted = UnlitMaterialKey.of(
            faceA,
            textureNative = 42L,
            blend = false,
            pbr = pbr,
            khrBase = shiftedXform,
        )
        val unlitKhrRotated = UnlitMaterialKey.of(
            faceA,
            textureNative = 42L,
            blend = false,
            pbr = pbr,
            khrBase = TextureTransform(rotation = 0.75f),
        )
        assertEquals(unlitA, unlitDefaultPbr)
        assertEquals(unlitA.hashCode(), unlitDefaultPbr.hashCode())
        assertNotEquals(unlitA, unlitTintedR)
        assertNotEquals(unlitA, unlitTintedG)
        assertNotEquals(unlitA, unlitTintedB)
        assertNotEquals(unlitBlend, unlitTintedA)
        assertNotEquals(unlitA, unlitKhrShifted)
        assertNotEquals(unlitA, unlitKhrRotated)
        assertNotEquals(unlitKhrShifted, unlitKhrRotated)
        val opaqueA = LitMaterialKey.ofOpaque(faceA, 10L, pbr, xform, 0L, xform, 0L, xform, 0L, xform)
        val opaqueB = LitMaterialKey.ofOpaque(faceB, 10L, pbr, xform, 0L, xform, 0L, xform, 0L, xform)
        val opaqueShifted = LitMaterialKey.ofOpaque(faceA, 10L, pbr, shiftedXform, 0L, xform, 0L, xform, 0L, xform)
        val masked = LitMaterialKey.ofMasked(faceA, 10L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f)
        val maskedGlow = LitMaterialKey.ofMasked(faceGlow, 10L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f)
        val blended = LitMaterialKey.ofBlend(faceA, 10L, pbr, xform, 0L, xform, 0L, xform, 0L, xform)

        assertEquals(opaqueA, opaqueB)
        assertNotEquals(opaqueA, opaqueShifted)
        assertNotEquals(opaqueA, masked)
        assertNotEquals(masked, maskedGlow)
        assertNotEquals(opaqueA, blended)
        assertNotEquals(masked, blended)

        val opaqueNormalKhr = LitMaterialKey.ofOpaque(faceA, 10L, pbr, xform, 1L, shiftedXform, 2L, xform, 3L, xform)
        val opaqueMrKhr = LitMaterialKey.ofOpaque(faceA, 10L, pbr, xform, 1L, xform, 2L, shiftedXform, 3L, xform)
        val opaqueEmissiveKhr = LitMaterialKey.ofOpaque(faceA, 10L, pbr, xform, 1L, xform, 2L, xform, 3L, shiftedXform)
        val opaqueWithMaps = LitMaterialKey.ofOpaque(faceA, 10L, pbr, xform, 1L, xform, 2L, xform, 3L, xform)
        val maskedBaseKhr = LitMaterialKey.ofMasked(faceA, 10L, pbr, shiftedXform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f)
        val blendedEmissiveKhr = LitMaterialKey.ofBlend(faceA, 10L, pbr, xform, 0L, xform, 0L, xform, 0L, shiftedXform)
        assertNotEquals(opaqueWithMaps, opaqueNormalKhr)
        assertNotEquals(opaqueWithMaps, opaqueMrKhr)
        assertNotEquals(opaqueWithMaps, opaqueEmissiveKhr)
        assertNotEquals(masked, maskedBaseKhr)
        assertNotEquals(blended, blendedEmissiveKhr)
    }

    @Test
    fun renderBackendProbeDecodesVersionsAndTriggersAutoFallback() {
        assertEquals(3 to 2, RenderBackendProbe.decodeGlEsVersion(0x00030002))
        assertEquals(3 to 0, RenderBackendProbe.decodeGlEsVersion(0x00030000))
        assertEquals(2 to 0, RenderBackendProbe.decodeGlEsVersion(0x00020000))
        assertEquals(0 to 0, RenderBackendProbe.decodeGlEsVersion(0))

        // OpenGL ES 2.0 device requesting Filament must fall back cleanly to OpenGL ES with banner visible.
        val es2Fallback = RenderBackendProbe.evaluatePreFlight(RenderEngineBackend.FILAMENT, 2, 0)
        assertEquals(RenderEngineBackend.FILAMENT, es2Fallback.requestedBackend)
        assertEquals(RenderEngineBackend.OPENGL_ES, es2Fallback.activeBackend)
        assertTrue(es2Fallback.fallbackOccurred)
        assertTrue(es2Fallback.showFallbackBanner)
        assertEquals("OpenGL ES 2.0", es2Fallback.detectedGlesLabel)
        assertEquals(RenderFallbackReason.GlesVersionTooLow(2, 0), es2Fallback.fallbackReason)

        // Dismissing the banner hides it while keeping fallbackOccurred true for Settings status.
        val dismissed = es2Fallback.copy(noticeDismissed = true)
        assertTrue(dismissed.fallbackOccurred)
        assertFalse(dismissed.showFallbackBanner)

        // OpenGL ES 3.0+ device requesting Filament proceeds without fallback.
        val es3Ok = RenderBackendProbe.evaluatePreFlight(RenderEngineBackend.FILAMENT, 3, 2)
        assertEquals(RenderEngineBackend.FILAMENT, es3Ok.activeBackend)
        assertFalse(es3Ok.fallbackOccurred)
        assertFalse(es3Ok.showFallbackBanner)
        assertNull(es3Ok.fallbackReason)

        // Runtime Filament init error triggers auto-fallback with diagnostic detail.
        val runtimeFallback = RenderBackendProbe.buildInitFailureFallback(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 0,
            error = IllegalStateException("EGL_BAD_CONFIG"),
        )
        assertEquals(RenderEngineBackend.OPENGL_ES, runtimeFallback.activeBackend)
        assertTrue(runtimeFallback.fallbackOccurred)
        assertTrue(runtimeFallback.showFallbackBanner)
        assertEquals(RenderFallbackReason.FilamentInitFailed("EGL_BAD_CONFIG"), runtimeFallback.fallbackReason)
    }

    @Test
    fun localLightBudgeterSelectsNearestBrightestWithinFilamentAndGlesCaps() {
        data class TestLight(val id: Long, val pos: Vec3, val radius: Float, val intensity: Float)

        val cam = Vec3(100f, 100f, 25f)
        val lights = (1..40).map { i ->
            TestLight(
                id = i.toLong(),
                pos = Vec3(100f + i * 2f, 100f, 25f),
                radius = 10f,
                intensity = 1f,
            )
        } + listOf(
            TestLight(id = 100L, pos = Vec3(101f, 100f, 25f), radius = 0f, intensity = 1f),
            TestLight(id = 101L, pos = Vec3(101f, 100f, 25f), radius = 10f, intensity = 0f),
            TestLight(id = 102L, pos = Vec3(400f, 100f, 25f), radius = 5f, intensity = 2f),
        )

        val filamentLights = LocalLightBudgeter.selectTopLights(
            candidates = lights,
            cameraPos = cam,
            maxLights = LocalLightBudgeter.DEFAULT_FILAMENT_MAX_LOCAL_LIGHTS,
            maxRangeMeters = 96f,
            idOf = { it.id },
            posOf = { it.pos },
            radiusOf = { it.radius },
            intensityOf = { it.intensity },
        )
        assertEquals(24, filamentLights.size)
        assertEquals(1L, filamentLights.first().id)
        assertEquals(24L, filamentLights.last().id)

        val glesLights = LocalLightBudgeter.selectTopLights(
            candidates = lights,
            cameraPos = cam,
            maxLights = LocalLightBudgeter.DEFAULT_GLES_MAX_LOCAL_LIGHTS,
            maxRangeMeters = 96f,
            idOf = { it.id },
            posOf = { it.pos },
            radiusOf = { it.radius },
            intensityOf = { it.intensity },
        )
        assertEquals(8, glesLights.size)
        assertEquals(1L, glesLights.first().id)
        assertEquals(8L, glesLights.last().id)
    }

    @Test
    fun localLightBudgeterSelectTopLightsIntoMatchesSelectTopLightsAcrossTiesAndReuse() {
        data class TestLight(val id: Long, val pos: Vec3, val radius: Float, val intensity: Float)

        val cam = Vec3(100f, 100f, 25f)
        // 60 lights with deliberate score ties (pairs sharing identical distance/radius/intensity)
        // plus filtered zero-radius, zero-intensity, and out-of-range lights to exercise mergesort
        // and deterministic tie-breaking by idOf.
        val lights = (1..60).map { i ->
            val ring = (i - 1) / 3
            TestLight(
                id = (61 - i).toLong(), // reverse IDs so tie-breaker must sort ascending by id
                pos = Vec3(100f + ring * 2.5f, 100f, 25f),
                radius = 10f,
                intensity = if (ring % 2 == 0) 1f else 0.75f,
            )
        } + listOf(
            TestLight(id = 200L, pos = Vec3(101f, 100f, 25f), radius = 0.05f, intensity = 1f),
            TestLight(id = 201L, pos = Vec3(101f, 100f, 25f), radius = 10f, intensity = 0.001f),
            TestLight(id = 202L, pos = Vec3(400f, 100f, 25f), radius = 5f, intensity = 2f),
        )

        val scratch = LocalLightBudgeter.Scratch(initialCapacity = 8)
        val out = ArrayList<TestLight>()

        for (cap in listOf(24, 8, 60, 1, 0)) {
            val expected = LocalLightBudgeter.selectTopLights(
                candidates = lights,
                cameraPos = cam,
                maxLights = cap,
                maxRangeMeters = 96f,
                idOf = { it.id },
                posOf = { it.pos },
                radiusOf = { it.radius },
                intensityOf = { it.intensity },
            )
            LocalLightBudgeter.selectTopLightsInto(
                candidates = lights,
                cameraPos = cam,
                maxLights = cap,
                maxRangeMeters = 96f,
                out = out,
                scratch = scratch,
                idOf = { it.id },
                posOf = { it.pos },
                radiusOf = { it.radius },
                intensityOf = { it.intensity },
            )
            assertEquals("selectTopLightsInto must match selectTopLights for cap=$cap", expected, out)
        }
    }

    @Test
    fun sharedSceneCullerAppliesDrawDistanceFrustumWaterHiddenAndPriorityOrder() {
        val scene = SceneStore()
        val camPose = CameraPose(
            eye = Vec3(100f, 100f, 25f),
            center = Vec3(100f, 120f, 25f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        val culler = FrustumCuller.fromCamera(camPose, aspect = 1.5f, near = 0.1f, far = 256f)

        val selfAvatar = SimObject(localId = 1L, pcode = PCode.AVATAR, position = Vec3(100f, 80f, 25f)) // behind camera, self must never frustum-cull
        val otherAvatarVisible = SimObject(localId = 2L, pcode = PCode.AVATAR, position = Vec3(100f, 115f, 25f))
        val otherAvatarBehind = SimObject(localId = 3L, pcode = PCode.AVATAR, position = Vec3(100f, 70f, 25f))
        val primVisibleNear = SimObject(localId = 10L, pcode = PCode.PRIM, position = Vec3(100f, 110f, 25f))
        val primVisibleFar = SimObject(localId = 11L, pcode = PCode.PRIM, position = Vec3(100f, 130f, 25f))
        val primBeyondDrawDist = SimObject(localId = 12L, pcode = PCode.PRIM, position = Vec3(100f, 250f, 25f))
        val primWaterHidden = SimObject(localId = 13L, pcode = PCode.PRIM, position = Vec3(100f, 112f, 25f))

        val result = SharedSceneCuller.collectCandidates(
            all = listOf(
                primVisibleFar,
                primVisibleNear,
                primBeyondDrawDist,
                primWaterHidden,
                otherAvatarBehind,
                otherAvatarVisible,
                selfAvatar,
            ),
            scene = scene,
            camX = camPose.eye.x,
            camY = camPose.eye.y,
            camZ = camPose.eye.z,
            drawDistanceMeters = 96f,
            culler = culler,
            filter = RenderDebugFilter(),
            selfLocalId = 1L,
            isMouselook = false,
            waterHiddenLocalIds = setOf(13L),
            isJellyDolled = { false },
        )

        val ids = result.candidates.map { it.obj.localId }
        assertTrue("Self avatar must stay visible even behind camera", 1L in ids)
        assertTrue("In-frustum other avatar must be visible", 2L in ids)
        assertFalse("Behind-camera other avatar must be frustum culled", 3L in ids)
        assertTrue("Culled avatar ID must be recorded", 3L in result.culledAvatarIds)
        assertFalse("Prim beyond draw distance must be excluded", 12L in ids)
        assertFalse("Water-hidden prim must be excluded", 13L in ids)

        // Self avatar (tier 0) precedes other avatar (tier 1) which precedes world prims (tier 2, sorted near -> far).
        assertEquals(listOf(1L, 2L, 10L, 11L), ids)
    }

    @Test
    fun sharedAvatarPoseCoordinatorInitializesAndAdvancesPoseRevision() {
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val avId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val avatarStanding = SimObject(
            localId = 50L,
            fullId = avId,
            pcode = PCode.AVATAR,
            position = Vec3(100f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )

        coordinator.updatePoses(
            all = listOf(avatarStanding),
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = avId,
        )
        val initial = coordinator.stateFor(50L)
        assertNotNull(initial)
        assertEquals(1L, initial!!.poseRevision)

        // Advance past idle cadence and verify pose revision increments cleanly.
        val initialPose = initial.pose
        coordinator.updatePoses(
            all = listOf(avatarStanding.copy(position = Vec3(102f, 100f, 25f))),
            scene = scene,
            dt = 0.25f,
            nowNanos = 1_250_000_000L,
            ownAvatarId = avId,
        )
        assertTrue(coordinator.stateFor(50L)!!.poseRevision > 1L)
        assertSame("Coordinator must reuse per-avatar AvatarPose workspace across updates", initialPose, coordinator.poseFor(50L))

        coordinator.clear()
        assertNull(coordinator.stateFor(50L))
    }

    @Test
    fun sharedAvatarPoseCoordinatorAppliesPoserOverridesToSelfOnlyAndMarksDirty() {
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val selfId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val otherId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val selfAvatar = SimObject(
            localId = 50L,
            fullId = selfId,
            pcode = PCode.AVATAR,
            position = Vec3(100f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        val otherAvatar = SimObject(
            localId = 51L,
            fullId = otherId,
            pcode = PCode.AVATAR,
            position = Vec3(103f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        scene.putForTest(selfAvatar)
        scene.putForTest(otherAvatar)

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        val baselineSelfHead = coordinator.poseFor(50L)!!.jointRotation("mHead")
        val baselineOtherHead = coordinator.poseFor(51L)!!.jointRotation("mHead")
        assertEquals(baselineSelfHead, baselineOtherHead)
        assertEquals(0L, coordinator.selfPoserOverridesVersion)
        assertEquals(0L, coordinator.stateFor(50L)!!.cachedPoserOverridesVersion)
        assertEquals(1L, coordinator.stateFor(51L)!!.poseRevision)

        val poseState = AvatarPoseState(
            enabled = true,
            rotations = mapOf("mHead" to BoneRotationDeg(pitchDeg = 35f, yawDeg = -20f)),
        )
        val overrides = AvatarPoser.toQuaternionMap(poseState)
        assertTrue("Enabled pose state must produce quaternion overrides", overrides.containsKey("mHead"))
        coordinator.selfPoserOverrides = overrides
        assertEquals(
            "Setting new poser overrides must increment selfPoserOverridesVersion",
            1L,
            coordinator.selfPoserOverridesVersion,
        )
        assertFalse(
            "Setting selfPoserOverrides must not mutate render-thread overridesDirty on self",
            coordinator.stateFor(50L)!!.overridesDirty,
        )
        assertFalse(
            "Setting selfPoserOverrides must not mutate render-thread overridesDirty on remote avatar",
            coordinator.stateFor(51L)!!.overridesDirty,
        )

        // Advance by only 1ms (well below idle cadence) with dt = 0f so procedural idle phase stays constant.
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_001_000_000L,
            ownAvatarId = selfId,
        )
        assertEquals(2L, coordinator.stateFor(50L)!!.poseRevision)
        assertEquals(1L, coordinator.stateFor(50L)!!.cachedPoserOverridesVersion)
        assertEquals(
            "Remote avatar must keep existing poseRevision when local poser overrides change",
            1L,
            coordinator.stateFor(51L)!!.poseRevision,
        )
        assertFalse(coordinator.stateFor(50L)!!.overridesDirty)
        val posedSelfHead = coordinator.poseFor(50L)!!.jointRotation("mHead")
        val posedOtherHead = coordinator.poseFor(51L)!!.jointRotation("mHead")
        assertNotEquals("Self avatar head rotation must reflect Avatar Poser override", baselineSelfHead, posedSelfHead)
        assertEquals("Remote avatar must not receive local Avatar Poser override", baselineOtherHead, posedOtherHead)

        // Re-assigning an equal map must not bump selfPoserOverridesVersion or force a pose recompute.
        coordinator.selfPoserOverrides = overrides.toMap()
        assertEquals(1L, coordinator.selfPoserOverridesVersion)
        assertFalse(coordinator.stateFor(50L)!!.overridesDirty)
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_002_000_000L,
            ownAvatarId = selfId,
        )
        assertEquals(2L, coordinator.stateFor(50L)!!.poseRevision)
        assertEquals(1L, coordinator.stateFor(51L)!!.poseRevision)

        // Frame-0 creation with poser overrides already active must pose self immediately.
        val freshCoordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        freshCoordinator.selfPoserOverrides = overrides
        assertEquals(1L, freshCoordinator.selfPoserOverridesVersion)
        freshCoordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        assertEquals(1L, freshCoordinator.stateFor(50L)!!.cachedPoserOverridesVersion)
        assertNotEquals(baselineSelfHead, freshCoordinator.poseFor(50L)!!.jointRotation("mHead"))
        assertEquals(baselineOtherHead, freshCoordinator.poseFor(51L)!!.jointRotation("mHead"))
    }

    @Test
    fun sharedAvatarPoseCoordinatorHandlesConcurrentPoserUpdatesResetsAndAvatarChurn() {
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val selfId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val selfAvatar = SimObject(
            localId = 50L,
            fullId = selfId,
            pcode = PCode.AVATAR,
            position = Vec3(100f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        scene.putForTest(selfAvatar)

        val iterations = 600
        val startGate = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)

        val renderThread = Thread {
            try {
                startGate.await()
                var nowNanos = 1_000_000_000L
                val remotePool = (1..12).map { idx ->
                    SimObject(
                        localId = 100L + idx,
                        fullId = UUID(0L, idx.toLong()),
                        pcode = PCode.AVATAR,
                        position = Vec3(100f + idx, 100f, 25f),
                        scale = Vec3(0.45f, 0.6f, 1.8f),
                    )
                }
                for (frame in 0 until iterations) {
                    val activeRemotes = if (frame % 2 == 0) remotePool.subList(0, 6) else remotePool.subList(6, 12)
                    scene.clear()
                    scene.putForTest(selfAvatar)
                    for (r in activeRemotes) {
                        scene.putForTest(r)
                    }
                    nowNanos += 1_000_000L
                    coordinator.updatePoses(
                        scene = scene,
                        dt = 0.001f,
                        nowNanos = nowNanos,
                        ownAvatarId = selfId,
                    )
                    if (frame % 97 == 96) {
                        coordinator.clear()
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }

        val uiThread = Thread {
            try {
                startGate.await()
                for (i in 0 until iterations) {
                    if (i % 15 == 14) {
                        coordinator.requestSelfSkeletonReset(selfId)
                    } else {
                        val poseState = AvatarPoseState(
                            enabled = true,
                            rotations = mapOf("mHead" to BoneRotationDeg(pitchDeg = (i % 45).toFloat(), yawDeg = -10f)),
                        )
                        coordinator.selfPoserOverrides = AvatarPoser.toQuaternionMap(poseState)
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }

        renderThread.start()
        uiThread.start()
        startGate.countDown()
        renderThread.join(15_000L)
        uiThread.join(15_000L)

        assertFalse("Render thread must finish within timeout", renderThread.isAlive)
        assertFalse("UI thread must finish within timeout", uiThread.isAlive)
        val caught = failure.get()
        assertNull("Concurrent poser updates and avatar churn must not throw: ${caught?.stackTraceToString()}", caught)

        // Verify final state converges cleanly after concurrent churn.
        val finalOverrides = AvatarPoser.toQuaternionMap(
            AvatarPoseState(
                enabled = true,
                rotations = mapOf("mHead" to BoneRotationDeg(pitchDeg = 30f, yawDeg = 15f)),
            ),
        )
        coordinator.selfPoserOverrides = finalOverrides
        coordinator.updatePoses(
            scene = scene,
            dt = 0.001f,
            nowNanos = 5_000_000_000L,
            ownAvatarId = selfId,
        )
        val selfState = coordinator.stateFor(50L)
        assertNotNull(selfState)
        assertEquals(coordinator.selfPoserOverridesVersion, selfState!!.cachedPoserOverridesVersion)
    }

    @Test
    fun sharedAvatarPoseCoordinatorIndexedUpdateFiltersMeshAnimeshAndTracksJellyDoll() {
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val selfId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val remoteId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val meshAnimesh = SimObject(
            localId = 80L,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(UUID.fromString("66666666-6666-6666-6666-666666666666"), type = 5),
            position = Vec3(100f, 100f, 25f),
        )
        val nonMeshAnimesh = SimObject(
            localId = 81L,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(UUID.fromString("77777777-7777-7777-7777-777777777777"), type = 1),
            position = Vec3(101f, 100f, 25f),
        )
        val remoteAvatar = SimObject(
            localId = 90L,
            fullId = remoteId,
            pcode = PCode.AVATAR,
            position = Vec3(102f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        scene.putForTest(meshAnimesh)
        scene.putForTest(nonMeshAnimesh)
        scene.putForTest(remoteAvatar)

        coordinator.avatarOverrides = mapOf(remoteId to AvatarRenderOverride.ALWAYS_JELLYDOLL)
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )

        assertNotNull("SculptKind.MESH Animesh must be tracked", coordinator.animeshStateFor(80L))
        assertNull("Non-mesh Animesh must be filtered out", coordinator.animeshStateFor(81L))
        assertTrue("Forced JellyDoll remote avatar must be marked jellyDolled", coordinator.isJellyDolled(90L))
        assertTrue(coordinator.stateFor(90L)!!.jellyDolled)
    }

    @Test
    fun avatarRendererAndGlesSharePoseCoordinatorPoserWiringAndJellyDollGuard() {
        val sharedCoordinator = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedAvatarPoseCoordinator.kt")
        val avatarRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/AvatarRenderer.kt")
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")

        assertFalse("SharedAvatarPoseCoordinator must stay free of Filament imports", sharedCoordinator.contains("com.google.android.filament"))
        assertFalse("SharedAvatarPoseCoordinator must stay free of OpenGL ES imports", sharedCoordinator.contains("android.opengl"))
        assertTrue("SharedAvatarPoseCoordinator must expose selfPoserOverrides", sharedCoordinator.contains("var selfPoserOverrides:"))

        assertTrue("AvatarRenderer must delegate to SharedAvatarPoseCoordinator", avatarRenderer.contains("SharedAvatarPoseCoordinator(animFetcher)"))
        assertFalse("AvatarRenderer must not duplicate AvatarState", avatarRenderer.contains("class AvatarState("))
        assertFalse("AvatarRenderer must not duplicate AnimeshState", avatarRenderer.contains("class AnimeshState("))
        assertTrue("AvatarRenderer must reuse SharedAvatarPoseCoordinator.flattenBonePalette", avatarRenderer.contains("coordinator.flattenBonePalette("))
        assertTrue("AvatarRenderer must expose unified buildRiggedFaces", avatarRenderer.contains("fun buildRiggedFaces("))
        assertTrue("AvatarRenderer must expose unified reskinRiggedIfNeeded", avatarRenderer.contains("fun reskinRiggedIfNeeded("))
        assertFalse("AvatarRenderer must remove duplicate buildRiggedAttachmentFaces", avatarRenderer.contains("fun buildRiggedAttachmentFaces("))
        assertFalse("AvatarRenderer must remove duplicate buildAnimeshFaces", avatarRenderer.contains("fun buildAnimeshFaces("))
        assertFalse("AvatarRenderer must remove duplicate reskinAttachmentIfNeeded", avatarRenderer.contains("fun reskinAttachmentIfNeeded("))
        assertFalse("AvatarRenderer must remove duplicate reskinAnimeshIfNeeded", avatarRenderer.contains("fun reskinAnimeshIfNeeded("))

        assertTrue("WorldRenderer must use unified rigged setup helper", worldRenderer.contains("private fun buildRiggedOrStaticMeshDrawn("))
        assertTrue("WorldRenderer must use unified per-frame rigged reskin helper", worldRenderer.contains("private fun reskinRiggedIfWithinDistance("))

        assertTrue(
            "GlesWorldRenderer must forward avatarPoseState to avatarTracker.selfPoserOverrides",
            glesRenderer.contains("avatarTracker.selfPoserOverrides = AvatarPoser.toQuaternionMap(value)"),
        )
        val stepDynamicBody = glesRenderer.substringAfter("private fun stepDynamicGeometry(").substringBefore("private fun syncLights(")
        assertTrue("GlesWorldRenderer.stepDynamicGeometry must unify rigged reskinning helper", stepDynamicBody.contains("fun reskinRiggedIfNeeded("))
        assertTrue("GlesWorldRenderer.stepDynamicGeometry must skip JellyDolled rigged attachments", stepDynamicBody.contains("if (st.jellyDolled) return"))
    }

    @Test
    fun filamentAndGlesEnginesShareUnifiedCoreWarmupAndFallbackUi() {
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val geometry = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Geometry.kt")
        val materials = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val graphics = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")

        assertTrue("WorldRenderer must use SharedSceneCuller", worldRenderer.contains("SharedSceneCuller.collectCandidates("))
        assertTrue("WorldRenderer must use LocalLightBudgeter", worldRenderer.contains("LocalLightBudgeter.selectTopLightsInto("))
        assertTrue("WorldRenderer must use SharedSceneDiagnostics", worldRenderer.contains("SharedSceneDiagnostics.buildSnapshot("))
        assertTrue("WorldRenderer must allocate 1x1 headlessSwapChain for warmup", worldRenderer.contains("headlessSwapChain"))
        assertTrue("WorldRenderer must reclaim retired MaterialInstances", worldRenderer.contains("reclaimUnusedRetiredMaterials"))

        assertTrue("GlesWorldRenderer must use SharedAvatarPoseCoordinator", glesRenderer.contains("SharedAvatarPoseCoordinator("))
        assertTrue("GlesWorldRenderer must use SharedSceneCuller", glesRenderer.contains("SharedSceneCuller.collectCandidates("))
        assertTrue("GlesWorldRenderer must use LocalLightBudgeter", glesRenderer.contains("LocalLightBudgeter.selectTopLights("))
        assertTrue("GlesWorldRenderer must support backgroundWarmupEnabled", glesRenderer.contains("override var backgroundWarmupEnabled"))

        assertTrue("Geometry must pool tangent-frame scratch buffers via NativeBufferPool", geometry.contains("NativeBufferPool("))
        assertTrue("Materials must use structural MaterialCacheKey maps", materials.contains("MaterialCacheKey"))
        assertTrue("Materials must reclaim retired instances", materials.contains("fun reclaimUnusedRetired("))

        assertTrue("WorldScreen must render auto-fallback banner with testTag", worldScreen.contains("render_fallback_banner"))
        assertTrue("WorldScreen must sync keepWorldSceneInBackground into backgroundWarmupEnabled", worldScreen.contains("backgroundWarmupEnabled"))
        assertTrue("WorldScreen must forward sharedRenderPool across swaps", worldScreen.contains("sharedResourcePool = host.sharedRenderPool"))
        assertTrue("GraphicsSettingsSection must display live GPU/fallback status card", graphics.contains("settings_render_engine_status"))
    }

    @Test
    fun gpuTexturesTopDownPixelBufferDescriptorFlipsRowsAndRecyclesSlabViaCallback() {
        val pool = SharedRenderResourcePool()
        // 2x2 RGBA8 bottom-up texture: row 0 (bottom) = 0x11, row 1 (top) = 0x22.
        val row0 = ByteArray(8) { 0x11 }
        val row1 = ByteArray(8) { 0x22 }
        val bottomUp = row0 + row1
        val tex = TextureData(
            width = 2,
            height = 2,
            hasAlpha = true,
            levels = listOf(bottomUp),
            isFullyTransparent = false,
            isPreviewMip = false,
        )

        val descriptor1 = GpuTextures.createTopDownPixelBufferDescriptor(tex, pool.textureStagingPool)
        val buf1 = descriptor1.storage as ByteBuffer
        assertTrue("Staged top-down buffer must be direct", buf1.isDirect)
        assertEquals(16, buf1.remaining())
        // Top-row-first layout: row 1 (0x22) must appear before row 0 (0x11).
        assertEquals(0x22.toByte(), buf1.get(0))
        assertEquals(0x22.toByte(), buf1.get(7))
        assertEquals(0x11.toByte(), buf1.get(8))
        assertEquals(0x11.toByte(), buf1.get(15))

        // Must NOT be returned synchronously before Filament finishes reading.
        assertEquals(0, pool.textureStagingPool.pooledCount)
        assertEquals(1L, pool.textureStagingPool.missCount)
        assertEquals(0L, pool.textureStagingPool.hitCount)

        // Executing the PixelBufferDescriptor completion callback recycles the slab.
        assertNotNull(descriptor1.callback)
        descriptor1.callback!!.run()
        assertEquals(1, pool.textureStagingPool.pooledCount)

        // Subsequent upload reuses the exact same pooled direct slab with zero new allocations.
        val descriptor2 = GpuTextures.createTopDownPixelBufferDescriptor(tex, pool.textureStagingPool)
        val buf2 = descriptor2.storage as ByteBuffer
        assertSame("Subsequent upload must reuse recycled staging slab", buf1, buf2)
        assertEquals(1L, pool.textureStagingPool.hitCount)
        assertEquals(1L, pool.textureStagingPool.missCount)
        descriptor2.callback!!.run()
        assertEquals(1, pool.textureStagingPool.pooledCount)

        // Verify post-upload eviction vs beginBackendSwapPin() retention on the same pool.
        val texId = UUID.fromString("55555555-5555-5555-5555-555555555555")
        pool.putTexture(texId, tex)
        pool.beginBackendSwapPin()
        assertFalse(pool.consumeAfterGpuUpload(texId))
        assertNotNull(pool.peekTexture(texId))
        pool.endBackendSwapPin()
        assertTrue(pool.consumeAfterGpuUpload(texId))
        assertNull(pool.peekTexture(texId))
        assertEquals(0L, pool.texturePoolBytes)
    }

    @Test
    fun sharedAvatarPoseCoordinatorReposesImmediatelyOnHoverHeightAndScaleZChanges() {
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val selfId = UUID.fromString("12121212-3434-5656-7878-909090909090")
        val avatar = SimObject(
            localId = 70L,
            fullId = selfId,
            pcode = PCode.AVATAR,
            position = Vec3(100f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.80f),
        )
        scene.putForTest(avatar)
        scene.setAvatarHoverHeight(selfId, 0.0f)

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        assertEquals(1L, coordinator.stateFor(70L)!!.poseRevision)
        val basePelvisZ = coordinator.poseFor(70L)!!.jointPosition("mPelvis").z

        // Change hoverHeight.z and step by only 1ms (well below idle cadence of 100ms).
        scene.setAvatarHoverHeight(selfId, 0.25f)
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_001_000_000L,
            ownAvatarId = selfId,
        )
        assertEquals("Hover height change must re-pose immediately", 2L, coordinator.stateFor(70L)!!.poseRevision)
        val hoveredPelvisZ = coordinator.poseFor(70L)!!.jointPosition("mPelvis").z
        assertTrue("Pelvis Z must reflect +0.25m hover height", hoveredPelvisZ > basePelvisZ + 0.20f)

        // Change avatar scale.z and step by only 1ms (well below idle cadence).
        scene.updateObjectLocal(70L) { it.copy(scale = Vec3(0.45f, 0.6f, 2.20f)) }
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_002_000_000L,
            ownAvatarId = selfId,
        )
        assertEquals("Avatar scale.z change must re-pose immediately", 3L, coordinator.stateFor(70L)!!.poseRevision)
        val scaledPelvisZ = coordinator.poseFor(70L)!!.jointPosition("mPelvis").z
        assertNotEquals("Pelvis Z must update when scale.z changes", hoveredPelvisZ, scaledPelvisZ)
    }

    @Test
    fun sharedAvatarPoseCoordinatorCombinesGridHoverAndShapeHoverForRemoteAvatarPoseAndEyeOffset() {
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val remoteId = UUID.fromString("34343434-5656-7878-9090-121212121212")
        val hoverSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == VisualParams.PARAM_ID_HOVER }
        val remoteAvatar = SimObject(
            localId = 71L,
            fullId = remoteId,
            pcode = PCode.AVATAR,
            position = Vec3(105f, 100f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.80f),
        )
        scene.putForTest(remoteAvatar)

        val neutralParams = VisualParams.defaultParams()
        val _ = scene.applyAvatarAppearance(
            avatarId = remoteId,
            textureEntryBytes = ByteArray(0),
            visualParams = neutralParams,
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3.ZERO,
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
        )
        val basePelvisZ = coordinator.poseFor(71L)!!.jointPosition("mPelvis").z
        val baseEyeZ = coordinator.eyeOffsetZ(remoteAvatar, scene)

        // Update only Shape Hover (visualParams[IDX_HOVER]) while Grid Hover remains 0 -> must re-pose immediately.
        val shapeHoverParams = VisualParams.writeSlider(neutralParams, hoverSpec, 0.75f)
        val shapeHoverZ = VisualParams.hoverHeightZ(shapeHoverParams)
        val _ = scene.applyAvatarAppearance(
            avatarId = remoteId,
            textureEntryBytes = ByteArray(0),
            visualParams = shapeHoverParams,
            appearanceVersion = 2,
            cofVersion = 2,
            hoverHeight = Vec3.ZERO,
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_001_000_000L,
            ownAvatarId = null,
        )
        assertEquals(2L, coordinator.stateFor(71L)!!.poseRevision)
        assertEquals(basePelvisZ + shapeHoverZ, coordinator.poseFor(71L)!!.jointPosition("mPelvis").z, 1e-4f)
        assertEquals(baseEyeZ + shapeHoverZ, coordinator.eyeOffsetZ(remoteAvatar, scene), 1e-4f)

        // Combine Grid Hover (+0.30m) + Shape Hover additively on subsequent update.
        val _ = scene.applyAvatarAppearance(
            avatarId = remoteId,
            textureEntryBytes = ByteArray(0),
            visualParams = shapeHoverParams,
            appearanceVersion = 3,
            cofVersion = 3,
            hoverHeight = Vec3(0f, 0f, 0.30f),
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_002_000_000L,
            ownAvatarId = null,
        )
        val combinedHover = VisualParams.effectiveHoverHeightZ(0.30f, shapeHoverZ)
        assertEquals(basePelvisZ + combinedHover, coordinator.poseFor(71L)!!.jointPosition("mPelvis").z, 1e-4f)
        assertEquals(baseEyeZ + combinedHover, coordinator.eyeOffsetZ(remoteAvatar, scene), 1e-4f)

        // Verify clamping to +2.0f on initial pose creation for a second remote avatar with large Grid + Shape Hover.
        val clampedId = UUID.fromString("45454545-6767-8989-0101-232323232323")
        val clampedAvatar = remoteAvatar.copy(localId = 72L, fullId = clampedId)
        scene.putForTest(clampedAvatar)
        val maxShapeParams = VisualParams.writeSlider(neutralParams, hoverSpec, 1.0f)
        val _ = scene.applyAvatarAppearance(
            avatarId = clampedId,
            textureEntryBytes = ByteArray(0),
            visualParams = maxShapeParams,
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3(0f, 0f, 1.50f),
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0f,
            nowNanos = 1_003_000_000L,
            ownAvatarId = null,
        )
        assertEquals(basePelvisZ + 2.0f, coordinator.poseFor(72L)!!.jointPosition("mPelvis").z, 1e-4f)
        assertEquals(baseEyeZ + 2.0f, coordinator.eyeOffsetZ(clampedAvatar, scene), 1e-4f)
    }

    @Test
    fun glesWorldRendererInvalidatesRetainedDrawCacheOnBomHiddenSlotChanges() {
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue(
            "GlesWorldRenderer must invalidate retainedDrawCache when refreshHiddenClassicSlots reports changes",
            glesRenderer.contains("avatarTracker.refreshHiddenClassicSlots(") &&
                glesRenderer.contains("baseColorResolver = ::resolveBaseColorNoFetch") &&
                glesRenderer.contains(").isNotEmpty()") &&
                glesRenderer.contains("retainedDrawCache.invalidate()"),
        )
    }

    @Test
    fun worldRendererTracksMaterialCompletionsAndFlexiOwnerAvatarIds() {
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(
            "WorldRenderer must track lastMaterialCompletionVersion in doFrame and reset it in destroy",
            worldRenderer.contains("private var lastMaterialCompletionVersion = -1L") &&
                worldRenderer.contains("materialVer != lastMaterialCompletionVersion") &&
                worldRenderer.contains("lastMaterialCompletionVersion = materialVer"),
        )
        assertTrue(
            "WorldRenderer must refresh hidden classic BoM slots on material completion changes and track pending materials",
            worldRenderer.contains("readyAttachmentsVersion != readyVersionBeforeSync || currentMaterialVersion != materialVersionBeforeSync") &&
                worldRenderer.contains("materialFetcher.pending > 0"),
        )
        assertTrue(
            "WorldRenderer flexible prim buildDrawn must forward ownerAvatarLocalId",
            worldRenderer.contains("baseFlexMesh = baseFaces,\n                        ownerAvatarLocalId = c.ownerAvatar?.localId"),
        )
    }

    @Test
    fun sharedAvatarPoseCoordinatorHidesClassicSlotsForReadyPbrBomAttachments() {
        val scene = SceneStore()
        val avatarId = UUID.randomUUID()
        val avatar = SimObject(
            localId = 100L,
            fullId = avatarId,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
        )
        val pbrHead = SimObject(
            localId = 201L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            attachmentPoint = 2, // skull (non-HUD)
            pcode = PCode.PRIM,
            textures = TextureEntry(
                FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                emptyMap(),
            ),
            materialIds = listOf(UUID.randomUUID()),
        )
        scene.putForTest(avatar)
        scene.putForTest(pbrHead)

        val pbrBomHead = ResolvedPbr.resolve(
            base = GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to AvatarTextureSlots.BOM_HEAD)),
            override = null,
        )
        val pbrResolver: (SimObject, Int) -> ResolvedPbr? = { obj, faceIdx ->
            if (obj.localId == 201L && faceIdx == 0) pbrBomHead else null
        }

        val coordinator = SharedAvatarPoseCoordinator()
        // Attachment not ready yet: classic head remains visible.
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            readyAttachmentIds = emptySet(),
            pbrResolver = pbrResolver,
        )
        assertFalse(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.HEAD_BAKED))

        // Attachment finishes loading: refreshHiddenClassicSlots hides classic head immediately.
        val changed = coordinator.refreshHiddenClassicSlots(
            scene = scene,
            readyAttachmentIds = setOf(201L),
            pbrResolver = pbrResolver,
        )
        assertEquals(setOf(100L), changed)
        assertTrue(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.HEAD_BAKED))
        assertFalse(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.UPPER_BAKED))
    }

    @Test
    fun drawnFacesNeedTextureRefreshMatchesDesiredReplacementUuidsOnly() {
        val oldBase = UUID.randomUUID()
        val newBase = UUID.randomUUID()
        val newNormal = UUID.randomUUID()
        val newMr = UUID.randomUUID()
        val newEmissive = UUID.randomUUID()
        val unrelated = UUID.randomUUID()

        fun check(
            desiredBase: UUID? = null,
            desiredNormal: UUID? = null,
            desiredMr: UUID? = null,
            desiredEmissive: UUID? = null,
            uploaded: Set<UUID>,
        ): Boolean = drawnFacesNeedTextureRefresh(
            faceCount = 1,
            applied = arrayOf(oldBase),
            appliedNormal = arrayOf(null),
            appliedMr = arrayOf(null),
            appliedEmissive = arrayOf(null),
            desiredBase = arrayOf(desiredBase),
            desiredNormal = arrayOf(desiredNormal),
            desiredMr = arrayOf(desiredMr),
            desiredEmissive = arrayOf(desiredEmissive),
            appliedHidden = booleanArrayOf(false),
            appliedPreview = booleanArrayOf(false),
            appliedPbrPreview = booleanArrayOf(false),
            uploaded = uploaded,
        )

        assertTrue("desiredBase match must trigger refresh", check(desiredBase = newBase, uploaded = setOf(newBase)))
        assertTrue("desiredNormal match must trigger refresh", check(desiredNormal = newNormal, uploaded = setOf(newNormal)))
        assertTrue("desiredMr match must trigger refresh", check(desiredMr = newMr, uploaded = setOf(newMr)))
        assertTrue("desiredEmissive match must trigger refresh", check(desiredEmissive = newEmissive, uploaded = setOf(newEmissive)))
        assertFalse(
            "Unrelated upload must not trigger refresh when applied is already bound and desired does not match",
            check(desiredBase = newBase, desiredNormal = newNormal, uploaded = setOf(unrelated)),
        )
        assertFalse(
            "Fully bound face with no desired UUIDs must not refresh on unrelated upload",
            check(uploaded = setOf(unrelated)),
        )
    }

    @Test
    fun poseCoordinatorCachesBomAndInvalidatesOnStructuralReadyAndMaterialVersions() {
        val scene = SceneStore()
        val avatarId = UUID.randomUUID()
        val avatar = SimObject(
            localId = 100L,
            fullId = avatarId,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        val pbrMatId = UUID.randomUUID()
        val pbrHead = SimObject(
            localId = 201L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            attachmentPoint = 2,
            pcode = PCode.PRIM,
            textures = TextureEntry(
                FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                emptyMap(),
            ),
            materialIds = listOf(pbrMatId),
        )
        scene.putForTest(avatar)
        scene.putForTest(pbrHead)

        var materialLoaded = false
        var resolverCalls = 0
        val baseColorResolver: (SimObject, Int) -> UUID? = { obj, faceIdx ->
            resolverCalls++
            val override = scene.overridesFor(obj.localId)?.get(faceIdx)
            override?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)
                ?: if (obj.localId == 201L && faceIdx == 0 && materialLoaded) AvatarTextureSlots.BOM_HEAD else null
        }

        val coordinator = SharedAvatarPoseCoordinator()
        // Frame 1: attachment not ready yet.
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
            baseColorResolver = baseColorResolver,
        )
        assertFalse(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.HEAD_BAKED))

        // Frame 2: steady-state tokens unchanged -> baseColorResolver must not be called.
        resolverCalls = 0
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
            baseColorResolver = baseColorResolver,
        )
        assertEquals("Steady-state frame must skip BoM resolver", 0, resolverCalls)

        // Frame 3: attachment becomes ready (readyAttachmentsVersion increments), material still pending.
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_032_000_000L,
            readyAttachmentIds = setOf(201L),
            readyAttachmentsVersion = 2L,
            materialVersion = 0L,
            baseColorResolver = baseColorResolver,
        )
        assertTrue("readyAttachmentsVersion bump must re-evaluate BoM", resolverCalls > 0)
        assertFalse(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.HEAD_BAKED))

        // Frame 4: steady-state with attachment ready -> skip resolver again.
        resolverCalls = 0
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_048_000_000L,
            readyAttachmentIds = setOf(201L),
            readyAttachmentsVersion = 2L,
            materialVersion = 0L,
            baseColorResolver = baseColorResolver,
        )
        assertEquals(0, resolverCalls)

        // Frame 5: material finishes downloading -> materialVersion increments -> HEAD_BAKED hides immediately.
        materialLoaded = true
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_064_000_000L,
            readyAttachmentIds = setOf(201L),
            readyAttachmentsVersion = 2L,
            materialVersion = 1L,
            baseColorResolver = baseColorResolver,
        )
        assertTrue(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.HEAD_BAKED))
        assertFalse(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.UPPER_BAKED))

        // Frame 6: structuralVersion increments via applyOverride -> UPPER_BAKED hides immediately.
        scene.applyOverride(
            OverridePayload(
                localId = 201,
                faces = listOf(1 to MaterialOverride(textures = listOf(AvatarTextureSlots.BOM_UPPER))),
            ),
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_080_000_000L,
            readyAttachmentIds = setOf(201L),
            readyAttachmentsVersion = 2L,
            materialVersion = 1L,
            baseColorResolver = baseColorResolver,
        )
        assertTrue(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.HEAD_BAKED))
        assertTrue(coordinator.isClassicSlotHidden(100L, AvatarTextureSlots.UPPER_BAKED))
    }

    @Test
    fun poseCoordinatorCachesArcAndInvalidatesOnStructuralAndSettingsChanges() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        scene.putForTest(
            SimObject(
                localId = 100L,
                fullId = selfId,
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
                scale = Vec3(0.45f, 0.6f, 1.8f),
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = otherId,
                pcode = PCode.AVATAR,
                position = Vec3(130f, 128f, 25f),
                scale = Vec3(0.45f, 0.6f, 1.8f),
            ),
        )
        // Attach 6 mesh attachments to both avatars (~6 * 4650 + 1500 = 29,400 ARC).
        for (i in 0 until 6) {
            scene.putForTest(
                SimObject(
                    localId = 300L + i,
                    fullId = UUID.randomUUID(),
                    parentId = 100L,
                    attachmentPoint = 1,
                    pcode = PCode.PRIM,
                    sculpt = SculptInfo(UUID.randomUUID(), type = 5),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 400L + i,
                    fullId = UUID.randomUUID(),
                    parentId = 101L,
                    attachmentPoint = 1,
                    pcode = PCode.PRIM,
                    sculpt = SculptInfo(UUID.randomUUID(), type = 5),
                ),
            )
        }

        val coordinator = SharedAvatarPoseCoordinator()
        assertEquals(0L, coordinator.complexitySettingsVersion)
        coordinator.maxAvatarComplexity = AvatarComplexity.DEFAULT_MAX_COMPLEXITY
        assertEquals("No-op setter must not bump complexitySettingsVersion", 0L, coordinator.complexitySettingsVersion)

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        val firstReport = coordinator.complexityReportFor(otherId)
        assertNotNull(firstReport)
        assertFalse(coordinator.isJellyDolled(100L))
        assertFalse(coordinator.isJellyDolled(101L))

        // Steady-state frame: exact same report instance is reused.
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertSame(firstReport, coordinator.complexityReportFor(otherId))

        // Lower maxAvatarComplexity below 29,400 -> other avatar JellyDolls immediately, self never does.
        coordinator.maxAvatarComplexity = 20_000
        assertEquals(1L, coordinator.complexitySettingsVersion)
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_032_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertFalse("Self must never be JellyDolled", coordinator.isJellyDolled(100L))
        assertTrue("Other avatar exceeding maxAvatarComplexity must JellyDoll immediately", coordinator.isJellyDolled(101L))

        // ALWAYS_RENDER override clears JellyDoll immediately.
        coordinator.avatarOverrides = mapOf(otherId to AvatarRenderOverride.ALWAYS_RENDER)
        assertEquals(2L, coordinator.complexitySettingsVersion)
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_048_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertFalse(coordinator.isJellyDolled(101L))

        // ALWAYS_JELLYDOLL override forces JellyDoll even with high ceiling.
        coordinator.maxAvatarComplexity = 300_000
        coordinator.avatarOverrides = mapOf(otherId to AvatarRenderOverride.ALWAYS_JELLYDOLL)
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_064_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertTrue(coordinator.isJellyDolled(101L))

        // AUTO override + structural attachment addition recomputes score immediately.
        coordinator.avatarOverrides = mapOf(otherId to AvatarRenderOverride.AUTO)
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_080_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        val scoreBefore = coordinator.complexityReportFor(otherId)!!.score
        assertFalse(coordinator.isJellyDolled(101L))

        scene.putForTest(
            SimObject(
                localId = 499L,
                fullId = UUID.randomUUID(),
                parentId = 101L,
                attachmentPoint = 1,
                pcode = PCode.PRIM,
                sculpt = SculptInfo(UUID.randomUUID(), type = 5),
            ),
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_096_000_000L,
            ownAvatarId = selfId,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        val scoreAfter = coordinator.complexityReportFor(otherId)!!.score
        assertTrue("Adding attachment must immediately increase ARC score", scoreAfter > scoreBefore)
    }

    @Test
    fun poseCoordinatorUpdatesShapeMorphOnNewVisualParamsAndSkipsWhenReferenceUnchanged() {
        val scene = SceneStore()
        val avatarId = UUID.randomUUID()
        scene.putForTest(
            SimObject(
                localId = 100L,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
                scale = Vec3(0.45f, 0.6f, 1.8f),
            ),
        )
        val vp1 = ByteArray(VisualParams.STANDARD_PARAM_COUNT) { 128.toByte() }
        scene.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = vp1,
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3.ZERO,
        )

        val coordinator = SharedAvatarPoseCoordinator()
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        val st = coordinator.stateFor(100L)!!
        val initialMorph = st.shapeMorph
        val initialVpRef = st.cachedVisualParams
        val initialPoseRev = st.poseRevision
        assertSame(scene.avatarAppearance(avatarId)!!.visualParams, initialVpRef)

        // Next frame within idle skin cadence: reference unchanged -> keeps exact morph and poseRevision.
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertSame(initialMorph, st.shapeMorph)
        assertSame(initialVpRef, st.cachedVisualParams)
        assertEquals(initialPoseRev, st.poseRevision)

        // Apply new visualParams bytes -> morph and poseRevision update immediately on the next frame.
        val vp2 = vp1.copyOf()
        vp2[VisualParams.IDX_HEIGHT] = 240.toByte()
        vp2[VisualParams.IDX_HOVER] = 160.toByte()
        scene.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = vp2,
            appearanceVersion = 2,
            cofVersion = 2,
            hoverHeight = Vec3.ZERO,
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_032_000_000L,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertNotEquals(initialMorph, st.shapeMorph)
        assertSame(scene.avatarAppearance(avatarId)!!.visualParams, st.cachedVisualParams)
        assertEquals(initialPoseRev + 1L, st.poseRevision)

        // Apply identical bytes (fresh array copy) -> updates cached reference without re-skinning.
        val morphAfterVp2 = st.shapeMorph
        val revAfterVp2 = st.poseRevision
        scene.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = vp2.copyOf(),
            appearanceVersion = 3,
            cofVersion = 3,
            hoverHeight = Vec3.ZERO,
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_048_000_000L,
            readyAttachmentIds = emptySet(),
            readyAttachmentsVersion = 1L,
            materialVersion = 0L,
        )
        assertSame(morphAfterVp2, st.shapeMorph)
        assertSame(scene.avatarAppearance(avatarId)!!.visualParams, st.cachedVisualParams)
        assertEquals(revAfterVp2, st.poseRevision)
    }

    @Test
    fun hudMaterialsAreIsolatedFromWorldLightingAndWaterFog() {
        val materialsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        val worldRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")

        // Materials.face accepts hud flag, forces fullbright, initializes neutral lighting, and disables blend water fog.
        val faceBody = materialsSrc.substringAfter("fun face(").substringBefore("fun faceLit(")
        assertTrue("Materials.face must accept hud: Boolean = false", faceBody.contains("hud: Boolean = false"))
        assertTrue("Materials.face must pass hud to UnlitMaterialKey.of", faceBody.contains("hud = hud"))
        assertTrue("Materials.face must force uFullbright = 1f for HUDs", faceBody.contains("if (hud || app.fullbright) 1f else 0f"))
        assertTrue("Materials.face must initialize neutral lighting for HUDs", faceBody.contains("applyLight(mi, if (hud) HUD_NEUTRAL_LIGHTING else light)"))
        assertTrue("Materials.face must disable water fog for blended HUDs", faceBody.contains("applyPrimWaterFog(mi, HUD_NO_FOG_COLOR, 0f, 1f, NO_WATER_FOG_HEIGHT)"))
        assertTrue("Materials must use -1e6f sentinel for disabled HUD water fog", materialsSrc.contains("NO_WATER_FOG_HEIGHT: Float = -1e6f"))

        // Materials.relight and Materials.refog must skip HUD keys.
        val relightBody = materialsSrc.substringAfter("fun relight(l: Lighting)").substringBefore("private fun applyCachedLitGlobals(")
        assertTrue("Materials.relight must skip key.hud entries", relightBody.contains("if (!key.hud) applyLight(mi, l)"))

        val refogBody = materialsSrc.substringAfter("fun refog(l: Lighting)").substringBefore("private fun applyFogParams(")
        assertTrue("Materials.refog must skip key.hud entries", refogBody.contains("if (key.blend && !key.hud) applyFogParams(mi, l)"))

        // Materials.retireFromCache must still add HUD instances to retiredInstances for reclamation,
        // while excluding them from retiredUnlitInstances and retiredUnlitBlendInstances.
        val retireBody = materialsSrc.substringAfter("private fun retireFromCache(").substringBefore("fun retireIsolated(")
        assertTrue("retireFromCache must keep HUD instances in retiredInstances", retireBody.contains("retiredInstances.add(mi)"))
        assertTrue(
            "retireFromCache must exclude key.hud from retiredUnlitInstances and retiredUnlitBlendInstances",
            retireBody.contains("if (key is UnlitMaterialKey && !key.hud)"),
        )

        // WorldRenderer must pass hud = true for invisible HUD faces and hud = hud for UNLIT_BLEND / UNLIT_OPAQUE.
        val invisibleHudCall = "materials.face(INVISIBLE_APPEARANCE, null, blend = true, lighting, outputLinear = false, hud = true)"
        val invisibleHudCount = worldRendererSrc.split(invisibleHudCall).size - 1
        assertEquals("WorldRenderer must pass hud = true at both invisible HUD material calls", 2, invisibleHudCount)

        val unlitBlendBlock = worldRendererSrc
            .substringAfter("WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND ->")
            .substringBefore("WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE ->")
        assertTrue("UNLIT_BLEND must pass hud = hud to materials.face", unlitBlendBlock.contains("hud = hud"))

        val unlitOpaqueBlock = worldRendererSrc
            .substringAfter("WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE ->")
            .substringBefore("private fun resolveLegacyMaterial(")
        assertTrue("UNLIT_OPAQUE must pass hud = hud to materials.face", unlitOpaqueBlock.contains("hud = hud"))
    }

    @Test
    fun filamentSyncTriggersTrackLegacyMaterialCompletionsAndPendingStreams() = runBlocking {
        // Null fetcher produces stable version 0L, zero pending streams, and no spurious sync.
        assertEquals(0L, resolveLegacyMaterialCompletionVersion(null))
        assertFalse(hasPendingLegacyMaterials(null))
        assertFalse(
            FilamentRenderPolicy.shouldRunSceneSync(
                nowMs = 1_000L,
                lastSyncMs = 1_000L,
                sceneVersionChanged = false,
                forceSync = resolveLegacyMaterialCompletionVersion(null) != 0L,
                gpuOverloaded = false,
                batterySaver = false,
            ),
        )

        val matId = UUID.fromString("70000000-0000-0000-0000-000000000001")
        val releaseBatch = CompletableDeferred<Unit>()
        val batchStarted = CompletableDeferred<Unit>()
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                batchStarted.complete(Unit)
                releaseBatch.await()
                val rawBinary = LlsdBinary.encode(
                    listOf(
                        mapOf(
                            "ID" to LegacyMaterialCodec.uuidToBytes(matId),
                            "Material" to mapOf("DiffuseAlphaMode" to 2, "AlphaMaskCutoff" to 128),
                        ),
                    ),
                )
                val deflater = java.util.zip.Deflater()
                val zipped = try {
                    deflater.setInput(rawBinary)
                    deflater.finish()
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(1024)
                    while (!deflater.finished()) {
                        val n = deflater.deflate(buf)
                        if (n > 0) out.write(buf, 0, n) else break
                    }
                    out.toByteArray()
                } finally {
                    deflater.end()
                }
                return HttpResponse(200, Llsd.toXml(mapOf("Zipped" to zipped)).toByteArray(Charsets.UTF_8))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = LegacyMaterialFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/render_materials" },
                batchDelayMs = 0L,
            )
            var lastLegacyVersion = resolveLegacyMaterialCompletionVersion(fetcher)
            assertEquals(0L, lastLegacyVersion)
            assertFalse(hasPendingLegacyMaterials(fetcher))

            // Requesting a legacy material marks streams as pending (shorter streaming sync interval).
            fetcher.request(matId)
            assertTrue(hasPendingLegacyMaterials(fetcher))
            assertTrue(
                WorldRenderOptimization.syncIntervalNanos(hasPendingLegacyMaterials(fetcher)) <
                    WorldRenderOptimization.syncIntervalNanos(false),
            )
            withTimeout(5_000L) { batchStarted.await() }

            // Completing the batch advances completionVersion and immediately forces a Filament sync.
            val _ = releaseBatch.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "legacy material batch completion")
            val currentLegacyVersion = resolveLegacyMaterialCompletionVersion(fetcher)
            assertNotEquals(lastLegacyVersion, currentLegacyVersion)
            assertFalse(hasPendingLegacyMaterials(fetcher))
            assertTrue(
                FilamentRenderPolicy.shouldRunSceneSync(
                    nowMs = 1_000L,
                    lastSyncMs = 1_000L,
                    sceneVersionChanged = false,
                    forceSync = currentLegacyVersion != lastLegacyVersion,
                    gpuOverloaded = true,
                    batterySaver = true,
                ),
            )
            lastLegacyVersion = currentLegacyVersion

            // Subsequent idle frame with unchanged version does not force a sync.
            assertFalse(
                FilamentRenderPolicy.shouldRunSceneSync(
                    nowMs = 1_016L,
                    lastSyncMs = 1_000L,
                    sceneVersionChanged = false,
                    forceSync = resolveLegacyMaterialCompletionVersion(fetcher) != lastLegacyVersion,
                    gpuOverloaded = false,
                    batterySaver = false,
                ),
            )

            // clear() bumps completionVersion and triggers an immediate sync.
            fetcher.clear()
            val afterClearVersion = resolveLegacyMaterialCompletionVersion(fetcher)
            assertNotEquals(lastLegacyVersion, afterClearVersion)
            assertFalse(hasPendingLegacyMaterials(fetcher))
            assertTrue(
                FilamentRenderPolicy.shouldRunSceneSync(
                    nowMs = 1_016L,
                    lastSyncMs = 1_016L,
                    sceneVersionChanged = false,
                    forceSync = afterClearVersion != lastLegacyVersion,
                    gpuOverloaded = false,
                    batterySaver = false,
                ),
            )
        } finally {
            scope.cancel()
        }
    }
}
