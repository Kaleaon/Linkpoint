package app.linkpoint.viewer.world

import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.Vec3
import com.google.android.filament.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.UUID
import kotlin.math.sqrt

class FilamentTextureAnimStepperTest {
    private data class RecordedUv(
        val repeatU: Float,
        val repeatV: Float,
        val offsetU: Float,
        val offsetV: Float,
        val rotation: Float,
    )

    private class FakeDrawn(
        val localId: Long,
        val faceIndices: IntArray,
        val apps: List<FaceAppearance?>,
        var worldCenterPos: Vec3,
        val worldHalfExtents: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
        var worldCenterRot: Quat = Quat.IDENTITY,
    ) {
        var appliedTexAnimUv: FloatArray? = null

        fun ensureAppliedTexAnimUv(): FloatArray {
            appliedTexAnimUv?.let { return it }
            return FilamentTextureAnimStepper.createAppliedUvCache(faceIndices.size).also {
                appliedTexAnimUv = it
            }
        }

        fun invalidateTexAnimUv(faceSlot: Int) {
            FilamentTextureAnimStepper.invalidateFace(appliedTexAnimUv, faceSlot)
        }
    }

    private fun makeAppearance(
        repeatU: Float = 1f,
        repeatV: Float = 1f,
        offsetU: Float = 0f,
        offsetV: Float = 0f,
        rotation: Float = 0f,
    ): FaceAppearance = FaceAppearance(
        textureId = FaceAppearance.NULL_ID,
        color = floatArrayOf(1f, 1f, 1f, 1f),
        repeatU = repeatU,
        repeatV = repeatV,
        glow = 0f,
        offsetU = offsetU,
        offsetV = offsetV,
        rotation = rotation,
    )

    private fun forwardLookingFrustum(): FrustumCuller = FrustumCuller.fromCamera(
        pose = CameraPose(
            eye = Vec3(0f, 0f, 0f),
            center = Vec3(10f, 0f, 0f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        ),
        aspect = 16f / 9f,
        near = 0.1f,
        far = 128f,
    )

    private fun makeAnimatedPrim(
        localId: Long,
        pos: Vec3,
        anim: TextureAnimParams?,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        position = pos,
        scale = Vec3(1f, 1f, 1f),
        textureAnim = anim,
    )

    @Test
    fun `frustum culling skips off-screen world prims and resumes exact phase on re-entry or null culler`() {
        val anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 1,
            sizeY = 1,
            start = 0.1f,
            length = 1.0f,
            rate = 0.5f,
        )
        val scene = SceneStore()
        val inFrustumObj = makeAnimatedPrim(localId = 1L, pos = Vec3(15f, 0f, 0f), anim = anim)
        val behindCamObj = makeAnimatedPrim(localId = 2L, pos = Vec3(-15f, 0f, 0f), anim = anim)
        scene.putForTest(inFrustumObj)
        scene.putForTest(behindCamObj)

        val baseApp = makeAppearance(repeatU = 2f, repeatV = 3f, offsetU = 0.25f, offsetV = -0.1f, rotation = 0.5f)
        val defaultApp = makeAppearance()
        val dIn = FakeDrawn(1L, intArrayOf(0, 1), listOf(baseApp, baseApp), inFrustumObj.position)
        val dOut = FakeDrawn(2L, intArrayOf(0, 1), listOf(baseApp, baseApp), behindCamObj.position)
        val drawn = mapOf(1L to dIn, 2L to dOut)
        val ids = listOf(1L, 2L)
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
        val culler = forwardLookingFrustum()

        val recorded = HashMap<Long, MutableMap<Int, RecordedUv>>()
        val updated1 = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = ids,
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 1.25f,
            frustumCuller = culler,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { d, slot, ru, rv, ou, ov, rot ->
                recorded.getOrPut(d.localId) { HashMap() }[slot] = RecordedUv(ru, rv, ou, ov, rot)
                true
            },
        )

        assertEquals(2, updated1)
        assertNotNull("In-frustum prim should allocate lazy UV cache", dIn.appliedTexAnimUv)
        assertNull("Off-screen prim must not allocate lazy UV cache while culled", dOut.appliedTexAnimUv)
        assertTrue(1L in recorded)
        assertTrue(2L !in recorded)

        // Move previously off-screen prim into the frustum at a later timestamp: exact phase without drift.
        dOut.worldCenterPos = Vec3(20f, 0f, 0f)
        val t2 = 3.75f
        val updated2 = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = ids,
            drawn = drawn,
            scene = scene,
            elapsedSeconds = t2,
            frustumCuller = culler,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { d, slot, ru, rv, ou, ov, rot ->
                recorded.getOrPut(d.localId) { HashMap() }[slot] = RecordedUv(ru, rv, ou, ov, rot)
                true
            },
        )
        assertEquals(4, updated2)
        val expectedAtT2 = anim.applyTo(baseApp, 0, t2)
        assertEquals(
            RecordedUv(
                expectedAtT2.repeatU,
                expectedAtT2.repeatV,
                expectedAtT2.offsetU,
                expectedAtT2.offsetV,
                expectedAtT2.rotation,
            ),
            recorded[2L]?.get(0),
        )

        // With frustumCuller == null (initialization before first frustum), even behind-camera prim updates.
        dOut.worldCenterPos = Vec3(-30f, 0f, 0f)
        val t3 = 4.5f
        val updated3 = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(2L),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = t3,
            frustumCuller = null,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { d, slot, ru, rv, ou, ov, rot ->
                recorded.getOrPut(d.localId) { HashMap() }[slot] = RecordedUv(ru, rv, ou, ov, rot)
                true
            },
        )
        assertEquals(2, updated3)
    }

    @Test
    fun `rotated elongated prims are not falsely culled when rotated into the frustum`() {
        val anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 1,
            sizeY = 1,
            start = 0f,
            length = 1f,
            rate = 0.5f,
        )
        val culler = forwardLookingFrustum()
        val defaultApp = makeAppearance()
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
        val invSqrt2 = 1f / sqrt(2f)

        // Camera looks along +X from origin (fovY = 60 deg, aspect = 16/9, near = 0.1):
        // - At x=10m, frustum half-width (Y) is ~10.26m and half-height (Z) is ~5.77m.
        // - At x=18m, frustum half-height (Z) is ~10.39m.
        // Case 1 (rotY 90 deg): half-extents (8, 0.1, 0.1) at (10, 0, 12):
        //   unrotated X=[2..18], Z=[11.9..12.1] > 10.39m -> culled;
        //   rotated 90 deg around Y -> Z=[4..20] intersects Z<=5.77m -> visible.
        // Case 2 (rotX 90 deg): half-extents (0.1, 0.1, 8) at (10, 15, 0):
        //   unrotated X=[9.9..10.1], Y=[14.9..15.1] > 10.37m -> culled;
        //   rotated 90 deg around X -> Y=[7..23] intersects Y<=10.26m -> visible.
        // Case 3 (rotZ 90 deg): half-extents (0.1, 8, 0.1) at (-3, 0, 0) behind camera:
        //   unrotated X=[-3.1..-2.9] < near -> culled;
        //   rotated 90 deg around Z -> X=[-11..5] extends in front of camera -> visible.
        // Case 4 (degenerate zero quat): falls back to rotation-invariant sphere half-extent.
        val scene = SceneStore()
        val idRotY = 20_001L
        val idRotX = 20_002L
        val idRotZ = 20_003L
        val idDegenerateQuat = 20_004L
        val posAbove = Vec3(10f, 0f, 12f)
        val posSide = Vec3(10f, 15f, 0f)
        val posBehind = Vec3(-3f, 0f, 0f)
        scene.putForTest(makeAnimatedPrim(idRotY, posAbove, anim))
        scene.putForTest(makeAnimatedPrim(idRotX, posSide, anim))
        scene.putForTest(makeAnimatedPrim(idRotZ, posBehind, anim))
        scene.putForTest(makeAnimatedPrim(idDegenerateQuat, posSide, anim))

        val drawnRotY = FakeDrawn(idRotY, intArrayOf(0), listOf(defaultApp), posAbove, Vec3(8f, 0.1f, 0.1f), Quat.IDENTITY)
        val drawnRotX = FakeDrawn(idRotX, intArrayOf(0), listOf(defaultApp), posSide, Vec3(0.1f, 0.1f, 8f), Quat.IDENTITY)
        val drawnRotZ = FakeDrawn(idRotZ, intArrayOf(0), listOf(defaultApp), posBehind, Vec3(0.1f, 8f, 0.1f), Quat.IDENTITY)
        val drawnDegenerate = FakeDrawn(
            idDegenerateQuat,
            intArrayOf(0),
            listOf(defaultApp),
            posSide,
            Vec3(0.1f, 0.1f, 8f),
            Quat(0f, 0f, 0f, 0f),
        )
        val drawn = mapOf(
            idRotY to drawnRotY,
            idRotX to drawnRotX,
            idRotZ to drawnRotZ,
            idDegenerateQuat to drawnDegenerate,
        )

        // First verify all three unrotated elongated prims outside the frustum ARE culled.
        val unrotatedUpdated = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(idRotY, idRotX, idRotZ),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.5f,
            frustumCuller = culler,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldCenterRotOf = { it.worldCenterRot },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, _, _, _, _, _, _ -> true },
        )
        assertEquals("Unrotated elongated prims outside frustum should be culled", 0, unrotatedUpdated)

        // Rotate each prim 90 deg so its long axis reaches into the frustum.
        drawnRotY.worldCenterRot = Quat(0f, invSqrt2, 0f, invSqrt2)
        drawnRotX.worldCenterRot = Quat(invSqrt2, 0f, 0f, invSqrt2)
        drawnRotZ.worldCenterRot = Quat(0f, 0f, invSqrt2, invSqrt2)
        val rotatedUpdated = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(idRotY, idRotX, idRotZ, idDegenerateQuat),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.5f,
            frustumCuller = culler,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldCenterRotOf = { it.worldCenterRot },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, _, _, _, _, _, _ -> true },
        )
        assertEquals("All four visible rotated/fallback elongated prims must update", 4, rotatedUpdated)
    }

    @Test
    fun `gpu-skinned rigged attachments and animesh use expanded localBoundingBox culling envelope`() {
        val anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 1,
            sizeY = 1,
            start = 0f,
            length = 1f,
            rate = 0.5f,
        )
        val culler = forwardLookingFrustum()
        val defaultApp = makeAppearance()
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)

        // Bind-pose raw local half-extents around pelvis are tiny (0.15m), while Filament's
        // GPU-skinned localBoundingBox expands to +-2.2m XY / +-2.5m Z for posed limbs/gestures.
        val rawLocalHalfExtents = Vec3(0.15f, 0.15f, 0.15f)
        val gpuSkinnedLocalBox = Box(0f, 0f, 0f, 2.2f, 2.2f, 2.5f)
        val expandedCullingHalfExtents = cullingLocalHalfExtentsFromBox(rawLocalHalfExtents, gpuSkinnedLocalBox)
        assertEquals(2.2f, expandedCullingHalfExtents.x, 1e-5f)
        assertEquals(2.2f, expandedCullingHalfExtents.y, 1e-5f)
        assertEquals(2.5f, expandedCullingHalfExtents.z, 1e-5f)

        // Verify asymmetric localBoundingBox centers are conservatively enclosed around origin.
        val asymmetricBox = Box(0.5f, -0.3f, 0.4f, 1.0f, 0.8f, 1.2f)
        val asymmetricExtents = cullingLocalHalfExtentsFromBox(rawLocalHalfExtents, asymmetricBox)
        assertEquals(1.5f, asymmetricExtents.x, 1e-5f)
        assertEquals(1.1f, asymmetricExtents.y, 1e-5f)
        assertEquals(1.6f, asymmetricExtents.z, 1e-5f)

        // Place root/pelvis at (10, 0, 7.2): frustum top at x=10 is z~5.77m.
        // Unexpanded +-0.15m spans z=[7.05, 7.35] (falsely culled), while expanded +-2.5m spans
        // z=[4.7, 9.7] (intersects frustum, so visible posed attachment/Animesh keeps animating).
        val scene = SceneStore()
        val riggedAttachId = 30_001L
        val animeshId = 30_002L
        val farAnimeshId = 30_003L
        val nearTopPos = Vec3(10f, 0f, 7.2f)
        val farOutsidePos = Vec3(10f, 0f, 20f)
        scene.putForTest(makeAnimatedPrim(riggedAttachId, nearTopPos, anim))
        scene.putForTest(makeAnimatedPrim(animeshId, nearTopPos, anim))
        scene.putForTest(makeAnimatedPrim(farAnimeshId, farOutsidePos, anim))

        val drawnRiggedAttach = FakeDrawn(
            riggedAttachId,
            intArrayOf(0),
            listOf(defaultApp),
            nearTopPos,
            expandedCullingHalfExtents,
        )
        val drawnAnimesh = FakeDrawn(
            animeshId,
            intArrayOf(0),
            listOf(defaultApp),
            nearTopPos,
            expandedCullingHalfExtents,
        )
        val drawnFarAnimesh = FakeDrawn(
            farAnimeshId,
            intArrayOf(0),
            listOf(defaultApp),
            farOutsidePos,
            expandedCullingHalfExtents,
        )
        val drawn = mapOf(
            riggedAttachId to drawnRiggedAttach,
            animeshId to drawnAnimesh,
            farAnimeshId to drawnFarAnimesh,
        )

        val updated = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(riggedAttachId, animeshId, farAnimeshId),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.5f,
            frustumCuller = culler,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldCenterRotOf = { it.worldCenterRot },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, _, _, _, _, _, _ -> true },
        )
        assertEquals(
            "Visible GPU-skinned rigged attachment and Animesh must update while far-outside Animesh stays culled",
            2,
            updated,
        )
        assertNotNull(drawnRiggedAttach.appliedTexAnimUv)
        assertNotNull(drawnAnimesh.appliedTexAnimUv)
        assertNull(drawnFarAnimesh.appliedTexAnimUv)
    }

    @Test
    fun `discrete sprite-sheet animation deduplicates unchanged frames and uploads only on frame transitions`() {
        // 4x4 sprite sheet advancing at 2 frames per second (each frame lasts 0.5s).
        val spriteAnim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 4,
            sizeY = 4,
            start = 0f,
            length = 16f,
            rate = 2f,
        )
        val scene = SceneStore()
        val obj = makeAnimatedPrim(localId = 10L, pos = Vec3(10f, 0f, 0f), anim = spriteAnim)
        scene.putForTest(obj)
        val defaultApp = makeAppearance()
        val drawnObj = FakeDrawn(10L, intArrayOf(0, 1, 2, 3), List(4) { defaultApp }, obj.position)
        val drawn = mapOf(10L to drawnObj)
        val ids = listOf(10L)
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
        val culler = forwardLookingFrustum()

        var totalUploads = 0
        // Step 60 frames at 60 FPS (0.0s .. 0.9833s): only 2 discrete sprite frames (0 at t=0.0, 1 at t=0.5).
        for (frame in 0 until 60) {
            val t = frame / 60f
            totalUploads += FilamentTextureAnimStepper.step(
                texAnimDrawnIds = ids,
                drawn = drawn,
                scene = scene,
                elapsedSeconds = t,
                frustumCuller = culler,
                uvScratch = scratch,
                defaultAppearance = defaultApp,
                faceCountOf = { it.faceIndices.size },
                faceIndexOf = { d, slot -> d.faceIndices[slot] },
                appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
                worldCenterPosOf = { it.worldCenterPos },
                worldHalfExtentsOf = { it.worldHalfExtents },
                ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
                applyFaceUv = { _, _, _, _, _, _, _ -> true },
            )
        }

        // 4 faces * 2 distinct discrete frames = 8 uploads instead of 4 * 60 = 240.
        assertEquals(8, totalUploads)
    }

    @Test
    fun `all llSetTextureAnim modes match TextureAnimParams applyTo parity`() {
        val modes = listOf(
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH, TextureAnimParams.ALL_SIDES, 1, 1, 0.2f, 1.0f, 0.7f),
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP, TextureAnimParams.ALL_SIDES, 4, 2, 1f, 8f, 3.0f),
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.ROTATE or TextureAnimParams.SMOOTH, TextureAnimParams.ALL_SIDES, 1, 1, 0.5f, 6.28f, 1.2f),
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SCALE or TextureAnimParams.SMOOTH, TextureAnimParams.ALL_SIDES, 1, 1, 0.5f, 2.0f, 0.9f),
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.PING_PONG or TextureAnimParams.SMOOTH, TextureAnimParams.ALL_SIDES, 1, 1, 0f, 1.5f, 1.1f),
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.REVERSE or TextureAnimParams.SMOOTH, 1, 1, 1, 0.3f, 1.0f, 0.8f),
            TextureAnimParams(TextureAnimParams.ANIM_ON or TextureAnimParams.SMOOTH, TextureAnimParams.ALL_SIDES, 1, 1, 0f, 1.0f, 0.5f),
        )
        val defaultApp = makeAppearance(repeatU = 1.5f, repeatV = 2.0f, offsetU = 0.1f, offsetV = -0.2f, rotation = 0.25f)
        val face0App = makeAppearance(repeatU = 3f, repeatV = 0.5f, offsetU = -0.3f, offsetV = 0.4f, rotation = 1.0f)
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)

        for ((idx, anim) in modes.withIndex()) {
            val localId = 100L + idx
            val scene = SceneStore()
            val obj = makeAnimatedPrim(localId, Vec3(5f, 0f, 0f), anim)
            scene.putForTest(obj)
            val drawnObj = FakeDrawn(localId, intArrayOf(0, 1), listOf(face0App, null), obj.position)
            val drawn = mapOf(localId to drawnObj)
            val lastUploaded = HashMap<Int, RecordedUv>()

            for (t in floatArrayOf(0f, 0.37f, 1.25f, 3.8f)) {
                val _ = FilamentTextureAnimStepper.step(
                    texAnimDrawnIds = listOf(localId),
                    drawn = drawn,
                    scene = scene,
                    elapsedSeconds = t,
                    frustumCuller = null,
                    uvScratch = scratch,
                    defaultAppearance = defaultApp,
                    faceCountOf = { it.faceIndices.size },
                    faceIndexOf = { d, slot -> d.faceIndices[slot] },
                    appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
                    worldCenterPosOf = { it.worldCenterPos },
                    worldHalfExtentsOf = { it.worldHalfExtents },
                    ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
                    applyFaceUv = { _, slot, ru, rv, ou, ov, rot ->
                        lastUploaded[slot] = RecordedUv(ru, rv, ou, ov, rot)
                        true
                    },
                )
                for (slot in 0 until 2) {
                    val faceIdx = drawnObj.faceIndices[slot]
                    if (!anim.appliesToFace(faceIdx)) {
                        assertNull("Mode $idx face $faceIdx should not be updated", lastUploaded[slot])
                        continue
                    }
                    val base = drawnObj.apps[slot] ?: defaultApp
                    val expected = anim.applyTo(base, faceIdx, t)
                    assertEquals(
                        "Mode $idx face $faceIdx at t=$t must match applyTo",
                        RecordedUv(expected.repeatU, expected.repeatV, expected.offsetU, expected.offsetV, expected.rotation),
                        lastUploaded[slot],
                    )
                }
            }
        }
    }

    @Test
    fun `HUD stepping skips world frustum culling and deduplicates unchanged frames`() {
        val anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 2,
            sizeY = 2,
            start = 0f,
            length = 4f,
            rate = 1f,
        )
        val scene = SceneStore()
        // World position is far behind the world camera; HUD stepping passes frustumCuller = null.
        val hudPrim = makeAnimatedPrim(localId = 77L, pos = Vec3(-500f, -500f, -500f), anim = anim)
        scene.putForTest(hudPrim)
        val defaultApp = makeAppearance()
        val drawnHud = FakeDrawn(77L, intArrayOf(0, 1), listOf(defaultApp, defaultApp), hudPrim.position)
        val drawn = mapOf(77L to drawnHud)
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)

        val first = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(77L),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.1f,
            frustumCuller = null,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, _, _, _, _, _, _ -> true },
        )
        assertEquals(2, first)

        // Same sprite cell -> 0 uploads.
        val second = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(77L),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.4f,
            frustumCuller = null,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, _, _, _, _, _, _ -> true },
        )
        assertEquals(0, second)
    }

    @Test
    fun `invalidating cached face UV forces immediate re-upload and failed upload retries`() {
        val anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 4,
            sizeY = 4,
            start = 0f,
            length = 16f,
            rate = 1f,
        )
        val scene = SceneStore()
        val obj = makeAnimatedPrim(localId = 55L, pos = Vec3(5f, 0f, 0f), anim = anim)
        scene.putForTest(obj)
        val defaultApp = makeAppearance()
        val drawnObj = FakeDrawn(55L, intArrayOf(0, 1, 2), List(3) { defaultApp }, obj.position)
        val drawn = mapOf(55L to drawnObj)
        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)

        // First call fails on face 2 -> faces 0 and 1 cached, face 2 retries next frame.
        val uploadedFirst = ArrayList<Int>()
        val count1 = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(55L),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.2f,
            frustumCuller = null,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, slot, _, _, _, _, _ ->
                uploadedFirst += slot
                slot != 2
            },
        )
        assertEquals(2, count1)
        assertEquals(listOf(0, 1, 2), uploadedFirst)

        // Second call at same timestamp retries only face 2.
        val uploadedSecond = ArrayList<Int>()
        val count2 = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(55L),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.2f,
            frustumCuller = null,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, slot, _, _, _, _, _ ->
                uploadedSecond += slot
                true
            },
        )
        assertEquals(1, count2)
        assertEquals(listOf(2), uploadedSecond)

        // Invalidate face 1 (e.g. material instance replaced during async texture bind).
        drawnObj.invalidateTexAnimUv(1)
        val uploadedAfterInvalidate = ArrayList<Int>()
        val count3 = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = listOf(55L),
            drawn = drawn,
            scene = scene,
            elapsedSeconds = 0.2f,
            frustumCuller = null,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps.getOrNull(slot) },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, slot, _, _, _, _, _ ->
                uploadedAfterInvalidate += slot
                true
            },
        )
        assertEquals(1, count3)
        assertEquals(listOf(1), uploadedAfterInvalidate)
    }

    @Test
    fun `microbenchmark 100 animated prims x 4 faces x 60 frames has zero steady-state allocations and fewer JNI calls`() {
        val primCount = 100
        val facesPerPrim = 4
        val frameCount = 60
        val scene = SceneStore()
        val drawn = HashMap<Long, FakeDrawn>(primCount)
        val ids = ArrayList<Long>(primCount)
        val culler = forwardLookingFrustum()

        val discreteSprite = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 4,
            sizeY = 4,
            start = 0f,
            length = 16f,
            rate = 4f,
        )
        val smoothSlide = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.LOOP or TextureAnimParams.SMOOTH,
            face = TextureAnimParams.ALL_SIDES,
            sizeX = 1,
            sizeY = 1,
            start = 0f,
            length = 1f,
            rate = 0.5f,
        )
        val defaultApp = makeAppearance()
        val baseApps = List(facesPerPrim) { defaultApp }
        val faceIndices = IntArray(facesPerPrim) { it }

        val invSqrt2 = 1f / sqrt(2f)
        for (i in 0 until primCount) {
            // Use realistic Second Life localIds well outside JVM LongCache (-128..127) so any
            // hidden Long boxing on hot Map/SceneStore lookups is exposed by allocation tracking.
            val id = 10_001L + i
            // Half of the prims are off-screen behind the camera; half are in-frustum.
            val pos = if (i < primCount / 2) Vec3(10f + (i % 10) * 2f, (i % 5) - 2f, 0f) else Vec3(-20f - i, 0f, 0f)
            val rot = if (i % 2 == 0) Quat.IDENTITY else Quat(0f, 0f, invSqrt2, invSqrt2)
            // Mix discrete sprite-sheet (75%) and smooth slide (25%) animations.
            val anim = if (i % 4 == 0) smoothSlide else discreteSprite
            val obj = makeAnimatedPrim(id, pos, anim)
            scene.putForTest(obj)
            drawn[id] = FakeDrawn(id, faceIndices, baseApps, pos, worldCenterRot = rot)
            ids.add(id)
        }

        var baselineSink = 0f
        var baselineJniCalls = 0
        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val canMeasureAlloc = threadBean?.isThreadAllocatedMemorySupported == true &&
            threadBean.isThreadAllocatedMemoryEnabled

        val baselineAllocStart = if (canMeasureAlloc) threadBean.currentThreadAllocatedBytes else -1L
        for (frame in 0 until frameCount) {
            val t = frame / 60f
            for (idx in ids.indices) {
                val localId = ids[idx]
                val d = drawn[localId] ?: continue
                val o = scene.get(localId) ?: continue
                val anim = o.textureAnim ?: continue
                if (!anim.isEnabled) continue
                for (f in 0 until facesPerPrim) {
                    val faceIdx = d.faceIndices[f]
                    if (!anim.appliesToFace(faceIdx)) continue
                    val base = d.apps[f] ?: defaultApp
                    val animated = anim.applyTo(base, faceIdx, t)
                    baselineSink += animated.offsetU + animated.rotation
                    // Legacy path always issued 3 JNI calls: getMaterialInstanceAt + 2x setParameter.
                    baselineJniCalls += 3
                }
            }
        }
        val baselineAllocBytes = if (canMeasureAlloc) threadBean.currentThreadAllocatedBytes - baselineAllocStart else -1L

        val scratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
        var stepperSink = 0f
        fun runFrame(t: Float): Int = FilamentTextureAnimStepper.step(
            texAnimDrawnIds = ids,
            drawn = drawn,
            scene = scene,
            elapsedSeconds = t,
            frustumCuller = culler,
            uvScratch = scratch,
            defaultAppearance = defaultApp,
            faceCountOf = { it.faceIndices.size },
            faceIndexOf = { d, slot -> d.faceIndices[slot] },
            appearanceOf = { d, slot -> d.apps[slot] },
            worldCenterPosOf = { it.worldCenterPos },
            worldCenterRotOf = { it.worldCenterRot },
            worldHalfExtentsOf = { it.worldHalfExtents },
            ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
            applyFaceUv = { _, _, _, _, ou, _, rot ->
                stepperSink += ou + rot
                true
            },
        )

        // Warmup so lazy per-prim UV caches and JIT compilation settle before steady-state measurement.
        for (w in 0 until 60) {
            val _ = runFrame((w - 60) / 60f)
        }

        var stepperJniCalls = 0
        var minStepperAllocBytes = Long.MAX_VALUE
        for (pass in 0 until 3) {
            var passJniCalls = 0
            val stepperAllocStart = if (canMeasureAlloc) threadBean.currentThreadAllocatedBytes else -1L
            for (frame in 0 until frameCount) {
                val updatedFaces = runFrame(frame / 60f)
                passJniCalls += updatedFaces * 3
            }
            val passAllocBytes = if (canMeasureAlloc) threadBean.currentThreadAllocatedBytes - stepperAllocStart else -1L
            if (pass == 0) {
                stepperJniCalls = passJniCalls
            }
            if (canMeasureAlloc && passAllocBytes < minStepperAllocBytes) {
                minStepperAllocBytes = passAllocBytes
            }
        }
        val stepperAllocBytes = if (canMeasureAlloc) minStepperAllocBytes else -1L

        // Prevent dead-code elimination of benchmark sinks.
        assertTrue(baselineSink.isFinite() && stepperSink.isFinite())
        assertEquals(primCount * facesPerPrim * frameCount * 3, baselineJniCalls)
        assertTrue(
            "Expected stepper JNI calls ($stepperJniCalls) to be far below baseline ($baselineJniCalls)",
            stepperJniCalls < baselineJniCalls / 4,
        )
        if (canMeasureAlloc) {
            assertTrue(
                "Expected legacy baseline to allocate heap memory, got $baselineAllocBytes bytes",
                baselineAllocBytes > 0L,
            )
            assertEquals(
                "Expected zero steady-state heap allocations in FilamentTextureAnimStepper (baseline allocated $baselineAllocBytes bytes)",
                0L,
                stepperAllocBytes,
            )
        }
    }
}
