package app.linkpoint.viewer.world

import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BlendedPose
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS
import app.linkpoint.viewer.world.gles.GLES_SUN_SHADOW_HALF_EXTENT
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawnObject
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.buildGlesSunShadowLightView
import app.linkpoint.viewer.world.gles.computeGlesInitialPosedHalfExtents
import app.linkpoint.viewer.world.gles.computeGlesTextureTargetDimension
import app.linkpoint.viewer.world.gles.isDrawItemInGlesSunShadowVolume
import app.linkpoint.viewer.world.gles.updateGlesObjectTransform
import app.linkpoint.viewer.world.gles.updateGlesPosedBoundsFromPalette
import app.linkpoint.viewer.world.gles.updateGlesRiggedPoseInPlace
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import com.google.android.filament.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs

/**
 * Behavioral unit tests verifying pose-updated joint-transformed bounds across both Filament
 * (`WorldRenderer` / `AvatarRenderer`) and OpenGL ES (`GlesWorldRenderer` / `GlesDrawnObject`).
 */
class PoseUpdatedJointBoundsTest {

    private fun identity4(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun makeLargeAnimeshRig(): Pair<LlMesh.MeshSkin, LlMesh.Decoded> {
        val skin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis", "mWing1Left", "mWing1Right", "mTail4"),
            bindShape = identity4(),
            inverseBind = List(4) { identity4() },
            altInverseBind = null,
            pelvisOffset = null,
        )
        // 12m wingspan (+/- 6m Y), 8m length (-5m to +3m X), 4m height (0 to 4m Z).
        val positions = floatArrayOf(
            -5f, 0f, 0.5f,
            3f, 0f, 4f,
            0f, 6f, 2f,
            0f, -6f, 2f,
            0f, 0f, 0f,
        )
        val normals = FloatArray(positions.size) { if (it % 3 == 2) 1f else 0f }
        val uvs = FloatArray((positions.size / 3) * 2)
        val indices = intArrayOf(0, 1, 2, 0, 1, 3, 2, 3, 4)
        val joints = intArrayOf(
            3, 0, 0, 0,
            0, 0, 0, 0,
            1, 0, 0, 0,
            2, 0, 0, 0,
            0, 0, 0, 0,
        )
        val weights = floatArrayOf(
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
        )
        val face = MeshFace(0, positions, normals, uvs, indices, joints, weights)
        return skin to LlMesh.Decoded("high_lod", listOf(face), hasSkin = true, skin = skin)
    }

    private fun makeGlesBuffer(faceIndex: Int = 0, isRigged: Boolean = true): GlesMeshBuffer = GlesMeshBuffer(
        vbo = faceIndex + 1,
        ibo = faceIndex + 101,
        indexCount = 9,
        indexType = 0x1403,
        vertexCount = 5,
        faceIndex = faceIndex,
        isRigged = isRigged,
        boundsCenter = Vec3.ZERO,
        boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
    )

    @Test
    fun filamentInitialDrawnBoundsUsePosedJointBoundsInsteadOfStatic22mFloor() {
        val (skin, decoded) = makeLargeAnimeshRig()
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val pose = AvatarRig.computeAnimeshPose()
        val flat = coordinator.flattenBonePalette(skin, pose)
        val scratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue(coordinator.evaluatePosedBounds(decoded.jointBounds!!, flat, scratch))

        val (localHalf, localBox) = resolveInitialDrawnBounds(
            minX = -0.5f,
            minY = -0.5f,
            minZ = -0.5f,
            maxX = 0.5f,
            maxY = 0.5f,
            maxZ = 0.5f,
            isGpuSkinnedRigged = true,
            initialPosedBounds = scratch,
        )

        // Must reflect the true ~6m Y half-extent + margin instead of the old static 2.2m cap.
        assertTrue("Expected posed Y half-extent > 5.5m, got ${localBox.halfExtent[1]}", localBox.halfExtent[1] > 5.5f)
        assertTrue("Expected posed X half-extent > 3.5m, got ${localBox.halfExtent[0]}", localBox.halfExtent[0] > 3.5f)
        assertEquals(localBox.halfExtent[0], localHalf.x, 1e-5f)
        assertEquals(localBox.halfExtent[1], localHalf.y, 1e-5f)
        assertEquals(localBox.halfExtent[2], localHalf.z, 1e-5f)
    }

    @Test
    fun filamentGpuSkinnedBoundsUpdateBothPrimaryAndBlendEntitiesAndRespectHysteresis() {
        val (skin, decoded) = makeLargeAnimeshRig()
        val jb = decoded.jointBounds!!
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val boundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)

        val poseA = AvatarRig.computeAnimeshPose(
            blendedPose = BlendedPose(
                positions = mapOf("mPelvis" to Vec3(0f, 0f, 0f)),
                hasActiveKeyframeTracks = true,
            ),
        )
        val flatA = coordinator.flattenBonePalette(skin, poseA)

        var currentBox = Box(0f, 0f, 0f, 0.5f, 0.5f, 0.5f)
        var currentWorldHalf = Vec3(0.5f, 0.5f, 0.5f)
        val updatedEntityIds = ArrayList<Int>()
        val primaryEntity = 101
        val blendEntity = 202

        // First pose update: large jump from 0.5m default -> updates both primary and blend entities.
        val updatedFirst = AvatarRenderer.evaluateAndApplyGpuSkinnedBounds(
            coordinator = coordinator,
            jointBounds = jb,
            flatPalette = flatA,
            boundsScratch = boundsScratch,
            currentBox = currentBox,
            appliedScale = Vec3(1f, 1f, 1f),
        ) { box, _, _, worldHalf, _ ->
            currentBox = box
            currentWorldHalf = worldHalf
            WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(primaryEntity, blendEntity) { ent ->
                updatedEntityIds += ent
            }
        }
        assertTrue("Initial posed bounds must trigger Filament AABB update", updatedFirst)
        assertEquals(listOf(primaryEntity, blendEntity), updatedEntityIds)
        assertTrue("worldHalfExtents.y must reflect 6m wing half-extent", currentWorldHalf.y > 5.5f)

        // Idle micro-motion within 0.05m hysteresis -> must NOT trigger redundant native AABB call.
        updatedEntityIds.clear()
        val poseMicro = AvatarRig.computeAnimeshPose(
            blendedPose = BlendedPose(
                positions = mapOf("mPelvis" to Vec3(0.01f, 0.01f, 0.01f)),
                hasActiveKeyframeTracks = true,
            ),
        )
        val flatMicro = coordinator.flattenBonePalette(skin, poseMicro)
        val updatedMicro = AvatarRenderer.evaluateAndApplyGpuSkinnedBounds(
            coordinator = coordinator,
            jointBounds = jb,
            flatPalette = flatMicro,
            boundsScratch = boundsScratch,
            currentBox = currentBox,
            appliedScale = Vec3(1f, 1f, 1f),
        ) { box, _, _, worldHalf, _ ->
            currentBox = box
            currentWorldHalf = worldHalf
            WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(primaryEntity, blendEntity) { ent ->
                updatedEntityIds += ent
            }
        }
        assertFalse("Sub-hysteresis micro-motion must skip setAxisAlignedBoundingBox", updatedMicro)
        assertTrue(updatedEntityIds.isEmpty())

        // Significant offset animation (e.g. +3.5m Z jump) -> updates both primary and blend entities.
        val poseOffset = AvatarRig.computeAnimeshPose(
            blendedPose = BlendedPose(
                positions = mapOf("mPelvis" to Vec3(0f, 0f, 3.5f)),
                hasActiveKeyframeTracks = true,
            ),
        )
        val flatOffset = coordinator.flattenBonePalette(skin, poseOffset)
        val prevCenterZ = currentBox.center[2]
        val updatedOffset = AvatarRenderer.evaluateAndApplyGpuSkinnedBounds(
            coordinator = coordinator,
            jointBounds = jb,
            flatPalette = flatOffset,
            boundsScratch = boundsScratch,
            currentBox = currentBox,
            appliedScale = Vec3(1f, 1f, 1f),
        ) { box, _, _, worldHalf, _ ->
            currentBox = box
            currentWorldHalf = worldHalf
            WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(primaryEntity, blendEntity) { ent ->
                updatedEntityIds += ent
            }
        }
        assertTrue("Offset pose must trigger Filament AABB update", updatedOffset)
        assertEquals(listOf(primaryEntity, blendEntity), updatedEntityIds)
        assertTrue(
            "Updated AABB center Z (${currentBox.center[2]}) must track +3.5m offset from $prevCenterZ",
            currentBox.center[2] - prevCenterZ > 3.0f,
        )
    }

    @Test
    fun glesAnimeshPopulatesPosedExtentsUpdatesInPlaceAndPreservesAcrossUnitScaleTransform() {
        val (skin, decoded) = makeLargeAnimeshRig()
        val jb = decoded.jointBounds!!
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val scene = SceneStore()
        val boundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)

        val initialPose = AvatarRig.computeAnimeshPose()
        val initialHalf = computeGlesInitialPosedHalfExtents(
            jointBounds = jb,
            skin = skin,
            pose = initialPose,
            flattenBonePalette = { s, p -> coordinator.flattenBonePalette(s, p) },
            boundsScratch = boundsScratch,
        )
        assertTrue("Initial GLES Animesh localHalfExtents.y must exceed 0.5m default (got ${initialHalf.y})", initialHalf.y > 5.5f)

        val animeshObj = SimObject(
            localId = 777L,
            fullId = UUID(0x777L, 1L),
            pcode = PCode.PRIM,
            position = Vec3(128f, 128f, 30f),
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
            isAnimesh = true,
        )
        scene.putForTest(animeshObj)

        val drawnObj = GlesDrawnObject(
            localId = animeshObj.localId,
            signature = 1,
            faces = listOf(makeGlesBuffer(0, isRigged = true)),
            apps = listOf(null),
            isAnimesh = true,
            animeshRootLocalId = animeshObj.localId,
            riggedSkin = skin,
            jointBounds = jb,
            isGpuSkinned = true,
            boneCount = skin.jointNames.size,
            geometryKind = "LLMesh",
            localHalfExtents = initialHalf,
        )
        // worldHalfExtents starts equal to posed localHalfExtents, not 0.5m.
        assertEquals(initialHalf.y, drawnObj.worldHalfExtents.y, 1e-5f)

        // Apply Animesh transform (which forces unit scale 1f): posed extents MUST be preserved!
        updateGlesObjectTransform(
            d = drawnObj,
            o = animeshObj,
            pos = animeshObj.position,
            rot = animeshObj.rotation,
            ownerAv = null,
            attachRoot = null,
            avatarTracker = coordinator,
            scene = scene,
        )
        assertEquals(Vec3(1f, 1f, 1f), drawnObj.appliedScale)
        assertTrue("worldHalfExtents.y must stay > 5.5m under unit Animesh scale (got ${drawnObj.worldHalfExtents.y})", drawnObj.worldHalfExtents.y > 5.5f)

        // Advance pose with sweeping wing rotation that expands Z extent; updateGlesRiggedPoseInPlace must update extents.
        val raisedWingPose = AvatarRig.computeAnimeshPose(
            blendedPose = BlendedPose(
                rotations = mapOf(
                    "mWing1Left" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 1.4f),
                    "mWing1Right" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), -1.4f),
                ),
                hasActiveKeyframeTracks = true,
            ),
        )
        val prevZ = drawnObj.worldHalfExtents.z
        val _ = updateGlesRiggedPoseInPlace(
            d = drawnObj,
            skin = skin,
            pose = raisedWingPose,
            rawFaces = null,
            flattenBonePalette = coordinator::flattenBonePalette,
            updateStaticVertices = { _, _ -> },
            boundsScratch = boundsScratch,
        )
        assertTrue(
            "Raised wings must expand GLES worldHalfExtents.z from $prevZ (got ${drawnObj.worldHalfExtents.z})",
            drawnObj.worldHalfExtents.z > prevZ + 1.0f,
        )
    }

    @Test
    fun glesTextureResolutionSelectionUsesTruePosedRadiusForLargeAnimesh() {
        val (skin, decoded) = makeLargeAnimeshRig()
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val pose = AvatarRig.computeAnimeshPose()
        val posedHalf = computeGlesInitialPosedHalfExtents(
            jointBounds = decoded.jointBounds,
            skin = skin,
            pose = pose,
            flattenBonePalette = { s, p -> coordinator.flattenBonePalette(s, p) },
        )

        val defaultDrawn = GlesDrawnObject(
            localId = 1L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0)),
            apps = listOf(null),
            isAnimesh = true,
            localHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
        )
        val posedDrawn = GlesDrawnObject(
            localId = 2L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0)),
            apps = listOf(null),
            isAnimesh = true,
            riggedSkin = skin,
            jointBounds = decoded.jointBounds,
            localHalfExtents = posedHalf,
        )

        // At medium distance (40m), the old 0.5m half-extent (0.866m radius) starves textures,
        // whereas the true posed radius (~7.5m+) requests a much sharper J2K target dimension.
        val distanceMeters = 40f
        val maxDim = 1024
        val oldTargetDim = computeGlesTextureTargetDimension(
            d = defaultDrawn,
            distMeters = distanceMeters,
            maxDimension = maxDim,
            discardBoost = 0,
            isAvatarOrAttachment = false,
        )
        val posedTargetDim = computeGlesTextureTargetDimension(
            d = posedDrawn,
            distMeters = distanceMeters,
            maxDimension = maxDim,
            discardBoost = 0,
            isAvatarOrAttachment = false,
        )
        val expectedDirect = J2kHeader.recommendedTargetDimension(
            distanceMeters = distanceMeters,
            boundingRadiusMeters = posedDrawn.worldHalfExtents.length().coerceAtLeast(0.5f),
            maxDimension = maxDim,
            discardBoost = 0,
            isAvatarOrAttachment = false,
        )
        assertEquals(expectedDirect, posedTargetDim)
        assertTrue(
            "Posed Animesh radius (${posedDrawn.worldHalfExtents.length()}m) must request higher texture dim ($posedTargetDim) than 0.5m default ($oldTargetDim)",
            posedTargetDim > oldTargetDim,
        )
    }

    @Test
    fun glesRiggedAttachmentPopulatesPosedExtentsAndTracksAvatarMotion() {
        val (skin, decoded) = makeLargeAnimeshRig()
        val coordinator = SharedAvatarPoseCoordinator(animFetcher = null)
        val pose = AvatarRig.computePose(
            avatarScaleZ = 1.9f,
            motion = AvatarMotionPose.FLY,
            phaseSeconds = 1.0f,
        )
        val posedHalf = computeGlesInitialPosedHalfExtents(
            jointBounds = decoded.jointBounds,
            skin = skin,
            pose = pose,
            flattenBonePalette = { s, p -> coordinator.flattenBonePalette(s, p) },
        )
        val drawnAtt = GlesDrawnObject(
            localId = 888L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0, isRigged = true)),
            apps = listOf(null),
            isRiggedAttachment = true,
            ownerAvatarLocalId = 10L,
            riggedSkin = skin,
            jointBounds = decoded.jointBounds,
            isGpuSkinned = true,
            boneCount = skin.jointNames.size,
            geometryKind = "LLMesh",
            localHalfExtents = posedHalf,
        )
        assertTrue("Rigged attachment localHalfExtents.y must exceed 0.5m default", drawnAtt.localHalfExtents.y > 5.5f)
        assertTrue("Rigged attachment worldHalfExtents.y must exceed 0.5m default", drawnAtt.worldHalfExtents.y > 5.5f)
    }

    private fun makeOffsetAttachmentRig(
        center: Vec3,
        halfExtent: Vec3,
    ): Pair<LlMesh.MeshSkin, LlMesh.Decoded> {
        val skin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis"),
            bindShape = identity4(),
            inverseBind = listOf(identity4()),
            altInverseBind = null,
            pelvisOffset = null,
        )
        val positions = floatArrayOf(
            center.x - halfExtent.x, center.y - halfExtent.y, center.z - halfExtent.z,
            center.x + halfExtent.x, center.y + halfExtent.y, center.z + halfExtent.z,
            center.x, center.y, center.z,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
        )
        val uvs = FloatArray(6)
        val indices = intArrayOf(0, 1, 2)
        val joints = intArrayOf(
            0, 0, 0, 0,
            0, 0, 0, 0,
            0, 0, 0, 0,
        )
        val weights = floatArrayOf(
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
        )
        val face = MeshFace(0, positions, normals, uvs, indices, joints, weights)
        return skin to LlMesh.Decoded("high_lod", listOf(face), hasSkin = true, skin = skin)
    }

    private fun translatedPalette(tx: Float, ty: Float, tz: Float): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        tx, ty, tz, 1f,
    )

    @Test
    fun glesInitialPosedHalfExtentsFoldCenterOffsetWithFilamentParityAndPreserveFallbacks() {
        val center = Vec3(0.4f, -0.75f, 1.35f)
        val halfExtent = Vec3(0.2f, 0.15f, 0.25f)
        val (skin, decoded) = makeOffsetAttachmentRig(center, halfExtent)
        val jb = decoded.jointBounds!!
        val pose = AvatarRig.computeAnimeshPose()
        val scratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)

        val folded = computeGlesInitialPosedHalfExtents(
            jointBounds = jb,
            skin = skin,
            pose = pose,
            flattenBonePalette = { _, _ -> identity4() },
            boundsScratch = scratch,
            margin = 0f,
        )

        val expectedX = abs(scratch[0]) + abs(scratch[3])
        val expectedY = abs(scratch[1]) + abs(scratch[4])
        val expectedZ = abs(scratch[2]) + abs(scratch[5])
        assertEquals(center.x, scratch[0], 1e-5f)
        assertEquals(center.y, scratch[1], 1e-5f)
        assertEquals(center.z, scratch[2], 1e-5f)
        assertEquals(expectedX, folded.x, 1e-5f)
        assertEquals(expectedY, folded.y, 1e-5f)
        assertEquals(expectedZ, folded.z, 1e-5f)

        // Verify parity with Filament's cullingLocalHalfExtentsFromBox.
        val filamentLocalBox = Box(scratch[0], scratch[1], scratch[2], scratch[3], scratch[4], scratch[5])
        val filamentCullingHalf = cullingLocalHalfExtentsFromBox(
            Vec3(scratch[3], scratch[4], scratch[5]),
            filamentLocalBox,
        )
        assertEquals(filamentCullingHalf.x, folded.x, 1e-5f)
        assertEquals(filamentCullingHalf.y, folded.y, 1e-5f)
        assertEquals(filamentCullingHalf.z, folded.z, 1e-5f)

        // Fallback preserved when jointBounds is null or evaluatePosedBounds returns false.
        val fallback = Vec3(0.6f, 0.7f, 0.8f)
        assertEquals(
            fallback,
            computeGlesInitialPosedHalfExtents(
                jointBounds = null,
                skin = skin,
                pose = pose,
                flattenBonePalette = { _, _ -> identity4() },
                fallback = fallback,
            ),
        )
        val nanPalette = identity4().apply { this[12] = Float.NaN }
        assertEquals(
            fallback,
            computeGlesInitialPosedHalfExtents(
                jointBounds = jb,
                skin = skin,
                pose = pose,
                flattenBonePalette = { _, _ -> nanPalette },
                fallback = fallback,
            ),
        )
    }

    @Test
    fun glesUpdatePosedBoundsFromPaletteTracksCenterChangesScaleFloorAndDirtyThreshold() {
        val (skin, decoded) = makeOffsetAttachmentRig(
            center = Vec3(0f, 0f, 0f),
            halfExtent = Vec3(0.2f, 0.2f, 0.2f),
        )
        val jb = decoded.jointBounds!!
        val boundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        val drawn = GlesDrawnObject(
            localId = 901L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0, isRigged = true)),
            apps = listOf(null),
            isRiggedAttachment = true,
            riggedSkin = skin,
            jointBounds = jb,
            isGpuSkinned = true,
            boneCount = 1,
            localHalfExtents = Vec3(0.2f, 0.2f, 0.2f),
        ).apply {
            appliedScale = Vec3(2.0f, 0.01f, 1.5f)
        }

        // Shift center only (same half-extent) by > 1e-4f -> must update local & worldHalfExtents.
        val updated = updateGlesPosedBoundsFromPalette(
            d = drawn,
            flatPalette = translatedPalette(1.0f, -0.5f, 1.8f),
            boundsScratch = boundsScratch,
            margin = 0f,
        )
        assertTrue("Center shift > 1e-4f must update posed bounds", updated)
        assertEquals(1.2f, drawn.localHalfExtents.x, 1e-5f)
        assertEquals(0.7f, drawn.localHalfExtents.y, 1e-5f)
        assertEquals(2.0f, drawn.localHalfExtents.z, 1e-5f)
        // worldHalfExtents scales by abs(appliedScale) with 0.04f minimum floor.
        assertEquals(2.4f, drawn.worldHalfExtents.x, 1e-5f)
        assertEquals(0.04f, drawn.worldHalfExtents.y, 1e-5f)
        assertEquals(3.0f, drawn.worldHalfExtents.z, 1e-5f)

        // Sub-threshold center jitter (<= 1e-4f) must return false without mutating bounds.
        val prevLocal = drawn.localHalfExtents
        val subThreshold = updateGlesPosedBoundsFromPalette(
            d = drawn,
            flatPalette = translatedPalette(1.00005f, -0.5f, 1.8f),
            boundsScratch = boundsScratch,
            margin = 0f,
        )
        assertFalse("Sub-threshold center jitter must skip bounds update", subThreshold)
        assertEquals(prevLocal, drawn.localHalfExtents)

        // Failing evaluatePosedBounds (NaN) or null jointBounds must return false without mutating.
        val nanPalette = translatedPalette(Float.NaN, 0f, 0f)
        assertFalse(updateGlesPosedBoundsFromPalette(drawn, nanPalette, boundsScratch, margin = 0f))
        assertEquals(prevLocal, drawn.localHalfExtents)

        val noBoundsDrawn = GlesDrawnObject(
            localId = 902L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0, isRigged = true)),
            apps = listOf(null),
            jointBounds = null,
            localHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
        )
        assertFalse(updateGlesPosedBoundsFromPalette(noBoundsDrawn, translatedPalette(2f, 0f, 0f), boundsScratch))
        assertEquals(Vec3(0.5f, 0.5f, 0.5f), noBoundsDrawn.localHalfExtents)
    }

    @Test
    fun glesSunShadowVolumeRetainsOffsetGpuSkinnedAttachmentNearBoundary() {
        val (skin, decoded) = makeOffsetAttachmentRig(
            center = Vec3(2.5f, 0f, 1.2f),
            halfExtent = Vec3(0.15f, 0.15f, 0.15f),
        )
        val pose = AvatarRig.computeAnimeshPose()
        val foldedHalf = computeGlesInitialPosedHalfExtents(
            jointBounds = decoded.jointBounds,
            skin = skin,
            pose = pose,
            flattenBonePalette = { _, _ -> identity4() },
            margin = 0f,
        )
        val unexpandedRadius = Vec3(0.15f, 0.15f, 0.15f).length().coerceAtLeast(0.5f)
        val foldedRadius = foldedHalf.length().coerceAtLeast(0.5f)
        assertTrue("Folded radius ($foldedRadius) must exceed unexpanded radius ($unexpandedRadius)", foldedRadius > 2.8f)

        val lightView = FloatArray(16)
        buildGlesSunShadowLightView(
            focusX = 128f,
            focusY = 128f,
            focusZ = 25f,
            dirX = 0f,
            dirY = 0f,
            dirZ = 1f,
            shadowSize = 1024,
            outLightView = lightView,
        )

        // Root origin placed 2.0m beyond shadow half-extent + rigged padding:
        // unexpanded radius (0.5m) is culled, while folded radius (~2.98m) stays inside.
        val edgeX = 128f + GLES_SUN_SHADOW_HALF_EXTENT + GLES_RIGGED_SHADOW_RADIUS_PADDING_METERS + 2.0f
        val modelMatrix = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[10] = 1f
            this[15] = 1f
            this[12] = edgeX
            this[13] = 128f
            this[14] = 25f
        }
        val unexpandedItem = GlesDrawItem(
            localId = 10L,
            mesh = "hat",
            modelMatrix = modelMatrix,
            textureGlId = 1,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            colorA = 1f,
            isRigged = true,
            worldBoundingRadius = unexpandedRadius,
        )
        val foldedItem = unexpandedItem.copy(worldBoundingRadius = foldedRadius)

        assertFalse(
            "Unexpanded offset attachment near shadow edge should be culled",
            isDrawItemInGlesSunShadowVolume(unexpandedItem, lightView),
        )
        assertTrue(
            "Folded offset GPU-skinned attachment near shadow edge must stay in sun shadow volume",
            isDrawItemInGlesSunShadowVolume(foldedItem, lightView),
        )
    }

    @Test
    fun glesTextureTargetDimensionAccountsForFoldedCenterOffset() {
        val (skin, decoded) = makeOffsetAttachmentRig(
            center = Vec3(3.5f, 0f, 1.8f),
            halfExtent = Vec3(0.15f, 0.15f, 0.15f),
        )
        val pose = AvatarRig.computeAnimeshPose()
        val foldedHalf = computeGlesInitialPosedHalfExtents(
            jointBounds = decoded.jointBounds,
            skin = skin,
            pose = pose,
            flattenBonePalette = { _, _ -> identity4() },
            margin = 0f,
        )
        val unexpandedDrawn = GlesDrawnObject(
            localId = 11L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0, isRigged = true)),
            apps = listOf(null),
            isRiggedAttachment = true,
            localHalfExtents = Vec3(0.15f, 0.15f, 0.15f),
        )
        val foldedDrawn = GlesDrawnObject(
            localId = 12L,
            signature = 1,
            faces = listOf(makeGlesBuffer(0, isRigged = true)),
            apps = listOf(null),
            isRiggedAttachment = true,
            riggedSkin = skin,
            jointBounds = decoded.jointBounds,
            localHalfExtents = foldedHalf,
        )

        val distanceMeters = 40f
        val maxDim = 1024
        val unexpandedDim = computeGlesTextureTargetDimension(
            d = unexpandedDrawn,
            distMeters = distanceMeters,
            maxDimension = maxDim,
            discardBoost = 0,
            isAvatarOrAttachment = true,
        )
        val foldedDim = computeGlesTextureTargetDimension(
            d = foldedDrawn,
            distMeters = distanceMeters,
            maxDimension = maxDim,
            discardBoost = 0,
            isAvatarOrAttachment = true,
        )
        val expectedDirect = J2kHeader.recommendedTargetDimension(
            distanceMeters = distanceMeters,
            boundingRadiusMeters = foldedDrawn.worldHalfExtents.length().coerceAtLeast(0.5f),
            maxDimension = maxDim,
            discardBoost = 0,
            isAvatarOrAttachment = true,
        )
        assertEquals(expectedDirect, foldedDim)
        assertTrue(
            "Folded offset attachment target dim ($foldedDim) must exceed unexpanded dim ($unexpandedDim)",
            foldedDim > unexpandedDim,
        )
    }
}
