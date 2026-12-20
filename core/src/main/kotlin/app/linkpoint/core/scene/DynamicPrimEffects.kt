package app.linkpoint.core.scene

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decoded Second Life `TextureAnim` block (`llSetTextureAnim`, 16 bytes on wire).
 *
 * Wire layout (`LLTextureAnim::unpackTAMessage`):
 * - byte 0: mode flags (ANIM_ON=0x01, LOOP=0x02, REVERSE=0x04, PING_PONG=0x08,
 *   SMOOTH=0x10, ROTATE=0x20, SCALE=0x40)
 * - byte 1: face (-1 / 255 = ALL_SIDES)
 * - byte 2: sizeX (u8)
 * - byte 3: sizeY (u8)
 * - bytes 4..7: start (f32)
 * - bytes 8..11: length (f32)
 * - bytes 12..15: rate (f32)
 */
data class TextureAnimParams(
    val mode: Int,
    val face: Int,
    val sizeX: Int,
    val sizeY: Int,
    val start: Float,
    val length: Float,
    val rate: Float,
) {
    val isEnabled: Boolean get() = (mode and ANIM_ON) != 0
    val isLoop: Boolean get() = (mode and LOOP) != 0
    val isReverse: Boolean get() = (mode and REVERSE) != 0
    val isPingPong: Boolean get() = (mode and PING_PONG) != 0
    val isSmooth: Boolean get() = (mode and SMOOTH) != 0
    val isRotate: Boolean get() = (mode and ROTATE) != 0
    val isScale: Boolean get() = (mode and SCALE) != 0

    fun appliesToFace(faceIndex: Int): Boolean = isEnabled && (face == ALL_SIDES || face == faceIndex)

    /**
     * Evaluate the animated UV transform at [timeSeconds] without allocating, writing
     * `[repeatU, repeatV, offsetU, offsetV, rotation]` into [out] (length >= [UV_SCRATCH_SIZE]).
     *
     * When [appliesToFace] is false for [faceIndex], writes the unmodified base values into [out].
     */
    fun evaluateUv(
        baseRepeatU: Float,
        baseRepeatV: Float,
        baseOffsetU: Float,
        baseOffsetV: Float,
        baseRotation: Float,
        faceIndex: Int,
        timeSeconds: Float,
        out: FloatArray,
    ) {
        require(out.size >= UV_SCRATCH_SIZE) { "out array must have length >= $UV_SCRATCH_SIZE, got ${out.size}" }
        out[UV_REPEAT_U] = baseRepeatU
        out[UV_REPEAT_V] = baseRepeatV
        out[UV_OFFSET_U] = baseOffsetU
        out[UV_OFFSET_V] = baseOffsetV
        out[UV_ROTATION] = baseRotation
        if (!appliesToFace(faceIndex)) return

        val safeStart = if (start.isFinite()) start else 0f
        val effectiveLength = if (length.isFinite() && length > 0f) length else 0f
        val rawPhase = timeSeconds * rate

        if (isRotate) {
            val span = if (effectiveLength > 0f) effectiveLength else (2.0 * PI).toFloat()
            val wrapped = wrapPhase(rawPhase, span)
            val phase = if (isSmooth) wrapped else floor(wrapped)
            val directed = if (isReverse) span - phase else phase
            val angle = safeStart + directed
            out[UV_ROTATION] = baseRotation + angle
            return
        }

        if (isScale) {
            val span = if (effectiveLength > 0f) effectiveLength else 1f
            val wrapped = wrapPhase(rawPhase, span)
            val phase = if (isSmooth) wrapped else floor(wrapped)
            val directed = if (isReverse) span - phase else phase
            val s = (safeStart + directed).coerceAtLeast(0.01f)
            out[UV_REPEAT_U] = baseRepeatU * s
            out[UV_REPEAT_V] = baseRepeatV * s
            return
        }

        // Slide / sprite-sheet frame animation.
        if (isSmooth) {
            val span = if (effectiveLength > 0f) effectiveLength else 1f
            val phase = wrapPhase(rawPhase, span)
            val directed = if (isReverse) span - phase else phase
            val delta = safeStart + directed
            out[UV_OFFSET_U] = baseOffsetU + delta
            return
        }

        val cols = sizeX.coerceAtLeast(1)
        val rows = sizeY.coerceAtLeast(1)
        val totalCells = cols * rows
        val frameCount = (if (effectiveLength > 0f) floor(effectiveLength).toInt() else totalCells).coerceAtLeast(1)
        val frame = wrapFrameIndex(rawPhase, frameCount)
        val orderedFrame = if (isReverse) frameCount - 1 - frame else frame
        val startFrame = floor(safeStart).toLong()
        val rawIdx = startFrame + orderedFrame.toLong()
        val totalCellsLong = totalCells.toLong()
        val idx = (((rawIdx % totalCellsLong) + totalCellsLong) % totalCellsLong).toInt()
        val col = idx % cols
        val row = idx / cols
        val cellU = 1f / cols
        val cellV = 1f / rows
        val offU = (col + 0.5f) * cellU - 0.5f
        val offV = 0.5f - (row + 0.5f) * cellV
        out[UV_REPEAT_U] = cellU
        out[UV_REPEAT_V] = cellV
        out[UV_OFFSET_U] = offU
        out[UV_OFFSET_V] = offV
    }

    /**
     * Evaluate the animated [FaceAppearance] UV transform at [timeSeconds], returning
     * a copy with updated `repeatU`, `repeatV`, `offsetU`, `offsetV`, and `rotation`.
     */
    fun applyTo(base: FaceAppearance, faceIndex: Int, timeSeconds: Float): FaceAppearance {
        if (!appliesToFace(faceIndex)) return base
        val uv = FloatArray(UV_SCRATCH_SIZE)
        evaluateUv(
            baseRepeatU = base.repeatU,
            baseRepeatV = base.repeatV,
            baseOffsetU = base.offsetU,
            baseOffsetV = base.offsetV,
            baseRotation = base.rotation,
            faceIndex = faceIndex,
            timeSeconds = timeSeconds,
            out = uv,
        )
        return base.copy(
            repeatU = uv[UV_REPEAT_U],
            repeatV = uv[UV_REPEAT_V],
            offsetU = uv[UV_OFFSET_U],
            offsetV = uv[UV_OFFSET_V],
            rotation = uv[UV_ROTATION],
        )
    }

    private fun wrapPhase(raw: Float, span: Float): Float {
        if (!raw.isFinite() || !span.isFinite() || span <= 1e-5f) return 0f
        if (!isLoop) return raw.coerceIn(0f, span)
        return if (isPingPong) {
            val two = span * 2f
            if (!two.isFinite()) return raw.coerceIn(0f, span)
            val m = ((raw % two) + two) % two
            if (m <= span) m else two - m
        } else {
            ((raw % span) + span) % span
        }
    }

    private fun wrapFrameIndex(raw: Float, frameCount: Int): Int {
        if (frameCount <= 1 || !raw.isFinite()) return 0
        val step = floor(raw).toLong()
        if (!isLoop) return step.coerceIn(0L, (frameCount - 1).toLong()).toInt()
        return if (isPingPong) {
            val last = (frameCount - 1).toLong()
            val period = last * 2L
            val m = ((step % period) + period) % period
            (if (m <= last) m else period - m).toInt()
        } else {
            val fc = frameCount.toLong()
            (((step % fc) + fc) % fc).toInt()
        }
    }

    companion object {
        const val ANIM_ON = 0x01
        const val LOOP = 0x02
        const val REVERSE = 0x04
        const val PING_PONG = 0x08
        const val SMOOTH = 0x10
        const val ROTATE = 0x20
        const val SCALE = 0x40
        const val ALL_SIDES = -1

        const val UV_REPEAT_U = 0
        const val UV_REPEAT_V = 1
        const val UV_OFFSET_U = 2
        const val UV_OFFSET_V = 3
        const val UV_ROTATION = 4
        const val UV_SCRATCH_SIZE = 5

        fun parse(bytes: ByteArray): TextureAnimParams? {
            if (bytes.size < 16) return null
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val mode = buf.get().toInt() and 0xFF
            val faceRaw = buf.get().toInt()
            val face = if (faceRaw == -1 || (faceRaw and 0xFF) == 0xFF) ALL_SIDES else (faceRaw and 0xFF)
            val sx = buf.get().toInt() and 0xFF
            val sy = buf.get().toInt() and 0xFF
            val start = buf.float.takeIf { it.isFinite() } ?: 0f
            val length = buf.float.takeIf { it.isFinite() } ?: 0f
            val rate = buf.float.takeIf { it.isFinite() } ?: 0f
            if ((mode and ANIM_ON) == 0) return null
            return TextureAnimParams(mode, face, sx, sy, start, length, rate)
        }
    }
}

/**
 * Decoded `PARAMS_FLEXIBLE` (`0x10`) extra-param block (16 bytes) for flexible prims
 * (skirts, hair ribbons, curtains, flags).
 */
data class FlexibleParams(
    val softness: Int = 2,
    val gravity: Float = 0.3f,
    val drag: Float = 2.0f,
    val wind: Float = 0.0f,
    val tension: Float = 1.0f,
    val force: Vec3 = Vec3.ZERO,
) {
    /**
     * Procedurally bend a prim's vertices along its local +Z spine (`z in [-0.5, +0.5]`,
     * anchored at `-0.5` base, free at `+0.5` tip) using world-space wind oscillation, gravity,
     * and constant force transformed into prim-local space by the inverse of [worldRot], scaled
     * by [softness] and [tension].
     */
    fun deformFace(
        face: MeshFace,
        timeSeconds: Float,
        windDir: Vec3 = DEFAULT_WIND_DIR,
        worldRot: Quat = Quat.IDENTITY,
    ): MeshFace {
        val n = face.vertexCount
        if (n == 0) return face
        val outPos = FloatArray(face.positions.size)
        val outNormals = FloatArray(face.positions.size)
        val _ = deformFaceInto(face, timeSeconds, outPos, outNormals, windDir, worldRot)
        return MeshFace(
            faceIndex = face.faceIndex,
            positions = outPos,
            normals = outNormals,
            uvs = face.uvs,
            indices = face.indices,
            skinJoints = face.skinJoints,
            skinWeights = face.skinWeights,
        )
    }

    /**
     * Allocation-free variant of [deformFace] that writes deformed positions into [outPositions]
     * and recomputed smooth normals into [outNormals].
     *
     * World-space forces ([windDir] * [wind], world `-Z` [gravity], and [force]) are rotated into
     * prim-local coordinates using the normalized conjugate of [worldRot] via scalar float math
     * so steady-state deformation allocates zero heap objects.
     *
     * Both [outPositions] and [outNormals] must have length `>= face.vertexCount * 3`.
     * Returns the number of vertices written (`face.vertexCount`).
     */
    fun deformFaceInto(
        face: MeshFace,
        timeSeconds: Float,
        outPositions: FloatArray,
        outNormals: FloatArray,
        windDir: Vec3 = DEFAULT_WIND_DIR,
        worldRot: Quat = Quat.IDENTITY,
    ): Int {
        val n = face.vertexCount
        if (n == 0) return 0
        val floatCount = n * 3
        require(outPositions.size >= floatCount) {
            "outPositions too small: ${outPositions.size} < $floatCount"
        }
        require(outNormals.size >= floatCount) {
            "outNormals too small: ${outNormals.size} < $floatCount"
        }
        val srcPos = face.positions
        val flexScale = ((softness.coerceIn(0, 3) + 1) * 0.08f) / tension.coerceAtLeast(0.25f)
        val swayFreq = (1.6f + wind.coerceIn(0f, 5f) * 0.7f) / (1f + drag.coerceIn(0f, 10f) * 0.15f)
        val gust = sin(timeSeconds * swayFreq) * 0.65f + sin(timeSeconds * swayFreq * 2.13f + 1.1f) * 0.35f

        val worldForceX = windDir.x * wind * gust + force.x
        val worldForceY = windDir.y * wind * gust + force.y
        val worldForceZ = windDir.z * wind * gust - gravity * 0.45f + force.z

        // Transform world-space forces into prim-local space via normalized conjugate(worldRot)
        // using primitive floats only to keep steady-state deformation allocation-free.
        val localForceX: Float
        val localForceY: Float
        val localForceZ: Float
        val qx = worldRot.x
        val qy = worldRot.y
        val qz = worldRot.z
        val qw = worldRot.w
        if (qx == 0f && qy == 0f && qz == 0f) {
            localForceX = worldForceX
            localForceY = worldForceY
            localForceZ = worldForceZ
        } else {
            val lenSq = qx * qx + qy * qy + qz * qz + qw * qw
            if (lenSq > 1e-12f && lenSq.isFinite()) {
                val invLen = 1f / sqrt(lenSq)
                val ix = -qx * invLen
                val iy = -qy * invLen
                val iz = -qz * invLen
                val iw = qw * invLen
                val tx = 2f * (iy * worldForceZ - iz * worldForceY)
                val ty = 2f * (iz * worldForceX - ix * worldForceZ)
                val tz = 2f * (ix * worldForceY - iy * worldForceX)
                localForceX = worldForceX + iw * tx + (iy * tz - iz * ty)
                localForceY = worldForceY + iw * ty + (iz * tx - ix * tz)
                localForceZ = worldForceZ + iw * tz + (ix * ty - iy * tx)
            } else {
                localForceX = worldForceX
                localForceY = worldForceY
                localForceZ = worldForceZ
            }
        }

        val bendX = localForceX * flexScale
        val bendY = localForceY * flexScale
        val bendZ = localForceZ * flexScale

        for (v in 0 until n) {
            val i = v * 3
            val z = srcPos[i + 2]
            // Normalize local Z from base (-0.5) to tip (+0.5); quadratic bend leaves anchor fixed.
            val t = (z + 0.5f).coerceIn(0f, 1f)
            val bend = t * t
            outPositions[i] = srcPos[i] + bendX * bend
            outPositions[i + 1] = srcPos[i + 1] + bendY * bend
            outPositions[i + 2] = z + bendZ * bend * 0.5f
        }
        computeSmoothNormalsInto(
            positions = outPositions,
            indices = face.indices,
            outNormals = outNormals,
            vertexCount = n,
            fallbackNormals = face.normals,
        )
        return n
    }

    /** Encode the 16-byte `PARAMS_FLEXIBLE` (`0x10`) wire payload (inverse of [parse]). */
    fun encode(): ByteArray {
        val out = ByteArray(16)
        val clampedSoftness = softness.coerceIn(0, 3)
        val tensionByte = ((if (tension.isFinite()) tension else 0f) * 10f).roundToInt().coerceIn(0, 127)
        val dragByte = ((if (drag.isFinite()) drag else 0f) * 10f).roundToInt().coerceIn(0, 127)
        val gravityByte = (((if (gravity.isFinite()) gravity else 0f) + 10f) * 10f).roundToInt().coerceIn(0, 255)
        val windByte = ((if (wind.isFinite()) wind else 0f) * 10f).roundToInt().coerceIn(0, 255)
        out[0] = (((clampedSoftness and 0x02) shl 6) or (tensionByte and 0x7F)).toByte()
        out[1] = (((clampedSoftness and 0x01) shl 7) or (dragByte and 0x7F)).toByte()
        out[2] = gravityByte.toByte()
        out[3] = windByte.toByte()
        val buf = ByteBuffer.wrap(out, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
        buf.putFloat(if (force.x.isFinite()) force.x else 0f)
        buf.putFloat(if (force.y.isFinite()) force.y else 0f)
        buf.putFloat(if (force.z.isFinite()) force.z else 0f)
        return out
    }

    companion object {
        const val EXTRA_PARAM_FLEXIBLE = 0x10
        val DEFAULT_WIND_DIR = Vec3(0.6f, 0.3f, 0f)

        fun parse(bytes: ByteArray): FlexibleParams? {
            if (bytes.size < 16) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val softness = ((b0 and 0x80) shr 6) or ((b1 and 0x80) shr 7)
            val tension = (b0 and 0x7F) / 10f
            val drag = (b1 and 0x7F) / 10f
            val gravity = (b2 / 10f) - 10f
            val wind = b3 / 10f
            val buf = ByteBuffer.wrap(bytes, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
            val fx = buf.float.takeIf { it.isFinite() } ?: 0f
            val fy = buf.float.takeIf { it.isFinite() } ?: 0f
            val fz = buf.float.takeIf { it.isFinite() } ?: 0f
            return FlexibleParams(softness, gravity, drag, wind, tension, Vec3(fx, fy, fz))
        }
    }
}

/**
 * Extended mesh flags (`PARAMS_EXTENDED_MESH` `0x70`) identifying **Animesh** rigged world
 * objects (`OBJECT_FLAG_ANIMESH = 0x00000001` in extended mesh flags).
 */
object ExtendedMeshFlags {
    const val EXTRA_PARAM_EXTENDED_MESH = 0x70
    const val FLAG_ANIMESH = 0x00000001L

    fun isAnimesh(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val flags = (bytes[0].toLong() and 0xFF) or
            ((bytes[1].toLong() and 0xFF) shl 8) or
            ((bytes[2].toLong() and 0xFF) shl 16) or
            ((bytes[3].toLong() and 0xFF) shl 24)
        return (flags and FLAG_ANIMESH) != 0L
    }
}
