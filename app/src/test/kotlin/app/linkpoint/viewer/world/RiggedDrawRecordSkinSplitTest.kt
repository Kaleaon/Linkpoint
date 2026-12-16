package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawnObject
import app.linkpoint.viewer.world.gles.GlesDynamicDrawnIndex
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import app.linkpoint.viewer.world.gles.selectGlesCpuSkinningFaces
import app.linkpoint.viewer.world.gles.updateGlesRiggedPoseInPlace
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.util.UUID

class RiggedDrawRecordSkinSplitTest {

    private fun makeBuffer(
        faceIndex: Int,
        isRigged: Boolean,
    ): GlesMeshBuffer = GlesMeshBuffer(
        vbo = faceIndex + 1,
        ibo = faceIndex + 101,
        indexCount = 3,
        indexType = 0x1403,
        vertexCount = 3,
        faceIndex = faceIndex,
        isRigged = isRigged,
        boundsCenter = Vec3.ZERO,
        boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
    )

    private fun makeRiggedFace(faceIndex: Int): MeshFace = MeshFace(
        faceIndex = faceIndex,
        positions = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
        normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
        uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
        indices = intArrayOf(0, 1, 2),
        skinJoints = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        skinWeights = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
    )

    @Test
    fun `Filament Drawn and GlesDrawnObject do not declare any LlMesh Decoded fields`() {
        val filamentDecodedFields =
            WorldRenderer.Drawn::class.java.declaredFields.filter { it.type == LlMesh.Decoded::class.java }
        val glesDecodedFields =
            GlesDrawnObject::class.java.declaredFields.filter { it.type == LlMesh.Decoded::class.java }

        assertTrue(
            "WorldRenderer.Drawn must not declare LlMesh.Decoded fields, found: $filamentDecodedFields",
            filamentDecodedFields.isEmpty(),
        )
        assertTrue(
            "GlesDrawnObject must not declare LlMesh.Decoded fields, found: $glesDecodedFields",
            glesDecodedFields.isEmpty(),
        )
        assertTrue(
            "WorldRenderer.Drawn must expose riggedSkin",
            WorldRenderer.Drawn::class.java.declaredFields.any {
                it.name == "riggedSkin" && it.type == LlMesh.MeshSkin::class.java
            },
        )
        assertTrue(
            "WorldRenderer.Drawn must expose cpuSkinningFaces",
            WorldRenderer.Drawn::class.java.declaredFields.any {
                it.name == "cpuSkinningFaces" && it.type == List::class.java
            },
        )
        assertTrue(
            "GlesDrawnObject must expose riggedSkin",
            GlesDrawnObject::class.java.declaredFields.any {
                it.name == "riggedSkin" && it.type == LlMesh.MeshSkin::class.java
            },
        )
        assertTrue(
            "GlesDrawnObject must expose cpuSkinningFaces",
            GlesDrawnObject::class.java.declaredFields.any {
                it.name == "cpuSkinningFaces" && it.type == List::class.java
            },
        )
    }

    @Test
    fun `GPU-skinned GlesDrawnObject keeps riggedSkin without pinning LlMesh Decoded or MeshFace arrays`() {
        var decodedRef: WeakReference<LlMesh.Decoded>? = null
        var faceRef: WeakReference<MeshFace>? = null

        fun buildGpuSkinnedRecord(): GlesDrawnObject {
            val face = makeRiggedFace(faceIndex = 0)
            val decoded = LlMesh.Decoded(
                lod = "high_lod",
                faces = listOf(face),
                hasSkin = true,
                skin = AvatarBodyMesh.SKIN,
            )
            decodedRef = WeakReference(decoded)
            faceRef = WeakReference(face)
            return GlesDrawnObject(
                localId = 1001L,
                signature = 7,
                faces = listOf(makeBuffer(faceIndex = 0, isRigged = true)),
                apps = listOf(null),
                isRiggedAttachment = true,
                ownerAvatarLocalId = 10L,
                riggedSkin = decoded.skin,
                cpuSkinningFaces = selectGlesCpuSkinningFaces(listOf(null)),
                isGpuSkinned = true,
                boneCount = AvatarBodyMesh.SKIN.jointNames.size,
            )
        }

        val drawn = buildGpuSkinnedRecord()
        assertSame(AvatarBodyMesh.SKIN, drawn.riggedSkin)
        assertNull("Fully GPU-skinned record must not retain cpuSkinningFaces", drawn.cpuSkinningFaces)

        repeat(6) {
            System.gc()
            System.runFinalization()
            if (decodedRef?.get() == null && faceRef?.get() == null) return@repeat
            Thread.sleep(10)
        }

        assertNull("LlMesh.Decoded must be eligible for GC while GPU-skinned draw record is live", decodedRef?.get())
        assertNull("MeshFace vertex arrays must be eligible for GC while GPU-skinned draw record is live", faceRef?.get())
        assertSame(AvatarBodyMesh.SKIN, drawn.riggedSkin)
    }

    @Test
    fun `mixed-face OpenGL ES record retains only non-GPU-skinned faces and updates both paths in place`() {
        val skin = AvatarBodyMesh.SKIN
        val gpuFace = AvatarBodyMesh.FACES[0]
        val cpuFace = AvatarBodyMesh.FACES[1]
        val compactedGpu = MeshSkinner.compactFaceJoints(gpuFace, skin.jointNames.size, 56)!!

        val cpuSkinningFaces = selectGlesCpuSkinningFaces(listOf(null, cpuFace))
        assertNotNull(cpuSkinningFaces)
        assertEquals(2, cpuSkinningFaces!!.size)
        assertNull("GPU-skinned face slot must store null", cpuSkinningFaces[0])
        assertSame("CPU-skinned face slot must retain its MeshFace", cpuFace, cpuSkinningFaces[1])

        val gpuBuf = makeBuffer(faceIndex = gpuFace.faceIndex, isRigged = true)
        val cpuBuf = makeBuffer(faceIndex = cpuFace.faceIndex, isRigged = false)
        val mixedDrawn = GlesDrawnObject(
            localId = 2002L,
            signature = 11,
            faces = listOf(gpuBuf, cpuBuf),
            apps = listOf(null, null),
            isRiggedAttachment = true,
            ownerAvatarLocalId = 20L,
            riggedSkin = skin,
            cpuSkinningFaces = cpuSkinningFaces,
            isGpuSkinned = true,
            boneCount = compactedGpu.activeJointIndices.size,
            faceActiveJoints = listOf(compactedGpu.activeJointIndices, null),
            faceBoneCounts = intArrayOf(compactedGpu.activeJointIndices.size, 0),
        )

        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val pose0 = AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = 0.0f)
        val pose1 = AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = 0.25f)
        val updatedBuffers = mutableListOf<GlesMeshBuffer>()

        val firstChanged = updateGlesRiggedPoseInPlace(
            d = mixedDrawn,
            skin = skin,
            pose = pose0,
            rawFaces = mixedDrawn.cpuSkinningFaces,
            flattenBonePalette = tracker::flattenBonePalette,
            updateStaticVertices = { buf, _ -> updatedBuffers += buf },
        )
        assertTrue("Initial mixed-face update allocates bone scratch", firstChanged)
        assertEquals("Only the CPU-skinned face must receive static vertex uploads", listOf(cpuBuf), updatedBuffers)
        assertNotNull("GPU-skinned face must populate its compacted bone palette", mixedDrawn.faceBoneScratch?.get(0))
        assertNull("CPU-skinned face must not allocate a compacted bone palette", mixedDrawn.faceBoneScratch?.get(1))

        updatedBuffers.clear()
        val steadyChanged = updateGlesRiggedPoseInPlace(
            d = mixedDrawn,
            skin = skin,
            pose = pose1,
            rawFaces = mixedDrawn.cpuSkinningFaces,
            flattenBonePalette = tracker::flattenBonePalette,
            updateStaticVertices = { buf, _ -> updatedBuffers += buf },
        )
        assertFalse("Steady-state mixed-face update must reuse scratch arrays in place", steadyChanged)
        assertEquals("Only the CPU-skinned face must receive static vertex uploads", listOf(cpuBuf), updatedBuffers)
    }

    @Test
    fun `pure CPU-skinned rigged attachment continues to animate via GlesDynamicGeometryStepper`() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val avatar = SimObject(
            localId = 30L,
            fullId = UUID(0x3000L, 30L),
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        val attach = SimObject(
            localId = 301L,
            fullId = UUID(0x3001L, 301L),
            parentId = avatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 5,
        )
        scene.putForTest(avatar)
        scene.putForTest(attach)
        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(128f, 120f, 25f),
        )
        tracker.stateFor(avatar.localId)!!.poseRevision += 1L

        val cpuFaces = AvatarBodyMesh.FACES.take(2)
        val bufs = cpuFaces.map { makeBuffer(faceIndex = it.faceIndex, isRigged = false) }
        val cpuDrawn = GlesDrawnObject(
            localId = attach.localId,
            signature = 1,
            faces = bufs,
            apps = List(bufs.size) { null },
            ownerAvatarLocalId = avatar.localId,
            isBodyAttachment = true,
            isRiggedAttachment = true,
            riggedSkin = AvatarBodyMesh.SKIN,
            cpuSkinningFaces = selectGlesCpuSkinningFaces(cpuFaces),
            isGpuSkinned = false,
        )
        val index = GlesDynamicDrawnIndex()
        index.register(attach, cpuDrawn)
        assertTrue(attach.localId in index.animatedDrawnIds)

        val updatedFaceIndices = mutableListOf<Int>()
        GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = mapOf(attach.localId to cpuDrawn),
            animatedDrawnIds = index.animatedDrawnIds,
            flexDrawnIds = emptySet(),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            elapsedSeconds = 0.016f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { d, skin, pose, rawFaces ->
                updateGlesRiggedPoseInPlace(d, skin, pose, rawFaces, tracker::flattenBonePalette) { buf, _ ->
                    updatedFaceIndices += buf.faceIndex
                }
            },
            updateStaticVertices = { _, _ -> },
            camPos = floatArrayOf(128f, 120f, 25f),
        )

        assertEquals(cpuFaces.map { it.faceIndex }, updatedFaceIndices)
        assertEquals(tracker.stateFor(avatar.localId)!!.poseRevision, cpuDrawn.appliedPoseRevision)
    }

    @Test
    fun `GlesDynamicDrawnIndex tracks rigged Animesh via riggedSkin even when cpuSkinningFaces is null`() {
        val animeshObj = SimObject(
            localId = 401L,
            fullId = UUID(0x4001L, 401L),
            pcode = PCode.PRIM,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
        )
        val gpuAnimeshDrawn = GlesDrawnObject(
            localId = animeshObj.localId,
            signature = 1,
            faces = listOf(makeBuffer(faceIndex = 0, isRigged = true)),
            apps = listOf(null),
            isAnimesh = true,
            animeshRootLocalId = animeshObj.localId,
            riggedSkin = AvatarBodyMesh.SKIN,
            cpuSkinningFaces = null,
            isGpuSkinned = true,
            boneCount = AvatarBodyMesh.SKIN.jointNames.size,
        )
        val index = GlesDynamicDrawnIndex()
        index.register(animeshObj, gpuAnimeshDrawn)
        assertTrue(
            "GPU-skinned rigged Animesh with null cpuSkinningFaces must be registered as animated",
            animeshObj.localId in index.animatedDrawnIds,
        )
    }
}
