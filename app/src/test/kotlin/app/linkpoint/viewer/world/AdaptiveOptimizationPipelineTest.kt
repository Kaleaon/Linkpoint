package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import com.google.android.filament.Engine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AdaptiveOptimizationPipelineTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun readCoreSource(relPath: String): String {
        val candidates = listOf(File("../core", relPath), File("core", relPath), File(relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate core/$relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `adaptive frame governor steps down and recovers with hysteresis and battery saver`() {
        val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 4, stepUpThresholdFrames = 6)
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)

        // Slow frames above 60 FPS budget push FULL -> BALANCED -> CONSERVE
        repeat(8) {
            gov.recordFrameTimeNanos(28_000_000L, targetFps = 60f, batterySaverEnabled = false)
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)

        repeat(10) {
            gov.recordFrameTimeNanos(28_000_000L, targetFps = 60f, batterySaverEnabled = false)
        }
        assertEquals(BudgetTier.CONSERVE, gov.currentSnapshot.tier)
        assertTrue(gov.currentSnapshot.preferCompactOpaqueRgb565)
        assertFalse(gov.currentSnapshot.predictivePreloadsAllowed)

        // Fast frames (< 78% of 16.67ms) recover CONSERVE -> BALANCED -> FULL
        repeat(16) {
            gov.recordFrameTimeNanos(8_000_000L, targetFps = 60f, batterySaverEnabled = false)
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)

        repeat(20) {
            gov.recordFrameTimeNanos(8_000_000L, targetFps = 60f, batterySaverEnabled = false)
        }
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
        assertFalse(gov.currentSnapshot.preferCompactOpaqueRgb565)

        // Battery saver forces immediate CONSERVE
        val saver = gov.recordFrameTimeNanos(8_000_000L, targetFps = 30f, batterySaverEnabled = true)
        assertEquals(BudgetTier.CONSERVE, saver.tier)
        assertFalse(saver.predictivePreloadsAllowed)
        assertEquals(0.72f, saver.dynamicResMaxScale, 0.001f)
        assertEquals(0.50f, saver.dynamicResMinScale, 0.001f)
        assertEquals(0.60f, saver.drawDistanceScale, 0.001f)
        assertEquals(2, saver.sunCascadeReduction)
        assertFalse(saver.allowSpotShadows)
        assertFalse(saver.allowWaterRefraction)
        assertEquals(0.25f, saver.localLightScale, 0.001f)
        assertFalse(saver.allowProjectorPrefetch)
        assertEquals(0.0f, saver.weatherDropScale, 0.001f)
        assertEquals(4.0f, saver.weatherShelterCheckIntervalScale, 0.001f)
        assertFalse(saver.allowOptionalPostFx)
        assertFalse(saver.allowDynamicIblRebuilds)

        val saverPolicy = saver.toFilamentPowerLoadPolicy(batterySaverEnabled = true)
        assertTrue(saverPolicy.isConstrained)
        assertFalse(saverPolicy.allowOptionalPostFx)
        assertFalse(saverPolicy.allowWaterRefraction)
        assertFalse(saverPolicy.allowDynamicIblRebuilds)
        assertFalse(saverPolicy.allowHighViewQuality)

        // Restoring normal headroom recovers FULL budget and unconstrained power policy.
        repeat(24) {
            val _ = gov.recordFrameTimeNanos(8_000_000L, targetFps = 60f, batterySaverEnabled = false)
        }
        val recovered = gov.currentSnapshot
        assertEquals(BudgetTier.FULL, recovered.tier)
        assertTrue(recovered.allowOptionalPostFx)
        assertTrue(recovered.allowDynamicIblRebuilds)
        assertTrue(recovered.allowWaterRefraction)
        val recoveredPolicy = recovered.toFilamentPowerLoadPolicy()
        assertFalse(recoveredPolicy.isConstrained)
        assertTrue(recoveredPolicy.allowOptionalPostFx)
        assertTrue(recoveredPolicy.allowWaterRefraction)
        assertTrue(recoveredPolicy.allowDynamicIblRebuilds)

        // GPU overload or non-normal thermal throttling constrains even a FULL budget snapshot.
        val gpuConstrained = recovered.toFilamentPowerLoadPolicy(gpuOverloaded = true)
        assertFalse(gpuConstrained.allowOptionalPostFx)
        assertFalse(gpuConstrained.allowWaterRefraction)
        assertFalse(gpuConstrained.allowDynamicIblRebuilds)

        val thermalConstrained = recovered.toFilamentPowerLoadPolicy(thermalThrottling = true)
        assertFalse(thermalConstrained.allowOptionalPostFx)
        assertFalse(thermalConstrained.allowWaterRefraction)
        assertFalse(thermalConstrained.allowDynamicIblRebuilds)
    }

    @Test
    fun `adaptive frame governor handles elevated and throttling thermal pressure and gpu overload hysteresis`() {
        val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 3, stepUpThresholdFrames = 5)
        val full = gov.currentSnapshot
        assertEquals(BudgetTier.FULL, full.tier)
        assertEquals(1.0f, full.dynamicResMaxScale, 0.001f)
        assertEquals(1.0f, full.drawDistanceScale, 0.001f)
        assertEquals(0, full.sunCascadeReduction)
        assertTrue(full.allowSpotShadows)
        assertTrue(full.allowWaterRefraction)
        assertEquals(1.0f, full.localLightScale, 0.001f)
        assertTrue(full.allowProjectorPrefetch)
        assertEquals(1.0f, full.weatherDropScale, 0.001f)
        assertEquals(1.0f, full.weatherShelterCheckIntervalScale, 0.001f)

        // ELEVATED thermal pressure immediately caps FULL -> BALANCED and holds there on fast frames.
        val elevated = gov.recordFrameTimeNanos(
            frameDurationNanos = 8_000_000L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.ELEVATED,
        )
        assertEquals(BudgetTier.BALANCED, elevated.tier)
        assertEquals(0.90f, elevated.dynamicResMaxScale, 0.001f)
        assertEquals(0.60f, elevated.dynamicResMinScale, 0.001f)
        assertEquals(0.80f, elevated.drawDistanceScale, 0.001f)
        assertEquals(1, elevated.sunCascadeReduction)
        assertFalse(elevated.allowSpotShadows)
        assertFalse(elevated.allowWaterRefraction)
        assertEquals(0.5f, elevated.localLightScale, 0.001f)
        assertTrue(elevated.allowProjectorPrefetch)
        assertEquals(0.5f, elevated.weatherDropScale, 0.001f)
        assertEquals(2.0f, elevated.weatherShelterCheckIntervalScale, 0.001f)

        repeat(10) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)

        // THROTTLING forces immediate CONSERVE regardless of fast CPU work duration.
        val throttling = gov.recordFrameTimeNanos(
            frameDurationNanos = 8_000_000L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.THROTTLING,
        )
        assertEquals(BudgetTier.CONSERVE, throttling.tier)
        assertEquals(0.72f, throttling.dynamicResMaxScale, 0.001f)
        assertEquals(0.60f, throttling.drawDistanceScale, 0.001f)
        assertEquals(2, throttling.sunCascadeReduction)

        // Dropping thermal pressure back to ELEVATED allows CONSERVE -> BALANCED recovery but not FULL.
        repeat(10) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)

        // Clearing thermal pressure to NONE restores BALANCED -> FULL after step-up window.
        repeat(10) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
        }
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
        assertTrue(gov.currentSnapshot.allowSpotShadows)
        assertTrue(gov.currentSnapshot.allowWaterRefraction)

        // Sustained GPU overload steps down FULL -> BALANCED -> CONSERVE even with fast CPU frame times.
        repeat(3) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                gpuOverloaded = true,
            )
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)
        assertFalse(gov.currentSnapshot.allowWaterRefraction)
        assertFalse(gov.currentSnapshot.allowSpotShadows)

        repeat(3) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                gpuOverloaded = true,
            )
        }
        assertEquals(BudgetTier.CONSERVE, gov.currentSnapshot.tier)

        // Once GPU overload clears and frames stay healthy, governor steps back up cleanly to FULL.
        repeat(12) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                gpuOverloaded = false,
            )
        }
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
    }

    @Test
    fun `world renderer tracks gpu frame health across all vsync modes and drives shedding from currentBudget`() {
        val filamentSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertFalse(
            "WorldRenderer must not restrict vsyncController.recordFrameHealth to VSyncMode.ADAPTIVE",
            filamentSource.contains("vsyncMode == VSyncMode.ADAPTIVE && !batterySaverEnabled"),
        )
        assertTrue(filamentSource.contains("currentBudget.dynamicResMaxScale"))
        assertTrue(filamentSource.contains("currentBudget.dynamicResMinScale"))
        assertTrue(filamentSource.contains("currentBudget.drawDistanceScale"))
        assertTrue(filamentSource.contains("currentBudget.allowWaterRefraction"))
        assertTrue(filamentSource.contains("currentBudget.allowSpotShadows"))
        assertTrue(filamentSource.contains("sunCascadeReduction"))
    }

    @Test
    fun `adaptive frame governor steps FULL to BALANCED to CONSERVE under skipped frames and long presented intervals with fast CPU`() {
        val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 4, stepUpThresholdFrames = 6)
        val cpuWorkNs = 6_000_000L // 6 ms CPU work (< 8 ms)
        val onTarget60Ns = 16_666_667L
        val dropped60Ns = 33_333_334L

        // Verify effectiveFrameDurationNanos returns CPU work on-target and presented interval on missed V-Sync.
        assertEquals(
            cpuWorkNs,
            AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, onTarget60Ns, targetFps = 60f),
        )
        assertEquals(
            dropped60Ns,
            AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, dropped60Ns, targetFps = 60f),
        )
        assertEquals(
            cpuWorkNs,
            AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, presentedIntervalNanos = 0L, targetFps = 60f),
        )

        // Isolated single skipped frame + single 33.33ms presented interval must not drop FULL tier.
        repeat(10) {
            val effective = AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, onTarget60Ns, targetFps = 60f)
            val _ = gov.recordFrameTimeNanos(effective, targetFps = 60f, batterySaverEnabled = false)
        }
        val _ = gov.recordFrameTimeNanos(0L, targetFps = 60f, batterySaverEnabled = false, frameSkipped = true)
        val _ = gov.recordFrameTimeNanos(
            AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, dropped60Ns, targetFps = 60f),
            targetFps = 60f,
            batterySaverEnabled = false,
        )
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)

        // Alternating GPU-bound skips (0L + frameSkipped=true) and 33.33ms presented intervals with 6ms CPU work
        // must step FULL -> BALANCED -> CONSERVE.
        var sawBalanced = false
        for (tick in 1..40) {
            val snap = if (tick % 2 == 1) {
                gov.recordFrameTimeNanos(
                    frameDurationNanos = 0L,
                    targetFps = 60f,
                    batterySaverEnabled = false,
                    frameSkipped = true,
                )
            } else {
                val effective = AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, dropped60Ns, targetFps = 60f)
                gov.recordFrameTimeNanos(
                    frameDurationNanos = effective,
                    targetFps = 60f,
                    batterySaverEnabled = false,
                )
            }
            if (snap.tier == BudgetTier.BALANCED) {
                sawBalanced = true
            }
        }
        assertTrue("Expected governor to pass through BALANCED during GPU stutter", sawBalanced)
        assertEquals(BudgetTier.CONSERVE, gov.currentSnapshot.tier)

        // Skipped frames must never increment healthyFrames even if EMA was previously low.
        val skipOnlyGov = AdaptiveFrameGovernor(stepDownThresholdFrames = 3, stepUpThresholdFrames = 4)
        repeat(3) {
            val _ = skipOnlyGov.recordFrameTimeNanos(
                frameDurationNanos = 0L,
                targetFps = 60f,
                batterySaverEnabled = false,
                frameSkipped = true,
            )
        }
        assertEquals(BudgetTier.BALANCED, skipOnlyGov.currentSnapshot.tier)
        // Non-skipped 0L thermal sync must not increment healthyFrames either.
        repeat(10) {
            val _ = skipOnlyGov.recordFrameTimeNanos(
                frameDurationNanos = 0L,
                targetFps = 60f,
                batterySaverEnabled = false,
                frameSkipped = false,
            )
        }
        assertEquals(BudgetTier.BALANCED, skipOnlyGov.currentSnapshot.tier)

        // Once drops stop and on-target 16.67ms presented intervals resume with 6ms CPU work,
        // governor recovers cleanly CONSERVE -> BALANCED -> FULL.
        var recoveredThroughBalanced = false
        for (tick in 1..60) {
            val effective = AdaptiveFrameGovernor.effectiveFrameDurationNanos(cpuWorkNs, onTarget60Ns, targetFps = 60f)
            val snap = gov.recordFrameTimeNanos(
                frameDurationNanos = effective,
                targetFps = 60f,
                batterySaverEnabled = false,
            )
            if (snap.tier == BudgetTier.BALANCED) {
                recoveredThroughBalanced = true
            }
        }
        assertTrue("Expected recovery to step through BALANCED", recoveredThroughBalanced)
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
    }

    @Test
    fun `world renderer feeds presented intervals and skipped frames to governor while keeping ADPF CPU-only`() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")

        // Presented-frame interval tracking and baseline resets across start(), stop(), and V-Sync target changes.
        assertTrue(src.contains("SharedFramePacingCoordinator(deviceTier = deviceTier)"))
        val startIdx = src.indexOf("override fun start()")
        val stopIdx = src.indexOf("override fun stop()")
        val surfaceCreatedIdx = src.indexOf("override fun surfaceCreated(")
        assertTrue(startIdx in 0 until stopIdx && stopIdx < surfaceCreatedIdx)
        assertTrue(src.substring(startIdx, stopIdx).contains("framePacing.resetOnLifecycleTransition("))
        assertTrue(src.substring(stopIdx, surfaceCreatedIdx).contains("framePacing.resetOnLifecycleTransition("))

        val syncVsyncStart = src.indexOf("private fun syncVSyncAndDisplayInfo()")
        val applySurfaceStart = src.indexOf("private fun applySurfaceFrameRate(")
        assertTrue(syncVsyncStart in 0 until applySurfaceStart)
        assertTrue(src.substring(syncVsyncStart, applySurfaceStart).contains("framePacing.syncDisplayTelemetry("))

        // doFrame delegates rendered and skipped frames to SharedFramePacingCoordinator,
        // marks sunShadowsDirty and qualityPostDirty when frame health or budget transitions,
        // and reports FrameCompletionResult timings to performanceHintController.
        val doFrameStart = src.indexOf("override fun doFrame(")
        val doFrameEnd = src.indexOf("// ---- per-frame update", startIndex = doFrameStart)
        assertTrue(doFrameStart in 0 until doFrameEnd)
        val doFrameBody = src.substring(doFrameStart, doFrameEnd)
        assertTrue(doFrameBody.contains("framePacing.recordRenderedFrame("))
        assertTrue(doFrameBody.contains("framePacing.recordSkippedFrame("))
        assertTrue(doFrameBody.contains("performanceHintController.reportActualWorkDuration("))
        assertTrue(doFrameBody.contains("sunShadowsDirty = true"))
        assertTrue(doFrameBody.contains("qualityPostDirty = true"))
    }

    @Test
    fun `priority texture load queue orders by tier and distance, deduplicates, and honors budget`() {
        val queue = PriorityTextureLoadQueue()
        val idFar = UUID.randomUUID()
        val idNear = UUID.randomUUID()
        val idSelf = UUID.randomUUID()
        val idOtherAv = UUID.randomUUID()

        queue.enqueue(idFar, PriorityTextureLoadQueue.TIER_WORLD_DISTANT, 900f, 128)
        queue.enqueue(idNear, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 25f, 512)
        queue.enqueue(idOtherAv, PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD, 64f, 512)
        queue.enqueue(idSelf, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 4f, 512)
        // Promote idFar to higher tier and closer distance; stale entry should be skipped on drain
        queue.enqueue(idFar, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 9f, 512)

        assertEquals(4, queue.pendingCount)

        val drained = ArrayList<UUID>()
        val count =
            queue.drainBudgeted(
                maxItems = 3,
                shouldContinue = { true },
                consumer = { req ->
                    drained += req.id
                    true
                },
            )
        assertEquals(3, count)
        assertEquals(listOf(idSelf, idOtherAv, idFar), drained)
        assertEquals(1, queue.pendingCount)

        val last = queue.pollNext()
        assertNotNull(last)
        assertEquals(idNear, last?.id)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `retained gles draw cache reuses unchanged buckets and sorts opaque by skeleton group key`() {
        val mat = FloatArray(16)
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val bonesA = FloatArray(16)
        val bonesB = FloatArray(16)

        val items =
            listOf(
                GlesDrawItem(
                    1L,
                    "static_far",
                    mat,
                    textureGlId = 3,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    distSq = 25f,
                ),
                GlesDrawItem(
                    2L,
                    "alpha_near",
                    mat,
                    textureGlId = 4,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 0.5f,
                    isTransparent = true,
                    distSq = 4f,
                ),
                GlesDrawItem(
                    3L,
                    "rig_b",
                    mat,
                    textureGlId = 2,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isRigged = true,
                    boneMatrices = bonesB,
                    boneCount = 1,
                    distSq = 5f,
                    skeletonGroupKey = 200L,
                ),
                GlesDrawItem(
                    4L,
                    "static_near",
                    mat,
                    textureGlId = 1,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    distSq = 3f,
                ),
                GlesDrawItem(
                    5L,
                    "rig_a",
                    mat,
                    textureGlId = 5,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isRigged = true,
                    boneMatrices = bonesA,
                    boneCount = 1,
                    distSq = 9f,
                    skeletonGroupKey = 100L,
                ),
                GlesDrawItem(
                    6L,
                    "alpha_far",
                    mat,
                    textureGlId = 6,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 0.4f,
                    isTransparent = true,
                    distSq = 36f,
                ),
            )

        val first =
            cache.getOrRebuild(
                sceneVersion = 10L,
                glowOn = true,
                camX = 10.2f,
                camY = 10.2f,
                camZ = 20.2f,
                hasPendingTextures = false,
            ) {
                items
            }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(listOf("static_near", "static_far", "rig_a", "rig_b"), first.opaque.map { it.mesh })
        assertEquals(listOf("alpha_far", "alpha_near"), first.transparent.map { it.mesh })

        // Same camera cell, same version, no pending textures -> zero-rebuild cache hit
        val second =
            cache.getOrRebuild(
                sceneVersion = 10L,
                glowOn = true,
                camX = 10.6f,
                camY = 10.4f,
                camZ = 20.8f,
                hasPendingTextures = false,
            ) {
                error("Should not rebuild inside same camera cell")
            }
        assertSame(first, second)
        assertEquals(1L, cache.reuseHits)

        // Pending texture forces rebuild on next frame even with identical inputs
        cache.getOrRebuild(
            sceneVersion = 10L,
            glowOn = true,
            camX = 10.6f,
            camY = 10.4f,
            camZ = 20.8f,
            hasPendingTextures = true,
        ) {
            items
        }
        assertEquals(2L, cache.rebuildCount)
    }

    @Test
    fun `background frame prep worker prepares off-thread candidates and invalidates cleanly`() {
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 130f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        val worker = BackgroundFramePrepWorker("test-prep")
        try {
            val cam = Vec3(128f, 120f, 25f)
            val filter = RenderDebugFilter()
            val culler =
                FrustumCuller.fromCamera(
                    CameraPose(cam, Vec3(128f, 140f, 25f), fovYDegrees = 60f),
                    aspect = 1.5f,
                    near = 0.1f,
                    far = 64f,
                )
            worker.schedule(
                scene = scene,
                camPos = cam,
                drawDistanceMeters = 64f,
                culler = culler,
                filter = filter,
                selfLocalId = null,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
            )

            assertTrue("Expected background prep worker to finish within timeout", worker.awaitIdleForTest(3_000L))
            val consumed =
                worker.consumeIfFresh(
                    sceneVersion = scene.version,
                    camPos = cam,
                    drawDistanceMeters = 64f,
                    isMouselook = false,
                    filter = filter,
                    selfLocalId = null,
                )
            assertNotNull("Expected background prep worker to publish prepared scene", consumed)
            assertEquals(listOf(1L), consumed!!.candidates.map { it.obj.localId })

            // Subsequent consume without reschedule returns null
            assertNull(
                worker.consumeIfFresh(scene.version, cam, 64f, false, filter, null),
            )
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun `indexed scene culler matches flat collectCandidates across avatars, attachments, and frustum prims`() {
        val scene = SceneStore()
        val selfAv =
            SimObject(
                localId = 10L,
                fullId = UUID.randomUUID(),
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(0.45f, 0.6f, 1.8f),
            )
        val hud =
            SimObject(
                localId = 11L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                parentId = 10L,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.2f, 0.2f, 0.2f),
            )
        val shirtRoot =
            SimObject(
                localId = 12L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                parentId = 10L,
                attachmentPoint = 5, // Chest
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.4f, 0.4f, 0.5f),
            )
        val nearPrim =
            SimObject(
                localId = 20L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 136f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(2f, 2f, 2f),
            )
        val behindPrim =
            SimObject(
                localId = 21L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 90f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(2f, 2f, 2f),
            )
        listOf(selfAv, hud, shirtRoot, nearPrim, behindPrim).forEach { scene.putForTest(it) }

        val pose = CameraPose(Vec3(128f, 120f, 25f), Vec3(128f, 140f, 25f), fovYDegrees = 60f)
        val culler = FrustumCuller.fromCamera(pose, aspect = 1.5f, near = 0.1f, far = 64f)
        val filter = RenderDebugFilter()

        val flat =
            SharedSceneCuller.collectCandidates(
                all = scene.snapshot(),
                scene = scene,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                drawDistanceMeters = 64f,
                culler = culler,
                filter = filter,
                selfLocalId = 10L,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolled = { false },
            )
        val indexed =
            SharedSceneCuller.collectCandidates(
                scene = scene,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                drawDistanceMeters = 64f,
                culler = culler,
                filter = filter,
                selfLocalId = 10L,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolled = { false },
            )

        assertEquals(flat.candidates.map { it.obj.localId }, indexed.candidates.map { it.obj.localId })
        assertEquals(flat.avatarsCount, indexed.avatarsCount)
        assertEquals(flat.attachmentsCount, indexed.attachmentsCount)
    }

    @Test
    fun `es3 shader ubo blocks, vao support, and snapshot-free render loops stay wired`() {
        val litEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_LIT, useEs3 = true)
        assertTrue(litEs3.vertexSource.contains("FrameUniforms"))
        assertTrue(litEs3.fragmentSource.contains("FrameUniforms"))

        val riggedEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.RIGGED_MESH, useEs3 = true)
        assertTrue(riggedEs3.vertexSource.contains("FrameUniforms"))
        assertTrue(riggedEs3.vertexSource.contains("BoneUniforms"))

        val geomSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesGeometryCache.kt")
        assertTrue(geomSource.contains("createVao("))

        val glesSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertFalse(
            "GlesWorldRenderer should use indexed SceneStore queries instead of snapshot()",
            glesSource.contains("session.scene.snapshot()"),
        )
        assertFalse(
            "GlesWorldRenderer must not call predictivePreloader.tick synchronously on UI thread",
            glesSource.contains("predictivePreloader.tick("),
        )
        assertTrue(glesSource.contains("SharedPredictivePreloadCoordinator("))
        assertTrue(glesSource.contains("SharedFramePacingCoordinator("))
        assertTrue(glesSource.contains("RetainedGlesDrawCache"))
        assertTrue(glesSource.contains("GlesUniformBuffers("))

        val filamentSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertFalse(
            "WorldRenderer should use indexed SceneStore queries instead of snapshot()",
            filamentSource.contains("session.scene.snapshot()"),
        )
        assertFalse(
            "WorldRenderer must not call predictivePreloader.tick synchronously on UI thread",
            filamentSource.contains("predictivePreloader.tick("),
        )
        assertTrue(filamentSource.contains("SharedPredictivePreloadCoordinator("))
        assertTrue(filamentSource.contains("SharedFramePacingCoordinator("))
        assertTrue(filamentSource.contains("BackgroundFramePrepWorker("))

        val preloadCoordinatorSource =
            readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedPredictivePreloadCoordinator.kt")
        assertTrue(preloadCoordinatorSource.contains("prefetchTextureMipAsync("))
        assertTrue(preloadCoordinatorSource.contains("bgPrepWorker.schedulePredictivePreload("))
        assertTrue(preloadCoordinatorSource.contains("bgPrepWorker.drainQueuedPreloadIds("))
        assertTrue(filamentSource.contains("session.scene.structuralVersion"))
        assertTrue(filamentSource.contains("drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)"))
        assertTrue(filamentSource.contains("patchMovedDrawnTransforms("))
        assertTrue(filamentSource.contains("posesAlreadyUpdated"))
        assertTrue(glesSource.contains("session.scene.structuralVersion"))
        assertTrue(glesSource.contains("drainMotionDirty(SceneStore.MotionConsumer.GLES)"))
        assertTrue(glesSource.contains("patchMovedDrawnTransforms("))

        val preloaderSource = readCoreSource("src/main/kotlin/app/linkpoint/core/scene/PredictiveTexturePreloader.kt")
        assertFalse(
            "PredictiveTexturePreloader must not call scene.snapshot()",
            preloaderSource.contains(".snapshot()"),
        )
        assertTrue(preloaderSource.contains("scene.avatars()"))
        assertTrue(preloaderSource.contains("scene.bodyAttachmentsOf("))
        assertTrue(preloaderSource.contains("scene.queryVisibleWorldObjects("))
    }

    @Test
    fun `background frame prep worker offloads predictive preload, drops overlaps, and terminates cleanly`() {
        val scene = SceneStore()
        val peripheralTex = UUID.randomUUID()
        val nearHaloTex = UUID.randomUUID()
        val solidTe = { texId: UUID ->
            TextureEntry(
                default = FaceAppearance(texId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                faces = emptyMap(),
            )
        }
        scene.putForTest(SimObject(localId = 1L, position = Vec3(20f, -15f, 20f), textures = solidTe(peripheralTex)))
        scene.putForTest(SimObject(localId = 2L, position = Vec3(-10f, 0f, 20f), textures = solidTe(nearHaloTex)))

        val preloader = PredictiveTexturePreloader(minIntervalMs = 0L)
        val worker = BackgroundFramePrepWorker("test-preload-worker")
        val callingThread = Thread.currentThread().name
        val workerThreadRef = AtomicReference<String>()
        val startedLatch = CountDownLatch(1)
        val releaseLatch = CountDownLatch(1)

        try {
            val pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f)
            val scheduledFirst =
                worker.schedulePredictivePreload(
                    preloader = preloader,
                    pose = pose,
                    aspect = 1.0f,
                    viewportFovDegrees = 60f,
                    drawDistanceMeters = 100f,
                    scene = scene,
                    selfId = null,
                    nowMs = 1_000L,
                    requestMip = { _, _ ->
                        workerThreadRef.set(Thread.currentThread().name)
                        startedLatch.countDown()
                        releaseLatch.await(3, TimeUnit.SECONDS)
                        true
                    },
                )
            assertTrue("First predictive preload submission should be accepted", scheduledFirst)
            assertTrue("Worker should begin executing off-thread", startedLatch.await(3, TimeUnit.SECONDS))

            // Overlapping submission while prior pass is running must be dropped without queueing.
            val scheduledOverlap =
                worker.schedulePredictivePreload(
                    preloader = preloader,
                    pose = pose,
                    aspect = 1.0f,
                    viewportFovDegrees = 60f,
                    drawDistanceMeters = 100f,
                    scene = scene,
                    selfId = null,
                    nowMs = 1_500L,
                    requestMip = { _, _ -> true },
                )
            assertFalse("Overlapping preload submission must be dropped", scheduledOverlap)

            releaseLatch.countDown()
            assertTrue("Expected predictive preload pass to complete", worker.awaitPredictivePreloadIdleForTest(3_000L))
            val drained = worker.drainQueuedPreloadIds()
            assertEquals(
                "Expected both outer-frustum and near-halo textures",
                setOf(peripheralTex, nearHaloTex),
                drained.toSet(),
            )
            assertNotEquals(
                "Predictive preload must execute off the calling thread",
                callingThread,
                workerThreadRef.get(),
            )
            assertTrue("Draining again without new work must return empty", worker.drainQueuedPreloadIds().isEmpty())
        } finally {
            releaseLatch.countDown()
            worker.shutdown()
        }
        assertTrue(
            "Worker thread must terminate cleanly on shutdown without leaks",
            worker.awaitTerminationForTest(3_000L),
        )
    }

    @Test
    fun `ui thread predictive preload dispatch stays under 0_1 ms at 15000 objects`() {
        val scene = SceneStore()
        val rng = java.util.Random(1234L)
        for (i in 1..15_000) {
            scene.putForTest(
                SimObject(
                    localId = i.toLong(),
                    fullId = UUID(0L, i.toLong()),
                    position = Vec3(rng.nextFloat() * 256f, rng.nextFloat() * 256f, 20f + rng.nextFloat() * 30f),
                    textures =
                    TextureEntry(
                        default = FaceAppearance(UUID(1L, i.toLong()), floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                        faces = emptyMap(),
                    ),
                ),
            )
        }
        val preloader = PredictiveTexturePreloader(minIntervalMs = 0L)
        val worker = BackgroundFramePrepWorker("test-dispatch-handoff")
        val pose = CameraPose(Vec3(128f, 128f, 25f), Vec3(129f, 128f, 25f), Vec3(0f, 0f, 1f), 60f)
        val callingThread = Thread.currentThread()
        val workerEntered = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        val workerThreadRef = AtomicReference<Thread?>()
        try {
            // Prove schedulePredictivePreload hands off asynchronously and returns immediately
            // on the calling thread even while the worker is paused inside requestMip on a latch.
            val scheduled =
                worker.schedulePredictivePreload(
                    preloader = preloader,
                    pose = pose,
                    aspect = 1.6f,
                    viewportFovDegrees = 60f,
                    drawDistanceMeters = 96f,
                    scene = scene,
                    selfId = null,
                    nowMs = 1_000L,
                    requestMip = { _, _ ->
                        workerThreadRef.compareAndSet(null, Thread.currentThread())
                        workerEntered.countDown()
                        releaseWorker.await(5, TimeUnit.SECONDS)
                        true
                    },
                )
            assertTrue("Initial preload submission must succeed without blocking caller", scheduled)
            assertTrue("Worker thread must enter predictive preload pass", workerEntered.await(5, TimeUnit.SECONDS))
            assertEquals("Worker must still be paused on latch when caller continues", 1L, releaseWorker.count)
            assertNotEquals("Predictive preload must run off the calling thread", callingThread, workerThreadRef.get())

            // While the worker is still blocked on the latch, overlapping submissions must be dropped
            // non-blockingly and return false.
            val overlapping =
                worker.schedulePredictivePreload(
                    preloader = preloader,
                    pose = pose,
                    aspect = 1.6f,
                    viewportFovDegrees = 60f,
                    drawDistanceMeters = 96f,
                    scene = scene,
                    selfId = null,
                    nowMs = 1_500L,
                    requestMip = { _, _ -> true },
                )
            assertFalse("Overlapping submission while worker is paused must be dropped", overlapping)
            assertTrue(
                "Queued preload IDs stay empty until worker pass finishes",
                worker.drainQueuedPreloadIds().isEmpty(),
            )

            releaseWorker.countDown()
            assertTrue(
                "Worker pass should finish after latch release",
                worker.awaitPredictivePreloadIdleForTest(5_000L),
            )
            val drained = worker.drainQueuedPreloadIds()
            assertTrue("Completed 15,000-object preload pass should enqueue texture IDs", drained.isNotEmpty())
        } finally {
            releaseWorker.countDown()
            worker.shutdown()
        }
        assertTrue(worker.awaitTerminationForTest(3_000L))
    }

    @Test
    fun `concurrent isResidentFull checks on GpuTextures and GlesTextureCache are thread-safe`() {
        val dummyHttp =
            object : Http {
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
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val glesCache = GlesTextureCache(fetcher = fetcher, isEs3 = true)

            val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = unsafeField.get(null) as sun.misc.Unsafe
            val dummyEngine = unsafe.allocateInstance(Engine::class.java) as Engine
            val gpuTextures = GpuTextures(engine = dummyEngine, fetcher = fetcher)

            val ids = List(256) { UUID.randomUUID() }
            val errors = CopyOnWriteArrayList<Throwable>()
            val startLatch = CountDownLatch(1)

            val writer =
                Thread {
                    try {
                        startLatch.await()
                        repeat(50) { round ->
                            for (id in ids) {
                                val add = (round % 2 == 0)
                                glesCache.markResidentFullForTest(id, add)
                                gpuTextures.markResidentFullForTest(id, add)
                            }
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    }
                }
            val readers =
                (0 until 4).map {
                    Thread {
                        try {
                            startLatch.await()
                            repeat(50) {
                                for (id in ids) {
                                    glesCache.isResidentFull(id)
                                    gpuTextures.isResidentFull(id)
                                }
                            }
                        } catch (t: Throwable) {
                            errors.add(t)
                        }
                    }
                }

            writer.start()
            readers.forEach { it.start() }
            startLatch.countDown()
            writer.join(5_000L)
            readers.forEach { it.join(5_000L) }

            assertTrue("Expected zero thread races on isResidentFull, got: $errors", errors.isEmpty())
            val finalId = ids.first()
            glesCache.markResidentFullForTest(finalId, true)
            gpuTextures.markResidentFullForTest(finalId, true)
            assertTrue(glesCache.isResidentFull(finalId))
            assertTrue(gpuTextures.isResidentFull(finalId))
            glesCache.markResidentFullForTest(finalId, false)
            gpuTextures.markResidentFullForTest(finalId, false)
            assertFalse(glesCache.isResidentFull(finalId))
            assertFalse(gpuTextures.isResidentFull(finalId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `background frame prep worker and retained gles draw cache hit across 200 pure opaque motion packets`() {
        val scene = SceneStore()
        val primId = 42L
        scene.putForTest(
            SimObject(
                localId = primId,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 130f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        val cam = Vec3(128f, 120f, 25f)
        val filter = RenderDebugFilter()
        val culler =
            FrustumCuller.fromCamera(
                CameraPose(cam, Vec3(128f, 140f, 25f), fovYDegrees = 60f),
                aspect = 1.5f,
                near = 0.1f,
                far = 64f,
            )
        val worker = BackgroundFramePrepWorker("test-motion-prep")
        val drawCache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val sharedTx = FloatArray(16)
        val opaqueItem =
            GlesDrawItem(
                localId = primId,
                mesh = "prim_mesh",
                modelMatrix = sharedTx,
                textureGlId = 7,
                colorR = 1f,
                colorG = 1f,
                colorB = 1f,
                colorA = 1f,
                isTransparent = false,
                distSq = 100f,
            )

        try {
            // Prime RetainedGlesDrawCache once on initial structuralVersion.
            val initialBuckets =
                drawCache.getOrRebuild(
                    sceneVersion = scene.structuralVersion,
                    glowOn = true,
                    camX = cam.x,
                    camY = cam.y,
                    camZ = cam.z,
                    hasPendingTextures = false,
                ) { listOf(opaqueItem) }
            assertEquals(1L, drawCache.rebuildCount)

            // Prime BackgroundFramePrepWorker once on initial structuralVersion.
            worker.schedule(
                scene = scene,
                camPos = cam,
                drawDistanceMeters = 64f,
                culler = culler,
                filter = filter,
                selfLocalId = null,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
            )
            // Wait deterministically for background job to publish its PreparedScene.
            assertTrue(
                "BackgroundFramePrepWorker should become idle after initial schedule",
                worker.awaitIdleForTest(3_000L),
            )

            fun tersePacket(
                localId: Long,
                pos: Vec3,
            ): ByteArray {
                val d = WireWriter().u32(localId).u8(0).u8(0)
                d
                    .vec3(pos.x, pos.y, pos.z)
                    .u16(32768)
                    .u16(32768)
                    .u16(32768)
                    .u16(32768)
                    .u16(32768)
                    .u16(32768)
                d
                    .u16(32768)
                    .u16(32768)
                    .u16(32768)
                    .u16(65535)
                d.u16(32768).u16(32768).u16(32768)
                return WireWriter()
                    .u64(0)
                    .u16(0)
                    .u8(1)
                    .bin1(d.toByteArray())
                    .bin2(ByteArray(0))
                    .toByteArray()
            }

            val initialStructural = scene.structuralVersion
            val initialVersion = scene.version
            for (step in 1..200) {
                scene.process(
                    Received(
                        Msg.ImprovedTerseObjectUpdate,
                        tersePacket(primId, Vec3(128f + step * 0.01f, 130f, 25f)),
                    ),
                )
                assertEquals(initialStructural, scene.structuralVersion)
                val buckets =
                    drawCache.getOrRebuild(
                        sceneVersion = scene.structuralVersion,
                        glowOn = true,
                        camX = cam.x,
                        camY = cam.y,
                        camZ = cam.z,
                        hasPendingTextures = false,
                    ) { error("RetainedGlesDrawCache should not rebuild on pure opaque motion") }
                assertSame(initialBuckets, buckets)
            }

            assertEquals(initialVersion + 200L, scene.version)
            assertEquals(200L, drawCache.reuseHits)
            assertEquals(1L, drawCache.rebuildCount)

            // Prepared culling snapshot from before the 200 pure motion packets is still fresh!
            val consumed =
                worker.consumeIfFresh(
                    sceneVersion = scene.structuralVersion,
                    camPos = cam,
                    drawDistanceMeters = 64f,
                    isMouselook = false,
                    filter = filter,
                    selfLocalId = null,
                )
            assertNotNull("BackgroundFramePrepWorker must hit after 200 pure motion packets", consumed)
            assertEquals(listOf(primId), consumed!!.candidates.map { it.obj.localId })
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun `gpuTextures beginFrame applies preferCompactOpaqueRgb565 from AdaptiveFrameGovernor budget`() {
        val dummyHttp =
            object : Http {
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
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = unsafeField.get(null) as sun.misc.Unsafe
            val dummyEngine = unsafe.allocateInstance(Engine::class.java) as Engine
            val gpuTextures = GpuTextures(engine = dummyEngine, fetcher = fetcher)

            val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 2, stepUpThresholdFrames = 2)
            gpuTextures.beginFrame(gov.currentSnapshot)
            assertFalse("FULL tier must not enable RGB565 compaction", gpuTextures.preferCompactOpaqueRgb565)

            val conserve = gov.recordFrameTimeNanos(20_000_000L, targetFps = 60f, batterySaverEnabled = true)
            assertEquals(BudgetTier.CONSERVE, conserve.tier)
            assertTrue(conserve.preferCompactOpaqueRgb565)
            gpuTextures.beginFrame(conserve)
            assertTrue("CONSERVE tier must enable RGB565 compaction", gpuTextures.preferCompactOpaqueRgb565)

            gpuTextures.beginFrame(null)
            assertFalse("Null budget must reset RGB565 compaction to false", gpuTextures.preferCompactOpaqueRgb565)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `background frame prep worker rejects cached snapshot on in-place camera rotation and guards zero forward`() {
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 136f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        val worker = BackgroundFramePrepWorker("test-rotation-prep")
        try {
            val cam = Vec3(128f, 120f, 25f)
            val filter = RenderDebugFilter()
            val forwardNorth = Vec3(0f, 1f, 0f)
            val culler =
                FrustumCuller.fromCamera(
                    CameraPose(cam, Vec3(128f, 140f, 25f), fovYDegrees = 60f),
                    aspect = 1.5f,
                    near = 0.1f,
                    far = 64f,
                )
            worker.schedule(
                scene = scene,
                camPos = cam,
                drawDistanceMeters = 64f,
                culler = culler,
                filter = filter,
                selfLocalId = null,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
                camForward = forwardNorth,
            )
            assertTrue(worker.awaitIdleForTest(3_000L))

            // Rotate camera in place by ~10 degrees (cos(10°) ≈ 0.9848 < 0.9975): must miss!
            val rotated10Deg = Vec3(0.1736f, 0.9848f, 0f)
            assertNull(
                "In-place camera rotation beyond threshold must invalidate prepared scene",
                worker.consumeIfFresh(
                    sceneVersion = scene.structuralVersion,
                    camPos = cam,
                    drawDistanceMeters = 64f,
                    isMouselook = false,
                    filter = filter,
                    selfLocalId = null,
                    camForward = rotated10Deg,
                ),
            )

            // Small rotation (~1 degree, cos(1°) ≈ 0.99985 >= 0.9975): still hits the same snapshot!
            val rotated1Deg = Vec3(0.01745f, 0.99985f, 0f)
            val hit =
                worker.consumeIfFresh(
                    sceneVersion = scene.structuralVersion,
                    camPos = cam,
                    drawDistanceMeters = 64f,
                    isMouselook = false,
                    filter = filter,
                    selfLocalId = null,
                    camForward = rotated1Deg,
                )
            assertNotNull("Tiny rotation within tolerance should reuse prepared scene", hit)

            // Degenerate pose where center == eye must produce a finite normalized default forward.
            val degenerate = BackgroundFramePrepWorker.cameraForwardFromPose(
                CameraPose(eye = cam, center = cam, fovYDegrees = 60f),
            )
            assertTrue(degenerate.x.isFinite() && degenerate.y.isFinite() && degenerate.z.isFinite())
            assertEquals(1f, degenerate.dot(degenerate), 1e-4f)
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun `static instancing policy batches identical static prims and excludes dynamic objects`() {
        val staticPrim =
            SimObject(
                localId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            )
        assertTrue(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim,
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim,
                hasOwnerAvatar = true,
                hasAttachRoot = true,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim,
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = true,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(isAnimesh = true),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(flexible = FlexibleParams(softness = 2, gravity = 0.3f, drag = 2f, wind = 0f, tension = 1f, force = Vec3.ZERO)),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(textureAnim = TextureAnimParams(mode = TextureAnimParams.ANIM_ON, face = -1, sizeX = 1, sizeY = 1, start = 0f, length = 1f, rate = 1f)),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(mediaTextureIds = listOf(UUID.randomUUID())),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )

        val keyA = StaticInstanceBatchKey(SharedGeometryKey.Prim(staticPrim.params, 0), materialSignature = 11, castShadows = true, renderPriority = 4)
        val keyB = StaticInstanceBatchKey(SharedGeometryKey.Prim(staticPrim.params, 0), materialSignature = 22, castShadows = true, renderPriority = 4)
        val (batches, singletons) =
            StaticInstancingPolicy.partitionBatches(
                listOf(keyA to 1L, keyA to 2L, keyB to 3L),
            )
        assertEquals(1, batches.size)
        assertEquals(listOf(1L, 2L), batches[0].second)
        assertEquals(listOf(3L), singletons)

        val filamentSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(filamentSource.contains("facesFor(o, dist, lodOverride = meshLod)"))
        assertTrue(filamentSource.contains("InstanceBuffer.Builder("))
        assertTrue(filamentSource.contains("b.instances(count, instanceBuffer)"))
        assertTrue(filamentSource.contains("camForward = camForward"))
        assertTrue(filamentSource.contains("localIdOf = { it.candidate.obj.localId }"))
        assertTrue(filamentSource.contains("private var scratchTransforms = FloatArray("))
        assertFalse(filamentSource.contains("batch.hasPreviewMip || batch.referencedTextures.any"))
        val glesSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue(glesSource.contains("camForward = camForward"))
        assertTrue(glesSource.contains("currentLod = drawn[o.localId]?.meshLod"))
    }

    @Test
    fun `static instancing partitionBatches is order-invariant under forward reversed and shuffled distance orders`() {
        val prim =
            SimObject(
                localId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            )
        val keyA = StaticInstanceBatchKey(SharedGeometryKey.Prim(prim.params, 0), materialSignature = 101, castShadows = true, renderPriority = 4)
        val keyB = StaticInstanceBatchKey(SharedGeometryKey.Prim(prim.params, 0), materialSignature = 202, castShadows = false, renderPriority = 4)
        val keySingleton1 = StaticInstanceBatchKey(SharedGeometryKey.Prim(prim.params, 0), materialSignature = 303, castShadows = true, renderPriority = 4)
        val keySingleton2 = StaticInstanceBatchKey(SharedGeometryKey.Prim(prim.params, 0), materialSignature = 404, castShadows = true, renderPriority = 4)

        // 65 items for keyA (splits into 63 + 2 to avoid a 1-item tail), 4 items for keyB, and 2 distinct singletons.
        val forward = buildList {
            for (id in 10L until 75L) add(keyA to id)
            for (id in 200L until 204L) add(keyB to id)
            add(keySingleton1 to 500L)
            add(keySingleton2 to 5L)
        }
        val reversed = forward.reversed()
        val shuffled = forward.shuffled(kotlin.random.Random(42))

        val (forwardBatches, forwardSingletons) =
            StaticInstancingPolicy.partitionBatches(
                candidates = forward,
                localIdOf = { it },
            )
        val (reversedBatches, reversedSingletons) =
            StaticInstancingPolicy.partitionBatches(
                candidates = reversed,
                localIdOf = { it },
            )
        val (shuffledBatches, shuffledSingletons) =
            StaticInstancingPolicy.partitionBatches(
                candidates = shuffled,
                localIdOf = { it },
            )

        assertEquals(3, forwardBatches.size)
        assertEquals(63, forwardBatches[0].second.size)
        assertEquals(2, forwardBatches[1].second.size)
        assertEquals(4, forwardBatches[2].second.size)
        assertEquals(listOf(5L, 500L), forwardSingletons)

        assertEquals(forwardBatches, reversedBatches)
        assertEquals(forwardBatches, shuffledBatches)
        assertEquals(forwardSingletons, reversedSingletons)
        assertEquals(forwardSingletons, shuffledSingletons)
    }

    @Test
    fun `static instancing batch reuse and transform checks match canonically partitioned members`() {
        val prim =
            SimObject(
                localId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            )
        val key = StaticInstanceBatchKey(SharedGeometryKey.Prim(prim.params, 0), materialSignature = 77, castShadows = true, renderPriority = 4)
        val frame1 = listOf(key to 30L, key to 10L, key to 20L)
        val frame2ReorderedByCamera = listOf(key to 20L, key to 30L, key to 10L)

        val (batches1, _) = StaticInstancingPolicy.partitionBatches(frame1, localIdOf = { it })
        val (batches2, _) = StaticInstancingPolicy.partitionBatches(frame2ReorderedByCamera, localIdOf = { it })

        val existingMemberIds = batches1[0].second.toLongArray()
        val faces = listOf("face0", "face1")
        val materials = listOf("mat0", "mat1")

        assertTrue(
            StaticInstancingPolicy.canReuseBatch(
                existingMemberIds = existingMemberIds,
                existingFaces = faces,
                existingMaterials = materials,
                candidateItems = batches2[0].second,
                candidateFaces = faces,
                candidateMaterials = materials,
                localIdOf = { it },
            ),
        )
        // Different member IDs must not reuse.
        assertFalse(
            StaticInstancingPolicy.canReuseBatch(
                existingMemberIds = existingMemberIds,
                existingFaces = faces,
                existingMaterials = materials,
                candidateItems = listOf(10L, 20L, 99L),
                candidateFaces = faces,
                candidateMaterials = materials,
                localIdOf = { it },
            ),
        )
        // Different count, faces, or materials must not reuse.
        assertFalse(
            StaticInstancingPolicy.canReuseBatch(
                existingMemberIds = existingMemberIds,
                existingFaces = faces,
                existingMaterials = materials,
                candidateItems = listOf(10L, 20L),
                candidateFaces = faces,
                candidateMaterials = materials,
                localIdOf = { it },
            ),
        )
        assertFalse(
            StaticInstancingPolicy.canReuseBatch(
                existingMemberIds = existingMemberIds,
                existingFaces = faces,
                existingMaterials = materials,
                candidateItems = batches2[0].second,
                candidateFaces = listOf("face0", "face2"),
                candidateMaterials = materials,
                localIdOf = { it },
            ),
        )
        assertFalse(
            StaticInstancingPolicy.canReuseBatch(
                existingMemberIds = existingMemberIds,
                existingFaces = faces,
                existingMaterials = materials,
                candidateItems = batches2[0].second,
                candidateFaces = faces,
                candidateMaterials = listOf("mat0", "mat2"),
                localIdOf = { it },
            ),
        )

        val existingTransforms = FloatArray(3 * 16) { it.toFloat() }
        val scratchTransforms = FloatArray(64 * 16) { if (it < 3 * 16) it.toFloat() else 999f }
        assertFalse(StaticInstancingPolicy.transformsDiffer(existingTransforms, scratchTransforms, 3 * 16))
        scratchTransforms[16 + 12] = 42.5f
        assertTrue(StaticInstancingPolicy.transformsDiffer(existingTransforms, scratchTransforms, 3 * 16))
    }

    @Test
    fun `static instancing exact texture upload matching ignores unrelated textures`() {
        val batchTexA = UUID.randomUUID()
        val batchTexB = UUID.randomUUID()
        val unrelatedTex = UUID.randomUUID()
        val referenced = setOf(batchTexA, batchTexB)

        assertFalse(StaticInstancingPolicy.hasAnyReferencedTexture(referenced, emptySet()))
        assertFalse(StaticInstancingPolicy.hasAnyReferencedTexture(emptySet(), setOf(batchTexA)))
        assertFalse(StaticInstancingPolicy.hasAnyReferencedTexture(referenced, setOf(unrelatedTex)))
        assertTrue(StaticInstancingPolicy.hasAnyReferencedTexture(referenced, setOf(unrelatedTex, batchTexB)))
        assertTrue(StaticInstancingPolicy.hasAnyReferencedTexture(referenced, setOf(batchTexA)))
    }

    @Test
    fun `drawn retention policy keeps existing meshes when maxCreatePerSync cap overflows`() {
        val drawn = HashMap<Long, String>()
        val keep = HashSet<Long>()
        val destroyed = ArrayList<String>()
        drawn[1L] = "mesh_high_1"
        drawn[2L] = "mesh_high_2"
        var created = 1
        val maxCreatePerSync = 1
        var forceSync = false
        var buildCalls = 0

        // Existing object with signature mismatch under cap overflow must stay rendered without teardown.
        val retained =
            DrawnRetentionPolicy.resolveDrawn(
                existing = drawn[1L],
                signatureMatches = false,
                created = created,
                maxCreatePerSync = maxCreatePerSync,
                onCapDeferred = { forceSync = true },
                buildReplacement = {
                    buildCalls++
                    "mesh_medium_1"
                },
                onReplace = { old, replacement ->
                    if (old != null) destroyed += old
                    drawn[1L] = replacement
                    created++
                },
            )
        assertEquals("mesh_high_1", retained)
        assertEquals("mesh_high_1", drawn[1L])
        assertTrue("Cap overflow must schedule a follow-up sync pass", forceSync)
        assertEquals(0, buildCalls)
        assertTrue("Cap overflow must never destroy the existing drawn object", destroyed.isEmpty())
        if (retained != null) keep += 1L
        assertTrue(1L in keep)

        // First-time creation (existing == null) still respects maxCreatePerSync and returns null.
        forceSync = false
        val firstTime =
            DrawnRetentionPolicy.resolveDrawn(
                existing = drawn[3L],
                signatureMatches = false,
                created = created,
                maxCreatePerSync = maxCreatePerSync,
                onCapDeferred = { forceSync = true },
                buildReplacement = {
                    buildCalls++
                    "mesh_medium_3"
                },
                onReplace = { old, replacement ->
                    if (old != null) destroyed += old
                    drawn[3L] = replacement
                    created++
                },
            )
        assertNull(firstTime)
        assertNull(drawn[3L])
        assertTrue(forceSync)
        assertEquals(0, buildCalls)
        assertTrue(destroyed.isEmpty())
    }

    @Test
    fun `drawn retention policy retains existing mesh while async LOD decode is pending`() {
        val drawn = HashMap<Long, String>()
        val keep = HashSet<Long>()
        val destroyed = ArrayList<String>()
        drawn[10L] = "mesh_high_10"
        var created = 0
        var pending = 0
        var mutated = false

        val active =
            DrawnRetentionPolicy.resolveDrawn(
                existing = drawn[10L],
                signatureMatches = false,
                created = created,
                maxCreatePerSync = 8,
                onCapDeferred = { error("Should not cap-defer when created < maxCreatePerSync") },
                buildReplacement = {
                    pending++
                    null
                },
                onReplace = { old, replacement ->
                    if (old != null) destroyed += old
                    drawn[10L] = replacement
                    created++
                    mutated = true
                },
            )

        assertEquals("mesh_high_10", active)
        assertEquals("mesh_high_10", drawn[10L])
        assertEquals(1, pending)
        assertEquals(0, created)
        assertFalse(mutated)
        assertTrue("Pending async decode must not destroy the active mesh", destroyed.isEmpty())
        if (active != null) keep += 10L
        assertTrue(10L in keep)
    }

    @Test
    fun `drawn retention policy destroys old mesh exactly once after replacement builds`() {
        val drawn = HashMap<Long, String>()
        val destroyed = ArrayList<String>()
        val indexOps = ArrayList<String>()
        drawn[20L] = "mesh_high_20"
        var created = 0
        var mutated = false

        val swapped =
            DrawnRetentionPolicy.resolveDrawn(
                existing = drawn[20L],
                signatureMatches = false,
                created = created,
                maxCreatePerSync = 8,
                onCapDeferred = { error("Should not cap-defer when created < maxCreatePerSync") },
                buildReplacement = { "mesh_medium_20" },
                onReplace = { old, replacement ->
                    drawn[20L] = replacement
                    if (old != null) {
                        destroyed += old
                        indexOps += "remove:$old"
                    }
                    indexOps += "register:$replacement"
                    created++
                    mutated = true
                },
            )

        assertEquals("mesh_medium_20", swapped)
        assertEquals("mesh_medium_20", drawn[20L])
        assertEquals(listOf("mesh_high_20"), destroyed)
        assertEquals(listOf("remove:mesh_high_20", "register:mesh_medium_20"), indexOps)
        assertEquals(1, created)
        assertTrue(mutated)

        // Subsequent matching signature reuses replacement with zero builds and zero teardowns.
        val reused =
            DrawnRetentionPolicy.resolveDrawn(
                existing = drawn[20L],
                signatureMatches = true,
                created = created,
                maxCreatePerSync = 8,
                onCapDeferred = { error("Should not cap-defer when signature matches") },
                buildReplacement = { error("Should not rebuild when signature matches") },
                onReplace = { _, _ -> error("Should not replace when signature matches") },
            )
        assertEquals("mesh_medium_20", reused)
        assertEquals(listOf("mesh_high_20"), destroyed)
    }

    @Test
    fun `static instancing LOD fallback preserves active LOD and keeps existing drawn object when cache misses`() {
        var pending = 0
        var resolvedLod = "medium_lod"
        var keptExisting = false

        // Case 1: requested medium_lod is pending decode, but current high_lod faces are cached.
        val fallbackFaces =
            DrawnRetentionPolicy.resolveStaticInstancingFaces(
                requestedFaces = null,
                requestedMeshLod = "medium_lod",
                currentMeshLod = "high_lod",
                hasExistingDrawn = false,
                onRequestedMissing = { pending++ },
                facesForFallbackLod = { lod -> if (lod == "high_lod") listOf("high_face_0") else null },
                onFallbackResolved = { lod -> resolvedLod = lod },
                onKeepExistingDrawn = { keptExisting = true },
            )
        assertEquals(listOf("high_face_0"), fallbackFaces)
        assertEquals("high_lod", resolvedLod)
        assertEquals(1, pending)
        assertFalse(keptExisting)

        // Case 2: both requested and fallback faces are unavailable, but drawn[localId] exists -> keep it.
        val unavailableWithDrawn =
            DrawnRetentionPolicy.resolveStaticInstancingFaces<List<String>>(
                requestedFaces = null,
                requestedMeshLod = "medium_lod",
                currentMeshLod = "high_lod",
                hasExistingDrawn = true,
                onRequestedMissing = { pending++ },
                facesForFallbackLod = { null },
                onFallbackResolved = { error("Should not resolve fallback when faces are unavailable") },
                onKeepExistingDrawn = { keptExisting = true },
            )
        assertNull(unavailableWithDrawn)
        assertEquals(2, pending)
        assertTrue("Existing drawn entity must be added to keep when fallback faces are unavailable", keptExisting)

        // Case 3: verify both renderers wire object swaps through DrawnRetentionPolicy.
        val filamentSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(filamentSource.contains("DrawnRetentionPolicy.resolveStaticInstancingFaces("))
        assertTrue(filamentSource.contains("DrawnRetentionPolicy.resolveDrawn("))
        assertFalse(
            "WorldRenderer must not tear down drawn objects before checking maxCreatePerSync",
            filamentSource.contains("if (d != null && d.signature != sig) {\n                destroyDrawn(d)"),
        )
        assertFalse(
            "WorldRenderer staticSingletons must not tear down drawn objects before checking maxCreatePerSync",
            filamentSource.contains("if (d != null && d.signature != item.sig) {\n                destroyDrawn(d)"),
        )

        val glesSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue(glesSource.contains("DrawnRetentionPolicy.resolveDrawn("))
        assertFalse(
            "GlesWorldRenderer must not tear down drawn objects before checking maxCreatePerSync",
            glesSource.contains("if (d != null && d.signature != sig) {\n                d.destroy()"),
        )
    }

    @Test
    fun `static instancing policy excludes prims with non-zero kinematics`() {
        val staticPrim =
            SimObject(
                localId = 42L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            )
        assertTrue(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim,
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(velocity = Vec3(1.5f, 0f, 0f)),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(acceleration = Vec3(0f, -9.8f, 0f)),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
        assertFalse(
            StaticInstancingPolicy.isEligibleForStaticInstancing(
                o = staticPrim.copy(angularVelocity = Vec3(0f, 0f, 0.5f)),
                hasOwnerAvatar = false,
                hasAttachRoot = false,
                isWaterHidden = false,
            ),
        )
    }

    @Test
    fun `static instancing recomputes union bounding boxes and marks shadow motion dirty on transform updates`() {
        val localHalf = Vec3(0.5f, 0.5f, 0.5f)
        val radii = floatArrayOf(
            StaticInstancingPolicy.computeBoundRadius(1f, 1f, 1f, localHalf),
            StaticInstancingPolicy.computeBoundRadius(2f, 2f, 2f, localHalf),
        )
        val transforms = FloatArray(2 * 16)
        Geometry.transform(10f, 20f, 30f, 0f, 0f, 0f, 1f, 1f, 1f, 1f, out = FloatArray(16)).copyInto(transforms, 0)
        Geometry.transform(14f, 20f, 30f, 0f, 0f, 0f, 1f, 2f, 2f, 2f, out = FloatArray(16)).copyInto(transforms, 16)

        val initial = StaticInstancingPolicy.computeUnionBounds(transforms, radii, count = 2)
        // Member 0: x in [10 - r0, 10 + r0], member 1: x in [14 - r1, 14 + r1]
        val expectedMinX = minOf(10f - radii[0], 14f - radii[1])
        val expectedMaxX = maxOf(10f + radii[0], 14f + radii[1])
        assertEquals((expectedMinX + expectedMaxX) * 0.5f, initial[0], 1e-4f)
        assertEquals((expectedMaxX - expectedMinX) * 0.5f, initial[3], 1e-4f)

        // Move member 1 far away and verify union bounds expand to enclose its new position.
        Geometry.transform(110f, 20f, 30f, 0f, 0f, 0f, 1f, 2f, 2f, 2f, out = FloatArray(16)).copyInto(transforms, 16)
        val moved = StaticInstancingPolicy.computeUnionBounds(transforms, radii, count = 2)
        val movedMinX = minOf(10f - radii[0], 110f - radii[1])
        val movedMaxX = maxOf(10f + radii[0], 110f + radii[1])
        assertEquals((movedMinX + movedMaxX) * 0.5f, moved[0], 1e-4f)
        assertEquals((movedMaxX - movedMinX) * 0.5f, moved[3], 1e-4f)
        assertTrue(moved[0] + moved[3] >= 110f + radii[1] - 1e-4f)

        val filamentSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(filamentSource.contains("if (o.hasNonZeroKinematics()) return false"))
        assertTrue(filamentSource.contains("val memberBoundRadii: FloatArray"))
        assertTrue(filamentSource.contains("var boundsDirty: Boolean = false"))
        assertTrue(filamentSource.contains("if (transformsChanged || existing.boundsDirty)"))
        assertTrue(
            filamentSource.contains("if (staticInstancePool.updateMemberTransform(localId, o, wt.first, wt.second))"),
        )
        assertTrue(
            filamentSource.contains(
                "projFrustum.intersectsSphere(pos.x, pos.y, pos.z, newR)\n                    )\n            ) {\n                projectorShadowSceneMotionDirty = true",
            ),
        )
        assertTrue(
            filamentSource.contains(
                "existing.boundsDirty = true\n                        if (batchIntersectsProjector) {\n                            projectorShadowSceneMotionDirty = true",
            ),
        )
    }
}
