package app.linkpoint.core.scene

import java.util.UUID

/** Appearance of one prim face, from the TextureEntry block. */
data class FaceAppearance(
    val textureId: UUID,
    /** RGBA, each 0..1. */
    val color: FloatArray,
    val repeatU: Float,
    val repeatV: Float,
    val glow: Float,
    val offsetU: Float = 0f,
    val offsetV: Float = 0f,
    val rotation: Float = 0f,
    /** The face is drawn without lighting. */
    val fullbright: Boolean = false,
    /** Legacy Blinn-Phong material hash (RenderMaterials capability), or [NULL_ID] if absent. */
    val materialId: UUID = NULL_ID,
) {
    override fun equals(other: Any?) = other is FaceAppearance && textureId == other.textureId && color.contentEquals(other.color) &&
        repeatU == other.repeatU && repeatV == other.repeatV && glow == other.glow &&
        offsetU == other.offsetU && offsetV == other.offsetV && rotation == other.rotation && fullbright == other.fullbright &&
        materialId == other.materialId
    override fun hashCode() = (((textureId.hashCode() * 31 + color.contentHashCode()) * 31 + repeatU.hashCode()) * 31 + offsetU.hashCode() + (if (fullbright) 1 else 0)) * 31 + materialId.hashCode()

    /** True when the face has a texture that must be fetched (not the null id and not the viewer's blank white texture). */
    val hasTexture: Boolean get() = textureId != NULL_ID && textureId != BLANK_ID

    companion object {
        val NULL_ID = UUID(0, 0)

        /** The grid's built-in plain white texture. */
        val BLANK_ID: UUID = UUID.fromString("5748decc-f629-461c-9a36-a35a221fe21f")
    }
}

/** The per-face colours and texture ids of an object. Faces without an exception use [default]. */
class TextureEntry(val default: FaceAppearance, private val faces: Map<Int, FaceAppearance>) {
    fun face(i: Int): FaceAppearance = faces[i] ?: default
    val explicitFaces: Set<Int> get() = faces.keys

    fun withFace(faceIndex: Int, appearance: FaceAppearance): TextureEntry = if (faceIndex < 0) copyWithDefault(appearance) else TextureEntry(default, faces + (faceIndex to appearance))

    fun copyWithDefault(newDefault: FaceAppearance, clearExplicit: Boolean = false): TextureEntry = TextureEntry(newDefault, if (clearExplicit) emptyMap() else faces)

    /** Serialize to Second Life's compact bitfield-run TextureEntry wire encoding (inverse of [parse]). */
    fun serialize(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun writeUuid(u: UUID) {
            for (s in 56 downTo 0 step 8) out.write(((u.mostSignificantBits ushr s) and 0xFF).toInt())
            for (s in 56 downTo 0 step 8) out.write(((u.leastSignificantBits ushr s) and 0xFF).toInt())
        }
        fun writeFloat(v: Float) {
            val bits = java.lang.Float.floatToIntBits(v)
            out.write(bits and 0xFF)
            out.write((bits ushr 8) and 0xFF)
            out.write((bits ushr 16) and 0xFF)
            out.write((bits ushr 24) and 0xFF)
        }
        fun writeColor(c: FloatArray) {
            for (i in 0 until 4) {
                val inv = (255 - Math.round((c.getOrNull(i) ?: 1f).coerceIn(0f, 1f) * 255f)).coerceIn(0, 255)
                out.write(inv)
            }
        }
        fun writeS16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun writeU16(v: Int) = writeS16(v)
        fun writeBitfield(mask: Long) {
            if (mask == 0L) {
                out.write(0)
                return
            }
            val bytes = ArrayList<Int>()
            var rem = mask
            while (rem != 0L) {
                bytes += (rem and 0x7FL).toInt()
                rem = rem ushr 7
            }
            for (i in bytes.size - 1 downTo 0) {
                val b = bytes[i] or (if (i > 0) 0x80 else 0)
                out.write(b)
            }
        }
        fun <T> writeSection(
            defVal: T,
            faceGetter: (FaceAppearance) -> T,
            equalFn: (T, T) -> Boolean,
            writeFn: (T) -> Unit,
        ) {
            writeFn(defVal)
            val buckets = LinkedHashMap<Any, Pair<T, Long>>()
            for ((idx, fa) in faces) {
                if (idx !in 0..63) continue
                val v = faceGetter(fa)
                if (!equalFn(v, defVal)) {
                    val existing = buckets.entries.firstOrNull { equalFn(it.value.first, v) }
                    if (existing != null) {
                        buckets[existing.key] = existing.value.first to (existing.value.second or (1L shl idx))
                    } else {
                        buckets[idx] = v to (1L shl idx)
                    }
                }
            }
            for ((v, mask) in buckets.values) {
                writeBitfield(mask)
                writeFn(v)
            }
            out.write(0)
        }

        writeSection(default.textureId, { it.textureId }, { a, b -> a == b }, ::writeUuid)
        writeSection(default.color, { it.color }, { a, b -> a.contentEquals(b) }, ::writeColor)
        writeSection(default.repeatU, { it.repeatU }, { a, b -> a == b }, ::writeFloat)
        writeSection(default.repeatV, { it.repeatV }, { a, b -> a == b }, ::writeFloat)
        writeSection(default.offsetU, { it.offsetU }, { a, b -> Math.abs(a - b) < 1e-4f }) { v ->
            writeS16(Math.round(v.coerceIn(-1f, 1f) * 32767f))
        }
        writeSection(default.offsetV, { it.offsetV }, { a, b -> Math.abs(a - b) < 1e-4f }) { v ->
            writeS16(Math.round(v.coerceIn(-1f, 1f) * 32767f))
        }
        writeSection(default.rotation, { it.rotation }, { a, b -> Math.abs(a - b) < 1e-4f }) { v ->
            val twoPi = (2.0 * Math.PI).toFloat()
            val norm = ((v % twoPi) + twoPi) % twoPi
            writeU16(Math.round(norm / twoPi * 32768f).coerceIn(0, 65535))
        }
        writeSection(default.fullbright, { it.fullbright }, { a, b -> a == b }) { fb ->
            out.write(if (fb) 0x20 else 0x00)
        }
        // Media flags section (default 0)
        out.write(0)
        out.write(0)
        // Glow section
        writeSection(default.glow, { it.glow }, { a, b -> Math.abs(a - b) < 1f / 510f }) { g ->
            out.write(Math.round(g.coerceIn(0f, 1f) * 255f).coerceIn(0, 255))
        }
        // Trailing legacy Blinn-Phong materialId hash section (16 bytes per face); omitted when all faces are null.
        if (default.materialId != FaceAppearance.NULL_ID || faces.values.any { it.materialId != FaceAppearance.NULL_ID }) {
            writeSection(default.materialId, { it.materialId }, { a, b -> a == b }, ::writeUuid)
        }
        return out.toByteArray()
    }

    companion object {
        /** Returns null when the block is too short to hold a texture entry (some updates send none). */
        fun parse(data: ByteArray, start: Int = 0, length: Int = data.size - start): TextureEntry? {
            if (length < 16) return null
            val end = start + length
            var pos = start
            fun more() = pos < end

            // Each section: a default value, then (face bitfield, value) pairs until a zero bitfield.
            fun <T> section(size: Int, read: (Int) -> T): Pair<T, Map<Int, T>> {
                if (pos + size > end) throw IllegalArgumentException("Truncated texture entry")
                val default = read(pos)
                pos += size
                val map = HashMap<Int, T>()
                while (more()) {
                    var bits = 0L
                    var count = 0
                    var b: Int
                    do {
                        if (pos >= end) return default to map
                        b = data[pos++].toInt() and 0xFF
                        bits = (bits shl 7) or (b and 0x7F).toLong()
                        count += 7
                    } while (b and 0x80 != 0)
                    if (bits == 0L) break
                    if (pos + size > end) throw IllegalArgumentException("Truncated texture entry")
                    val v = read(pos)
                    pos += size
                    for (face in 0 until minOf(count, 64)) if (bits and (1L shl face) != 0L) map[face] = v
                }
                return default to map
            }

            fun uuidAt(p: Int): UUID {
                var msb = 0L
                var lsb = 0L
                for (i in 0 until 8) msb = (msb shl 8) or (data[p + i].toLong() and 0xFF)
                for (i in 8 until 16) lsb = (lsb shl 8) or (data[p + i].toLong() and 0xFF)
                return UUID(msb, lsb)
            }
            fun floatAt(p: Int) = java.lang.Float.intBitsToFloat(
                (data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8) or ((data[p + 2].toInt() and 0xFF) shl 16) or ((data[p + 3].toInt() and 0xFF) shl 24),
            )

            val textures = section(16, ::uuidAt)
            // Colours are stored inverted: 255 means 0.
            val colors = section(4) { p -> FloatArray(4) { i -> (255 - (data[p + i].toInt() and 0xFF)) / 255f } }
            val repU = section(4, ::floatAt)
            val repV = section(4, ::floatAt)
            fun s16(p: Int) = ((data[p].toInt() and 0xFF) or (data[p + 1].toInt() shl 8)).toShort().toInt()
            val offU = section(2) { p -> s16(p) / 32767f }
            val offV = section(2) { p -> s16(p) / 32767f }
            val rot = section(2) { p -> ((data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8)) / 32768f * (2f * Math.PI.toFloat()) }
            val mat = section(1) { p -> data[p].toInt() and 0xFF } // bit 0x20: fullbright
            section(1) { 0 } // media flags
            val glow = if (more()) section(1) { p -> (data[p].toInt() and 0xFF) / 255f } else 0f to emptyMap()
            val materialIds = if (pos + 16 <= end) section(16, ::uuidAt) else FaceAppearance.NULL_ID to emptyMap()

            val default = FaceAppearance(
                textures.first, colors.first, repU.first, repV.first, glow.first,
                offU.first, offV.first, rot.first, mat.first and 0x20 != 0,
                materialId = materialIds.first,
            )
            val all = HashSet<Int>().apply {
                addAll(textures.second.keys)
                addAll(colors.second.keys)
                addAll(repU.second.keys)
                addAll(repV.second.keys)
                addAll(glow.second.keys)
                addAll(offU.second.keys)
                addAll(offV.second.keys)
                addAll(rot.second.keys)
                addAll(mat.second.keys)
                addAll(materialIds.second.keys)
            }
            val faces = all.associateWith { f ->
                FaceAppearance(
                    textures.second[f] ?: textures.first, colors.second[f] ?: colors.first,
                    repU.second[f] ?: repU.first, repV.second[f] ?: repV.first, glow.second[f] ?: glow.first,
                    offU.second[f] ?: offU.first, offV.second[f] ?: offV.first, rot.second[f] ?: rot.first,
                    ((mat.second[f] ?: mat.first) and 0x20) != 0,
                    materialId = materialIds.second[f] ?: materialIds.first,
                )
            }
            return TextureEntry(default, faces)
        }
    }
}
