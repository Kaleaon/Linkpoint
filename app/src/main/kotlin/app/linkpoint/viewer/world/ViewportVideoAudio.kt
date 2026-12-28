package app.linkpoint.viewer.world

import app.linkpoint.core.audio.BinauralHrtfMixer
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Audio capture mode for Phototools viewport video recording.
 */
enum class VideoAudioMode(val key: String) {
    WORLD_AUDIO("world_audio"),
    MUTE("mute"),
}

/**
 * Consumer handle for draining interleaved 16-bit stereo PCM frames captured in-process
 * from the 3D world audio mixer.
 */
interface VideoAudioPcmTap : AutoCloseable {
    val sampleRateHz: Int
    val channelCount: Int

    /**
     * Drain up to [maxSamples] interleaved 16-bit PCM samples into [dest] starting at [offset].
     * Always drains a whole number of multi-channel frames (multiple of [channelCount]).
     * Never blocks or allocates.
     */
    fun drainInterleavedPcm16(
        dest: ShortArray,
        offset: Int = 0,
        maxSamples: Int = dest.size - offset,
    ): Int

    override fun close()
}

/**
 * Factory supplying an optional in-process [VideoAudioPcmTap] for a recording session, keeping
 * [ViewportVideoRecorder] decoupled from audio backend internals.
 */
fun interface VideoAudioPcmTapProvider {
    fun openTap(): VideoAudioPcmTap?
}

/**
 * Lock-free single-producer, single-consumer bounded ring buffer for interleaved 16-bit PCM.
 *
 * Designed for real-time audio capture on `THREAD_PRIORITY_URGENT_AUDIO`:
 * - [offer] never allocates and never blocks; excess samples are dropped in whole-frame units
 *   so left/right channels never become misaligned.
 * - [drain] never allocates and never blocks; returns a whole number of frames.
 */
class StereoPcmRingBuffer(
    capacityFrames: Int = DEFAULT_CAPACITY_FRAMES,
    val channelCount: Int = STEREO_CHANNELS,
) {
    init {
        require(capacityFrames > 0) { "capacityFrames must be positive ($capacityFrames)" }
        require(channelCount > 0) { "channelCount must be positive ($channelCount)" }
    }

    val capacityFrames: Int = nextPowerOfTwo(capacityFrames)
    val capacitySamples: Int = this.capacityFrames * channelCount
    private val buffer = ShortArray(capacitySamples)
    private val writeSampleIndex = AtomicLong(0L)
    private val readSampleIndex = AtomicLong(0L)
    private val droppedSampleCount = AtomicLong(0L)

    val droppedSamples: Long
        get() = droppedSampleCount.get()

    val droppedFrames: Long
        get() = droppedSampleCount.get() / channelCount

    fun availableSamples(): Int {
        val written = writeSampleIndex.get()
        val read = readSampleIndex.get()
        return (written - read).coerceIn(0L, capacitySamples.toLong()).toInt()
    }

    fun availableFrames(): Int = availableSamples() / channelCount

    /**
     * Non-blocking producer write. Copies whole frames from [pcm] into the ring buffer,
     * dropping any tail frames that do not fit. Returns the number of samples accepted.
     */
    fun offer(
        pcm: ShortArray,
        offset: Int = 0,
        sampleCount: Int = pcm.size - offset,
    ): Int {
        if (sampleCount <= 0) return 0
        val alignedRequest = (sampleCount / channelCount) * channelCount
        if (alignedRequest <= 0) return 0

        val w = writeSampleIndex.get()
        val r = readSampleIndex.get()
        val used = (w - r).coerceAtLeast(0L).toInt()
        val freeSamples = ((capacitySamples - used).coerceAtLeast(0) / channelCount) * channelCount
        if (freeSamples <= 0) {
            val _ = droppedSampleCount.addAndGet(alignedRequest.toLong())
            return 0
        }

        val toWrite = minOf(alignedRequest, freeSamples)
        val writePos = (w % capacitySamples).toInt()
        val firstChunk = minOf(toWrite, capacitySamples - writePos)
        pcm.copyInto(buffer, destinationOffset = writePos, startIndex = offset, endIndex = offset + firstChunk)
        val secondChunk = toWrite - firstChunk
        if (secondChunk > 0) {
            pcm.copyInto(buffer, destinationOffset = 0, startIndex = offset + firstChunk, endIndex = offset + firstChunk + secondChunk)
        }
        writeSampleIndex.set(w + toWrite.toLong())

        val dropped = alignedRequest - toWrite
        if (dropped > 0) {
            val _ = droppedSampleCount.addAndGet(dropped.toLong())
        }
        return toWrite
    }

    /**
     * Non-blocking consumer read. Copies up to [maxSamples] (aligned to whole frames) into [dest].
     * Returns the number of samples copied.
     */
    fun drain(
        dest: ShortArray,
        offset: Int = 0,
        maxSamples: Int = dest.size - offset,
    ): Int {
        if (maxSamples <= 0) return 0
        val alignedRequest = (maxSamples / channelCount) * channelCount
        if (alignedRequest <= 0) return 0

        val r = readSampleIndex.get()
        val w = writeSampleIndex.get()
        val available = ((w - r).coerceAtLeast(0L).toInt() / channelCount) * channelCount
        if (available <= 0) return 0

        val toRead = minOf(alignedRequest, available)
        val readPos = (r % capacitySamples).toInt()
        val firstChunk = minOf(toRead, capacitySamples - readPos)
        buffer.copyInto(dest, destinationOffset = offset, startIndex = readPos, endIndex = readPos + firstChunk)
        val secondChunk = toRead - firstChunk
        if (secondChunk > 0) {
            buffer.copyInto(dest, destinationOffset = offset + firstChunk, startIndex = 0, endIndex = secondChunk)
        }
        readSampleIndex.set(r + toRead.toLong())
        return toRead
    }

    fun clear() {
        readSampleIndex.set(writeSampleIndex.get())
    }

    companion object {
        const val STEREO_CHANNELS: Int = 2

        /** 32,768 stereo frames (~743 ms at 44.1 kHz, 128 KB). */
        const val DEFAULT_CAPACITY_FRAMES: Int = 32_768

        private fun nextPowerOfTwo(value: Int): Int {
            var v = value.coerceAtLeast(1) - 1
            v = v or (v shr 1)
            v = v or (v shr 2)
            v = v or (v shr 4)
            v = v or (v shr 8)
            v = v or (v shr 16)
            return v + 1
        }
    }
}

/**
 * Pure-JVM audio frame pacer that pulls real tapped 44.1 kHz stereo PCM from [VideoAudioPcmTap]
 * and paces zero-filled silent frames whenever the sound backend is idle/parked so the AAC
 * encoder always receives a continuous stream aligned to [clockOriginNanos].
 */
internal class AudioFramePacer(
    val sampleRateHz: Int = BinauralHrtfMixer.SAMPLE_RATE_HZ,
    val channelCount: Int = StereoPcmRingBuffer.STEREO_CHANNELS,
    val clockOriginNanos: Long,
    private val minSilenceChunkFrames: Int = BinauralHrtfMixer.BLOCK_FRAMES,
    private val silenceGapThresholdFrames: Int = DEFAULT_SILENCE_GAP_THRESHOLD_FRAMES,
) {
    var totalFramesFed: Long = 0L
        private set

    fun nextPresentationTimeUs(): Long = (totalFramesFed * MICROS_PER_SECOND) / sampleRateHz.toLong()

    fun expectedFramesAt(nowNanos: Long): Long {
        val elapsedNanos = (nowNanos - clockOriginNanos).coerceAtLeast(0L)
        return (elapsedNanos * sampleRateHz.toLong()) / NANOS_PER_SECOND
    }

    /**
     * Fills [dest] with the next block of PCM (real tapped audio or paced silence) up to
     * [maxFrames] stereo frames. Returns the number of frames written into [dest], or `0` if
     * no frames are due yet.
     *
     * When [flushToNow] is `true` (stopping), any remaining sub-block silence deficit up to
     * [nowNanos] is emitted so the audio track duration matches the recording elapsed time.
     */
    fun nextBlock(
        tap: VideoAudioPcmTap?,
        nowNanos: Long,
        dest: ShortArray,
        maxFrames: Int = dest.size / channelCount,
        flushToNow: Boolean = false,
    ): Int {
        val frameCap = minOf(maxFrames, dest.size / channelCount)
        if (frameCap <= 0) return 0

        val targetFrames = expectedFramesAt(nowNanos)
        val deficitFrames = targetFrames - totalFramesFed

        // If we fell behind wall-clock time during a quiet gap (e.g., mixer parked then resumed),
        // pad silence before draining newly arrived real audio so it lands at the right timestamp.
        if (deficitFrames > silenceGapThresholdFrames.toLong()) {
            val padFrames = minOf(deficitFrames - silenceGapThresholdFrames.toLong(), frameCap.toLong()).toInt()
            if (padFrames > 0) {
                dest.fill(0, 0, padFrames * channelCount)
                totalFramesFed += padFrames.toLong()
                return padFrames
            }
        }

        if (tap != null) {
            val drainedSamples = tap.drainInterleavedPcm16(dest, 0, frameCap * channelCount)
            val drainedFrames = drainedSamples / channelCount
            if (drainedFrames > 0) {
                totalFramesFed += drainedFrames.toLong()
                return drainedFrames
            }
        }

        val minNeeded = if (flushToNow) 1L else minSilenceChunkFrames.toLong()
        if (deficitFrames >= minNeeded) {
            val silentFrames = minOf(deficitFrames, frameCap.toLong()).toInt()
            if (silentFrames > 0) {
                dest.fill(0, 0, silentFrames * channelCount)
                totalFramesFed += silentFrames.toLong()
                return silentFrames
            }
        }

        return 0
    }

    companion object {
        private const val MICROS_PER_SECOND: Long = 1_000_000L
        private const val NANOS_PER_SECOND: Long = 1_000_000_000L

        /** ~20 ms at 44.1 kHz before inserting catch-up silence ahead of resumed PCM. */
        const val DEFAULT_SILENCE_GAP_THRESHOLD_FRAMES: Int = 882
    }
}

/**
 * Normalizes video encoder presentation timestamps into monotonic 0-based microseconds anchored
 * to the same [clockOriginNanos] used by [AudioFramePacer].
 */
internal class VideoTimestampNormalizer(
    private val clockOriginNanos: Long,
) {
    private var basePtsUs: Long = UNSET
    private var lastNormalizedPtsUs: Long = UNSET

    fun normalize(
        rawPtsUs: Long,
        nowNanos: Long,
    ): Long {
        if (basePtsUs == UNSET) {
            val nowUs = nowNanos / 1_000L
            val originUs = clockOriginNanos / 1_000L
            basePtsUs = if (abs(rawPtsUs - nowUs) < SAME_CLOCK_TOLERANCE_US) {
                originUs
            } else {
                val elapsedUs = ((nowNanos - clockOriginNanos).coerceAtLeast(0L)) / 1_000L
                rawPtsUs - elapsedUs
            }
        }
        var normalized = (rawPtsUs - basePtsUs).coerceAtLeast(0L)
        if (lastNormalizedPtsUs != UNSET && normalized <= lastNormalizedPtsUs) {
            normalized = lastNormalizedPtsUs + 1L
        }
        lastNormalizedPtsUs = normalized
        return normalized
    }

    companion object {
        private const val UNSET: Long = Long.MIN_VALUE
        private const val SAME_CLOCK_TOLERANCE_US: Long = 5_000_000L
    }
}
