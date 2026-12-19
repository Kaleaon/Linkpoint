package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.LocalReflectionProbeAmbiance
import app.linkpoint.core.scene.PCode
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
}
