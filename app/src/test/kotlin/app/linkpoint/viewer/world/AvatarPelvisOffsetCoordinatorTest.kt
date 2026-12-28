package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.IndexedJointPosOverrides
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Behavioral verification for unscaled `pelvis_offset` aggregation, pelvis-only skin forwarding,
 * Animesh isolation, eye-height alignment, and skeleton reset in [SharedAvatarPoseCoordinator].
 */
class AvatarPelvisOffsetCoordinatorTest {

    private fun identity4(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun pelvisOnlySkin(pelvisOffset: Float?): LlMesh.MeshSkin = LlMesh.MeshSkin(
        jointNames = listOf("mPelvis", "mChest", "mHead"),
        bindShape = identity4(),
        inverseBind = listOf(identity4(), identity4(), identity4()),
        altInverseBind = null,
        pelvisOffset = pelvisOffset,
    )

    @Test
    fun updateJointOverridesAppliesPelvisOnlySkinToAvatarPoseEyeOffsetAndResetClearsIt() {
        val scene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val selfId = UUID.randomUUID()
        val tallScaleZ = 2.4f
        val avatar = SimObject(
            localId = 10L,
            fullId = selfId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, tallScaleZ),
        )
        scene.putForTest(avatar)

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        val st = coordinator.stateFor(avatar.localId)!!
        val baselinePelvisZ = st.pose.pelvisZ
        val baselineEyeZ = coordinator.eyeOffsetZ(avatar, scene)
        val baselineAttachZ = st.pose.attachmentTransform(2).first.z
        assertFalse(st.overridesDirty)

        // Pelvis-only skin (altInverseBind == null, pelvisOffset = 0.10f) passes the shared predicate.
        val heelsSkin = pelvisOnlySkin(0.10f)
        val plainSkin = pelvisOnlySkin(null)
        assertTrue("Pelvis-only skin must pass hasSkeletonOverrides", heelsSkin.hasSkeletonOverrides)
        assertFalse("Skin with neither altInverseBind nor pelvisOffset must be skipped", plainSkin.hasSkeletonOverrides)

        val forwardedSkins = listOf(heelsSkin, plainSkin).filter { it.hasSkeletonOverrides }
        coordinator.updateJointOverrides(
            avatarSkins = mapOf(avatar.localId to forwardedSkins),
            animeshSkins = emptyMap(),
        )
        assertTrue("Changing pelvisOffsetZ must mark overridesDirty", st.overridesDirty)
        assertEquals(0.10f, st.pelvisOffsetZ, 1e-6f)

        // Next pose pass consumes overridesDirty immediately even within idle cadence.
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = selfId,
        )
        assertFalse(st.overridesDirty)
        assertEquals(
            "Tall avatar pelvisZ must shift by exact unscaled 0.10m",
            baselinePelvisZ + 0.10f,
            st.pose.pelvisZ,
            1e-5f,
        )
        assertEquals(
            "Tall avatar eyeOffsetZ must shift by exact unscaled 0.10m",
            baselineEyeZ + 0.10f,
            coordinator.eyeOffsetZ(avatar, scene),
            1e-5f,
        )
        assertEquals(
            "Rigid attachment must share exact unscaled 0.10m shift",
            baselineAttachZ + 0.10f,
            st.pose.attachmentTransform(2).first.z,
            1e-5f,
        )

        // Tiny delta within 1e-4f does not spuriously dirty the state.
        coordinator.updateJointOverrides(
            avatarSkins = mapOf(avatar.localId to listOf(pelvisOnlySkin(0.10005f))),
            animeshSkins = emptyMap(),
        )
        assertFalse("Sub-epsilon pelvisOffset delta must not dirty state", st.overridesDirty)

        // Reset skeleton & undeform clears pelvisOffsetZ and restores baseline pose & eye height.
        coordinator.resetSkeletonAndUndeform(selfId)
        assertEquals(0f, st.pelvisOffsetZ, 1e-6f)
        assertEquals(baselinePelvisZ, st.pose.pelvisZ, 1e-5f)
        assertEquals(baselineEyeZ, coordinator.eyeOffsetZ(avatar, scene), 1e-5f)
    }

    @Test
    fun detachingPelvisOnlySkinRestoresBaselineAndAnimeshPelvisOffsetStaysIsolated() {
        val scene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val avatarId = UUID.randomUUID()
        val avatar = SimObject(
            localId = 20L,
            fullId = avatarId,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            scale = Vec3(0.45f, 0.6f, 1.2f),
        )
        val animeshRoot = SimObject(
            localId = 21L,
            fullId = UUID.randomUUID(),
            parentId = 20L,
            attachmentPoint = 4,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        scene.putForTest(avatar)
        scene.putForTest(animeshRoot)

        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L, ownAvatarId = avatarId)
        val avState = coordinator.stateFor(avatar.localId)!!
        val petState = coordinator.animeshStateFor(animeshRoot.localId)!!
        val avBaselineZ = avState.pose.pelvisZ

        // Apply pelvis-only skin to Animesh only; avatar remains unshifted.
        val petSkin = pelvisOnlySkin(0.18f)
        assertTrue(petSkin.hasSkeletonOverrides)
        coordinator.updateJointOverrides(
            avatarSkins = emptyMap(),
            animeshSkins = mapOf(animeshRoot.localId to listOf(petSkin)),
        )
        assertTrue(petState.overridesDirty)
        assertFalse(avState.overridesDirty)

        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_016_000_000L, ownAvatarId = avatarId)
        assertEquals(0.18f, petState.pose.pelvisZ, 1e-5f)
        assertEquals(avBaselineZ, avState.pose.pelvisZ, 1e-5f)

        // Detach Animesh skin -> overridesDirty set and pelvisZ returns to 0f.
        coordinator.updateJointOverrides(avatarSkins = emptyMap(), animeshSkins = emptyMap())
        assertTrue(petState.overridesDirty)
        coordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_032_000_000L, ownAvatarId = avatarId)
        assertEquals(0f, petState.pose.pelvisZ, 1e-6f)
        assertEquals(AvatarRig.eyeOffsetZ(1.2f), coordinator.eyeOffsetZ(avatar, scene), 1e-5f)
    }

    @Test
    fun clearRemovesAvatarAndAnimeshPelvisOffsetsWhenLocalIdsAreReused() {
        val oldScene = SceneStore()
        val coordinator = SharedAvatarPoseCoordinator()
        val oldAvatarId = UUID.randomUUID()
        val reusedAvatarLocalId = 30L
        val reusedAnimeshLocalId = 31L
        val avatarScaleZ = 2.0f

        val oldAvatar = SimObject(
            localId = reusedAvatarLocalId,
            fullId = oldAvatarId,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            scale = Vec3(0.45f, 0.6f, avatarScaleZ),
        )
        val oldAnimesh = SimObject(
            localId = reusedAnimeshLocalId,
            fullId = UUID.randomUUID(),
            parentId = reusedAvatarLocalId,
            attachmentPoint = 4,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        oldScene.putForTest(oldAvatar)
        oldScene.putForTest(oldAnimesh)

        coordinator.updatePoses(
            scene = oldScene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = oldAvatarId,
        )
        val baselinePelvisZ = coordinator.stateFor(reusedAvatarLocalId)!!.pose.pelvisZ
        val baselineEyeZ = AvatarRig.eyeOffsetZ(avatarScaleZ)

        coordinator.updateJointOverrides(
            avatarSkins = mapOf(reusedAvatarLocalId to listOf(pelvisOnlySkin(0.14f))),
            animeshSkins = mapOf(reusedAnimeshLocalId to listOf(pelvisOnlySkin(0.22f))),
        )
        coordinator.updatePoses(
            scene = oldScene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = oldAvatarId,
        )
        assertEquals(0.14f, coordinator.stateFor(reusedAvatarLocalId)!!.pelvisOffsetZ, 1e-6f)
        assertEquals(0.22f, coordinator.animeshStateFor(reusedAnimeshLocalId)!!.pelvisOffsetZ, 1e-6f)

        // Simulate teleport / region reset.
        coordinator.clear()

        val newScene = SceneStore()
        val newAvatarId = UUID.randomUUID()
        val newAvatar = SimObject(
            localId = reusedAvatarLocalId,
            fullId = newAvatarId,
            pcode = PCode.AVATAR,
            position = Vec3(64f, 64f, 30f),
            scale = Vec3(0.45f, 0.6f, avatarScaleZ),
        )
        val newAnimesh = SimObject(
            localId = reusedAnimeshLocalId,
            fullId = UUID.randomUUID(),
            parentId = reusedAvatarLocalId,
            attachmentPoint = 4,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        newScene.putForTest(newAvatar)
        newScene.putForTest(newAnimesh)

        // Before updatePoses(), eyeOffsetZ fallback must not read stale avatarPelvisOffsets.
        assertEquals(baselineEyeZ, coordinator.eyeOffsetZ(newAvatar, newScene), 1e-5f)

        // After updatePoses() with no fresh overrides, reused localIds must have zero pelvisOffsetZ.
        coordinator.updatePoses(
            scene = newScene,
            dt = 0.016f,
            nowNanos = 2_000_000_000L,
            ownAvatarId = newAvatarId,
        )
        val newAvatarState = coordinator.stateFor(reusedAvatarLocalId)!!
        val newAnimeshState = coordinator.animeshStateFor(reusedAnimeshLocalId)!!
        assertEquals(0f, newAvatarState.pelvisOffsetZ, 1e-6f)
        assertEquals(baselinePelvisZ, newAvatarState.pose.pelvisZ, 1e-5f)
        assertEquals(baselineEyeZ, coordinator.eyeOffsetZ(newAvatar, newScene), 1e-5f)
        assertEquals(0f, newAnimeshState.pelvisOffsetZ, 1e-6f)
        assertEquals(0f, newAnimeshState.pose.pelvisZ, 1e-6f)
    }

    private fun jointOverrideSkin(
        overrides: Map<String, Vec3>,
        pelvisOffset: Float? = null,
    ): LlMesh.MeshSkin {
        val names = overrides.keys.toList()
        val invBinds = List(names.size) { identity4() }
        val altBinds = names.map { name ->
            val pos = overrides.getValue(name)
            identity4().also { m ->
                m[12] = pos.x
                m[13] = pos.y
                m[14] = pos.z
            }
        }
        return LlMesh.MeshSkin(
            jointNames = names,
            bindShape = identity4(),
            inverseBind = invBinds,
            altInverseBind = altBinds,
            pelvisOffset = pelvisOffset,
        )
    }

    @Test
    fun eyeOffsetZReflectsVisualParamsAndJointOverridesBeforeAndAfterUpdatePosesAndReset() {
        val scene = SceneStore()
        val filamentCoordinator = SharedAvatarPoseCoordinator()
        val glesCoordinator = SharedAvatarPoseCoordinator()
        val selfId = UUID.randomUUID()
        val avatar = SimObject(
            localId = 40L,
            fullId = selfId,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.90f),
        )
        scene.putForTest(avatar)

        val baseVp = VisualParams.defaultParams()
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val torsoSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_TORSO_LENGTH }
        val petiteVp = VisualParams.writeSlider(baseVp, heightSpec, 0.0f)
        val petiteMorph = VisualParams.decode(petiteVp)
        val _ = scene.applyAvatarAppearance(
            avatarId = selfId,
            textureEntryBytes = ByteArray(0),
            visualParams = petiteVp,
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3.ZERO,
        )

        val overrideMap = mapOf(
            "mNeck" to Vec3(-0.010f, 0f, 0.36f),
            "mHead" to Vec3(0f, 0f, 0.14f),
        )
        val overrideSkin = jointOverrideSkin(overrideMap, pelvisOffset = 0.08f)
        val expectedPrePoseEyeZ = AvatarRig.eyeOffsetZ(
            avatarScaleZ = avatar.scale.z,
            hoverZ = VisualParams.effectiveHoverHeightZ(0f, petiteMorph.shapeHoverZ),
            pelvisOffsetZ = 0.08f,
            shapeMorph = petiteMorph,
            indexedJointPosOverrides = IndexedJointPosOverrides.fromMap(overrideMap),
        )

        // 1. Before updatePoses() has created AvatarState, eyeOffsetZ must still read VisualParams and joint overrides.
        filamentCoordinator.updateJointOverrides(
            avatarSkins = mapOf(avatar.localId to listOf(overrideSkin)),
            animeshSkins = emptyMap(),
        )
        glesCoordinator.updateJointOverrides(
            avatarSkins = mapOf(avatar.localId to listOf(overrideSkin)),
            animeshSkins = emptyMap(),
        )
        val prePoseFilamentEyeZ = filamentCoordinator.eyeOffsetZ(avatar, scene)
        val prePoseGlesEyeZ = glesCoordinator.eyeOffsetZ(avatar, scene)
        assertEquals(expectedPrePoseEyeZ, prePoseFilamentEyeZ, 1e-4f)
        assertEquals(prePoseFilamentEyeZ, prePoseGlesEyeZ, 1e-6f)

        // 2. Run updatePoses() and verify cached state matches rendered eye midpoint.
        filamentCoordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L, ownAvatarId = selfId)
        glesCoordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_000_000_000L, ownAvatarId = selfId)
        val pose = filamentCoordinator.poseFor(avatar.localId)!!
        val renderedEyeMidZ = 0.5f * (pose.jointPosition("mEyeLeft").z + pose.jointPosition("mEyeRight").z)
        assertEquals(renderedEyeMidZ, filamentCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
        assertEquals(renderedEyeMidZ, glesCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
        val revBeforeSlider = filamentCoordinator.stateFor(avatar.localId)!!.poseRevision

        // 3. Live VisualParams slider edit updates eyeOffsetZ immediately on the same frame BEFORE updatePoses(),
        //    and does not prevent the subsequent updatePoses() from detecting morphChanged and updating the pose.
        val tallVp = VisualParams.writeSlider(VisualParams.writeSlider(baseVp, heightSpec, 1.0f), torsoSpec, 1.0f)
        val tallMorph = VisualParams.decode(tallVp)
        val _ = scene.applyAvatarAppearance(
            avatarId = selfId,
            textureEntryBytes = ByteArray(0),
            visualParams = tallVp,
            appearanceVersion = 2,
            cofVersion = 2,
            hoverHeight = Vec3.ZERO,
        )
        val expectedTallOverriddenEyeZ = AvatarRig.eyeOffsetZ(
            avatarScaleZ = avatar.scale.z,
            hoverZ = VisualParams.effectiveHoverHeightZ(0f, tallMorph.shapeHoverZ),
            pelvisOffsetZ = 0.08f,
            shapeMorph = tallMorph,
            indexedJointPosOverrides = IndexedJointPosOverrides.fromMap(overrideMap),
        )
        assertEquals(expectedTallOverriddenEyeZ, filamentCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
        assertEquals(expectedTallOverriddenEyeZ, glesCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)

        filamentCoordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_016_000_000L, ownAvatarId = selfId)
        glesCoordinator.updatePoses(scene = scene, dt = 0.016f, nowNanos = 1_016_000_000L, ownAvatarId = selfId)
        assertTrue(
            "updatePoses() must still detect VisualParams change after eyeOffsetZ() pre-decoded it",
            filamentCoordinator.stateFor(avatar.localId)!!.poseRevision > revBeforeSlider,
        )
        val tallPose = filamentCoordinator.poseFor(avatar.localId)!!
        val tallEyeMidZ = 0.5f * (tallPose.jointPosition("mEyeLeft").z + tallPose.jointPosition("mEyeRight").z)
        assertEquals(tallEyeMidZ, filamentCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
        assertEquals(tallEyeMidZ, glesCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)

        // 4. resetSkeletonAndUndeform() clears joint overrides & pelvisOffsetZ while preserving VisualParams morph.
        filamentCoordinator.resetSkeletonAndUndeform(selfId)
        glesCoordinator.resetSkeletonAndUndeform(selfId)
        val expectedResetEyeZ = AvatarRig.eyeOffsetZ(
            avatarScaleZ = avatar.scale.z,
            hoverZ = VisualParams.effectiveHoverHeightZ(0f, tallMorph.shapeHoverZ),
            pelvisOffsetZ = 0f,
            shapeMorph = tallMorph,
        )
        assertEquals(expectedResetEyeZ, filamentCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
        assertEquals(expectedResetEyeZ, glesCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
        val resetPose = filamentCoordinator.poseFor(avatar.localId)!!
        val resetEyeMidZ = 0.5f * (resetPose.jointPosition("mEyeLeft").z + resetPose.jointPosition("mEyeRight").z)
        assertEquals(resetEyeMidZ, filamentCoordinator.eyeOffsetZ(avatar, scene), 1e-4f)
    }
}
