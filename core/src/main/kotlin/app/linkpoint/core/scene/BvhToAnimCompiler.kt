package app.linkpoint.core.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Options controlling BVH -> Second Life `.anim` v1.0 compilation. */
data class BvhCompileOptions(
    val basePriority: Int = 3,
    val loop: Boolean = false,
    val loopInPoint: Float = 0f,
    val loopOutPoint: Float? = null,
    val easeInDuration: Float = 0.3f,
    val easeOutDuration: Float = 0.3f,
    val handPose: Int = 1,
    val emoteName: String = "",
)

/**
 * Pure-Kotlin Biovision Hierarchy (`.bvh`) to Second Life binary `.anim` v1.0 compiler.
 *
 * Parses the BVH skeleton hierarchy and motion frames, maps classic Poser / QAvimator joint names
 * to Second Life skeleton bone names, converts Y-up BVH Euler angles into Z-up SL quaternions, and
 * emits a binary `.anim` v1.0 payload via [AnimDecoder.encode]. Already-encoded `.anim` inputs are
 * validated through [AnimDecoder.decode] and passed through unchanged.
 */
object BvhToAnimCompiler {

    const val MAX_SL_DURATION_SECONDS = 60.5f
    private const val INCHES_TO_METERS = 0.0254f
    private const val DEG_TO_RAD = (PI / 180.0).toFloat()

    private val POSER_TO_SL_BONE = mapOf(
        "hip" to "mPelvis",
        "pelvis" to "mPelvis",
        "abdomen" to "mTorso",
        "torso" to "mTorso",
        "chest" to "mChest",
        "neck" to "mNeck",
        "head" to "mHead",
        "lcollar" to "mCollarLeft",
        "lshldr" to "mShoulderLeft",
        "lshoulder" to "mShoulderLeft",
        "lforearm" to "mElbowLeft",
        "lelbow" to "mElbowLeft",
        "lhand" to "mWristLeft",
        "lwrist" to "mWristLeft",
        "rcollar" to "mCollarRight",
        "rshldr" to "mShoulderRight",
        "rshoulder" to "mShoulderRight",
        "rforearm" to "mElbowRight",
        "relbow" to "mElbowRight",
        "rhand" to "mWristRight",
        "rwrist" to "mWristRight",
        "lthigh" to "mHipLeft",
        "lhip" to "mHipLeft",
        "lshin" to "mKneeLeft",
        "lknee" to "mKneeLeft",
        "lfoot" to "mAnkleLeft",
        "lankle" to "mAnkleLeft",
        "rthigh" to "mHipRight",
        "rhip" to "mHipRight",
        "rshin" to "mKneeRight",
        "rknee" to "mKneeRight",
        "rfoot" to "mAnkleRight",
        "rankle" to "mAnkleRight",
    )

    private enum class Channel { XPOS, YPOS, ZPOS, XROT, YROT, ZROT }

    private data class BvhJoint(
        val slName: String,
        val isRoot: Boolean,
        val channelStart: Int,
        val channels: List<Channel>,
    )

    /** True when [bytes] starts with a BVH `HIERARCHY` header (after optional UTF-8 BOM/whitespace). */
    fun isBvh(bytes: ByteArray): Boolean {
        if (bytes.size < 9) return false
        val start = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            3
        } else {
            0
        }
        val head = String(bytes, start, minOf(bytes.size - start, 128), Charsets.UTF_8).trimStart()
        return head.startsWith("HIERARCHY", ignoreCase = true)
    }

    /**
     * Prepares an animation payload for grid upload:
     * - `.bvh` text files are compiled to Second Life binary `.anim` v1.0.
     * - Binary `.anim` inputs are validated with [AnimDecoder.decode] and passed through unchanged.
     */
    fun prepareForUpload(
        bytes: ByteArray,
        options: BvhCompileOptions = BvhCompileOptions(),
    ): ByteArray {
        require(bytes.isNotEmpty()) { "Animation payload is empty." }
        if (isBvh(bytes)) {
            return compile(bytes, options)
        }
        // Validate binary .anim header and structure before upload.
        val decoded = AnimDecoder.decode(bytes)
        require(decoded.duration <= MAX_SL_DURATION_SECONDS) {
            "Animation duration %.1fs exceeds Second Life's 60-second limit.".format(decoded.duration)
        }
        return bytes
    }

    /** Compiles a `.bvh` text payload into Second Life binary `.anim` v1.0 bytes. */
    fun compile(
        bvhBytes: ByteArray,
        options: BvhCompileOptions = BvhCompileOptions(),
    ): ByteArray {
        val anim = compileToKeyframeAnim(bvhBytes, options)
        return AnimDecoder.encode(anim)
    }

    /** Parses a `.bvh` text payload into a [KeyframeAnim] model. */
    fun compileToKeyframeAnim(
        bvhBytes: ByteArray,
        options: BvhCompileOptions = BvhCompileOptions(),
    ): KeyframeAnim {
        require(bvhBytes.isNotEmpty()) { "BVH payload is empty." }
        val text = bvhBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val lines = text.lines()

        var idx = 0
        while (idx < lines.size && lines[idx].trim().isEmpty()) idx++
        require(idx < lines.size && lines[idx].trim().equals("HIERARCHY", ignoreCase = true)) {
            "BVH file must begin with HIERARCHY."
        }
        idx++

        val joints = ArrayList<BvhJoint>()
        var totalChannels = 0
        var inEndSite = false
        var endSiteDepth = 0
        var currentJointName: String? = null
        var currentIsRoot = false

        var motionLineIdx = -1
        while (idx < lines.size) {
            val raw = lines[idx].trim()
            idx++
            if (raw.isEmpty()) continue
            if (raw.equals("MOTION", ignoreCase = true)) {
                motionLineIdx = idx
                break
            }
            if (inEndSite) {
                if (raw.contains("{")) endSiteDepth++
                if (raw.contains("}")) {
                    endSiteDepth--
                    if (endSiteDepth <= 0) {
                        inEndSite = false
                        endSiteDepth = 0
                    }
                }
                continue
            }
            val tokens = raw.split(Regex("\\s+"))
            when (tokens[0].uppercase()) {
                "ROOT" -> {
                    require(tokens.size >= 2) { "Malformed ROOT declaration in BVH." }
                    currentJointName = mapBoneName(tokens[1])
                    currentIsRoot = true
                }
                "JOINT" -> {
                    require(tokens.size >= 2) { "Malformed JOINT declaration in BVH." }
                    currentJointName = mapBoneName(tokens[1])
                    currentIsRoot = false
                }
                "END" -> {
                    inEndSite = true
                    endSiteDepth = if (raw.contains("{")) 1 else 0
                    currentJointName = null
                }
                "CHANNELS" -> {
                    val count = tokens.getOrNull(1)?.toIntOrNull()
                        ?: throw IllegalArgumentException("Malformed CHANNELS count in BVH.")
                    require(tokens.size >= 2 + count) { "Incomplete CHANNELS declaration in BVH." }
                    val jName = currentJointName
                        ?: throw IllegalArgumentException("CHANNELS declared outside a ROOT/JOINT block.")
                    val chList = ArrayList<Channel>(count)
                    for (c in 0 until count) {
                        chList += parseChannel(tokens[2 + c])
                    }
                    joints += BvhJoint(
                        slName = jName,
                        isRoot = currentIsRoot,
                        channelStart = totalChannels,
                        channels = chList,
                    )
                    totalChannels += count
                    currentJointName = null
                }
            }
        }

        require(joints.isNotEmpty()) { "BVH file contains no animated joints." }
        require(motionLineIdx >= 0) { "BVH file is missing MOTION section." }

        var frameCount = -1
        var frameTime = -1f
        var dataStart = motionLineIdx
        while (dataStart < lines.size) {
            val line = lines[dataStart].trim()
            dataStart++
            if (line.isEmpty()) continue
            if (line.startsWith("Frames:", ignoreCase = true)) {
                frameCount = line.substringAfter(':').trim().toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid Frames header in BVH.")
            } else if (line.startsWith("Frame Time:", ignoreCase = true)) {
                frameTime = line.substringAfter(':').trim().toFloatOrNull()
                    ?: throw IllegalArgumentException("Invalid Frame Time header in BVH.")
                break
            }
        }
        require(frameCount > 0) { "BVH file must declare at least 1 frame (found $frameCount)." }
        require(frameTime.isFinite() && frameTime > 0f) { "BVH Frame Time must be positive (found $frameTime)." }

        val frames = ArrayList<FloatArray>(frameCount)
        var lineCursor = dataStart
        while (lineCursor < lines.size && frames.size < frameCount) {
            val line = lines[lineCursor].trim()
            lineCursor++
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            require(parts.size >= totalChannels) {
                "BVH motion frame ${frames.size} has ${parts.size} values; expected $totalChannels."
            }
            val row = FloatArray(totalChannels) { c ->
                parts[c].toFloatOrNull()
                    ?: throw IllegalArgumentException("Non-numeric value '${parts[c]}' in BVH frame ${frames.size}.")
            }
            frames += row
        }
        require(frames.isNotEmpty()) { "BVH MOTION section contains no frame data." }

        val effectiveFrames = frames.size
        val duration = if (effectiveFrames == 1) {
            frameTime.coerceAtLeast(1f / 30f)
        } else {
            (effectiveFrames - 1) * frameTime
        }
        require(duration <= MAX_SL_DURATION_SECONDS) {
            "BVH duration %.1fs exceeds Second Life's 60-second animation limit.".format(duration)
        }

        val priority = options.basePriority.coerceIn(0, 6)
        val tracks = ArrayList<KeyframeAnim.JointTrack>(joints.size)

        for (joint in joints) {
            val hasRot = joint.channels.any { it == Channel.XROT || it == Channel.YROT || it == Channel.ZROT }
            val hasPos = joint.channels.any { it == Channel.XPOS || it == Channel.YPOS || it == Channel.ZPOS }

            val rotKeys = if (hasRot) ArrayList<KeyframeAnim.RotKey>(effectiveFrames) else emptyList()
            val posKeys = if (hasPos) ArrayList<KeyframeAnim.PosKey>(effectiveFrames) else emptyList()

            val basePos = if (hasPos) extractBvhPosition(frames[0], joint) else Vec3.ZERO

            for (f in 0 until effectiveFrames) {
                val time = if (effectiveFrames == 1) 0f else (f * frameTime).coerceIn(0f, duration)
                val row = frames[f]
                if (hasRot && rotKeys is ArrayList) {
                    val q = extractSlRotation(row, joint)
                    rotKeys += KeyframeAnim.RotKey(time, q)
                }
                if (hasPos && posKeys is ArrayList) {
                    val rawPos = extractBvhPosition(row, joint)
                    val deltaBvh = rawPos - basePos
                    // Convert BVH Y-up inches -> SL Z-up meters: (x_sl = z_bvh, y_sl = x_bvh, z_sl = y_bvh)
                    val maxExt = KeyframeAnim.MAX_ANIM_POS_EXTENT
                    val slPos = Vec3(
                        x = (deltaBvh.z * INCHES_TO_METERS).coerceIn(-maxExt, maxExt),
                        y = (deltaBvh.x * INCHES_TO_METERS).coerceIn(-maxExt, maxExt),
                        z = (deltaBvh.y * INCHES_TO_METERS).coerceIn(-maxExt, maxExt),
                    )
                    posKeys += KeyframeAnim.PosKey(time, slPos)
                }
            }

            // Omit all-zero position tracks on non-root joints to keep .anim compact.
            val hasNonZeroPos = posKeys.any {
                abs(it.position.x) > 1e-4f || abs(it.position.y) > 1e-4f || abs(it.position.z) > 1e-4f
            }
            val finalPosKeys = if (hasPos && (joint.isRoot || hasNonZeroPos)) {
                posKeys
            } else {
                emptyList()
            }

            if (rotKeys.isNotEmpty() || finalPosKeys.isNotEmpty()) {
                tracks += KeyframeAnim.JointTrack(
                    name = joint.slName,
                    priority = priority,
                    rotations = rotKeys,
                    positions = finalPosKeys,
                )
            }
        }

        val loopIn = options.loopInPoint.coerceIn(0f, duration)
        val loopOut = (options.loopOutPoint ?: duration).coerceIn(loopIn, duration)
        return KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = priority,
            duration = duration,
            emoteName = options.emoteName,
            loopInPoint = loopIn,
            loopOutPoint = loopOut,
            loop = options.loop,
            easeInDuration = options.easeInDuration.coerceAtLeast(0f),
            easeOutDuration = options.easeOutDuration.coerceAtLeast(0f),
            handPose = options.handPose,
            joints = tracks,
        )
    }

    private fun mapBoneName(rawName: String): String =
        POSER_TO_SL_BONE[rawName.lowercase()] ?: rawName

    private fun parseChannel(token: String): Channel = when (token.lowercase()) {
        "xposition" -> Channel.XPOS
        "yposition" -> Channel.YPOS
        "zposition" -> Channel.ZPOS
        "xrotation" -> Channel.XROT
        "yrotation" -> Channel.YROT
        "zrotation" -> Channel.ZROT
        else -> throw IllegalArgumentException("Unsupported BVH channel: $token")
    }

    private fun extractBvhPosition(row: FloatArray, joint: BvhJoint): Vec3 {
        var x = 0f
        var y = 0f
        var z = 0f
        for ((offset, ch) in joint.channels.withIndex()) {
            val v = row[joint.channelStart + offset]
            when (ch) {
                Channel.XPOS -> x = v
                Channel.YPOS -> y = v
                Channel.ZPOS -> z = v
                else -> {}
            }
        }
        return Vec3(x, y, z)
    }

    private fun extractSlRotation(row: FloatArray, joint: BvhJoint): Quat {
        var q = Quat.IDENTITY
        for ((offset, ch) in joint.channels.withIndex()) {
            val deg = row[joint.channelStart + offset]
            val half = deg * DEG_TO_RAD * 0.5f
            val s = sin(half)
            val c = cos(half)
            // BVH Y-up -> SL Z-up axis mapping: X_bvh -> Y_sl, Y_bvh -> Z_sl, Z_bvh -> X_sl
            val step = when (ch) {
                Channel.XROT -> Quat(0f, s, 0f, c)
                Channel.YROT -> Quat(0f, 0f, s, c)
                Channel.ZROT -> Quat(s, 0f, 0f, c)
                else -> continue
            }
            q = q * step
        }
        return q.normalized()
    }
}
