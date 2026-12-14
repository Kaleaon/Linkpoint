package app.linkpoint.core.scene

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decoded Second Life / OpenSim `.anim` binary keyframe animation asset (format version 1.0,
 * `llcharacter/llkeyframemotion.cpp`).
 *
 * Supports base skeleton, Bento hand/face/wing/tail/hind-limb joints, U16-quantized rotation
 * and position tracks, looping windows, and ease-in / ease-out envelopes.
 */
data class KeyframeAnim(
    val version: Int,
    val subVersion: Int,
    val basePriority: Int,
    val duration: Float,
    val emoteName: String,
    val loopInPoint: Float,
    val loopOutPoint: Float,
    val loop: Boolean,
    val easeInDuration: Float,
    val easeOutDuration: Float,
    val handPose: Int,
    val joints: List<JointTrack>,
    val constraints: List<AnimConstraint> = emptyList(),
) {
    data class RotKey(val time: Float, val rotation: Quat)
    data class PosKey(val time: Float, val position: Vec3)

    data class JointTrack(
        val name: String,
        val priority: Int,
        val rotations: List<RotKey>,
        val positions: List<PosKey>,
    )

    data class AnimConstraint(
        val chainLength: Int,
        val constraintType: Int,
        val sourceVolume: String,
        val sourceOffset: Vec3,
        val targetVolume: String,
        val targetOffset: Vec3,
        val targetDir: Vec3,
        val easeInStart: Float,
        val easeInStop: Float,
        val easeOutStart: Float,
        val easeOutStop: Float,
    )

    /**
     * Map an elapsed playback time [elapsedSec] (since track start) into the animation's
     * timeline `[0, duration]`, respecting [loop], [loopInPoint], and [loopOutPoint].
     */
    fun sampleTime(elapsedSec: Float): Float {
        if (duration <= 1e-5f) return 0f
        if (!loop) return elapsedSec.coerceIn(0f, duration)
        val inPt = loopInPoint.coerceIn(0f, duration)
        val outPt = loopOutPoint.coerceIn(inPt, duration)
        val loopSpan = outPt - inPt
        if (elapsedSec <= inPt || loopSpan <= 1e-5f) {
            return elapsedSec.coerceIn(0f, duration)
        }
        val over = (elapsedSec - inPt) % loopSpan
        return inPt + if (over < 0f) over + loopSpan else over
    }

    /** Sample interpolated local rotation for [track] at timeline time [t], or null if no rot keys. */
    fun sampleRotation(track: JointTrack, t: Float): Quat? {
        val keys = track.rotations
        if (keys.isEmpty()) return null
        if (keys.size == 1 || t <= keys.first().time) return keys.first().rotation
        if (t >= keys.last().time) return keys.last().rotation
        var lo = 0
        var hi = keys.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid].time <= t) lo = mid else hi = mid
        }
        val a = keys[lo]
        val b = keys[hi]
        val span = b.time - a.time
        if (span <= 1e-6f) return b.rotation
        val alpha = ((t - a.time) / span).coerceIn(0f, 1f)
        return slerpQuat(a.rotation, b.rotation, alpha)
    }

    /** Sample interpolated local position offset for [track] at timeline time [t], or null if no pos keys. */
    fun samplePosition(track: JointTrack, t: Float): Vec3? {
        val keys = track.positions
        if (keys.isEmpty()) return null
        if (keys.size == 1 || t <= keys.first().time) return keys.first().position
        if (t >= keys.last().time) return keys.last().position
        var lo = 0
        var hi = keys.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid].time <= t) lo = mid else hi = mid
        }
        val a = keys[lo]
        val b = keys[hi]
        val span = b.time - a.time
        if (span <= 1e-6f) return b.position
        val alpha = ((t - a.time) / span).coerceIn(0f, 1f)
        return Vec3(
            a.position.x + (b.position.x - a.position.x) * alpha,
            a.position.y + (b.position.y - a.position.y) * alpha,
            a.position.z + (b.position.z - a.position.z) * alpha,
        )
    }

    companion object {
        const val MAX_ANIM_POS_EXTENT = 5.0f

        /**
         * Spherical linear interpolation between unit quaternions [a] and [b] — the
         * interpolation the official viewer (`LLKeyframeMotion`) uses for `.anim`
         * rotation keys, giving constant angular velocity between keys. The previous
         * normalized lerp ran fast near the keys and slow mid-span; the difference
         * is small per key but accumulates across a multi-key track.
         *
         * Takes the shortest arc (negates [b] when the dot is negative, since q and
         * -q are the same rotation). Falls back to [nlerpQuat] when the quaternions
         * are near-identical, where sin(theta) ~ 0 would divide by ~0.
         */
        internal fun slerpQuat(a: Quat, b: Quat, t: Float): Quat {
            var bx = b.x
            var by = b.y
            var bz = b.z
            var bw = b.w
            var dot = a.x * bx + a.y * by + a.z * bz + a.w * bw
            if (dot < 0f) {
                bx = -bx
                by = -by
                bz = -bz
                bw = -bw
                dot = -dot
            }
            if (dot > 1f - 1e-6f) {
                return nlerpQuat(a, Quat(bx, by, bz, bw), t)
            }
            val theta = acos(dot.coerceIn(-1f, 1f))
            val sinTheta = sin(theta)
            val w0 = sin((1f - t) * theta) / sinTheta
            val w1 = sin(t * theta) / sinTheta
            return Quat(
                a.x * w0 + bx * w1,
                a.y * w0 + by * w1,
                a.z * w0 + bz * w1,
                a.w * w0 + bw * w1,
            )
        }

        /**
         * Normalized lerp between unit quaternions — kept as the near-identical
         * fallback for [slerpQuat], not as a general interpolator.
         */
        internal fun nlerpQuat(a: Quat, b: Quat, t: Float): Quat {
            var bx = b.x
            var by = b.y
            var bz = b.z
            var bw = b.w
            val dot = a.x * bx + a.y * by + a.z * bz + a.w * bw
            if (dot < 0f) {
                bx = -bx
                by = -by
                bz = -bz
                bw = -bw
            }
            val omt = 1f - t
            val x = a.x * omt + bx * t
            val y = a.y * omt + by * t
            val z = a.z * omt + bz * t
            val w = a.w * omt + bw * t
            val len = sqrt(x * x + y * y + z * z + w * w)
            return if (len > 1e-6f) Quat(x / len, y / len, z / len, w / len) else Quat.IDENTITY
        }
    }
}

/**
 * Pure-Kotlin parser for Second Life's binary `.anim` asset format (`LLKeyframeMotion::deserialize`).
 */
object AnimDecoder {
    private const val MAX_JOINTS = 256
    private const val MAX_KEYS_PER_JOINT = 65_536
    private const val MAX_CONSTRAINTS = 64

    fun decode(bytes: ByteArray): KeyframeAnim {
        require(bytes.size >= 36) { "Truncated .anim header (${bytes.size} bytes)" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val version = buf.short.toInt() and 0xFFFF
        val subVersion = buf.short.toInt() and 0xFFFF
        require(version == 1 && (subVersion == 0 || subVersion == 1)) {
            "Unsupported .anim version $version.$subVersion"
        }

        val basePriority = buf.int
        val duration = buf.float.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val emoteName = readCString(buf)
        val loopIn = buf.float.takeIf { it.isFinite() } ?: 0f
        val loopOut = buf.float.takeIf { it.isFinite() } ?: duration
        val loop = buf.int != 0
        val easeIn = buf.float.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val easeOut = buf.float.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val handPose = buf.int
        val numJoints = buf.int
        require(numJoints in 0..MAX_JOINTS) { "Invalid .anim joint count: $numJoints" }

        val joints = ArrayList<KeyframeAnim.JointTrack>(numJoints)
        repeat(numJoints) {
            val jointName = readCString(buf)
            val jointPriority = buf.int
            val numRotKeys = buf.int
            require(numRotKeys in 0..MAX_KEYS_PER_JOINT) { "Invalid rotation key count: $numRotKeys" }

            val rots = ArrayList<KeyframeAnim.RotKey>(numRotKeys)
            repeat(numRotKeys) {
                val time = u16ToFloat(buf.short.toInt() and 0xFFFF, 0f, duration)
                val qx = u16ToFloat(buf.short.toInt() and 0xFFFF, -1f, 1f)
                val qy = u16ToFloat(buf.short.toInt() and 0xFFFF, -1f, 1f)
                val qz = u16ToFloat(buf.short.toInt() and 0xFFFF, -1f, 1f)
                val wSq = (1f - (qx * qx + qy * qy + qz * qz)).coerceAtLeast(0f)
                val qw = sqrt(wSq)
                val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
                val q = if (len > 1e-6f) Quat(qx / len, qy / len, z = qz / len, w = qw / len) else Quat.IDENTITY
                rots += KeyframeAnim.RotKey(time, q)
            }

            val numPosKeys = buf.int
            require(numPosKeys in 0..MAX_KEYS_PER_JOINT) { "Invalid position key count: $numPosKeys" }
            val positions = ArrayList<KeyframeAnim.PosKey>(numPosKeys)
            repeat(numPosKeys) {
                val time = u16ToFloat(buf.short.toInt() and 0xFFFF, 0f, duration)
                val px = u16ToFloat(buf.short.toInt() and 0xFFFF, -KeyframeAnim.MAX_ANIM_POS_EXTENT, KeyframeAnim.MAX_ANIM_POS_EXTENT)
                val py = u16ToFloat(buf.short.toInt() and 0xFFFF, -KeyframeAnim.MAX_ANIM_POS_EXTENT, KeyframeAnim.MAX_ANIM_POS_EXTENT)
                val pz = u16ToFloat(buf.short.toInt() and 0xFFFF, -KeyframeAnim.MAX_ANIM_POS_EXTENT, KeyframeAnim.MAX_ANIM_POS_EXTENT)
                positions += KeyframeAnim.PosKey(time, Vec3(px, py, pz))
            }

            joints += KeyframeAnim.JointTrack(jointName, jointPriority, rots, positions)
        }

        val constraints = ArrayList<KeyframeAnim.AnimConstraint>()
        if (buf.remaining() >= 4) {
            val numConstraints = buf.int
            if (numConstraints in 1..MAX_CONSTRAINTS) {
                repeat(numConstraints) {
                    if (buf.remaining() < 2 + 16 + 12 + 16 + 12 + 12 + 16) return@repeat
                    val chainLength = buf.get().toInt() and 0xFF
                    val constraintType = buf.get().toInt() and 0xFF
                    val srcVol = readFixedString(buf, 16)
                    val srcOff = Vec3(buf.float, buf.float, buf.float)
                    val dstVol = readFixedString(buf, 16)
                    val dstOff = Vec3(buf.float, buf.float, buf.float)
                    val dstDir = Vec3(buf.float, buf.float, buf.float)
                    val easeInStart = buf.float
                    val easeInStop = buf.float
                    val easeOutStart = buf.float
                    val easeOutStop = buf.float
                    constraints += KeyframeAnim.AnimConstraint(
                        chainLength, constraintType, srcVol, srcOff, dstVol, dstOff, dstDir,
                        easeInStart, easeInStop, easeOutStart, easeOutStop,
                    )
                }
            }
        }

        return KeyframeAnim(
            version = version,
            subVersion = subVersion,
            basePriority = basePriority,
            duration = duration,
            emoteName = emoteName,
            loopInPoint = loopIn,
            loopOutPoint = loopOut,
            loop = loop,
            easeInDuration = easeIn,
            easeOutDuration = easeOut,
            handPose = handPose,
            joints = joints,
            constraints = constraints,
        )
    }

    /** Encode a [KeyframeAnim] back into SL v1.0 `.anim` wire bytes (used for tests & local assets). */
    fun encode(anim: KeyframeAnim): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun s32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun f32(v: Float) = s32(java.lang.Float.floatToRawIntBits(v))
        fun cstr(s: String) {
            out.write(s.toByteArray(Charsets.UTF_8))
            out.write(0)
        }

        u16(anim.version)
        u16(anim.subVersion)
        s32(anim.basePriority)
        f32(anim.duration)
        cstr(anim.emoteName)
        f32(anim.loopInPoint)
        f32(anim.loopOutPoint)
        s32(if (anim.loop) 1 else 0)
        f32(anim.easeInDuration)
        f32(anim.easeOutDuration)
        s32(anim.handPose)
        s32(anim.joints.size)
        for (j in anim.joints) {
            cstr(j.name)
            s32(j.priority)
            s32(j.rotations.size)
            for (k in j.rotations) {
                val sign = if (k.rotation.w < 0f) -1f else 1f
                u16(floatToU16(k.time, 0f, anim.duration))
                u16(floatToU16(k.rotation.x * sign, -1f, 1f))
                u16(floatToU16(k.rotation.y * sign, -1f, 1f))
                u16(floatToU16(k.rotation.z * sign, -1f, 1f))
            }
            s32(j.positions.size)
            for (k in j.positions) {
                u16(floatToU16(k.time, 0f, anim.duration))
                u16(floatToU16(k.position.x, -KeyframeAnim.MAX_ANIM_POS_EXTENT, KeyframeAnim.MAX_ANIM_POS_EXTENT))
                u16(floatToU16(k.position.y, -KeyframeAnim.MAX_ANIM_POS_EXTENT, KeyframeAnim.MAX_ANIM_POS_EXTENT))
                u16(floatToU16(k.position.z, -KeyframeAnim.MAX_ANIM_POS_EXTENT, KeyframeAnim.MAX_ANIM_POS_EXTENT))
            }
        }
        s32(0) // constraints count
        return out.toByteArray()
    }

    internal fun u16ToFloat(raw: Int, lower: Float, upper: Float): Float {
        val delta = upper - lower
        if (abs(delta) < 1e-8f) return lower
        var v = (raw / 65535.0f) * delta + lower
        // Snap near-zero values cleanly so identity rotations stay exact (LLKeyframeMotion convention).
        if (abs(v) < delta / 65535.0f) v = 0f
        return v
    }

    internal fun floatToU16(value: Float, lower: Float, upper: Float): Int {
        val delta = upper - lower
        if (abs(delta) < 1e-8f) return 0
        val norm = ((value.coerceIn(lower, upper) - lower) / delta).coerceIn(0f, 1f)
        return (norm * 65535f + 0.5f).toInt().coerceIn(0, 65535)
    }

    private fun readCString(buf: ByteBuffer): String {
        val start = buf.position()
        while (buf.hasRemaining()) {
            if (buf.get().toInt() == 0) {
                val len = buf.position() - start - 1
                val bytes = ByteArray(len)
                val endPos = buf.position()
                buf.position(start)
                buf.get(bytes)
                buf.position(endPos)
                return String(bytes, Charsets.UTF_8)
            }
        }
        throw IllegalArgumentException("Unterminated string in .anim asset")
    }

    private fun readFixedString(buf: ByteBuffer, len: Int): String {
        val bytes = ByteArray(len)
        buf.get(bytes)
        val nul = bytes.indexOf(0)
        val count = if (nul >= 0) nul else len
        return String(bytes, 0, count, Charsets.UTF_8)
    }
}

/**
 * Downloads Second Life `.anim` assets from the region's `ViewerAsset` capability
 * (`/?animation_id=<uuid>`) and decodes them on demand. Results (including failures)
 * are cached so each animation UUID is requested once per region session.
 */
class AnimFetcher(
    http: Http,
    scope: CoroutineScope,
    capability: () -> String?,
    maxConcurrent: Int = 4,
    diskCache: DiskByteCache? = null,
    maxCachedBytes: Long = DEFAULT_MAX_ANIM_CACHE_BYTES,
) {
    private val cache = CapabilityAssetCache(
        http = http,
        scope = scope,
        capability = capability,
        queryParam = "animation_id",
        label = "Animation",
        maxConcurrent = maxConcurrent,
        headers = emptyMap(),
        timeoutMs = 30_000,
        diskCache = diskCache,
        cacheKeyPrefix = "anim",
        maxCachedBytes = maxCachedBytes,
        sizeOf = ::estimateAnimBytes,
        decode = AnimDecoder::decode,
    )

    fun peek(id: UUID): KeyframeAnim? = cache.peek(id)

    fun request(id: UUID): Deferred<Result<KeyframeAnim>>? = cache.request(id)

    fun failure(id: UUID): Throwable? = cache.failure(id)

    fun trimMemory() {
        cache.trimMemory()
    }

    fun clear() {
        cache.clear()
    }

    companion object {
        const val DEFAULT_MAX_ANIM_CACHE_BYTES: Long = 8L * 1024 * 1024

        internal fun estimateAnimBytes(anim: KeyframeAnim): Long {
            val baseOverhead = 128L + anim.emoteName.length * 2L
            var jointBytes = 0L
            for (joint in anim.joints) {
                jointBytes += 64L + joint.name.length * 2L +
                    joint.rotations.size * 48L +
                    joint.positions.size * 48L
            }
            var constraintBytes = 0L
            for (constraint in anim.constraints) {
                constraintBytes += 128L +
                    constraint.sourceVolume.length * 2L +
                    constraint.targetVolume.length * 2L
            }
            return baseOverhead + jointBytes + constraintBytes
        }
    }
}
