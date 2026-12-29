package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Behavioral unit tests for [SharedBoneStagingBuffer] and [AvatarRenderer]'s single-entity
 * split-renderable bone upload helpers.
 */
class AvatarBoneStagingBufferTest {

    @Test
    fun drawnEntityDoesNotDeclarePerEntityBoneBuffers() {
        val fieldNames = WorldRenderer.Drawn::class.java.declaredFields.map { it.name }.toSet()
        assertFalse("WorldRenderer.Drawn must not retain boneBuffer", "boneBuffer" in fieldNames)
        assertFalse("WorldRenderer.Drawn must not retain boneScratch", "boneScratch" in fieldNames)
    }

    @Test
    fun stagingBufferReusesSharedArraysAcrossEqualAndSmallerBoneCounts() {
        val coordinator = SharedAvatarPoseCoordinator()
        val staging = SharedBoneStagingBuffer()
        val pose = AvatarRig.computePose(1.8f)

        val skin26 = AvatarBodyMesh.SKIN
        val count26 = skin26.jointNames.size
        val buf26 = staging.stage(count26) { scratch ->
            coordinator.flattenBonePalette(skin26, pose, scratch)
        }
        assertNotNull(buf26)
        buf26!!
        assertTrue("Shared staging ByteBuffer must be direct", buf26.isDirect)
        assertEquals(ByteOrder.nativeOrder(), buf26.order())
        assertEquals(0, buf26.position())
        assertEquals(count26 * 64, buf26.limit())
        assertEquals(count26 * 64, buf26.capacity())

        val initialScratch = staging.scratch
        val initialBuffer = staging.directBuffer
        assertNotNull(initialScratch)
        assertSame(buf26, initialBuffer)

        val expected26 = MeshSkinner.paletteInto(skin26, pose)
        assertArrayEquals(expected26, readFloats(buf26, count26 * 16), 1e-6f)

        // Smaller bone count must reuse both FloatArray and direct ByteBuffer with updated limit.
        val skin12 = syntheticSkin(12)
        val buf12 = staging.stage(12) { scratch ->
            coordinator.flattenBonePalette(skin12, pose, scratch)
        }
        assertNotNull(buf12)
        buf12!!
        assertSame("FloatArray scratch must be reused for smaller bone count", initialScratch, staging.scratch)
        assertSame("Direct ByteBuffer must be reused for smaller bone count", initialBuffer, staging.directBuffer)
        assertSame(initialBuffer, buf12)
        assertEquals(0, buf12.position())
        assertEquals(12 * 64, buf12.limit())
        assertEquals(count26 * 64, buf12.capacity())

        val expected12 = MeshSkinner.paletteInto(skin12, pose)
        assertArrayEquals(expected12, readFloats(buf12, 12 * 16), 1e-6f)

        // Uploading original bone count again continues to reuse the same pair.
        val buf26Again = staging.stage(count26) { scratch ->
            coordinator.flattenBonePalette(skin26, pose, scratch)
        }
        assertSame(initialScratch, staging.scratch)
        assertSame(initialBuffer, buf26Again)
        assertEquals(count26 * 64, buf26Again!!.limit())
    }

    @Test
    fun stagingBufferGrowsLazilyUpTo255BonesAndRejectsOutOfRangeCounts() {
        val coordinator = SharedAvatarPoseCoordinator()
        val staging = SharedBoneStagingBuffer()
        val pose = AvatarRig.computePose(1.75f)

        // Invalid counts before any allocation must not allocate.
        assertNull(staging.stage(0) { scratch -> coordinator.flattenBonePalette(syntheticSkin(1), pose, scratch) })
        assertNull(staging.stage(-4) { scratch -> coordinator.flattenBonePalette(syntheticSkin(1), pose, scratch) })
        assertNull(staging.stage(256) { scratch -> coordinator.flattenBonePalette(syntheticSkin(256), pose, scratch) })
        assertNull(staging.scratch)
        assertNull(staging.directBuffer)

        val buf60 = staging.stage(60) { scratch ->
            coordinator.flattenBonePalette(syntheticSkin(60), pose, scratch)
        }!!
        assertEquals(60 * 64, buf60.capacity())
        val scratch60 = staging.scratch!!

        val buf159 = staging.stage(159) { scratch ->
            coordinator.flattenBonePalette(syntheticSkin(159), pose, scratch)
        }!!
        assertNotSame(buf60, buf159)
        assertNotSame(scratch60, staging.scratch)
        assertEquals(159 * 64, buf159.capacity())

        val skin255 = syntheticSkin(SharedBoneStagingBuffer.MAX_GPU_BONES)
        val buf255 = staging.stage(SharedBoneStagingBuffer.MAX_GPU_BONES) { scratch ->
            coordinator.flattenBonePalette(skin255, pose, scratch)
        }!!
        assertEquals(255 * 16, staging.scratch!!.size)
        assertEquals(255 * 64, buf255.capacity())
        assertEquals(255 * 64, buf255.limit())
        assertEquals(0, buf255.position())

        val totalStagingBytes = staging.scratch!!.size * Float.SIZE_BYTES + buf255.capacity()
        assertEquals(32_640, totalStagingBytes)
        assertTrue("Total staging memory must stay <= 31.9 KiB (32,665 B)", totalStagingBytes <= 32_665)

        // Out-of-range request after reaching 255 bones must not grow beyond 255.
        assertNull(staging.stage(256) { scratch -> coordinator.flattenBonePalette(syntheticSkin(256), pose, scratch) })
        assertEquals(255 * 16, staging.scratch!!.size)
        assertEquals(255 * 64, staging.directBuffer!!.capacity())
    }

    @Test
    fun stagingBufferClearReleasesReferencesAndReallocatesLazily() {
        val coordinator = SharedAvatarPoseCoordinator()
        val staging = SharedBoneStagingBuffer()
        val pose = AvatarRig.computePose(1.9f)
        val skin = AvatarBodyMesh.SKIN
        val boneCount = skin.jointNames.size

        val firstBuf = staging.stage(boneCount) { scratch ->
            coordinator.flattenBonePalette(skin, pose, scratch)
        }!!
        val firstScratch = staging.scratch!!
        val firstFloats = readFloats(firstBuf, boneCount * 16)

        staging.clear()
        assertNull("Trim/clear must null shared FloatArray", staging.scratch)
        assertNull("Trim/clear must null shared direct ByteBuffer", staging.directBuffer)

        val secondBuf = staging.stage(boneCount) { scratch ->
            coordinator.flattenBonePalette(skin, pose, scratch)
        }!!
        assertNotNull(staging.scratch)
        assertNotNull(staging.directBuffer)
        assertNotSame(firstScratch, staging.scratch)
        assertNotSame(firstBuf, secondBuf)
        assertArrayEquals(firstFloats, readFloats(secondBuf, boneCount * 16), 1e-6f)
    }

    @Test
    fun splitRenderableSyncUploadsActivePoseForSystemAvatarRiggedAttachmentAndAnimesh() {
        val coordinator = SharedAvatarPoseCoordinator()
        val staging = SharedBoneStagingBuffer()

        val avatarId = 101L
        val avatarUuid = UUID.randomUUID()
        val animeshRootId = 202L
        val animeshUuid = UUID.randomUUID()
        val attachmentId = 303L
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = avatarId,
                fullId = avatarUuid,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 10f, 22f),
                scale = Vec3(0.45f, 0.6f, 2.05f),
            ),
        )
        scene.putForTest(
            SimObject(
                localId = animeshRootId,
                fullId = animeshUuid,
                pcode = PCode.PRIM,
                position = Vec3(12f, 10f, 22f),
                scale = Vec3(1f, 1f, 1f),
                isAnimesh = true,
            ),
        )
        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L, ownAvatarId = avatarUuid)

        val mixedPlan = WorldRenderOptimization.resolveSplitRenderablePlan(arrayOf("prim_lit", "prim_lit_blend_2pass"))

        // 1. System avatar body split sync
        val avatarUploads = mutableListOf<Pair<Int, FloatArray>>()
        val avatarSplit = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
            primaryEntity = 10,
            currentBlendEntity = 0,
            currentPrimaryFaceIndices = intArrayOf(0, 1),
            currentBlendFaceIndices = IntArray(0),
            plan = mixedPlan,
            hiddenInScene = false,
            createCompanionEntity = { 11 },
            destroyCompanionEntity = {},
            rebuildRenderable = { _, _, _, _, _ -> },
            updatePriorityAndLayer = { _, _, _ -> },
            applyCompanionTransform = {},
            syncSkinningBones = { ent ->
                val uploaded = AvatarRenderer.uploadResolvedBonesToEntity(
                    coordinator = coordinator,
                    staging = staging,
                    isGpuSkinned = true,
                    boneCount = AvatarBodyMesh.SKIN.jointNames.size,
                    isSystemAvatar = true,
                    isAnimesh = false,
                    riggedSkin = null,
                    objectLocalId = avatarId,
                    animeshRootLocalId = null,
                    ownerAvatarLocalId = avatarId,
                    fallbackScaleZ = 2.05f,
                ) { buf, count ->
                    avatarUploads += ent to readFloats(buf, count * 16)
                }
                assertTrue(uploaded)
            },
        )
        assertTrue(avatarSplit.rebuilt)
        assertEquals(listOf(10, 11), avatarUploads.map { it.first })
        val expectedAvatarPalette = MeshSkinner.paletteInto(AvatarBodyMesh.SKIN, coordinator.poseFor(avatarId)!!)
        assertArrayEquals(expectedAvatarPalette, avatarUploads[0].second, 1e-6f)
        assertArrayEquals(expectedAvatarPalette, avatarUploads[1].second, 1e-6f)

        val sharedScratchAfterAvatar = staging.scratch
        val sharedBufferAfterAvatar = staging.directBuffer

        // 2. Rigged attachment split sync (reuses the same shared buffer when boneCount <= system avatar's)
        val attachmentSkin = syntheticSkin(16)
        val attachmentUploads = mutableListOf<Pair<Int, FloatArray>>()
        val _ = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
            primaryEntity = 20,
            currentBlendEntity = 0,
            currentPrimaryFaceIndices = intArrayOf(0, 1),
            currentBlendFaceIndices = IntArray(0),
            plan = mixedPlan,
            hiddenInScene = false,
            createCompanionEntity = { 21 },
            destroyCompanionEntity = {},
            rebuildRenderable = { _, _, _, _, _ -> },
            updatePriorityAndLayer = { _, _, _ -> },
            applyCompanionTransform = {},
            syncSkinningBones = { ent ->
                val uploaded = AvatarRenderer.uploadResolvedBonesToEntity(
                    coordinator = coordinator,
                    staging = staging,
                    isGpuSkinned = true,
                    boneCount = attachmentSkin.jointNames.size,
                    isSystemAvatar = false,
                    isAnimesh = false,
                    riggedSkin = attachmentSkin,
                    objectLocalId = attachmentId,
                    animeshRootLocalId = null,
                    ownerAvatarLocalId = avatarId,
                    fallbackScaleZ = 2.05f,
                ) { buf, count ->
                    attachmentUploads += ent to readFloats(buf, count * 16)
                }
                assertTrue(uploaded)
            },
        )
        assertEquals(listOf(20, 21), attachmentUploads.map { it.first })
        assertSame(sharedScratchAfterAvatar, staging.scratch)
        assertSame(sharedBufferAfterAvatar, staging.directBuffer)
        val expectedAttachmentPalette = MeshSkinner.paletteInto(attachmentSkin, coordinator.poseFor(avatarId)!!)
        assertArrayEquals(expectedAttachmentPalette, attachmentUploads[0].second, 1e-6f)
        assertArrayEquals(expectedAttachmentPalette, attachmentUploads[1].second, 1e-6f)

        // 3. Animesh split sync (uses animesh pose and Animesh bind-pose fallback when uncached)
        val animeshSkin = syntheticSkin(20)
        val animeshUploads = mutableListOf<Pair<Int, FloatArray>>()
        val _ = WorldRenderOptimization.SplitRenderableLifecycle.syncDrawnSplit(
            primaryEntity = 30,
            currentBlendEntity = 0,
            currentPrimaryFaceIndices = intArrayOf(0, 1),
            currentBlendFaceIndices = IntArray(0),
            plan = mixedPlan,
            hiddenInScene = false,
            createCompanionEntity = { 31 },
            destroyCompanionEntity = {},
            rebuildRenderable = { _, _, _, _, _ -> },
            updatePriorityAndLayer = { _, _, _ -> },
            applyCompanionTransform = {},
            syncSkinningBones = { ent ->
                val uploaded = AvatarRenderer.uploadResolvedBonesToEntity(
                    coordinator = coordinator,
                    staging = staging,
                    isGpuSkinned = true,
                    boneCount = animeshSkin.jointNames.size,
                    isSystemAvatar = false,
                    isAnimesh = true,
                    riggedSkin = animeshSkin,
                    objectLocalId = 999L,
                    animeshRootLocalId = animeshRootId,
                    ownerAvatarLocalId = null,
                    fallbackScaleZ = 1.0f,
                ) { buf, count ->
                    animeshUploads += ent to readFloats(buf, count * 16)
                }
                assertTrue(uploaded)
            },
        )
        assertEquals(listOf(30, 31), animeshUploads.map { it.first })
        val expectedAnimeshPose = coordinator.animeshPoseFor(animeshRootId) ?: AvatarRig.computeAnimeshPose()
        val expectedAnimeshPalette = MeshSkinner.paletteInto(animeshSkin, expectedAnimeshPose)
        assertArrayEquals(expectedAnimeshPalette, animeshUploads[0].second, 1e-6f)
        assertArrayEquals(expectedAnimeshPalette, animeshUploads[1].second, 1e-6f)
    }

    @Test
    fun splitUploadPreservesFallbackPosesWhenCoordinatorHasNoCachedState() {
        val emptyCoordinator = SharedAvatarPoseCoordinator()
        val staging = SharedBoneStagingBuffer()
        val skin = syntheticSkin(8)

        var animeshFloats: FloatArray? = null
        assertTrue(
            AvatarRenderer.uploadResolvedBonesToEntity(
                coordinator = emptyCoordinator,
                staging = staging,
                isGpuSkinned = true,
                boneCount = 8,
                isSystemAvatar = false,
                isAnimesh = true,
                riggedSkin = skin,
                objectLocalId = 777L,
                animeshRootLocalId = 777L,
                ownerAvatarLocalId = null,
                fallbackScaleZ = 2.4f,
            ) { buf, count ->
                animeshFloats = readFloats(buf, count * 16)
            },
        )
        val expectedAnimeshFallback = MeshSkinner.paletteInto(skin, AvatarRig.computeAnimeshPose())
        assertArrayEquals(expectedAnimeshFallback, animeshFloats, 1e-6f)

        var attachmentFloats: FloatArray? = null
        assertTrue(
            AvatarRenderer.uploadResolvedBonesToEntity(
                coordinator = emptyCoordinator,
                staging = staging,
                isGpuSkinned = true,
                boneCount = 8,
                isSystemAvatar = false,
                isAnimesh = false,
                riggedSkin = skin,
                objectLocalId = 888L,
                animeshRootLocalId = null,
                ownerAvatarLocalId = 555L,
                fallbackScaleZ = 1.95f,
            ) { buf, count ->
                attachmentFloats = readFloats(buf, count * 16)
            },
        )
        val expectedAttachmentFallback = MeshSkinner.paletteInto(skin, AvatarRig.computePose(1.95f))
        assertArrayEquals(expectedAttachmentFallback, attachmentFloats, 1e-6f)

        // Non-GPU-skinned entity is a clean no-op.
        var nonGpuCalled = false
        assertFalse(
            AvatarRenderer.uploadResolvedBonesToEntity(
                coordinator = emptyCoordinator,
                staging = staging,
                isGpuSkinned = false,
                boneCount = 8,
                isSystemAvatar = true,
                isAnimesh = false,
                riggedSkin = null,
                objectLocalId = 1L,
                animeshRootLocalId = null,
                ownerAvatarLocalId = 1L,
                fallbackScaleZ = 1.7f,
            ) { _, _ ->
                nonGpuCalled = true
            },
        )
        assertFalse(nonGpuCalled)
    }

    private fun readFloats(buf: ByteBuffer, count: Int): FloatArray {
        val out = FloatArray(count)
        buf.duplicate().order(buf.order()).asFloatBuffer().get(out)
        return out
    }

    private fun syntheticSkin(jointCount: Int): LlMesh.MeshSkin {
        val baseJoints = listOf(
            "mPelvis",
            "mTorso",
            "mChest",
            "mNeck",
            "mHead",
            "mCollarLeft",
            "mShoulderLeft",
            "mElbowLeft",
            "mWristLeft",
            "mCollarRight",
            "mShoulderRight",
            "mElbowRight",
            "mWristRight",
            "mHipLeft",
            "mKneeLeft",
            "mAnkleLeft",
            "mHipRight",
            "mKneeRight",
            "mAnkleRight",
        )
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        val names = List(jointCount) { i ->
            if (i < baseJoints.size) baseJoints[i] else "mCustomJoint$i"
        }
        val invBinds = List(jointCount) { identity.copyOf() }
        return LlMesh.MeshSkin(
            jointNames = names,
            bindShape = identity.copyOf(),
            inverseBind = invBinds,
            altInverseBind = null,
            pelvisOffset = null,
        )
    }
}
