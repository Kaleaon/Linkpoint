package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Compact cache key capturing whether any prim face uses [FaceAppearance.TEX_GEN_PLANAR]
 * and the prim's absolute dimensions so geometry caches share buffers when non-planar (`null`)
 * and rebuild cleanly whenever `texGen` or scale changes on planar prims.
 */
data class PlanarUvCacheKey(
    val defaultPlanar: Boolean,
    val explicitPlanarHash: Int,
    val scaleXBits: Int,
    val scaleYBits: Int,
    val scaleZBits: Int,
)

/**
 * Shared Second Life planar texture coordinate projection (`FaceAppearance.TEX_GEN_PLANAR`).
 *
 * Projects unit-prim object-space vertex positions scaled by prim dimensions onto the face's
 * right-handed tangent (U) and bitangent (V) axes derived from the inverse-scale-transformed
 * outward normal, matching Second Life `LLFace::getGeometryVolume` planar texgen rules.
 *
 * Output UVs are centered at `(0.5, 0.5)` so existing Filament and OpenGL ES shader `teUv`
 * transforms (`repeatU`, `repeatV`, `offsetU`, `offsetV`, `rotation`, and `TextureAnim`) apply
 * identically on top of planar coordinates for both lit and fullbright/unlit faces.
 */
object PlanarUvProjector {
    /**
     * Second Life planar texgen scale factor: unit prim vertices live in `[-0.5, 0.5]`, so
     * multiplying `dot(pos * scale, axis)` by `2.0f` maps a default `0.5m` prim face with wire
     * `repeat = 1.0f` to `[0, 1]` and wire `repeat = 0.5f` to 1.0 repeat per meter.
     */
    const val PLANAR_UV_SCALE: Float = 2.0f

    private const val CAP_NORMAL_Z_THRESHOLD: Float = 0.9999f
    private const val MIN_SCALE_EPSILON: Float = 1e-6f
    private const val MIN_NORM_LEN_SQ: Float = 1e-12f

    /** True when [face] selects planar texture coordinate generation (`TEX_GEN_PLANAR`). */
    fun isPlanar(face: FaceAppearance?): Boolean = face != null && (face.texGen and FaceAppearance.TEM_TEX_GEN_MASK) == FaceAppearance.TEX_GEN_PLANAR

    /** True when any default or explicit face in [textures] uses [FaceAppearance.TEX_GEN_PLANAR]. */
    fun hasAnyPlanarFace(textures: TextureEntry?): Boolean {
        if (textures == null) return false
        if (isPlanar(textures.default)) return true
        for (faceIndex in textures.explicitFaces) {
            if (isPlanar(textures.face(faceIndex))) return true
        }
        return false
    }

    /**
     * Returns `null` when no face uses planar mapping (preserving full geometry sharing for
     * `TEX_GEN_DEFAULT` prims), or a deterministic [PlanarUvCacheKey] encoding planar face
     * assignments and normalized absolute prim dimensions.
     */
    fun cacheKey(textures: TextureEntry?, scale: Vec3): PlanarUvCacheKey? {
        if (textures == null || !hasAnyPlanarFace(textures)) return null
        val defaultPlanar = isPlanar(textures.default)
        var explicitHash = 0
        val explicitFaces = textures.explicitFaces
        if (explicitFaces.isNotEmpty()) {
            for (faceIndex in explicitFaces.sorted()) {
                val facePlanar = isPlanar(textures.face(faceIndex))
                if (facePlanar != defaultPlanar) {
                    explicitHash = explicitHash * 31 + faceIndex * 7 + if (facePlanar) 1 else 2
                }
            }
        }
        return PlanarUvCacheKey(
            defaultPlanar = defaultPlanar,
            explicitPlanarHash = explicitHash,
            scaleXBits = canonicalAbsScale(scale.x).toBits(),
            scaleYBits = canonicalAbsScale(scale.y).toBits(),
            scaleZBits = canonicalAbsScale(scale.z).toBits(),
        )
    }

    /**
     * Applies planar UV projection to any face in [faces] whose [TextureEntry] specifies
     * [FaceAppearance.TEX_GEN_PLANAR]. Returns [faces] directly with zero allocations when
     * no face uses planar mapping.
     */
    fun applyIfNeeded(
        faces: List<MeshFace>,
        scale: Vec3,
        textures: TextureEntry?,
    ): List<MeshFace> {
        if (textures == null || faces.isEmpty() || !hasAnyPlanarFace(textures)) return faces
        var anyChanged = false
        val out = ArrayList<MeshFace>(faces.size)
        for (face in faces) {
            if (isPlanar(textures.face(face.faceIndex))) {
                out += projectFace(face, scale)
                anyChanged = true
            } else {
                out += face
            }
        }
        return if (anyChanged) out else faces
    }

    /**
     * Computes a copy of [face] whose `uvs` are replaced with Second Life planar texture
     * coordinates for a prim of dimensions [scale].
     */
    fun projectFace(face: MeshFace, scale: Vec3): MeshFace {
        val count = face.vertexCount
        if (count == 0) return face
        val sx = canonicalAbsScale(scale.x)
        val sy = canonicalAbsScale(scale.y)
        val sz = canonicalAbsScale(scale.z)
        val outUvs = FloatArray(count * 2)
        val basis = FloatArray(6)
        val pos = face.positions
        val norm = face.normals
        for (i in 0 until count) {
            val p3 = i * 3
            val px = pos[p3] * sx
            val py = pos[p3 + 1] * sy
            val pz = pos[p3 + 2] * sz
            val nx = if (p3 + 2 < norm.size) norm[p3] else 0f
            val ny = if (p3 + 2 < norm.size) norm[p3 + 1] else 0f
            val nz = if (p3 + 2 < norm.size) norm[p3 + 2] else 1f
            computePlanarBasis(nx, ny, nz, sx, sy, sz, basis)
            val u = (px * basis[0] + py * basis[1] + pz * basis[2]) * PLANAR_UV_SCALE + 0.5f
            val v = (px * basis[3] + py * basis[4] + pz * basis[5]) * PLANAR_UV_SCALE + 0.5f
            outUvs[i * 2] = u
            outUvs[i * 2 + 1] = v
        }
        return MeshFace(
            faceIndex = face.faceIndex,
            positions = face.positions,
            normals = face.normals,
            uvs = outUvs,
            indices = face.indices,
            skinJoints = face.skinJoints,
            skinWeights = face.skinWeights,
        )
    }

    /**
     * Computes the orthonormal right-handed planar tangent (U = `outBasis[0..2]`) and
     * bitangent (V = `outBasis[3..5]`) axes for a vertex with unit-space normal `(nx, ny, nz)`
     * on a prim of absolute dimensions `(sx, sy, sz)`.
     *
     * The normal is transformed by inverse scale `(nx/sx, ny/sy, nz/sz)` so sloped/cylindrical
     * faces under non-uniform scaling project onto their true scaled surface tangent plane.
     */
    fun computePlanarBasis(
        nx: Float,
        ny: Float,
        nz: Float,
        sx: Float,
        sy: Float,
        sz: Float,
        outBasis: FloatArray,
    ) {
        val invSx = if (sx > MIN_SCALE_EPSILON) 1f / sx else 1f
        val invSy = if (sy > MIN_SCALE_EPSILON) 1f / sy else 1f
        val invSz = if (sz > MIN_SCALE_EPSILON) 1f / sz else 1f
        var snx = nx * invSx
        var sny = ny * invSy
        var snz = nz * invSz
        val nLenSq = snx * snx + sny * sny + snz * snz
        if (nLenSq > MIN_NORM_LEN_SQ && nLenSq.isFinite()) {
            val invLen = 1f / sqrt(nLenSq)
            snx *= invLen
            sny *= invLen
            snz *= invLen
        } else {
            snx = 0f
            sny = 0f
            snz = 1f
        }

        if (abs(snz) < CAP_NORMAL_Z_THRESHOLD) {
            // Side / sloped face: U = normalize(cross((0, 0, 1), N)) = normalize(-N.y, N.x, 0),
            // V = cross(N, U) which points upward (+Z) and satisfies cross(U, V) = N.
            val uxRaw = -sny
            val uyRaw = snx
            val uLenSq = uxRaw * uxRaw + uyRaw * uyRaw
            val invULen = if (uLenSq > MIN_NORM_LEN_SQ) 1f / sqrt(uLenSq) else 1f
            val ux = uxRaw * invULen
            val uy = uyRaw * invULen
            val vx = -snz * uy
            val vy = snz * ux
            val vz = snx * uy - sny * ux
            outBasis[0] = ux
            outBasis[1] = uy
            outBasis[2] = 0f
            outBasis[3] = vx
            outBasis[4] = vy
            outBasis[5] = vz
        } else {
            // Top (+Z) / bottom (-Z) cap: U = (1, 0, 0), V = (0, sign(N.z), 0)
            // so cross(U, V) = (0, 0, sign(N.z)) = N.
            outBasis[0] = 1f
            outBasis[1] = 0f
            outBasis[2] = 0f
            outBasis[3] = 0f
            outBasis[4] = if (snz >= 0f) 1f else -1f
            outBasis[5] = 0f
        }
    }

    /**
     * Pure-Kotlin mirror of Second Life's TextureEntry UV transform (`teUv` in Filament and
     * OpenGL ES shaders): rotate about `(0.5, 0.5)`, scale by `(repeatU, repeatV)`, then add
     * `(0.5 + offsetU, 0.5 + offsetV)`.
     */
    fun applyTextureEntryTransform(
        u: Float,
        v: Float,
        repeatU: Float,
        repeatV: Float,
        offsetU: Float,
        offsetV: Float,
        rotation: Float,
        outUv: FloatArray,
    ) {
        val cu = u - 0.5f
        val cv = v - 0.5f
        val cs = cos(rotation.toDouble()).toFloat()
        val sn = sin(rotation.toDouble()).toFloat()
        val ru = cu * cs - cv * sn
        val rv = cu * sn + cv * cs
        outUv[0] = ru * repeatU + 0.5f + offsetU
        outUv[1] = rv * repeatV + 0.5f + offsetV
    }

    private fun canonicalAbsScale(v: Float): Float {
        if (!v.isFinite()) return 0f
        val a = abs(v)
        return if (a == 0f) 0f else a
    }
}
