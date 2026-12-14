package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/*
 * HUD layout and picking, modernized from Lumiya (DrawableHUD +
 * WorldViewRenderer's HUD pass; React-Linkpoint's `hud.ts` is the same
 * recovered model and agrees on every constant).
 *
 * HUD space is the worn object's own local frame, accumulated over its
 * linkset ([SceneStore.relativeTransform]): SL axes — x is depth (away from
 * the wearer), y is left, z is up. Lumiya renders a HUD through an
 * orthographic projection (x ∈ [-aspect, aspect], y ∈ [-1, 1]) after
 * rotating HUD space by +90° about Y then −90° about X, which maps a HUD
 * point (x, y, z) to screen space (−y, z, −x): SL y (left) becomes screen
 * left, SL z stays up, SL x becomes depth away from the viewer. Each worn
 * HUD is fitted by scaling y/z so its largest screen dimension spans the
 * user's scale factor, compressing x-depth into a bounded Z-slab thinner
 * than the inter-HUD layer step, and applying user pan offsets and attach
 * anchors in post-scale view units.
 */

/** One member of a HUD linkset placed in HUD space (transform relative to the HUD root, root included). */
data class HudPrimPlacement(val obj: SimObject, val position: Vec3, val rotation: Quat)

/** The accumulated extents of a HUD linkset in HUD space (Lumiya's minPos/maxPos). */
data class HudExtents(val min: Vec3, val max: Vec3) {
    val centreY: Float get() = (min.y + max.y) / 2f
    val centreZ: Float get() = (min.z + max.z) / 2f
    val sizeX: Float get() = max.x - min.x
    val sizeY: Float get() = max.y - min.y
    val sizeZ: Float get() = max.z - min.z

    /** The dimension the fit normalizes on: the larger of the two screen dimensions. */
    val largest: Float get() = maxOf(sizeY, sizeZ)
}

/** A successful HUD pick: the object and face hit, with the SurfaceInfo coordinates an ObjectGrab carries. */
data class HudPick(
    val localId: Long,
    val faceIndex: Int,
    /** Hit position in HUD space. */
    val position: Vec3,
    /** Raw surface coordinates (u, v, 0), before the face's texture transform. */
    val uv: Vec3,
    /** Texture coordinates (s, t, 0): [uv] after the face's TE transform, as the simulator expects. */
    val st: Vec3,
    /** Distance along the pick ray in HUD space; the smallest wins, as in Lumiya. */
    val depth: Float,
)

/** CPU geometry of one HUD prim for picking: its placement plus its unit-space faces. */
data class HudPickPrim(
    val localId: Long,
    val placement: HudPrimPlacement,
    val scale: Vec3,
    val faces: List<MeshFace>,
    /** Per-face appearances for the ST transform, in face order; a missing entry means identity. */
    val appearances: List<FaceAppearance?> = emptyList(),
)

object HudLayout {
    /** Below this size Lumiya leaves the HUD unscaled (DrawableHUD's 0.001 epsilon). */
    const val MIN_FIT_SIZE = 0.001f

    /** Z spacing between consecutive stacked HUD layers in orthographic view units. */
    const val LAYER_Z_STEP = 0.02f

    /**
     * Maximum Z thickness of one HUD's compressed depth slab in orthographic view units.
     * Strictly thinner than [LAYER_Z_STEP] so stacked HUDs never Z-clip across layers.
     */
    const val LAYER_Z_SLAB = 0.015f

    /** Maximum normalized viewport edge padding fraction (35% of viewport width/height per edge). */
    const val MAX_EDGE_PADDING = 0.35f

    /**
     * Computes the orthographic screen-space anchor `(anchorViewX, anchorViewY)` (`x ∈ [-aspect, aspect]`,
     * `y ∈ [-1, 1]`) for an attachment point anchor `(anchorY, anchorZ)`, applying normalized viewport edge
     * padding fractions (`0f..[MAX_EDGE_PADDING]`):
     * - [paddingH]: pulls left/right edge-anchored HUDs inward from screen sides.
     * - [paddingTop]: pushes top-anchored HUDs downward and gently re-centers vertically centered HUDs.
     * - [paddingBottom]: pushes bottom-anchored HUDs upward and gently re-centers vertically centered HUDs.
     *
     * When all paddings are `0f`, reduces identically to `(-anchorY * safeAspect, anchorZ)`.
     */
    fun anchorViewPosition(
        anchorY: Float,
        anchorZ: Float,
        aspect: Float = 1f,
        paddingH: Float = 0f,
        paddingTop: Float = 0f,
        paddingBottom: Float = 0f,
    ): Pair<Float, Float> {
        val safeAspect = aspect.coerceAtLeast(0.1f)
        val clampedH = if (paddingH.isFinite()) paddingH.coerceIn(0f, MAX_EDGE_PADDING) else 0f
        val clampedTop = if (paddingTop.isFinite()) paddingTop.coerceIn(0f, MAX_EDGE_PADDING) else 0f
        val clampedBottom = if (paddingBottom.isFinite()) paddingBottom.coerceIn(0f, MAX_EDGE_PADDING) else 0f
        val anchorViewX = when {
            anchorY > 0f -> (-anchorY + 2f * clampedH) * safeAspect
            anchorY < 0f -> (-anchorY - 2f * clampedH) * safeAspect
            else -> 0f
        }
        val anchorViewY = when {
            anchorZ > 0f -> anchorZ - 2f * clampedTop
            anchorZ < 0f -> anchorZ + 2f * clampedBottom
            else -> clampedBottom - clampedTop
        }
        return anchorViewX to anchorViewY
    }

    /** Bounds of the whole linkset: every prim's eight oriented-box corners, Lumiya's processObjectExtents. */
    fun extents(prims: List<HudPrimPlacement>): HudExtents? {
        var min: Vec3? = null
        var max: Vec3? = null
        for (p in prims) {
            val s = p.obj.scale
            for (sx in floatArrayOf(-0.5f, 0.5f)) {
                for (sy in floatArrayOf(-0.5f, 0.5f)) {
                    for (sz in floatArrayOf(-0.5f, 0.5f)) {
                        val c = p.position + p.rotation.rotate(Vec3(sx * s.x, sy * s.y, sz * s.z))
                        min = if (min == null) c else Vec3(minOf(min.x, c.x), minOf(min.y, c.y), minOf(min.z, c.z))
                        max = if (max == null) c else Vec3(maxOf(max.x, c.x), maxOf(max.y, c.y), maxOf(max.z, c.z))
                    }
                }
            }
        }
        return if (min == null) null else HudExtents(min, max!!)
    }

    /**
     * The fit scale for [extents] at the user's [userScale]: at 1 (Lumiya's
     * default) the largest dimension spans exactly 1.0 view units — half the
     * visible height of the ±1 ortho view. A HUD at or below [MIN_FIT_SIZE]
     * is left unscaled, exactly as Lumiya leaves it.
     */
    fun fitScale(extents: HudExtents, userScale: Float): Float = if (extents.largest > MIN_FIT_SIZE) userScale / extents.largest else 1f

    /**
     * The HUD-space → screen-space matrix (column-major, Filament order):
     * centers the HUD bounds, scales Y/Z by [fitScale], compresses X-depth into a
     * bounded Z-slab of thickness [maxDepth] (preserving intra-HUD depth ordering),
     * maps SL axes `(x, y, z) → (−y, z, −x)`, and applies both the user pan offsets
     * ([offsetH], [offsetV]) and the padded attachment point anchor ([anchorViewPosition])
     * in post-scale orthographic view units:
     *   viewX = -s * (p.y - extents.centreY) - offsetH + anchorViewX
     *   viewY =  s * (p.z - extents.centreZ) + offsetV + anchorViewY
     *   viewZ = -depthScale * (p.x - extents.min.x) + zOffset
     */
    fun fitMatrix(
        extents: HudExtents,
        userScale: Float,
        offsetH: Float,
        offsetV: Float,
        out: FloatArray = FloatArray(16),
        anchorY: Float = 0f,
        anchorZ: Float = 0f,
        aspect: Float = 1f,
        zOffset: Float = 0f,
        maxDepth: Float = LAYER_Z_SLAB,
        paddingH: Float = 0f,
        paddingTop: Float = 0f,
        paddingBottom: Float = 0f,
    ): FloatArray {
        val s = fitScale(extents, userScale)
        val sizeX = extents.sizeX
        val depthScale = if (maxDepth > 0f && sizeX > maxDepth) maxDepth / sizeX else 1f
        val (anchorViewX, anchorViewY) = anchorViewPosition(
            anchorY = anchorY,
            anchorZ = anchorZ,
            aspect = aspect,
            paddingH = paddingH,
            paddingTop = paddingTop,
            paddingBottom = paddingBottom,
        )
        // Column-major columns are the images of the basis vectors + origin.
        out[0] = 0f
        out[1] = 0f
        out[2] = -depthScale
        out[3] = 0f // x basis -> (0, 0, -depthScale)
        out[4] = -s
        out[5] = 0f
        out[6] = 0f
        out[7] = 0f // y basis -> (-s, 0, 0)
        out[8] = 0f
        out[9] = s
        out[10] = 0f
        out[11] = 0f // z basis -> (0, s, 0)
        out[12] = s * extents.centreY - offsetH + anchorViewX
        out[13] = -s * extents.centreZ + offsetV + anchorViewY
        out[14] = depthScale * extents.min.x + zOffset
        out[15] = 1f
        return out
    }

    /** Apply a column-major 4x4 (as produced by [fitMatrix]) to a point. */
    fun applyMatrix(m: FloatArray, p: Vec3): Vec3 = Vec3(
        m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12],
        m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13],
        m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14],
    )

    /**
     * The pick ray for a tap at NDC ([ndcX], [ndcY]) in the HUD view, in HUD
     * space: origin one unit in front of the HUD's nearest face, direction +x
     * (into the screen). Inverts [fitMatrix] analytically.
     */
    fun pickRay(
        ndcX: Float,
        ndcY: Float,
        aspect: Float,
        extents: HudExtents,
        userScale: Float,
        offsetH: Float,
        offsetV: Float,
        anchorY: Float = 0f,
        anchorZ: Float = 0f,
        paddingH: Float = 0f,
        paddingTop: Float = 0f,
        paddingBottom: Float = 0f,
    ): Pair<Vec3, Vec3> {
        val s = fitScale(extents, userScale)
        val safeAspect = aspect.coerceAtLeast(0.1f)
        val viewX = ndcX * safeAspect
        val viewY = ndcY
        val (anchorViewX, anchorViewY) = anchorViewPosition(
            anchorY = anchorY,
            anchorZ = anchorZ,
            aspect = safeAspect,
            paddingH = paddingH,
            paddingTop = paddingTop,
            paddingBottom = paddingBottom,
        )
        val y = extents.centreY - (viewX - anchorViewX + offsetH) / s
        val z = extents.centreZ + (viewY - anchorViewY - offsetV) / s
        return Vec3(extents.min.x - 1f, y, z) to Vec3(1f, 0f, 0f)
    }

    /** The TE transform the prim materials apply (prim.mat): rotate about (0.5, 0.5), scale by repeats, add 0.5 + offsets. */
    fun stCoords(u: Float, v: Float, app: FaceAppearance?): Vec3 {
        if (app == null) return Vec3(u, v, 0f)
        val cu = u - 0.5f
        val cv = v - 0.5f
        val cs = cos(app.rotation)
        val sn = sin(app.rotation)
        return Vec3(
            (cu * cs - cv * sn) * app.repeatU + 0.5f + app.offsetU,
            (cu * sn + cv * cs) * app.repeatV + 0.5f + app.offsetV,
            0f,
        )
    }

    /**
     * HUD touch coordinate conversion: the ObjectGrab SurfaceInfo position
     * for a touch at pixel ([touchX], [touchY]) is `(0, hx, hy)`, where `hx`
     * is the attach point's horizontal anchor plus the horizontal offset from
     * viewport centre normalized by [viewportWidth], and `hy` is the vertical
     * anchor plus the vertical offset from viewport centre normalized by
     * [viewportHeight].
     */
    fun touchPosition(
        point: AttachmentPoint,
        touchX: Float,
        touchY: Float,
        viewportWidth: Float,
        viewportHeight: Float = viewportWidth,
    ): Vec3 {
        val w = if (viewportWidth > 0f) viewportWidth else 1f
        val h = if (viewportHeight > 0f) viewportHeight else 1f
        val hx = point.anchorY + (w / 2f - touchX) / w
        val hy = point.anchorZ + (h / 2f - touchY) / h
        return Vec3(0f, hx, hy)
    }

    /** Ray-pick the HUD geometry (Möller–Trumbore per triangle); the nearest hit wins, as in Lumiya's Draw pass. */
    fun pick(origin: Vec3, dir: Vec3, prims: List<HudPickPrim>): HudPick? {
        var best: HudPick? = null
        for (prim in prims) {
            // Into the prim's unit frame: undo placement, then the entity scale.
            val rel = origin - prim.placement.position
            val inv = prim.placement.rotation.inverse()
            val lo = inv.rotate(rel)
            val ld = inv.rotate(dir)
            val sx = if (abs(prim.scale.x) < 1e-4f) if (prim.scale.x < 0f) -1e-4f else 1e-4f else prim.scale.x
            val sy = if (abs(prim.scale.y) < 1e-4f) if (prim.scale.y < 0f) -1e-4f else 1e-4f else prim.scale.y
            val sz = if (abs(prim.scale.z) < 1e-4f) if (prim.scale.z < 0f) -1e-4f else 1e-4f else prim.scale.z
            val o = Vec3(lo.x / sx, lo.y / sy, lo.z / sz)
            val d = Vec3(ld.x / sx, ld.y / sy, ld.z / sz)
            for (face in prim.faces) {
                val pos = face.positions
                val uv = face.uvs
                val idx = face.indices
                var i = 0
                while (i + 2 < idx.size) {
                    val i0 = idx[i]
                    val i1 = idx[i + 1]
                    val i2 = idx[i + 2]
                    val a = i0 * 3
                    val b = i1 * 3
                    val c = i2 * 3
                    if (a >= 0 && b >= 0 && c >= 0 && a + 2 < pos.size && b + 2 < pos.size && c + 2 < pos.size) {
                        val v0 = Vec3(pos[a], pos[a + 1], pos[a + 2])
                        val v1 = Vec3(pos[b], pos[b + 1], pos[b + 2])
                        val v2 = Vec3(pos[c], pos[c + 1], pos[c + 2])
                        val hit = rayTriangle(o, d, v0, v1, v2)
                        if (hit != null) {
                            val (t, bu, bv) = hit
                            val w0 = 1f - bu - bv
                            val uv0 = i0 * 2
                            val uv1 = i1 * 2
                            val uv2 = i2 * 2
                            val u: Float
                            val v: Float
                            if (uv0 >= 0 && uv1 >= 0 && uv2 >= 0 && uv0 + 1 < uv.size && uv1 + 1 < uv.size && uv2 + 1 < uv.size) {
                                u = w0 * uv[uv0] + bu * uv[uv1] + bv * uv[uv2]
                                v = w0 * uv[uv0 + 1] + bu * uv[uv1 + 1] + bv * uv[uv2 + 1]
                            } else {
                                u = bu.coerceIn(0f, 1f)
                                v = bv.coerceIn(0f, 1f)
                            }
                            val local = o + d * t
                            val hudPos = prim.placement.position + prim.placement.rotation.rotate(
                                Vec3(local.x * sx, local.y * sy, local.z * sz),
                            )
                            val depth = hudPos.x - origin.x // the ray runs along +x in HUD space
                            if (best == null || depth < best.depth) {
                                best = HudPick(
                                    localId = prim.localId,
                                    faceIndex = face.faceIndex,
                                    position = hudPos,
                                    uv = Vec3(u, v, 0f),
                                    st = stCoords(u, v, prim.appearances.getOrNull(face.faceIndex)),
                                    depth = depth,
                                )
                            }
                        }
                    }
                    i += 3
                }
            }
        }
        return best
    }

    /** Möller–Trumbore; returns (t, barycentric u, barycentric v) or null. Two-sided, like Lumiya's pick. */
    private fun rayTriangle(o: Vec3, d: Vec3, v0: Vec3, v1: Vec3, v2: Vec3): Triple<Float, Float, Float>? {
        val e1 = v1 - v0
        val e2 = v2 - v0
        val p = d.cross(e2)
        val det = e1.dot(p)
        if (abs(det) < 1e-9f) return null
        val invDet = 1f / det
        val tvec = o - v0
        val u = tvec.dot(p) * invDet
        if (u < -1e-6f || u > 1f + 1e-6f) return null
        val q = tvec.cross(e1)
        val v = d.dot(q) * invDet
        if (v < -1e-6f || u + v > 1f + 1e-6f) return null
        val t = e2.dot(q) * invDet
        if (t < 0f) return null
        return Triple(t, u, v)
    }
}
