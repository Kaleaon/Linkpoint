package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.MicPcmCaptureBuffer
import app.linkpoint.core.audio.WavPcmParser
import app.linkpoint.viewer.ui.AssetUploadLogic
import app.linkpoint.viewer.ui.MeshConversionStage
import app.linkpoint.viewer.ui.UploadAssetKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Verifies the end-to-end microphone capture -> WAV -> Ogg Vorbis transcode -> Upload Studio
 * sound inspection pipeline, including strict enforcement of Second Life's 30-second sound cap.
 */
class MicVorbisTranscodeTest {

    @Test
    fun micRecordedPcmEnforces30SecondCapAndTranscodesForUpload() = runBlocking {
        val buffer = MicPcmCaptureBuffer()
        // Feed 31 seconds of 440 Hz tone in 1-second chunks; buffer must clamp at exactly 30 seconds.
        val oneSecond = ShortArray(MicPcmCaptureBuffer.DEFAULT_SAMPLE_RATE_HZ) { i ->
            (sin(2.0 * PI * 440.0 * i / MicPcmCaptureBuffer.DEFAULT_SAMPLE_RATE_HZ) * 14_000.0)
                .roundToInt()
                .toShort()
        }
        repeat(31) {
            val _ = buffer.append(oneSecond, oneSecond.size)
        }
        assertTrue(buffer.isFull)
        assertEquals(MicPcmCaptureBuffer.DEFAULT_MAX_SAMPLES, buffer.sampleCount)
        assertEquals(30.0f, buffer.durationSec, 0.001f)

        val wavBytes = buffer.toWavBytes()
        var encodedSamples = 0
        val transcoder = AndroidVorbisAudioTranscoder { monoPcm, sampleRate ->
            assertEquals(WavPcmParser.SL_SAMPLE_RATE_HZ, sampleRate)
            encodedSamples = monoPcm.size
            NativeVorbisEncoder.EncodeResult.Success(
                buildMinimalOggHeader(sampleRate = sampleRate, totalSamples = monoPcm.size.toLong()),
            )
        }

        val transcoded = transcoder.transcodeToVorbis(wavBytes, "mic_recording.wav")
        assertFalse(transcoded.wasAlreadyOgg)
        assertEquals(MicPcmCaptureBuffer.DEFAULT_MAX_SAMPLES, encodedSamples)
        assertEquals(WavPcmParser.SL_SAMPLE_RATE_HZ, transcoded.sampleRateHz)
        assertEquals(1, transcoded.channels)

        val inspection = AssetUploadLogic.inspectSound(wavBytes, "mic_recording.wav", transcoded = transcoded)
        assertTrue("Expected mic recording to be grid-uploadable", inspection.isGridUploadable)
        assertTrue(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = inspection,
                rawBytes = wavBytes,
                parseError = null,
            ),
        )
    }

    private fun buildMinimalOggHeader(
        sampleRate: Int,
        totalSamples: Long,
    ): ByteArray {
        val page = ByteArray(96)
        page[0] = 'O'.code.toByte()
        page[1] = 'g'.code.toByte()
        page[2] = 'g'.code.toByte()
        page[3] = 'S'.code.toByte()
        page[5] = 0x02
        ByteBuffer.wrap(page, 6, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(totalSamples)
        page[26] = 1
        page[27] = 30
        val vorbisOffset = 28
        page[vorbisOffset] = 0x01
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(page, vorbisOffset + 1)
        page[vorbisOffset + 11] = 1
        ByteBuffer.wrap(page, vorbisOffset + 12, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(sampleRate)
        return page
    }
}
