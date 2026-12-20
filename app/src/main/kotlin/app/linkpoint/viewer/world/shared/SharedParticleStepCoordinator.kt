package app.linkpoint.viewer.world.shared

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.GriefGuardCoordinator
import app.linkpoint.core.scene.ParticleEmitter
import app.linkpoint.core.scene.ParticleParams
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.WorldRenderOptimization
import java.util.UUID

/**
 * Output of a single CPU particle stepping and budgeting pass produced by
 * [SharedParticleStepCoordinator] for both Filament and OpenGL ES backends.
 */
data class ParticleStepResult(
    val groups: Map<Pair<UUID, Boolean>, List<ParticleSprite>>,
    val totalSprites: Int,
)

/**
 * Shared, backend-agnostic CPU particle coordinator used identically by both Linkpoint's
 * Filament renderer (`WorldRenderer`) and OpenGL ES renderer (`GlesWorldRenderer`).
 *
 * Owns per-object [ParticleEmitter] caching, distance-scaled stepping cadence, visibility and
 * blacklist filtering, attachment transform resolution, frustum culling, sprite budgeting, and
 * disabled-state emitter pruning while leaving GPU batch updates inside each backend.
 */
class SharedParticleStepCoordinator(
    private val emitterFactory: (ParticleParams) -> ParticleEmitter = { ParticleEmitter(it) },
) {
    private class CachedEmitter(
        val paramsHash: Int,
        val params: ParticleParams,
        val emitter: ParticleEmitter,
    )

    private val emitters = HashMap<Long, CachedEmitter>()
    private val seen = HashSet<Long>()
    private var particleStepCounter = 0L

    /** Number of live cached [ParticleEmitter] instances currently retained. */
    val activeEmitterCount: Int get() = emitters.size

    /**
     * Filter, step, and budget all scene particle emitters for the current frame.
     *
     * Sprites are grouped by `(textureId, emissive)` into [outGroups] (cleared at the start of
     * every call). Cached emitters not seen during the pass — including when particles are
     * disabled or [maxParticles] is `<= 0` — are always pruned.
     */
    fun step(
        dt: Float,
        scene: SceneStore,
        camX: Float,
        camY: Float,
        camZ: Float,
        drawDistanceMeters: Float,
        filter: RenderDebugFilter,
        isMouselook: Boolean,
        maxParticles: Int,
        particleStepDivisor: Int,
        frustumCuller: FrustumCuller?,
        assetBlacklist: AssetBlacklistSnapshot = AssetBlacklistSnapshot.EMPTY,
        ownLocalId: Long? = null,
        selfUuid: UUID? = null,
        isJellyDolled: (Long) -> Boolean = { false },
        attachmentWorldTransform: (
            ownerAvatar: SimObject,
            avatarPos: Vec3,
            avatarRot: Quat,
            attachRoot: SimObject,
            obj: SimObject,
        ) -> Pair<Vec3, Quat>? = { _, _, _, _, _ -> null },
        outGroups: MutableMap<Pair<UUID, Boolean>, ArrayList<ParticleSprite>> = HashMap(),
        onSpritesEmitted: ((textureId: UUID, distSq: Float) -> Unit)? = null,
        griefGuard: GriefGuardCoordinator? = null,
    ): ParticleStepResult {
        outGroups.clear()
        seen.clear()
        val maxParticleDist = minOf(PARTICLE_DISTANCE, drawDistanceMeters)
        val isolatedId = filter.isolatedLocalId
        val divisor = particleStepDivisor.coerceAtLeast(1)
        particleStepCounter++
        var totalBudgeted = 0
        val derenderedIds = assetBlacklist.objectAndAvatarIds
        val blacklistedTexIds = assetBlacklist.textureIds

        if ((filter.showParticles || isolatedId != null) && maxParticles > 0) {
            for (o in scene.particleObjects()) {
                val p = o.particles ?: continue
                if (AvatarTextureSlots.isInvisibleTexture(p.textureId)) continue
                if (blacklistedTexIds.isNotEmpty() && p.textureId in blacklistedTexIds) continue
                if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(o, scene, derenderedIds, selfUuid)) continue
                if (griefGuard != null && o.fullId != selfUuid && griefGuard.isQuarantined(o.fullId)) continue

                val attachRoot = if (!o.isAvatar) scene.attachmentRoot(o) else null
                if (attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint)) continue

                val ownerAvatar = if (attachRoot != null) {
                    scene.get(attachRoot.parentId)?.takeIf { it.isAvatar } ?: continue
                } else {
                    null
                }
                val isSelfAtt = ownerAvatar != null &&
                    (ownerAvatar.localId == ownLocalId || (selfUuid != null && ownerAvatar.fullId == selfUuid))
                val ownerJellyDolled = ownerAvatar != null && isJellyDolled(ownerAvatar.localId)

                val wt = if (attachRoot != null && ownerAvatar != null) {
                    val avWt = scene.worldTransform(ownerAvatar) ?: continue
                    attachmentWorldTransform(ownerAvatar, avWt.first, avWt.second, attachRoot, o) ?: avWt
                } else {
                    scene.worldTransform(o) ?: continue
                }

                val dx = wt.first.x - camX
                val dy = wt.first.y - camY
                val dz = wt.first.z - camZ
                val d2 = dx * dx + dy * dy + dz * dz
                val isMeshObj = o.sculpt?.kind == SculptKind.MESH
                val isSculptObj = o.sculpt?.kind == SculptKind.SCULPT
                val isPrimObj = !o.isAvatar && o.sculpt == null

                if (!WorldRenderOptimization.shouldEmitParticles(
                        localId = o.localId,
                        filter = filter,
                        isAttachment = attachRoot != null,
                        isSelfAttachment = isSelfAtt,
                        isMesh = isMeshObj,
                        isSculpt = isSculptObj,
                        isPrim = isPrimObj,
                        isMouselook = isMouselook,
                        ownerJellyDolled = ownerJellyDolled,
                        distSq = d2,
                        maxDistanceMeters = maxParticleDist,
                        attachmentPoint = attachRoot?.attachmentPoint ?: 0,
                    )
                ) {
                    continue
                }

                if (isolatedId != o.localId &&
                    !isSelfAtt &&
                    frustumCuller != null &&
                    d2 > NEAR_FRUSTUM_GUARD_DIST_SQ &&
                    !frustumCuller.intersectsSphere(
                        wt.first,
                        SharedWorldPickingSupport.meshRadius(o).coerceAtLeast(MIN_FRUSTUM_RADIUS),
                    )
                ) {
                    continue
                }

                seen += o.localId
                val key = p.hashCode()
                var cached = emitters[o.localId]
                if (cached == null || cached.paramsHash != key || cached.params != p) {
                    cached = CachedEmitter(key, p, emitterFactory(p))
                    emitters[o.localId] = cached
                }

                if (divisor <= 1 || d2 <= FAR_STEP_DIVISOR_DIST_SQ || (particleStepCounter + o.localId) % divisor == 0L) {
                    val effectiveDt = if (divisor > 1 && d2 > FAR_STEP_DIVISOR_DIST_SQ) dt * divisor else dt
                    cached.emitter.step(effectiveDt, wt.first, wt.second)
                }

                if (totalBudgeted >= maxParticles) continue
                val sprites = cached.emitter.sprites()
                if (sprites.isEmpty()) continue

                if (griefGuard != null && !isSelfAtt && o.fullId != selfUuid) {
                    val incident = griefGuard.recordParticleEmission(
                        objectId = o.fullId,
                        ownerId = ownerAvatar?.fullId ?: o.ownerId,
                        spriteCount = sprites.size,
                        maxParticles = maxParticles,
                        objectName = o.text?.lineSequence()?.firstOrNull()?.trim(),
                        position = wt.first,
                        isSelfAttachment = false,
                    )
                    if (incident != null) {
                        val _ = seen.remove(o.localId)
                        continue
                    }
                }

                val remaining = maxParticles - totalBudgeted
                val batch = outGroups.getOrPut(p.textureId to p.emissive) {
                    ArrayList(minOf(sprites.size, remaining))
                }
                if (sprites.size <= remaining) {
                    batch += sprites
                    totalBudgeted += sprites.size
                } else {
                    for (idx in 0 until remaining) batch += sprites[idx]
                    totalBudgeted += remaining
                }
                onSpritesEmitted?.invoke(p.textureId, d2)
            }
        }

        emitters.keys.retainAll(seen)
        seen.clear()
        return ParticleStepResult(groups = outGroups, totalSprites = totalBudgeted)
    }

    /** Clear all cached [ParticleEmitter] state when a renderer tears down its resources. */
    fun clear() {
        emitters.clear()
        seen.clear()
        particleStepCounter = 0L
    }

    companion object {
        const val PARTICLE_DISTANCE = 96f
        const val NEAR_FRUSTUM_GUARD_DIST_SQ = 64f
        const val FAR_STEP_DIVISOR_DIST_SQ = 256f
        const val MIN_FRUSTUM_RADIUS = 2f
    }
}
