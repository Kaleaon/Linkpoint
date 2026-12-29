package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.LocalReflectionProbeAmbiance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PlanarMirrorBindingState
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ReflectionProbeEvaluator
import app.linkpoint.core.scene.ReflectionProbeParams
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies reflection probe visibility suppression in [SharedSceneCuller] (both indexed and
 * list-scan overloads) and indoor IBL attenuation via [IndirectLightManager.resolveEffectiveIblIntensity].
 */
class ReflectionProbeRenderingTest {
    private fun prim(
        localId: Long,
        pos: Vec3 = Vec3(128f, 128f, 25f),
        scale: Vec3 = Vec3(4f, 4f, 4f),
        reflectionProbe: ReflectionProbeParams? = null,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = scale,
        params = PrimParams(),
        reflectionProbe = reflectionProbe,
    )

    @Test
    fun reflectionProbePrimsAreHiddenByDefaultAndOrdinaryPrimsRemainVisible() {
        val boxProbe = prim(
            localId = 1001L,
            pos = Vec3(128f, 128f, 25f),
            scale = Vec3(16f, 16f, 8f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.1f, isBox = true),
        )
        val sphereProbe = prim(
            localId = 1002L,
            pos = Vec3(132f, 128f, 25f),
            scale = Vec3(6f, 6f, 6f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.0f, isBox = false),
        )
        val solidWall = prim(
            localId = 1003L,
            pos = Vec3(130f, 128f, 25f),
            scale = Vec3(4f, 0.5f, 4f),
            reflectionProbe = null,
        )

        val scene = SceneStore().apply {
            putForTest(boxProbe)
            putForTest(sphereProbe)
            putForTest(solidWall)
        }
        val defaultFilter = RenderDebugFilter()
        assertFalse(defaultFilter.showReflectionProbes)

        // Indexed octree overload
        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = defaultFilter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val indexedIds = indexed.candidates.map { it.obj.localId }.toSet()
        assertFalse("Box reflection probe must be suppressed in normal mode", boxProbe.localId in indexedIds)
        assertFalse("Sphere reflection probe must be suppressed in normal mode", sphereProbe.localId in indexedIds)
        assertTrue("Ordinary prim without 0x90 must never be hidden", solidWall.localId in indexedIds)

        // List-scan overload
        val scanned = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = defaultFilter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val scannedIds = scanned.candidates.map { it.obj.localId }.toSet()
        assertFalse("Box reflection probe must be suppressed in list-scan mode", boxProbe.localId in scannedIds)
        assertFalse("Sphere reflection probe must be suppressed in list-scan mode", sphereProbe.localId in scannedIds)
        assertTrue("Ordinary prim without 0x90 must remain visible in list-scan mode", solidWall.localId in scannedIds)

        // Debug/build-mode overlay reveals reflection probes on demand.
        val debugFilter = defaultFilter.copy(showReflectionProbes = true)
        assertTrue(debugFilter.hasActiveOverrides)
        val revealed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = debugFilter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val revealedIds = revealed.candidates.map { it.obj.localId }.toSet()
        assertTrue("Debug overlay should reveal box probe", boxProbe.localId in revealedIds)
        assertTrue("Debug overlay should reveal sphere probe", sphereProbe.localId in revealedIds)
        assertTrue("Ordinary prim stays visible with debug overlay", solidWall.localId in revealedIds)
    }

    @Test
    fun indoorEnclosingProbeAttenuatesOutdoorSkyIblIntensityByAmbiance() {
        val ambient = floatArrayOf(0.5f, 0.5f, 0.5f)
        val outdoorBaseline = DynamicSH.iblIntensity(ambient, probeScale = 1.0)
        assertTrue("Outdoor baseline IBL should be positive", outdoorBaseline > 0.5f)

        val scene = SceneStore().apply {
            putForTest(
                prim(
                    localId = 2001L,
                    pos = Vec3(100f, 100f, 30f),
                    scale = Vec3(20f, 20f, 10f),
                    reflectionProbe = ReflectionProbeParams(ambiance = 0.4f, isBox = true),
                ),
            )
            putForTest(
                prim(
                    localId = 2002L,
                    pos = Vec3(100f, 100f, 30f),
                    scale = Vec3(6f, 6f, 4f),
                    reflectionProbe = ReflectionProbeParams(ambiance = 0.0f, isBox = true),
                ),
            )
        }

        val tracker = LocalReflectionProbeAmbiance(tauSeconds = 0.2f)

        // 1. Outdoors -> full sky IBL intensity.
        val outdoorProbe = ReflectionProbeEvaluator.findEnclosingProbe(scene, 50f, 50f, 30f)
        val _ = tracker.update(outdoorProbe, dtSeconds = 1f)
        val outdoorIntensity = IndirectLightManager.resolveEffectiveIblIntensity(
            ambient = ambient,
            probeScale = 1.0,
            localProbeAmbiance = tracker.currentAmbiance,
        )
        assertEquals(outdoorBaseline, outdoorIntensity, 1e-4f)

        // 2. Inside outer indoor hall (ambiance = 0.4) -> attenuated to 40%.
        val hallProbe = ReflectionProbeEvaluator.findEnclosingProbe(scene, 108f, 100f, 30f)
        repeat(40) { val _ = tracker.update(hallProbe, dtSeconds = 0.05f) }
        val hallIntensity = IndirectLightManager.resolveEffectiveIblIntensity(
            ambient = ambient,
            probeScale = 1.0,
            localProbeAmbiance = tracker.currentAmbiance,
        )
        assertEquals(outdoorBaseline * 0.4f, hallIntensity, 1e-3f)

        // 3. Inside smaller dark room (ambiance = 0.0) -> outdoor sky IBL fully attenuated to 0.
        val darkRoomProbe = ReflectionProbeEvaluator.findEnclosingProbe(scene, 100f, 100f, 30f)
        repeat(40) { val _ = tracker.update(darkRoomProbe, dtSeconds = 0.05f) }
        val darkIntensity = IndirectLightManager.resolveEffectiveIblIntensity(
            ambient = ambient,
            probeScale = 1.0,
            localProbeAmbiance = tracker.currentAmbiance,
        )
        assertEquals(0f, darkIntensity, 1e-4f)
    }

    @Test
    fun planarMirrorPrimsRemainVisibleWhileNonMirrorProbesStayHidden() {
        val mirrorPrim = prim(
            localId = 3001L,
            pos = Vec3(128f, 130f, 25f),
            scale = Vec3(0.05f, 2f, 2f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0f, isBox = true, isMirror = true),
        )
        val roomProbe = prim(
            localId = 3002L,
            pos = Vec3(128f, 128f, 25f),
            scale = Vec3(12f, 12f, 6f),
            reflectionProbe = ReflectionProbeParams(ambiance = 0.1f, isBox = true, isMirror = false),
        )
        val scene = SceneStore().apply {
            putForTest(mirrorPrim)
            putForTest(roomProbe)
        }
        val defaultFilter = RenderDebugFilter()
        val indexedIds = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = defaultFilter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        ).candidates.map { it.obj.localId }.toSet()

        assertTrue("Planar mirror prim must remain visible in normal mode", mirrorPrim.localId in indexedIds)
        assertFalse("Non-mirror reflection probe must stay hidden in normal mode", roomProbe.localId in indexedIds)

        val scannedIds = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = defaultFilter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        ).candidates.map { it.obj.localId }.toSet()

        assertTrue("Planar mirror prim must remain visible in list-scan mode", mirrorPrim.localId in scannedIds)
        assertFalse("Non-mirror reflection probe must stay hidden in list-scan mode", roomProbe.localId in scannedIds)
    }

    @Test
    fun mirrorBindingLogicGuardsMissingParametersAndUnbindsSafely() {
        val floats = mutableMapOf<String, Float>()
        val matrices = mutableMapOf<String, FloatArray>()
        val textures = mutableMapOf<String, String>()
        val identity = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[10] = 1f
            this[15] = 1f
        }

        // Fallback material without mirror parameters -> zero writes, no crash.
        MirrorBindingLogic.applyMirrorParams(
            mirrorTexture = "mirrorTex",
            fallbackTexture = "white",
            mirrorMatrix = identity,
            strength = 1f,
            hasParameter = { false },
            setFloat = { k, v -> floats[k] = v },
            setMat4 = { k, v -> matrices[k] = v },
            setTexture = { k, v -> textures[k] = v },
        )
        assertTrue(floats.isEmpty())
        assertTrue(matrices.isEmpty())
        assertTrue(textures.isEmpty())

        // Full mirror material -> binds texture + matrix + uUseMirrorMap = 1f.
        MirrorBindingLogic.applyMirrorParams(
            mirrorTexture = "mirrorTex",
            fallbackTexture = "white",
            mirrorMatrix = identity,
            strength = 0.9f,
            hasParameter = { true },
            setFloat = { k, v -> floats[k] = v },
            setMat4 = { k, v -> matrices[k] = v },
            setTexture = { k, v -> textures[k] = v },
        )
        assertEquals(1f, floats[MirrorBindingLogic.PARAM_USE_MIRROR_MAP]!!, 1e-5f)
        assertEquals(0.9f, floats[MirrorBindingLogic.PARAM_MIRROR_STRENGTH]!!, 1e-5f)
        assertEquals("mirrorTex", textures[MirrorBindingLogic.PARAM_MIRROR_MAP])
        assertTrue(MirrorBindingLogic.PARAM_MIRROR_MATRIX in matrices)

        // Unbind before render -> resets uUseMirrorMap = 0f and binds white placeholder.
        floats.clear()
        matrices.clear()
        textures.clear()
        MirrorBindingLogic.applyMirrorParams(
            mirrorTexture = null,
            fallbackTexture = "white",
            mirrorMatrix = null,
            strength = 1f,
            hasParameter = { true },
            setFloat = { k, v -> floats[k] = v },
            setMat4 = { k, v -> matrices[k] = v },
            setTexture = { k, v -> textures[k] = v },
        )
        assertEquals(0f, floats[MirrorBindingLogic.PARAM_USE_MIRROR_MAP]!!, 1e-5f)
        assertEquals("white", textures[MirrorBindingLogic.PARAM_MIRROR_MAP])
        assertTrue(matrices.isEmpty())
    }

    @Test
    fun indirectLightStateSwitchesBetweenLocalProbeShAndOutdoorSkyShCleanly() {
        val state = IndirectLightState<String>()
        val ambient = floatArrayOf(0.5f, 0.5f, 0.5f)
        val skyShNoon = FloatArray(DynamicSH.SH_COEFFS) { if (it < 3) floatArrayOf(0.08f, 0.14f, 0.35f)[it] else 0f }
        val skyShSunset = FloatArray(DynamicSH.SH_COEFFS) { if (it < 3) floatArrayOf(0.32f, 0.16f, 0.09f)[it] else 0f }
        val indoorWarmSh = FloatArray(DynamicSH.SH_COEFFS) { if (it < 3) floatArrayOf(0.45f, 0.25f, 0.08f)[it] else 0.01f }

        // 1. Initial outdoor environment sync installs outdoor sky cubemap + outdoor sky SH.
        val initDecision = state.planEnvironmentUpdate(
            sh = skyShNoon,
            ambient = ambient,
            reflections = "skyCube",
            probeScale = 1.0,
            localProbeAmbiance = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE,
        )
        assertTrue(initDecision is IndirectLightState.UpdateDecision.Rebuild)
        val initRebuild = initDecision as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("skyCube", initRebuild.reflections)
        assertEquals(skyShNoon[2], initRebuild.sh[2], 1e-6f)
        assertFalse(state.isUsingLocalProbeSh)
        state.onLightBuilt(initRebuild.shFingerprint, initRebuild.reflections, initRebuild.intensity)

        // 2. Entering a ready local probe switches to local probe cubemap + indoor warm SH.
        val enterDecision = state.planReflectionsUpdate(
            reflections = "localProbeCube",
            shOverride = indoorWarmSh,
        )
        assertTrue(enterDecision is IndirectLightState.UpdateDecision.Rebuild)
        val enterRebuild = enterDecision as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("localProbeCube", enterRebuild.reflections)
        assertEquals(indoorWarmSh[0], enterRebuild.sh[0], 1e-6f)
        assertEquals(indoorWarmSh[2], enterRebuild.sh[2], 1e-6f)
        assertTrue(state.isUsingLocalProbeSh)
        state.onLightBuilt(enterRebuild.shFingerprint, enterRebuild.reflections, enterRebuild.intensity)

        // 3. 1 Hz environment sync updates stored outdoor sky SH (to sunset) WITHOUT clobbering indoor SH.
        val syncWhileIndoors = state.planEnvironmentUpdate(
            sh = skyShSunset,
            ambient = ambient,
            reflections = "localProbeCube",
            probeScale = 1.0,
            localProbeAmbiance = 0.5f,
        )
        // SH and reflections are unchanged; only intensity updates in place for localProbeAmbiance = 0.5.
        assertTrue(syncWhileIndoors is IndirectLightState.UpdateDecision.UpdateIntensityOnly)
        val indoorIntensity = (syncWhileIndoors as IndirectLightState.UpdateDecision.UpdateIntensityOnly).intensity
        assertEquals(
            IndirectLightManager.resolveEffectiveIblIntensity(ambient, 1.0, 0.5f),
            indoorIntensity,
            1e-5f,
        )
        assertTrue(state.isUsingLocalProbeSh)
        state.onIntensityUpdated(indoorIntensity)

        // 4. Exiting the local probe restores the latest outdoor sky SH (sunset) immediately without waiting for 1 Hz sync.
        val exitDecision = state.planReflectionsUpdate(
            reflections = "skyCube",
            shOverride = null,
        )
        assertTrue(exitDecision is IndirectLightState.UpdateDecision.Rebuild)
        val exitRebuild = exitDecision as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("skyCube", exitRebuild.reflections)
        assertEquals(skyShSunset[0], exitRebuild.sh[0], 1e-6f)
        assertEquals(skyShSunset[1], exitRebuild.sh[1], 1e-6f)
        assertEquals(skyShSunset[2], exitRebuild.sh[2], 1e-6f)
        assertFalse(state.isUsingLocalProbeSh)
        state.onLightBuilt(exitRebuild.shFingerprint, exitRebuild.reflections, exitRebuild.intensity)

        // 5. Local probe without ready SH (shOverride = null) binds local cubemap and falls back to outdoor SH cleanly.
        val fallbackDecision = state.planReflectionsUpdate(
            reflections = "localProbeNoSh",
            shOverride = null,
        )
        assertTrue(fallbackDecision is IndirectLightState.UpdateDecision.Rebuild)
        val fallbackRebuild = fallbackDecision as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("localProbeNoSh", fallbackRebuild.reflections)
        assertEquals(skyShSunset[0], fallbackRebuild.sh[0], 1e-6f)
        assertFalse(state.isUsingLocalProbeSh)
    }

    @Test
    fun planarMirrorPassScopeUnbindsBeforePanoramaAndStereoRenderCallbacks() {
        val panoramaEvents = mutableListOf<String>()
        PlanarMirrorPassScope.renderPanoramaPass(
            unbindPlanarMirror = { panoramaEvents += "unbindPlanarMirror" },
            renderPanoramaView = { panoramaEvents += "renderPanoramaView" },
        )
        assertEquals(
            listOf("unbindPlanarMirror", "renderPanoramaView"),
            panoramaEvents,
        )

        val stereoEvents = mutableListOf<String>()
        PlanarMirrorPassScope.renderStereoPass(
            unbindPlanarMirror = { stereoEvents += "unbindPlanarMirror" },
            renderStereoEyes = {
                stereoEvents += "renderLeftEye"
                stereoEvents += "renderRightEye"
            },
        )
        assertEquals(
            listOf("unbindPlanarMirror", "renderLeftEye", "renderRightEye"),
            stereoEvents,
        )
    }

    @Test
    fun planarMirrorUnbindIsIdempotentAndResetsTrackingToTriggerFreshMonoRedraw() {
        val bindingState = PlanarMirrorBindingState<String>()
        val identity = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[10] = 1f
            this[15] = 1f
        }
        val mirrorLocalId = 4001L
        val pose = CameraPose(
            eye = Vec3(128f, 124f, 26f),
            center = Vec3(128f, 130f, 26f),
            up = Vec3(0f, 0f, 1f),
        )

        // Bind a mono planar mirror frame.
        assertTrue(
            "Initial mono mirror bind should report a state change",
            bindingState.update(
                texture = "mirrorTex",
                mirrorMatrix = identity,
                activeMirrorLocalId = mirrorLocalId,
            ),
        )
        assertTrue(bindingState.hasBoundMirror)

        var planarMirrorWasActive = true
        var planarMirrorLastLocalId: Long? = mirrorLocalId
        var planarMirrorFramesSinceRedraw = 1
        var gpuUnbindWrites = 0

        fun unbindForNonMonoPass() {
            if (bindingState.update(texture = null, mirrorMatrix = null, activeMirrorLocalId = null)) {
                gpuUnbindWrites++
            }
            planarMirrorWasActive = false
            planarMirrorLastLocalId = null
            planarMirrorFramesSinceRedraw = 0
        }

        // First panorama/stereo unbind clears binding and writes once; repeated unbinds are no-ops.
        PlanarMirrorPassScope.renderPanoramaPass(
            unbindPlanarMirror = { unbindForNonMonoPass() },
            renderPanoramaView = { assertFalse(bindingState.hasBoundMirror) },
        )
        assertEquals(1, gpuUnbindWrites)
        assertFalse(bindingState.hasBoundMirror)
        assertFalse(planarMirrorWasActive)
        assertNull(planarMirrorLastLocalId)
        assertEquals(0, planarMirrorFramesSinceRedraw)

        // Subsequent panorama faces / stereo frames skip redundant GPU writes.
        repeat(5) {
            PlanarMirrorPassScope.renderStereoPass(
                unbindPlanarMirror = { unbindForNonMonoPass() },
                renderStereoEyes = { assertFalse(bindingState.hasBoundMirror) },
            )
        }
        assertEquals("Repeated unbind calls must be idempotent", 1, gpuUnbindWrites)

        // Returning to mono mode with the same stationary pose and an intact target must redraw
        // immediately because planarMirrorWasActive was reset to false.
        assertTrue(
            "Resetting planarMirrorWasActive to false must force a fresh mono redraw even when target stays allocated",
            FilamentRenderPolicy.shouldRedrawPlanarMirrorPass(
                hasValidTarget = true,
                wasActivePreviousFrame = planarMirrorWasActive,
                framesSinceLastRedraw = planarMirrorFramesSinceRedraw,
                previousMirrorLocalId = planarMirrorLastLocalId,
                currentMirrorLocalId = mirrorLocalId,
                previousPose = pose,
                currentPose = pose,
                structuralVersionChanged = false,
                moderateLoad = false,
            ),
        )
    }

    @Test
    fun monoOffscreenTargetSizeCoordinatorResizesAcrossExternalOnlyTransitionsAndIgnoresInvalidDimensions() {
        val coordinator = MonoOffscreenTargetSizeCoordinator()
        val resized = mutableListOf<Pair<Int, Int>>()

        // Non-positive dimensions are ignored safely.
        assertFalse(
            coordinator.syncIfNeeded(0, 1080, targetsHaveViewportSize = false) { w, h ->
                resized += w to h
            },
        )
        assertTrue(resized.isEmpty())

        // Primary surfaceChanged records primary viewport size.
        coordinator.recordSize(1080, 2400)
        assertEquals(1080, coordinator.width)
        assertEquals(2400, coordinator.height)

        // Primary mono frame at matching size with valid targets is a no-op.
        assertFalse(
            coordinator.syncIfNeeded(1080, 2400, targetsHaveViewportSize = true) { w, h ->
                resized += w to h
            },
        )
        assertTrue(resized.isEmpty())

        // Entering external-display-only mode resizes offscreen targets to external dimensions.
        assertTrue(
            coordinator.syncIfNeeded(1920, 1080, targetsHaveViewportSize = true) { w, h ->
                resized += w to h
            },
        )
        assertEquals(listOf(1920 to 1080), resized)
        assertEquals(1920, coordinator.width)
        assertEquals(1080, coordinator.height)

        // Steady external-only frame with matching dimensions does not resize redundantly.
        assertFalse(
            coordinator.syncIfNeeded(1920, 1080, targetsHaveViewportSize = true) { w, h ->
                resized += w to h
            },
        )
        assertEquals(1, resized.size)

        // Resizing the external display resizes offscreen targets to the new dimensions.
        assertTrue(
            coordinator.syncIfNeeded(2560, 1440, targetsHaveViewportSize = true) { w, h ->
                resized += w to h
            },
        )
        assertEquals(listOf(1920 to 1080, 2560 to 1440), resized)

        // Returning to primary surface resizes offscreen targets back to primary dimensions.
        assertTrue(
            coordinator.syncIfNeeded(1080, 2400, targetsHaveViewportSize = true) { w, h ->
                resized += w to h
            },
        )
        assertEquals(listOf(1920 to 1080, 2560 to 1440, 1080 to 2400), resized)

        // Even with matching dimensions, missing target viewport size forces a resize.
        assertTrue(
            coordinator.syncIfNeeded(1080, 2400, targetsHaveViewportSize = false) { w, h ->
                resized += w to h
            },
        )
        assertEquals(4, resized.size)
    }

    @Test
    fun detachLocalProbeBeforeReleaseRestoresOutdoorSkyOrDestroysIblAccordingToDynamicSkyIbl() {
        val state = IndirectLightState<String>()
        val ambient = floatArrayOf(0.5f, 0.5f, 0.5f)
        val skySh = FloatArray(DynamicSH.SH_COEFFS) { if (it < 3) floatArrayOf(0.10f, 0.20f, 0.40f)[it] else 0f }
        val localSh = FloatArray(DynamicSH.SH_COEFFS) { if (it < 3) floatArrayOf(0.45f, 0.25f, 0.10f)[it] else 0.01f }

        val init = state.planEnvironmentUpdate(
            sh = skySh,
            ambient = ambient,
            reflections = "skyCube",
            probeScale = 1.0,
            localProbeAmbiance = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE,
        ) as IndirectLightState.UpdateDecision.Rebuild
        state.onLightBuilt(init.shFingerprint, init.reflections, init.intensity)
        val enter = state.planReflectionsUpdate("localCube", shOverride = localSh) as IndirectLightState.UpdateDecision.Rebuild
        state.onLightBuilt(enter.shFingerprint, enter.reflections, enter.intensity)
        assertTrue(state.isUsingLocalProbeSh)

        // dynamicSkyIbl == true -> clears local probe and restores outdoor sky cubemap + SH.
        val events = mutableListOf<String>()
        var iblInstalled = true
        detachLocalProbeBeforeRelease(
            hasActiveLocalProbe = true,
            dynamicSkyIbl = true,
            iblInstalled = iblInstalled,
            clearActiveLocalProbe = { events += "clear" },
            restoreOutdoorReflections = {
                val decision = state.planReflectionsUpdate("skyCube", shOverride = null)
                assertTrue(decision is IndirectLightState.UpdateDecision.Rebuild)
                val rebuild = decision as IndirectLightState.UpdateDecision.Rebuild
                assertEquals("skyCube", rebuild.reflections)
                assertEquals(skySh[2], rebuild.sh[2], 1e-6f)
                state.onLightBuilt(rebuild.shFingerprint, rebuild.reflections, rebuild.intensity)
                events += "restore"
            },
            destroyIndirectLight = {
                iblInstalled = false
                state.reset()
                events += "destroy"
            },
        )
        assertEquals(listOf("clear", "restore"), events)
        assertFalse(state.isUsingLocalProbeSh)
        assertTrue(iblInstalled)

        // Inactive probe with dynamicSkyIbl == true -> no-op.
        events.clear()
        detachLocalProbeBeforeRelease(
            hasActiveLocalProbe = false,
            dynamicSkyIbl = true,
            iblInstalled = iblInstalled,
            clearActiveLocalProbe = { events += "clear" },
            restoreOutdoorReflections = { events += "restore" },
            destroyIndirectLight = { events += "destroy" },
        )
        assertTrue(events.isEmpty())

        // dynamicSkyIbl == false with installed IBL -> clears local probe and destroys IndirectLight.
        events.clear()
        detachLocalProbeBeforeRelease(
            hasActiveLocalProbe = true,
            dynamicSkyIbl = false,
            iblInstalled = iblInstalled,
            clearActiveLocalProbe = { events += "clear" },
            restoreOutdoorReflections = { events += "restore" },
            destroyIndirectLight = {
                iblInstalled = false
                state.reset()
                events += "destroy"
            },
        )
        assertEquals(listOf("clear", "destroy"), events)
        assertFalse(iblInstalled)
        assertNull(state.boundReflections)
    }

    @Test
    fun shouldThrottleEnvironmentSyncBypassesOneHzThrottleOnDynamicSkyIblToggle() {
        val t0 = 10_000_000_000L

        // First sync (lastEnvNanos == 0L) never throttles.
        assertFalse(
            shouldThrottleEnvironmentSync(
                nowNanos = t0,
                lastEnvNanos = 0L,
                lastSyncedDynamicSkyIbl = null,
                dynamicSkyIbl = true,
            ),
        )

        // Same dynamicSkyIbl within 1s is throttled.
        assertTrue(
            shouldThrottleEnvironmentSync(
                nowNanos = t0 + 16_000_000L,
                lastEnvNanos = t0,
                lastSyncedDynamicSkyIbl = true,
                dynamicSkyIbl = true,
            ),
        )

        // Flipping dynamicSkyIbl true -> false immediately bypasses the 1 Hz throttle.
        assertFalse(
            shouldThrottleEnvironmentSync(
                nowNanos = t0 + 33_000_000L,
                lastEnvNanos = t0,
                lastSyncedDynamicSkyIbl = true,
                dynamicSkyIbl = false,
            ),
        )

        // Once false is recorded, subsequent frames within 1s throttle again.
        val t1 = t0 + 33_000_000L
        assertTrue(
            shouldThrottleEnvironmentSync(
                nowNanos = t1 + 16_000_000L,
                lastEnvNanos = t1,
                lastSyncedDynamicSkyIbl = false,
                dynamicSkyIbl = false,
            ),
        )

        // Flipping dynamicSkyIbl false -> true immediately bypasses the 1 Hz throttle.
        assertFalse(
            shouldThrottleEnvironmentSync(
                nowNanos = t1 + 33_000_000L,
                lastEnvNanos = t1,
                lastSyncedDynamicSkyIbl = false,
                dynamicSkyIbl = true,
            ),
        )

        // After 1 second with unchanged dynamicSkyIbl, normal periodic sync proceeds.
        val t2 = t1 + 33_000_000L
        assertFalse(
            shouldThrottleEnvironmentSync(
                nowNanos = t2 + ENVIRONMENT_SYNC_INTERVAL_NS,
                lastEnvNanos = t2,
                lastSyncedDynamicSkyIbl = true,
                dynamicSkyIbl = true,
            ),
        )
    }

    @Test
    fun indirectLightStateInterpolatesThreeBandShAndCrossFadesAcrossEntrySwitchAndExit() {
        val state = IndirectLightState<String>()
        val ambient = floatArrayOf(0.5f, 0.5f, 0.5f)
        val outdoorSh = FloatArray(DynamicSH.SH_COEFFS) { i -> if (i < 3) floatArrayOf(0.10f, 0.20f, 0.40f)[i] else 0.0f }
        val roomASh = FloatArray(DynamicSH.SH_COEFFS) { i -> if (i < 3) floatArrayOf(0.50f, 0.25f, 0.05f)[i] else 0.02f }
        val roomBSh = FloatArray(DynamicSH.SH_COEFFS) { i -> if (i < 3) floatArrayOf(0.15f, 0.45f, 0.20f)[i] else -0.01f }

        // 1. Install initial outdoor IBL.
        val init = state.planEnvironmentUpdate(
            sh = outdoorSh,
            ambient = ambient,
            reflections = "skyCube",
            probeScale = 1.0,
            localProbeAmbiance = LocalReflectionProbeAmbiance.OUTDOOR_AMBIANCE,
        ) as IndirectLightState.UpdateDecision.Rebuild
        state.onLightBuilt(init.shFingerprint, init.reflections, init.intensity)

        // 2. Enter Room A with 0.35s temporal cross-fade -> does NOT snap on the first frame.
        val enterStart = state.planReflectionsUpdate(
            reflections = "roomACube",
            shOverride = roomASh,
            transitionSeconds = IndirectLightState.DEFAULT_TRANSITION_DURATION_SECONDS,
        )
        assertTrue(state.isTransitioning)
        assertTrue("Entering probe should not immediately snap SH to roomASh", state.effectiveSh()!![0] < 0.20f)
        if (enterStart is IndirectLightState.UpdateDecision.Rebuild) {
            state.onLightBuilt(enterStart.shFingerprint, enterStart.reflections, enterStart.intensity)
        }

        // Advance to ~quarter way (0.0875s): SH is strictly between outdoorSh and roomASh, still holding skyCube.
        val quarter = state.stepTransition(0.0875f)
        assertTrue(quarter is IndirectLightState.UpdateDecision.Rebuild)
        val quarterRebuild = quarter as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("skyCube", quarterRebuild.reflections)
        assertTrue(quarterRebuild.sh[0] > outdoorSh[0] && quarterRebuild.sh[0] < roomASh[0])
        assertTrue(state.specularCrossFadeWeight < 1f)
        state.onLightBuilt(quarterRebuild.shFingerprint, quarterRebuild.reflections, quarterRebuild.intensity)

        // Advance past midpoint (another 0.12s -> 0.2075s): cubemap hands off to roomACube, SH continues blending.
        val pastMid = state.stepTransition(0.12f)
        assertTrue(pastMid is IndirectLightState.UpdateDecision.Rebuild)
        val pastMidRebuild = pastMid as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("roomACube", pastMidRebuild.reflections)
        assertTrue(pastMidRebuild.sh[0] > quarterRebuild.sh[0] && pastMidRebuild.sh[0] < roomASh[0])
        state.onLightBuilt(pastMidRebuild.shFingerprint, pastMidRebuild.reflections, pastMidRebuild.intensity)

        // Finish transition (another 0.20s -> >= 0.35s): settles exactly on roomASh & roomACube.
        val doneEnter = state.stepTransition(0.20f)
        assertTrue(doneEnter is IndirectLightState.UpdateDecision.Rebuild)
        val doneEnterRebuild = doneEnter as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("roomACube", doneEnterRebuild.reflections)
        assertEquals(roomASh[0], doneEnterRebuild.sh[0], 1e-5f)
        assertEquals(roomASh[2], doneEnterRebuild.sh[2], 1e-5f)
        assertFalse(state.isTransitioning)
        assertEquals(1f, state.specularCrossFadeWeight, 1e-5f)
        state.onLightBuilt(doneEnterRebuild.shFingerprint, doneEnterRebuild.reflections, doneEnterRebuild.intensity)

        // 3. Room-to-room switch (Room A -> Room B): interpolates smoothly without snapping.
        val _ = state.planReflectionsUpdate(
            reflections = "roomBCube",
            shOverride = roomBSh,
            transitionSeconds = IndirectLightState.DEFAULT_TRANSITION_DURATION_SECONDS,
        )
        assertTrue(state.isTransitioning)
        val midSwitch = state.stepTransition(0.175f) as IndirectLightState.UpdateDecision.Rebuild
        assertTrue(midSwitch.sh[1] > roomASh[1] && midSwitch.sh[1] < roomBSh[1])
        state.onLightBuilt(midSwitch.shFingerprint, midSwitch.reflections, midSwitch.intensity)
        val doneSwitch = state.stepTransition(0.20f) as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("roomBCube", doneSwitch.reflections)
        assertEquals(roomBSh[1], doneSwitch.sh[1], 1e-5f)
        state.onLightBuilt(doneSwitch.shFingerprint, doneSwitch.reflections, doneSwitch.intensity)

        // 4. Exit Room B back to outdoors: interpolates smoothly back to outdoorSh & skyCube.
        val _ = state.planReflectionsUpdate(
            reflections = "skyCube",
            shOverride = null,
            transitionSeconds = IndirectLightState.DEFAULT_TRANSITION_DURATION_SECONDS,
        )
        val midExit = state.stepTransition(0.10f) as IndirectLightState.UpdateDecision.Rebuild
        assertTrue(midExit.sh[2] > roomBSh[2] && midExit.sh[2] < outdoorSh[2])
        state.onLightBuilt(midExit.shFingerprint, midExit.reflections, midExit.intensity)
        val doneExit = state.stepTransition(0.30f) as IndirectLightState.UpdateDecision.Rebuild
        assertEquals("skyCube", doneExit.reflections)
        assertEquals(outdoorSh[2], doneExit.sh[2], 1e-5f)
        assertFalse(state.isTransitioning)

        // 5. Retiring cubemap during an in-flight transition snaps reflections away immediately.
        state.onLightBuilt(doneExit.shFingerprint, doneExit.reflections, doneExit.intensity)
        val _ = state.planReflectionsUpdate("roomACube", roomASh, transitionSeconds = 0.35f)
        val snapped = state.snapReflectionsIfRetiring(listOf("skyCube"), fallbackReflections = "fallbackSky")
        assertTrue(snapped is IndirectLightState.UpdateDecision.Rebuild)
        assertEquals("roomACube", (snapped as IndirectLightState.UpdateDecision.Rebuild).reflections)
    }

    @Test
    fun localProbeShReadbackMipLevelScalesWithCubemapLevels() {
        assertEquals(5, LocalProbeCapturePass.computeShReadbackMipLevel(7))
        assertEquals(6, LocalProbeCapturePass.computeShReadbackMipLevel(8))
        assertEquals(7, LocalProbeCapturePass.computeShReadbackMipLevel(9))
    }

    @Test
    fun localBoxProbeBindingDefaultsAndUnbindsActiveAndRetiredInstancesToWhiteCubemap() {
        val allCaps = LocalBoxProbeBindingLogic.BoxProbeParamCaps.resolve { true }
        val noCaps = LocalBoxProbeBindingLogic.BoxProbeParamCaps.resolve { false }
        val state = LocalBoxProbeBindingState<String>()

        val uniforms = LocalBoxProbeBindingLogic.BoxProbeUniforms.fromTransform(
            center = Vec3(100f, 100f, 30f),
            rotation = Quat.IDENTITY,
            halfExtents = Vec3(6f, 5f, 3f),
            maxMipLevel = 7f,
            iblIntensity = 1.2f,
            weight = 1f,
        )
        assertEquals(Vec3(1f, 0f, 0f), uniforms.axisX)
        assertEquals(Vec3(0f, 1f, 0f), uniforms.axisY)
        assertEquals(Vec3(0f, 0f, 1f), uniforms.axisZ)

        // Active bind sets cubemap + box uniforms.
        val boundFloats = mutableMapOf<String, Float>()
        val boundCubemaps = mutableMapOf<String, String>()
        assertTrue(state.update("probeCube_128", uniforms))
        assertTrue(state.hasBoundProbe)
        assertTrue(state.referencesAny(listOf("probeCube_128")))
        LocalBoxProbeBindingLogic.applyBoxProbeParams(
            probeTexture = "probeCube_128",
            fallbackCubemap = "whiteCubemap",
            uniforms = uniforms,
            caps = allCaps,
            setFloat = { k, v -> boundFloats[k] = v },
            setFloat3 = { _, _, _, _ -> },
            setFloat4 = { _, _, _, _, _ -> },
            setCubemap = { k, v -> boundCubemaps[k] = v },
        )
        assertEquals("probeCube_128", boundCubemaps[LocalBoxProbeBindingLogic.PARAM_MAP])
        assertEquals(1f, boundFloats[LocalBoxProbeBindingLogic.PARAM_WEIGHT]!!, 1e-5f)

        // Default / sphere fallback (null texture) binds whiteCubemap with weight 0.
        boundFloats.clear()
        boundCubemaps.clear()
        LocalBoxProbeBindingLogic.applyBoxProbeParams(
            probeTexture = null,
            fallbackCubemap = "whiteCubemap",
            uniforms = null,
            caps = allCaps,
            setFloat = { k, v -> boundFloats[k] = v },
            setFloat3 = { _, _, _, _ -> },
            setFloat4 = { _, _, _, _, _ -> },
            setCubemap = { k, v -> boundCubemaps[k] = v },
        )
        assertEquals("whiteCubemap", boundCubemaps[LocalBoxProbeBindingLogic.PARAM_MAP])
        assertEquals(0f, boundFloats[LocalBoxProbeBindingLogic.PARAM_WEIGHT]!!, 1e-5f)

        // Unbinding before deferred destruction rebinds BOTH active and retired MaterialInstances to whiteCubemap.
        data class FakeMi(val id: String, val alive: Boolean, val hasBoxParams: Boolean)
        val activeMis = listOf(FakeMi("lit1", true, true), FakeMi("litDead", false, true))
        val retiredMis = listOf(FakeMi("retiredLit1", true, true), FakeMi("retiredNoParams", true, false))
        val reboundMaps = mutableMapOf<String, String>()
        val reboundWeights = mutableMapOf<String, Float>()

        val count = LocalBoxProbeBindingLogic.unbindAllInstancesToFallback(
            activeInstances = activeMis,
            retiredInstances = retiredMis,
            fallbackCubemap = "whiteCubemap",
            isInstanceAlive = { it.alive },
            capsFor = { if (it.hasBoxParams) allCaps else noCaps },
            setFloat = { mi, _, v -> reboundWeights[mi.id] = v },
            setCubemap = { mi, _, tex -> reboundMaps[mi.id] = tex },
        )
        assertEquals(2, count)
        assertEquals("whiteCubemap", reboundMaps["lit1"])
        assertEquals("whiteCubemap", reboundMaps["retiredLit1"])
        assertEquals(0f, reboundWeights["lit1"]!!, 1e-5f)
        assertEquals(0f, reboundWeights["retiredLit1"]!!, 1e-5f)
        assertFalse("litDead" in reboundMaps)
        assertFalse("retiredNoParams" in reboundMaps)
    }
}
