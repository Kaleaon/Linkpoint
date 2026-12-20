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
import kotlin.math.abs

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
    private val boneStaging = SharedBoneStagingBuffer()
    private val posedBoundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)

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

    var griefGuard: GriefGuardCoordinator?
        get() = coordinator.griefGuard
        set(value) {
            coordinator.griefGuard = value
        }

    var forceJellyDollNonSelf: Boolean
        get() = coordinator.forceJellyDollNonSelf
        set(value) {
            coordinator.forceJellyDollNonSelf = value
        }

    var selfPoserOverrides: Map<String, Quat>
        get() = coordinator.selfPoserOverrides
        set(value) {
            coordinator.selfPoserOverrides = value
        }

    var selfPoserPositionOverrides: Map<String, Vec3>
        get() = coordinator.selfPoserPositionOverrides
        set(value) {
            coordinator.selfPoserPositionOverrides = value
        }

    var selfLiveFaceOverrides: LiveFacialOverride
        get() = coordinator.selfLiveFaceOverrides
        set(value) {
            coordinator.selfLiveFaceOverrides = value
        }

    var voiceLipSyncOverrides: Map<UUID, LiveFacialOverride>
        get() = coordinator.voiceLipSyncOverrides
        set(value) {
            coordinator.voiceLipSyncOverrides = value
        }

    var onSelfComplexityUpdated: ((AvatarComplexityReport?) -> Unit)?
        get() = coordinator.onSelfComplexityUpdated
        set(value) {
            coordinator.onSelfComplexityUpdated = value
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
        nameLookup: ((SimObject) -> String?)? = null,
        effectiveMaxAvatarComplexity: Int = maxAvatarComplexity,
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
        nameLookup = nameLookup,
        effectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity,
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
        nameLookup: ((SimObject) -> String?)? = null,
        effectiveMaxAvatarComplexity: Int = maxAvatarComplexity,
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
        nameLookup = nameLookup,
        effectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity,
    )

    fun stateFor(avatarLocalId: Long): SharedAvatarPoseCoordinator.AvatarState? = coordinator.stateFor(avatarLocalId)
    fun poseFor(avatarLocalId: Long): AvatarPose? = coordinator.poseFor(avatarLocalId)
    fun animeshPoseFor(objectLocalId: Long): AvatarPose? = coordinator.animeshPoseFor(objectLocalId)

    fun eyeOffsetZ(avatar: SimObject?, scene: SceneStore, isSeated: Boolean = false): Float = coordinator.eyeOffsetZ(avatar, scene, isSeated)
    fun animeshPoseRevision(objectLocalId: Long): Long = coordinator.animeshPoseRevision(objectLocalId)
    fun isJellyDolled(avatarLocalId: Long): Boolean = coordinator.isJellyDolled(avatarLocalId)
    fun jellyDollCount(): Int = coordinator.jellyDollCount()
    fun complexityReportFor(avatarFullId: UUID): AvatarComplexityReport? = coordinator.complexityReportFor(avatarFullId)
    fun selfComplexityReport(): AvatarComplexityReport? = coordinator.selfComplexityReport()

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
                val stagingPool = if (sharedPool.isBackendSwapPinned) null else sharedPool.geometryScratchPool
                val uploaded = Geometry.uploadPacked(engine, existingPacked, stagingPool)
                sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
                return uploaded
            }
            if (sharedPool.isBackendSwapPinned) {
                val packed = AvatarBodyMesh.FACES.map { Geometry.packRiggedFace(it, maxIdx, sharedPool.geometryScratchPool) }
                val uploaded = Geometry.uploadPacked(engine, packed, stagingPool = null)
                sharedPool.attachFilamentPacked(key, AvatarBodyMesh.FACES, packed)
                return uploaded
            }
            val uploaded = Geometry.uploadConsolidatedRigged(engine, AvatarBodyMesh.FACES, maxIdx, sharedPool.geometryScratchPool)
            sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
            return uploaded
        }
        return Geometry.uploadConsolidatedRigged(engine, AvatarBodyMesh.FACES, maxIdx)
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
                val stagingPool = if (sharedPool.isBackendSwapPinned) null else sharedPool.geometryScratchPool
                val uploaded = Geometry.uploadPacked(engine, existingPacked, stagingPool)
                sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
                return uploaded
            }
            if (sharedPool.isBackendSwapPinned) {
                val packed = decoded.faces.map { Geometry.packRiggedFace(it, maxIdx, sharedPool.geometryScratchPool) }
                val uploaded = Geometry.uploadPacked(engine, packed, stagingPool = null)
                sharedPool.attachFilamentPacked(key, decoded.faces, packed)
                return uploaded
            }
            val uploaded = Geometry.uploadConsolidatedRigged(engine, decoded.faces, maxIdx, sharedPool.geometryScratchPool)
            sharedPool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false)
            return uploaded
        }
        return Geometry.uploadConsolidatedRigged(engine, decoded.faces, maxIdx)
    }

    /** Evaluate initial posed bounds `[cx, cy, cz, hx, hy, hz]` for a system avatar body into [outBounds]. */
    fun evaluateInitialAvatarBodyBounds(
        avatarLocalId: Long,
        fallbackScaleZ: Float,
        outBounds: FloatArray,
    ): Boolean {
        val pose = coordinator.poseFor(avatarLocalId) ?: AvatarRig.computePose(fallbackScaleZ)
        val flat = coordinator.flattenBonePalette(AvatarBodyMesh.SKIN, pose, boneStaging.scratch)
        return coordinator.evaluatePosedBounds(AvatarBodyMesh.JOINT_BOUNDS, flat, outBounds)
    }

    /** Evaluate initial posed bounds `[cx, cy, cz, hx, hy, hz]` for a rigged attachment or Animesh into [outBounds]. */
    fun evaluateInitialRiggedBounds(
        ownerAvatarLocalId: Long?,
        objectLocalId: Long,
        isAnimesh: Boolean,
        fallbackScaleZ: Float,
        skin: LlMesh.MeshSkin,
        jointBounds: MeshSkinner.JointBounds?,
        outBounds: FloatArray,
    ): Boolean {
        if (jointBounds == null) return false
        val pose = resolveRiggedPose(if (isAnimesh) objectLocalId else ownerAvatarLocalId, isAnimesh, fallbackScaleZ)
        val flat = coordinator.flattenBonePalette(skin, pose, boneStaging.scratch)
        return coordinator.evaluatePosedBounds(jointBounds, flat, outBounds)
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
        /**
         * Hysteresis threshold (meters) guarding Filament `RenderableManager.setAxisAlignedBoundingBox`
         * against redundant native calls during idle skeletal micro-motion. Kept strictly below
         * [MeshSkinner.DEFAULT_POSED_BOUNDS_MARGIN] (`0.15f`) so posed vertices remain enclosed.
         */
        const val POSED_AABB_HYSTERESIS_METERS: Float = 0.05f

        fun shouldUpdateFilamentBoundingBox(
            current: Box,
            cx: Float,
            cy: Float,
            cz: Float,
            hx: Float,
            hy: Float,
            hz: Float,
            threshold: Float = POSED_AABB_HYSTERESIS_METERS,
        ): Boolean {
            val curCtr = current.center
            val curHe = current.halfExtent
            return abs(curCtr[0] - cx) > threshold ||
                abs(curCtr[1] - cy) > threshold ||
                abs(curCtr[2] - cz) > threshold ||
                abs(curHe[0] - hx) > threshold ||
                abs(curHe[1] - hy) > threshold ||
                abs(curHe[2] - hz) > threshold
        }

        internal inline fun evaluateAndApplyGpuSkinnedBounds(
            coordinator: SharedAvatarPoseCoordinator,
            jointBounds: MeshSkinner.JointBounds,
            flatPalette: FloatArray,
            boundsScratch: FloatArray,
            currentBox: Box,
            appliedScale: Vec3,
            margin: Float = MeshSkinner.DEFAULT_POSED_BOUNDS_MARGIN,
            hysteresis: Float = POSED_AABB_HYSTERESIS_METERS,
            onBoundsUpdated: (
                box: Box,
                localHalfExtents: Vec3,
                cullingLocalHalfExtents: Vec3,
                worldHalfExtents: Vec3,
                cullingWorldHalfExtents: Vec3,
            ) -> Unit,
        ): Boolean {
            if (!coordinator.evaluatePosedBounds(jointBounds, flatPalette, boundsScratch, margin = margin)) {
                return false
            }
            val cx = boundsScratch[0]
            val cy = boundsScratch[1]
            val cz = boundsScratch[2]
            val hx = boundsScratch[3]
            val hy = boundsScratch[4]
            val hz = boundsScratch[5]
            if (!shouldUpdateFilamentBoundingBox(currentBox, cx, cy, cz, hx, hy, hz, threshold = hysteresis)) {
                return false
            }
            val box = Box(cx, cy, cz, hx, hy, hz)
            val localHalf = Vec3(hx, hy, hz)
            val cullingLocalHalf = cullingLocalHalfExtentsFromBox(localHalf, box)
            val sx = abs(appliedScale.x)
            val sy = abs(appliedScale.y)
            val sz = abs(appliedScale.z)
            val worldHalf = Vec3(
                maxOf(0.04f, sx * localHalf.x),
                maxOf(0.04f, sy * localHalf.y),
                maxOf(0.04f, sz * localHalf.z),
            )
            val cullingWorldHalf = Vec3(
                maxOf(0.04f, sx * cullingLocalHalf.x),
                maxOf(0.04f, sy * cullingLocalHalf.y),
                maxOf(0.04f, sz * cullingLocalHalf.z),
            )
            onBoundsUpdated(box, localHalf, cullingLocalHalf, worldHalf, cullingWorldHalf)
            return true
        }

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

        fun resolveActiveSkin(
            isSystemAvatar: Boolean,
            riggedSkin: LlMesh.MeshSkin?,
        ): LlMesh.MeshSkin? = when {
            riggedSkin != null -> riggedSkin
            isSystemAvatar -> AvatarBodyMesh.SKIN
            else -> null
        }

        fun resolveActivePose(
            coordinator: SharedAvatarPoseCoordinator,
            isSystemAvatar: Boolean,
            isAnimesh: Boolean,
            objectLocalId: Long,
            animeshRootLocalId: Long?,
            ownerAvatarLocalId: Long?,
            fallbackScaleZ: Float,
        ): AvatarPose = when {
            isSystemAvatar -> {
                val avatarId = ownerAvatarLocalId ?: objectLocalId
                coordinator.poseFor(avatarId) ?: AvatarRig.computePose(fallbackScaleZ)
            }

            isAnimesh ->
                resolveRiggedPose(
                    coordinator = coordinator,
                    ownerLocalId = animeshRootLocalId ?: objectLocalId,
                    isAnimesh = true,
                    fallbackScaleZ = fallbackScaleZ,
                )

            else ->
                resolveRiggedPose(
                    coordinator = coordinator,
                    ownerLocalId = ownerAvatarLocalId,
                    isAnimesh = false,
                    fallbackScaleZ = fallbackScaleZ,
                )
        }

        internal inline fun uploadResolvedBonesToEntity(
            coordinator: SharedAvatarPoseCoordinator,
            staging: SharedBoneStagingBuffer,
            isGpuSkinned: Boolean,
            boneCount: Int,
            isSystemAvatar: Boolean,
            isAnimesh: Boolean,
            riggedSkin: LlMesh.MeshSkin?,
            objectLocalId: Long,
            animeshRootLocalId: Long?,
            ownerAvatarLocalId: Long?,
            fallbackScaleZ: Float,
            upload: (ByteBuffer, Int) -> Unit,
        ): Boolean {
            if (!isGpuSkinned || boneCount !in 1..SharedBoneStagingBuffer.MAX_GPU_BONES) return false
            val skin = resolveActiveSkin(isSystemAvatar = isSystemAvatar, riggedSkin = riggedSkin) ?: return false
            val pose = resolveActivePose(
                coordinator = coordinator,
                isSystemAvatar = isSystemAvatar,
                isAnimesh = isAnimesh,
                objectLocalId = objectLocalId,
                animeshRootLocalId = animeshRootLocalId,
                ownerAvatarLocalId = ownerAvatarLocalId,
                fallbackScaleZ = fallbackScaleZ,
            )
            val buf = staging.stage(boneCount) { scratch ->
                coordinator.flattenBonePalette(skin, pose, scratch)
            } ?: return false
            upload(buf, boneCount)
            return true
        }
    }

    /**
     * Resolves the active skin and pose for a GPU-skinned [drawn] entity (system avatar body,
     * rigged attachment, or Animesh) and uploads bone matrices to a single target Filament [entity].
     *
     * Used by [WorldRenderer.syncDrawnSplitRenderables] when a primary or companion split renderable
     * is created or rebuilt so the entity renders posed on its first frame.
     */
    fun uploadBonesToEntity(
        entity: Int,
        drawn: WorldRenderer.Drawn,
        isSystemAvatar: Boolean,
        objectLocalId: Long,
        fallbackScaleZ: Float,
        rm: RenderableManager,
    ) {
        if (!drawn.isGpuSkinned || drawn.boneCount !in 1..SharedBoneStagingBuffer.MAX_GPU_BONES) return
        val ri = rm.getInstance(entity)
        if (ri == 0) return
        val _ = uploadResolvedBonesToEntity(
            coordinator = coordinator,
            staging = boneStaging,
            isGpuSkinned = drawn.isGpuSkinned,
            boneCount = drawn.boneCount,
            isSystemAvatar = isSystemAvatar,
            isAnimesh = drawn.isAnimesh,
            riggedSkin = drawn.riggedSkin,
            objectLocalId = objectLocalId,
            animeshRootLocalId = drawn.animeshRootLocalId,
            ownerAvatarLocalId = drawn.ownerAvatarLocalId,
            fallbackScaleZ = fallbackScaleZ,
        ) { buf, count ->
            rm.setBonesAsMatrices(ri, buf, count, 0)
        }
    }

    private fun uploadBonePalette(
        skin: LlMesh.MeshSkin,
        pose: AvatarPose,
        drawn: WorldRenderer.Drawn,
        rm: RenderableManager,
    ) {
        val boneCount = drawn.boneCount
        if (boneCount !in 1..SharedBoneStagingBuffer.MAX_GPU_BONES) return
        val ri = rm.getInstance(drawn.entity)
        if (ri == 0) return
        val buf = boneStaging.stage(boneCount) { scratch ->
            coordinator.flattenBonePalette(skin, pose, scratch)
        } ?: return
        rm.setBonesAsMatrices(ri, buf, boneCount, 0)
        if (drawn.blendEntity != 0) {
            val blendRi = rm.getInstance(drawn.blendEntity)
            if (blendRi != 0) {
                buf.rewind()
                rm.setBonesAsMatrices(blendRi, buf, boneCount, 0)
            }
        }
        val flatPalette = boneStaging.scratch
        val jb = drawn.jointBounds
        if (flatPalette != null && jb != null) {
            val _ = evaluateAndApplyGpuSkinnedBounds(
                coordinator = coordinator,
                jointBounds = jb,
                flatPalette = flatPalette,
                boundsScratch = posedBoundsScratch,
                currentBox = drawn.localBoundingBox,
                appliedScale = drawn.appliedScale,
            ) { box, localHalf, cullingLocalHalf, worldHalf, cullingWorldHalf ->
                drawn.localBoundingBox = box
                drawn.localHalfExtents = localHalf
                drawn.cullingLocalHalfExtents = cullingLocalHalf
                drawn.worldHalfExtents = worldHalf
                drawn.cullingWorldHalfExtents = cullingWorldHalf
                WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(drawn.entity, drawn.blendEntity) { ent ->
                    val inst = rm.getInstance(ent)
                    if (inst != 0) {
                        rm.setAxisAlignedBoundingBox(inst, box)
                    }
                }
            }
        }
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
            val hx = ((maxX - minX) / 2f).coerceAtLeast(1e-3f)
            val hy = ((maxY - minY) / 2f).coerceAtLeast(1e-3f)
            val hz = ((maxZ - minZ) / 2f).coerceAtLeast(1e-3f)
            val box = Box(
                (minX + maxX) / 2f,
                (minY + maxY) / 2f,
                (minZ + maxZ) / 2f,
                hx,
                hy,
                hz,
            )
            val localHalf = Vec3(hx.coerceAtLeast(0.02f), hy.coerceAtLeast(0.02f), hz.coerceAtLeast(0.02f))
            val cullingLocalHalf = cullingLocalHalfExtentsFromBox(localHalf, box)
            val sx = abs(drawn.appliedScale.x)
            val sy = abs(drawn.appliedScale.y)
            val sz = abs(drawn.appliedScale.z)
            drawn.localBoundingBox = box
            drawn.localHalfExtents = localHalf
            drawn.cullingLocalHalfExtents = cullingLocalHalf
            drawn.worldHalfExtents = Vec3(
                maxOf(0.04f, sx * localHalf.x),
                maxOf(0.04f, sy * localHalf.y),
                maxOf(0.04f, sz * localHalf.z),
            )
            drawn.cullingWorldHalfExtents = Vec3(
                maxOf(0.04f, sx * cullingLocalHalf.x),
                maxOf(0.04f, sy * cullingLocalHalf.y),
                maxOf(0.04f, sz * cullingLocalHalf.z),
            )
            WorldRenderOptimization.SplitRenderableLifecycle.forEachEntity(drawn.entity, drawn.blendEntity) { ent ->
                val ri = rm.getInstance(ent)
                if (ri != 0) {
                    rm.setAxisAlignedBoundingBox(ri, box)
                }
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

    fun attachmentWorldTransformInto(
        avatar: SimObject,
        avatarWorldPos: Vec3,
        avatarWorldRot: Quat,
        attachRoot: SimObject,
        member: SimObject,
        scene: SceneStore,
        isRigged: Boolean,
        out: SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch,
        isAnimesh: Boolean = false,
    ): Boolean = coordinator.attachmentWorldTransformInto(
        avatar = avatar,
        avatarWorldPos = avatarWorldPos,
        avatarWorldRot = avatarWorldRot,
        attachRoot = attachRoot,
        member = member,
        scene = scene,
        isRigged = isRigged,
        out = out,
        isAnimesh = isAnimesh,
    )

    fun resolveOwnerTransform(
        cache: SharedAvatarPoseCoordinator.OwnerTransformCache,
        ownerLocalId: Long,
        scene: SceneStore,
        nowNanos: Long,
    ): SharedAvatarPoseCoordinator.OwnerTransformCache.Entry? = cache.resolve(ownerLocalId, scene, coordinator, nowNanos)

    /** Release the shared bone upload staging buffers; they are reallocated lazily on the next upload. */
    fun trimBoneStagingBuffers() {
        boneStaging.clear()
    }

    fun clear() {
        boneStaging.clear()
        coordinator.clear()
    }
}

/**
 * Single reusable render-thread staging pair (`FloatArray` + off-heap direct `ByteBuffer`) for
 * synchronous Filament `RenderableManager.setBonesAsMatrices` uploads.
 *
 * Grows lazily up to [MAX_GPU_BONES] (255 joints = 16,320 B heap + 16,320 B direct native =
 * 31.875 KiB total) and releases both references on [clear] (aggressive memory trim / teardown).
 *
 * Render-thread only; intentionally unsynchronized.
 */
internal class SharedBoneStagingBuffer {
    internal var scratch: FloatArray? = null
        private set
    internal var directBuffer: ByteBuffer? = null
        private set

    inline fun stage(
        boneCount: Int,
        flatten: (FloatArray?) -> FloatArray,
    ): ByteBuffer? {
        if (boneCount !in 1..MAX_GPU_BONES) return null
        val flat = flatten(scratch)
        scratch = flat
        val neededFloats = boneCount * FLOATS_PER_BONE
        if (flat.size < neededFloats) return null
        val neededBytes = boneCount * BYTES_PER_BONE
        val buf = directBuffer?.takeIf { it.capacity() >= neededBytes }
            ?: ByteBuffer.allocateDirect(neededBytes).order(ByteOrder.nativeOrder()).also { directBuffer = it }
        buf.clear()
        buf.asFloatBuffer().put(flat, 0, neededFloats)
        buf.limit(neededBytes)
        return buf
    }

    fun clear() {
        scratch = null
        directBuffer = null
    }

    companion object {
        const val MAX_GPU_BONES: Int = 255
        const val FLOATS_PER_BONE: Int = 16
        const val BYTES_PER_BONE: Int = FLOATS_PER_BONE * Float.SIZE_BYTES
    }
}
