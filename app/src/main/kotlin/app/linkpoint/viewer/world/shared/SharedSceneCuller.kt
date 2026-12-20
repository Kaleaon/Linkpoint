package app.linkpoint.viewer.world.shared

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.*
import app.linkpoint.viewer.world.WorldRenderOptimization
import java.util.UUID
import kotlin.math.tan

/**
 * Prioritized visible draw candidate produced by [SharedSceneCuller] for both Filament and
 * OpenGL ES backends.
 */
data class SceneDrawCandidate(
    val obj: SimObject,
    val pos: Vec3,
    val rot: Quat,
    val distSq: Float,
    val priorityTier: Int,
    val ownerAvatar: SimObject? = null,
    val attachRoot: SimObject? = null,
)

/**
 * Output of a single backend-agnostic visibility, frustum-culling, and streaming-priority pass.
 */
data class SceneCullingResult(
    val candidates: List<SceneDrawCandidate>,
    val avatarsCount: Int,
    val attachmentsCount: Int,
    val culledCount: Int,
    val culledAvatarIds: Set<Long>,
)

/**
 * Unified 2-pass visibility culler and streaming-priority sorter shared by Filament and OpenGL ES.
 *
 * - Pass 1 evaluates avatars against draw distance, frustum bounds (beyond an 8 m near-camera guard),
 *   and [RenderDebugFilter], recording culled avatar IDs so their attachments are skipped cheaply.
 * - Pass 2 evaluates non-HUD body attachments (skipping JellyDolled or culled owners) and world
 *   prims/meshes/sculpts (excluding water-hidden prims), then sorts by [WorldRenderOptimization.avatarStreamingPriorityTier]
 *   followed by ascending distance squared.
 */
object SharedSceneCuller {
    const val NEAR_GUARD_DIST_SQ = 64f // 8 m near-camera frustum guard
    const val AVATAR_FRUSTUM_RADIUS = 2.5f

    /** Re-entry hysteresis multiplier (15%): cull below `minPx`, re-enter only above `minPx * 1.15f`. */
    const val SIZE_CULL_HYSTERESIS_FACTOR = 1.15f

    const val DEFAULT_FOV_Y_DEGREES = 60f

    private fun worldObjectRadius(o: SimObject): Float = (0.5f * o.scale.length()).coerceAtLeast(1f)

    internal fun rawBoundingRadius(o: SimObject): Float = 0.5f * o.scale.length()

    internal fun attachmentSizeCullRadius(o: SimObject, attachRoot: SimObject): Float = maxOf(rawBoundingRadius(o), rawBoundingRadius(attachRoot))

    internal fun isSizeCullExemptAttachment(o: SimObject, attachRoot: SimObject, scene: SceneStore): Boolean = o.sculpt?.kind == SculptKind.MESH ||
        attachRoot.sculpt?.kind == SculptKind.MESH ||
        o.isAnimesh ||
        attachRoot.isAnimesh ||
        scene.animeshRoot(o) != null

    internal fun isSizeCullExemptWorldAnimesh(o: SimObject, scene: SceneStore): Boolean = o.isAnimesh || scene.animeshRoot(o) != null

    internal fun isSizeCullExemptFunctional(o: SimObject): Boolean = o.isLight ||
        o.isReflectionProbe ||
        o.particles != null ||
        (o.sound != null && !o.sound!!.stopped) ||
        o.hasVisibleHoverText ||
        (o.clickAction != ClickAction.TOUCH && o.clickAction != ClickAction.DISABLED && o.clickAction != ClickAction.IGNORE)

    /**
     * Collects the [SimObject.localId] of every attachment linkset root in [bodyAttachments]
     * containing at least one head-rigged mesh prim so head-only mouselook hides the entire
     * linkset (including unrigged sibling prims and unrigged roots).
     *
     * Returns [emptySet] without allocating when [isMouselook] is false or no prim matches.
     */
    internal fun headRiggedAttachmentRootIds(
        bodyAttachments: List<SimObject>,
        scene: SceneStore,
        isMouselook: Boolean,
        isHeadRiggedMesh: (UUID) -> Boolean,
    ): Set<Long> {
        if (!isMouselook || bodyAttachments.isEmpty()) return emptySet()
        var rootIds: HashSet<Long>? = null
        for (attObj in bodyAttachments) {
            val sculpt = attObj.sculpt ?: continue
            if (sculpt.kind != SculptKind.MESH) continue
            if (!isHeadRiggedMesh(sculpt.assetId)) continue
            val attachRoot = scene.attachmentRoot(attObj) ?: continue
            val set = rootIds ?: HashSet<Long>(4).also { rootIds = it }
            set += attachRoot.localId
        }
        return rootIds ?: emptySet()
    }

    private class SizeCullParams(
        val enabled: Boolean,
        val twoFocalPx: Float,
        val minPxSq: Float,
        val reenterPxSq: Float,
    ) {
        fun shouldCull(
            obj: SimObject,
            radius: Float,
            d2: Float,
            isIsolated: Boolean,
            isSelfAttachment: Boolean,
            exemptLocalIds: Set<Long>,
            priorVisibleLocalIds: Set<Long>,
        ): Boolean {
            if (!enabled) return false
            if (isIsolated || isSelfAttachment) return false
            if (d2 <= NEAR_GUARD_DIST_SQ) return false
            if (exemptLocalIds.isNotEmpty() && obj.localId in exemptLocalIds) return false
            if (isSizeCullExemptFunctional(obj)) return false
            val projDiam = radius * twoFocalPx
            val projDiamSq = projDiam * projDiam
            return if (priorVisibleLocalIds.isNotEmpty() && obj.localId in priorVisibleLocalIds) {
                projDiamSq < minPxSq * d2
            } else {
                projDiamSq <= reenterPxSq * d2
            }
        }

        companion object {
            val DISABLED = SizeCullParams(enabled = false, twoFocalPx = 0f, minPxSq = 0f, reenterPxSq = 0f)

            fun create(
                minScreenSizePx: Float,
                viewportHeightPx: Int,
                fovYDegrees: Float,
            ): SizeCullParams {
                if (!minScreenSizePx.isFinite() || minScreenSizePx <= 0f) return DISABLED
                if (viewportHeightPx <= 0) return DISABLED
                if (!fovYDegrees.isFinite() || fovYDegrees <= 0f || fovYDegrees >= 180f) return DISABLED
                val halfFovRad = Math.toRadians(fovYDegrees.toDouble()) * 0.5
                val tanHalf = tan(halfFovRad).toFloat()
                if (!tanHalf.isFinite() || tanHalf <= 1e-6f) return DISABLED
                // focalPx = H / (2 * tan(fovY / 2)), so 2 * focalPx = H / tan(fovY / 2).
                val twoFocalPx = viewportHeightPx.toFloat() / tanHalf
                val minPxSq = minScreenSizePx * minScreenSizePx
                val reenterPx = minScreenSizePx * SIZE_CULL_HYSTERESIS_FACTOR
                val reenterPxSq = reenterPx * reenterPx
                return SizeCullParams(
                    enabled = true,
                    twoFocalPx = twoFocalPx,
                    minPxSq = minPxSq,
                    reenterPxSq = reenterPxSq,
                )
            }
        }
    }

    fun collectCandidates(
        all: List<SimObject>,
        scene: SceneStore,
        camX: Float,
        camY: Float,
        camZ: Float,
        drawDistanceMeters: Float,
        culler: FrustumCuller?,
        filter: RenderDebugFilter,
        selfLocalId: Long?,
        isMouselook: Boolean,
        waterHiddenLocalIds: Set<Long>,
        isJellyDolled: (Long) -> Boolean,
        derenderedIds: Set<UUID> = emptySet(),
        selfAvatarId: UUID? = null,
        minScreenSizePx: Float = 0f,
        viewportHeightPx: Int = 0,
        fovYDegrees: Float = DEFAULT_FOV_Y_DEGREES,
        exemptLocalIds: Set<Long> = emptySet(),
        priorVisibleLocalIds: Set<Long> = emptySet(),
        isHeadRiggedMesh: (UUID) -> Boolean = { false },
    ): SceneCullingResult {
        val maxDistSq = drawDistanceMeters * drawDistanceMeters
        val sizeCull = SizeCullParams.create(minScreenSizePx, viewportHeightPx, fovYDegrees)
        val candidates = ArrayList<SceneDrawCandidate>(all.size.coerceAtMost(2048))
        val culledAvatarIds = HashSet<Long>()
        var avatars = 0
        var attachments = 0
        var culled = 0

        // Pass 1: avatars
        for (o in all) {
            if (!o.isAvatar) continue
            if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(o, scene, derenderedIds, selfAvatarId)) {
                culledAvatarIds += o.localId
                continue
            }
            val wt = scene.worldTransform(o) ?: continue
            avatars++
            val dx = wt.first.x - camX
            val dy = wt.first.y - camY
            val dz = wt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            val isIsolated = filter.isolatedLocalId == o.localId
            if (!isIsolated && d2 > maxDistSq) {
                culledAvatarIds += o.localId
                continue
            }
            if (!isIsolated && o.localId != selfLocalId && culler != null && d2 > NEAR_GUARD_DIST_SQ && !culler.intersectsSphere(wt.first, AVATAR_FRUSTUM_RADIUS)) {
                culledAvatarIds += o.localId
                culled++
                continue
            }
            val isSelfAv = o.localId == selfLocalId
            if (!filter.shouldDrawObject(
                    localId = o.localId,
                    isAvatar = true,
                    isSelfAvatar = isSelfAv,
                    isAttachment = false,
                    isSelfAttachment = false,
                    isMesh = false,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = isMouselook,
                )
            ) {
                continue
            }
            val tier = WorldRenderOptimization.avatarStreamingPriorityTier(
                isAvatar = true,
                isSelfAvatar = isSelfAv,
                isBodyAttachment = false,
                isSelfAttachment = false,
                distSq = d2,
            )
            candidates += SceneDrawCandidate(o, wt.first, wt.second, d2, priorityTier = tier)
        }

        // Pass 2: body attachments and world prims/meshes/sculpts
        val selfHeadRiggedRootIds = if (isMouselook && selfLocalId != null) {
            headRiggedAttachmentRootIds(
                bodyAttachments = scene.bodyAttachmentsOf(selfLocalId),
                scene = scene,
                isMouselook = true,
                isHeadRiggedMesh = isHeadRiggedMesh,
            )
        } else {
            emptySet()
        }
        for (o in all) {
            if (o.isAvatar) continue
            if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(o, scene, derenderedIds, selfAvatarId)) continue
            if (o.localId in waterHiddenLocalIds && filter.isolatedLocalId != o.localId) continue
            val attachRoot = scene.attachmentRoot(o)
            val isMeshObj = o.sculpt?.kind == SculptKind.MESH
            val isSculptObj = o.sculpt?.kind == SculptKind.SCULPT
            val isPrimObj = !isMeshObj && !isSculptObj
            val isIsolated = filter.isolatedLocalId == o.localId

            if (attachRoot != null) {
                if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) continue
                val ownerAvatar = scene.get(attachRoot.parentId)?.takeIf { it.isAvatar } ?: continue
                if (!isIsolated && isJellyDolled(ownerAvatar.localId)) continue
                if (!isIsolated && ownerAvatar.localId in culledAvatarIds) {
                    culled++
                    continue
                }
                val avatarWt = scene.worldTransform(ownerAvatar) ?: continue
                attachments++
                val dx = avatarWt.first.x - camX
                val dy = avatarWt.first.y - camY
                val dz = avatarWt.first.z - camZ
                val d2 = dx * dx + dy * dy + dz * dz
                if (!isIsolated && d2 > maxDistSq) continue
                val isSelfAtt = ownerAvatar.localId == selfLocalId
                val isRiggedHeadAtt = isSelfAtt && attachRoot.localId in selfHeadRiggedRootIds
                if (!filter.shouldDrawObject(
                        localId = o.localId,
                        isAvatar = false,
                        isSelfAvatar = false,
                        isAttachment = true,
                        isSelfAttachment = isSelfAtt,
                        isMesh = isMeshObj,
                        isSculpt = isSculptObj,
                        isPrim = isPrimObj,
                        isMouselook = isMouselook,
                        isReflectionProbe = o.isReflectionProbe && o.reflectionProbe?.isMirror != true,
                        attachmentPoint = attachRoot.attachmentPoint,
                        isRiggedHeadAttachment = isRiggedHeadAtt,
                    )
                ) {
                    continue
                }
                if (sizeCull.enabled &&
                    !isSizeCullExemptAttachment(o, attachRoot, scene) &&
                    sizeCull.shouldCull(
                        obj = o,
                        radius = attachmentSizeCullRadius(o, attachRoot),
                        d2 = d2,
                        isIsolated = isIsolated,
                        isSelfAttachment = isSelfAtt,
                        exemptLocalIds = exemptLocalIds,
                        priorVisibleLocalIds = priorVisibleLocalIds,
                    )
                ) {
                    culled++
                    continue
                }
                val tier = WorldRenderOptimization.avatarStreamingPriorityTier(
                    isAvatar = false,
                    isSelfAvatar = false,
                    isBodyAttachment = true,
                    isSelfAttachment = isSelfAtt,
                    distSq = d2,
                )
                candidates += SceneDrawCandidate(
                    obj = o,
                    pos = avatarWt.first,
                    rot = avatarWt.second,
                    distSq = d2,
                    priorityTier = tier,
                    ownerAvatar = ownerAvatar,
                    attachRoot = attachRoot,
                )
                continue
            }

            val wt = scene.worldTransform(o) ?: continue
            val animeshRoot = scene.animeshRoot(o)
            val useAnimeshRootBounds = animeshRoot != null && (animeshRoot.localId == o.localId || isMeshObj)
            val cullWt = if (useAnimeshRootBounds && animeshRoot.localId != o.localId) {
                scene.worldTransform(animeshRoot) ?: wt
            } else {
                wt
            }
            val dx = cullWt.first.x - camX
            val dy = cullWt.first.y - camY
            val dz = cullWt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            val radius = if (useAnimeshRootBounds) {
                scene.spatialBoundingRadius(o, animeshRoot)
            } else {
                worldObjectRadius(o)
            }
            val reach = drawDistanceMeters + radius
            if (!isIsolated && d2 > reach * reach) continue
            if (!isIsolated && culler != null && d2 > NEAR_GUARD_DIST_SQ && !culler.intersectsSphere(cullWt.first, radius)) {
                culled++
                continue
            }
            if (!filter.shouldDrawObject(
                    localId = o.localId,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = false,
                    isSelfAttachment = false,
                    isMesh = isMeshObj,
                    isSculpt = isSculptObj,
                    isPrim = isPrimObj,
                    isMouselook = isMouselook,
                    isReflectionProbe = o.isReflectionProbe && o.reflectionProbe?.isMirror != true,
                )
            ) {
                continue
            }
            if (sizeCull.enabled &&
                !o.isAnimesh &&
                animeshRoot == null &&
                sizeCull.shouldCull(
                    obj = o,
                    radius = rawBoundingRadius(o),
                    d2 = d2,
                    isIsolated = isIsolated,
                    isSelfAttachment = false,
                    exemptLocalIds = exemptLocalIds,
                    priorVisibleLocalIds = priorVisibleLocalIds,
                )
            ) {
                culled++
                continue
            }
            candidates += SceneDrawCandidate(o, wt.first, wt.second, d2, priorityTier = 2)
        }

        candidates.sortWith(compareBy<SceneDrawCandidate> { it.priorityTier }.thenBy { it.distSq })
        return SceneCullingResult(
            candidates = candidates,
            avatarsCount = avatars,
            attachmentsCount = attachments,
            culledCount = culled,
            culledAvatarIds = culledAvatarIds,
        )
    }

    /**
     * Indexed $O(\log N + \text{visible})$ scene-culling entry point powered by [SceneStore]'s
     * incremental [SpatialOctree] and maintained avatar/attachment buckets.
     */
    fun collectCandidates(
        scene: SceneStore,
        camX: Float,
        camY: Float,
        camZ: Float,
        drawDistanceMeters: Float,
        culler: FrustumCuller?,
        filter: RenderDebugFilter,
        selfLocalId: Long?,
        isMouselook: Boolean,
        waterHiddenLocalIds: Set<Long>,
        isJellyDolled: (Long) -> Boolean,
        derenderedIds: Set<UUID> = emptySet(),
        selfAvatarId: UUID? = null,
        minScreenSizePx: Float = 0f,
        viewportHeightPx: Int = 0,
        fovYDegrees: Float = DEFAULT_FOV_Y_DEGREES,
        exemptLocalIds: Set<Long> = emptySet(),
        priorVisibleLocalIds: Set<Long> = emptySet(),
        isHeadRiggedMesh: (UUID) -> Boolean = { false },
    ): SceneCullingResult {
        val maxDistSq = drawDistanceMeters * drawDistanceMeters
        val isolatedId = filter.isolatedLocalId
        if (isolatedId != null) {
            val single = scene.get(isolatedId) ?: return SceneCullingResult(emptyList(), 0, 0, 0, emptySet())
            if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(single, scene, derenderedIds, selfAvatarId)) {
                return SceneCullingResult(emptyList(), 0, 0, 0, emptySet())
            }
            val attachRoot = scene.attachmentRoot(single)
            val ownerAv = attachRoot?.let { scene.get(it.parentId)?.takeIf { av -> av.isAvatar } }
            val wt = if (ownerAv != null) scene.worldTransform(ownerAv) else scene.worldTransform(single)
            if (wt == null) return SceneCullingResult(emptyList(), 0, 0, 0, emptySet())
            val dx = wt.first.x - camX
            val dy = wt.first.y - camY
            val dz = wt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            val tier = WorldRenderOptimization.avatarStreamingPriorityTier(
                isAvatar = single.isAvatar,
                isSelfAvatar = single.isAvatar && single.localId == selfLocalId,
                isBodyAttachment = attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint),
                isSelfAttachment = ownerAv?.localId == selfLocalId,
                distSq = d2,
            )
            return SceneCullingResult(
                candidates = listOf(SceneDrawCandidate(single, wt.first, wt.second, d2, tier, ownerAv, attachRoot)),
                avatarsCount = if (single.isAvatar) 1 else 0,
                attachmentsCount = if (ownerAv != null) 1 else 0,
                culledCount = 0,
                culledAvatarIds = emptySet(),
            )
        }

        val sizeCull = SizeCullParams.create(minScreenSizePx, viewportHeightPx, fovYDegrees)
        val candidates = ArrayList<SceneDrawCandidate>(512)
        val culledAvatarIds = HashSet<Long>()
        var avatars = 0
        var attachments = 0
        var culled = 0

        // Pass 1: avatars + their non-HUD body attachments (O(avatars + visible attachments)).
        val avatarList = scene.avatars()
        for (av in avatarList) {
            if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(av, scene, derenderedIds, selfAvatarId)) {
                culledAvatarIds += av.localId
                continue
            }
            val wt = scene.worldTransform(av) ?: continue
            avatars++
            val dx = wt.first.x - camX
            val dy = wt.first.y - camY
            val dz = wt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > maxDistSq) {
                culledAvatarIds += av.localId
                continue
            }
            if (av.localId != selfLocalId && culler != null && d2 > NEAR_GUARD_DIST_SQ && !culler.intersectsSphere(wt.first, AVATAR_FRUSTUM_RADIUS)) {
                culledAvatarIds += av.localId
                culled++
                culled += scene.bodyAttachmentsOf(av.localId).size
                continue
            }
            val isSelfAv = av.localId == selfLocalId
            if (filter.shouldDrawObject(
                    localId = av.localId,
                    isAvatar = true,
                    isSelfAvatar = isSelfAv,
                    isAttachment = false,
                    isSelfAttachment = false,
                    isMesh = false,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = isMouselook,
                )
            ) {
                val avTier = WorldRenderOptimization.avatarStreamingPriorityTier(
                    isAvatar = true,
                    isSelfAvatar = isSelfAv,
                    isBodyAttachment = false,
                    isSelfAttachment = false,
                    distSq = d2,
                )
                candidates += SceneDrawCandidate(av, wt.first, wt.second, d2, priorityTier = avTier)
            }

            val bodyAtts = scene.bodyAttachmentsOf(av.localId)
            val jelly = isJellyDolled(av.localId)
            val selfHeadRiggedRootIds = if (isSelfAv && isMouselook) {
                headRiggedAttachmentRootIds(
                    bodyAttachments = bodyAtts,
                    scene = scene,
                    isMouselook = true,
                    isHeadRiggedMesh = isHeadRiggedMesh,
                )
            } else {
                emptySet()
            }
            for (attObj in bodyAtts) {
                if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(attObj, scene, derenderedIds, selfAvatarId)) continue
                if (attObj.localId in waterHiddenLocalIds) continue
                attachments++
                if (jelly) continue
                val attachRoot = scene.attachmentRoot(attObj) ?: continue
                val isMeshObj = attObj.sculpt?.kind == SculptKind.MESH
                val isSculptObj = attObj.sculpt?.kind == SculptKind.SCULPT
                val isPrimObj = !isMeshObj && !isSculptObj
                val isRiggedHeadAtt = isSelfAv && attachRoot.localId in selfHeadRiggedRootIds
                if (!filter.shouldDrawObject(
                        localId = attObj.localId,
                        isAvatar = false,
                        isSelfAvatar = false,
                        isAttachment = true,
                        isSelfAttachment = isSelfAv,
                        isMesh = isMeshObj,
                        isSculpt = isSculptObj,
                        isPrim = isPrimObj,
                        isMouselook = isMouselook,
                        isReflectionProbe = attObj.isReflectionProbe && attObj.reflectionProbe?.isMirror != true,
                        attachmentPoint = attachRoot.attachmentPoint,
                        isRiggedHeadAttachment = isRiggedHeadAtt,
                    )
                ) {
                    continue
                }
                if (sizeCull.enabled &&
                    !isSizeCullExemptAttachment(attObj, attachRoot, scene) &&
                    sizeCull.shouldCull(
                        obj = attObj,
                        radius = attachmentSizeCullRadius(attObj, attachRoot),
                        d2 = d2,
                        isIsolated = false,
                        isSelfAttachment = isSelfAv,
                        exemptLocalIds = exemptLocalIds,
                        priorVisibleLocalIds = priorVisibleLocalIds,
                    )
                ) {
                    culled++
                    continue
                }
                val tier = WorldRenderOptimization.avatarStreamingPriorityTier(
                    isAvatar = false,
                    isSelfAvatar = false,
                    isBodyAttachment = true,
                    isSelfAttachment = isSelfAv,
                    distSq = d2,
                )
                candidates += SceneDrawCandidate(
                    obj = attObj,
                    pos = wt.first,
                    rot = wt.second,
                    distSq = d2,
                    priorityTier = tier,
                    ownerAvatar = av,
                    attachRoot = attachRoot,
                )
            }
        }

        // Pass 2: spatial octree query over world prims/meshes/sculpts (O(log N + visible)).
        val visibleWorld = ArrayList<SimObject>(512)
        scene.queryVisibleWorldObjects(
            camX = camX,
            camY = camY,
            camZ = camZ,
            maxDistanceMeters = drawDistanceMeters,
            culler = culler,
            outObjects = visibleWorld,
            onCulled = { count -> culled += count },
        )
        for (o in visibleWorld) {
            if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(o, scene, derenderedIds, selfAvatarId)) continue
            if (o.localId in waterHiddenLocalIds) continue
            val wt = scene.worldTransform(o) ?: continue
            val isMeshObj = o.sculpt?.kind == SculptKind.MESH
            val animeshRoot = scene.animeshRoot(o)
            val useAnimeshRootBounds = animeshRoot != null && (animeshRoot.localId == o.localId || isMeshObj)
            val cullWt = if (useAnimeshRootBounds && animeshRoot.localId != o.localId) {
                scene.worldTransform(animeshRoot) ?: wt
            } else {
                wt
            }
            val dx = cullWt.first.x - camX
            val dy = cullWt.first.y - camY
            val dz = cullWt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            val radius = if (useAnimeshRootBounds) {
                scene.spatialBoundingRadius(o, animeshRoot)
            } else {
                worldObjectRadius(o)
            }
            val reach = drawDistanceMeters + radius
            if (d2 > reach * reach) continue
            val isSculptObj = o.sculpt?.kind == SculptKind.SCULPT
            val isPrimObj = !isMeshObj && !isSculptObj
            if (!filter.shouldDrawObject(
                    localId = o.localId,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = false,
                    isSelfAttachment = false,
                    isMesh = isMeshObj,
                    isSculpt = isSculptObj,
                    isPrim = isPrimObj,
                    isMouselook = isMouselook,
                    isReflectionProbe = o.isReflectionProbe && o.reflectionProbe?.isMirror != true,
                )
            ) {
                continue
            }
            if (sizeCull.enabled &&
                !o.isAnimesh &&
                animeshRoot == null &&
                sizeCull.shouldCull(
                    obj = o,
                    radius = rawBoundingRadius(o),
                    d2 = d2,
                    isIsolated = false,
                    isSelfAttachment = false,
                    exemptLocalIds = exemptLocalIds,
                    priorVisibleLocalIds = priorVisibleLocalIds,
                )
            ) {
                culled++
                continue
            }
            candidates += SceneDrawCandidate(o, wt.first, wt.second, d2, priorityTier = 2)
        }

        candidates.sortWith(compareBy<SceneDrawCandidate> { it.priorityTier }.thenBy { it.distSq })
        return SceneCullingResult(
            candidates = candidates,
            avatarsCount = avatars,
            attachmentsCount = attachments,
            culledCount = culled,
            culledAvatarIds = culledAvatarIds,
        )
    }
}

/**
 * Shared local-light candidate scorer and capper used by both Filament (`WorldRenderer.syncLights`)
 * and OpenGL ES (`GlesWorldRenderer.syncLights`).
 *
 * Scores lights by effective reach relative to camera distance (`distanceSq - radius²` bias plus
 * intensity weighting) so nearby bright lights win deterministically when a dense region exposes
 * dozens of light-bearing prims.
 */
object LocalLightBudgeter {
    const val DEFAULT_FILAMENT_MAX_LOCAL_LIGHTS = 24
    const val DEFAULT_GLES_MAX_LOCAL_LIGHTS = 8
    private const val INSERTION_SORT_THRESHOLD = 16

    /**
     * Reusable primitive scratch buffers for [selectTopLightsInto] to avoid per-frame `Pair`
     * boxing and intermediate list allocations on the render thread.
     */
    class Scratch(initialCapacity: Int = DEFAULT_FILAMENT_MAX_LOCAL_LIGHTS) {
        private val cap = initialCapacity.coerceAtLeast(8)
        internal var scores = FloatArray(cap)
        internal var ids = LongArray(cap)
        internal var candidateIndices = IntArray(cap)
        internal var order = IntArray(cap)
        internal var mergeTmp = IntArray(cap)

        internal fun ensureCapacity(required: Int) {
            if (required <= scores.size) return
            var next = scores.size.coerceAtLeast(8)
            while (next < required) next = next shl 1
            scores = FloatArray(next)
            ids = LongArray(next)
            candidateIndices = IntArray(next)
            order = IntArray(next)
            mergeTmp = IntArray(next)
        }
    }

    /**
     * Select up to [maxLights] highest-priority lights within [maxRangeMeters] of [cameraPos].
     * Preserves deterministic ordering (best-scored first, tie-broken by [idOf]).
     */
    fun <T> selectTopLights(
        candidates: List<T>,
        cameraPos: Vec3,
        maxLights: Int,
        maxRangeMeters: Float,
        idOf: (T) -> Long,
        posOf: (T) -> Vec3,
        radiusOf: (T) -> Float,
        intensityOf: (T) -> Float,
    ): List<T> {
        if (candidates.isEmpty() || maxLights <= 0) return emptyList()
        val out = ArrayList<T>(minOf(candidates.size, maxLights))
        selectTopLightsInto(
            candidates = candidates,
            cameraPos = cameraPos,
            maxLights = maxLights,
            maxRangeMeters = maxRangeMeters,
            out = out,
            scratch = Scratch(candidates.size),
            idOf = idOf,
            posOf = posOf,
            radiusOf = radiusOf,
            intensityOf = intensityOf,
        )
        return out
    }

    /**
     * Scratch-buffer variant of [selectTopLights] that clears and populates [out] without
     * allocating `Pair<Float, T>` wrappers or intermediate lists.
     */
    fun <T> selectTopLightsInto(
        candidates: List<T>,
        cameraPos: Vec3,
        maxLights: Int,
        maxRangeMeters: Float,
        out: MutableList<T>,
        scratch: Scratch,
        idOf: (T) -> Long,
        posOf: (T) -> Vec3,
        radiusOf: (T) -> Float,
        intensityOf: (T) -> Float,
    ) {
        out.clear()
        if (candidates.isEmpty() || maxLights <= 0) return
        scratch.ensureCapacity(candidates.size)
        val scores = scratch.scores
        val ids = scratch.ids
        val candidateIndices = scratch.candidateIndices
        val order = scratch.order
        var count = 0
        for (i in 0 until candidates.size) {
            val c = candidates[i]
            val radius = radiusOf(c)
            val intensity = intensityOf(c)
            if (radius <= 0.05f || intensity <= 0.001f) continue
            val p = posOf(c)
            val dx = p.x - cameraPos.x
            val dy = p.y - cameraPos.y
            val dz = p.z - cameraPos.z
            val distSq = dx * dx + dy * dy + dz * dz
            val reach = maxRangeMeters + radius
            if (distSq > reach * reach) continue
            // Lower score = higher priority: reward closer lights, larger radius, and higher intensity.
            val effectiveDistSq = (distSq - radius * radius * 0.5f).coerceAtLeast(0f)
            val score = effectiveDistSq / intensity.coerceAtLeast(0.1f)
            scores[count] = score
            ids[count] = idOf(c)
            candidateIndices[count] = i
            order[count] = count
            count++
        }
        if (count == 0) return
        if (count > 1) {
            mergeSortOrder(order, scratch.mergeTmp, scores, ids, 0, count)
        }
        val limit = minOf(count, maxLights)
        for (i in 0 until limit) {
            out += candidates[candidateIndices[order[i]]]
        }
    }

    private fun compareEntries(a: Int, b: Int, scores: FloatArray, ids: LongArray): Int {
        val cmp = scores[a].compareTo(scores[b])
        return if (cmp != 0) cmp else ids[a].compareTo(ids[b])
    }

    private fun mergeSortOrder(
        order: IntArray,
        tmp: IntArray,
        scores: FloatArray,
        ids: LongArray,
        fromIndex: Int,
        toIndex: Int,
    ) {
        val len = toIndex - fromIndex
        if (len <= INSERTION_SORT_THRESHOLD) {
            for (i in (fromIndex + 1) until toIndex) {
                val key = order[i]
                var j = i - 1
                while (j >= fromIndex && compareEntries(order[j], key, scores, ids) > 0) {
                    order[j + 1] = order[j]
                    j--
                }
                order[j + 1] = key
            }
            return
        }
        val mid = (fromIndex + toIndex) ushr 1
        mergeSortOrder(order, tmp, scores, ids, fromIndex, mid)
        mergeSortOrder(order, tmp, scores, ids, mid, toIndex)
        if (compareEntries(order[mid - 1], order[mid], scores, ids) <= 0) return
        var i = fromIndex
        var j = mid
        var k = fromIndex
        while (i < mid && j < toIndex) {
            if (compareEntries(order[i], order[j], scores, ids) <= 0) {
                tmp[k++] = order[i++]
            } else {
                tmp[k++] = order[j++]
            }
        }
        while (i < mid) tmp[k++] = order[i++]
        while (j < toIndex) tmp[k++] = order[j++]
        tmp.copyInto(order, destinationOffset = fromIndex, startIndex = fromIndex, endIndex = fromIndex + len)
    }
}
