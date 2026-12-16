package app.linkpoint.viewer.world

import app.linkpoint.core.scene.*
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.RenderableManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Filament-facing avatar and rigged mesh skinning coordinator.
 *
 * Delegates all backend-agnostic skeletal pose coordination, `.anim` keyframe blending,
 * `VisualParams` shape morphs, `alt_inverse_bind_matrix` joint overrides, Avatar Poser overrides,
 * BoM classic-slot hiding, ARC JellyDoll evaluation, bone palette flattening, and attachment
 * transforms to [SharedAvatarPoseCoordinator].
 */
internal class AvatarRenderer(
    private val engine: Engine,
    animFetcher: AnimFetcher? = null,
    private val sharedPool: SharedRenderResourcePool? = null,
) {
    private val coordinator = SharedAvatarPoseCoordinator(animFetcher)

    var maxAvatarComplexity: Int
        get() = coordinator.maxAvatarComplexity
        set(value) {
            coordinator.maxAvatarComplexity = value
        }

    var avatarOverrides: Map<UUID, AvatarRenderOverride>
        get() = coordinator.avatarOverrides
        set(value) {
            coordinator.avatarOverrides = value
        }

    var selfPoserOverrides: Map<String, Quat>
        get() = coordinator.selfPoserOverrides
        set(value) {
            coordinator.selfPoserOverrides = value
        }

    fun updateJointOverrides(
        avatarSkins: Map<Long, List<LlMesh.MeshSkin>>,
        animeshSkins: Map<Long, List<LlMesh.MeshSkin>>,
    ) = coordinator.updateJointOverrides(avatarSkins, animeshSkins)

    fun resetAvatarSkeleton(ownAvatarId: UUID? = null) = coordinator.requestSelfSkeletonReset(ownAvatarId)

    fun updatePoses(
        scene: SceneStore,
        dt: Float,
        nowNanos: Long,
        ownAvatarId: UUID? = null,
        cameraPos: Vec3? = null,
        readyAttachmentIds: Set<Long>? = null,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = -1L,
        materialVersion: Long = -1L,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = -1L,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = 96f,
    ) = coordinator.updatePoses(
        scene = scene,
        dt = dt,
        nowNanos = nowNanos,
        ownAvatarId = ownAvatarId,
        cameraPos = cameraPos,
        readyAttachmentIds = readyAttachmentIds,
        pbrResolver = pbrResolver,
        readyAttachmentsVersion = readyAttachmentsVersion,
        materialVersion = materialVersion,
        baseColorResolver = baseColorResolver,
        triangleLookup = triangleLookup,
        meshDecodeVersion = meshDecodeVersion,
        frustumCuller = frustumCuller,
        batterySaverEnabled = batterySaverEnabled,
        governorTier = governorTier,
        maxSkinDistanceMeters = maxSkinDistanceMeters,
    )

    fun updatePoses(
        all: List<SimObject>,
        scene: SceneStore,
        dt: Float,
        nowNanos: Long,
        ownAvatarId: UUID? = null,
        cameraPos: Vec3? = null,
        readyAttachmentIds: Set<Long>? = null,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = -1L,
        materialVersion: Long = -1L,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = -1L,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = 96f,
    ) = coordinator.updatePoses(
        all = all,
        scene = scene,
        dt = dt,
        nowNanos = nowNanos,
        ownAvatarId = ownAvatarId,
        cameraPos = cameraPos,
        readyAttachmentIds = readyAttachmentIds,
        pbrResolver = pbrResolver,
        readyAttachmentsVersion = readyAttachmentsVersion,
        materialVersion = materialVersion,
        baseColorResolver = baseColorResolver,
        triangleLookup = triangleLookup,
        meshDecodeVersion = meshDecodeVersion,
        frustumCuller = frustumCuller,
        batterySaverEnabled = batterySaverEnabled,
        governorTier = governorTier,
        maxSkinDistanceMeters = maxSkinDistanceMeters,
    )

    fun stateFor(avatarLocalId: Long): SharedAvatarPoseCoordinator.AvatarState? = coordinator.stateFor(avatarLocalId)
    fun poseFor(avatarLocalId: Long): AvatarPose? = coordinator.poseFor(avatarLocalId)
    fun animeshPoseFor(objectLocalId: Long): AvatarPose? = coordinator.animeshPoseFor(objectLocalId)

    fun eyeOffsetZ(avatar: SimObject?, scene: SceneStore, isSeated: Boolean = false): Float = coordinator.eyeOffsetZ(avatar, scene, isSeated)
    fun animeshPoseRevision(objectLocalId: Long): Long = coordinator.animeshPoseRevision(objectLocalId)
    fun isJellyDolled(avatarLocalId: Long): Boolean = coordinator.isJellyDolled(avatarLocalId)
    fun jellyDollCount(): Int = coordinator.jellyDollCount()
    fun complexityReportFor(avatarFullId: UUID): AvatarComplexityReport? = coordinator.complexityReportFor(avatarFullId)

    fun isClassicSlotHidden(avatarLocalId: Long, bakedSlot: Int): Boolean = coordinator.isClassicSlotHidden(avatarLocalId, bakedSlot)

    fun refreshHiddenClassicSlots(
        scene: SceneStore,
        readyAttachmentIds: Set<Long>,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = -1L,
        materialVersion: Long = -1L,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ): Set<Long> = coordinator.refreshHiddenClassicSlots(
        scene = scene,
        readyAttachmentIds = readyAttachmentIds,
        pbrResolver = pbrResolver,
        readyAttachmentsVersion = readyAttachmentsVersion,
        materialVersion = materialVersion,
        baseColorResolver = baseColorResolver,
    )

    fun refreshHiddenClassicSlots(
        all: List<SimObject>,
        scene: SceneStore,
        readyAttachmentIds: Set<Long>,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = -1L,
        materialVersion: Long = -1L,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ): Set<Long> = coordinator.refreshHiddenClassicSlots(
        all = all,
        scene = scene,
        readyAttachmentIds = readyAttachmentIds,
        pbrResolver = pbrResolver,
        readyAttachmentsVersion = readyAttachmentsVersion,
        materialVersion = materialVersion,
        baseColorResolver = baseColorResolver,
    )

    /** Upload a freshly skinned system avatar body for [avatarLocalId]. Caller owns the returned [GpuFace]s. */
    fun buildAvatarBodyFaces(avatarLocalId: Long, fallbackScaleZ: Float): List<GpuFace> {
        val pose = coordinator.poseFor(avatarLocalId) ?: AvatarRig.computePose(fallbackScaleZ)
        return if (sharedPool != null) {
            AvatarBodyMesh.skinFor(pose).map { Geometry.upload(engine, it, sharedPool.geometryScratchPool) }
        } else {
            AvatarBodyMesh.skinFor(pose).map { Geometry.upload(engine, it) }
        }
    }

    /** Upload bind-pose [AvatarBodyMesh.FACES] with GPU bone weights for hardware skinning via [AvatarBodyMesh.SKIN]. */
    fun buildGpuSkinnedAvatarBodyFaces(): List<GpuFace> {
        val maxIdx = (AvatarBodyMesh.SKIN.jointNames.size - 1).coerceIn(0, 255)
        if (sharedPool != null) {
            val key = SharedGeometryKey.RiggedMesh(
                assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                maxBoneIndex = maxIdx,
                maxBonesLimit = 255,
            )
            val entry = sharedPool.getGeometry(key)
            val existingPacked = entry?.currentFilamentPacked()
            if (existingPacked != null) {
                sharedPool.recordPackedHit()
                val uploaded = existingPacked.map { Geometry.uploadPacked(engine, it) }
                sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
                return uploaded
            }
            val packed = AvatarBodyMesh.FACES.map { Geometry.packRiggedFace(it, maxIdx, sharedPool.geometryScratchPool) }
            val uploaded = packed.map { Geometry.uploadPacked(engine, it) }
            if (sharedPool.isBackendSwapPinned) {
                sharedPool.attachFilamentPacked(key, AvatarBodyMesh.FACES, packed)
            } else {
                sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
            }
            return uploaded
        }
        return AvatarBodyMesh.FACES.map { Geometry.uploadRigged(engine, it, maxIdx) }
    }

    /** Push initial GPU bone palette onto a freshly built GPU-skinned system avatar body. */
    fun uploadInitialAvatarBodyBones(
        avatarLocalId: Long,
        fallbackScaleZ: Float,
        drawn: WorldRenderer.Drawn,
        rm: RenderableManager,
    ) {
        val pose = coordinator.poseFor(avatarLocalId) ?: AvatarRig.computePose(fallbackScaleZ)
        uploadBonePalette(AvatarBodyMesh.SKIN, pose, drawn, rm)
    }

    /** Upload freshly CPU-skinned faces for a rigged mesh attachment or Animesh object. Caller owns the returned [GpuFace]s. */
    fun buildRiggedFaces(
        ownerLocalId: Long,
        isAnimesh: Boolean,
        decoded: LlMesh.Decoded,
        fallbackScaleZ: Float,
    ): List<GpuFace>? {
        val skin = decoded.skin ?: return null
        val pose = resolveRiggedPose(ownerLocalId, isAnimesh, fallbackScaleZ)
        val pal = MeshSkinner.palette(skin, pose)
        return decoded.faces.map { face ->
            val skinned = MeshSkinner.skinFace(face, skin, pose, pal)
            if (sharedPool != null) {
                Geometry.upload(engine, skinned, sharedPool.geometryScratchPool)
            } else {
                Geometry.upload(engine, skinned)
            }
        }
    }

    /** Upload static bind-pose rigged faces with GPU bone indices + weights for hardware vertex skinning. */
    fun buildGpuSkinnedFaces(
        decoded: LlMesh.Decoded,
        assetId: UUID? = null,
        lod: String? = null,
    ): List<GpuFace>? {
        val skin = decoded.skin ?: return null
        val boneCount = skin.jointNames.size
        if (boneCount !in 1..255) return null
        val maxIdx = boneCount - 1
        if (sharedPool != null && assetId != null && lod != null) {
            val key = SharedGeometryKey.RiggedMesh(assetId, lod, maxIdx, maxBonesLimit = 255)
            val entry = sharedPool.getGeometry(key)
            val existingPacked = entry?.currentFilamentPacked()
            if (existingPacked != null) {
                sharedPool.recordPackedHit()
                val uploaded = existingPacked.map { Geometry.uploadPacked(engine, it) }
                sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
                return uploaded
            }
            val packed = decoded.faces.map { Geometry.packRiggedFace(it, maxIdx, sharedPool.geometryScratchPool) }
            val uploaded = packed.map { Geometry.uploadPacked(engine, it) }
            if (sharedPool.isBackendSwapPinned) {
                sharedPool.attachFilamentPacked(key, decoded.faces, packed)
            } else {
                sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
            }
            return uploaded
        }
        return decoded.faces.map { face -> Geometry.uploadRigged(engine, face, maxIdx) }
    }

    /** Push initial GPU bone palette onto a freshly built GPU-skinned entity so frame 0 renders posed. */
    fun uploadInitialBones(
        ownerAvatarLocalId: Long?,
        objectLocalId: Long,
        isAnimesh: Boolean,
        fallbackScaleZ: Float,
        drawn: WorldRenderer.Drawn,
        rm: RenderableManager,
    ) {
        val skin = drawn.riggedSkin ?: return
        val pose = resolveRiggedPose(if (isAnimesh) objectLocalId else ownerAvatarLocalId, isAnimesh, fallbackScaleZ)
        uploadBonePalette(skin, pose, drawn, rm)
    }

    private fun resolveRiggedPose(ownerLocalId: Long?, isAnimesh: Boolean, fallbackScaleZ: Float): AvatarPose = resolveRiggedPose(coordinator, ownerLocalId, isAnimesh, fallbackScaleZ)

    internal companion object {
        fun resolveRiggedPose(
            coordinator: SharedAvatarPoseCoordinator,
            ownerLocalId: Long?,
            isAnimesh: Boolean,
            fallbackScaleZ: Float,
        ): AvatarPose = when {
            isAnimesh ->
                ownerLocalId?.let { coordinator.animeshPoseFor(it) } ?: AvatarRig.computeAnimeshPose()

            ownerLocalId != null ->
                coordinator.poseFor(ownerLocalId) ?: AvatarRig.computePose(fallbackScaleZ)

            else -> AvatarRig.computePose(fallbackScaleZ)
        }
    }

    private fun uploadBonePalette(
        skin: LlMesh.MeshSkin,
        pose: AvatarPose,
        drawn: WorldRenderer.Drawn,
        rm: RenderableManager,
    ) {
        val boneCount = drawn.boneCount
        if (boneCount <= 0) return
        val ri = rm.getInstance(drawn.entity)
        if (ri == 0) return
        val scratch = coordinator.flattenBonePalette(skin, pose, drawn.boneScratch)
        drawn.boneScratch = scratch
        val buf = drawn.boneBuffer?.takeIf { it.capacity() >= boneCount * 64 }
            ?: ByteBuffer.allocateDirect(boneCount * 64).order(ByteOrder.nativeOrder()).also { drawn.boneBuffer = it }
        buf.clear()
        buf.asFloatBuffer().put(scratch, 0, boneCount * 16)
        buf.limit(boneCount * 64)
        rm.setBonesAsMatrices(ri, buf, boneCount, 0)
    }

    /** Update an existing system avatar body's GPU bone palette or CPU vertex buffers if its pose moved. */
    fun reskinAvatarBodyIfNeeded(
        avatarLocalId: Long,
        drawn: WorldRenderer.Drawn,
        rm: RenderableManager,
    ) {
        val st = coordinator.stateFor(avatarLocalId) ?: return
        if (st.jellyDolled && drawn.appliedPoseRevision >= 0L) return
        if (drawn.appliedPoseRevision == st.poseRevision) return
        if (drawn.isGpuSkinned) {
            uploadBonePalette(AvatarBodyMesh.SKIN, st.pose, drawn, rm)
            drawn.appliedPoseRevision = st.poseRevision
            return
        }
        val skinned = AvatarBodyMesh.skinFor(st.pose)
        if (skinned.size != drawn.faces.size) return
        updateFacesAndBounds(drawn, skinned, rm)
        drawn.appliedPoseRevision = st.poseRevision
    }

    /**
     * Update an existing rigged attachment or Animesh object's bone palette (GPU) or vertex
     * buffers (CPU) if its owning skeleton's pose moved. Skips JellyDolled avatar attachments.
     */
    fun reskinRiggedIfNeeded(
        ownerLocalId: Long,
        isAnimesh: Boolean,
        skin: LlMesh.MeshSkin,
        cpuFaces: List<MeshFace>?,
        drawn: WorldRenderer.Drawn,
        rm: RenderableManager,
    ) {
        val pose: AvatarPose
        val poseRevision: Long
        if (isAnimesh) {
            val st = coordinator.animeshStateFor(ownerLocalId) ?: return
            pose = st.pose
            poseRevision = st.poseRevision
        } else {
            val st = coordinator.stateFor(ownerLocalId) ?: return
            if (st.jellyDolled) return
            pose = st.pose
            poseRevision = st.poseRevision
        }
        if (drawn.appliedPoseRevision == poseRevision) return
        if (drawn.isGpuSkinned) {
            uploadBonePalette(skin, pose, drawn, rm)
            drawn.appliedPoseRevision = poseRevision
            return
        }
        if (cpuFaces == null || cpuFaces.size != drawn.faces.size) return
        val pal = MeshSkinner.palette(skin, pose)
        val skinned = cpuFaces.map { MeshSkinner.skinFace(it, skin, pose, pal) }
        updateFacesAndBounds(drawn, skinned, rm)
        drawn.appliedPoseRevision = poseRevision
    }

    private fun updateFacesAndBounds(drawn: WorldRenderer.Drawn, skinned: List<MeshFace>, rm: RenderableManager) {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var any = false
        for (i in drawn.faces.indices) {
            val box = if (sharedPool != null) {
                Geometry.updateVertices(engine, drawn.faces[i], skinned[i], sharedPool.geometryScratchPool)
            } else {
                Geometry.updateVertices(engine, drawn.faces[i], skinned[i])
            } ?: continue
            val ctr = box.center
            val h = box.halfExtent
            minX = minOf(minX, ctr[0] - h[0])
            minY = minOf(minY, ctr[1] - h[1])
            minZ = minOf(minZ, ctr[2] - h[2])
            maxX = maxOf(maxX, ctr[0] + h[0])
            maxY = maxOf(maxY, ctr[1] + h[1])
            maxZ = maxOf(maxZ, ctr[2] + h[2])
            any = true
        }
        if (any) {
            val ri = rm.getInstance(drawn.entity)
            if (ri != 0) {
                rm.setAxisAlignedBoundingBox(
                    ri,
                    Box(
                        (minX + maxX) / 2f,
                        (minY + maxY) / 2f,
                        (minZ + maxZ) / 2f,
                        ((maxX - minX) / 2f).coerceAtLeast(1e-3f),
                        ((maxY - minY) / 2f).coerceAtLeast(1e-3f),
                        ((maxZ - minZ) / 2f).coerceAtLeast(1e-3f),
                    ),
                )
            }
        }
    }

    fun attachmentWorldTransform(
        avatar: SimObject,
        avatarWorldPos: Vec3,
        avatarWorldRot: Quat,
        attachRoot: SimObject,
        member: SimObject,
        scene: SceneStore,
        isRigged: Boolean,
        isAnimesh: Boolean = false,
    ): Triple<Vec3, Quat, Vec3>? = coordinator.attachmentWorldTransform(
        avatar = avatar,
        avatarWorldPos = avatarWorldPos,
        avatarWorldRot = avatarWorldRot,
        attachRoot = attachRoot,
        member = member,
        scene = scene,
        isRigged = isRigged,
        isAnimesh = isAnimesh,
    )

    fun clear() = coordinator.clear()
}
