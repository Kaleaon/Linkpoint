package app.linkpoint.core.scene

import java.util.EnumMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Geometry for one face of a prim, in the prim's unit space (multiply by the object scale to place it). */
class MeshFace(
    val faceIndex: Int,
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val indices: IntArray,
    /** Rigged meshes only: four joint indices per vertex (into [MeshSkin.jointNames]); unused slots are 0 with weight 0. */
    val skinJoints: IntArray? = null,
    /** Rigged meshes only: four weights per vertex, normalised to sum to 1 (all zero for a vertex with no influence). */
    val skinWeights: FloatArray? = null,
) {
    val vertexCount: Int get() = positions.size / 3
    val isRigged: Boolean get() = skinJoints != null && skinWeights != null
}

class PrimMesh(val faces: List<MeshFace>) {
    /** Axis-aligned bounds as (minX, minY, minZ, maxX, maxY, maxZ), or null when empty. */
    fun bounds(): FloatArray? {
        var any = false
        val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (f in faces) {
            for (i in 0 until f.vertexCount) {
                any = true
                for (a in 0..2) {
                    val v = f.positions[i * 3 + a]
                    if (v < b[a]) b[a] = v
                    if (v > b[a + 3]) b[a + 3] = v
                }
            }
        }
        return if (any) b else null
    }

    /**
     * One [MeshFace] per triangle, each with a fresh sequential faceIndex
     * and indices (0, 1, 2). The mesh/sculpt supply needs this: one
     * [LlMesh] submesh face — and [Sculpt.build]'s single grid face even
     * more so — spans the whole shape, so a per-face mean normal is
     * meaningless there; the triangle is the unit whose normal points up
     * or not (water-prims-format.md §4). The sequential indices are
     * triangle ids, NOT the source SL face numbers — [WaterPrimRender]
     * treats them as the surface units, and nothing downstream reads
     * them as SL faces (face-0 colour comes from the [TextureEntry],
     * hiding is by localId). Skin joints/weights are dropped: a water
     * plan is computed on the bind pose, and rigged water is out of
     * scope. Triangles with an out-of-range index are dropped (the
     * decoders already filter, this is defence in depth); degenerate
     * (zero-area) triangles are kept — they contribute no area to a
     * footprint and their vertices are real mesh vertices.
     */
    fun triangulated(): PrimMesh {
        val out = ArrayList<MeshFace>()
        var next = 0
        for (face in faces) {
            val idx = if (face.indices.isNotEmpty()) face.indices else IntArray(face.vertexCount) { it }
            var i = 0
            while (i + 2 < idx.size) {
                val a = idx[i]
                val b = idx[i + 1]
                val c = idx[i + 2]
                if (a in 0 until face.vertexCount && b in 0 until face.vertexCount && c in 0 until face.vertexCount) {
                    out += MeshFace(
                        next++,
                        floatArrayOf(
                            face.positions[a * 3], face.positions[a * 3 + 1], face.positions[a * 3 + 2],
                            face.positions[b * 3], face.positions[b * 3 + 1], face.positions[b * 3 + 2],
                            face.positions[c * 3], face.positions[c * 3 + 1], face.positions[c * 3 + 2],
                        ),
                        floatArrayOf(
                            face.normals[a * 3], face.normals[a * 3 + 1], face.normals[a * 3 + 2],
                            face.normals[b * 3], face.normals[b * 3 + 1], face.normals[b * 3 + 2],
                            face.normals[c * 3], face.normals[c * 3 + 1], face.normals[c * 3 + 2],
                        ),
                        floatArrayOf(
                            face.uvs[a * 2],
                            face.uvs[a * 2 + 1],
                            face.uvs[b * 2],
                            face.uvs[b * 2 + 1],
                            face.uvs[c * 2],
                            face.uvs[c * 2 + 1],
                        ),
                        intArrayOf(0, 1, 2),
                    )
                }
                i += 3
            }
        }
        return PrimMesh(out)
    }
}

/**
 * Builds prim geometry the way Second Life defines it: a 2D profile (circle, square, triangle,
 * half circle) swept along a path (line or circle), with cuts, hollow, twist, taper, top size,
 * shear and revolutions. Face indices follow Second Life `LLVolume` contiguous numbering:
 * linear paths emit path end, outer sides, path begin, inner side, and profile cuts; circular
 * paths emit outer sides, inner side, profile cuts, path end, and path begin.
 *
 * The circular-path hole-size mapping remains an approximation.
 */
object PrimVolume {
    private enum class FaceRole {
        PATH_END,
        OUTER_SIDE_0,
        OUTER_SIDE_1,
        OUTER_SIDE_2,
        OUTER_SIDE_3,
        PATH_BEGIN,
        INNER_SIDE,
        PROFILE_CUT_A,
        PROFILE_CUT_B,
    }

    private val LINEAR_FACE_ORDER = listOf(
        FaceRole.PATH_END,
        FaceRole.OUTER_SIDE_0,
        FaceRole.OUTER_SIDE_1,
        FaceRole.OUTER_SIDE_2,
        FaceRole.OUTER_SIDE_3,
        FaceRole.PATH_BEGIN,
        FaceRole.INNER_SIDE,
        FaceRole.PROFILE_CUT_A,
        FaceRole.PROFILE_CUT_B,
    )

    private val CIRCULAR_FACE_ORDER = listOf(
        FaceRole.OUTER_SIDE_0,
        FaceRole.OUTER_SIDE_1,
        FaceRole.OUTER_SIDE_2,
        FaceRole.OUTER_SIDE_3,
        FaceRole.INNER_SIDE,
        FaceRole.PROFILE_CUT_A,
        FaceRole.PROFILE_CUT_B,
        FaceRole.PATH_END,
        FaceRole.PATH_BEGIN,
    )

    private fun outerSideRole(edgeIndex: Int): FaceRole = when (edgeIndex) {
        0 -> FaceRole.OUTER_SIDE_0
        1 -> FaceRole.OUTER_SIDE_1
        2 -> FaceRole.OUTER_SIDE_2
        3 -> FaceRole.OUTER_SIDE_3
        else -> error("Unsupported outer side index: $edgeIndex")
    }

    private class V2(val x: Float, val y: Float)

    private class Loop(
        val pts: List<V2>,
        /** Face role of the segment leaving point j (towards j+1, wrapping for closed loops). */
        val face: Array<FaceRole>,
        /** Whether point j blends smoothly between its two segments. */
        val smooth: BooleanArray,
        val closed: Boolean,
    )

    private class Step(val ox: Float, val oy: Float, val oz: Float, val xx: Float, val xy: Float, val xz: Float, val yx: Float, val yy: Float, val yz: Float, val sx: Float, val sy: Float, val twist: Float, val t: Float)

    // ---- profile shapes ---------------------------------------------------------------------------

    private fun polygon(kind: Int): List<V2>? = when (kind) {
        1 -> listOf(V2(-.5f, -.5f), V2(.5f, -.5f), V2(.5f, .5f), V2(-.5f, .5f))
        2 -> listOf(V2(-.5f, -.5f), V2(.5f, -.5f), V2(0f, .5f))
        3 -> listOf(V2(-.5f, -.433f), V2(.5f, -.433f), V2(0f, .433f))
        4 -> listOf(V2(-.5f, -.5f), V2(.5f, -.5f), V2(-.5f, .5f))
        else -> null // 0 circle, 5 half circle
    }

    private fun cum(poly: List<V2>): FloatArray {
        val c = FloatArray(poly.size + 1)
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            c[i + 1] = c[i] + sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
        }
        return c
    }

    private fun pointAt(kind: Int, s: Float): V2 {
        val poly = polygon(kind)
        if (poly == null) {
            if (kind == 5) {
                val a = (-0.5 + s) * PI
                return V2((0.5 * cos(a)).toFloat(), (0.5 * sin(a)).toFloat())
            }
            val a = 2.0 * PI * s
            return V2((0.5 * cos(a)).toFloat(), (0.5 * sin(a)).toFloat())
        }
        val c = cum(poly)
        val d = s * c.last()
        var i = 0
        while (i < poly.size - 1 && d > c[i + 1]) i++
        val seg = c[i + 1] - c[i]
        val f = if (seg > 0f) ((d - c[i]) / seg).coerceIn(0f, 1f) else 0f
        val a = poly[i]
        val b = poly[(i + 1) % poly.size]
        return V2(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
    }

    private fun edgeAt(kind: Int, s: Float): Int {
        val poly = polygon(kind) ?: return 0
        val c = cum(poly)
        val d = s * c.last()
        var i = 0
        while (i < poly.size - 1 && d >= c[i + 1] - 1e-6f) i++
        return i
    }

    private fun corners(kind: Int): List<Float> {
        val poly = polygon(kind) ?: return emptyList()
        val c = cum(poly)
        return (0 until poly.size).map { c[it] / c.last() }
    }

    // ---- profile loops ----------------------------------------------------------------------------

    private class Profile(val loops: List<Loop>, val hollow: Boolean, val open: Boolean, val halfCircle: Boolean)

    private fun profile(p: PrimParams, detail: Int): Profile {
        val kind = p.profileCurve and 0x0F
        val holeKind = when (p.profileCurve and 0xF0) {
            0x10 -> 0
            0x20 -> 1
            0x30 -> 2
            else -> kind
        }
        val b = p.profileBegin.coerceIn(0f, 0.99f)
        val e = p.profileEnd.coerceIn(b + 0.01f, 1f)
        val poly = polygon(kind)
        val full = b <= 1e-4f && e >= 0.9999f
        val hollowAmt = if (p.profileHollow > 0.001f) p.profileHollow.coerceIn(0f, 0.95f) else 0f

        if (kind == 5) {
            val n = max(3, ceil(detail / 2.0 * (e - b)).toInt() + 1)
            val pts = (0 until n).map { pointAt(5, b + (e - b) * it / (n - 1)) }
            val outerLoop = Loop(
                pts,
                Array(n) { FaceRole.OUTER_SIDE_0 },
                BooleanArray(n) { it in 1 until n - 1 },
                false,
            )
            val cutBegin = b > 1e-4f
            val cutEnd = e < 0.9999f
            val loops = ArrayList<Loop>(4)
            loops += outerLoop
            if (hollowAmt <= 0f) {
                if (cutBegin) {
                    loops += Loop(
                        listOf(V2(0f, 0f), pts.first()),
                        Array(2) { FaceRole.PROFILE_CUT_A },
                        booleanArrayOf(false, false),
                        false,
                    )
                }
                if (cutEnd) {
                    loops += Loop(
                        listOf(pts.last(), V2(0f, 0f)),
                        Array(2) { FaceRole.PROFILE_CUT_B },
                        booleanArrayOf(false, false),
                        false,
                    )
                }
                return Profile(loops, false, true, true)
            }
            val innerPts = pts.asReversed().map { V2(it.x * hollowAmt, it.y * hollowAmt) }
            val innerLoop = Loop(
                innerPts,
                Array(n) { FaceRole.INNER_SIDE },
                BooleanArray(n) { it in 1 until n - 1 },
                false,
            )
            loops += innerLoop
            if (cutBegin) {
                loops += Loop(
                    listOf(innerPts.last(), pts.first()),
                    Array(2) { FaceRole.PROFILE_CUT_A },
                    booleanArrayOf(false, false),
                    false,
                )
            }
            if (cutEnd) {
                loops += Loop(
                    listOf(pts.last(), innerPts.first()),
                    Array(2) { FaceRole.PROFILE_CUT_B },
                    booleanArrayOf(false, false),
                    false,
                )
            }
            return Profile(loops, true, true, true)
        }

        // Sample parameters along the perimeter: ends, corners of either shape, and arc samples for circles.
        val ss = sortedSetOf(b, e)
        for (c in corners(kind)) if (c > b + 1e-5f && c < e - 1e-5f) ss += c
        if (hollowAmt > 0f) for (c in corners(holeKind)) if (c > b + 1e-5f && c < e - 1e-5f) ss += c
        if (kind == 0 || (hollowAmt > 0f && holeKind == 0)) {
            val n = max(2, ceil(detail * (e - b)).toInt())
            for (i in 1 until n) ss += b + (e - b) * i / n
        }
        var sList = ss.toList()
        if (full) sList = sList.dropLast(1) // closed loop: do not repeat the first point

        val outer = sList.map { pointAt(kind, it) }
        val outerCorners = corners(kind)
        fun edgeFace(s0: Float, s1: Float) = outerSideRole(if (poly == null) 0 else edgeAt(kind, (s0 + s1) / 2f))
        val nSeg = if (full) sList.size else sList.size - 1
        val outerFace = Array(sList.size) { j ->
            if (j < nSeg) edgeFace(sList[j], if (j + 1 < sList.size) sList[j + 1] else e) else FaceRole.OUTER_SIDE_0
        }
        fun smoothOuter(j: Int): Boolean {
            val s = sList[j]
            if (!full && (j == 0 || j == sList.size - 1)) return false
            return poly == null || outerCorners.none { abs(it - s) < 1e-5f }
        }

        if (hollowAmt <= 0f) {
            if (full) {
                return Profile(listOf(Loop(outer, outerFace, BooleanArray(outer.size) { smoothOuter(it) }, true)), false, false, false)
            }
            // Pie: centre point plus the arc, closed through the centre; the two straight edges are the cut faces.
            val pts = listOf(V2(0f, 0f)) + outer
            val face = Array(pts.size) { j ->
                when {
                    j == 0 -> FaceRole.PROFILE_CUT_A
                    j < outer.size -> outerFace[j - 1]
                    else -> FaceRole.PROFILE_CUT_B
                }
            }
            val smooth = BooleanArray(pts.size) { it != 0 && smoothOuter(it - 1) }
            return Profile(listOf(Loop(pts, face, smooth, true)), false, true, false)
        }

        val holeSc = hollowAmt
        val inner = sList.map { s -> pointAt(holeKind, s).let { V2(it.x * holeSc, it.y * holeSc) } }
        fun smoothInner(j: Int): Boolean = if (!full && (j == 0 || j == sList.size - 1)) false else holeKind == 0 || corners(holeKind).none { abs(it - sList[j]) < 1e-5f }
        if (full) {
            val rev = inner.reversed()
            return Profile(
                listOf(
                    Loop(outer, outerFace, BooleanArray(outer.size) { smoothOuter(it) }, true),
                    Loop(rev, Array(rev.size) { FaceRole.INNER_SIDE }, BooleanArray(rev.size) { smoothInner(rev.size - 1 - it) }, true),
                ),
                true,
                false,
                false,
            )
        }
        // Open and hollow: outer arc forward, a cut edge, inner arc backward, a cut edge back to the start.
        val pts = outer + inner.reversed()
        val k = outer.size
        val face = Array(pts.size) { j ->
            when {
                j < k - 1 -> outerFace[j]
                j == k - 1 -> FaceRole.PROFILE_CUT_B
                j < pts.size - 1 -> FaceRole.INNER_SIDE
                else -> FaceRole.PROFILE_CUT_A
            }
        }
        val smooth = BooleanArray(pts.size) { j -> if (j < k) smoothOuter(j) else smoothInner(pts.size - 1 - j) }
        return Profile(listOf(Loop(pts, face, smooth, true)), true, true, false)
    }

    // ---- paths ------------------------------------------------------------------------------------

    private fun taperScale(taper: Float, t: Float) = if (taper >= 0f) 1f + (1f - taper - 1f) * t else (1f + taper) + (1f - (1f + taper)) * t

    private fun path(p: PrimParams, kind: Int, halfCircle: Boolean, detail: Int): Triple<List<Step>, Boolean, Boolean> {
        val b = p.pathBegin.coerceIn(0f, 0.99f)
        val e = p.pathEnd.coerceIn(b + 0.01f, 1f)
        val twistSpan = abs(p.twist - p.twistBegin) * PI.toFloat()
        val circle2 = (p.pathCurve and 0xF0) == 0x30
        val circle = (p.pathCurve and 0xF0) == 0x20 || circle2
        if (!circle) {
            val n = 2 + ceil(twistSpan / (PI / 12)).toInt().coerceAtMost(48)
            val steps = (0 until n).map { k ->
                val t = b + (e - b) * k / (n - 1)
                Step(
                    p.shearX * (t - 0.5f), p.shearY * (t - 0.5f), t - 0.5f, 1f, 0f, 0f, 0f, 1f, 0f,
                    taperScale(1f - p.pathScaleX, t) * taperScale(p.taperX, t),
                    taperScale(1f - p.pathScaleY, t) * taperScale(p.taperY, t),
                    (p.twistBegin + (p.twist - p.twistBegin) * t) * PI.toFloat(), t,
                )
            }
            return Triple(steps, false, false)
        }
        val rev = p.revolutions.coerceIn(1f, 4f)
        val n = max(3, ceil(detail * rev * (e - b)).toInt() + 1)
        val tubeX: Float
        val tubeY: Float
        val r0: Float
        if (halfCircle) {
            tubeX = p.pathScaleX
            tubeY = p.pathScaleY
            r0 = 0f
        } else {
            // Torus proportion: default hole size (1.0, 0.25) gives a ring of outer radius 0.5 and tube radius 0.16.
            tubeX = (0.32f * p.pathScaleX).coerceIn(0.02f, 1f)
            tubeY = (1.28f * p.pathScaleY).coerceIn(0.02f, 1f)
            r0 = 0.5f - tubeX / 2f
        }
        val radiusStart = r0 * if (p.radiusOffset < 0f) 1f + p.radiusOffset else 1f
        val radiusEnd = r0 * if (p.radiusOffset > 0f) 1f - p.radiusOffset else 1f
        val steps = (0 until n).map { k ->
            val t = b + (e - b) * k / (n - 1)
            val a = (2.0 * PI * rev * t).toFloat()
            val c = cos(a)
            val s = sin(a)
            val radius = radiusStart + (radiusEnd - radiusStart) * t
            val alternateOffset = if (circle2 && k % 2 == 0) {
                0.5f
            } else if (circle2) {
                -0.5f
            } else {
                0f
            }
            Step(
                radius * c + p.shearY * radius * s,
                radius * s,
                (t - 0.5f) * p.skew + p.shearX * radius * s + alternateOffset,
                c, s, 0f, 0f, 0f, 1f,
                tubeX * taperScale(p.taperX, t), tubeY * taperScale(p.taperY, t),
                (p.twistBegin + (p.twist - p.twistBegin) * t) * PI.toFloat(), t,
            )
        }
        val closedRing =
            b <= 1e-4f && e >= 0.9999f && abs(rev - 1f) < 1e-3f &&
                abs(p.radiusOffset) < 1e-3f && abs(p.skew) < 1e-3f &&
                abs(p.taperX) < 1e-3f && abs(p.taperY) < 1e-3f &&
                abs(p.twist - p.twistBegin) < 1e-3f && (!circle2 || p.pathScaleX >= 0.99f)
        return Triple(steps, closedRing, true)
    }

    // ---- assembly ---------------------------------------------------------------------------------

    private class Builder {
        val pos = ArrayList<Float>()
        val uv = ArrayList<Float>()
        val idx = ArrayList<Int>()
        val vertexCount get() = pos.size / 3
        fun add(x: Float, y: Float, z: Float, u: Float, v: Float): Int {
            pos += x
            pos += y
            pos += z
            uv += u
            uv += v
            return vertexCount - 1
        }
        fun tri(a: Int, b: Int, c: Int) {
            idx += a
            idx += b
            idx += c
        }
        fun build(index: Int): MeshFace {
            val p = pos.toFloatArray()
            val iArr = idx.toIntArray()
            return MeshFace(index, p, computeSmoothNormals(p, iArr), uv.toFloatArray(), iArr)
        }
    }

    private fun place(s: Step, x: Float, y: Float): FloatArray {
        val cx = x * s.sx
        val cy = y * s.sy
        val c = cos(s.twist)
        val sn = sin(s.twist)
        val rx = cx * c - cy * sn
        val ry = cx * sn + cy * c
        return floatArrayOf(s.ox + s.xx * rx + s.yx * ry, s.oy + s.xy * rx + s.yy * ry, s.oz + s.xz * rx + s.yz * ry)
    }

    fun build(params: PrimParams, detail: Int = 24): PrimMesh {
        val prof = profile(params, detail)
        val (steps, closedRing, isCirclePath) = path(params, params.profileCurve and 0x0F, prof.halfCircle, detail)
        val rows = steps.size
        val faces = EnumMap<FaceRole, Builder>(FaceRole::class.java)
        fun face(role: FaceRole) = faces.getOrPut(role) { Builder() }

        for (loop in prof.loops) {
            val n = loop.pts.size
            val segCount = if (loop.closed) n else n - 1
            // Group consecutive segments into runs that share vertices (smooth joins) and have one face index.
            var j = 0
            while (j < segCount) {
                var end = j
                while (end + 1 < segCount && loop.smooth[(end + 1) % n] && loop.face[end + 1] == loop.face[j]) end++
                val fb = face(loop.face[j])
                val cols = end - j + 2
                // Cumulative profile length for u (or v on circular paths so poles/latitude run vertically).
                val lens = FloatArray(cols)
                for (c in 1 until cols) {
                    val a = loop.pts[(j + c - 1) % n]
                    val b = loop.pts[(j + c) % n]
                    lens[c] = lens[c - 1] + sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
                }
                val total = if (lens.last() > 0f) lens.last() else 1f
                val base = fb.vertexCount
                for (c in 0 until cols) {
                    val pt = loop.pts[(j + c) % n]
                    val profFrac = lens[c] / total
                    for (k in 0 until rows) {
                        val q = place(steps[k], pt.x, pt.y)
                        val u = if (isCirclePath) steps[k].t else profFrac
                        val v = if (isCirclePath) profFrac else steps[k].t
                        fb.add(q[0], q[1], q[2], u, v)
                    }
                }
                for (c in 0 until cols - 1) {
                    for (k in 0 until rows - 1) {
                        val a = base + c * rows + k
                        val bq = base + (c + 1) * rows + k
                        val cq = base + (c + 1) * rows + k + 1
                        val d = base + c * rows + k + 1
                        if (isCirclePath) {
                            fb.tri(a, cq, bq)
                            fb.tri(a, d, cq)
                        } else {
                            fb.tri(a, bq, cq)
                            fb.tri(a, cq, d)
                        }
                    }
                }
                j = end + 1
            }
        }

        // Close open path ends, including cut half-circle profiles.
        if (!closedRing) {
            for ((faceRole, k, up) in listOf(Triple(FaceRole.PATH_END, rows - 1, true), Triple(FaceRole.PATH_BEGIN, 0, false))) {
                val outwardUp = if (isCirclePath) !up else up
                val fb = face(faceRole)
                val step = steps[k]
                val ring = prof.loops[0]
                fun addPt(pt: V2): Int {
                    val q = place(step, pt.x, pt.y)
                    return fb.add(q[0], q[1], q[2], pt.x + 0.5f, pt.y + 0.5f)
                }
                if (!prof.hollow) {
                    val centre = if (prof.open && !prof.halfCircle) ring.pts[0] else V2(0f, 0f)
                    val c = addPt(centre)
                    val start = if (prof.open && !prof.halfCircle) 1 else 0
                    val ids = (start until ring.pts.size).map { addPt(ring.pts[it]) }
                    val last = if (ring.closed && !prof.open) ids.size else ids.size - 1
                    for (i in 0 until last) {
                        val a = ids[i]
                        val b = ids[(i + 1) % ids.size]
                        if (outwardUp) fb.tri(c, a, b) else fb.tri(c, b, a)
                    }
                } else if (!prof.open) {
                    val o = prof.loops[0].pts.map { addPt(it) }
                    val inn = prof.loops[1].pts.reversed().map { addPt(it) }
                    for (i in o.indices) {
                        val i2 = (i + 1) % o.size
                        if (outwardUp) {
                            fb.tri(o[i], o[i2], inn[i2])
                            fb.tri(o[i], inn[i2], inn[i])
                        } else {
                            fb.tri(o[i], inn[i2], o[i2])
                            fb.tri(o[i], inn[i], inn[i2])
                        }
                    }
                } else if (prof.halfCircle) {
                    val o = prof.loops[0].pts.map { addPt(it) }
                    val inn = prof.loops[1].pts.reversed().map { addPt(it) }
                    for (i in 0 until o.size - 1) {
                        if (outwardUp) {
                            fb.tri(o[i], o[i + 1], inn[i + 1])
                            fb.tri(o[i], inn[i + 1], inn[i])
                        } else {
                            fb.tri(o[i], inn[i + 1], o[i + 1])
                            fb.tri(o[i], inn[i], inn[i + 1])
                        }
                    }
                } else {
                    val all = ring.pts
                    val half = all.size / 2
                    val o = (0 until half).map { addPt(all[it]) }
                    val inn = (all.size - 1 downTo half).map { addPt(all[it]) }
                    for (i in 0 until half - 1) {
                        if (outwardUp) {
                            fb.tri(o[i], o[i + 1], inn[i + 1])
                            fb.tri(o[i], inn[i + 1], inn[i])
                        } else {
                            fb.tri(o[i], inn[i + 1], o[i + 1])
                            fb.tri(o[i], inn[i], inn[i + 1])
                        }
                    }
                }
            }
        }

        // Emit faces with contiguous Second Life LLVolume face indices ordered by path topology.
        val faceOrder = if (isCirclePath) CIRCULAR_FACE_ORDER else LINEAR_FACE_ORDER
        val out = ArrayList<MeshFace>(faces.size)
        var nextFaceIndex = 0
        for (role in faceOrder) {
            val builder = faces[role] ?: continue
            if (builder.idx.isNotEmpty()) {
                out += builder.build(nextFaceIndex++)
            }
        }
        return PrimMesh(out)
    }
}
