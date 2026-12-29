package app.linkpoint.viewer.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import app.linkpoint.core.audio.BinauralHrtfMixer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Decodes cached Second Life Ogg Vorbis (`.ogg`) sound assets into mono floating-point PCM buffers
 * (`[-1f, 1f]`) at a configurable sample rate (defaulting to [BinauralHrtfMixer.SAMPLE_RATE_HZ])
 * using Android's platform [MediaExtractor] and [MediaCodec] decoders.
 *
 * Accepts either in-memory bytes (via [MediaDataSource], avoiding disk reads on cache hit) or a
 * staged `.ogg` [File] on disk (after `SoundFetcher.trimMemory()`).
 */
internal object OggVorbisPcmDecoder {

    private const val TAG = "OggVorbisPcmDecoder"
    private const val TIMEOUT_US = 10_000L

    /** Second Life caps sounds at 30 s; allow a 35 s safety ceiling to guard against corrupt files. */
    internal const val MAX_DECODED_SECONDS = 35

    internal fun maxDecodedSamplesForRate(sampleRateHz: Int): Int {
        require(sampleRateHz > 0) { "sampleRateHz must be positive, was $sampleRateHz" }
        return (sampleRateHz.toLong() * MAX_DECODED_SECONDS)
            .coerceIn(1L, Int.MAX_VALUE.toLong())
            .toInt()
    }

    internal fun isSupportedPcmEncoding(pcmEncoding: Int): Boolean = pcmEncoding == AudioFormat.ENCODING_PCM_16BIT || pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT

    fun decode(
        bytes: ByteArray?,
        stagedFile: File?,
        targetSampleRateHz: Int = BinauralHrtfMixer.SAMPLE_RATE_HZ,
    ): FloatArray? {
        if (targetSampleRateHz <= 0) {
            Log.w(TAG, "Invalid target sample rate for Ogg decode: $targetSampleRateHz")
            return null
        }
        if (bytes == null && (stagedFile == null || !stagedFile.isFile || stagedFile.length() <= 0L)) {
            return null
        }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (bytes != null && bytes.isNotEmpty()) {
                extractor.setDataSource(ByteArrayMediaDataSource(bytes))
            } else if (stagedFile != null && stagedFile.isFile) {
                extractor.setDataSource(stagedFile.absolutePath)
            } else {
                return null
            }

            val trackIndex = findAudioTrack(extractor)
            if (trackIndex < 0) return null
            extractor.selectTrack(trackIndex)

            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                BinauralHrtfMixer.SAMPLE_RATE_HZ
            }
            var channelCount = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val maxDecodedSamples = maxDecodedSamplesForRate(targetSampleRateHz)
            val monoAccumulator = FloatAccumulator(initialCapacity = 16_384, maxCapacity = maxDecodedSamples)

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                decoder.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                val _ = extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            if (!isSupportedPcmEncoding(pcmEncoding)) {
                                Log.w(TAG, "Unsupported MediaCodec PCM encoding: $pcmEncoding")
                                return null
                            }
                        }
                    }

                    outIdx >= 0 -> {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && !monoAccumulator.isFull) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                            if (!appendDownmixedMono(slice, channelCount, pcmEncoding, monoAccumulator)) {
                                Log.w(TAG, "Unsupported MediaCodec PCM encoding: $pcmEncoding")
                                decoder.releaseOutputBuffer(outIdx, false)
                                return null
                            }
                        }
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (eos || monoAccumulator.isFull) {
                            outputDone = true
                        }
                    }
                }
            }

            val rawMono = monoAccumulator.toFloatArray()
            if (rawMono.isEmpty()) return null
            return if (sampleRate == targetSampleRateHz) {
                rawMono
            } else {
                resampleLinear(rawMono, sampleRate, targetSampleRateHz)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode Ogg sound to PCM: ${e.message}")
            return null
        } finally {
            codec?.let {
                val _ = runCatching { it.stop() }
                val _ = runCatching { it.release() }
            }
            val _ = runCatching { extractor.release() }
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    internal fun decodePcmBufferToMono(
        buffer: ByteBuffer,
        channelCount: Int,
        pcmEncoding: Int,
        maxSamples: Int = maxDecodedSamplesForRate(BinauralHrtfMixer.SAMPLE_RATE_HZ),
    ): FloatArray? {
        if (channelCount <= 0 || maxSamples <= 0 || !isSupportedPcmEncoding(pcmEncoding)) {
            return null
        }
        val accumulator = FloatAccumulator(initialCapacity = 1_024, maxCapacity = maxSamples)
        val slice = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        if (!appendDownmixedMono(slice, channelCount, pcmEncoding, accumulator)) {
            return null
        }
        return accumulator.toFloatArray()
    }

    internal fun appendDownmixedMono(
        buffer: ByteBuffer,
        channelCount: Int,
        pcmEncoding: Int,
        out: FloatAccumulator,
    ): Boolean {
        if (channelCount <= 0) return false
        val invChannels = 1f / channelCount.toFloat()
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floatBuf = buffer.asFloatBuffer()
                val frameCount = floatBuf.remaining() / channelCount
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until channelCount) {
                        val sample = floatBuf.get()
                        sum += if (sample.isFinite()) sample else 0f
                    }
                    if (!out.add((sum * invChannels).coerceIn(-1f, 1f))) return true
                }
                true
            }

            AudioFormat.ENCODING_PCM_16BIT -> {
                val shortBuf = buffer.asShortBuffer()
                val frameCount = shortBuf.remaining() / channelCount
                val scale = invChannels / 32768f
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until channelCount) {
                        sum += shortBuf.get().toFloat()
                    }
                    if (!out.add((sum * scale).coerceIn(-1f, 1f))) return true
                }
                true
            }

            else -> false
        }
    }

    internal fun resampleLinear(input: FloatArray, srcRateHz: Int, dstRateHz: Int): FloatArray {
        if (input.isEmpty() || srcRateHz <= 0 || dstRateHz <= 0 || srcRateHz == dstRateHz) return input
        val maxSamples = maxDecodedSamplesForRate(dstRateHz)
        val outLen = ((input.size.toLong() * dstRateHz) / srcRateHz)
            .coerceIn(1L, maxSamples.toLong())
            .toInt()
        val out = FloatArray(outLen)
        val ratio = srcRateHz.toDouble() / dstRateHz.toDouble()
        val lastIdx = input.size - 1
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = min(idx0 + 1, lastIdx)
            val frac = (srcPos - idx0).toFloat()
            out[i] = input[idx0] + (input[idx1] - input[idx0]) * frac
        }
        return out
    }

    internal class FloatAccumulator(initialCapacity: Int, private val maxCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtMost(maxCapacity))
        private var size = 0

        val isFull: Boolean get() = size >= maxCapacity

        fun add(value: Float): Boolean {
            if (size >= maxCapacity) return false
            if (size == data.size) {
                val nextSize = (data.size * 2).coerceAtMost(maxCapacity)
                data = data.copyOf(nextSize)
            }
            data[size++] = value
            return true
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }

    private class ByteArrayMediaDataSource(private val bytes: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= bytes.size) return -1
            val start = position.toInt()
            val available = (bytes.size - start).coerceAtMost(size)
            bytes.copyInto(buffer, destinationOffset = offset, startIndex = start, endIndex = start + available)
            return available
        }

        override fun getSize(): Long = bytes.size.toLong()

        override fun close() = Unit
    }
}
