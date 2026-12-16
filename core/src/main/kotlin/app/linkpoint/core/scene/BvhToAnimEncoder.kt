package app.linkpoint.core.scene

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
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
    private const val DEG_TO_RAD = (PI / 180.0).toFloat()

    /** Standard BVH / Poser bone name aliases mapped to Second Life skeleton joint names. */
    private val BVH_TO_SL_JOINT: Map<String, String> = mapOf(
        "hip" to "mPelvis",
        "hips" to "mPelvis",
        "pelvis" to "mPelvis",
        "abdomen" to "mTorso",
        "waist" to "mTorso",
        "torso" to "mTorso",
        "chest" to "mChest",
        "spine" to "mTorso",
        "spine1" to "mChest",
        "neck" to "mNeck",
        "head" to "mHead",
        "lcollar" to "mCollarLeft",
        "rcollar" to "mCollarRight",
        "lshldr" to "mShoulderLeft",
        "rshldr" to "mShoulderRight",
        "lshoulder" to "mShoulderLeft",
        "rshoulder" to "mShoulderRight",
        "lforearm" to "mElbowLeft",
        "rforearm" to "mElbowRight",
        "lelbow" to "mElbowLeft",
        "relbow" to "mElbowRight",
        "lhand" to "mWristLeft",
        "rhand" to "mWristRight",
        "lwrist" to "mWristLeft",
        "rwrist" to "mWristRight",
        "lthigh" to "mHipLeft",
        "rthigh" to "mHipRight",
        "lhip" to "mHipLeft",
        "rhip" to "mHipRight",
        "lshin" to "mKneeLeft",
        "rshin" to "mKneeRight",
        "lknee" to "mKneeLeft",
        "rknee" to "mKneeRight",
        "lfoot" to "mAnkleLeft",
        "rfoot" to "mAnkleRight",
        "lankle" to "mAnkleLeft",
        "rankle" to "mAnkleRight",
    )

    private enum class ChannelType { XPOS, YPOS, ZPOS, XROT, YROT, ZROT }

    private data class BvhJoint(
        val rawName: String,
        val slName: String,
        val channels: List<ChannelType>,
    )

    /** Parse [bvhBytes] (UTF-8 `.bvh` text) and serialize it into Second Life `.anim` v1.0 binary bytes. */
    fun encodeBvh(
        bvhBytes: ByteArray,
        options: BvhEncodeOptions = BvhEncodeOptions(),
    ): BvhEncodeResult {
        val text = bvhBytes.toString(Charsets.UTF_8)
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        require(lines.isNotEmpty()) { "BVH file is empty" }

        val joints = ArrayList<BvhJoint>()
        var lineIdx = 0
        var inHierarchy = false
        var inEndSite = false
        var currentJointName: String? = null

        // Parse HIERARCHY section
        while (lineIdx < lines.size) {
            val line = lines[lineIdx++]
            if (line.equals("MOTION", ignoreCase = true)) break
            when {
                line.equals("HIERARCHY", ignoreCase = true) -> inHierarchy = true

                line.startsWith("ROOT", ignoreCase = true) || line.startsWith("JOINT", ignoreCase = true) -> {
                    inEndSite = false
                    val parts = line.split(Regex("\\s+"), limit = 2)
                    currentJointName = parts.getOrNull(1)?.trim()?.ifBlank { "mPelvis" } ?: "mPelvis"
                }

                line.startsWith("End Site", ignoreCase = true) -> {
                    inEndSite = true
                    currentJointName = null
                }

                line.startsWith("CHANNELS", ignoreCase = true) && !inEndSite && currentJointName != null -> {
                    val tokens = line.split(Regex("\\s+"))
                    val count = tokens.getOrNull(1)?.toIntOrNull() ?: 0
                    val channels = ArrayList<ChannelType>(count)
                    for (k in 0 until count) {
                        val ch = when (tokens.getOrNull(2 + k)?.lowercase()) {
                            "xposition" -> ChannelType.XPOS
                            "yposition" -> ChannelType.YPOS
                            "zposition" -> ChannelType.ZPOS
                            "xrotation" -> ChannelType.XROT
                            "yrotation" -> ChannelType.YROT
                            "zrotation" -> ChannelType.ZROT
                            else -> null
                        }
                        if (ch != null) channels += ch
                    }
                    val rawName = currentJointName
                    val slName = mapJointName(rawName)
                    joints += BvhJoint(rawName, slName, channels)
                    currentJointName = null
                }
            }
        }

        require(inHierarchy && joints.isNotEmpty()) { "BVH file does not contain a valid HIERARCHY with joint CHANNELS" }

        var declaredFrames = -1
        var frameTime = -1f
        while (lineIdx < lines.size) {
            val line = lines[lineIdx]
            when {
                line.startsWith("Frames:", ignoreCase = true) -> {
                    declaredFrames = line.substringAfter(':').trim().toIntOrNull() ?: -1
                    lineIdx++
                }

                line.startsWith("Frame Time:", ignoreCase = true) -> {
                    frameTime = line.substringAfter(':').trim().toFloatOrNull() ?: -1f
                    lineIdx++
                    break
                }

                else -> lineIdx++
            }
        }

        require(declaredFrames > 0) { "BVH file has no motion frames (Frames: $declaredFrames)" }
        require(frameTime.isFinite() && frameTime > 0f) { "BVH file has invalid Frame Time: $frameTime" }

        val totalChannels = joints.sumOf { it.channels.size }
        require(totalChannels > 0) { "BVH hierarchy declares zero motion channels" }

        val frames = ArrayList<FloatArray>(declaredFrames)
        while (lineIdx < lines.size && frames.size < declaredFrames) {
            val tokens = lines[lineIdx++].split(Regex("\\s+"))
            if (tokens.size < totalChannels) continue
            val row = FloatArray(totalChannels)
            var valid = true
            for (c in 0 until totalChannels) {
                val v = tokens[c].toFloatOrNull()
                if (v == null || !v.isFinite()) {
                    valid = false
                    break
                }
                row[c] = v
            }
            if (valid) frames += row
        }

        require(frames.isNotEmpty()) { "BVH MOTION section contains no parseable frame data" }

        val durationSec = if (frames.size == 1) frameTime else (frames.size - 1) * frameTime
        require(durationSec <= SL_MAX_ANIMATION_DURATION_SEC + 1e-3f) {
            "Animation duration %.2fs exceeds Second Life's %.0fs limit".format(java.util.Locale.US, durationSec, SL_MAX_ANIMATION_DURATION_SEC)
        }

        // Build JointTrack list from BVH frames
        val tracks = ArrayList<KeyframeAnim.JointTrack>(joints.size)
        var channelOffset = 0
        for (joint in joints) {
            val hasPos = joint.channels.any { it == ChannelType.XPOS || it == ChannelType.YPOS || it == ChannelType.ZPOS }
            val hasRot = joint.channels.any { it == ChannelType.XROT || it == ChannelType.YROT || it == ChannelType.ZROT }
            val rotKeys = if (hasRot) ArrayList<KeyframeAnim.RotKey>(frames.size) else emptyList<KeyframeAnim.RotKey>()
            val posKeys = if (hasPos) ArrayList<KeyframeAnim.PosKey>(frames.size) else emptyList<KeyframeAnim.PosKey>()

            for ((fIdx, row) in frames.withIndex()) {
                val time = if (frames.size == 1) 0f else (fIdx * frameTime).coerceIn(0f, durationSec)
                var px = 0f
                var py = 0f
                var pz = 0f
                var q = Quat.IDENTITY

                for ((localIdx, ch) in joint.channels.withIndex()) {
                    val v = row[channelOffset + localIdx]
                    when (ch) {
                        ChannelType.XPOS -> px = v
                        ChannelType.YPOS -> py = v
                        ChannelType.ZPOS -> pz = v
                        ChannelType.XROT -> q = mulQuat(q, axisAngle(1f, 0f, 0f, v * DEG_TO_RAD))
                        ChannelType.YROT -> q = mulQuat(q, axisAngle(0f, 1f, 0f, v * DEG_TO_RAD))
                        ChannelType.ZROT -> q = mulQuat(q, axisAngle(0f, 0f, 1f, v * DEG_TO_RAD))
                    }
                }

                if (rotKeys is ArrayList) {
                    // Map BVH Y-up quaternion (x, y, z, w) -> SL Z-up (x, -z, y, w), canonicalized with w >= 0
                    val slQ = canonicalizeQuat(Quat(q.x, -q.z, q.y, q.w))
                    rotKeys += KeyframeAnim.RotKey(time, slQ)
                }
                if (posKeys is ArrayList) {
                    // Convert BVH inches/units to SL meters (clamped to MAX_ANIM_POS_EXTENT)
                    val ext = KeyframeAnim.MAX_ANIM_POS_EXTENT
                    val slPos = Vec3(
                        (px * 0.0254f).coerceIn(-ext, ext),
                        (-pz * 0.0254f).coerceIn(-ext, ext),
                        (py * 0.0254f).coerceIn(-ext, ext),
                    )
                    posKeys += KeyframeAnim.PosKey(time, slPos)
                }
            }
            channelOffset += joint.channels.size
            tracks += KeyframeAnim.JointTrack(
                name = joint.slName,
                priority = options.priority,
                rotations = rotKeys,
                positions = posKeys,
            )
        }

        val loopIn = (options.loopInFraction.coerceIn(0f, 1f) * durationSec)
        val loopOut = (options.loopOutFraction.coerceIn(0f, 1f) * durationSec).coerceAtLeast(loopIn)
        val anim = KeyframeAnim(
            version = ANIM_VERSION,
            subVersion = ANIM_SUBVERSION,
            basePriority = options.priority,
            duration = durationSec,
            emoteName = options.emoteName,
            loopInPoint = loopIn,
            loopOutPoint = loopOut,
            loop = options.loop,
            easeInDuration = options.easeInSec.coerceIn(0f, durationSec),
            easeOutDuration = options.easeOutSec.coerceIn(0f, durationSec),
            handPose = options.handPose,
            joints = tracks,
        )

        return BvhEncodeResult(
            animBytes = encodeKeyframeAnim(anim),
            durationSec = durationSec,
            frameCount = frames.size,
            jointCount = tracks.size,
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

    private fun mapJointName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("m") && trimmed.length >= 2 && trimmed[1].isUpperCase()) {
            return trimmed
        }
        return BVH_TO_SL_JOINT[trimmed.lowercase()] ?: trimmed
    }

    private fun floatToU16(v: Float, lo: Float, hi: Float): Int {
        val span = hi - lo
        if (span <= 1e-7f) return 0
        val norm = ((v - lo) / span).coerceIn(0f, 1f)
        return (norm * 65535f).roundToInt().coerceIn(0, 65535)
    }

    private fun axisAngle(ax: Float, ay: Float, az: Float, radians: Float): Quat {
        val half = radians * 0.5f
        val s = sin(half)
        val c = cos(half)
        return Quat(ax * s, ay * s, az * s, c)
    }

    private fun mulQuat(a: Quat, b: Quat): Quat = Quat(
        x = a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
        y = a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
        z = a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
        w = a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
    )

    private fun canonicalizeQuat(q: Quat): Quat {
        val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        if (len <= 1e-6f) return Quat.IDENTITY
        val inv = if (q.w < 0f) -1f / len else 1f / len
        return Quat(q.x * inv, q.y * inv, q.z * inv, q.w * inv)
    }
}
