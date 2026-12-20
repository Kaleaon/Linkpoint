package app.linkpoint.core.scene

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Configuration for converting a Biovision Hierarchy (`.bvh`) file into Second Life `.anim` v1.0. */
data class BvhEncodeOptions(
    val priority: Int = 4,
    val loop: Boolean = false,
    val loopInFraction: Float = 0f,
    val loopOutFraction: Float = 1f,
    val easeInSec: Float = 0.3f,
    val easeOutSec: Float = 0.3f,
    val emoteName: String = "",
    val handPose: Int = 1,
) {
    init {
        require(priority in 0..6) { "Animation priority must be in 0..6 (was $priority)" }
        require(easeInSec >= 0f && easeOutSec >= 0f) { "Ease durations must be non-negative" }
    }
}

/** Result of serializing a `.bvh` motion capture file into Second Life `.anim` v1.0 binary bytes. */
data class BvhEncodeResult(
    val animBytes: ByteArray,
    val durationSec: Float,
    val frameCount: Int,
    val jointCount: Int,
)

/**
 * Clean-room pure-Kotlin Biovision Hierarchy (`.bvh`) parser and Second Life `.anim` v1.0 binary
 * serializer (`LLKeyframeMotion` format, paired with [AnimDecoder]).
 *
 * Enforces Second Life's 60-second animation duration limit and maps standard Poser/BVH joint
 * names onto the Second Life avatar skeleton (`mPelvis`, `mTorso`, etc.).
 */
object BvhToAnimEncoder {

    const val SL_MAX_ANIMATION_DURATION_SEC = 60.0f
    private const val ANIM_VERSION = 1
    private const val ANIM_SUBVERSION = 0

    /** Parse [bvhBytes] (UTF-8 `.bvh` text) and serialize it into Second Life `.anim` v1.0 binary bytes. */
    fun encodeBvh(
        bvhBytes: ByteArray,
        options: BvhEncodeOptions = BvhEncodeOptions(),
    ): BvhEncodeResult {
        val compiled = BvhToAnimCompiler.compileWithMetadata(
            bvhBytes = bvhBytes,
            options = BvhCompileOptions(
                basePriority = options.priority,
                loop = options.loop,
                easeInDuration = options.easeInSec,
                easeOutDuration = options.easeOutSec,
                handPose = options.handPose,
                emoteName = options.emoteName,
            ),
        )
        val durationSec = compiled.anim.duration
        val loopIn = options.loopInFraction.coerceIn(0f, 1f) * durationSec
        val loopOut = (options.loopOutFraction.coerceIn(0f, 1f) * durationSec).coerceAtLeast(loopIn)
        val anim = compiled.anim.copy(
            loopInPoint = loopIn,
            loopOutPoint = loopOut,
            easeInDuration = options.easeInSec.coerceIn(0f, durationSec),
            easeOutDuration = options.easeOutSec.coerceIn(0f, durationSec),
        )

        return BvhEncodeResult(
            animBytes = encodeKeyframeAnim(anim),
            durationSec = durationSec,
            frameCount = compiled.frameCount,
            jointCount = anim.joints.size,
        )
    }

    /** Serialize a [KeyframeAnim] into Second Life binary `.anim` v1.0 bytes decodable by [AnimDecoder.decode]. */
    fun encodeKeyframeAnim(anim: KeyframeAnim): ByteArray {
        require(anim.duration.isFinite() && anim.duration >= 0f) { "Invalid animation duration: ${anim.duration}" }
        require(anim.duration <= SL_MAX_ANIMATION_DURATION_SEC + 1e-3f) {
            "Animation duration %.2fs exceeds Second Life's %.0fs limit".format(java.util.Locale.US, anim.duration, SL_MAX_ANIMATION_DURATION_SEC)
        }

        val out = ByteArrayOutputStream(1024)
        val tmp4 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        fun writeU16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun writeI32(v: Int) {
            tmp4.putInt(0, v)
            out.write(tmp4.array(), 0, 4)
        }
        fun writeF32(v: Float) {
            tmp4.putFloat(0, v)
            out.write(tmp4.array(), 0, 4)
        }
        fun writeCString(s: String) {
            out.write(s.toByteArray(Charsets.UTF_8))
            out.write(0)
        }

        val dur = anim.duration
        writeU16(ANIM_VERSION)
        writeU16(ANIM_SUBVERSION)
        writeI32(anim.basePriority)
        writeF32(dur)
        writeCString(anim.emoteName)
        writeF32(anim.loopInPoint.coerceIn(0f, dur))
        writeF32(anim.loopOutPoint.coerceIn(0f, dur))
        writeI32(if (anim.loop) 1 else 0)
        writeF32(anim.easeInDuration.coerceAtLeast(0f))
        writeF32(anim.easeOutDuration.coerceAtLeast(0f))
        writeI32(anim.handPose)
        writeI32(anim.joints.size)

        val ext = KeyframeAnim.MAX_ANIM_POS_EXTENT
        for (joint in anim.joints) {
            writeCString(joint.name)
            writeI32(joint.priority)
            writeI32(joint.rotations.size)
            for (rk in joint.rotations) {
                val q = canonicalizeQuat(rk.rotation)
                writeU16(floatToU16(rk.time, 0f, dur))
                writeU16(floatToU16(q.x, -1f, 1f))
                writeU16(floatToU16(q.y, -1f, 1f))
                writeU16(floatToU16(q.z, -1f, 1f))
            }
            writeI32(joint.positions.size)
            for (pk in joint.positions) {
                writeU16(floatToU16(pk.time, 0f, dur))
                writeU16(floatToU16(pk.position.x, -ext, ext))
                writeU16(floatToU16(pk.position.y, -ext, ext))
                writeU16(floatToU16(pk.position.z, -ext, ext))
            }
        }
        writeI32(0) // numConstraints
        return out.toByteArray()
    }

    private fun floatToU16(v: Float, lo: Float, hi: Float): Int {
        val span = hi - lo
        if (span <= 1e-7f) return 0
        val norm = ((v - lo) / span).coerceIn(0f, 1f)
        return (norm * 65535f).roundToInt().coerceIn(0, 65535)
    }

    private fun canonicalizeQuat(q: Quat): Quat {
        val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        if (len <= 1e-6f) return Quat.IDENTITY
        val inv = if (q.w < 0f) -1f / len else 1f / len
        return Quat(q.x * inv, q.y * inv, q.z * inv, q.w * inv)
    }
}
