package app.linkpoint.core.scene

import app.linkpoint.core.env.Water
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Killer Frost water prims, rendering rules (studio-plan/water-prims-format.md
 * §4; Phase 5 track, step (c)+(d)): the pure render decision for a marked
 * prim, computed from the [SimObject], its parsed [WaterPrimSettings], and
 * the region/parcel EEP [Water] the settings fall back to.
 *
 * The app renderer consumes [Plan.Water]: it hides the marked prim's own
 * faces, draws water on the surface faces at [Plan.Water.waterLevel], and —
 * for an untortured yaw-only box ([Plan.Water.isFiniteBox]) — draws the
 * finite water box with visible side walls down to the prim's bottom. The
 * prim itself stays in the scene graph for picking (touch/edit/right-click
 * still hit it); only its faces are hidden. [Plan.Displacer] is consumed
 * the same way: [displacerCut] resolves the prim to a world-space footprint
 * + Z range, [cutsForLevel] picks the cuts for one water level, and the
 * water renderers (region + prim water) cut those footprints out of the
 * water surface in water.mat, with the wake strength rippling the edge.
 *
 * The mesh handed in is the prim's local-frame geometry ([PrimVolume.build]
 * for parametric prims, the triangulated LlMesh/Sculpt supply for mesh/sculpt
 * prims: [PrimMesh.triangulated] — one [LlMesh] submesh face, and
 * [Sculpt.build]'s single grid face even more so, spans the whole shape, so
 * the surface test only means something per triangle; the triangulated mesh's
 * face indices are triangle ids, not SL face numbers). The surface/level math
 * here is shape-agnostic once the mesh arrives.
 *
 * "Scaled normal" (spec §4) is the face normal transformed by the
 * inverse-transpose of the prim's (diagonal) scale — the geometrically
 * correct normal transform for non-uniform scale — then normalised; a face
 * is a surface face when that z exceeds 0.5 ([WaterPrim.isSurfaceFace]).
 * For uniform scale this reduces to the raw local normal. The water level
 * is the top (max world Z) of the surface faces' vertices.
 *
 * "Camera inside" (spec §4, best-effort) is [isEyeInsideVolume]: the eye
 * is in the prim's water when it is inside the closed mesh (ray parity)
 * and below the water level. The app renderer swaps that prim's surface
 * to the underwater variant (underwater.mat with the prim's own fog)
 * while the eye is inside, unless the description sets `U0`.
 *
 * Unverified until a device/CI run proves it.
 */
object WaterPrimRender {

    sealed interface Plan {
        /** Not a water prim (unmarked, or no surface faces). */
        data object NotWater : Plan

        /** A displacer, not water: it cuts region water / water prims. */
        data class Displacer(val cut: DisplacerCut, val wakeStrength: Float?) : Plan

        data class Water(
            val objectId: UUID?,
            /** Face indices whose scaled normal z > 0.5 (local frame) — SL face
             * numbers for parametric prims, per-triangle ids for the
             * triangulated mesh/sculpt supply. */
            val surfaceFaceIndices: List<Int>,
            /** World Z of the top of the surface faces. */
            val waterLevel: Float,
            val params: ResolvedWaterParams,
            /** Untortured box rotated only around the vertical axis. */
            val isFiniteBox: Boolean,
            /** World-space AABB (minX, minY, minZ, maxX, maxY, maxZ); only for a finite box. */
            val boxBounds: FloatArray?,
            /** The prim flexes; the level is from the undeformed mesh until the flexi deform lands. */
            val isFlexible: Boolean,
        ) : Plan
    }

    /**
     * Effective water parameters for one prim: the description tokens win
     * where present, everything else falls back to the region/parcel EEP
     * water. Colour and clarity always come from face 0 (spec §2). The
     * renderer-specific keys S/W/O are consumed by WaterPrimRenderer via
     * WaterPrimWind (time scale on uTime, wind speed/rotation on the wave
     * directions); T is consumed as uTurbulence (small-wave boost in
     * water.mat, both paths); Y is consumed as uDynamicWaves (wave-time
     * gate in water.mat, both paths — Y = 0 freezes the wave field);
     * C is consumed as uCaustics (surface-caustic shimmer on the
     * refracted colour in water.mat, from the wave-field normal);
     * V is consumed as uVolumetric (sun-direction brightening of the
     * underwater fog in underwater.mat — the surface does not consume V);
     * R/D/P/a/b are resolved by WaterPrimRefraction into the
     * refraction plan the screen-sample pass consumes — water.mat samples
     * the RefractionPass texture with the resolved offset (SIMPLE: wave
     * normal; IOR: Snell-refracted ray), fogged toward the analytic tint
     * by the resolved depth D, with the per-channel dispersion spread P
     * (see the .mat comment for the trunk choices).
     */
    data class ResolvedWaterParams(
        val colour: Rgb,
        /** Face 0 alpha (spec §2): the wall colour's alpha — the plain prim's own side faces, as other viewers see them. */
        val wallAlpha: Float,
        val clarity: Float,
        val fogDensity: Float,
        val fogModifier: Float,
        val waveletNormalScale: FloatArray,
        val largeWaveDirection: FloatArray,
        val smallWaveDirection: FloatArray,
        val fresnelScale: Float,
        val fresnelOffset: Float,
        val refractionAbove: Float,
        val refractionBelow: Float,
        val blurMultiplier: Float,
        val normalMapId: UUID,
        val refractionMode: RefractionMode?,
        val refractionDepth: Float?,
        val dispersion: Float?,
        val windSpeed: Float?,
        val windRotation: Float?,
        val turbulence: Float?,
        val timeScale: Float?,
        val caustics: Float?,
        val volumetricLighting: Boolean?,
        val dynamicWaves: Boolean?,
        val underwaterEffect: Boolean?,
    )

    private const val EPS = 1e-4f

    /**
     * The render plan for a marked prim. [mesh] is the prim's local-frame
     * geometry: [PrimVolume.build] for parametric prims, the triangulated
     * LlMesh/Sculpt supply for mesh/sculpt prims (the caller resolves the
     * asset first; a mesh whose asset has not arrived yet is planned on a
     * later sync, not here). [worldPosition]/[worldRotation] are the prim's
     * region-space transform — for a root prim they are the object's own
     * position/rotation; for a child prim the caller must resolve the
     * linkset chain first, because the object fields are parent-relative.
     */
    fun planFor(
        obj: SimObject,
        settings: WaterPrimSettings,
        mesh: PrimMesh,
        eep: Water,
        worldPosition: Vec3 = obj.position,
        worldRotation: Quat = obj.rotation,
    ): Plan {
        if (settings.isDisplacer) return Plan.Displacer(settings.displacerCut, settings.wakeStrength)
        // Mesh/sculpt prims reach here with the triangulated supply (the
        // caller hands in PrimMesh.triangulated() of the LlMesh faces /
        // sculpt-map grid face), so the surface math below applies to them
        // exactly as to parametric prims. Only the finite-box rule stays
        // parametric: a mesh/sculpt prim's params are defaults, which would
        // false-positive as an untortured box, and its shape is the asset,
        // not the parametric volume.
        val surface = surfaceFaceIndices(mesh, obj.scale)
        if (surface.isEmpty()) return Plan.NotWater
        val level = waterLevel(mesh, surface, obj.scale, worldPosition, worldRotation)
        val finiteBox = obj.sculpt == null && isUntorturedBox(obj.params) && isYawOnly(worldRotation)
        val bounds = if (finiteBox) worldBounds(mesh, obj.scale, worldPosition, worldRotation) else null
        return Plan.Water(
            objectId = obj.fullId,
            surfaceFaceIndices = surface,
            waterLevel = level,
            params = resolveParams(settings, eep, obj.textures),
            isFiniteBox = finiteBox,
            boxBounds = bounds,
            isFlexible = obj.hasFlexible,
        )
    }

    /** Untortured box: square profile (low nibble 1, no hole), line path, everything else at default. */
    fun isUntorturedBox(p: PrimParams): Boolean = p.pathCurve == 0x10 && p.profileCurve == 1 &&
        p.pathBegin == 0f && p.pathEnd == 1f &&
        p.pathScaleX == 1f && p.pathScaleY == 1f &&
        p.shearX == 0f && p.shearY == 0f &&
        p.twist == 0f && p.twistBegin == 0f &&
        p.radiusOffset == 0f &&
        p.taperX == 0f && p.taperY == 0f &&
        p.revolutions == 1f && p.skew == 0f &&
        p.profileBegin == 0f && p.profileEnd == 1f && p.profileHollow == 0f

    /** True when the rotation is about the vertical (Z) axis only. */
    fun isYawOnly(q: Quat): Boolean = abs(q.x) < EPS && abs(q.y) < EPS

    /** Face indices whose scaled (inverse-transpose) mean normal has z > 0.5. */
    fun surfaceFaceIndices(mesh: PrimMesh, scale: Vec3): List<Int> {
        val out = ArrayList<Int>()
        for (face in mesh.faces) {
            val n = meanNormal(face) ?: continue
            val scaled = scaledNormal(n, scale)
            if (WaterPrim.isSurfaceFace(scaled.z)) out.add(face.faceIndex)
        }
        return out
    }

    /** Max world Z over the vertices of the given faces. */
    fun waterLevel(
        mesh: PrimMesh,
        surfaceFaces: List<Int>,
        scale: Vec3,
        worldPosition: Vec3,
        worldRotation: Quat,
    ): Float {
        val wanted = surfaceFaces.toSet()
        var top = Float.NEGATIVE_INFINITY
        for (face in mesh.faces) {
            if (face.faceIndex !in wanted) continue
            for (i in 0 until face.vertexCount) {
                val local = Vec3(face.positions[i * 3], face.positions[i * 3 + 1], face.positions[i * 3 + 2])
                val world = worldPosition + worldRotation.rotate(scaled(local, scale))
                if (world.z > top) top = world.z
            }
        }
        return top
    }

    /** World-space XY footprint of the water surface, as a de-indexed triangle soup at z = 0. */
    data class SurfaceGeometry(val positions: FloatArray, val indexCount: Int)

    /**
     * The surface faces' triangles in world space, projected to the XY plane
     * at z = 0: water.mat's vertex stage lifts every vertex to
     * [Plan.Water.waterLevel], so the mesh carries world XY only and the
     * entity transform stays identity (the region water quad works the same
     * way). A tilted top face projects to its footprint — the water surface
     * is flat at the plan's level by the spec's rule, whatever the prim's
     * tilt; overlapping projected triangles blend like the region water's
     * single quad. Empty indices fall back to the face's vertex order.
     */
    fun surfaceFootprint(
        plan: Plan.Water,
        mesh: PrimMesh,
        worldPosition: Vec3,
        worldRotation: Quat,
        scale: Vec3,
    ): SurfaceGeometry {
        val wanted = plan.surfaceFaceIndices.toSet()
        val positions = ArrayList<Float>()
        for (face in mesh.faces) {
            if (face.faceIndex !in wanted) continue
            val idx = if (face.indices.isNotEmpty()) face.indices else IntArray(face.vertexCount) { it }
            for (vi in idx) {
                val local = Vec3(face.positions[vi * 3], face.positions[vi * 3 + 1], face.positions[vi * 3 + 2])
                val world = worldPosition + worldRotation.rotate(scaled(local, scale))
                positions += world.x
                positions += world.y
                positions += 0f
            }
        }
        val out = positions.toFloatArray()
        return SurfaceGeometry(out, out.size / 3)
    }

    /** The four side walls of a finite water box, as a de-indexed triangle soup in world space. */
    data class WallGeometry(
        val positions: FloatArray,
        val normals: FloatArray,
        val uvs: FloatArray,
        val indexCount: Int,
    )

    /**
     * The side walls of a finite water box (spec §4: "visible side walls"):
     * the four vertical faces of the box, from its bottom to the water
     * level, in world space. Only [Plan.Water.isFiniteBox] plans have walls
     * — any other shape returns an empty geometry (indexCount 0).
     *
     * The walls are built from the mesh's local bounds, NOT the plan's
     * world AABB: a yaw-rotated box's AABB is wider than the box itself, so
     * AABB walls would float outside the prim. Each wall is two triangles
     * (6 vertices, 24 total); the top edge sits at the plan's water level
     * and the bottom edge at the box's world-space bottom; uvs run 0..1
     * across each wall and 0 at the bottom to 1 at the top.
     *
     * Normals point outward from the box centre, so the lighting stays
     * right under a mirrored (negative-scale) box too. Walls whose width
     * or height is ~0 are skipped — they are invisible anyway — and a box
     * whose bottom is at or above its water level (a mirrored box) has no
     * walls at all.
     */
    fun wallGeometry(
        plan: Plan.Water,
        mesh: PrimMesh,
        worldPosition: Vec3,
        worldRotation: Quat,
        scale: Vec3,
    ): WallGeometry {
        if (!plan.isFiniteBox) return WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        val b = mesh.bounds() ?: return WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        val topZ = plan.waterLevel
        val bottomZ = worldPosition.z + b[2] * scale.z
        if (bottomZ >= topZ) return WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        // Footprint corners in world space (yaw-only rotation leaves z
        // alone, so the corners are computed at local z = 0 and take their
        // z from bottomZ/topZ): (minX,minY), (maxX,minY), (maxX,maxY),
        // (minX,maxY).
        val footprint = Array(4) { i ->
            val lx = if (i == 0 || i == 3) b[0] else b[3]
            val ly = if (i == 0 || i == 1) b[1] else b[4]
            val w = worldPosition + worldRotation.rotate(Vec3(lx * scale.x, ly * scale.y, 0f))
            Vec3(w.x, w.y, 0f)
        }
        val cx = footprint.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = footprint.sumOf { it.y.toDouble() }.toFloat() / 4f
        // Walls as (from, to) footprint pairs for the bottom edge, ordered
        // so the quad is CCW seen from outside: y=min (fp0→fp1), y=max
        // (fp2→fp3), x=max (fp1→fp2), x=min (fp3→fp0). Each wall's four
        // vertices are (from,bottom), (to,bottom), (to,top), (from,top).
        val walls = arrayOf(0 to 1, 2 to 3, 1 to 2, 3 to 0)
        val positions = ArrayList<Float>()
        val normals = ArrayList<Float>()
        val uvs = ArrayList<Float>()
        for ((from, to) in walls) {
            val c0 = footprint[from]
            val c1 = footprint[to]
            // Skip a degenerate wall (zero width): it has no visible area
            // and its outward normal would be undefined.
            val wdx = c1.x - c0.x
            val wdy = c1.y - c0.y
            if (wdx * wdx + wdy * wdy < 1e-12f) continue
            val midX = (c0.x + c1.x) / 2f
            val midY = (c0.y + c1.y) / 2f
            var nx = midX - cx
            var ny = midY - cy
            val len = sqrt(nx * nx + ny * ny)
            if (len < 1e-6f) continue
            nx /= len
            ny /= len
            // (bottom-left, bottom-right, top-right, top-left) as
            // (bl, br, tr, tl); triangles (bl, br, tr) + (bl, tr, tl).
            val verts = arrayOf(
                Triple(c0.x, c0.y, bottomZ),
                Triple(c1.x, c1.y, bottomZ),
                Triple(c1.x, c1.y, topZ),
                Triple(c0.x, c0.y, topZ),
            )
            val vertUvs = arrayOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)
            for (vi in intArrayOf(0, 1, 2, 0, 2, 3)) {
                val v = verts[vi]
                positions += v.first
                positions += v.second
                positions += v.third
                normals += nx
                normals += ny
                normals += 0f
                uvs += vertUvs[vi].first
                uvs += vertUvs[vi].second
            }
        }
        val pos = positions.toFloatArray()
        return WallGeometry(pos, normals.toFloatArray(), uvs.toFloatArray(), pos.size / 3)
    }

    /** True when [point] lies inside or on the boundary of the world-space AABB `(minX, minY, minZ, maxX, maxY, maxZ)`. */
    fun isPointInsideAabb(point: Vec3, aabb: FloatArray): Boolean = aabb.size >= 6 &&
        point.x >= aabb[0] && point.x <= aabb[3] &&
        point.y >= aabb[1] && point.y <= aabb[4] &&
        point.z >= aabb[2] && point.z <= aabb[5]

    /**
     * Best-effort "camera inside" test (spec §4): is the eye inside this
     * prim's water volume — inside the closed mesh (ray parity) and below
     * the water level? The ray is cast from the eye along one fixed tilted
     * direction and the triangle crossings counted (Möller–Trumbore); an
     * odd count means inside. The tilt keeps the ray off the axis-aligned
     * face planes and away from shared edges, where a ray through an edge
     * would count twice and flip the parity — the spec marks the whole
     * test best-effort, and a hollow prim's core correctly reads as
     * outside (the ray crosses the inner wall and the outer wall).
     * The eye at or above the level is never inside, whatever the mesh
     * says — the water only fills up to the level.
     *
     * When [worldAabb] (6 floats: `minX, minY, minZ, maxX, maxY, maxZ`) is
     * provided, eyes outside the AABB are rejected in constant time without
     * iterating mesh triangles. When omitted, [worldBounds] is computed first
     * so eyes outside the prim's bounds still skip Möller–Trumbore tests.
     */
    fun isEyeInsideVolume(
        mesh: PrimMesh,
        eye: Vec3,
        waterLevel: Float,
        worldPosition: Vec3,
        worldRotation: Quat,
        scale: Vec3,
        worldAabb: FloatArray? = null,
    ): Boolean {
        if (eye.z >= waterLevel) return false
        val bounds = worldAabb ?: worldBounds(mesh, scale, worldPosition, worldRotation) ?: return false
        if (!isPointInsideAabb(eye, bounds)) return false
        val dir = Vec3(1f, 0.317f, 0.113f).normalized()
        var crossings = 0
        for (face in mesh.faces) {
            val idx = if (face.indices.isNotEmpty()) face.indices else IntArray(face.vertexCount) { it }
            var i = 0
            while (i + 2 < idx.size) {
                val a = worldVertex(face, idx[i], scale, worldPosition, worldRotation)
                val b = worldVertex(face, idx[i + 1], scale, worldPosition, worldRotation)
                val c = worldVertex(face, idx[i + 2], scale, worldPosition, worldRotation)
                if (rayHitsTriangle(eye, dir, a, b, c)) crossings++
                i += 3
            }
        }
        return crossings % 2 == 1
    }

    /** Möller–Trumbore: does the ray from [origin] along [dir] hit the triangle [a]/[b]/[c] ahead of the origin? */
    private fun rayHitsTriangle(origin: Vec3, dir: Vec3, a: Vec3, b: Vec3, c: Vec3): Boolean {
        val e1 = b - a
        val e2 = c - a
        val p = dir.cross(e2)
        val det = e1.dot(p)
        if (abs(det) < 1e-8f) return false
        val invDet = 1f / det
        val t = origin - a
        val u = t.dot(p) * invDet
        if (u < 0f || u > 1f) return false
        val q = t.cross(e1)
        val v = dir.dot(q) * invDet
        if (v < 0f || u + v > 1f) return false
        return e2.dot(q) * invDet > 1e-4f
    }

    /** One mesh vertex in world space (local → scaled → rotated → translated). */
    private fun worldVertex(face: MeshFace, vi: Int, scale: Vec3, worldPosition: Vec3, worldRotation: Quat): Vec3 {
        val local = Vec3(face.positions[vi * 3], face.positions[vi * 3 + 1], face.positions[vi * 3 + 2])
        return worldPosition + worldRotation.rotate(scaled(local, scale))
    }

    /** World-space AABB of the mesh: the 8 corners of the local bounds, scaled, rotated, translated. */
    fun worldBounds(mesh: PrimMesh, scale: Vec3, worldPosition: Vec3, worldRotation: Quat): FloatArray? {
        val b = mesh.bounds() ?: return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (cx in 0..1) {
            for (cy in 0..1) {
                for (cz in 0..1) {
                    val local = Vec3(
                        if (cx == 0) b[0] else b[3],
                        if (cy == 0) b[1] else b[4],
                        if (cz == 0) b[2] else b[5],
                    )
                    val w = worldPosition + worldRotation.rotate(scaled(local, scale))
                    if (w.x < minX) minX = w.x
                    if (w.y < minY) minY = w.y
                    if (w.z < minZ) minZ = w.z
                    if (w.x > maxX) maxX = w.x
                    if (w.y > maxY) maxY = w.y
                    if (w.z > maxZ) maxZ = w.z
                }
            }
        }
        return floatArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
    }

    /** Water.mat carries this many displacer slots (uDisplacerRect0..3, §3 `d`/`x`/`k`). */
    const val MAX_DISPLACERS = 4

    /**
     * One displacer cut, resolved to world space: the prim's world-space XY
     * footprint as an AABB (minX, minY, maxX, maxY), its world Z range, what
     * it cuts, and its wake strength (spec §3, `d`/`x`/`k`).
     *
     * The footprint is the world AABB of the prim's mesh bounds — for a
     * yaw-rotated box that is wider than the box itself, so the cut covers a
     * slightly larger rectangle than the prim (same caveat as
     * [Plan.Water.boxBounds]; the walls in [wallGeometry] are built from the
     * true corners instead). The cut applies to a water surface at level L
     * only when the prim's Z range straddles L (zMin < L < zMax): a hull
     * sitting in the water cuts it, a prim floating above it or sunk below
     * it does not. The displacer prim's own faces stay drawn — it is a
     * normal prim, not water — and it stays pickable.
     */
    data class DisplacerCutGeometry(
        val rect: FloatArray, // minX, minY, maxX, maxY (world XY)
        val zMin: Float,
        val zMax: Float,
        val cut: DisplacerCut,
        /** Wake strength `k` (spec §3, 0..10); 0 when the description has no `k`. */
        val wakeStrength: Float,
    )

    /** World-space cut geometry for a displacer prim, or null when the prim has no usable bounds. */
    fun displacerCut(
        obj: SimObject,
        settings: WaterPrimSettings,
        mesh: PrimMesh,
        worldPosition: Vec3 = obj.position,
        worldRotation: Quat = obj.rotation,
        scale: Vec3 = obj.scale,
    ): DisplacerCutGeometry? {
        val b = worldBounds(mesh, scale, worldPosition, worldRotation) ?: return null
        return DisplacerCutGeometry(
            rect = floatArrayOf(b[0], b[1], b[3], b[4]),
            zMin = b[2],
            zMax = b[5],
            cut = settings.displacerCut,
            wakeStrength = settings.wakeStrength ?: 0f,
        )
    }

    /**
     * The displacers that cut the water surface at [waterLevel], most
     * significant first (largest footprint area), capped at [max]
     * ([MAX_DISPLACERS] — the water.mat uniform slots). [want] is the water
     * kind: REGION takes cuts of REGION/BOTH, PRIMS takes PRIMS/BOTH (BOTH
     * and NONE are not valid `want` values and match nothing). A displacer
     * counts only when its Z range straddles the level.
     */
    fun cutsForLevel(
        cuts: List<DisplacerCutGeometry>,
        waterLevel: Float,
        want: DisplacerCut,
        max: Int = MAX_DISPLACERS,
    ): List<DisplacerCutGeometry> = cuts.filter { c ->
        (want == DisplacerCut.REGION && (c.cut == DisplacerCut.REGION || c.cut == DisplacerCut.BOTH)) ||
            (want == DisplacerCut.PRIMS && (c.cut == DisplacerCut.PRIMS || c.cut == DisplacerCut.BOTH))
    }.filter { it.zMin < waterLevel && it.zMax > waterLevel }
        .sortedByDescending { (it.rect[2] - it.rect[0]) * (it.rect[3] - it.rect[1]) }
        .take(max)

    /** Description tokens over EEP water; colour/clarity from face 0 (spec §2–§3). */
    fun resolveParams(settings: WaterPrimSettings, eep: Water, entry: TextureEntry?): ResolvedWaterParams {
        val clarity = WaterPrim.clarityFromEntry(entry)
        return ResolvedWaterParams(
            colour = WaterPrim.faceZeroRgb(entry),
            wallAlpha = WaterPrim.faceZeroAlpha(entry),
            clarity = clarity,
            fogDensity = WaterPrim.fogDensityFromClarity(clarity),
            fogModifier = settings.underwaterFogModifier ?: eep.fogMod.toFloat(),
            waveletNormalScale = settings.waveletNormalScale ?: eep.normalScale.map { it.toFloat() }.toFloatArray(),
            largeWaveDirection = settings.largeWaveDirection ?: eep.wave1Direction.map { it.toFloat() }.toFloatArray(),
            smallWaveDirection = settings.smallWaveDirection ?: eep.wave2Direction.map { it.toFloat() }.toFloatArray(),
            fresnelScale = settings.fresnel?.getOrNull(0) ?: eep.fresnelScale.toFloat(),
            fresnelOffset = settings.fresnel?.getOrNull(1) ?: eep.fresnelOffset.toFloat(),
            refractionAbove = settings.refractionAbove ?: eep.scaleAbove.toFloat(),
            refractionBelow = settings.refractionBelow ?: eep.scaleBelow.toFloat(),
            blurMultiplier = settings.blurMultiplier ?: eep.blurMultiplier.toFloat(),
            normalMapId = settings.normalMapId ?: eep.normalMap,
            refractionMode = settings.refractionMode,
            refractionDepth = settings.refractionDepth,
            dispersion = settings.dispersion,
            windSpeed = settings.windSpeed,
            windRotation = settings.windRotation,
            turbulence = settings.turbulence,
            timeScale = settings.timeScale,
            caustics = settings.caustics,
            volumetricLighting = settings.volumetricLighting,
            dynamicWaves = settings.dynamicWaves,
            underwaterEffect = settings.underwaterEffect,
        )
    }

    /** Mean of the face's vertex normals, or null when the face has no vertices. */
    private fun meanNormal(face: MeshFace): Vec3? {
        if (face.vertexCount == 0) return null
        var x = 0f
        var y = 0f
        var z = 0f
        for (i in 0 until face.vertexCount) {
            x += face.normals[i * 3]
            y += face.normals[i * 3 + 1]
            z += face.normals[i * 3 + 2]
        }
        return Vec3(x, y, z).normalized()
    }

    /** Inverse-transpose normal transform for a diagonal scale (guarded against a zero axis). */
    private fun scaledNormal(n: Vec3, scale: Vec3): Vec3 {
        val sx = if (abs(scale.x) < 1e-6f) 1e-6f else scale.x
        val sy = if (abs(scale.y) < 1e-6f) 1e-6f else scale.y
        val sz = if (abs(scale.z) < 1e-6f) 1e-6f else scale.z
        return Vec3(n.x / sx, n.y / sy, n.z / sz).normalized()
    }

    private fun scaled(v: Vec3, scale: Vec3): Vec3 = Vec3(v.x * scale.x, v.y * scale.y, v.z * scale.z)
}
