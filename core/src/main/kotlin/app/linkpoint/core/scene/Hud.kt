package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/*
 * HUD layout and picking in native Second Life HUD space.
 *
 * HUD space is the worn object's own local frame, accumulated over its
 * linkset ([SceneStore.relativeTransform]): SL axes — x is depth (away from
 * the wearer), y is left, z is up. Both Filament (`HudRenderer`) and OpenGL ES
 * (`GlesHudPass`) render HUDs through an orthographic projection
 * (`x ∈ [-aspect, aspect]`, `y ∈ [-1, 1]`) after mapping SL `(x, y, z)` to
 * screen `(−y, z, −x)`: SL y (left) becomes screen left, SL z stays up, and
 * SL x becomes depth away from the viewer.
 *
 * Unlike legacy bounds-normalizing HUD layouts, native SL HUD projection
 * preserves `root.position`, `root.rotation`, and `root.scale` relative to
 * the [AttachmentPoint] anchor (1.0 SL HUD meter = 2.0 orthographic view units
 * = full viewport height at `userScale = 1f`), so scripted `llSetPos` and
 * `llSetScale` minimize/slide animations work accurately while preserving user
 * scale, pan offsets, viewport edge padding, and bounded Z-slab compression
 * ([LAYER_Z_SLAB]).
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
    /** Texture coordinates (u, v, 0): [st] after the face's TE transform, as the simulator expects. */
    val uv: Vec3,
    /** Raw surface coordinates (s, t, 0), before the face's texture transform. */
    val st: Vec3,
    /** Distance along the pick ray in HUD space; the smallest wins, as in Lumiya. */
    val depth: Float,
    /** Surface normal in HUD space (unit vector, or [Vec3.ZERO] if degenerate). */
    val normal: Vec3 = Vec3.ZERO,
    /** Surface binormal in HUD space (unit vector along increasing t, or [Vec3.ZERO] if degenerate). */
    val binormal: Vec3 = Vec3.ZERO,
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
    /** Below this size legacy bounds-fit left the HUD unscaled (kept for compatibility). */
    const val MIN_FIT_SIZE = 0.001f

    /**
     * Native Second Life HUD meter-to-orthographic-view scale:
     * 1.0 SL HUD meter spans the full vertical viewport height (`[-1, +1]` = 2.0 view units).
     */
    const val NATIVE_HUD_SCALE = 2f

    /** Safe lower clamp for user HUD scale factor to prevent division by zero in [pickRay]. */
    const val MIN_USER_SCALE = 0.05f

    /** Safe upper clamp for user HUD scale factor to prevent matrix overflow. */
    const val MAX_USER_SCALE = 10f

    /** Safe coordinate/scale clamp for scripted HUD positions and scales. */
    const val MAX_HUD_EXTENT_COORD = 64f

    /** Z spacing between consecutive stacked HUD layers in orthographic view units. */
    const val LAYER_Z_STEP = 0.02f

    /**
     * Maximum Z thickness of one HUD's compressed depth slab in orthographic view units.
     * Strictly thinner than [LAYER_Z_STEP] so stacked HUDs never Z-clip across layers.
     */
    const val LAYER_Z_SLAB = 0.015f

    /** Maximum normalized viewport edge padding fraction (35% of viewport width/height per edge). */
    const val MAX_EDGE_PADDING = 0.35f

    private fun clampCoord(v: Float): Float = if (v.isFinite()) v.coerceIn(-MAX_HUD_EXTENT_COORD, MAX_HUD_EXTENT_COORD) else 0f

    private fun clampScale(v: Float): Float = if (v.isFinite()) v.coerceIn(-MAX_HUD_EXTENT_COORD, MAX_HUD_EXTENT_COORD) else 0f

    /**
     * Computes the orthographic screen-space anchor `(anchorViewX, anchorViewY)` (`x ∈ [-aspect, aspect]`,
     * `y ∈ [-1, 1]`) for an attachment point anchor `(anchorY, anchorZ)`, applying normalized viewport edge
     * padding fractions (`0f..[MAX_EDGE_PADDING]`):
     * - [paddingH]: pulls left/right edge-anchored HUDs inward from screen sides.
     * - [paddingTop]: pushes top-anchored HUDs downward and gently re-centers vertically centered HUDs.
     * - [paddingBottom]: pushes bottom-anchored HUDs upward and gently re-centers vertically centered HUDs.
     *
     * When all paddings are `0f`, reduces identically to `(-anchorY * NATIVE_HUD_SCALE * safeAspect, anchorZ * NATIVE_HUD_SCALE)`.
     */
    fun anchorViewPosition(
        anchorY: Float,
        anchorZ: Float,
        aspect: Float = 1f,
        paddingH: Float = 0f,
        paddingTop: Float = 0f,
        paddingBottom: Float = 0f,
    ): Pair<Float, Float> {
        val safeAnchorY = if (anchorY.isFinite()) anchorY else 0f
        val safeAnchorZ = if (anchorZ.isFinite()) anchorZ else 0f
        val safeAspect = if (aspect.isFinite()) aspect.coerceAtLeast(0.1f) else 1f
        val clampedH = if (paddingH.isFinite()) paddingH.coerceIn(0f, MAX_EDGE_PADDING) else 0f
        val clampedTop = if (paddingTop.isFinite()) paddingTop.coerceIn(0f, MAX_EDGE_PADDING) else 0f
        val clampedBottom = if (paddingBottom.isFinite()) paddingBottom.coerceIn(0f, MAX_EDGE_PADDING) else 0f
        val anchorViewX = when {
            safeAnchorY > 0f -> (-safeAnchorY + clampedH) * NATIVE_HUD_SCALE * safeAspect
            safeAnchorY < 0f -> (-safeAnchorY - clampedH) * NATIVE_HUD_SCALE * safeAspect
            else -> 0f
        }
        val anchorViewY = when {
            safeAnchorZ > 0f -> (safeAnchorZ - clampedTop) * NATIVE_HUD_SCALE
            safeAnchorZ < 0f -> (safeAnchorZ + clampedBottom) * NATIVE_HUD_SCALE
            else -> (clampedBottom - clampedTop) * 0.5f * NATIVE_HUD_SCALE
        }
        return anchorViewX to anchorViewY
    }

    /**
     * Bounds of the whole linkset in HUD space: every prim's eight oriented-box corners, with
     * extreme or non-finite scripted positions and scales clamped safely to [MAX_HUD_EXTENT_COORD].
     */
    fun extents(prims: List<HudPrimPlacement>): HudExtents? {
        var min: Vec3? = null
        var max: Vec3? = null
        for (p in prims) {
            val px = clampCoord(p.position.x)
            val py = clampCoord(p.position.y)
            val pz = clampCoord(p.position.z)
            val basePos = Vec3(px, py, pz)
            val sxMag = clampScale(p.obj.scale.x)
            val syMag = clampScale(p.obj.scale.y)
            val szMag = clampScale(p.obj.scale.z)
            for (sx in floatArrayOf(-0.5f, 0.5f)) {
                for (sy in floatArrayOf(-0.5f, 0.5f)) {
                    for (sz in floatArrayOf(-0.5f, 0.5f)) {
                        val c = basePos + p.rotation.rotate(Vec3(sx * sxMag, sy * syMag, sz * szMag))
                        val cx = clampCoord(c.x)
                        val cy = clampCoord(c.y)
                        val cz = clampCoord(c.z)
                        min = if (min == null) {
                            Vec3(cx, cy, cz)
                        } else {
                            Vec3(minOf(min.x, cx), minOf(min.y, cy), minOf(min.z, cz))
                        }
                        max = if (max == null) {
                            Vec3(cx, cy, cz)
                        } else {
                            Vec3(maxOf(max.x, cx), maxOf(max.y, cy), maxOf(max.z, cz))
                        }
                    }
                }
            }
        }
        return if (min == null) null else HudExtents(min, max!!)
    }

    /**
     * Native Second Life HUD projection scale factor for [userScale]: maps 1.0 SL HUD meter to
     * `2.0 * clampedUserScale` orthographic view units, independent of linkset bounds so scripted
     * `llSetScale` updates resize HUDs proportionally.
     */
    fun nativeScale(userScale: Float): Float {
        val safeUserScale = if (userScale.isFinite()) userScale.coerceIn(MIN_USER_SCALE, MAX_USER_SCALE) else 1f
        return safeUserScale * NATIVE_HUD_SCALE
    }

    /**
     * Effective HUD-to-view scale factor for [userScale]. Delegates to [nativeScale] without
     * normalizing by [extents] so scripted `llSetScale` updates are preserved.
     */
    @Suppress("UNUSED_PARAMETER")
    fun fitScale(extents: HudExtents, userScale: Float): Float = nativeScale(userScale)

    /**
     * Native Second Life HUD-space → screen-space matrix (column-major, Filament/GLES order):
     * preserves `root.position`, `root.rotation`, and `root.scale` relative to the padded
     * attachment point anchor ([anchorViewPosition]), scales Y/Z by [nativeScale], compresses
     * X-depth into a bounded Z-slab of thickness [maxDepth] (preserving intra-HUD depth ordering),
     * maps SL axes `(x, y, z) → (−y, z, −x)`, and applies user pan offsets ([offsetH], [offsetV])
     * in post-scale orthographic view units:
     *   viewX = -s * p.y - offsetH + anchorViewX
     *   viewY =  s * p.z + offsetV + anchorViewY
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
        val s = nativeScale(userScale)
        val safeMinX = clampCoord(extents.min.x)
        val safeMaxX = clampCoord(extents.max.x)
        val sizeX = (safeMaxX - safeMinX).coerceAtLeast(0f)
        val safeMaxDepth = if (maxDepth.isFinite()) maxDepth else LAYER_Z_SLAB
        val depthScale = if (safeMaxDepth > 0f && sizeX > safeMaxDepth) safeMaxDepth / sizeX else 1f
        val safeOffsetH = if (offsetH.isFinite()) offsetH else 0f
        val safeOffsetV = if (offsetV.isFinite()) offsetV else 0f
        val safeZOffset = if (zOffset.isFinite()) zOffset else 0f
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
        out[12] = -safeOffsetH + anchorViewX
        out[13] = safeOffsetV + anchorViewY
        out[14] = depthScale * safeMinX + safeZOffset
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
        val s = nativeScale(userScale)
        val safeAspect = if (aspect.isFinite()) aspect.coerceAtLeast(0.1f) else 1f
        val safeNdcX = if (ndcX.isFinite()) ndcX else 0f
        val safeNdcY = if (ndcY.isFinite()) ndcY else 0f
        val safeOffsetH = if (offsetH.isFinite()) offsetH else 0f
        val safeOffsetV = if (offsetV.isFinite()) offsetV else 0f
        val safeMinX = clampCoord(extents.min.x)
        val viewX = safeNdcX * safeAspect
        val viewY = safeNdcY
        val (anchorViewX, anchorViewY) = anchorViewPosition(
            anchorY = anchorY,
            anchorZ = anchorZ,
            aspect = safeAspect,
            paddingH = paddingH,
            paddingTop = paddingTop,
            paddingBottom = paddingBottom,
        )
        val y = -(viewX - anchorViewX + safeOffsetH) / s
        val z = (viewY - anchorViewY - safeOffsetV) / s
        return Vec3(safeMinX - 1f, y, z) to Vec3(1f, 0f, 0f)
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
     * HUD touch coordinate conversion: returns the ObjectGrab SurfaceInfo position
     * `(0, point.anchorY * aspect + localY, point.anchorZ + localZ)` for a touch at pixel
     * ([touchX], [touchY]) by inverting [fitMatrix] in the same orthographic view space
     * as [pickRay]. Both axes normalize by [viewportHeight] and remain invariant under
     * [userScale], pan offsets ([offsetH], [offsetV]), and viewport edge padding for a
     * given viewport aspect ratio.
     */
    fun touchPosition(
        point: AttachmentPoint,
        touchX: Float,
        touchY: Float,
        viewportWidth: Float,
        viewportHeight: Float = viewportWidth,
        userScale: Float = 1f,
        offsetH: Float = 0f,
        offsetV: Float = 0f,
        paddingH: Float = 0f,
        paddingTop: Float = 0f,
        paddingBottom: Float = 0f,
    ): Vec3 {
        val w = if (viewportWidth.isFinite() && viewportWidth > 0f) viewportWidth else 1f
        val h = if (viewportHeight.isFinite() && viewportHeight > 0f) viewportHeight else 1f
        val safeTouchX = if (touchX.isFinite()) touchX else w * 0.5f
        val safeTouchY = if (touchY.isFinite()) touchY else h * 0.5f
        val rawAspect = w / h
        val safeAspect = if (rawAspect.isFinite()) rawAspect.coerceAtLeast(0.1f) else 1f
        val rawNdcX = 2f * (safeTouchX / w) - 1f
        val rawNdcY = 1f - 2f * (safeTouchY / h)
        val safeNdcX = if (rawNdcX.isFinite()) rawNdcX else 0f
        val safeNdcY = if (rawNdcY.isFinite()) rawNdcY else 0f
        val safeOffsetH = if (offsetH.isFinite()) offsetH else 0f
        val safeOffsetV = if (offsetV.isFinite()) offsetV else 0f
        val safeAnchorY = if (point.anchorY.isFinite()) point.anchorY else 0f
        val safeAnchorZ = if (point.anchorZ.isFinite()) point.anchorZ else 0f
        val s = nativeScale(userScale)
        val viewX = safeNdcX * safeAspect
        val viewY = safeNdcY
        val (anchorViewX, anchorViewY) = anchorViewPosition(
            anchorY = safeAnchorY,
            anchorZ = safeAnchorZ,
            aspect = safeAspect,
            paddingH = paddingH,
            paddingTop = paddingTop,
            paddingBottom = paddingBottom,
        )
        val rawLocalY = -(viewX - anchorViewX + safeOffsetH) / s
        val rawLocalZ = (viewY - anchorViewY - safeOffsetV) / s
        val localY = if (rawLocalY.isFinite()) rawLocalY else 0f
        val localZ = if (rawLocalZ.isFinite()) rawLocalZ else 0f
        val rawY = safeAnchorY * safeAspect + localY
        val rawZ = safeAnchorZ + localZ
        return Vec3(
            0f,
            if (rawY.isFinite()) rawY else 0f,
            if (rawZ.isFinite()) rawZ else 0f,
        )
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
                                val (localNormal, localBinormal) = computeTriangleSurfaceFrame(
                                    face = face,
                                    i0 = i0,
                                    i1 = i1,
                                    i2 = i2,
                                    w0 = w0,
                                    bu = bu,
                                    bv = bv,
                                    sx = sx,
                                    sy = sy,
                                    sz = sz,
                                )
                                val hudNormal = if (localNormal != Vec3.ZERO) {
                                    prim.placement.rotation.rotate(localNormal).normalized(1e-6f, Vec3.ZERO)
                                } else {
                                    Vec3.ZERO
                                }
                                val hudBinormal = if (localBinormal != Vec3.ZERO) {
                                    prim.placement.rotation.rotate(localBinormal).normalized(1e-6f, Vec3.ZERO)
                                } else {
                                    Vec3.ZERO
                                }
                                best = HudPick(
                                    localId = prim.localId,
                                    faceIndex = face.faceIndex,
                                    position = hudPos,
                                    uv = stCoords(u, v, prim.appearances.getOrNull(face.faceIndex)),
                                    st = Vec3(u, v, 0f),
                                    depth = depth,
                                    normal = hudNormal,
                                    binormal = hudBinormal,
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

/**
 * Compute unit surface `(normal, binormal)` in scaled local space (before rotation) for a hit
 * triangle `(i0, i1, i2)` with barycentric weights `(w0, bu, bv)` and prim scale `(sx, sy, sz)`.
 *
 * - Normal: interpolates vertex normals from [MeshFace.normals] transformed by inverse scale,
 *   falling back to the geometric face normal `e1 x e2` when normals are missing or degenerate.
 * - Binormal: computes the UV gradient `dP/dv` orthogonalized against the normal, falling back to
 *   an orthogonal unit vector in the tangent plane when UVs are missing or degenerate, or
 *   [Vec3.ZERO] if the normal itself is degenerate.
 */
internal fun computeTriangleSurfaceFrame(
    face: MeshFace,
    i0: Int,
    i1: Int,
    i2: Int,
    w0: Float,
    bu: Float,
    bv: Float,
    sx: Float,
    sy: Float,
    sz: Float,
): Pair<Vec3, Vec3> {
    val pos = face.positions
    val a = i0 * 3
    val b = i1 * 3
    val c = i2 * 3
    val e1 = Vec3(
        (pos[b] - pos[a]) * sx,
        (pos[b + 1] - pos[a + 1]) * sy,
        (pos[b + 2] - pos[a + 2]) * sz,
    )
    val e2 = Vec3(
        (pos[c] - pos[a]) * sx,
        (pos[c + 1] - pos[a + 1]) * sy,
        (pos[c + 2] - pos[a + 2]) * sz,
    )

    val norms = face.normals
    val hasVertexNormals = a >= 0 && b >= 0 && c >= 0 &&
        a + 2 < norms.size && b + 2 < norms.size && c + 2 < norms.size
    val interpNormal = if (hasVertexNormals) {
        val nx = (w0 * norms[a] + bu * norms[b] + bv * norms[c]) / sx
        val ny = (w0 * norms[a + 1] + bu * norms[b + 1] + bv * norms[c + 1]) / sy
        val nz = (w0 * norms[a + 2] + bu * norms[b + 2] + bv * norms[c + 2]) / sz
        Vec3(nx, ny, nz).normalized(1e-6f, Vec3.ZERO)
    } else {
        Vec3.ZERO
    }
    val normal = if (interpNormal != Vec3.ZERO) {
        interpNormal
    } else {
        e1.cross(e2).normalized(1e-6f, Vec3.ZERO)
    }
    if (normal == Vec3.ZERO) return Vec3.ZERO to Vec3.ZERO

    val uvs = face.uvs
    val uv0 = i0 * 2
    val uv1 = i1 * 2
    val uv2 = i2 * 2
    var binormal = Vec3.ZERO
    if (uv0 >= 0 && uv1 >= 0 && uv2 >= 0 && uv0 + 1 < uvs.size && uv1 + 1 < uvs.size && uv2 + 1 < uvs.size) {
        val du1 = uvs[uv1] - uvs[uv0]
        val dv1 = uvs[uv1 + 1] - uvs[uv0 + 1]
        val du2 = uvs[uv2] - uvs[uv0]
        val dv2 = uvs[uv2 + 1] - uvs[uv0 + 1]
        val detUv = du1 * dv2 - du2 * dv1
        if (abs(detUv) > 1e-8f) {
            val invDetUv = 1f / detUv
            val rawB = Vec3(
                (du1 * e2.x - du2 * e1.x) * invDetUv,
                (du1 * e2.y - du2 * e1.y) * invDetUv,
                (du1 * e2.z - du2 * e1.z) * invDetUv,
            )
            val orthoB = rawB - normal * rawB.dot(normal)
            binormal = orthoB.normalized(1e-6f, Vec3.ZERO)
        }
    }
    if (binormal == Vec3.ZERO) {
        val ref = if (abs(normal.z) < 0.9f) Vec3(0f, 0f, 1f) else Vec3(0f, 1f, 0f)
        binormal = (ref - normal * ref.dot(normal)).normalized(1e-6f, Vec3.ZERO)
    }
    return normal to binormal
}
