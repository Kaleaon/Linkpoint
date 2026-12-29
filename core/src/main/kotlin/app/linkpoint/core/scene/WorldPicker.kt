package app.linkpoint.core.scene

import app.linkpoint.core.terrain.Heightmap
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

/** A 3D ray in region space (`origin + t * dir`, where [dir] is normalized). */
data class Ray3(val origin: Vec3, val dir: Vec3) {
    fun pointAt(t: Float): Vec3 = Vec3(origin.x + dir.x * t, origin.y + dir.y * t, origin.z + dir.z * t)
}

/** Result of ray-casting against the live [SceneStore]. */
data class PickHit(
    val obj: SimObject,
    val distance: Float,
    val worldPoint: Vec3,
    val localPoint: Vec3,
    val faceIndex: Int,
    /** Texture coordinates `(u, v, 0)` after applying the hit face's TextureEntry transform. */
    val uv: Vec3,
    val isAvatar: Boolean,
    val fullId: UUID?,
    /** Raw surface coordinates `(s, t, 0)` before applying the hit face's TextureEntry transform. */
    val st: Vec3 = Vec3.ZERO,
    /** Surface normal in region (world) space (unit vector, or [Vec3.ZERO] when unavailable). */
    val normal: Vec3 = Vec3.ZERO,
    /** Surface binormal in region (world) space (unit vector along increasing t, or [Vec3.ZERO] when unavailable). */
    val binormal: Vec3 = Vec3.ZERO,
    /** Viewport tap X coordinate in pixels, or null when not triggered by a pointer tap. */
    val screenX: Float? = null,
    /** Viewport tap Y coordinate in pixels, or null when not triggered by a pointer tap. */
    val screenY: Float? = null,
)

/**
 * Pure-Kotlin 3D world ray picker for touch taps, Mouselook center-reticle interaction,
 * and Game Controller `Interact` targeting.
 *
 * Uses two-stage picking so 15,000-object regions stay responsive:
 * 1. Broadphase bounding-sphere + oriented bounding box (OBB) slab rejection, sorted by
 *    entry distance within a tight candidate budget.
 * 2. Narrowphase two-sided Möller–Trumbore ray-triangle hit testing across prim, mesh,
 *    and sculpt [MeshFace]s to compute exact `faceIndex`, interpolated `uv`, and
 *    TextureEntry-transformed `st` coordinates (falling back to OBB only for avatars or
 *    while external mesh/sculpt assets are still downloading).
 */
object WorldPicker {
    private const val MIN_PICK_DIST = 0.05f
    private const val MAX_PICK_DIST = 256f
    private const val MAX_TRIANGLE_CANDIDATES = 64
    private const val PRIM_CACHE_MAX = 256
    private const val DEFAULT_RIGGED_HALF_EXTENT_XY = 1.5f
    private const val DEFAULT_RIGGED_HALF_EXTENT_Z = 1.8f
    private const val RIGGED_SCALE_EXTENT_PAD = 0.6f

    private val primFaceCacheLock = Any()
    private val primFaceCache = object : LinkedHashMap<PrimParams, List<MeshFace>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PrimParams, List<MeshFace>>?): Boolean = size > PRIM_CACHE_MAX
    }

    /** Thread-safe cached CPU [MeshFace]s for a standard procedural prim. */
    fun primFaces(params: PrimParams): List<MeshFace> = synchronized(primFaceCacheLock) {
        primFaceCache.getOrPut(params) { PrimVolume.build(params).faces }
    }

    private data class FoliagePickKey(
        val pcode: Int,
        val species: Int,
        val detailTier: Int,
        val terrainKey: Long = 0L,
    )

    private val foliageFaceCacheLock = Any()
    private val foliageFaceCache = object : LinkedHashMap<FoliagePickKey, List<MeshFace>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FoliagePickKey, List<MeshFace>>?): Boolean = size > 64
    }

    /** Thread-safe cached CPU [MeshFace]s for a procedural system tree or grass patch. */
    fun foliageFaces(obj: SimObject, detailTier: Int = 2, heightmap: Heightmap? = null): List<MeshFace> {
        val tier = detailTier.coerceIn(0, 3)
        val terrainKey = FoliageMeshGenerator.terrainConformanceKey(obj, heightmap)
        val key = FoliagePickKey(
            pcode = obj.pcode,
            species = FoliageMeshGenerator.normalizedSpeciesId(obj.pcode, obj.treeSpecies),
            detailTier = tier,
            terrainKey = terrainKey,
        )
        return synchronized(foliageFaceCacheLock) {
            foliageFaceCache.getOrPut(key) {
                FoliageMeshGenerator.build(obj, detailTier = tier, heightmap = heightmap)
            }
        }
    }

    /** Default CPU geometry lookup used when no renderer-specific mesh/sculpt cache is supplied. */
    val defaultGeometryProvider: (SimObject, Float) -> List<MeshFace>? = { obj, _ ->
        when {
            !obj.isAvatar && obj.pcode == PCode.PRIM && obj.sculpt == null -> primFaces(obj.params)
            !obj.isAvatar && PCode.isFoliage(obj.pcode) -> foliageFaces(obj)
            else -> null
        }
    }

    /** Construct a synthetic center-of-face [PickHit] for list-based Touch / Details actions. */
    fun defaultTouchHit(
        obj: SimObject,
        worldPos: Vec3,
        distance: Float,
        faceIndex: Int = 0,
    ): PickHit {
        val s = 0.5f
        val t = 0.5f
        val uv = if (obj.isAvatar) Vec3(s, t, 0f) else HudLayout.stCoords(s, t, obj.textures?.face(faceIndex))
        return PickHit(
            obj = obj,
            distance = distance,
            worldPoint = worldPos,
            localPoint = Vec3.ZERO,
            faceIndex = faceIndex,
            uv = uv,
            isAvatar = obj.isAvatar,
            fullId = obj.fullId,
            st = Vec3(s, t, 0f),
        )
    }

    /**
     * Compute the target-local sit offset from [hit]'s world-space hit point in [scene],
     * falling back to [Vec3.ZERO] when no hit point is available.
     */
    fun localSitOffset(hit: PickHit?, scene: SceneStore): Vec3 = if (hit == null) Vec3.ZERO else localSitOffset(hit.obj, hit.worldPoint, scene)

    /**
     * Compute the target-local sit offset from a world-space [worldPoint] relative to [obj]'s
     * world transform in [scene], falling back to [Vec3.ZERO] when unavailable.
     */
    fun localSitOffset(obj: SimObject, worldPoint: Vec3?, scene: SceneStore): Vec3 {
        if (worldPoint == null) return Vec3.ZERO
        val (objPos, objRot) = scene.worldTransform(obj) ?: (obj.position to obj.rotation)
        val local = objRot.inverse().rotate(worldPoint - objPos)
        return if (local.x.isFinite() && local.y.isFinite() && local.z.isFinite()) local else Vec3.ZERO
    }

    /**
     * Build a world-space ray passing through normalized screen coordinates `(normX, normY)`
     * where `(0, 0)` is top-left and `(1, 1)` is bottom-right.
     */
    fun screenToRay(
        normX: Float,
        normY: Float,
        eye: Vec3,
        lookAt: Vec3,
        upHint: Vec3 = Vec3(0f, 0f, 1f),
        fovYDegrees: Float = 60f,
        aspect: Float = 16f / 9f,
    ): Ray3 {
        val fwd = (lookAt - eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val right = fwd.cross(upHint).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val camUp = right.cross(fwd).normalized(1e-6f, Vec3(1f, 0f, 0f))

        val ndcX = (normX * 2f - 1f).coerceIn(-1f, 1f)
        val ndcY = (1f - normY * 2f).coerceIn(-1f, 1f)
        val tanHalfFov = tan(Math.toRadians((fovYDegrees * 0.5).coerceIn(5.0, 85.0))).toFloat()

        val dx = fwd.x + right.x * (ndcX * aspect * tanHalfFov) + camUp.x * (ndcY * tanHalfFov)
        val dy = fwd.y + right.y * (ndcX * aspect * tanHalfFov) + camUp.y * (ndcY * tanHalfFov)
        val dz = fwd.z + right.z * (ndcX * aspect * tanHalfFov) + camUp.z * (ndcY * tanHalfFov)
        return Ray3(eye, Vec3(dx, dy, dz).normalized(1e-6f, Vec3(1f, 0f, 0f)))
    }

    /** Cast a ray through the center of the viewport (used in Mouselook and with Gamepad Interact). */
    fun centerRay(eye: Vec3, lookAt: Vec3, fovYDegrees: Float = 60f, aspect: Float = 16f / 9f): Ray3 = screenToRay(0.5f, 0.5f, eye, lookAt, fovYDegrees = fovYDegrees, aspect = aspect)

    private class ObbCandidate(
        val obj: SimObject,
        val worldRot: Quat,
        val localOrigin: Vec3,
        val localDir: Vec3,
        val boxHit: BoxHit,
        val entryT: Float,
    )

    private fun defaultRiggedHalfExtents(obj: SimObject, scene: SceneStore): Vec3 {
        val rootScale = scene.animeshRoot(obj)?.scale
        val sx = maxOf(abs(obj.scale.x), rootScale?.let { abs(it.x) } ?: 0f)
        val sy = maxOf(abs(obj.scale.y), rootScale?.let { abs(it.y) } ?: 0f)
        val sz = maxOf(abs(obj.scale.z), rootScale?.let { abs(it.z) } ?: 0f)
        return Vec3(
            maxOf(DEFAULT_RIGGED_HALF_EXTENT_XY, sx * RIGGED_SCALE_EXTENT_PAD),
            maxOf(DEFAULT_RIGGED_HALF_EXTENT_XY, sy * RIGGED_SCALE_EXTENT_PAD),
            maxOf(DEFAULT_RIGGED_HALF_EXTENT_Z, sz * RIGGED_SCALE_EXTENT_PAD),
        )
    }

    /**
     * Intersect [ray] against all non-HUD world objects and avatars in [scene].
     * Optionally ignores [ignoreLocalId] (e.g. our own avatar in mouselook), skips any object or
     * avatar whose UUID (or ancestor linkset/avatar UUID) is in [derenderedIds], and uses
     * [geometryProvider] for exact per-face triangle hit testing.
     */
    fun pick(
        ray: Ray3,
        scene: SceneStore,
        ignoreLocalId: Long? = null,
        maxDistance: Float = MAX_PICK_DIST,
        geometryProvider: ((SimObject, Float) -> List<MeshFace>?)? = defaultGeometryProvider,
        transformProvider: ((SimObject) -> Pair<Vec3, Quat>?)? = null,
        isRiggedProvider: ((SimObject) -> Boolean)? = null,
        riggedHalfExtentsProvider: ((SimObject) -> Vec3?)? = null,
        derenderedIds: Set<UUID> = emptySet(),
        selfAvatarId: UUID? = null,
        ignoreAvatars: Boolean = false,
    ): PickHit? {
        val candidates = ArrayList<ObbCandidate>()

        for (obj in scene.queryPickCandidates(ray, MIN_PICK_DIST, maxDistance, ignoreLocalId)) {
            if (obj.localId == ignoreLocalId) continue
            if (ignoreAvatars && obj.isAvatar) continue
            if (derenderedIds.isNotEmpty() && AssetBlacklistStore.isObjectDerendered(obj, scene, derenderedIds, selfAvatarId)) {
                continue
            }
            // Skip HUD attachments (they live in 2D HUD pass).
            val attachRoot = scene.attachmentRoot(obj)
            if (attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint)) continue
            // Skip all avatar body attachments when ignoring avatars (e.g. double-tap landing pick).
            if (ignoreAvatars && attachRoot != null) continue
            // Skip our own body attachments if ignoring self avatar.
            if (ignoreLocalId != null && attachRoot != null && attachRoot.parentId == ignoreLocalId) continue

            val wt = transformProvider?.invoke(obj) ?: scene.worldTransform(obj) ?: continue
            val worldPos = wt.first
            val worldRot = wt.second
            val isRigged = !obj.isAvatar && isRiggedProvider?.invoke(obj) == true

            // Avatars use a realistic human torso/body OBB; rigged meshes use the posed avatar/animesh
            // envelope; rigid prims/meshes use their world scale (with a modest margin for shear/radiusOffset).
            val halfExtents = when {
                obj.isAvatar -> {
                    val h = obj.scale.z.coerceIn(0.6f, 4.0f)
                    Vec3(0.32f, 0.38f, h * 0.5f)
                }

                isRigged -> {
                    val fallback = defaultRiggedHalfExtents(obj, scene)
                    val posed = riggedHalfExtentsProvider?.invoke(obj)
                    if (posed != null &&
                        posed.x.isFinite() &&
                        posed.y.isFinite() &&
                        posed.z.isFinite() &&
                        posed.x > 0f &&
                        posed.y > 0f &&
                        posed.z > 0f
                    ) {
                        Vec3(
                            maxOf(fallback.x, posed.x),
                            maxOf(fallback.y, posed.y),
                            maxOf(fallback.z, posed.z),
                        )
                    } else {
                        fallback
                    }
                }

                else -> {
                    val pad = if (abs(obj.params.shearX) > 1e-4f || abs(obj.params.shearY) > 1e-4f || abs(obj.params.radiusOffset) > 1e-4f) 0.65f else 0.5f
                    Vec3(
                        (abs(obj.scale.x) * pad).coerceAtLeast(0.025f),
                        (abs(obj.scale.y) * pad).coerceAtLeast(0.025f),
                        (abs(obj.scale.z) * pad).coerceAtLeast(0.025f),
                    )
                }
            }

            // Quick bounding-sphere reject before transforming ray into local space.
            val toCenter = worldPos - ray.origin
            val proj = toCenter.dot(ray.dir)
            val boundRadiusSq = halfExtents.x * halfExtents.x + halfExtents.y * halfExtents.y + halfExtents.z * halfExtents.z
            val boundRadius = sqrt(boundRadiusSq)
            if (proj + boundRadius < MIN_PICK_DIST || proj - boundRadius > maxDistance) continue
            val perpSq = toCenter.dot(toCenter) - proj * proj
            if (perpSq > boundRadiusSq * 1.05f) continue

            // Transform ray into object's local frame using worldRot.inverse().
            val invRot = worldRot.inverse()
            val localOrigin = invRot.rotate(ray.origin - worldPos)
            val localDir = invRot.rotate(ray.dir)

            val boxHit = intersectBox(localOrigin, localDir, halfExtents) ?: continue
            if (boxHit.tMax < MIN_PICK_DIST || boxHit.tMin > maxDistance) continue
            val entryT = boxHit.tMin.coerceAtLeast(0f)
            candidates += ObbCandidate(obj, worldRot, localOrigin, localDir, boxHit, entryT)
        }

        if (candidates.isEmpty()) return null
        if (candidates.size > 1) {
            candidates.sortBy { it.entryT }
        }

        var best: PickHit? = null
        var bestDist = maxDistance
        var evaluated = 0

        for (cand in candidates) {
            if (cand.entryT >= bestDist) break
            if (evaluated >= MAX_TRIANGLE_CANDIDATES) break
            evaluated++

            val obj = cand.obj
            val faces = if (!obj.isAvatar && geometryProvider != null) {
                geometryProvider(obj, cand.entryT)
            } else {
                null
            }

            if (faces != null) {
                val triScale = if (isRiggedProvider?.invoke(obj) == true) Vec3(1f, 1f, 1f) else obj.scale
                val triHit = intersectMeshFaces(cand.localOrigin, cand.localDir, triScale, faces, bestDist)
                if (triHit != null) {
                    bestDist = triHit.t
                    val worldPt = ray.pointAt(triHit.t)
                    val localPt = Vec3(
                        cand.localOrigin.x + cand.localDir.x * triHit.t,
                        cand.localOrigin.y + cand.localDir.y * triHit.t,
                        cand.localOrigin.z + cand.localDir.z * triHit.t,
                    )
                    val uv = HudLayout.stCoords(triHit.u, triHit.v, obj.textures?.face(triHit.faceIndex))
                    val st = Vec3(triHit.u, triHit.v, 0f)
                    val worldNormal = if (triHit.localNormal != Vec3.ZERO) {
                        cand.worldRot.rotate(triHit.localNormal).normalized(1e-6f, Vec3.ZERO)
                    } else {
                        Vec3.ZERO
                    }
                    val worldBinormal = if (triHit.localBinormal != Vec3.ZERO) {
                        cand.worldRot.rotate(triHit.localBinormal).normalized(1e-6f, Vec3.ZERO)
                    } else {
                        Vec3.ZERO
                    }
                    best = PickHit(
                        obj = obj,
                        distance = triHit.t,
                        worldPoint = worldPt,
                        localPoint = localPt,
                        faceIndex = triHit.faceIndex,
                        uv = uv,
                        isAvatar = false,
                        fullId = obj.fullId,
                        st = st,
                        normal = worldNormal,
                        binormal = worldBinormal,
                    )
                }
                // Note: if faces are present and no triangle was hit (e.g. hollow opening, cut
                // prim, or mesh doorway), the ray passes cleanly through to objects behind it.
            } else {
                val t = cand.boxHit.t
                if (t >= MIN_PICK_DIST && t < bestDist) {
                    bestDist = t
                    val worldPt = ray.pointAt(t)
                    val localPt = Vec3(
                        cand.localOrigin.x + cand.localDir.x * t,
                        cand.localOrigin.y + cand.localDir.y * t,
                        cand.localOrigin.z + cand.localDir.z * t,
                    )
                    val uv = if (obj.isAvatar) {
                        Vec3(cand.boxHit.u, cand.boxHit.v, 0f)
                    } else {
                        HudLayout.stCoords(cand.boxHit.u, cand.boxHit.v, obj.textures?.face(cand.boxHit.faceIndex))
                    }
                    val st = Vec3(cand.boxHit.u, cand.boxHit.v, 0f)
                    val worldNormal = cand.worldRot.rotate(cand.boxHit.localNormal).normalized(1e-6f, Vec3.ZERO)
                    val worldBinormal = cand.worldRot.rotate(cand.boxHit.localBinormal).normalized(1e-6f, Vec3.ZERO)
                    best = PickHit(
                        obj = obj,
                        distance = t,
                        worldPoint = worldPt,
                        localPoint = localPt,
                        faceIndex = cand.boxHit.faceIndex,
                        uv = uv,
                        isAvatar = obj.isAvatar,
                        fullId = obj.fullId,
                        st = st,
                        normal = worldNormal,
                        binormal = worldBinormal,
                    )
                }
            }
        }
        return best
    }

    internal class TriHit(
        val t: Float,
        val faceIndex: Int,
        val u: Float,
        val v: Float,
        val localNormal: Vec3 = Vec3.ZERO,
        val localBinormal: Vec3 = Vec3.ZERO,
    )

    internal fun intersectMeshFaces(
        localOrigin: Vec3,
        localDir: Vec3,
        scale: Vec3,
        faces: List<MeshFace>,
        maxT: Float,
        minDist: Float = MIN_PICK_DIST,
    ): TriHit? {
        val sx = if (abs(scale.x) < 0.001f) if (scale.x < 0f) -0.001f else 0.001f else scale.x
        val sy = if (abs(scale.y) < 0.001f) if (scale.y < 0f) -0.001f else 0.001f else scale.y
        val sz = if (abs(scale.z) < 0.001f) if (scale.z < 0f) -0.001f else 0.001f else scale.z
        // Dividing both origin and direction by scale maps into unit [-0.5, 0.5] prim space
        // while preserving world-space ray distance parameter t!
        val ox = localOrigin.x / sx
        val oy = localOrigin.y / sy
        val oz = localOrigin.z / sz
        val dx = localDir.x / sx
        val dy = localDir.y / sy
        val dz = localDir.z / sz

        var bestT = maxT
        var bestFace = 0
        var bestU = 0f
        var bestV = 0f
        var bestHitFace: MeshFace? = null
        var bestI0 = 0
        var bestI1 = 0
        var bestI2 = 0
        var bestW0 = 0f
        var bestBu = 0f
        var bestBv = 0f
        var hitAny = false

        for (face in faces) {
            val pos = face.positions
            val uvs = face.uvs
            val idx = face.indices
            var i = 0
            while (i + 2 < idx.size) {
                val i0 = idx[i]
                val i1 = idx[i + 1]
                val i2 = idx[i + 2]
                val a = i0 * 3
                val b = i1 * 3
                val c = i2 * 3
                if (a + 2 < pos.size && b + 2 < pos.size && c + 2 < pos.size) {
                    val v0x = pos[a]
                    val v0y = pos[a + 1]
                    val v0z = pos[a + 2]
                    val e1x = pos[b] - v0x
                    val e1y = pos[b + 1] - v0y
                    val e1z = pos[b + 2] - v0z
                    val e2x = pos[c] - v0x
                    val e2y = pos[c + 1] - v0y
                    val e2z = pos[c + 2] - v0z

                    val px = dy * e2z - dz * e2y
                    val py = dz * e2x - dx * e2z
                    val pz = dx * e2y - dy * e2x
                    val det = e1x * px + e1y * py + e1z * pz
                    if (abs(det) >= 1e-8f) {
                        val invDet = 1f / det
                        val tx = ox - v0x
                        val ty = oy - v0y
                        val tz = oz - v0z
                        val bu = (tx * px + ty * py + tz * pz) * invDet
                        if (bu >= -1e-5f && bu <= 1f + 1e-5f) {
                            val qx = ty * e1z - tz * e1y
                            val qy = tz * e1x - tx * e1z
                            val qz = tx * e1y - ty * e1x
                            val bv = (dx * qx + dy * qy + dz * qz) * invDet
                            if (bv >= -1e-5f && bu + bv <= 1f + 1e-5f) {
                                val t = (e2x * qx + e2y * qy + e2z * qz) * invDet
                                if (t >= minDist && t < bestT) {
                                    bestT = t
                                    bestFace = face.faceIndex
                                    val w0 = 1f - bu - bv
                                    val uv0 = i0 * 2
                                    val uv1 = i1 * 2
                                    val uv2 = i2 * 2
                                    if (uv0 + 1 < uvs.size && uv1 + 1 < uvs.size && uv2 + 1 < uvs.size) {
                                        bestU = w0 * uvs[uv0] + bu * uvs[uv1] + bv * uvs[uv2]
                                        bestV = w0 * uvs[uv0 + 1] + bu * uvs[uv1 + 1] + bv * uvs[uv2 + 1]
                                    } else {
                                        bestU = bu.coerceIn(0f, 1f)
                                        bestV = bv.coerceIn(0f, 1f)
                                    }
                                    bestHitFace = face
                                    bestI0 = i0
                                    bestI1 = i1
                                    bestI2 = i2
                                    bestW0 = w0
                                    bestBu = bu
                                    bestBv = bv
                                    hitAny = true
                                }
                            }
                        }
                    }
                }
                i += 3
            }
        }
        if (!hitAny) return null
        val (localNormal, localBinormal) = computeTriangleSurfaceFrame(
            face = bestHitFace!!,
            i0 = bestI0,
            i1 = bestI1,
            i2 = bestI2,
            w0 = bestW0,
            bu = bestBu,
            bv = bestBv,
            sx = sx,
            sy = sy,
            sz = sz,
        )
        return TriHit(bestT, bestFace, bestU, bestV, localNormal, localBinormal)
    }

    private data class BoxHit(
        val t: Float,
        val tMin: Float,
        val tMax: Float,
        val faceIndex: Int,
        val u: Float,
        val v: Float,
        val localNormal: Vec3,
        val localBinormal: Vec3,
    )

    private fun intersectBox(origin: Vec3, dir: Vec3, half: Vec3): BoxHit? {
        var tMin = -Float.MAX_VALUE
        var tMax = Float.MAX_VALUE
        var minAxis = 0
        var minSign = 1
        var maxAxis = 0
        var maxSign = 1

        fun slab(o: Float, d: Float, h: Float, axis: Int): Boolean {
            if (abs(d) < 1e-7f) {
                return o >= -h && o <= h
            }
            val invD = 1f / d
            var t1 = (-h - o) * invD
            var t2 = (h - o) * invD
            var sEntry = -1
            var sExit = 1
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
                sEntry = 1
                sExit = -1
            }
            if (t1 > tMin) {
                tMin = t1
                minAxis = axis
                minSign = sEntry
            }
            if (t2 < tMax) {
                tMax = t2
                maxAxis = axis
                maxSign = sExit
            }
            return tMin <= tMax
        }

        if (!slab(origin.x, dir.x, half.x, 0)) return null
        if (!slab(origin.y, dir.y, half.y, 1)) return null
        if (!slab(origin.z, dir.z, half.z, 2)) return null
        if (tMax < 0f) return null

        val useMin = tMin >= MIN_PICK_DIST
        val t = if (useMin) tMin else tMax
        val hitAxis = if (useMin) minAxis else maxAxis
        val hitSign = if (useMin) minSign else maxSign
        val px = origin.x + dir.x * t
        val py = origin.y + dir.y * t
        val pz = origin.z + dir.z * t

        // Map hit slab to SL box face index (0=+Z top, 1=+X, 2=+Y, 3=-X, 4=-Y, 5=-Z bottom) + UV.
        val (face, u, v) = when (hitAxis) {
            2 -> if (hitSign > 0) {
                Triple(0, (px / (2f * half.x) + 0.5f).coerceIn(0f, 1f), (py / (2f * half.y) + 0.5f).coerceIn(0f, 1f))
            } else {
                Triple(5, (px / (2f * half.x) + 0.5f).coerceIn(0f, 1f), (py / (2f * half.y) + 0.5f).coerceIn(0f, 1f))
            }

            0 -> if (hitSign > 0) {
                Triple(1, (py / (2f * half.y) + 0.5f).coerceIn(0f, 1f), (pz / (2f * half.z) + 0.5f).coerceIn(0f, 1f))
            } else {
                Triple(3, (-py / (2f * half.y) + 0.5f).coerceIn(0f, 1f), (pz / (2f * half.z) + 0.5f).coerceIn(0f, 1f))
            }

            else -> if (hitSign > 0) {
                Triple(2, (-px / (2f * half.x) + 0.5f).coerceIn(0f, 1f), (pz / (2f * half.z) + 0.5f).coerceIn(0f, 1f))
            } else {
                Triple(4, (px / (2f * half.x) + 0.5f).coerceIn(0f, 1f), (pz / (2f * half.z) + 0.5f).coerceIn(0f, 1f))
            }
        }
        val (localNormal, localBinormal) = when (hitAxis) {
            2 -> Vec3(0f, 0f, hitSign.toFloat()) to Vec3(0f, 1f, 0f)
            0 -> Vec3(hitSign.toFloat(), 0f, 0f) to Vec3(0f, 0f, 1f)
            else -> Vec3(0f, hitSign.toFloat(), 0f) to Vec3(0f, 0f, 1f)
        }
        return BoxHit(t, tMin, tMax, face, u, v, localNormal, localBinormal)
    }
}
