package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Resolved world-space geometry and parameters of a visible Second Life planar mirror prim
 * (`PARAMS_REFLECTION_PROBE` with `isMirror == true`).
 */
data class ResolvedPlanarMirror(
    val localId: Long,
    /** World-space center point lying on the mirror plane. */
    val planePoint: Vec3,
    /** Unit world-space normal of the mirror plane oriented toward the viewer camera. */
    val planeNormal: Vec3,
    /** World-space prim extents `(sx, sy, sz)`. */
    val scale: Vec3,
    /** Probe near-clip distance in metres (`probe.clipDistance`). */
    val clipDistance: Float,
    /** Probe ambiance multiplier (`probe.ambiance`). */
    val ambiance: Float,
    /** Whether the mirror probe is flagged dynamic (`probe.isDynamic`). */
    val isDynamic: Boolean,
    /** Squared distance from the camera eye to [planePoint]. */
    val distSq: Float,
)

/**
 * Pure-Kotlin planar mirror reflection math, frustum-visible mirror selection, and amortized
 * local reflection probe cubemap capture scheduling.
 *
 * Kept free of Android/Filament JNI imports so all math, LRU cache eviction, and cadence rules
 * run in fast `:core` JVM unit tests.
 */
object PlanarMirrorMath {
    /** Maximum offscreen planar mirror render target dimension in pixels. */
    const val MAX_MIRROR_TARGET_SIZE: Int = 512

    /** Minimum signed distance from reflected eye to mirror plane for oblique clipping. */
    private const val MIN_OBLIQUE_PLANE_DISTANCE: Double = 1e-4

    /** Minimum `-dot(viewForward, planeNormal)` magnitude before treating view as grazing. */
    private const val MIN_OBLIQUE_NORMAL_Z: Double = 0.05

    /** Minimum Lengyel `dot(C, q)` denominator to avoid numerical instability. */
    private const val MIN_OBLIQUE_C_DOT_Q: Double = 1e-4

    /**
     * Compute the half-resolution offscreen planar mirror target dimensions, capped at
     * [MAX_MIRROR_TARGET_SIZE] while preserving the viewport aspect ratio.
     * Returns `(0, 0)` when either viewport dimension is non-positive.
     */
    fun resolveMirrorTargetSize(
        viewportWidth: Int,
        viewportHeight: Int,
        maxDimension: Int = MAX_MIRROR_TARGET_SIZE,
    ): Pair<Int, Int> {
        if (viewportWidth <= 0 || viewportHeight <= 0 || maxDimension <= 0) return 0 to 0
        var w = (viewportWidth / 2).coerceAtLeast(1)
        var h = (viewportHeight / 2).coerceAtLeast(1)
        val longest = maxOf(w, h)
        if (longest > maxDimension) {
            val scale = maxDimension.toFloat() / longest.toFloat()
            w = (w * scale).toInt().coerceAtLeast(1)
            h = (h * scale).toInt().coerceAtLeast(1)
        }
        return w to h
    }

    /**
     * Reflect world-space [point] across the plane defined by [planePoint] and unit [planeNormal]:
     * `P' = P - 2 * dot(P - planePoint, planeNormal) * planeNormal`.
     */
    fun reflectPoint(point: Vec3, planePoint: Vec3, planeNormal: Vec3): Vec3 {
        val n = planeNormal.normalized()
        val dist = (point - planePoint).dot(n)
        return Vec3(
            point.x - 2f * dist * n.x,
            point.y - 2f * dist * n.y,
            point.z - 2f * dist * n.z,
        )
    }

    /**
     * Reflect direction vector [dir] across the plane with unit [planeNormal]:
     * `D' = D - 2 * dot(D, planeNormal) * planeNormal`.
     */
    fun reflectDirection(dir: Vec3, planeNormal: Vec3): Vec3 {
        val n = planeNormal.normalized()
        val d = dir.dot(n)
        return Vec3(
            dir.x - 2f * d * n.x,
            dir.y - 2f * d * n.y,
            dir.z - 2f * d * n.z,
        )
    }

    /**
     * Compute the reflected camera pose across the mirror plane `([planePoint], [planeNormal])`.
     *
     * Reflecting `eye`, `center`, and `up` yields a standard right-handed `lookAt` camera whose
     * clip-space projection maps every world point `Q` on the mirror plane to the exact same NDC
     * coordinates as the reflected scene point seen through `Q`.
     */
    fun reflectCameraPose(
        cameraPose: CameraPose,
        planePoint: Vec3,
        planeNormal: Vec3,
    ): CameraPose {
        val n = planeNormal.normalized()
        val reflectedEye = reflectPoint(cameraPose.eye, planePoint, n)
        val reflectedCenter = reflectPoint(cameraPose.center, planePoint, n)
        val rawUp = reflectDirection(cameraPose.up, n)
        val reflectedUp = if (rawUp.length() > 1e-5f) rawUp.normalized() else Vec3(0f, 0f, 1f)
        return cameraPose.copy(
            eye = reflectedEye,
            center = reflectedCenter,
            up = reflectedUp,
        )
    }

    /**
     * Build a standard right-handed OpenGL column-major perspective projection matrix (`z_ndc in [-1, 1]`)
     * matching Filament's `Camera.setProjection(fovYDegrees, aspect, near, far, Camera.Fov.VERTICAL)`.
     */
    fun buildPerspectiveProjectionMatrix(
        fovYDegrees: Double,
        aspect: Double,
        near: Double,
        far: Double,
        out: DoubleArray = DoubleArray(16),
    ): DoubleArray {
        val clampedFov = fovYDegrees.coerceIn(10.0, 150.0)
        val clampedAspect = aspect.coerceIn(0.2, 5.0)
        val safeNear = near.coerceAtLeast(1e-4)
        val safeFar = maxOf(far, safeNear + 1.0)
        val f = 1.0 / tan(Math.toRadians(clampedFov * 0.5))
        val nf = 1.0 / (safeNear - safeFar)
        out.fill(0.0)
        out[0] = f / clampedAspect
        out[5] = f
        out[10] = (safeFar + safeNear) * nf
        out[11] = -1.0
        out[14] = 2.0 * safeFar * safeNear * nf
        return out
    }

    /**
     * Build an oblique near-plane OpenGL perspective projection matrix (Eric Lengyel's method) that
     * aligns the near clip plane with the mirror plane `([planePoint], [planeNormal])` in the
     * reflected camera's view space.
     *
     * Modifies ONLY row 3 (indices `2, 6, 10, 14` in column-major order), leaving rows 1, 2, and 4
     * bit-identical to [standardProjection] so `prim_mirror.mat` screen-space UV projection
     * (`mirrorClip.xy / mirrorClip.w`) is preserved unchanged.
     *
     * Returns `null` when the mirror plane is behind the reflected eye, nearly parallel to the view
     * direction (grazing angle), or numerically degenerate, signaling callers to fall back to
     * standard perspective projection.
     */
    fun buildObliqueProjectionMatrix(
        reflectedPose: CameraPose,
        planePoint: Vec3,
        planeNormal: Vec3,
        standardProjection: DoubleArray,
        out: DoubleArray = DoubleArray(16),
    ): DoubleArray? {
        if (standardProjection.size < 16 || out.size < 16) return null
        val m0 = standardProjection[0]
        val m5 = standardProjection[5]
        val m10 = standardProjection[10]
        val m14 = standardProjection[14]
        if (!m0.isFinite() || !m5.isFinite() || !m10.isFinite() || !m14.isFinite() ||
            abs(m0) < 1e-9 || abs(m5) < 1e-9 || abs(m14) < 1e-9
        ) {
            return null
        }

        // Right-handed lookAt view basis (s = +X, u = +Y, -f = +Z) matching Filament Camera.lookAt.
        var fx = reflectedPose.center.x.toDouble() - reflectedPose.eye.x.toDouble()
        var fy = reflectedPose.center.y.toDouble() - reflectedPose.eye.y.toDouble()
        var fz = reflectedPose.center.z.toDouble() - reflectedPose.eye.z.toDouble()
        val fLen = sqrt(fx * fx + fy * fy + fz * fz)
        if (!fLen.isFinite() || fLen < 1e-6) return null
        fx /= fLen
        fy /= fLen
        fz /= fLen

        val upX = reflectedPose.up.x.toDouble()
        val upY = reflectedPose.up.y.toDouble()
        val upZ = reflectedPose.up.z.toDouble()
        var sx = fy * upZ - fz * upY
        var sy = fz * upX - fx * upZ
        var sz = fx * upY - fy * upX
        val sLen = sqrt(sx * sx + sy * sy + sz * sz)
        if (!sLen.isFinite() || sLen < 1e-6) return null
        sx /= sLen
        sy /= sLen
        sz /= sLen

        val ux = sy * fz - sz * fy
        val uy = sz * fx - sx * fz
        val uz = sx * fy - sy * fx

        var nx = planeNormal.x.toDouble()
        var ny = planeNormal.y.toDouble()
        var nz = planeNormal.z.toDouble()
        val nLen = sqrt(nx * nx + ny * ny + nz * nz)
        if (!nLen.isFinite() || nLen < 1e-6) return null
        nx /= nLen
        ny /= nLen
        nz /= nLen

        // Transform mirror plane into reflected camera view space: C = (cx, cy, cz, cw) with C . P_v >= 0 kept.
        val cx = sx * nx + sy * ny + sz * nz
        val cy = ux * nx + uy * ny + uz * nz
        val cz = -(fx * nx + fy * ny + fz * nz)
        val dx = planePoint.x.toDouble() - reflectedPose.eye.x.toDouble()
        val dy = planePoint.y.toDouble() - reflectedPose.eye.y.toDouble()
        val dz = planePoint.z.toDouble() - reflectedPose.eye.z.toDouble()
        val cw = -(nx * dx + ny * dy + nz * dz)

        // Fall back if the reflected eye is on/in front of the plane or the view ray is grazing/away.
        if (!cw.isFinite() || cw >= -MIN_OBLIQUE_PLANE_DISTANCE) return null
        if (!cz.isFinite() || cz >= -MIN_OBLIQUE_NORMAL_Z) return null

        // Opposite far-plane frustum corner q in view space (Lengyel, JGT 2005).
        val qx = sign(cx) / m0
        val qy = sign(cy) / m5
        val qz = -1.0
        val qw = (1.0 + m10) / m14

        val cDotQ = cx * qx + cy * qy + cz * qz + cw * qw
        if (!cDotQ.isFinite() || cDotQ <= MIN_OBLIQUE_C_DOT_Q) return null

        val scale = 2.0 / cDotQ
        if (!scale.isFinite() || scale <= 0.0) return null

        if (out !== standardProjection) {
            standardProjection.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = 16)
        }
        // Replace ONLY row 3 (OpenGL clip-space Z): M'_3 = scale * C - M_4 where M_4 = (0, 0, -1, 0).
        out[2] = scale * cx
        out[6] = scale * cy
        out[10] = scale * cz + 1.0
        out[14] = scale * cw
        if (!out[2].isFinite() || !out[6].isFinite() || !out[10].isFinite() || !out[14].isFinite()) {
            return null
        }
        return out
    }

    /**
     * Derive the unit world-space mirror plane normal from the prim's [scale] and [worldRotation],
     * choosing the prim's thinnest local axis (defaulting to local +Z on ties) and orienting it
     * toward [cameraEye] so both sides of a mirror prim reflect cleanly.
     */
    fun resolveMirrorPlaneNormal(
        planePoint: Vec3,
        worldRotation: Quat,
        scale: Vec3,
        cameraEye: Vec3,
    ): Vec3 {
        val sx = abs(scale.x)
        val sy = abs(scale.y)
        val sz = abs(scale.z)
        val localNormal = when {
            sx < sy && sx < sz -> Vec3(1f, 0f, 0f)
            sy < sx && sy < sz -> Vec3(0f, 1f, 0f)
            else -> Vec3(0f, 0f, 1f)
        }
        var worldNormal = worldRotation.rotate(localNormal).normalized()
        val toCamera = cameraEye - planePoint
        if (worldNormal.dot(toCamera) < 0f) {
            worldNormal = Vec3(-worldNormal.x, -worldNormal.y, -worldNormal.z)
        }
        return worldNormal
    }

    /**
     * Select the nearest frustum-visible planar mirror probe (`probe.isMirror == true`) within
     * [drawDistanceMeters] of [cameraEye], tie-broken by ascending `localId`.
     */
    fun findNearestVisibleMirror(
        scene: SceneStore,
        cameraEye: Vec3,
        drawDistanceMeters: Float,
        culler: FrustumCuller?,
    ): ResolvedPlanarMirror? {
        if (!scene.hasReflectionProbes) return null
        val maxDistSq = drawDistanceMeters * drawDistanceMeters
        var best: ResolvedPlanarMirror? = null
        var bestDistSq = Float.POSITIVE_INFINITY
        var bestLocalId = Long.MAX_VALUE

        scene.forEachReflectionProbe { obj ->
            val probe = obj.reflectionProbe ?: return@forEachReflectionProbe
            if (!probe.isMirror) return@forEachReflectionProbe
            val wt = scene.worldTransform(obj) ?: return@forEachReflectionProbe
            val pos = wt.first
            val rot = wt.second
            val dx = pos.x - cameraEye.x
            val dy = pos.y - cameraEye.y
            val dz = pos.z - cameraEye.z
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > maxDistSq) return@forEachReflectionProbe
            if (distSq > bestDistSq || (distSq == bestDistSq && obj.localId >= bestLocalId)) {
                return@forEachReflectionProbe
            }
            val radius = (0.5f * obj.scale.length()).coerceAtLeast(0.5f)
            if (culler != null && !culler.intersectsSphere(pos, radius)) {
                return@forEachReflectionProbe
            }
            val normal = resolveMirrorPlaneNormal(pos, rot, obj.scale, cameraEye)
            best = ResolvedPlanarMirror(
                localId = obj.localId,
                planePoint = pos,
                planeNormal = normal,
                scale = obj.scale,
                clipDistance = probe.clipDistance,
                ambiance = probe.ambiance,
                isDynamic = probe.isDynamic,
                distSq = distSq,
            )
            bestDistSq = distSq
            bestLocalId = obj.localId
        }
        return best
    }
}

/**
 * Pure-Kotlin state machine for scoping a single offscreen planar mirror texture and `proj * view`
 * matrix to the single active mirror `localId`, while unbinding all secondary mirrors to the
 * glossy IBL fallback (`uUseMirrorMap = 0f`) and supporting deferred retirement of despawned
 * mirrors.
 *
 * Generic over [T] (Filament `Texture` in `:app`, lightweight token in `:core` unit tests) so
 * multi-mirror transfer, newly created mirror scoping, unbind barriers, and retirement are
 * verified directly by pure-JVM tests in `:core`.
 */
class PlanarMirrorBindingState<T : Any> {
    var activeMirrorLocalId: Long? = null
        private set
    var currentTexture: T? = null
        private set
    val currentMatrix: FloatArray = FloatArray(16)
    var hasCurrentMatrix: Boolean = false
        private set
    var currentStrength: Float = 1f
        private set

    /** True when a valid planar mirror texture, matrix, and active mirror ID are bound. */
    val hasBoundMirror: Boolean
        get() = currentTexture != null && hasCurrentMatrix && activeMirrorLocalId != null

    /** True iff [mirrorLocalId] should currently sample the live planar mirror map. */
    fun isActiveFor(mirrorLocalId: Long): Boolean = hasBoundMirror && activeMirrorLocalId == mirrorLocalId

    /**
     * Update the active planar mirror binding state.
     *
     * Returns `true` if the effective state changed and live mirror instances must be updated;
     * returns `false` when the binding is unchanged (no-op fast path).
     *
     * Passing `texture = null`, `mirrorMatrix = null`, or `activeMirrorLocalId = null` clears the
     * active mirror so every mirror instance reverts to glossy IBL (`uUseMirrorMap = 0f`).
     */
    fun update(
        texture: T?,
        mirrorMatrix: FloatArray?,
        activeMirrorLocalId: Long?,
        strength: Float = 1f,
    ): Boolean {
        val valid = texture != null && mirrorMatrix != null && mirrorMatrix.size >= 16 && activeMirrorLocalId != null
        val effectiveActiveId = if (valid) activeMirrorLocalId else null
        val effectiveTexture = if (valid) texture else null
        val effectiveMatrix = if (valid) mirrorMatrix else null
        val safeStrength = strength.coerceIn(0f, 2f)

        val unchanged = effectiveTexture === currentTexture &&
            effectiveActiveId == this.activeMirrorLocalId &&
            (effectiveMatrix != null) == hasCurrentMatrix &&
            abs(safeStrength - currentStrength) < 1e-4f &&
            (effectiveMatrix == null || matricesClose(currentMatrix, effectiveMatrix))
        if (unchanged) return false

        this.activeMirrorLocalId = effectiveActiveId
        this.currentTexture = effectiveTexture
        this.currentStrength = safeStrength
        if (effectiveMatrix != null) {
            effectiveMatrix.copyInto(currentMatrix, destinationOffset = 0, startIndex = 0, endIndex = 16)
            hasCurrentMatrix = true
        } else {
            hasCurrentMatrix = false
        }
        return true
    }

    /**
     * Notify the state machine that [mirrorLocalId] has been retired (despawned or region cleared).
     * Clears the active binding if [mirrorLocalId] was the currently bound mirror.
     */
    fun onMirrorRetired(mirrorLocalId: Long) {
        if (activeMirrorLocalId == mirrorLocalId) {
            activeMirrorLocalId = null
            currentTexture = null
            hasCurrentMatrix = false
        }
    }

    /** Clear all cached binding state (for teardown). */
    fun clear() {
        activeMirrorLocalId = null
        currentTexture = null
        hasCurrentMatrix = false
        currentStrength = 1f
    }

    private fun matricesClose(a: FloatArray, b: FloatArray): Boolean {
        for (i in 0 until 16) {
            if (abs(a[i] - b[i]) > 1e-5f) return false
        }
        return true
    }
}

/**
 * Pure-Kotlin state machine for amortized 6-face local reflection probe cubemap capture followed
 * by amortized per-mip GGX prefiltering (1 mip level per frame across [prefilterMipLevels] levels)
 * with an LRU cache of up to [maxCachedStaticProbes] static probes keyed by `localId`.
 *
 * Generic over [T] (Filament `Texture` in `:app`, lightweight token in `:core` unit tests) so
 * double-buffered staging, face-by-face capture amortization, mip-by-mip prefilter amortization,
 * structural-version invalidation, dynamic recapture cadence, and safe deferred retirement are
 * pinned by pure-JVM tests.
 */
class LocalProbeCaptureScheduler<T : Any>(
    private val maxCachedStaticProbes: Int = MAX_CACHED_STATIC_PROBES,
    prefilterMipLevels: Int = PREFILTER_MIP_LEVELS,
) {
    /** Active GGX prefilter mip level count (e.g. 7 for 64px, 8 for 128px, 9 for 256px). */
    var prefilterMipLevels: Int = prefilterMipLevels.coerceAtLeast(0)
        private set

    /** Active staging lifecycle phase for [stagingProbeLocalId]. */
    enum class StagingPhase {
        IDLE,
        CAPTURING,
        PREFILTERING,
    }

    /** Action returned by [step] telling the renderer what GPU work to do this frame. */
    sealed class StepAction<out T : Any> {
        /** No cubemap render needed this frame; [readyTexture] is the active probe cubemap (or null). */
        data class Idle<T : Any>(val readyTexture: T?) : StepAction<T>()

        /**
         * Render [faceIndex] (`0..5`, matching `+X, -X, +Y, -Y, +Z, -Z`) of probe [probeLocalId]
         * into the staging cubemap. Call [onFaceRendered] after rendering the face; when
         * [faceIndex] is `5`, either pass a non-null `promotedTexture` to skip prefiltering
         * (fallback path) or pass `null` to transition into the amortized [PrefilterMip] phase.
         */
        data class CaptureFace<T : Any>(
            val probeLocalId: Long,
            val faceIndex: Int,
            val isFirstFace: Boolean,
            val currentReadyTexture: T?,
        ) : StepAction<T>()

        /**
         * Prefilter all 6 faces of [mipLevel] (`0 until prefilterMipLevels`) for probe
         * [probeLocalId] into the staging GGX prefilter cubemap. Call [onPrefilterMipRendered]
         * after rendering the 6 faces for this mip level, passing the finished prefiltered
         * texture when [isLastMip] is true.
         */
        data class PrefilterMip<T : Any>(
            val probeLocalId: Long,
            val mipLevel: Int,
            val isFirstMip: Boolean,
            val isLastMip: Boolean,
            val currentReadyTexture: T?,
        ) : StepAction<T>()
    }

    private data class CachedEntry<T : Any>(
        val localId: Long,
        val texture: T,
        val structuralVersion: Long,
        val isDynamic: Boolean,
    )

    // LinkedHashMap in access-order gives O(1) LRU eviction.
    private val cache = LinkedHashMap<Long, CachedEntry<T>>(maxCachedStaticProbes + 2, 0.75f, true)
    private val retired = ArrayList<T>()

    /** Probe `localId` currently being captured or prefiltered in staging, or `null`. */
    var stagingProbeLocalId: Long? = null
        private set

    /** Current staging phase (`IDLE`, `CAPTURING`, or `PREFILTERING`). */
    var stagingPhase: StagingPhase = StagingPhase.IDLE
        private set

    /** Next face index (`0..5`) to capture into the staging cubemap. */
    var nextFaceIndex: Int = 0
        private set

    /** Next mip level (`0 until prefilterMipLevels`) to GGX-prefilter. */
    var nextPrefilterMipLevel: Int = 0
        private set

    private var stagingStructuralVersion: Long = -1L
    private var stagingIsDynamic: Boolean = false
    private var framesSinceLastFace: Int = 0

    /** Number of ready cubemaps currently retained in the cache. */
    val cachedCount: Int get() = cache.size

    /** Ready cubemap for [localId] if cached, updating LRU recency. */
    fun readyTextureFor(localId: Long): T? = cache[localId]?.texture

    /**
     * Advance the amortized capture/prefilter scheduler by one frame for the active non-mirror
     * probe [probeLocalId] (or `null` when the camera is outdoors).
     */
    fun step(
        probeLocalId: Long?,
        isDynamic: Boolean,
        structuralVersion: Long,
        moderateLoad: Boolean,
        allowCapture: Boolean,
        allowDynamicRecapture: Boolean,
    ): StepAction<T> {
        if (probeLocalId == null || !allowCapture) {
            if (stagingProbeLocalId != null) {
                cancelStaging()
            }
            return StepAction.Idle(readyTexture = null)
        }

        val cached = cache[probeLocalId]
        val isInitialOrStale = cached == null || cached.structuralVersion != structuralVersion

        // If we switched to a different probe mid-capture or mid-prefilter, restart staging.
        if (stagingProbeLocalId != null && stagingProbeLocalId != probeLocalId) {
            cancelStaging()
        }

        val inProgress = stagingProbeLocalId == probeLocalId && stagingPhase != StagingPhase.IDLE
        val needWork = when {
            inProgress -> true
            isInitialOrStale -> true
            isDynamic && allowDynamicRecapture -> true
            else -> false
        }

        if (!needWork) {
            framesSinceLastFace = 0
            return StepAction.Idle(readyTexture = cached?.texture)
        }

        // Initial capture (no ready texture yet) or structural invalidation runs 1 step per frame
        // (6 capture frames + 7 prefilter frames). Ongoing dynamic refreshes throttle step cadence.
        val isRefreshOfReadyDynamic = !isInitialOrStale && isDynamic
        if (isRefreshOfReadyDynamic) {
            val cadence = FilamentRenderPolicy.localProbeDynamicFaceCadenceFrames(moderateLoad)
            if (framesSinceLastFace < cadence) {
                framesSinceLastFace++
                return StepAction.Idle(readyTexture = cached.texture)
            }
        }

        if (!inProgress) {
            stagingProbeLocalId = probeLocalId
            stagingPhase = StagingPhase.CAPTURING
            nextFaceIndex = 0
            nextPrefilterMipLevel = 0
            stagingStructuralVersion = structuralVersion
            stagingIsDynamic = isDynamic
        }

        return when (stagingPhase) {
            StagingPhase.CAPTURING -> StepAction.CaptureFace(
                probeLocalId = probeLocalId,
                faceIndex = nextFaceIndex,
                isFirstFace = nextFaceIndex == 0,
                currentReadyTexture = cached?.texture,
            )

            StagingPhase.PREFILTERING -> StepAction.PrefilterMip(
                probeLocalId = probeLocalId,
                mipLevel = nextPrefilterMipLevel,
                isFirstMip = nextPrefilterMipLevel == 0,
                isLastMip = nextPrefilterMipLevel >= prefilterMipLevels - 1,
                currentReadyTexture = cached?.texture,
            )

            StagingPhase.IDLE -> StepAction.Idle(readyTexture = cached?.texture)
        }
    }

    /**
     * Record that [faceIndex] for [probeLocalId] finished rendering.
     *
     * When [faceIndex] is `5`:
     * - If [promotedTexture] is provided (e.g. prefilter skipped/unavailable fallback), promotes it
     *   immediately into the ready cache, moves superseded/evicted textures to the retired queue,
     *   and returns `true`.
     * - If [promotedTexture] is `null` and [prefilterMipLevels] > 0, transitions staging into
     *   [StagingPhase.PREFILTERING] at mip 0 and returns `false`.
     */
    fun onFaceRendered(
        probeLocalId: Long,
        faceIndex: Int,
        promotedTexture: T? = null,
    ): Boolean {
        if (stagingPhase != StagingPhase.CAPTURING || stagingProbeLocalId != probeLocalId || faceIndex != nextFaceIndex) {
            return false
        }
        framesSinceLastFace = 0
        if (faceIndex < FACE_COUNT - 1) {
            nextFaceIndex = faceIndex + 1
            return false
        }
        if (promotedTexture != null) {
            return promoteAndFinishStaging(probeLocalId, promotedTexture)
        }
        if (prefilterMipLevels > 0) {
            stagingPhase = StagingPhase.PREFILTERING
            nextFaceIndex = 0
            nextPrefilterMipLevel = 0
            return false
        }
        cancelStaging()
        return false
    }

    /**
     * Record that all 6 faces of prefilter [mipLevel] for [probeLocalId] finished rendering.
     * When [mipLevel] is the final mip (`prefilterMipLevels - 1`) and [promotedTexture] is
     * provided, promotes it into the ready cache, moves superseded/evicted textures to the retired
     * queue, and returns `true`.
     */
    fun onPrefilterMipRendered(
        probeLocalId: Long,
        mipLevel: Int,
        promotedTexture: T? = null,
    ): Boolean {
        if (stagingPhase != StagingPhase.PREFILTERING ||
            stagingProbeLocalId != probeLocalId ||
            mipLevel != nextPrefilterMipLevel
        ) {
            return false
        }
        framesSinceLastFace = 0
        if (mipLevel < prefilterMipLevels - 1) {
            nextPrefilterMipLevel = mipLevel + 1
            return false
        }
        if (promotedTexture != null) {
            return promoteAndFinishStaging(probeLocalId, promotedTexture)
        }
        cancelStaging()
        return false
    }

    /**
     * Abort an in-progress prefilter stage for [probeLocalId] and promote the hardware-mipped
     * [fallbackTexture] directly into the ready cache so the probe remains usable if GPU GGX
     * prefiltering fails mid-way.
     */
    fun onPrefilterFallback(
        probeLocalId: Long,
        fallbackTexture: T,
    ): Boolean {
        if (stagingPhase != StagingPhase.PREFILTERING || stagingProbeLocalId != probeLocalId) {
            return false
        }
        framesSinceLastFace = 0
        return promoteAndFinishStaging(probeLocalId, fallbackTexture)
    }

    private fun promoteAndFinishStaging(
        probeLocalId: Long,
        promotedTexture: T,
    ): Boolean {
        val finishedStructuralVersion = stagingStructuralVersion
        val finishedIsDynamic = stagingIsDynamic
        cancelStaging()
        val previous = cache.put(
            probeLocalId,
            CachedEntry(
                localId = probeLocalId,
                texture = promotedTexture,
                structuralVersion = finishedStructuralVersion,
                isDynamic = finishedIsDynamic,
            ),
        )
        if (previous != null && previous.texture !== promotedTexture) {
            retired += previous.texture
        }
        evictIfNeeded(protectedLocalId = probeLocalId)
        return true
    }

    /** True when one or more replaced/evicted textures are queued for deferred destruction. */
    val hasPendingRetired: Boolean get() = retired.isNotEmpty()

    /**
     * Update the active GGX prefilter mip count (e.g. when local probe resolution changes between
     * 64/7, 128/8, and 256/9). When [levels] differs from [prefilterMipLevels], cancels in-flight
     * staging, updates [prefilterMipLevels], and releases all cached probe textures so callers can
     * safely unbind and retire them before capturing at the new resolution.
     */
    fun updatePrefilterMipLevels(levels: Int): List<T> {
        val safeLevels = levels.coerceAtLeast(0)
        if (safeLevels == prefilterMipLevels) return emptyList()
        prefilterMipLevels = safeLevels
        return clearAll()
    }

    /** Drain retired textures that are safe to destroy after consumers have rebound. */
    fun drainRetired(): List<T> {
        if (retired.isEmpty()) return emptyList()
        val copy = ArrayList(retired)
        retired.clear()
        return copy
    }

    /** Release all cached entries into the retired queue and clear staging state. */
    fun clearAll(): List<T> {
        cancelStaging()
        for (entry in cache.values) {
            retired += entry.texture
        }
        cache.clear()
        return drainRetired()
    }

    private fun cancelStaging() {
        stagingProbeLocalId = null
        stagingPhase = StagingPhase.IDLE
        nextFaceIndex = 0
        nextPrefilterMipLevel = 0
        framesSinceLastFace = 0
    }

    private fun evictIfNeeded(protectedLocalId: Long) {
        val iter = cache.entries.iterator()
        while (cache.size > maxCachedStaticProbes && iter.hasNext()) {
            val entry = iter.next()
            if (entry.key == protectedLocalId) continue
            retired += entry.value.texture
            iter.remove()
        }
    }

    companion object {
        const val FACE_COUNT: Int = 6
        const val PREFILTER_MIP_LEVELS: Int = 7
        const val MAX_CACHED_STATIC_PROBES: Int = 4
    }
}
