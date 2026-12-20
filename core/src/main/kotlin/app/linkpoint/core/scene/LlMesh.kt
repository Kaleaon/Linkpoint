package app.linkpoint.core.scene

import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import kotlin.math.sqrt

/** Decodes Second Life mesh assets (LLMesh): an LLSD header, then zlib-compressed LLSD blocks per level of detail. */
object LlMesh {
    private val LODS = listOf("high_lod", "medium_lod", "low_lod", "lowest_lod")

    /** Default maximum inflated size per zlib mesh block (32 MiB) for standard devices. */
    const val DEFAULT_MAX_INFLATED_BYTES: Int = 32 * 1024 * 1024

    /** Reduced maximum inflated size per zlib mesh block (16 MiB) for constrained devices. */
    const val CONSTRAINED_MAX_INFLATED_BYTES: Int = 16 * 1024 * 1024

    /**
     * Minimum share of total vertex skinning weight on head-region joints (`mHead` and descendants)
     * required to classify a decoded rigged mesh as a head-region attachment.
     */
    const val HEAD_REGION_WEIGHT_THRESHOLD: Float = 0.25f

    /**
     * The rig of a skinned mesh: which skeleton joints deform it and how. Matrices are 16 floats in the file's (column
     * major, as the official viewer reads them) order.
     */
    class MeshSkin(
        val jointNames: List<String>,
        val bindShape: FloatArray,
        val inverseBind: List<FloatArray>,
        val altInverseBind: List<FloatArray>?,
        val pelvisOffset: Float?,
    ) {
        /** Joints this viewer's avatar skeleton does not know (custom or Bento bones); informational. */
        val unknownJoints: List<String> get() = jointNames.filterNot { AvatarSkeleton.isKnown(it) }

        /**
         * Whether this skin can affect the shared skeleton pose, via either
         * `alt_inverse_bind_matrix` joint position overrides or a finite non-zero `pelvis_offset`.
         */
        val hasSkeletonOverrides: Boolean
            get() = altInverseBind != null || (pelvisOffset != null && pelvisOffset.isFinite() && pelvisOffset != 0f)

        /** Lazily precomputed static bind invariants shared across posed frames. */
        internal val prepared: MeshSkinner.PreparedSkin by lazy(LazyThreadSafetyMode.PUBLICATION) {
            MeshSkinner.prepareSkin(this)
        }
    }

    class Decoded(val lod: String, val faces: List<MeshFace>, val hasSkin: Boolean, val skin: MeshSkin? = null) {
        /** Lazily precomputed compact per-joint bind-space bounding boxes for posed AABB updates. */
        val jointBounds: MeshSkinner.JointBounds? by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val activeSkin = skin ?: return@lazy null
            MeshSkinner.computeJointBounds(faces, activeSkin.jointNames.size)
        }

        /**
         * Lazily classifies whether this decoded rigged mesh has a significant share
         * (`>= [HEAD_REGION_WEIGHT_THRESHOLD]`) of its total vertex skinning weight on head-region
         * skeleton joints (`mHead` and descendants).
         */
        val isRiggedHeadRegion: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val activeSkin = skin ?: return@lazy false
            val jointNames = activeSkin.jointNames
            if (jointNames.isEmpty()) return@lazy false
            val isHeadJoint = BooleanArray(jointNames.size) { i ->
                AvatarRig.isHeadRegionJoint(jointNames[i])
            }
            var anyHeadJoint = false
            for (flag in isHeadJoint) {
                if (flag) {
                    anyHeadJoint = true
                    break
                }
            }
            if (!anyHeadJoint) return@lazy false
            var headWeight = 0.0
            var totalWeight = 0.0
            for (face in faces) {
                val joints = face.skinJoints ?: continue
                val weights = face.skinWeights ?: continue
                val count = minOf(joints.size, weights.size)
                for (i in 0 until count) {
                    val w = weights[i]
                    if (!w.isFinite() || w <= 0f) continue
                    val j = joints[i]
                    if (j !in isHeadJoint.indices) continue
                    totalWeight += w.toDouble()
                    if (isHeadJoint[j]) {
                        headWeight += w.toDouble()
                    }
                }
            }
            totalWeight > 0.0 && (headWeight / totalWeight) >= HEAD_REGION_WEIGHT_THRESHOLD.toDouble()
        }
    }

    /** Decode the best available level of detail, or the one named by [preferred]. Throws on malformed assets. */
    fun decode(
        asset: ByteArray,
        preferred: String? = null,
        maxInflatedBytes: Int = DEFAULT_MAX_INFLATED_BYTES,
    ): Decoded {
        val safeMaxInflated = maxInflatedBytes.coerceAtLeast(1)
        val header = LlsdBinary.parse(asset)
        val map = header.value.asLlsdMap() ?: throw IllegalArgumentException("Mesh header is not a map")
        val order = if (preferred != null) listOf(preferred) + LODS else LODS
        // A level whose block is cut off or corrupt (seen in real archives) is skipped in favour of the next one.
        var failure: Exception? = null
        for (lod in order) {
            val entry = map[lod].asLlsdMap() ?: continue
            val offset = (entry["offset"] as? Number)?.toInt() ?: continue
            val size = (entry["size"] as? Number)?.toInt() ?: continue
            if (size <= 0) continue
            val from = header.end + offset
            if (offset < 0 || from + size > asset.size) {
                failure = failure ?: IllegalArgumentException("Mesh block is outside the asset")
                continue
            }
            try {
                val block = LlsdBinary.parse(inflate(asset, from, size, safeMaxInflated))
                val skin = decodeSkin(asset, header.end, map["skin"].asLlsdMap(), safeMaxInflated)
                val faces = faces(block.value.asLlsdList() ?: throw IllegalArgumentException("Mesh block is not an array"), skin?.jointNames?.size ?: 0)
                val declared = map["skin"].asLlsdMap()?.let { (it["size"] as? Number)?.toInt() ?: 0 }?.let { it > 0 } ?: false
                return Decoded(lod, faces, declared, skin)
            } catch (e: Exception) {
                failure = failure ?: e
            }
        }
        failure?.let { throw it }
        throw IllegalArgumentException("Mesh has no geometry")
    }

    /** The rig, or null when the mesh has none or its skin block is unusable (the geometry still loads, unskinned). */
    private fun decodeSkin(asset: ByteArray, headerEnd: Int, entry: Map<*, *>?, maxInflatedBytes: Int): MeshSkin? {
        entry ?: return null
        val offset = (entry["offset"] as? Number)?.toInt() ?: return null
        val size = (entry["size"] as? Number)?.toInt() ?: return null
        val from = headerEnd + offset
        if (size <= 0 || offset < 0 || from + size > asset.size) return null
        return try {
            val m = LlsdBinary.parse(inflate(asset, from, size, maxInflatedBytes)).value.asLlsdMap() ?: return null
            val names = m["joint_names"].asLlsdList()?.mapNotNull { it as? String } ?: return null
            if (names.isEmpty() || names.size > 255) return null
            fun matrix(v: Any?): FloatArray? = (v.asLlsdList()?.mapNotNull { (it as? Number)?.toFloat() })?.toFloatArray()?.takeIf { it.size == 16 }
            val inverse = m["inverse_bind_matrix"].asLlsdList()?.map { matrix(it) ?: return null } ?: return null
            if (inverse.size != names.size) return null
            val altList = m["alt_inverse_bind_matrix"].asLlsdList()?.mapNotNull { matrix(it) }
            val alt = altList?.takeIf { it.size == names.size }
            MeshSkin(names, matrix(m["bind_shape_matrix"]) ?: IDENTITY, inverse, alt, (m["pelvis_offset"] as? Number)?.toFloat())
        } catch (_: Exception) {
            null
        }
    }

    private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /**
     * Per-vertex influences: for each vertex up to four (joint u8, weight u16) pairs; a joint byte of 0xFF ends a vertex that
     * has fewer than four (no weight follows it). Influences naming a joint the rig does not have are dropped and the rest
     * renormalised; a vertex left with nothing keeps zero weights.
     */
    private fun weights(raw: ByteArray, vertexCount: Int, jointCount: Int): Pair<IntArray, FloatArray>? {
        val joints = IntArray(vertexCount * 4)
        val w = FloatArray(vertexCount * 4)
        var p = 0
        for (v in 0 until vertexCount) {
            var read = 0 // pairs consumed from the file (at most four per vertex), valid or not
            var kept = 0
            while (read < 4) {
                if (p >= raw.size) return null // truncated: not trustworthy
                val j = raw[p++].toInt() and 0xFF
                if (j == 0xFF) break
                if (p + 2 > raw.size) return null
                val weight = u16(raw, p) / 65535f
                p += 2
                read++
                if (j < jointCount) {
                    joints[v * 4 + kept] = j
                    w[v * 4 + kept] = weight
                    kept++
                }
            }
            var sum = 0f
            for (i in 0 until 4) sum += w[v * 4 + i]
            if (sum > 1e-6f) for (i in 0 until 4) w[v * 4 + i] /= sum
        }
        return joints to w
    }

    private fun inflate(data: ByteArray, off: Int, len: Int, maxInflatedBytes: Int = DEFAULT_MAX_INFLATED_BYTES): ByteArray {
        val inf = Inflater()
        try {
            inf.setInput(data, off, len)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                require(out.size() <= maxInflatedBytes) { "Mesh block is too large" }
            }
            return out.toByteArray()
        } finally {
            inf.end()
        }
    }

    private fun floats(v: Any?): FloatArray? = (v.asLlsdList()?.mapNotNull { (it as? Number)?.toFloat() })?.toFloatArray()?.takeIf { it.size >= 3 }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    private fun faces(submeshes: List<Any?>, jointCount: Int = 0): List<MeshFace> {
        val out = ArrayList<MeshFace>()
        for ((index, sm) in submeshes.withIndex()) {
            val m = sm.asLlsdMap() ?: continue
            if (m["NoGeometry"] == true) continue
            val posBytes = m["Position"] as? ByteArray ?: continue
            val tris = m["TriangleList"] as? ByteArray ?: continue
            val dom = m["PositionDomain"].asLlsdMap()
            val min = floats(dom?.get("Min")) ?: floatArrayOf(-0.5f, -0.5f, -0.5f)
            val max = floats(dom?.get("Max")) ?: floatArrayOf(0.5f, 0.5f, 0.5f)
            val n = posBytes.size / 6
            if (n <= 0) continue
            val pos = FloatArray(n * 3)
            for (i in 0 until n) for (a in 0..2) pos[i * 3 + a] = min[a] + u16(posBytes, i * 6 + a * 2) / 65535f * (max[a] - min[a])

            val u16Count = tris.size / 2
            val validIndices = ArrayList<Int>((u16Count / 3) * 3)
            var t = 0
            while (t + 2 < u16Count) {
                val i0 = u16(tris, t * 2)
                val i1 = u16(tris, (t + 1) * 2)
                val i2 = u16(tris, (t + 2) * 2)
                if (i0 < n && i1 < n && i2 < n) {
                    validIndices += i0
                    validIndices += i1
                    validIndices += i2
                }
                t += 3
            }
            val idx = validIndices.toIntArray()

            val nb = m["Normal"] as? ByteArray
            val normals = if (nb != null && nb.size >= n * 6) {
                FloatArray(n * 3).also { arr ->
                    for (i in 0 until n) {
                        val b = i * 3
                        val nx = u16(nb, b * 2) / 65535f * 2f - 1f
                        val ny = u16(nb, (b + 1) * 2) / 65535f * 2f - 1f
                        val nz = u16(nb, (b + 2) * 2) / 65535f * 2f - 1f
                        val len = sqrt(nx * nx + ny * ny + nz * nz)
                        if (len > 1e-6f) {
                            arr[b] = nx / len
                            arr[b + 1] = ny / len
                            arr[b + 2] = nz / len
                        } else {
                            arr[b + 2] = 1f
                        }
                    }
                }
            } else {
                computeSmoothNormals(pos, idx)
            }

            val tb = m["TexCoord0"] as? ByteArray
            val td = m["TexCoord0Domain"].asLlsdMap()
            val tmin = floats(td?.get("Min")?.let { listOf(it.asLlsdList()?.getOrNull(0), it.asLlsdList()?.getOrNull(1), 0f) }) ?: floatArrayOf(0f, 0f, 0f)
            val tmax = floats(td?.get("Max")?.let { listOf(it.asLlsdList()?.getOrNull(0), it.asLlsdList()?.getOrNull(1), 0f) }) ?: floatArrayOf(1f, 1f, 0f)
            val uvs = if (tb != null && tb.size >= n * 4) FloatArray(n * 2) { i -> tmin[i % 2] + u16(tb, i * 2) / 65535f * (tmax[i % 2] - tmin[i % 2]) } else FloatArray(n * 2)
            val rig = if (jointCount > 0) (m["Weights"] as? ByteArray)?.let { weights(it, n, jointCount) } else null
            out += MeshFace(index, pos, normals, uvs, idx, rig?.first, rig?.second)
        }
        return out
    }
}
