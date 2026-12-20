package app.linkpoint.core.audio

import app.linkpoint.core.scene.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Software binaural HRTF audio mixer rendering up to [MAX_SOURCES] simultaneous 3D mono PCM sources
 * into interleaved 16-bit stereo PCM at [SAMPLE_RATE_HZ] (44.1 kHz) in [BLOCK_FRAMES]-frame (5.8 ms)
 * blocks. Works on any headphones regardless of Android Spatializer support.
 *
 * Acoustic model per active source:
 * 1. **3D ear-space projection + optional head-tracking delta**: Transforms world source offset into
 *    listener `(right, forward, up)` coordinates and applies the inverse head-tracking quaternion so
 *    head rotations naturally rotate the soundfield.
 * 2. **Woodworth-Schlosberg ITD**: Spherical-head interaural time difference (radius 8.75 cm, c = 343 m/s,
 *    up to ~0.66 ms / ~29 samples) implemented via a 64-sample fractional linear-interpolated ring buffer.
 * 3. **Brown-Duda KEMAR head-shadow filter**: 1st-order IIR shelf per ear with exact unity DC gain and
 *    angle-dependent high-frequency head shadow (ipsilateral presence / contralateral attenuation) plus
 *    broadband ILD weighting.
 * 4. **Pinna elevation notch & front-back spectral cue**: Lightweight per-ear biquad filter shifting a
 *    pinna notch across elevation and subtly softening rear sources to resolve front/back confusion.
 * 5. **Click-free gain ramping & soft limiter**: Smooth per-block gain interpolation and a soft-clipping
 *    output limiter so 16 loud simultaneous sources never harsh-clip.
 *
 * Threading:
 * - Control methods ([setListenerPose], [setHeadTrackingRotation], [startSource], [updateSourcePose],
 *   [updateStereoFallback], [stopSource], [stopAll]) acquire [lock] briefly with zero large allocations.
 * - [renderBlock] renders directly into caller-provided scratch buffers with zero per-block heap
 *   allocations and invokes [onChannelFinished] strictly outside [lock].
 */
class BinauralHrtfMixer(
    val sampleRateHz: Int = SAMPLE_RATE_HZ,
    val maxSources: Int = MAX_SOURCES,
    @Volatile var onChannelFinished: (Int) -> Unit = {},
) {
    private val lock = Any()

    // Current listener pose in Second Life Z-up coordinates.
    private var listenerPos = Vec3.ZERO
    private var listenerFwd = Vec3(1f, 0f, 0f)
    private var listenerRight = Vec3(0f, -1f, 0f)
    private var listenerUp = Vec3(0f, 0f, 1f)

    // Head-tracking delta quaternion (unit quaternion representing head rotation from neutral).
    private var headQx = 0f
    private var headQy = 0f
    private var headQz = 0f
    private var headQw = 1f
    private var hasHeadRotation = false

    private val slots = Array(maxSources) { SourceSlot() }
    private val mixFloatScratch = FloatArray(BLOCK_FRAMES * 2)
    private val finishedScratch = IntArray(maxSources)

    val activeSourceCount: Int
        get() = synchronized(lock) {
            var count = 0
            for (s in slots) if (s.active) count++
            count
        }

    fun setListenerPose(listener: Listener) {
        val fwd = normalizeOrDefault(listener.forward, Vec3(1f, 0f, 0f))
        val rawRight = fwd.cross(listener.up)
        val right = normalizeOrDefault(rawRight, Vec3(0f, -1f, 0f))
        val trueUp = normalizeOrDefault(right.cross(fwd), Vec3(0f, 0f, 1f))
        synchronized(lock) {
            listenerPos = listener.position
            listenerFwd = fwd
            listenerRight = right
            listenerUp = trueUp
        }
    }

    /**
     * Feeds an optional Android 13+ head-tracking delta quaternion `(qx, qy, qz, qw)` representing
     * head rotation relative to the neutral pose in listener space (`+X` right, `+Y` forward, `+Z` up).
     */
    fun setHeadTrackingRotation(qx: Float, qy: Float, qz: Float, qw: Float) {
        val norm = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        if (!norm.isFinite() || norm < 1e-6f) {
            resetHeadTracking()
            return
        }
        val inv = 1f / norm
        synchronized(lock) {
            headQx = qx * inv
            headQy = qy * inv
            headQz = qz * inv
            headQw = qw * inv
            hasHeadRotation = abs(headQw) < 0.999999f
        }
    }

    fun resetHeadTracking() {
        synchronized(lock) {
            headQx = 0f
            headQy = 0f
            headQz = 0f
            headQw = 1f
            hasHeadRotation = false
        }
    }

    /**
     * Starts or replaces a source on [channel] with mono PCM [pcmMono44k] normalized in `[-1, 1]`.
     * When [nonSpatial] is true, the source bypasses 3D ear-space projection, head tracking, ITD,
     * head-shadow filtering, and pinna filtering, mixing identically into both ears with smooth
     * per-block gain ramping. Otherwise, if [pose] is null, falls back to stereo
     * [fallbackLeft]/[fallbackRight] until [updateSourcePose] arrives.
     */
    fun startSource(
        channel: Int,
        pcmMono44k: FloatArray,
        loop: Boolean,
        fallbackLeft: Float,
        fallbackRight: Float,
        pose: SpatialSourcePose? = null,
        nonSpatial: Boolean = false,
    ): Boolean {
        if (pcmMono44k.isEmpty()) return false
        synchronized(lock) {
            // Reuse existing slot for the same channel, otherwise take a free slot,
            // otherwise steal the quietest active slot.
            var target: SourceSlot? = null
            for (s in slots) {
                if (s.active && s.channel == channel) {
                    target = s
                    break
                }
            }
            if (target == null) {
                for (s in slots) {
                    if (!s.active) {
                        target = s
                        break
                    }
                }
            }
            if (target == null) {
                var quietest = slots[0]
                for (i in 1 until slots.size) {
                    if (slots[i].targetGain < quietest.targetGain) {
                        quietest = slots[i]
                    }
                }
                target = quietest
            }
            target.resetForStart(channel, pcmMono44k, loop, nonSpatial)
            if (nonSpatial) {
                target.applyNonSpatialGain(fallbackLeft, fallbackRight)
            } else if (pose != null) {
                target.applyPose(pose)
            } else {
                target.applyStereoFallback(fallbackLeft, fallbackRight)
            }
            return true
        }
    }

    fun updateSourcePose(channel: Int, pose: SpatialSourcePose) {
        synchronized(lock) {
            for (s in slots) {
                if (s.active && s.channel == channel) {
                    if (s.nonSpatial) {
                        s.targetGain = pose.gain.coerceIn(0f, 1f)
                    } else {
                        s.applyPose(pose)
                    }
                    return
                }
            }
        }
    }

    fun updateStereoFallback(channel: Int, left: Float, right: Float) {
        synchronized(lock) {
            for (s in slots) {
                if (s.active && s.channel == channel) {
                    if (s.nonSpatial) {
                        s.applyNonSpatialGain(left, right)
                    } else if (!s.hasExplicitPose) {
                        s.applyStereoFallback(left, right)
                    }
                    return
                }
            }
        }
    }

    fun stopSource(channel: Int) {
        synchronized(lock) {
            for (s in slots) {
                if (s.active && s.channel == channel) {
                    s.clear()
                    return
                }
            }
        }
    }

    fun stopAll() {
        synchronized(lock) {
            for (s in slots) {
                s.clear()
            }
        }
    }

    /**
     * Renders [frameCount] stereo frames (up to [BLOCK_FRAMES]) into interleaved [outStereoPcm16]
     * (`length >= frameCount * 2`). Returns the number of active sources mixed into this block.
     *
     * Guaranteed zero heap allocations on the steady-state audio thread.
     */
    fun renderBlock(outStereoPcm16: ShortArray, frameCount: Int = BLOCK_FRAMES): Int {
        require(frameCount in 1..BLOCK_FRAMES) { "frameCount must be in 1..$BLOCK_FRAMES, got $frameCount" }
        require(outStereoPcm16.size >= frameCount * 2) {
            "outStereoPcm16 too small: ${outStereoPcm16.size} < ${frameCount * 2}"
        }

        val floatSamples = frameCount * 2
        for (i in 0 until floatSamples) {
            mixFloatScratch[i] = 0f
        }

        var mixedSources = 0
        var finishedCount = 0

        synchronized(lock) {
            val lPos = listenerPos
            val lFwd = listenerFwd
            val lRight = listenerRight
            val lUp = listenerUp
            val qx = headQx
            val qy = headQy
            val qz = headQz
            val qw = headQw
            val applyHead = hasHeadRotation

            for (slot in slots) {
                if (!slot.active) continue
                val pcm = slot.pcm ?: continue
                mixedSources++

                val finished = if (slot.nonSpatial) {
                    renderNonSpatialSlot(slot, pcm, frameCount)
                } else {
                    val azimuth: Float
                    val elevation: Float
                    val dist: Float
                    if (slot.hasExplicitPose) {
                        val dx = slot.worldPos.x - lPos.x
                        val dy = slot.worldPos.y - lPos.y
                        val dz = slot.worldPos.z - lPos.z
                        dist = sqrt(dx * dx + dy * dy + dz * dz)
                        if (dist > 1e-4f) {
                            var lx = dx * lRight.x + dy * lRight.y + dz * lRight.z
                            var ly = dx * lFwd.x + dy * lFwd.y + dz * lFwd.z
                            var lz = dx * lUp.x + dy * lUp.y + dz * lUp.z
                            if (applyHead) {
                                // Apply inverse head quaternion (-qx, -qy, -qz, qw) to listener-space vector.
                                val rx = -qx
                                val ry = -qy
                                val rz = -qz
                                val tx = 2f * (ry * lz - rz * ly)
                                val ty = 2f * (rz * lx - rx * lz)
                                val tz = 2f * (rx * ly - ry * lx)
                                lx += qw * tx + (ry * tz - rz * ty)
                                ly += qw * ty + (rz * tx - rx * tz)
                                lz += qw * tz + (rx * ty - ry * tx)
                            }
                            var az = atan2(lx, ly)
                            val horiz = hypot(lx, ly)
                            val el = atan2(lz, horiz)
                            if (dist < NEAR_FIELD_METERS) {
                                az *= dist / NEAR_FIELD_METERS
                            }
                            azimuth = az
                            elevation = el
                        } else {
                            azimuth = 0f
                            elevation = 0f
                        }
                    } else {
                        azimuth = slot.fallbackAzimuthRad
                        elevation = 0f
                        dist = 1f
                    }
                    renderSlot(slot, pcm, azimuth, elevation, dist, frameCount)
                }

                if (finished) {
                    finishedScratch[finishedCount++] = slot.channel
                    slot.clear()
                }
            }
        }

        // Soft limiter + float-to-PCM16 conversion outside mixer lock.
        for (i in 0 until floatSamples) {
            val limited = softLimit(mixFloatScratch[i])
            val quantized = (limited * 32767f).toInt().coerceIn(-32768, 32767)
            outStereoPcm16[i] = quantized.toShort()
        }

        // Notify completed one-shot channels strictly outside lock.
        if (finishedCount > 0) {
            val callback = onChannelFinished
            for (i in 0 until finishedCount) {
                callback(finishedScratch[i])
            }
        }

        return mixedSources
    }

    /**
     * Direct non-spatial mix path for local HUD sources: skips ear-space projection, head tracking,
     * ITD delay, head-shadow filtering, and pinna filtering, applying only smooth per-block gain
     * ramping identically to both stereo channels with zero heap allocations.
     */
    private fun renderNonSpatialSlot(
        slot: SourceSlot,
        pcm: FloatArray,
        frameCount: Int,
    ): Boolean {
        val invFrames = 1f / frameCount.toFloat()
        var curGain = slot.currentGain
        val gainStep = (slot.targetGain - curGain) * invFrames
        var pos = slot.playPos
        val pcmLen = pcm.size
        val loop = slot.loop
        var finished = false

        for (i in 0 until frameCount) {
            val rawSample: Float
            if (pos < pcmLen) {
                rawSample = pcm[pos]
                pos++
                if (pos >= pcmLen) {
                    if (loop) {
                        pos = 0
                    } else {
                        finished = true
                    }
                }
            } else {
                rawSample = 0f
                finished = true
            }

            curGain += gainStep
            val outSample = rawSample * curGain
            val outIdx = i * 2
            mixFloatScratch[outIdx] += outSample
            mixFloatScratch[outIdx + 1] += outSample
        }

        slot.playPos = pos
        slot.currentGain = slot.targetGain
        return finished
    }

    /**
     * Renders [frameCount] frames of a single [SourceSlot] and accumulates into [mixFloatScratch].
     * Returns `true` if a non-looping source finished playing during this block.
     */
    private fun renderSlot(
        slot: SourceSlot,
        pcm: FloatArray,
        azimuthRad: Float,
        elevationRad: Float,
        distanceMeters: Float,
        frameCount: Int,
    ): Boolean {
        val fs = sampleRateHz.toFloat()
        val sinAz = sin(azimuthRad)
        val cosAz = cos(azimuthRad)
        val cosEl = cos(elevationRad)
        val sinEl = sin(elevationRad)

        // 1. Woodworth-Schlosberg ITD (positive => right ear closer, left ear delayed).
        val latSin = (sinAz * cosEl).coerceIn(-1f, 1f)
        val latAngle = asin(latSin)
        val nearScale = if (distanceMeters < NEAR_FIELD_METERS) distanceMeters / NEAR_FIELD_METERS else 1f
        val itdSamples = ((HEAD_RADIUS_M / SPEED_OF_SOUND_MPS) * (latAngle + latSin) * fs * nearScale)
            .coerceIn(-MAX_DELAY_SAMPLES, MAX_DELAY_SAMPLES)
        val targetDelayL = if (itdSamples > 0f) itdSamples else 0f
        val targetDelayR = if (itdSamples < 0f) -itdSamples else 0f

        // 2. Brown-Duda KEMAR head-shadow 1st-order shelf coefficients per ear.
        val k = OMEGA_ZERO / (2f * fs)
        val invOnePlusK = 1f / (1f + k)
        val a1Hs = (k - 1f) * invOnePlusK

        // Ear incidence angles: right ear is at +PI/2 (cos = +sinAz*cosEl), left ear at -PI/2 (cos = -sinAz*cosEl).
        val alphaL = computeHeadShadowAlpha(-latSin)
        val b0HsL = (alphaL + k) * invOnePlusK
        val b1HsL = (k - alphaL) * invOnePlusK

        val alphaR = computeHeadShadowAlpha(latSin)
        val b0HsR = (alphaR + k) * invOnePlusK
        val b1HsR = (k - alphaR) * invOnePlusK

        // Broadband ILD weighting (constant-power-like ipsilateral boost / contralateral attenuation).
        val ildPan = (latSin * nearScale).coerceIn(-1f, 1f)
        val ildL = sqrt(0.5f * (1f - ildPan * 0.72f)) * SQRT2
        val ildR = sqrt(0.5f * (1f + ildPan * 0.72f)) * SQRT2

        // 3. Pinna elevation notch + front-back subtle darkening biquad (shared spectral curve per source).
        val notchFreq = (7200f + 2600f * sinEl).coerceIn(5500f, 10500f)
        val rearFactor = if (cosAz < 0f) -cosAz else 0f // 0 in front, 1 directly behind
        val notchDb = -4.5f - 2.5f * rearFactor
        val aAmp = 10f.pow(notchDb / 40f)
        val w0 = (2.0 * PI * notchFreq / fs).toFloat()
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alphaBq = sinW0 / (2f * PINNA_NOTCH_Q)
        val a0Inv = 1f / (1f + alphaBq / aAmp)
        val b0Pinna = (1f + alphaBq * aAmp) * a0Inv
        val b1Pinna = (-2f * cosW0) * a0Inv
        val b2Pinna = (1f - alphaBq * aAmp) * a0Inv
        val a1Pinna = (-2f * cosW0) * a0Inv
        val a2Pinna = (1f - alphaBq / aAmp) * a0Inv

        // Rear subtle overall presence damping (-1.5 dB directly behind).
        val rearGain = 1f - 0.16f * rearFactor

        // Per-block linear ramp for gain and delay to avoid zipper noise / clicks.
        val invFrames = 1f / frameCount.toFloat()
        var curGain = slot.currentGain
        val gainStep = (slot.targetGain - curGain) * invFrames
        var curDelayL = slot.delayL
        val delayStepL = (targetDelayL - curDelayL) * invFrames
        var curDelayR = slot.delayR
        val delayStepR = (targetDelayR - curDelayR) * invFrames

        val ring = slot.delayRing
        var writeIdx = slot.delayWriteIdx
        var pos = slot.playPos
        val pcmLen = pcm.size
        val loop = slot.loop
        var finished = false

        // Cache filter states in locals for tight inner loop.
        var hsX1L = slot.hsX1L
        var hsY1L = slot.hsY1L
        var hsX1R = slot.hsX1R
        var hsY1R = slot.hsY1R

        var pX1L = slot.pinnaX1L
        var pX2L = slot.pinnaX2L
        var pY1L = slot.pinnaY1L
        var pY2L = slot.pinnaY2L

        var pX1R = slot.pinnaX1R
        var pX2R = slot.pinnaX2R
        var pY1R = slot.pinnaY1R
        var pY2R = slot.pinnaY2R

        for (i in 0 until frameCount) {
            val rawSample: Float
            if (pos < pcmLen) {
                rawSample = pcm[pos]
                pos++
                if (pos >= pcmLen) {
                    if (loop) {
                        pos = 0
                    } else {
                        finished = true
                    }
                }
            } else {
                rawSample = 0f
                finished = true
            }

            curGain += gainStep
            curDelayL += delayStepL
            curDelayR += delayStepR

            val scaled = rawSample * curGain * rearGain

            // Write current sample into circular delay ring.
            ring[writeIdx] = scaled

            // Fractional linear-interpolated read for left ear.
            val dIntL = curDelayL.toInt()
            val dFracL = curDelayL - dIntL
            val idxL0 = (writeIdx - dIntL) and DELAY_MASK
            val idxL1 = (idxL0 - 1) and DELAY_MASK
            val delayedL = ring[idxL0] + (ring[idxL1] - ring[idxL0]) * dFracL

            // Fractional linear-interpolated read for right ear.
            val dIntR = curDelayR.toInt()
            val dFracR = curDelayR - dIntR
            val idxR0 = (writeIdx - dIntR) and DELAY_MASK
            val idxR1 = (idxR0 - 1) and DELAY_MASK
            val delayedR = ring[idxR0] + (ring[idxR1] - ring[idxR0]) * dFracR

            writeIdx = (writeIdx + 1) and DELAY_MASK

            // Head-shadow 1st-order shelf filter.
            val hsOutL = b0HsL * delayedL + b1HsL * hsX1L - a1Hs * hsY1L
            hsX1L = delayedL
            hsY1L = hsOutL

            val hsOutR = b0HsR * delayedR + b1HsR * hsX1R - a1Hs * hsY1R
            hsX1R = delayedR
            hsY1R = hsOutR

            // Pinna elevation/front-back biquad filter.
            val outL = b0Pinna * hsOutL + b1Pinna * pX1L + b2Pinna * pX2L - a1Pinna * pY1L - a2Pinna * pY2L
            pX2L = pX1L
            pX1L = hsOutL
            pY2L = pY1L
            pY1L = outL

            val outR = b0Pinna * hsOutR + b1Pinna * pX1R + b2Pinna * pX2R - a1Pinna * pY1R - a2Pinna * pY2R
            pX2R = pX1R
            pX1R = hsOutR
            pY2R = pY1R
            pY1R = outR

            val outIdx = i * 2
            mixFloatScratch[outIdx] += outL * ildL
            mixFloatScratch[outIdx + 1] += outR * ildR
        }

        // Write back updated slot state.
        slot.playPos = pos
        slot.delayWriteIdx = writeIdx
        slot.currentGain = slot.targetGain
        slot.delayL = targetDelayL
        slot.delayR = targetDelayR
        slot.hsX1L = hsX1L
        slot.hsY1L = hsY1L
        slot.hsX1R = hsX1R
        slot.hsY1R = hsY1R
        slot.pinnaX1L = pX1L
        slot.pinnaX2L = pX2L
        slot.pinnaY1L = pY1L
        slot.pinnaY2L = pY2L
        slot.pinnaX1R = pX1R
        slot.pinnaX2R = pX2R
        slot.pinnaY1R = pY1R
        slot.pinnaY2R = pY2R

        return finished
    }

    private fun computeHeadShadowAlpha(cosIncidenceToEar: Float): Float {
        // Angle in [0, PI] from the ear's outward normal (0 = directly on that ear's side, PI = opposite ear).
        val theta = acos(cosIncidenceToEar.coerceIn(-1f, 1f))
        val clamped = min(theta, HEAD_SHADOW_THETA_MIN_RAD)
        val halfMin = HEAD_SHADOW_ALPHA_MIN * 0.5f
        return (1f + halfMin) + (1f - halfMin) * cos(clamped * (PI.toFloat() / HEAD_SHADOW_THETA_MIN_RAD))
    }

    private fun softLimit(x: Float): Float {
        val ax = abs(x)
        if (ax <= LIMITER_THRESHOLD) return x
        val excess = (ax - LIMITER_THRESHOLD) / (1f - LIMITER_THRESHOLD)
        val compressed = LIMITER_THRESHOLD + (1f - LIMITER_THRESHOLD) * tanh(excess)
        return if (x >= 0f) compressed else -compressed
    }

    private fun normalizeOrDefault(v: Vec3, fallback: Vec3): Vec3 {
        val len = v.length()
        return if (len > 1e-6f && len.isFinite()) v * (1f / len) else fallback
    }

    private class SourceSlot {
        var active = false
        var channel = 0
        var pcm: FloatArray? = null
        var loop = false
        var playPos = 0

        var hasExplicitPose = false
        var nonSpatial = false
        var worldPos = Vec3.ZERO
        var targetGain = 0f
        var currentGain = 0f
        var fallbackAzimuthRad = 0f

        var delayL = 0f
        var delayR = 0f
        val delayRing = FloatArray(DELAY_RING_SIZE)
        var delayWriteIdx = 0

        // Brown-Duda 1st-order head-shadow filter state per ear.
        var hsX1L = 0f
        var hsY1L = 0f
        var hsX1R = 0f
        var hsY1R = 0f

        // Pinna biquad filter state per ear.
        var pinnaX1L = 0f
        var pinnaX2L = 0f
        var pinnaY1L = 0f
        var pinnaY2L = 0f
        var pinnaX1R = 0f
        var pinnaX2R = 0f
        var pinnaY1R = 0f
        var pinnaY2R = 0f

        fun resetForStart(ch: Int, buffer: FloatArray, isLoop: Boolean, isNonSpatial: Boolean) {
            active = true
            channel = ch
            pcm = buffer
            loop = isLoop
            playPos = 0
            hasExplicitPose = false
            nonSpatial = isNonSpatial
            worldPos = Vec3.ZERO
            targetGain = 0f
            currentGain = 0f
            fallbackAzimuthRad = 0f
            delayL = 0f
            delayR = 0f
            delayWriteIdx = 0
            for (i in delayRing.indices) delayRing[i] = 0f
            hsX1L = 0f
            hsY1L = 0f
            hsX1R = 0f
            hsY1R = 0f
            pinnaX1L = 0f
            pinnaX2L = 0f
            pinnaY1L = 0f
            pinnaY2L = 0f
            pinnaX1R = 0f
            pinnaX2R = 0f
            pinnaY1R = 0f
            pinnaY2R = 0f
        }

        fun applyPose(pose: SpatialSourcePose) {
            hasExplicitPose = true
            worldPos = pose.position
            targetGain = pose.gain.coerceIn(0f, 1f)
        }

        fun applyNonSpatialGain(left: Float, right: Float) {
            val l = left.coerceIn(0f, 1f)
            val r = right.coerceIn(0f, 1f)
            targetGain = ((l + r) * 0.5f).coerceIn(0f, 1f)
        }

        fun applyStereoFallback(left: Float, right: Float) {
            val l = left.coerceIn(0f, 1f)
            val r = right.coerceIn(0f, 1f)
            val sum = l + r
            targetGain = if (sum > 1e-6f) sqrt(0.5f * (l * l + r * r)).coerceIn(0f, 1f) else 0f
            val pan = if (sum > 1e-6f) ((r - l) / sum).coerceIn(-1f, 1f) else 0f
            fallbackAzimuthRad = pan * (PI.toFloat() * 0.5f)
        }

        fun clear() {
            active = false
            channel = 0
            pcm = null
            loop = false
            playPos = 0
            nonSpatial = false
            targetGain = 0f
            currentGain = 0f
        }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 44_100
        const val MAX_SOURCES = 16
        const val BLOCK_FRAMES = 256

        private const val DELAY_RING_SIZE = 64
        private const val DELAY_MASK = DELAY_RING_SIZE - 1
        private const val MAX_DELAY_SAMPLES = 48f

        // MIT KEMAR standard head radius and speed of sound.
        private const val HEAD_RADIUS_M = 0.0875f
        private const val SPEED_OF_SOUND_MPS = 343f
        private const val OMEGA_ZERO = SPEED_OF_SOUND_MPS / HEAD_RADIUS_M // ~3920 rad/s

        // Brown & Duda (1998) structural head-shadow parameters.
        private const val HEAD_SHADOW_ALPHA_MIN = 0.1f
        private const val HEAD_SHADOW_THETA_MIN_RAD = (150.0 * PI / 180.0).toFloat()

        private const val PINNA_NOTCH_Q = 3.5f
        private const val NEAR_FIELD_METERS = 0.5f
        private const val LIMITER_THRESHOLD = 0.85f
        private val SQRT2 = sqrt(2f)
    }
}
