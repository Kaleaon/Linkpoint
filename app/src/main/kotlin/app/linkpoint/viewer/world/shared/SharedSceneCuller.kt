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
            val dx = wt.first.x - camX
            val dy = wt.first.y - camY
            val dz = wt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            val radius = worldObjectRadius(o)
            val reach = drawDistanceMeters + radius
            if (!isIsolated && d2 > reach * reach) continue
            if (!isIsolated && culler != null && d2 > NEAR_GUARD_DIST_SQ && !culler.intersectsSphere(wt.first, radius)) {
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
                !isSizeCullExemptWorldAnimesh(o, scene) &&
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
            for (attObj in bodyAtts) {
                if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(attObj, scene, derenderedIds, selfAvatarId)) continue
                if (attObj.localId in waterHiddenLocalIds) continue
                attachments++
                if (jelly) continue
                val attachRoot = scene.attachmentRoot(attObj) ?: continue
                val isMeshObj = attObj.sculpt?.kind == SculptKind.MESH
                val isSculptObj = attObj.sculpt?.kind == SculptKind.SCULPT
                val isPrimObj = !isMeshObj && !isSculptObj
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
            val dx = wt.first.x - camX
            val dy = wt.first.y - camY
            val dz = wt.first.z - camZ
            val d2 = dx * dx + dy * dy + dz * dz
            val radius = worldObjectRadius(o)
            val reach = drawDistanceMeters + radius
            if (d2 > reach * reach) continue
            val isMeshObj = o.sculpt?.kind == SculptKind.MESH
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
                !isSizeCullExemptWorldAnimesh(o, scene) &&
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
        val scored = ArrayList<Pair<Float, T>>(candidates.size)
        for (c in candidates) {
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
            scored += score to c
        }
        if (scored.size <= maxLights) {
            scored.sortWith(compareBy<Pair<Float, T>> { it.first }.thenBy { idOf(it.second) })
            return scored.map { it.second }
        }
        scored.sortWith(compareBy<Pair<Float, T>> { it.first }.thenBy { idOf(it.second) })
        return scored.take(maxLights).map { it.second }
    }
}
