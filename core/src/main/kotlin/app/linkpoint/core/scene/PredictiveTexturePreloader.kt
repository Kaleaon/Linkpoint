package app.linkpoint.core.scene

import app.linkpoint.core.image.TextureFetcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Semantic color-space usage hint for a predictive texture preload request. */
enum class PredictiveTextureUsage {
    /** Color texture sampled in sRGB on lit surfaces (diffuse faces, baked avatar slots, base color, emissive). */
    SRGB_COLOR,

    /** Non-color linear data map (normal, metallic-roughness / occlusion). */
    LINEAR_DATA,
}

/**
 * Backend-agnostic texture usage hint bitmask attached to [PredictiveTextureRequest].
 *
 * Keeps `:core` decoupled from renderer-specific color space enums while preserving whether
 * a prefetched texture will be sampled as sRGB color, linear color (e.g. fullbright), or
 * linear non-color data (e.g. PBR normal / metallic-roughness maps where RGB565 quantization
 * must be disabled).
 */
@JvmInline
value class PredictiveTextureUsageHint(
    val bits: Int,
) {
    /** True when at least one role samples this texture in sRGB color space. */
    val wantsSrgb: Boolean get() = (bits and BIT_SRGB_COLOR) != 0

    /** True when at least one role samples this texture in linear space (color or data). */
    val wantsLinear: Boolean get() = (bits and (BIT_LINEAR_COLOR or BIT_LINEAR_DATA)) != 0

    /** True when compact RGB565 quantization is permitted (false whenever any linear data slot is present). */
    val allowCompactRgb565: Boolean get() = (bits and BIT_LINEAR_DATA) == 0

    /** True when compact RGB565 quantization is permitted for the linear variant. */
    val allowCompactRgb565ForLinear: Boolean get() = (bits and BIT_LINEAR_DATA) == 0

    /** Merge two hints without dropping either color space or relaxing a disabled RGB565 restriction. */
    fun merge(other: PredictiveTextureUsageHint): PredictiveTextureUsageHint = PredictiveTextureUsageHint(bits or other.bits)

    /** Map this bitmask hint to the coarse [PredictiveTextureUsage] enum for single-usage callers. */
    fun toUsage(): PredictiveTextureUsage = if (wantsSrgb) PredictiveTextureUsage.SRGB_COLOR else PredictiveTextureUsage.LINEAR_DATA

    companion object {
        private const val BIT_SRGB_COLOR = 1 shl 0
        private const val BIT_LINEAR_COLOR = 1 shl 1
        private const val BIT_LINEAR_DATA = 1 shl 2

        /** Lit prim face, baked avatar, PBR base-color, or PBR emissive (sRGB, RGB565 allowed). */
        val SRGB_COLOR = PredictiveTextureUsageHint(BIT_SRGB_COLOR)

        /** Fullbright prim face (linear color, RGB565 allowed). */
        val LINEAR_COLOR = PredictiveTextureUsageHint(BIT_LINEAR_COLOR)

        /** PBR normal or metallic-roughness data map (linear data, compact RGB565 disabled). */
        val LINEAR_DATA = PredictiveTextureUsageHint(BIT_LINEAR_DATA)

        fun fromUsage(usage: PredictiveTextureUsage): PredictiveTextureUsageHint = when (usage) {
            PredictiveTextureUsage.SRGB_COLOR -> SRGB_COLOR
            PredictiveTextureUsage.LINEAR_DATA -> LINEAR_DATA
        }
    }
}

/** One predictive low-resolution mipmap preload decision produced by [PredictiveTexturePreloader]. */
data class PredictiveTextureRequest(
    val textureId: UUID,
    val targetMaxDimension: Int,
    val priorityScore: Float,
    val isAvatarAsset: Boolean,
    val inOuterFrustumZone: Boolean,
    val usageHint: PredictiveTextureUsageHint = PredictiveTextureUsageHint.SRGB_COLOR,
    val usage: PredictiveTextureUsage = usageHint.toUsage(),
)

/** Live diagnostics emitted by [PredictiveTexturePreloader] for Settings UI and world HUD. */
data class PredictivePreloadTelemetry(
    val enabled: Boolean = true,
    val outerZoneObjects: Int = 0,
    val queuedThisPass: Int = 0,
    val totalMipsQueued: Long = 0L,
    val totalMipsDecoded: Long = 0L,
    val totalMipsUpgraded: Long = 0L,
    val lastPassTimestampMs: Long = 0L,
)

/**
 * Predictive texture preloading engine that discovers objects & avatars in the player's
 * immediate outer frustum (expanded peripheral cone + camera velocity/pan look-ahead +
 * close-range 360° proximity halo) and preloads lower-resolution JPEG 2000 mipmaps
 * (32px–128px) BEFORE those objects fully enter the active viewport.
 *
 * When an object subsequently swings into the viewport, its preview mipmap is already decoded
 * and ready for instant textured display while full-resolution promotion completes seamlessly
 * from cached J2K bytes with zero duplicate HTTP downloads.
 */
class PredictiveTexturePreloader(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
) {
    private val _telemetry = MutableStateFlow(PredictivePreloadTelemetry())
    val telemetry: StateFlow<PredictivePreloadTelemetry> = _telemetry.asStateFlow()

    private val stateLock = Any()

    @Volatile var enabled: Boolean = true
        set(value) {
            field = value
            synchronized(stateLock) {
                _telemetry.value = _telemetry.value.copy(enabled = value)
            }
        }

    private var lastPassMs: Long = 0L
    private var prevEye: Vec3? = null
    private var prevForward: Vec3? = null
    private var prevPoseMs: Long = 0L
    private var totalMipsQueued: Long = 0L

    /** Number of world objects returned by SpatialOctree queries in the last [planPreloads] pass. */
    @Volatile internal var lastEvaluatedWorldCandidates: Int = 0
        private set

    /**
     * Run a throttled predictive preload pass from the 3D render/sync loop or background worker.
     * Returns the list of newly queued predictive mipmap requests (empty when throttled or disabled).
     */
    fun tick(
        pose: CameraPose,
        aspect: Float,
        viewportFovDegrees: Float,
        drawDistanceMeters: Float,
        scene: SceneStore,
        selfId: UUID?,
        nowMs: Long,
        peekMaterial: (UUID) -> GltfMaterial? = { null },
        isTextureAlreadyReadyOrQueued: (UUID) -> Boolean = { false },
        isTextureAlreadyReadyOrQueuedForUsage: ((UUID, PredictiveTextureUsage) -> Boolean)? = null,
        requestMip: (UUID, Int) -> Boolean = { _, _ -> false },
        requestMipWithHint: ((PredictiveTextureRequest) -> Boolean)? = null,
        decodedMipsCount: () -> Long = { 0L },
        upgradedMipsCount: () -> Long = { 0L },
        batterySaver: Boolean = false,
        maxRequestsPerPass: Int =
            if (batterySaver) BATTERY_SAVER_MAX_REQUESTS_PER_PASS else DEFAULT_MAX_REQUESTS_PER_PASS,
    ): List<PredictiveTextureRequest> {
        if (!enabled) {
            val decoded = decodedMipsCount()
            val upgraded = upgradedMipsCount()
            synchronized(stateLock) {
                _telemetry.value =
                    _telemetry.value.copy(
                        enabled = false,
                        queuedThisPass = 0,
                        totalMipsDecoded = decoded,
                        totalMipsUpgraded = upgraded,
                    )
            }
            return emptyList()
        }

        val motion =
            synchronized(stateLock) {
                val m = updateCameraMotionLocked(pose, nowMs)
                val significantMove = m.speedMetersPerSec >= 1.5f || m.angularTurnDot < 0.992f
                val effectiveInterval = if (significantMove) minIntervalMs / 2L else minIntervalMs
                if (lastPassMs != 0L && nowMs - lastPassMs < effectiveInterval) {
                    return emptyList()
                }
                lastPassMs = nowMs
                m
            }

        val (outerCount, plan) =
            planPreloads(
                pose = pose,
                aspect = aspect,
                viewportFovDegrees = viewportFovDegrees,
                drawDistanceMeters = drawDistanceMeters,
                scene = scene,
                selfId = selfId,
                motion = motion,
                peekMaterial = peekMaterial,
                isTextureAlreadyReadyOrQueued = isTextureAlreadyReadyOrQueued,
                isTextureAlreadyReadyOrQueuedForUsage = isTextureAlreadyReadyOrQueuedForUsage,
                batterySaver = batterySaver,
                maxRequests = maxRequestsPerPass,
            )

        val queued = ArrayList<PredictiveTextureRequest>(plan.size)
        for (req in plan) {
            val accepted = requestMipWithHint?.invoke(req) ?: requestMip(req.textureId, req.targetMaxDimension)
            if (accepted) {
                queued += req
            }
        }

        val decoded = decodedMipsCount()
        val upgraded = upgradedMipsCount()
        synchronized(stateLock) {
            totalMipsQueued += queued.size
            val prev = _telemetry.value
            val currentEnabled = enabled
            if (prev.enabled != currentEnabled ||
                prev.outerZoneObjects != outerCount ||
                prev.queuedThisPass != queued.size ||
                prev.totalMipsQueued != totalMipsQueued ||
                prev.totalMipsDecoded != decoded ||
                prev.totalMipsUpgraded != upgraded
            ) {
                _telemetry.value =
                    PredictivePreloadTelemetry(
                        enabled = currentEnabled,
                        outerZoneObjects = outerCount,
                        queuedThisPass = queued.size,
                        totalMipsQueued = totalMipsQueued,
                        totalMipsDecoded = decoded,
                        totalMipsUpgraded = upgraded,
                        lastPassTimestampMs = nowMs,
                    )
            }
        }
        return queued
    }

    /** Reset motion history (e.g., on region change or teleport). */
    fun resetMotion() {
        synchronized(stateLock) {
            prevEye = null
            prevForward = null
            prevPoseMs = 0L
            lastPassMs = 0L
        }
    }

    internal data class CameraMotion(
        val forward: Vec3,
        val velocity: Vec3,
        val turnDirection: Vec3,
        val speedMetersPerSec: Float,
        val angularTurnDot: Float,
    )

    private fun updateCameraMotionLocked(
        pose: CameraPose,
        nowMs: Long,
    ): CameraMotion {
        val fwd = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val pe = prevEye
        val pf = prevForward
        val dtSec = if (prevPoseMs > 0L) ((nowMs - prevPoseMs) / 1000f).coerceIn(0.016f, 2.0f) else 0f

        var vel = Vec3.ZERO
        var speed = 0f
        var turnDir = Vec3.ZERO
        var turnDot = 1f

        if (pe != null && pf != null && dtSec > 0f) {
            val dx = pose.eye.x - pe.x
            val dy = pose.eye.y - pe.y
            val dz = pose.eye.z - pe.z
            val distMoved = sqrt(dx * dx + dy * dy + dz * dz)
            // Ignore sudden teleports (> 30m jump in a single interval).
            if (distMoved <= 30f) {
                val rawSpeed = (distMoved / dtSec).coerceAtMost(MAX_PREDICTED_SPEED_MPS)
                if (distMoved > 1e-4f) {
                    val inv = rawSpeed / distMoved
                    vel = Vec3(dx * inv, dy * inv, dz * inv)
                    speed = rawSpeed
                }
            }
            turnDot = (fwd.x * pf.x + fwd.y * pf.y + fwd.z * pf.z).coerceIn(-1f, 1f)
            val tx = fwd.x - pf.x
            val ty = fwd.y - pf.y
            val tz = fwd.z - pf.z
            val tLen = sqrt(tx * tx + ty * ty + tz * tz)
            if (tLen > 0.005f) {
                turnDir = Vec3(tx / tLen, ty / tLen, tz / tLen)
            }
        }

        prevEye = pose.eye
        prevForward = fwd
        prevPoseMs = nowMs
        return CameraMotion(fwd, vel, turnDir, speed, turnDot)
    }

    /**
     * Pure, deterministic planner evaluating every scene object against the viewport frustum,
     * expanded peripheral predictive frustum, motion/turn look-ahead frustum, and near halo.
     *
     * Returns `(outerZoneObjectCount, prioritizedTextureRequests)`.
     */
    internal fun planPreloads(
        pose: CameraPose,
        aspect: Float,
        viewportFovDegrees: Float,
        drawDistanceMeters: Float,
        scene: SceneStore,
        selfId: UUID?,
        motion: CameraMotion =
            CameraMotion(
                forward = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f)),
                velocity = Vec3.ZERO,
                turnDirection = Vec3.ZERO,
                speedMetersPerSec = 0f,
                angularTurnDot = 1f,
            ),
        peekMaterial: (UUID) -> GltfMaterial? = { null },
        isTextureAlreadyReadyOrQueued: (UUID) -> Boolean = { false },
        isTextureAlreadyReadyOrQueuedForUsage: ((UUID, PredictiveTextureUsage) -> Boolean)? = null,
        batterySaver: Boolean = false,
        maxRequests: Int = DEFAULT_MAX_REQUESTS_PER_PASS,
    ): Pair<Int, List<PredictiveTextureRequest>> {
        if (scene.size == 0 || maxRequests <= 0) return 0 to emptyList()

        val safeAspect = aspect.coerceAtLeast(0.2f)
        val clampedDraw = drawDistanceMeters.coerceAtLeast(16f)
        val outerFar =
            if (batterySaver) {
                minOf(clampedDraw * 1.08f, clampedDraw + 16f)
            } else {
                minOf(clampedDraw * OUTER_RANGE_MULTIPLIER, clampedDraw + OUTER_RANGE_EXTRA_METERS)
            }
        val outerFarSq = outerFar * outerFar
        val nearHaloRadius = if (batterySaver) BATTERY_SAVER_NEAR_HALO_METERS else NEAR_HALO_RADIUS_METERS
        val nearHaloSq = nearHaloRadius * nearHaloRadius

        val viewportFrustum =
            FrustumCuller.fromCamera(
                pose = pose.copy(fovYDegrees = viewportFovDegrees.coerceIn(20f, 120f)),
                aspect = safeAspect,
                near = 0.1f,
                far = clampedDraw,
            )

        // Expanded peripheral frustum: widens FOV margin and pulls origin slightly back so objects
        // sitting just beyond the left/right/top/bottom edges of the screen are captured early.
        val outerFovMargin = if (batterySaver) 18f else OUTER_FOV_MARGIN_DEGREES
        val pulledBackEye =
            Vec3(
                pose.eye.x - motion.forward.x * PERIPHERAL_PULLBACK_METERS,
                pose.eye.y - motion.forward.y * PERIPHERAL_PULLBACK_METERS,
                pose.eye.z - motion.forward.z * PERIPHERAL_PULLBACK_METERS,
            )
        val outerFrustum =
            FrustumCuller.fromCamera(
                pose =
                pose.copy(
                    eye = pulledBackEye,
                    center = pulledBackEye + motion.forward,
                    fovYDegrees = (viewportFovDegrees + outerFovMargin).coerceAtMost(142f),
                ),
                aspect = safeAspect,
                near = 0.1f,
                far = outerFar + PERIPHERAL_PULLBACK_METERS,
            )

        // Motion / angular pan look-ahead frustum projecting where the camera is heading in ~0.65s.
        val hasMotion = motion.speedMetersPerSec >= 0.4f || motion.angularTurnDot < 0.997f
        val lookAheadFrustum =
            if (hasMotion) {
                val leadEye =
                    Vec3(
                        pose.eye.x + motion.velocity.x * LOOKAHEAD_SECONDS,
                        pose.eye.y + motion.velocity.y * LOOKAHEAD_SECONDS,
                        pose.eye.z + motion.velocity.z * LOOKAHEAD_SECONDS,
                    )
                val leadFwd =
                    Vec3(
                        motion.forward.x + motion.turnDirection.x * 0.45f,
                        motion.forward.y + motion.turnDirection.y * 0.45f,
                        motion.forward.z + motion.turnDirection.z * 0.45f,
                    ).normalized(1e-6f, Vec3(1f, 0f, 0f))
                FrustumCuller.fromCamera(
                    pose =
                    pose.copy(
                        eye = leadEye,
                        center = leadEye + leadFwd,
                        fovYDegrees = (viewportFovDegrees + 18f).coerceAtMost(135f),
                    ),
                    aspect = safeAspect,
                    near = 0.1f,
                    far = outerFar,
                )
            } else {
                null
            }

        val bestByTexture = HashMap<UUID, PredictiveTextureRequest>(maxRequests * 4)
        var outerZoneObjects = 0
        // Maintain a lightweight upper-bound cutoff score once >= maxRequests textures are queued
        // so distant MIN_PRELOAD_MIP_DIM objects cannot waste HashMap/sort work.
        var topKFilled = false
        var cutoffScore = Float.POSITIVE_INFINITY
        val topScores = FloatArray(maxRequests)
        var topScoresSize = 0

        fun updateCutoff(score: Float) {
            if (topScoresSize < maxRequests) {
                topScores[topScoresSize++] = score
                if (topScoresSize == maxRequests) {
                    var maxVal = topScores[0]
                    for (i in 1 until maxRequests) {
                        if (topScores[i] > maxVal) maxVal = topScores[i]
                    }
                    cutoffScore = maxVal
                    topKFilled = true
                }
            } else if (score < cutoffScore) {
                // Replace one slot holding cutoffScore and recompute max.
                var replaced = false
                var maxVal = Float.NEGATIVE_INFINITY
                for (i in 0 until maxRequests) {
                    if (!replaced && topScores[i] == cutoffScore) {
                        topScores[i] = score
                        replaced = true
                    }
                    if (topScores[i] > maxVal) maxVal = topScores[i]
                }
                cutoffScore = maxVal
            }
        }

        fun considerTexture(
            texId: UUID?,
            targetDim: Int,
            score: Float,
            isAvatar: Boolean,
            inOuterZone: Boolean,
            usageHint: PredictiveTextureUsageHint,
        ) {
            if (texId == null ||
                texId == FaceAppearance.NULL_ID ||
                texId == FaceAppearance.BLANK_ID ||
                AvatarTextureSlots.isInvisibleTexture(texId) ||
                texId == AvatarTextureSlots.IMG_DEFAULT_AVATAR ||
                AvatarTextureSlots.isBomSentinel(texId)
            ) {
                return
            }
            val usage = usageHint.toUsage()
            if (isTextureAlreadyReadyOrQueuedForUsage?.invoke(texId, usage) ?: isTextureAlreadyReadyOrQueued(texId)) return
            val existing = bestByTexture[texId]
            if (existing == null) {
                if (topKFilled && score > cutoffScore) return
                bestByTexture[texId] =
                    PredictiveTextureRequest(
                        textureId = texId,
                        targetMaxDimension = targetDim,
                        priorityScore = score,
                        isAvatarAsset = isAvatar,
                        inOuterFrustumZone = inOuterZone,
                        usageHint = usageHint,
                        usage = usage,
                    )
                updateCutoff(score)
            } else {
                val nextScore = minOf(existing.priorityScore, score)
                val nextDim = max(existing.targetMaxDimension, targetDim)
                val nextAv = existing.isAvatarAsset || isAvatar
                val nextOuter = existing.inOuterFrustumZone || inOuterZone
                val nextHint = existing.usageHint.merge(usageHint)
                val nextUsage = if (score < existing.priorityScore) usage else existing.usage
                if (nextScore != existing.priorityScore || nextDim != existing.targetMaxDimension ||
                    nextAv != existing.isAvatarAsset || nextOuter != existing.inOuterFrustumZone ||
                    nextHint != existing.usageHint || nextUsage != existing.usage
                ) {
                    bestByTexture[texId] =
                        existing.copy(
                            targetMaxDimension = nextDim,
                            priorityScore = nextScore,
                            isAvatarAsset = nextAv,
                            inOuterFrustumZone = nextOuter,
                            usageHint = nextHint,
                            usage = nextUsage,
                        )
                }
            }
        }

        // Query indexed avatars and SpatialOctree world candidates without copying the whole scene.
        val avatars = scene.avatars()
        // Query unculled near proximity halo sphere first so octants behind the camera are never pruned.
        val nearHaloWorldObjects = ArrayList<SimObject>(64)
        scene.queryVisibleWorldObjects(
            camX = pose.eye.x,
            camY = pose.eye.y,
            camZ = pose.eye.z,
            maxDistanceMeters = nearHaloRadius,
            culler = null,
            outObjects = nearHaloWorldObjects,
            excludeCuller = viewportFrustum,
        )
        val outerWorldObjects = ArrayList<SimObject>(256)
        scene.queryVisibleWorldObjects(
            camX = pose.eye.x,
            camY = pose.eye.y,
            camZ = pose.eye.z,
            maxDistanceMeters = outerFar,
            culler = outerFrustum,
            outObjects = outerWorldObjects,
            excludeCuller = viewportFrustum,
        )
        val lookAheadWorldObjects =
            if (lookAheadFrustum != null) {
                ArrayList<SimObject>(128).also { out ->
                    scene.queryVisibleWorldObjects(
                        camX = pose.eye.x,
                        camY = pose.eye.y,
                        camZ = pose.eye.z,
                        maxDistanceMeters = outerFar,
                        culler = lookAheadFrustum,
                        outObjects = out,
                        excludeCuller = viewportFrustum,
                    )
                }
            } else {
                null
            }
        lastEvaluatedWorldCandidates =
            nearHaloWorldObjects.size + outerWorldObjects.size + (lookAheadWorldObjects?.size ?: 0)

        // Helper: compute approach bonus (higher when object lies along camera turn or velocity direction).
        val hasVel = motion.speedMetersPerSec >= 0.4f
        val velNorm = if (hasVel) motion.velocity.normalized(1e-6f, Vec3(1f, 0f, 0f)) else Vec3.ZERO
        val hasTurn = motion.angularTurnDot < 0.997f

        fun approachBonus(
            dirX: Float,
            dirY: Float,
            dirZ: Float,
            invDist: Float,
        ): Float {
            if (!hasVel && !hasTurn) return 0f
            val nx = dirX * invDist
            val ny = dirY * invDist
            val nz = dirZ * invDist
            var bonus = 0f
            if (hasVel) {
                val dot = (nx * velNorm.x + ny * velNorm.y + nz * velNorm.z).coerceAtLeast(0f)
                bonus += dot * 18f
            }
            if (hasTurn) {
                val dot =
                    (nx * motion.turnDirection.x + ny * motion.turnDirection.y + nz * motion.turnDirection.z)
                        .coerceAtLeast(
                            0f,
                        )
                bonus += dot * 22f
            }
            return bonus
        }

        // 1. Evaluate avatars + their body attachments (highest visual impact when entering viewport).
        for (avatar in avatars) {
            val pos = if (avatar.parentId == 0L) avatar.position else (scene.worldTransform(avatar)?.first ?: continue)
            val dx = pos.x - pose.eye.x
            val dy = pos.y - pose.eye.y
            val dz = pos.z - pose.eye.z
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > outerFarSq) continue

            val isSelf = selfId != null && avatar.fullId == selfId
            val inViewport = isSelf || viewportFrustum.intersectsSphere(pos, AVATAR_BOUNDS_RADIUS)
            val inPredictive =
                inViewport ||
                    d2 <= nearHaloSq ||
                    outerFrustum.intersectsSphere(pos, AVATAR_BOUNDS_RADIUS) ||
                    (lookAheadFrustum?.intersectsSphere(pos, AVATAR_BOUNDS_RADIUS) == true)
            if (!inPredictive) continue

            val inOuterOnly = !inViewport
            if (inOuterOnly) outerZoneObjects++

            val dist = sqrt(d2)
            val invDist = if (dist > 1e-4f) 1f / dist else 0f
            val targetDim =
                selectTargetMipDimension(
                    distanceMeters = dist,
                    radiusMeters = AVATAR_BOUNDS_RADIUS,
                    isAvatar = true,
                    batterySaver = batterySaver,
                )
            val baseScore =
                when {
                    isSelf -> 0f
                    inOuterOnly -> 10f + dist * 0.6f - approachBonus(dx, dy, dz, invDist)
                    else -> 40f + dist * 0.8f
                }

            val appearance = scene.avatarAppearance(avatar.fullId)
            for (slot in BAKED_SLOTS) {
                val baked = AvatarAppearanceResolver.bakedTextureFor(slot, appearance, avatar.textures)
                considerTexture(
                    baked,
                    targetDim,
                    baseScore,
                    isAvatar = true,
                    inOuterZone = inOuterOnly,
                    usageHint = PredictiveTextureUsageHint.SRGB_COLOR,
                )
            }

            val attachments = scene.bodyAttachmentsOf(avatar.localId)
            for (att in attachments) {
                collectObjectTextures(
                    obj = att,
                    overrides = scene.overridesFor(att.localId),
                    ownerAppearance = appearance,
                    ownerTextures = avatar.textures,
                    peekMaterial = peekMaterial,
                ) { texId, usageHint ->
                    considerTexture(
                        texId,
                        targetDim,
                        baseScore + 2f,
                        isAvatar = true,
                        inOuterZone = inOuterOnly,
                        usageHint = usageHint,
                    )
                }
            }
        }

        // 2. Evaluate indexed world prims & meshes in the immediate predictive frustum / near halo.
        fun evaluateWorldObject(
            obj: SimObject,
            guaranteedInOuterOrLookAhead: Boolean,
        ) {
            val overrides = scene.overridesFor(obj.localId)
            if (obj.textures == null && obj.materialIds.isEmpty() && overrides.isNullOrEmpty()) return
            val pos = if (obj.parentId == 0L) obj.position else (scene.worldTransform(obj)?.first ?: return)
            val dx = pos.x - pose.eye.x
            val dy = pos.y - pose.eye.y
            val dz = pos.z - pose.eye.z
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > outerFarSq) return

            val radius = boundingRadius(obj)
            val inViewport = viewportFrustum.intersectsSphere(pos.x, pos.y, pos.z, radius)
            val inPredictive =
                if (inViewport) {
                    // viewport objects already get full-res priority in syncObjects;
                    // focus preload budget on imminent arrivals
                    false
                } else {
                    guaranteedInOuterOrLookAhead ||
                        d2 <= nearHaloSq ||
                        outerFrustum.intersectsSphere(pos.x, pos.y, pos.z, radius) ||
                        (lookAheadFrustum?.intersectsSphere(pos.x, pos.y, pos.z, radius) == true)
                }
            if (!inPredictive) return

            outerZoneObjects++
            val dist = sqrt(d2)
            val invDist = if (dist > 1e-4f) 1f / dist else 0f
            val targetDim =
                selectTargetMipDimension(
                    distanceMeters = dist,
                    radiusMeters = radius,
                    isAvatar = false,
                    batterySaver = batterySaver,
                )
            // Favor larger, closer objects moving toward the viewport center.
            val sizeBonus = (radius * 2f).coerceAtMost(12f)
            val score = 100f + dist - sizeBonus - approachBonus(dx, dy, dz, invDist)
            if (topKFilled && score > cutoffScore && targetDim == TextureFetcher.MIN_PRELOAD_MIP_DIM) {
                return
            }

            collectObjectTextures(
                obj = obj,
                overrides = overrides,
                ownerAppearance = null,
                ownerTextures = null,
                peekMaterial = peekMaterial,
            ) { texId, usageHint ->
                considerTexture(texId, targetDim, score, isAvatar = false, inOuterZone = true, usageHint = usageHint)
            }
        }

        // Deduplicate across the three spatial queries without inserting every outer-frustum ID
        // into the HashSet when lookAheadFrustum is inactive.
        val seenWorldIds =
            HashSet<Long>(
                nearHaloWorldObjects.size + (if (lookAheadWorldObjects != null) outerWorldObjects.size else 0),
            )
        for (i in 0 until nearHaloWorldObjects.size) {
            val obj = nearHaloWorldObjects[i]
            if (!seenWorldIds.add(obj.localId)) continue
            evaluateWorldObject(obj, guaranteedInOuterOrLookAhead = false)
        }
        val needRecordOuter = lookAheadWorldObjects != null
        for (i in 0 until outerWorldObjects.size) {
            val obj = outerWorldObjects[i]
            if (needRecordOuter) {
                if (!seenWorldIds.add(obj.localId)) continue
            } else if (seenWorldIds.isNotEmpty() && obj.localId in seenWorldIds) {
                continue
            }
            evaluateWorldObject(obj, guaranteedInOuterOrLookAhead = true)
        }
        if (lookAheadWorldObjects != null) {
            for (i in 0 until lookAheadWorldObjects.size) {
                val obj = lookAheadWorldObjects[i]
                if (!seenWorldIds.add(obj.localId)) continue
                evaluateWorldObject(obj, guaranteedInOuterOrLookAhead = true)
            }
        }

        val sorted =
            bestByTexture.values
                .sortedBy { it.priorityScore }
                .take(maxRequests)
        return outerZoneObjects to sorted
    }

    private fun collectObjectTextures(
        obj: SimObject,
        overrides: Map<Int, MaterialOverride>?,
        ownerAppearance: AvatarAppearanceState?,
        ownerTextures: TextureEntry?,
        peekMaterial: (UUID) -> GltfMaterial?,
        emit: (UUID, PredictiveTextureUsageHint) -> Unit,
    ) {
        val te = obj.textures
        if (te != null) {
            if (te.default.hasTexture) {
                resolveAndEmit(te.default.textureId, PredictiveTextureUsageHint.SRGB_COLOR, ownerAppearance, ownerTextures, emit)
            }
            for (faceIdx in te.explicitFaces) {
                val f = te.face(faceIdx)
                if (f.hasTexture) {
                    resolveAndEmit(f.textureId, PredictiveTextureUsageHint.SRGB_COLOR, ownerAppearance, ownerTextures, emit)
                }
            }
        }
        for (matId in obj.materialIds) {
            if (matId == FaceAppearance.NULL_ID) continue
            val mat = peekMaterial(matId) ?: continue
            // Prioritize baseColor first, then secondary PBR channels.
            mat.textures[TextureSlot.BASE_COLOR]?.let {
                resolveAndEmit(it, usageHintForSlot(TextureSlot.BASE_COLOR), ownerAppearance, ownerTextures, emit)
            }
            for ((slot, texId) in mat.textures) {
                if (slot != TextureSlot.BASE_COLOR) {
                    resolveAndEmit(texId, usageHintForSlot(slot), ownerAppearance, ownerTextures, emit)
                }
            }
        }
        if (!overrides.isNullOrEmpty()) {
            for (override in overrides.values) {
                val overrideTextures = override.textures
                if (overrideTextures.isEmpty()) continue
                // Prioritize baseColor first, then secondary PBR channels.
                overrideTextures.getOrNull(TextureSlot.BASE_COLOR.ordinal)?.let { baseColorId ->
                    resolveAndEmit(
                        baseColorId,
                        usageHintForSlot(TextureSlot.BASE_COLOR),
                        ownerAppearance,
                        ownerTextures,
                        emit,
                    )
                }
                overrideTextures.forEachIndexed { index, rawId ->
                    if (rawId == null || index == TextureSlot.BASE_COLOR.ordinal) return@forEachIndexed
                    val slot = TextureSlot.entries.getOrNull(index) ?: return@forEachIndexed
                    resolveAndEmit(rawId, usageHintForSlot(slot), ownerAppearance, ownerTextures, emit)
                }
            }
        }
    }

    private fun usageHintForSlot(slot: TextureSlot): PredictiveTextureUsageHint = when (slot) {
        TextureSlot.BASE_COLOR, TextureSlot.EMISSIVE -> PredictiveTextureUsageHint.SRGB_COLOR
        TextureSlot.NORMAL, TextureSlot.METALLIC_ROUGHNESS, TextureSlot.OCCLUSION -> PredictiveTextureUsageHint.LINEAR_DATA
    }

    private fun resolveAndEmit(
        rawId: UUID,
        usageHint: PredictiveTextureUsageHint,
        ownerAppearance: AvatarAppearanceState?,
        ownerTextures: TextureEntry?,
        emit: (UUID, PredictiveTextureUsageHint) -> Unit,
    ) {
        val resolved = AvatarAppearanceResolver.resolveTexture(rawId, ownerAppearance, ownerTextures)
        if (!resolved.isInvisible && resolved.textureId != null) {
            emit(resolved.textureId, usageHint)
        }
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS: Long = 240L
        const val DEFAULT_MAX_REQUESTS_PER_PASS: Int = 12
        const val BATTERY_SAVER_MAX_REQUESTS_PER_PASS: Int = 5
        const val OUTER_FOV_MARGIN_DEGREES: Float = 32f
        const val OUTER_RANGE_MULTIPLIER: Float = 1.18f
        const val OUTER_RANGE_EXTRA_METERS: Float = 36f
        const val NEAR_HALO_RADIUS_METERS: Float = 18f
        const val BATTERY_SAVER_NEAR_HALO_METERS: Float = 10f
        const val PERIPHERAL_PULLBACK_METERS: Float = 2.5f
        const val LOOKAHEAD_SECONDS: Float = 0.65f
        const val MAX_PREDICTED_SPEED_MPS: Float = 24f
        const val AVATAR_BOUNDS_RADIUS: Float = 2.2f

        private val BAKED_SLOTS =
            intArrayOf(
                AvatarTextureSlots.HEAD_BAKED,
                AvatarTextureSlots.UPPER_BAKED,
                AvatarTextureSlots.LOWER_BAKED,
                AvatarTextureSlots.EYES_BAKED,
                AvatarTextureSlots.HAIR_BAKED,
                AvatarTextureSlots.SKIRT_BAKED,
                AvatarTextureSlots.LEFTARM_BAKED,
                AvatarTextureSlots.LEFTLEG_BAKED,
                AvatarTextureSlots.AUX1_BAKED,
                AvatarTextureSlots.AUX2_BAKED,
                AvatarTextureSlots.AUX3_BAKED,
            )

        /**
         * Select the target low-resolution mipmap max dimension (32, 64, or 128 px) for an object
         * entering the immediate predictive frustum.
         */
        fun selectTargetMipDimension(
            distanceMeters: Float,
            radiusMeters: Float,
            isAvatar: Boolean,
            batterySaver: Boolean = false,
        ): Int {
            val raw =
                when {
                    isAvatar -> {
                        if (distanceMeters <=
                            28f
                        ) {
                            TextureFetcher.AVATAR_PRELOAD_MIP_DIM
                        } else {
                            TextureFetcher.DEFAULT_PRELOAD_MIP_DIM
                        }
                    }

                    distanceMeters <= 24f || (radiusMeters / max(distanceMeters, 1f)) >= 0.14f -> {
                        TextureFetcher.DEFAULT_PRELOAD_MIP_DIM
                    }

                    else -> {
                        TextureFetcher.MIN_PRELOAD_MIP_DIM
                    }
                }
            return if (batterySaver) {
                raw.coerceAtMost(
                    if (isAvatar) TextureFetcher.DEFAULT_PRELOAD_MIP_DIM else TextureFetcher.MIN_PRELOAD_MIP_DIM,
                )
            } else {
                raw
            }
        }

        internal fun usageForSlot(slot: TextureSlot): PredictiveTextureUsage = when (slot) {
            TextureSlot.BASE_COLOR, TextureSlot.EMISSIVE -> PredictiveTextureUsage.SRGB_COLOR
            TextureSlot.NORMAL, TextureSlot.METALLIC_ROUGHNESS, TextureSlot.OCCLUSION -> PredictiveTextureUsage.LINEAR_DATA
        }

        private fun boundingRadius(o: SimObject): Float {
            val sx = abs(o.scale.x)
            val sy = abs(o.scale.y)
            val sz = abs(o.scale.z)
            return (0.5f * sqrt(sx * sx + sy * sy + sz * sz)).coerceAtLeast(1.0f)
        }
    }
}
