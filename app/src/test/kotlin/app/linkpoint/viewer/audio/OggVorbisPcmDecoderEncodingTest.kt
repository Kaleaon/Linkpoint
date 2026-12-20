package app.linkpoint.viewer.audio

import android.media.AudioFormat
import app.linkpoint.core.audio.BinauralHrtfMixer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OggVorbisPcmDecoderEncodingTest {

    @Test
    fun `decodePcmBufferToMono decodes ENCODING_PCM_FLOAT mono samples with clamping and non-finite guard`() {
        val input = floatArrayOf(-1.5f, -1.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.75f, Float.NaN, Float.POSITIVE_INFINITY)
        val buffer = ByteBuffer.allocate(input.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in input) {
            val _ = buffer.putFloat(sample)
        }
        val _ = buffer.flip()

        val decoded =
            OggVorbisPcmDecoder.decodePcmBufferToMono(
                buffer = buffer,
                channelCount = 1,
                pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT,
            )

        assertNotNull(decoded)
        assertArrayEquals(
            floatArrayOf(-1.0f, -1.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f, 0.0f, 0.0f),
            decoded!!,
            1e-6f,
        )
    }

    @Test
    fun `decodePcmBufferToMono decodes ENCODING_PCM_16BIT mono samples accurately`() {
        val input = shortArrayOf(Short.MIN_VALUE, -16_384, 0, 16_384, Short.MAX_VALUE)
        val buffer = ByteBuffer.allocate(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in input) {
            val _ = buffer.putShort(sample)
        }
        val _ = buffer.flip()

        val decoded =
            OggVorbisPcmDecoder.decodePcmBufferToMono(
                buffer = buffer,
                channelCount = 1,
                pcmEncoding = AudioFormat.ENCODING_PCM_16BIT,
            )

        assertNotNull(decoded)
        assertArrayEquals(
            floatArrayOf(-1.0f, -0.5f, 0.0f, 0.5f, 32767f / 32768f),
            decoded!!,
            1e-5f,
        )
    }

    @Test
    fun `decodePcmBufferToMono downmixes multichannel float and 16-bit buffers to mono`() {
        // Stereo float: frame 0 = (1.0, -0.5) -> 0.25; frame 1 = (-1.0, -1.0) -> -1.0
        val stereoFloat = floatArrayOf(1.0f, -0.5f, -1.0f, -1.0f)
        val floatBuf = ByteBuffer.allocate(stereoFloat.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (s in stereoFloat) {
            val _ = floatBuf.putFloat(s)
        }
        val _ = floatBuf.flip()

        val downmixedFloat =
            OggVorbisPcmDecoder.decodePcmBufferToMono(
                buffer = floatBuf,
                channelCount = 2,
                pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT,
            )
        assertNotNull(downmixedFloat)
        assertArrayEquals(floatArrayOf(0.25f, -1.0f), downmixedFloat!!, 1e-6f)

        // 4-channel 16-bit PCM: frame 0 = (16384, 16384, 0, 0) -> average 8192 -> 0.25
        val quadShort = shortArrayOf(16_384, 16_384, 0, 0, -32_768, 0, 0, 0)
        val shortBuf = ByteBuffer.allocate(quadShort.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in quadShort) {
            val _ = shortBuf.putShort(s)
        }
        val _ = shortBuf.flip()

        val downmixedShort =
            OggVorbisPcmDecoder.decodePcmBufferToMono(
                buffer = shortBuf,
                channelCount = 4,
                pcmEncoding = AudioFormat.ENCODING_PCM_16BIT,
            )
        assertNotNull(downmixedShort)
        assertArrayEquals(floatArrayOf(0.25f, -0.25f), downmixedShort!!, 1e-5f)
    }

    @Test
    fun `decodePcmBufferToMono rejects unsupported PCM encodings and invalid channel counts`() {
        val bytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        val unsupportedEncodings =
            intArrayOf(
                AudioFormat.ENCODING_PCM_8BIT,
                AudioFormat.ENCODING_PCM_24BIT_PACKED,
                AudioFormat.ENCODING_PCM_32BIT,
                AudioFormat.ENCODING_INVALID,
                999,
            )

        for (encoding in unsupportedEncodings) {
            assertFalse(
                "Encoding $encoding must not be marked supported",
                OggVorbisPcmDecoder.isSupportedPcmEncoding(encoding),
            )
            assertNull(
                "Encoding $encoding must be rejected with null",
                OggVorbisPcmDecoder.decodePcmBufferToMono(bytes, channelCount = 1, pcmEncoding = encoding),
            )
        }

        assertTrue(OggVorbisPcmDecoder.isSupportedPcmEncoding(AudioFormat.ENCODING_PCM_16BIT))
        assertTrue(OggVorbisPcmDecoder.isSupportedPcmEncoding(AudioFormat.ENCODING_PCM_FLOAT))
        assertNull(
            OggVorbisPcmDecoder.decodePcmBufferToMono(
                buffer = bytes,
                channelCount = 0,
                pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT,
            ),
        )
    }

    @Test
    fun `floatMonoToPcm16 clamps out-of-range and non-finite values to 16-bit PCM bounds`() {
        val input =
            floatArrayOf(
                -2.0f,
                -1.0f,
                -0.5f,
                0.0f,
                0.5f,
                1.0f,
                2.5f,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
            )

        val pcm16 = AndroidSpatialAudioEngine.floatMonoToPcm16(input)

        assertArrayEquals(
            shortArrayOf(-32768, -32768, -16384, 0, 16384, 32767, 32767, 0, 0, 0),
            pcm16,
        )
    }

    @Test
    fun `ENCODING_PCM_16BIT round-trips accurately through decodePcmBufferToMono and floatMonoToPcm16`() {
        val original = shortArrayOf(Short.MIN_VALUE, -16_384, -1, 0, 1, 16_384, Short.MAX_VALUE)
        val buffer = ByteBuffer.allocate(original.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in original) {
            val _ = buffer.putShort(sample)
        }
        val _ = buffer.flip()

        val monoFloat =
            OggVorbisPcmDecoder.decodePcmBufferToMono(
                buffer = buffer,
                channelCount = 1,
                pcmEncoding = AudioFormat.ENCODING_PCM_16BIT,
            )
        assertNotNull(monoFloat)
        assertArrayEquals(original, AndroidSpatialAudioEngine.floatMonoToPcm16(monoFloat!!))
    }

    @Test
    fun `35-second decoded sample ceiling scales to targetSampleRateHz and resamples to 48 kHz`() {
        assertEquals(
            BinauralHrtfMixer.SAMPLE_RATE_HZ * OggVorbisPcmDecoder.MAX_DECODED_SECONDS,
            OggVorbisPcmDecoder.maxDecodedSamplesForRate(BinauralHrtfMixer.SAMPLE_RATE_HZ),
        )
        assertEquals(
            SpatialAudioFormats.SAMPLE_RATE_HZ * OggVorbisPcmDecoder.MAX_DECODED_SECONDS,
            OggVorbisPcmDecoder.maxDecodedSamplesForRate(SpatialAudioFormats.SAMPLE_RATE_HZ),
        )

        val input24k = FloatArray(100) { i -> i / 100f }
        val resampled48k =
            OggVorbisPcmDecoder.resampleLinear(
                input = input24k,
                srcRateHz = 24_000,
                dstRateHz = SpatialAudioFormats.SAMPLE_RATE_HZ,
            )
        assertEquals(200, resampled48k.size)
        assertEquals(0f, resampled48k[0], 1e-4f)
        assertEquals(0.005f, resampled48k[1], 1e-4f)
        assertEquals(0.5f, resampled48k[100], 1e-3f)
    }
}
