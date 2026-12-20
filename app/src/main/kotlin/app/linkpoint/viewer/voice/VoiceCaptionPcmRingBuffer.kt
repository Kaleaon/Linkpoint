package app.linkpoint.viewer.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe bounded ring buffer for decoded remote WebRTC PCM audio destined for on-device
 * speech recognition.
 *
 * Writes from WebRTC's native audio decode thread are strictly non-blocking: if the consumer falls
 * behind, the oldest unread bytes are discarded so real-time voice playback is never stalled.
 */
class VoiceCaptionPcmRingBuffer(
    val capacityBytes: Int = DEFAULT_CAPACITY_BYTES,
) {
    init {
        require(capacityBytes >= 2 && capacityBytes % 2 == 0) {
            "capacityBytes must be an even positive integer"
        }
    }

    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()
    private val buffer = ByteArray(capacityBytes)
    private var readPos = 0
    private var writePos = 0
    private var available = 0
    private var closed = false
    private var dropped = 0L

    val availableBytes: Int
        get() = lock.withLock { available }

    val droppedBytes: Long
        get() = lock.withLock { dropped }

    val isClosed: Boolean
        get() = lock.withLock { closed }

    /**
     * Appends raw PCM bytes without blocking. If the buffer does not have enough free space,
     * the oldest unread bytes are dropped to make room. Returns the number of bytes accepted.
     */
    fun write(src: ByteArray, offset: Int = 0, length: Int = src.size - offset): Int {
        if (length <= 0) return 0
        require(offset >= 0 && offset + length <= src.size) {
            "Invalid slice: offset=$offset length=$length size=${src.size}"
        }
        lock.withLock {
            if (closed) return 0
            val effectiveOffset: Int
            val effectiveLength: Int
            if (length > capacityBytes) {
                // Keep only the most recent capacityBytes (aligned to 2-byte PCM16 frames).
                val excess = length - capacityBytes
                dropped += excess.toLong()
                effectiveOffset = offset + excess
                effectiveLength = capacityBytes
            } else {
                effectiveOffset = offset
                effectiveLength = length
            }

            val overflow = (available + effectiveLength) - capacityBytes
            if (overflow > 0) {
                readPos = (readPos + overflow) % capacityBytes
                available -= overflow
                dropped += overflow.toLong()
            }

            val firstChunk = minOf(effectiveLength, capacityBytes - writePos)
            src.copyInto(buffer, destinationOffset = writePos, startIndex = effectiveOffset, endIndex = effectiveOffset + firstChunk)
            val remaining = effectiveLength - firstChunk
            if (remaining > 0) {
                src.copyInto(buffer, destinationOffset = 0, startIndex = effectiveOffset + firstChunk, endIndex = effectiveOffset + firstChunk + remaining)
            }
            writePos = (writePos + effectiveLength) % capacityBytes
            available += effectiveLength
            dataAvailable.signalAll()
            return effectiveLength
        }
    }

    /**
     * Converts decoded WebRTC PCM16 frames from [audioData] into 16 kHz mono 16-bit little-endian
     * PCM and writes them into this ring buffer without mutating [audioData]'s position or limit.
     */
    fun writePcm16(
        audioData: ByteBuffer,
        bitsPerSample: Int,
        sampleRate: Int,
        channelCount: Int,
        numberOfFrames: Int,
        targetSampleRate: Int = TARGET_SAMPLE_RATE_HZ,
    ): Int {
        if (bitsPerSample != 16 || sampleRate <= 0 || channelCount <= 0 || numberOfFrames <= 0 || targetSampleRate <= 0) {
            return 0
        }
        val duplicate = audioData.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val requiredBytes = numberOfFrames * channelCount * 2
        if (duplicate.remaining() < requiredBytes) {
            return 0
        }

        // Fast path: already mono at target sample rate.
        if (channelCount == 1 && sampleRate == targetSampleRate) {
            val raw = ByteArray(requiredBytes)
            duplicate.get(raw)
            return write(raw, 0, raw.size)
        }

        // Downmix to mono 16-bit samples first.
        val monoSamples = ShortArray(numberOfFrames)
        if (channelCount == 1) {
            for (i in 0 until numberOfFrames) {
                monoSamples[i] = duplicate.short
            }
        } else {
            for (i in 0 until numberOfFrames) {
                var sum = 0
                for (ch in 0 until channelCount) {
                    sum += duplicate.short.toInt()
                }
                monoSamples[i] = (sum / channelCount).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        // Linear resample to targetSampleRate (typically 48 kHz -> 16 kHz).
        val outFrames = if (sampleRate == targetSampleRate) {
            numberOfFrames
        } else {
            ((numberOfFrames.toLong() * targetSampleRate.toLong()) / sampleRate.toLong()).toInt().coerceAtLeast(1)
        }
        val outBytes = ByteArray(outFrames * 2)
        if (sampleRate == targetSampleRate) {
            for (i in 0 until outFrames) {
                val sample = monoSamples[i].toInt()
                outBytes[i * 2] = (sample and 0xFF).toByte()
                outBytes[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
            }
        } else {
            val ratio = sampleRate.toDouble() / targetSampleRate.toDouble()
            val lastIndex = numberOfFrames - 1
            for (i in 0 until outFrames) {
                val srcPos = i * ratio
                val idx0 = srcPos.toInt().coerceIn(0, lastIndex)
                val idx1 = (idx0 + 1).coerceAtMost(lastIndex)
                val frac = srcPos - idx0
                val s0 = monoSamples[idx0].toInt()
                val s1 = monoSamples[idx1].toInt()
                val interpolated = (s0 + (s1 - s0) * frac).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                outBytes[i * 2] = (interpolated and 0xFF).toByte()
                outBytes[i * 2 + 1] = ((interpolated ushr 8) and 0xFF).toByte()
            }
        }
        return write(outBytes, 0, outBytes.size)
    }

    /**
     * Reads up to [maxLength] bytes into [dest], waiting up to [timeoutMs] for data if empty.
     * Returns `-1` once closed and drained, `0` if timed out while still open, or `> 0` bytes read.
     */
    fun read(dest: ByteArray, offset: Int = 0, maxLength: Int = dest.size - offset, timeoutMs: Long = 200L): Int {
        if (maxLength <= 0) return 0
        require(offset >= 0 && offset + maxLength <= dest.size) {
            "Invalid destination slice: offset=$offset maxLength=$maxLength size=${dest.size}"
        }
        lock.withLock {
            if (available == 0 && !closed && timeoutMs > 0L) {
                try {
                    val _ = dataAvailable.await(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return -1
                }
            }
            if (available == 0) {
                return if (closed) -1 else 0
            }
            val toRead = minOf(maxLength, available)
            val firstChunk = minOf(toRead, capacityBytes - readPos)
            buffer.copyInto(dest, destinationOffset = offset, startIndex = readPos, endIndex = readPos + firstChunk)
            val remaining = toRead - firstChunk
            if (remaining > 0) {
                buffer.copyInto(dest, destinationOffset = offset + firstChunk, startIndex = 0, endIndex = remaining)
            }
            readPos = (readPos + toRead) % capacityBytes
            available -= toRead
            return toRead
        }
    }

    /** Discards any buffered audio without closing the buffer. */
    fun clear() {
        lock.withLock {
            readPos = 0
            writePos = 0
            available = 0
            dataAvailable.signalAll()
        }
    }

    /** Marks the buffer closed so waiting readers observe EOF and exit promptly. */
    fun close() {
        lock.withLock {
            closed = true
            dataAvailable.signalAll()
        }
    }

    /** Reopens and clears the buffer for a new captioning session. */
    fun reset() {
        lock.withLock {
            readPos = 0
            writePos = 0
            available = 0
            closed = false
            dropped = 0L
            dataAvailable.signalAll()
        }
    }

    companion object {
        /** 16 kHz mono 16-bit PCM = 32,000 bytes/sec; 64 KB holds ~2 seconds of audio. */
        const val TARGET_SAMPLE_RATE_HZ: Int = 16_000
        const val TARGET_CHANNEL_COUNT: Int = 1
        const val DEFAULT_CAPACITY_BYTES: Int = 64 * 1024
    }
}
