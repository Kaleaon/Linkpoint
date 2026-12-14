package app.linkpoint.core.scene

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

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

    fun appliesToFace(faceIndex: Int): Boolean =
        isEnabled && (face == ALL_SIDES || face == faceIndex)

    /**
     * Evaluate the animated [FaceAppearance] UV transform at [timeSeconds], returning
     * a copy with updated `repeatU`, `repeatV`, `offsetU`, `offsetV`, and `rotation`.
     */
    fun applyTo(base: FaceAppearance, faceIndex: Int, timeSeconds: Float): FaceAppearance {
        if (!appliesToFace(faceIndex)) return base
        val totalFrames = if (length > 0f) length else (maxOf(1, sizeX) * maxOf(1, sizeY)).toFloat()
        val rawPhase = timeSeconds * rate
        val dir = if (isReverse) -1f else 1f

        if (isRotate) {
            val angle = if (isSmooth) {
                start + dir * rawPhase
            } else {
                start + dir * floor(rawPhase)
            }
            return base.copy(rotation = base.rotation + angle)
        }

        if (isScale) {
            val span = if (length > 0f) length else 1f
            val frac = wrapPhase(rawPhase, span)
            val s = (start + frac).coerceAtLeast(0.01f)
            return base.copy(repeatU = base.repeatU * s, repeatV = base.repeatV * s)
        }

        // Slide / sprite-sheet frame animation.
        if (isSmooth) {
            val slide = wrapPhase(rawPhase, if (length > 0f) length else 1f)
            val delta = if (isReverse) -slide else slide
            return base.copy(offsetU = base.offsetU + delta)
        }

        val cols = sizeX.coerceAtLeast(1)
        val rows = sizeY.coerceAtLeast(1)
        val frameCount = totalFrames.coerceAtLeast(1f)
        val stepped = wrapPhase(rawPhase, frameCount)
        val idx = (start + if (isReverse) (frameCount - 1f - stepped) else stepped).toInt().coerceAtLeast(0) % (cols * rows)
        val col = idx % cols
        val row = idx / cols
        val cellU = 1f / cols
        val cellV = 1f / rows
        val offU = (col + 0.5f) * cellU - 0.5f
        val offV = 0.5f - (row + 0.5f) * cellV
        return base.copy(
            repeatU = cellU,
            repeatV = cellV,
            offsetU = offU,
            offsetV = offV,
        )
    }

    private fun wrapPhase(raw: Float, span: Float): Float {
        if (span <= 1e-5f) return 0f
        if (!isLoop) return raw.coerceIn(0f, span)
        return if (isPingPong) {
            val two = span * 2f
            val m = ((raw % two) + two) % two
            if (m <= span) m else two - m
        } else {
            ((raw % span) + span) % span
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
     * anchored at `-0.5` base, free at `+0.5` tip) using wind oscillation, gravity, and
     * constant force scaled by [softness] and [tension].
     */
    fun deformFace(face: MeshFace, timeSeconds: Float, windDir: Vec3 = Vec3(0.6f, 0.3f, 0f)): MeshFace {
        val n = face.vertexCount
        if (n == 0) return face
        val outPos = face.positions.copyOf()
        val flexScale = ((softness.coerceIn(0, 3) + 1) * 0.08f) / tension.coerceAtLeast(0.25f)
        val swayFreq = (1.6f + wind.coerceIn(0f, 5f) * 0.7f) / (1f + drag.coerceIn(0f, 10f) * 0.15f)
        val gust = sin(timeSeconds * swayFreq) * 0.65f + sin(timeSeconds * swayFreq * 2.13f + 1.1f) * 0.35f

        val bendX = (windDir.x * wind * gust + force.x) * flexScale
        val bendY = (windDir.y * wind * gust + force.y) * flexScale
        val bendZ = (-gravity * 0.45f + force.z) * flexScale

        for (v in 0 until n) {
            val i = v * 3
            val z = outPos[i + 2]
            // Normalize local Z from base (-0.5) to tip (+0.5); quadratic bend leaves anchor fixed.
            val t = (z + 0.5f).coerceIn(0f, 1f)
            val bend = t * t
            outPos[i] += bendX * bend
            outPos[i + 1] += bendY * bend
            outPos[i + 2] += bendZ * bend * 0.5f
        }
        val outNormals = computeSmoothNormals(outPos, face.indices, fallbackNormals = face.normals)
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

    companion object {
        const val EXTRA_PARAM_FLEXIBLE = 0x10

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
