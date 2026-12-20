package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.WavPcmParser
import app.linkpoint.viewer.ui.AssetUploadLogic
import app.linkpoint.viewer.ui.MeshConversionStage
import app.linkpoint.viewer.ui.UploadAssetKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class AndroidVorbisAudioTranscoderTest {

    @Test
    fun nativeVorbisEncoderReportsUnavailableSafelyOnHostJvm() {
        assertFalse(
            "liblinkpoint_vorbis.so must report unavailable on host JVM",
            NativeVorbisEncoder.isAvailable,
        )

        val pcm = ShortArray(4410) { i ->
            (sin(2.0 * PI * 440.0 * i / 44100.0) * 16000.0).roundToInt().toShort()
        }
        val result = NativeVorbisEncoder.encodePcm16Mono(pcm)
        assertTrue("Expected Error result on host JVM, got $result", result is NativeVorbisEncoder.EncodeResult.Error)
        assertEquals(
            NativeVorbisEncoder.Status.UNAVAILABLE,
            (result as NativeVorbisEncoder.EncodeResult.Error).status,
        )
    }

    @Test
    fun nativeVorbisEncoderValidatesBoundsBeforeCrossingJni() {
        val emptyResult = NativeVorbisEncoder.encodePcm16Mono(ShortArray(0))
        assertEquals(
            NativeVorbisEncoder.Status.INVALID_INPUT,
            (emptyResult as NativeVorbisEncoder.EncodeResult.Error).status,
        )

        val wrongRateResult = NativeVorbisEncoder.encodePcm16Mono(ShortArray(100), sampleRateHz = 48_000)
        assertEquals(
            NativeVorbisEncoder.Status.INVALID_INPUT,
            (wrongRateResult as NativeVorbisEncoder.EncodeResult.Error).status,
        )

        val nanQualityResult = NativeVorbisEncoder.encodePcm16Mono(ShortArray(100), quality = Float.NaN)
        assertEquals(
            NativeVorbisEncoder.Status.INVALID_INPUT,
            (nanQualityResult as NativeVorbisEncoder.EncodeResult.Error).status,
        )

        val overLengthResult = NativeVorbisEncoder.encodePcm16Mono(
            ShortArray(NativeVorbisEncoder.MAX_SECOND_LIFE_SAMPLES + 1),
        )
        assertEquals(
            NativeVorbisEncoder.Status.DURATION_TOO_LONG,
            (overLengthResult as NativeVorbisEncoder.EncodeResult.Error).status,
        )
    }

    @Test
    fun passesThroughPreEncodedOggUnchanged() = runBlocking {
        val oggBytes = buildMinimalOggVorbisHeader(sampleRate = 44_100, totalSamples = 44_100L)
        var nativeInvoked = false
        val transcoder = AndroidVorbisAudioTranscoder { _, _ ->
            nativeInvoked = true
            NativeVorbisEncoder.EncodeResult.Error(
                NativeVorbisEncoder.Status.ENCODE_ERROR,
                "Should not invoke native encoder for .ogg passthrough",
            )
        }

        val result = transcoder.transcodeToVorbis(oggBytes, "clip.ogg")
        assertFalse("Native encoder must not run for .ogg passthrough", nativeInvoked)
        assertTrue(result.wasAlreadyOgg)
        assertArrayEquals(oggBytes, result.oggVorbisBytes)
        assertEquals(WavPcmParser.SL_SAMPLE_RATE_HZ, result.sampleRateHz)
        assertEquals(1, result.channels)

        val inspection = AssetUploadLogic.inspectSound(oggBytes, "clip.ogg", transcoded = result)
        assertTrue(inspection.isGridUploadable)
        assertTrue(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = inspection,
                rawBytes = oggBytes,
                parseError = null,
            ),
        )
    }

    @Test
    fun rejectsNonPcmAndOverLengthWavBeforeCallingNativeEncoder() {
        var nativeInvoked = false
        val transcoder = AndroidVorbisAudioTranscoder { _, _ ->
            nativeInvoked = true
            NativeVorbisEncoder.EncodeResult.Error(
                NativeVorbisEncoder.Status.ENCODE_ERROR,
                "Should not be reached",
            )
        }

        // Non-PCM WAV (format = 3 IEEE float)
        val nonPcmWav = buildWav(audioFormat = 3, channels = 1, sampleRate = 44_100, bitsPerSample = 16, frames = 1000)
        val nonPcmErr = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { transcoder.transcodeToVorbis(nonPcmWav, "float.wav") }
        }
        assertTrue(nonPcmErr.message.orEmpty().contains("PCM"))
        assertFalse(nativeInvoked)

        // Over-length WAV (31 seconds > 30s Second Life limit)
        val overLengthWav = buildWav(
            audioFormat = 1,
            channels = 1,
            sampleRate = 8_000,
            bitsPerSample = 8,
            frames = 8_000 * 31,
        )
        val overLengthErr = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { transcoder.transcodeToVorbis(overLengthWav, "too_long.wav") }
        }
        assertTrue(overLengthErr.message.orEmpty().contains("30 seconds"))
        assertFalse(nativeInvoked)
    }

    @Test
    fun normalizesWavAndSurfacesNativeErrorCleanly() {
        val wav = buildWav(audioFormat = 1, channels = 2, sampleRate = 48_000, bitsPerSample = 16, frames = 48_000)
        var receivedSamples = 0
        var receivedRate = 0
        val transcoder = AndroidVorbisAudioTranscoder { pcm, rate ->
            receivedSamples = pcm.size
            receivedRate = rate
            NativeVorbisEncoder.EncodeResult.Error(
                NativeVorbisEncoder.Status.ENCODE_ERROR,
                "Simulated native encoding failure",
            )
        }

        val err = assertThrows(IllegalStateException::class.java) {
            runBlocking { transcoder.transcodeToVorbis(wav, "stereo_48k.wav") }
        }
        assertEquals(44_100, receivedSamples)
        assertEquals(44_100, receivedRate)
        assertTrue(err.message.orEmpty().contains("Simulated native encoding failure"))
    }

    private fun buildWav(
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        frames: Int,
    ): ByteArray {
        val bytesPerSample = bitsPerSample / 8
        val dataSize = frames * channels * bytesPerSample
        val byteRate = sampleRate * channels * bytesPerSample
        val blockAlign = channels * bytesPerSample
        val bb = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataSize)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(audioFormat.toShort())
        bb.putShort(channels.toShort())
        bb.putInt(sampleRate)
        bb.putInt(byteRate)
        bb.putShort(blockAlign.toShort())
        bb.putShort(bitsPerSample.toShort())
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataSize)
        return bb.array()
    }

    private fun buildMinimalOggVorbisHeader(sampleRate: Int, totalSamples: Long): ByteArray {
        val bb = ByteBuffer.allocate(27 + 1 + 30).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("OggS".toByteArray(Charsets.US_ASCII))
        bb.put(0) // version
        bb.put(2) // BOS
        bb.putLong(totalSamples)
        bb.putInt(1) // serial
        bb.putInt(0) // seq
        bb.putInt(0) // crc
        bb.put(1) // 1 segment
        bb.put(30) // 30 bytes
        bb.put(1) // Vorbis ID header
        bb.put("vorbis".toByteArray(Charsets.US_ASCII))
        bb.putInt(0) // version
        bb.put(1) // mono
        bb.putInt(sampleRate)
        bb.putInt(0)
        bb.putInt(96_000)
        bb.putInt(0)
        bb.put(0)
        bb.put(1)
        return bb.array()
    }
}
