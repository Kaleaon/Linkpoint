package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BundledAnims
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.viewer.world.gles.GlesDrawnObject
import app.linkpoint.viewer.world.gles.updateGlesObjectTransform
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import app.linkpoint.viewer.world.shared.SharedWorldPickingSupport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AnimeshControllerAndPickingTest {

    private fun identityMat4(tx: Float = 0f, ty: Float = 0f, tz: Float = 0f): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        tx, ty, tz, 1f,
    )

    private fun sampleRiggedFace(): MeshFace = MeshFace(
        faceIndex = 0,
        positions = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
        normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
        uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
        indices = intArrayOf(0, 1, 2),
        skinJoints = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        skinWeights = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
    )

    private fun sampleSkin(
        jointName: String = "mPelvis",
        altOffset: Vec3? = null,
    ): LlMesh.MeshSkin = LlMesh.MeshSkin(
        jointNames = listOf(jointName),
        bindShape = identityMat4(),
        inverseBind = listOf(identityMat4()),
        altInverseBind = altOffset?.let { listOf(identityMat4(it.x, it.y, it.z)) },
        pelvisOffset = null,
    )

    @Test
    fun objectAnimationPlaysOnRezzedAndAttachedAnimeshAndPromotesActiveCadence() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val stubHttp = object : Http {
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
                ): HttpResponse = HttpResponse(501, ByteArray(0))
            }
            val animFetcher = AnimFetcher(stubHttp, scope, capability = { null })
            val bundledAnimId = BundledAnims.MANIFEST.keys.first()
            val coordinator = SharedAvatarPoseCoordinator(animFetcher)
            val scene = SceneStore()
            val meshId = UUID.randomUUID()

            val avatar = SimObject(
                localId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
            )
            val rezzedId = UUID.randomUUID()
            val rezzedAnimesh = SimObject(
                localId = 10L,
                fullId = rezzedId,
                pcode = PCode.PRIM,
                isAnimesh = true,
                sculpt = SculptInfo(meshId, type = 5),
                position = Vec3(130f, 128f, 25f),
            )
            val attachedId = UUID.randomUUID()
            val attachedAnimesh = SimObject(
                localId = 20L,
                fullId = attachedId,
                parentId = 1L,
                attachmentPoint = 4, // Right Shoulder
                pcode = PCode.PRIM,
                isAnimesh = true,
                sculpt = SculptInfo(meshId, type = 5),
                position = Vec3(0.2f, 0f, 0.1f),
            )
            val hudAnimesh = SimObject(
                localId = 30L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                pcode = PCode.PRIM,
                isAnimesh = true,
                sculpt = SculptInfo(meshId, type = 5),
            )
            scene.putForTest(avatar)
            scene.putForTest(rezzedAnimesh)
            scene.putForTest(attachedAnimesh)
            scene.putForTest(hudAnimesh)

            // Frame 0: idle (no ObjectAnimation yet).
            coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L)
            val rezzedSt = coordinator.animeshStateFor(10L)
            val attachedSt = coordinator.animeshStateFor(20L)
            assertNotNull("Rezzed Animesh must have AnimeshState", rezzedSt)
            assertNotNull("Attached Animesh must have independent AnimeshState", attachedSt)
            assertNull("HUD Animesh must not get an AnimeshState", coordinator.animeshStateFor(30L))
            val idleRezzedRev = rezzedSt!!.poseRevision
            val idleAttachedRev = attachedSt!!.poseRevision

            // 50ms later while idle (< 100ms IDLE_SKIN_INTERVAL_NS): no recompute yet.
            coordinator.updatePoses(scene = scene, dt = 0.050f, nowNanos = 1_050_000_000L)
            assertEquals(idleRezzedRev, rezzedSt.poseRevision)
            assertEquals(idleAttachedRev, attachedSt.poseRevision)

            // Apply ObjectAnimation to both rezzed and attached Animesh.
            scene.applyObjectAnimation(rezzedId, listOf(bundledAnimId), listOf(bundledAnimId to 1))
            scene.applyObjectAnimation(attachedId, listOf(bundledAnimId), listOf(bundledAnimId to 1))

            // Next frame triggers immediate recompute and activates AnimationPlayer tracks.
            coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_066_000_000L)
            assertTrue("Rezzed Animesh animPlayer must have active track", rezzedSt.animPlayer.hasTracks())
            assertTrue("Attached Animesh animPlayer must have active track", attachedSt.animPlayer.hasTracks())
            val revAfterStart = rezzedSt.poseRevision
            assertTrue(revAfterStart > idleRezzedRev)
            assertTrue(attachedSt.poseRevision > idleAttachedRev)

            // 40ms later (> 33ms ACTIVE_SKIN_INTERVAL_NS, < 100ms IDLE): active cadence recomputes!
            coordinator.updatePoses(scene = scene, dt = 0.040f, nowNanos = 1_106_000_000L)
            assertTrue("Active Animesh must step at active cadence", rezzedSt.poseRevision > revAfterStart)

            // Flat-list overload also preserves attached Animesh state and excludes HUD Animesh.
            val flatCoordinator = SharedAvatarPoseCoordinator(animFetcher)
            flatCoordinator.updatePoses(
                all = listOf(avatar, rezzedAnimesh, attachedAnimesh, hudAnimesh),
                scene = scene,
                dt = 0.016f,
                nowNanos = 1_000_000_000L,
            )
            assertNotNull(flatCoordinator.animeshStateFor(10L))
            assertNotNull(flatCoordinator.animeshStateFor(20L))
            assertNull(flatCoordinator.animeshStateFor(30L))
            assertTrue(flatCoordinator.animeshStateFor(20L)!!.animPlayer.hasTracks())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun multiPrimAttachedAnimeshAggregatesJointOverridesWithoutTouchingAvatarSkeleton() {
        val scene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val meshId = UUID.randomUUID()

        val avatar = SimObject(localId = 1L, fullId = UUID.randomUUID(), pcode = PCode.AVATAR, position = Vec3(128f, 128f, 25f))
        val petRoot = SimObject(
            localId = 50L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            attachmentPoint = 4, // Right Shoulder
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(meshId, type = 5),
        )
        val petChild = SimObject(
            localId = 51L,
            fullId = UUID.randomUUID(),
            parentId = 50L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            sculpt = SculptInfo(meshId, type = 5),
        )
        scene.putForTest(avatar)
        scene.putForTest(petRoot)
        scene.putForTest(petChild)

        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L)

        val rootSkin = sampleSkin("mHead", altOffset = Vec3(0.05f, 0.02f, 0.30f))
        val childSkin = sampleSkin("mTail1", altOffset = Vec3(0f, -0.25f, 0.10f))

        // Renderer routes both rigged prims of the Animesh linkset to animeshSkins[petRoot.localId],
        // leaving avatarSkins[avatar.localId] empty.
        coordinator.updateJointOverrides(
            avatarSkins = emptyMap(),
            animeshSkins = mapOf(petRoot.localId to listOf(rootSkin, childSkin)),
        )

        val petState = coordinator.animeshStateFor(petRoot.localId)!!
        val avatarState = coordinator.stateFor(avatar.localId)!!
        assertTrue("Animesh root must receive root prim joint override", petState.jointPosOverrides.containsKey("mHead"))
        assertTrue("Animesh root must receive child prim joint override", petState.jointPosOverrides.containsKey("mTail1"))
        assertTrue("Wearing avatar must have zero joint overrides from attached Animesh", avatarState.jointPosOverrides.isEmpty())
    }

    @Test
    fun attachedAnimeshTransformAnchorsToAttachmentBoneAtUnitScaleInCoordinatorAndGles() {
        val scene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val avPos = Vec3(128f, 130f, 25f)
        val avRot = Quat.IDENTITY
        val avatar = SimObject(
            localId = 1L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = avPos,
            rotation = avRot,
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val petOffset = Vec3(0.15f, -0.05f, 0.20f)
        val petRoot = SimObject(
            localId = 60L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            attachmentPoint = 4, // Right Shoulder
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = petOffset,
            rotation = Quat.IDENTITY,
            scale = Vec3(2.5f, 2.5f, 2.5f),
        )
        val petChild = SimObject(
            localId = 61L,
            fullId = UUID.randomUUID(),
            parentId = 60L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0.5f, 0.5f, 0.5f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.3f, 0.3f, 0.3f),
        )
        scene.putForTest(avatar)
        scene.putForTest(petRoot)
        scene.putForTest(petChild)

        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L)

        // Regular rigged avatar attachment still snaps to avatar root.
        val regularRiggedTr = coordinator.attachmentWorldTransform(
            avatar = avatar,
            avatarWorldPos = avPos,
            avatarWorldRot = avRot,
            attachRoot = petRoot,
            member = petRoot,
            scene = scene,
            isRigged = true,
            isAnimesh = false,
        )!!
        assertEquals(avPos, regularRiggedTr.first)
        assertEquals(Vec3(1f, 1f, 1f), regularRiggedTr.third)

        // Attached Animesh root and rigged child both anchor to the Right Shoulder bone + petOffset at unit scale.
        val avatarPose = coordinator.poseFor(avatar.localId)!!
        val (bonePos, boneRot) = avatarPose.attachmentTransform(petRoot.attachmentPoint)
        val expectedPos = avPos + avRot.rotate(bonePos + boneRot.rotate(petOffset))

        val animeshRootTr = coordinator.attachmentWorldTransform(
            avatar = avatar,
            avatarWorldPos = avPos,
            avatarWorldRot = avRot,
            attachRoot = petRoot,
            member = petRoot,
            scene = scene,
            isRigged = false,
            isAnimesh = true,
        )!!
        val animeshChildTr = coordinator.attachmentWorldTransform(
            avatar = avatar,
            avatarWorldPos = avPos,
            avatarWorldRot = avRot,
            attachRoot = petRoot,
            member = petChild,
            scene = scene,
            isRigged = false,
            isAnimesh = true,
        )!!
        assertNotEquals("Attached Animesh must not snap to avatar root", avPos, animeshRootTr.first)
        assertEquals(expectedPos.x, animeshRootTr.first.x, 1e-4f)
        assertEquals(expectedPos.y, animeshRootTr.first.y, 1e-4f)
        assertEquals(expectedPos.z, animeshRootTr.first.z, 1e-4f)
        assertEquals(Vec3(1f, 1f, 1f), animeshRootTr.third)
        assertEquals(expectedPos.x, animeshChildTr.first.x, 1e-4f)
        assertEquals(expectedPos.y, animeshChildTr.first.y, 1e-4f)
        assertEquals(expectedPos.z, animeshChildTr.first.z, 1e-4f)
        assertEquals(Vec3(1f, 1f, 1f), animeshChildTr.third)

        // GlesWorldRenderer's pure-Kotlin transform updater matches identically.
        val glesDrawn = GlesDrawnObject(
            localId = petChild.localId,
            signature = 1,
            faces = emptyList(),
            apps = emptyList(),
            isRiggedAttachment = false,
            isAnimesh = true,
            animeshRootLocalId = petRoot.localId,
            ownerAvatarLocalId = avatar.localId,
            riggedSkin = sampleSkin(),
            isBodyAttachment = true,
        )
        updateGlesObjectTransform(
            d = glesDrawn,
            o = petChild,
            pos = avPos,
            rot = avRot,
            ownerAv = avatar,
            attachRoot = petRoot,
            avatarTracker = coordinator,
            scene = scene,
        )
        assertEquals(expectedPos.x, glesDrawn.worldCenterPos.x, 1e-4f)
        assertEquals(expectedPos.y, glesDrawn.worldCenterPos.y, 1e-4f)
        assertEquals(expectedPos.z, glesDrawn.worldCenterPos.z, 1e-4f)
        assertEquals(Vec3(1f, 1f, 1f), glesDrawn.appliedScale)
    }

    @Test
    fun pickingSupportAnchorsAttachedAnimeshToAttachmentBoneAndUsesAnimeshPose() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val riggedMeshId = UUID.randomUUID()
        val decodedRigged = LlMesh.Decoded(
            lod = "high_lod",
            faces = listOf(sampleRiggedFace()),
            hasSkin = true,
            skin = sampleSkin(),
        )

        val avPos = Vec3(100f, 120f, 25f)
        val avRot = Quat.IDENTITY
        val avatar = SimObject(localId = 1L, pcode = PCode.AVATAR, position = avPos, rotation = avRot, scale = Vec3(0.5f, 0.5f, 1.8f))
        val petRoot = SimObject(
            localId = 70L,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = 4, // Right Shoulder
            isAnimesh = true,
            position = Vec3(0.1f, 0.0f, 0.2f),
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        val petChild = SimObject(
            localId = 71L,
            parentId = 70L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0.5f, 0.5f, 0.5f),
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        scene.putForTest(avatar)
        scene.putForTest(petRoot)
        scene.putForTest(petChild)

        val queriedAnimeshIds = ArrayList<Long>()
        val customAnimeshPose = AvatarRig.computePose(0.8f)
        val support = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1.0f },
            peekMesh = { id, _ -> if (id == riggedMeshId) decodedRigged else null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
            animeshPoseProvider = { rootId ->
                queriedAnimeshIds += rootId
                customAnimeshPose
            },
        )

        try {
            assertTrue(support.isRiggedMeshObject(petRoot))
            assertTrue(support.isRiggedMeshObject(petChild))

            val (bonePos, boneRot) = AvatarRig.computePose(avatar.scale.z).attachmentTransform(petRoot.attachmentPoint)
            val expectedPos = avPos + avRot.rotate(bonePos + boneRot.rotate(petRoot.position))

            val rootPickTr = support.pickTransformForObject(petRoot)!!
            val childPickTr = support.pickTransformForObject(petChild)!!
            assertNotEquals("Attached Animesh pick transform must not snap to avatar root", avPos, rootPickTr.first)
            assertEquals(expectedPos.x, rootPickTr.first.x, 1e-4f)
            assertEquals(expectedPos.y, rootPickTr.first.y, 1e-4f)
            assertEquals(expectedPos.z, rootPickTr.first.z, 1e-4f)
            assertEquals(expectedPos.x, childPickTr.first.x, 1e-4f)
            assertEquals(expectedPos.y, childPickTr.first.y, 1e-4f)
            assertEquals(expectedPos.z, childPickTr.first.z, 1e-4f)

            val rootFaces = support.cpuFacesForPick(petRoot, distance = 5f)
            val childFaces = support.cpuFacesForPick(petChild, distance = 5f)
            assertNotNull(rootFaces)
            assertNotNull(childFaces)
            assertEquals(
                "Both root and child prims must resolve Animesh pose from animeshRoot.localId",
                listOf(petRoot.localId, petRoot.localId),
                queriedAnimeshIds,
            )
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun idleAnimeshCoordinatorProducesBindPoseWithoutHumanoidStandOrGrounding() {
        val scene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val meshId = UUID.randomUUID()
        val rezzedAnimesh = SimObject(
            localId = 80L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(meshId, type = 5),
            position = Vec3(128f, 128f, 25f),
            scale = Vec3(0.5f, 0.5f, 2.75f), // non-default scale.z must not trigger humanoid scaling/grounding
        )
        scene.putForTest(rezzedAnimesh)

        // Creation frame.
        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L)
        val initialPose = coordinator.animeshPoseFor(80L)!!
        assertEquals(1f, initialPose.heightScale, 1e-6f)
        assertEquals(0f, initialPose.pelvisZ, 1e-6f)
        for (joint in AvatarRig.JOINTS) {
            val rot = initialPose.jointRotation(joint.name)
            val sign = if (rot.w < 0f) -1f else 1f
            assertEquals("${joint.name}.rot.x", 0f, rot.x * sign, 1e-5f)
            assertEquals("${joint.name}.rot.y", 0f, rot.y * sign, 1e-5f)
            assertEquals("${joint.name}.rot.z", 0f, rot.z * sign, 1e-5f)
            assertEquals("${joint.name}.rot.w", 1f, rot.w * sign, 1e-5f)
        }

        // Subsequent idle tick past IDLE_SKIN_INTERVAL_NS must still stay in bind pose (no breathing sway).
        coordinator.updatePoses(scene = scene, dt = 0.5f, nowNanos = 1_500_000_000L)
        val tickedPose = coordinator.animeshPoseFor(80L)!!
        assertEquals(1f, tickedPose.heightScale, 1e-6f)
        assertEquals(0f, tickedPose.pelvisZ, 1e-6f)
        for (name in listOf("mTorso", "mChest", "mHead", "mShoulderLeft", "mShoulderRight", "mElbowLeft", "mElbowRight")) {
            val rot = tickedPose.jointRotation(name)
            val sign = if (rot.w < 0f) -1f else 1f
            assertEquals("$name.rot.x after tick", 0f, rot.x * sign, 1e-5f)
            assertEquals("$name.rot.y after tick", 0f, rot.y * sign, 1e-5f)
            assertEquals("$name.rot.z after tick", 0f, rot.z * sign, 1e-5f)
            assertEquals("$name.rot.w after tick", 1f, rot.w * sign, 1e-5f)
        }
    }

    @Test
    fun avatarRendererResolveRiggedPoseReturnsAnimeshBindPoseWhenUncached() {
        val coordinator = SharedAvatarPoseCoordinator()

        val uncachedAnimesh = AvatarRenderer.resolveRiggedPose(
            coordinator = coordinator,
            ownerLocalId = 999L,
            isAnimesh = true,
            fallbackScaleZ = 2.5f,
        )
        assertEquals(1f, uncachedAnimesh.heightScale, 1e-6f)
        assertEquals(0f, uncachedAnimesh.pelvisZ, 1e-6f)
        val shoulder = uncachedAnimesh.jointRotation("mShoulderLeft")
        val sign = if (shoulder.w < 0f) -1f else 1f
        assertEquals(0f, shoulder.x * sign, 1e-5f)
        assertEquals(0f, shoulder.y * sign, 1e-5f)
        assertEquals(0f, shoulder.z * sign, 1e-5f)
        assertEquals(1f, shoulder.w * sign, 1e-5f)

        val uncachedNullOwnerAnimesh = AvatarRenderer.resolveRiggedPose(
            coordinator = coordinator,
            ownerLocalId = null,
            isAnimesh = true,
            fallbackScaleZ = 2.5f,
        )
        assertEquals(1f, uncachedNullOwnerAnimesh.heightScale, 1e-6f)
        assertEquals(0f, uncachedNullOwnerAnimesh.pelvisZ, 1e-6f)

        // Non-Animesh fallback continues to use humanoid AvatarRig.computePose.
        val uncachedAvatar = AvatarRenderer.resolveRiggedPose(
            coordinator = coordinator,
            ownerLocalId = 999L,
            isAnimesh = false,
            fallbackScaleZ = 1.9f,
        )
        assertNotEquals(
            "Humanoid fallback must keep STAND shoulder drop",
            Quat.IDENTITY,
            uncachedAvatar.jointRotation("mShoulderLeft"),
        )
    }

    @Test
    fun uncachedAnimeshPickingFallsBackToAnimeshBindPoseWithoutHumanoidScalingOrStand() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val riggedMeshId = UUID.randomUUID()
        val face = sampleRiggedFace()
        val skin = sampleSkin(jointName = "mShoulderLeft")
        val decodedRigged = LlMesh.Decoded(
            lod = "high_lod",
            faces = listOf(face),
            hasSkin = true,
            skin = skin,
        )

        val avPos = Vec3(100f, 120f, 25f)
        val avRot = Quat.IDENTITY
        val avatar = SimObject(
            localId = 1L,
            pcode = PCode.AVATAR,
            position = avPos,
            rotation = avRot,
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val rezzedAnimesh = SimObject(
            localId = 90L,
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = Vec3(110f, 120f, 25f),
            scale = Vec3(0.5f, 0.5f, 2.5f),
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        val attachedAnimeshRoot = SimObject(
            localId = 91L,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = 4, // Right Shoulder
            isAnimesh = true,
            position = Vec3(0.1f, 0.0f, 0.2f),
            scale = Vec3(0.5f, 0.5f, 2.5f),
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        val attachedAnimeshChild = SimObject(
            localId = 92L,
            parentId = 91L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0.3f, 0.2f, 0.1f),
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        val nonAnimeshBodyAttach = SimObject(
            localId = 93L,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = 1, // Chest
            isAnimesh = false,
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        scene.putForTest(avatar)
        scene.putForTest(rezzedAnimesh)
        scene.putForTest(attachedAnimeshRoot)
        scene.putForTest(attachedAnimeshChild)
        scene.putForTest(nonAnimeshBodyAttach)

        val queriedAnimeshIds = ArrayList<Long>()
        val support = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1.0f },
            peekMesh = { id, _ -> if (id == riggedMeshId) decodedRigged else null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
            animeshPoseProvider = { rootId ->
                queriedAnimeshIds += rootId
                null
            },
            avatarPoseProvider = { null },
        )

        try {
            val expectedAnimeshPose = AvatarRig.computeAnimeshPose()
            val expectedAnimeshFace = MeshSkinner.skinFace(
                face,
                skin,
                expectedAnimeshPose,
                MeshSkinner.palette(skin, expectedAnimeshPose),
            )
            val humanoidAnimeshPose = AvatarRig.computePose(rezzedAnimesh.scale.z.coerceIn(0.5f, 3f))
            val humanoidAnimeshFace = MeshSkinner.skinFace(
                face,
                skin,
                humanoidAnimeshPose,
                MeshSkinner.palette(skin, humanoidAnimeshPose),
            )
            assertFalse(
                "Test fixture must distinguish Animesh bind pose from humanoid computePose",
                expectedAnimeshFace.positions.contentEquals(humanoidAnimeshFace.positions),
            )

            // 1. Rezzed uncached Animesh skins with AvatarRig.computeAnimeshPose().
            val rezzedFaces = support.cpuFacesForPick(rezzedAnimesh, distance = 5f)!!
            assertEquals(1, rezzedFaces.size)
            assertTrue(
                "Rezzed uncached Animesh positions must match computeAnimeshPose()",
                expectedAnimeshFace.positions.contentEquals(rezzedFaces[0].positions),
            )
            assertTrue(
                "Rezzed uncached Animesh normals must match computeAnimeshPose()",
                expectedAnimeshFace.normals.contentEquals(rezzedFaces[0].normals),
            )
            assertFalse(
                "Rezzed uncached Animesh must not use humanoid computePose(scale.z)",
                humanoidAnimeshFace.positions.contentEquals(rezzedFaces[0].positions),
            )

            // 2. Attached uncached Animesh (root & child) still anchors to wearer's attachment bone
            //    while skinning its own mesh with AvatarRig.computeAnimeshPose().
            val (bonePos, boneRot) = AvatarRig.computePose(avatar.scale.z)
                .attachmentTransform(attachedAnimeshRoot.attachmentPoint)
            val expectedAttachPos = avPos + avRot.rotate(bonePos + boneRot.rotate(attachedAnimeshRoot.position))
            val attachPickTr = support.pickTransformForObject(attachedAnimeshRoot)!!
            assertEquals(expectedAttachPos.x, attachPickTr.first.x, 1e-4f)
            assertEquals(expectedAttachPos.y, attachPickTr.first.y, 1e-4f)
            assertEquals(expectedAttachPos.z, attachPickTr.first.z, 1e-4f)

            val attachedRootFaces = support.cpuFacesForPick(attachedAnimeshRoot, distance = 5f)!!
            val attachedChildFaces = support.cpuFacesForPick(attachedAnimeshChild, distance = 5f)!!
            assertTrue(expectedAnimeshFace.positions.contentEquals(attachedRootFaces[0].positions))
            assertTrue(expectedAnimeshFace.normals.contentEquals(attachedRootFaces[0].normals))
            assertTrue(expectedAnimeshFace.positions.contentEquals(attachedChildFaces[0].positions))
            assertTrue(expectedAnimeshFace.normals.contentEquals(attachedChildFaces[0].normals))
            assertEquals(
                listOf(rezzedAnimesh.localId, attachedAnimeshRoot.localId, attachedAnimeshRoot.localId),
                queriedAnimeshIds,
            )

            // 3. Non-Animesh rigged body attachment still falls back to humanoid AvatarRig.computePose(ownerAv.scale.z).
            val expectedAvatarPose = AvatarRig.computePose(avatar.scale.z)
            val expectedAvatarFace = MeshSkinner.skinFace(
                face,
                skin,
                expectedAvatarPose,
                MeshSkinner.palette(skin, expectedAvatarPose),
            )
            val bodyAttachFaces = support.cpuFacesForPick(nonAnimeshBodyAttach, distance = 5f)!!
            assertTrue(expectedAvatarFace.positions.contentEquals(bodyAttachFaces[0].positions))
            assertTrue(expectedAvatarFace.normals.contentEquals(bodyAttachFaces[0].normals))
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun sharedSceneCullerAnchorsOffsetAnimeshChildMeshAtRootInLinearAndIndexedPasses() {
        val scene = SceneStore()
        val meshId = UUID.randomUUID()
        val root = SimObject(
            localId = 100L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = Vec3(128f, 145f, 25f),
            scale = Vec3(1f, 1f, 1f),
            sculpt = SculptInfo(meshId, type = 5),
        )
        // Child prim offset sits far behind the camera (-40m Y), well outside the forward frustum,
        // while the Animesh root is directly in front of the camera.
        val riggedChildMesh = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0f, -40f, 0f),
            scale = Vec3(0.5f, 0.5f, 0.5f),
            sculpt = SculptInfo(meshId, type = 5),
        )
        // Non-mesh child prim at the same off-frustum offset must still be culled at its own position.
        val rigidChildPrim = SimObject(
            localId = 102L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0f, -40f, 0f),
            scale = Vec3(0.5f, 0.5f, 0.5f),
        )
        scene.putForTest(root)
        scene.putForTest(riggedChildMesh)
        scene.putForTest(rigidChildPrim)

        val camPose = CameraPose(
            eye = Vec3(128f, 128f, 25f),
            center = Vec3(128f, 145f, 25f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        val culler = FrustumCuller.fromCamera(camPose, aspect = 16f / 9f, near = 0.1f, far = 128f)
        val filter = RenderDebugFilter()

        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = camPose.eye.x,
            camY = camPose.eye.y,
            camZ = camPose.eye.z,
            drawDistanceMeters = 128f,
            culler = culler,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val indexedIds = indexed.candidates.map { it.obj.localId }.toSet()
        assertTrue("Indexed pass must keep Animesh root visible", 100L in indexedIds)
        assertTrue("Indexed pass must keep offset Animesh child mesh visible via animeshRoot", 101L in indexedIds)
        assertFalse("Indexed pass must still cull non-mesh child prim behind camera", 102L in indexedIds)

        val linear = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = camPose.eye.x,
            camY = camPose.eye.y,
            camZ = camPose.eye.z,
            drawDistanceMeters = 128f,
            culler = culler,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val linearIds = linear.candidates.map { it.obj.localId }.toSet()
        assertTrue("Linear pass must keep Animesh root visible", 100L in linearIds)
        assertTrue("Linear pass must keep offset Animesh child mesh visible via animeshRoot", 101L in linearIds)
        assertFalse("Linear pass must still cull non-mesh child prim behind camera", 102L in linearIds)
    }

    @Test
    fun worldPickerHitsLargePosedAnimeshBeyondThreePointSixMetersWithPickingSupportBounds() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val meshId = UUID.randomUUID()
        // Wingtip triangle positioned in local space around joint mWing1Left (0, 0, 0) in bind space;
        // posed joint offset shifts mWing1Left to +4.2m along +X (total span > 3.6m).
        val wingFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                -0.4f, 0f, -0.4f,
                0.4f, 0f, -0.4f,
                0f, 0f, 0.5f,
            ),
            normals = floatArrayOf(
                0f, -1f, 0f,
                0f, -1f, 0f,
                0f, -1f, 0f,
            ),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 0.5f, 1f),
            indices = intArrayOf(0, 1, 2),
            skinJoints = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            skinWeights = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
        )
        val wingSkin = sampleSkin(jointName = "mTail1")
        val decodedWing = LlMesh.Decoded(
            lod = "high_lod",
            faces = listOf(wingFace),
            hasSkin = true,
            skin = wingSkin,
        )

        val dragonRoot = SimObject(
            localId = 200L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = Vec3(128f, 140f, 25f),
            scale = Vec3(1f, 1f, 1f),
            sculpt = SculptInfo(meshId, type = 5),
        )
        scene.putForTest(dragonRoot)

        val largePose = AvatarRig.computeAnimeshPose(
            jointPosOverrides = mapOf("mTail1" to Vec3(4.2f, 0f, 0f)),
        )
        val tailJointPos = largePose.jointPosition("mTail1")
        assertTrue("Posed tail joint must extend beyond 3.6m", tailJointPos.x > 3.6f)

        val support = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1.0f },
            peekMesh = { id, _ -> if (id == meshId) decodedWing else null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
            animeshPoseProvider = { rootId -> if (rootId == 200L) largePose else null },
        )

        try {
            val extents = support.riggedHalfExtentsForObject(dragonRoot)
            assertNotNull(extents)
            assertTrue("Posed half-extents must exceed 3.6m along X (got ${extents!!.x})", extents.x > 3.6f)

            val ray = Ray3(
                origin = Vec3(128f + tailJointPos.x, 132f, 25f + tailJointPos.z),
                dir = Vec3(0f, 1f, 0f),
            )
            val hit = WorldPicker.pick(
                ray = ray,
                scene = scene,
                geometryProvider = support::cpuFacesForPick,
                transformProvider = support::pickTransformForObject,
                isRiggedProvider = support::isRiggedMeshObject,
                riggedHalfExtentsProvider = support::riggedHalfExtentsForObject,
            )
            assertNotNull("WorldPicker.pick must hit posed Animesh limb beyond 3.6m", hit)
            assertEquals(200L, hit!!.obj.localId)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun poseCoordinatorClearRemovesAvatarAndAnimeshPelvisOffsets() {
        val scene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val meshId = UUID.randomUUID()
        val avatar = SimObject(
            localId = 301L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val animesh = SimObject(
            localId = 302L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = Vec3(130f, 128f, 25f),
            sculpt = SculptInfo(meshId, type = 5),
        )
        scene.putForTest(avatar)
        scene.putForTest(animesh)

        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L)
        val skinWithPelvis = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis"),
            bindShape = identityMat4(),
            inverseBind = listOf(identityMat4()),
            altInverseBind = null,
            pelvisOffset = 0.35f,
        )
        coordinator.updateJointOverrides(
            avatarSkins = mapOf(301L to listOf(skinWithPelvis)),
            animeshSkins = mapOf(302L to listOf(skinWithPelvis)),
        )
        assertEquals(0.35f, coordinator.stateFor(301L)!!.pelvisOffsetZ, 1e-5f)
        assertEquals(0.35f, coordinator.animeshStateFor(302L)!!.pelvisOffsetZ, 1e-5f)

        // After clear(), recreating states for the same localIds must start with zero pelvisOffsetZ.
        coordinator.clear()
        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 2_000_000_000L)
        assertEquals(0f, coordinator.stateFor(301L)!!.pelvisOffsetZ, 1e-5f)
        assertEquals(0f, coordinator.animeshStateFor(302L)!!.pelvisOffsetZ, 1e-5f)
    }
}
