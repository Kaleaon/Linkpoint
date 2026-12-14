package app.linkpoint.core.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Parsed and normalized PCM WAV clip ready for Vorbis encoding at Second Life's 44.1 kHz mono format. */
data class WavPcmData(
    val sourceChannels: Int,
    val sourceSampleRateHz: Int,
    val sourceBitsPerSample: Int,
    val durationSec: Float,
    val pcm16Mono44100: ShortArray,
)

/** Encoded Ogg Vorbis audio asset ready for `NewFileAgentInventory` sound upload. */
data class TranscodedAudioResult(
    val oggVorbisBytes: ByteArray,
    val durationSec: Float,
    val sampleRateHz: Int,
    val channels: Int,
    val wasAlreadyOgg: Boolean,
)

/**
 * Platform-independent `:core` interface for transcoding PCM `.wav` clips into Ogg Vorbis
 * before uploading to Second Life / OpenSimulator (`asset_type = sound`).
 *
 * The Android implementation lives in `:app` using `MediaCodec` so `:core` stays free of
 * Android SDK dependencies.
 */
interface AudioUploadTranscoder {
    suspend fun transcodeToVorbis(rawBytes: ByteArray, fileName: String): TranscodedAudioResult
}

/**
 * Pure-Kotlin RIFF WAVE (`.wav`) PCM parser and Second Life 44.1 kHz mono normalizer.
 * Enforces Second Life's 30-second maximum sound duration.
 */
object WavPcmParser {

    const val SL_SAMPLE_RATE_HZ = 44_100
    const val SL_MAX_SOUND_DURATION_SEC = 30.0f

    fun isOggContainer(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 'O'.code.toByte() &&
            bytes[1] == 'g'.code.toByte() &&
            bytes[2] == 'g'.code.toByte() &&
            bytes[3] == 'S'.code.toByte()

    fun parseAndNormalizeForSecondLife(wavBytes: ByteArray): WavPcmData {
        require(wavBytes.size >= 44) { "WAV file is too small (${wavBytes.size} bytes)" }
        require(
            String(wavBytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(wavBytes, 8, 4, Charsets.US_ASCII) == "WAVE",
        ) {
            "Not a valid RIFF WAVE (.wav) file"
        }

        val bb = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataStart = -1
        var dataSize = 0

        while (pos + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4)
            val bodyStart = pos + 8
            if (chunkSize < 0 || bodyStart > wavBytes.size) break
            when (chunkId) {
                "fmt " -> {
                    require(chunkSize >= 16 && bodyStart + 16 <= wavBytes.size) { "Truncated WAV fmt chunk" }
                    audioFormat = bb.getShort(bodyStart).toInt() and 0xFFFF
                    channels = bb.getShort(bodyStart + 2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(bodyStart + 4)
                    bitsPerSample = bb.getShort(bodyStart + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataStart = bodyStart
                    dataSize = minOf(chunkSize, wavBytes.size - bodyStart)
                }
            }
            pos = bodyStart + chunkSize + (chunkSize and 1)
        }

        require(audioFormat == 1) { "Unsupported WAV audio format $audioFormat (uncompressed PCM format 1 required)" }
        require(channels in 1..2) { "Unsupported WAV channel count: $channels (mono or stereo required)" }
        require(sampleRate in 8_000..192_000) { "Unsupported WAV sample rate: $sampleRate Hz" }
        require(bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24) {
            "Unsupported WAV bit depth: $bitsPerSample-bit (8, 16, or 24-bit PCM required)"
        }
        require(dataStart >= 0 && dataSize > 0) { "WAV file contains no audio data chunk" }

        val bytesPerSample = bitsPerSample / 8
        val frameBytes = channels * bytesPerSample
        val frameCount = dataSize / frameBytes
        require(frameCount > 0) { "WAV audio data chunk contains zero frames" }

        val durationSec = frameCount.toFloat() / sampleRate.toFloat()
        require(durationSec <= SL_MAX_SOUND_DURATION_SEC + 0.05f) {
            String.format(
                Locale.US,
                "Audio clip is %.2fs; Second Life limits sound uploads to %.0f seconds",
                durationSec,
                SL_MAX_SOUND_DURATION_SEC,
            )
        }

        // Decode to mono float [-1, 1]
        val mono = FloatArray(frameCount)
        var offset = dataStart
        for (i in 0 until frameCount) {
            var sum = 0f
            for (ch in 0 until channels) {
                val sample = when (bitsPerSample) {
                    8 -> ((wavBytes[offset].toInt() and 0xFF) - 128) / 128f
                    16 -> bb.getShort(offset).toFloat() / 32768f
                    else -> {
                        val b0 = wavBytes[offset].toInt() and 0xFF
                        val b1 = wavBytes[offset + 1].toInt() and 0xFF
                        val b2 = wavBytes[offset + 2].toInt()
                        val s24 = b0 or (b1 shl 8) or (b2 shl 16)
                        s24 / 8388608f
                    }
                }
                sum += sample
                offset += bytesPerSample
            }
            mono[i] = sum / channels.toFloat()
        }

        // Linearly resample to 44,100 Hz if needed
        val outCount = if (sampleRate == SL_SAMPLE_RATE_HZ) {
            frameCount
        } else {
            ((frameCount.toLong() * SL_SAMPLE_RATE_HZ) / sampleRate).toInt().coerceAtLeast(1)
        }
        val pcm16 = ShortArray(outCount)
        if (sampleRate == SL_SAMPLE_RATE_HZ) {
            for (i in 0 until outCount) {
                pcm16[i] = (mono[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
        } else {
            val ratio = sampleRate.toDouble() / SL_SAMPLE_RATE_HZ.toDouble()
            for (i in 0 until outCount) {
                val srcPos = i * ratio
                val idx0 = srcPos.toInt().coerceIn(0, frameCount - 1)
                val idx1 = (idx0 + 1).coerceAtMost(frameCount - 1)
                val frac = (srcPos - idx0).toFloat()
                val v = mono[idx0] * (1f - frac) + mono[idx1] * frac
                pcm16[i] = (v * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
        }

        return WavPcmData(
            sourceChannels = channels,
            sourceSampleRateHz = sampleRate,
            sourceBitsPerSample = bitsPerSample,
            durationSec = durationSec,
            pcm16Mono44100 = pcm16,
        )
    }
}
