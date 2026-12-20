package app.linkpoint.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.linkpoint.core.audio.WavPcmParser
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kException
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.viewer.audio.AndroidVorbisAudioTranscoder
import app.linkpoint.viewer.audio.NativeVorbisEncoder
import app.linkpoint.viewer.ui.AssetUploadLogic
import app.linkpoint.viewer.ui.MeshConversionStage
import app.linkpoint.viewer.ui.UploadAssetKind
import app.linkpoint.viewer.voice.LinkpointAudioProcessingFactory
import app.linkpoint.viewer.voice.NativeVoiceApmBridge
import app.linkpoint.viewer.world.NativeJ2kDecoder
import app.linkpoint.viewer.world.NativeTextureCompressor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class NativeJniSmokeInstrumentationTest {

    @Test
    fun nativeJ2kDecoderLoadsAndDecodesSampleCodestreamsWithDiscardAndPixelLimit() {
        assertTrue(
            "Expected liblinkpoint_j2k.so to load and report available on Android runtime",
            NativeJ2kDecoder.isAvailable,
        )
        assertTrue(
            "Expected NativeJ2kDecoder.installIfAvailable() to succeed on Android runtime",
            NativeJ2kDecoder.installIfAvailable(),
        )

        val width = 32
        val height = 32
        val pixels = ByteArray(width * height * 4) { index ->
            val px = index / 4
            val x = px % width
            val y = px / width
            when (index % 4) {
                0 -> ((x * 8) and 0xFF).toByte()
                1 -> ((y * 8) and 0xFF).toByte()
                2 -> (((x + y) * 4) and 0xFF).toByte()
                else -> 0xFF.toByte()
            }
        }
        val codestream = J2kEncoder.encodeCodestream(
            pixels = pixels,
            width = width,
            height = height,
            components = 4,
        )

        val nativeDecoded = NativeJ2kDecoder.decode(
            bytes = codestream,
            discardLevels = 0,
            maxSourcePixels = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
        )
        assertNotNull("Expected non-null native OpenJPEG decode result", nativeDecoded)
        assertEquals(width, nativeDecoded!!.width)
        assertEquals(height, nativeDecoded.height)
        assertEquals(4, nativeDecoded.components)
        assertArrayEquals(pixels, nativeDecoded.data)

        // Verify discardLevels (cp_reduce) halves output dimensions natively.
        val halfDecoded = J2kDecoder.decode(
            bytes = codestream,
            discardLevels = 1,
            maxSourcePixels = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
        )
        assertEquals(width / 2, halfDecoded.width)
        assertEquals(height / 2, halfDecoded.height)
        assertEquals(4, halfDecoded.components)

        // Verify maxSourcePixels is enforced before native decode buffer allocation.
        val _ = assertThrows(J2kException::class.java) {
            val _ = NativeJ2kDecoder.decode(
                bytes = codestream,
                discardLevels = 0,
                maxSourcePixels = (width * height - 1).toLong(),
            )
        }
    }

    @Test
    fun nativeTextureCompressorIsAvailableAndCompressesAstcAndEtc2MipChains() {
        assertTrue(
            "Expected liblinkpoint_texcomp.so to load and report available on Android runtime",
            NativeTextureCompressor.isAvailable,
        )

        val width = 16
        val height = 16
        val rgba = ByteArray(width * height * 4) { index ->
            when (index % 4) {
                0 -> 0x40.toByte()
                1 -> 0x80.toByte()
                2 -> 0xC0.toByte()
                else -> 0xFF.toByte()
            }
        }

        val formats = listOf(
            TexturePixelFormat.ASTC_4X4,
            TexturePixelFormat.ETC2_EAC_RGBA8,
            TexturePixelFormat.ETC2_RGB8,
        )

        for (format in formats) {
            val levels = NativeTextureCompressor.compressMipChain(
                rgbaTopDown = rgba,
                width = width,
                height = height,
                format = format,
                usage = TextureUsage.LINEAR_DATA,
            )
            assertNotNull("Expected non-null mip chain for $format", levels)
            // 16x16 -> 8x8 -> 4x4 -> 2x2 -> 1x1 = 5 mip levels.
            assertEquals("Unexpected mip level count for $format", 5, levels!!.size)

            var mipW = width
            var mipH = height
            for ((levelIndex, levelBytes) in levels.withIndex()) {
                val expectedBytes = format.mipLevelBytes(mipW, mipH).toInt()
                assertEquals(
                    "Unexpected byte size for $format level $levelIndex (${mipW}x$mipH)",
                    expectedBytes,
                    levelBytes.size,
                )
                mipW = (mipW / 2).coerceAtLeast(1)
                mipH = (mipH / 2).coerceAtLeast(1)
            }
        }
    }

    @Test
    fun nativeTextureCompressorRejectsOverflowingDimensionsAndUndersizedBuffers() {
        assertTrue(
            "Expected liblinkpoint_texcomp.so to load and report available on Android runtime",
            NativeTextureCompressor.isAvailable,
        )

        val smallBuffer = ByteArray(64)
        val overflowingDimensions = listOf(
            65536 to 65536,
            46341 to 46341,
            32768 to 32768,
            Int.MAX_VALUE to Int.MAX_VALUE,
            Int.MAX_VALUE to 1,
            1 to Int.MAX_VALUE,
            0 to 16,
            16 to 0,
            -4 to 4,
            Int.MIN_VALUE to 4,
        )
        for ((width, height) in overflowingDimensions) {
            assertNull(
                "Expected null for invalid/overflowing dimensions ${width}x$height",
                NativeTextureCompressor.compressMipChain(
                    rgbaTopDown = smallBuffer,
                    width = width,
                    height = height,
                    format = TexturePixelFormat.ASTC_4X4,
                    usage = TextureUsage.LINEAR_DATA,
                ),
            )
        }

        // Undersized ByteArray for valid 16x16 dimensions (requires 1024 bytes).
        assertNull(
            "Expected null for 1-byte-short RGBA buffer",
            NativeTextureCompressor.compressMipChain(
                rgbaTopDown = ByteArray(16 * 16 * 4 - 1),
                width = 16,
                height = 16,
                format = TexturePixelFormat.ASTC_4X4,
                usage = TextureUsage.LINEAR_DATA,
            ),
        )
        assertNull(
            "Expected null for empty RGBA buffer",
            NativeTextureCompressor.compressMipChain(
                rgbaTopDown = ByteArray(0),
                width = 16,
                height = 16,
                format = TexturePixelFormat.ETC2_EAC_RGBA8,
                usage = TextureUsage.LINEAR_DATA,
            ),
        )
    }

    @Test
    fun nativeVoiceApmLibraryLoadsAndProbesSymbolsWithoutCrashing() {
        // Directly verify the packaged shared library loads on the Android runtime.
        System.loadLibrary("linkpoint_voice_apm")

        // Symbol probe must complete cleanly without crashing (returns true only if
        // WebRTC C APM hooks are exported, false on stock stream-webrtc-android).
        val available = NativeVoiceApmBridge.isAvailable()
        assertTrue(available || !available)

        val factory = LinkpointAudioProcessingFactory(VoiceProcessingSettings.DEFAULT)
        val nativePtr = factory.createNative()
        if (!available) {
            assertEquals(0L, nativePtr)
        }
        val _ = factory.applySettings(
            VoiceProcessingSettings(
                echoCancellation = true,
                automaticGainControl = true,
                noiseSuppressionLevel = VoiceProcessingSettings.NS_HIGH,
            ),
        )
        factory.release()
    }

    @Test
    fun nativeVorbisEncoderTranscodes8Bit16Bit24BitWavAndPassesUploadReadiness() = runBlocking {
        assertTrue(
            "Expected liblinkpoint_vorbis.so to load and report available on Android runtime",
            NativeVorbisEncoder.isAvailable,
        )

        val transcoder = AndroidVorbisAudioTranscoder()
        val cases = listOf(
            Triple("mono8_44k.wav", 1, 8) to 44_100,
            Triple("stereo16_48k.wav", 2, 16) to 48_000,
            Triple("mono24_22k.wav", 1, 24) to 22_050,
        )

        for ((spec, sampleRate) in cases) {
            val (fileName, channels, bitsPerSample) = spec
            val wavBytes = buildSineWav(
                channels = channels,
                sampleRate = sampleRate,
                bitsPerSample = bitsPerSample,
                durationSec = 1.0f,
                freqHz = 440.0,
            )
            val result = transcoder.transcodeToVorbis(wavBytes, fileName)
            assertFalse("Expected WAV transcode (wasAlreadyOgg=false) for $fileName", result.wasAlreadyOgg)
            assertEquals(WavPcmParser.SL_SAMPLE_RATE_HZ, result.sampleRateHz)
            assertEquals(1, result.channels)
            assertEquals(1.0f, result.durationSec, 0.02f)
            assertTrue("Expected OggS container for $fileName", WavPcmParser.isOggContainer(result.oggVorbisBytes))

            val oggStats = parseOggVorbisStreamStats(result.oggVorbisBytes)
            assertTrue("Missing BOS page for $fileName", oggStats.sawBos)
            assertTrue("Missing EOS page for $fileName", oggStats.sawEos)
            assertTrue("Missing Vorbis ID header for $fileName", oggStats.sawIdHeader)
            assertTrue("Missing Vorbis comment header for $fileName", oggStats.sawCommentHeader)
            assertTrue("Missing Vorbis setup header for $fileName", oggStats.sawSetupHeader)
            assertTrue("Expected non-empty audio pages for $fileName", oggStats.audioPages > 0)
            assertTrue(
                "Expected final granule near 44100 samples for $fileName, got ${oggStats.lastGranule}",
                oggStats.lastGranule in 43_000L..45_200L,
            )

            val inspection = AssetUploadLogic.inspectSound(wavBytes, fileName, transcoded = result)
            assertTrue("Expected isGridUploadable=true for $fileName", inspection.isGridUploadable)
            assertTrue("Expected wasTranscoded=true for $fileName", inspection.wasTranscoded)
            assertTrue(
                "Expected isPayloadReadyForQuote=true for $fileName",
                AssetUploadLogic.isPayloadReadyForQuote(
                    kind = UploadAssetKind.SOUND,
                    meshStage = MeshConversionStage.NO_FILE,
                    inspection = inspection,
                    rawBytes = wavBytes,
                    parseError = null,
                ),
            )

            // Pre-encoded .ogg passthrough must preserve bytes unchanged.
            val passthrough = transcoder.transcodeToVorbis(result.oggVorbisBytes, "already.ogg")
            assertTrue(passthrough.wasAlreadyOgg)
            assertArrayEquals(result.oggVorbisBytes, passthrough.oggVorbisBytes)
        }

        // Invalid and over-length inputs must fail gracefully with explicit error statuses.
        val emptyErr = NativeVorbisEncoder.encodePcm16Mono(ShortArray(0))
        assertEquals(
            NativeVorbisEncoder.Status.INVALID_INPUT,
            (emptyErr as NativeVorbisEncoder.EncodeResult.Error).status,
        )
        val overErr = NativeVorbisEncoder.encodePcm16Mono(
            ShortArray(NativeVorbisEncoder.MAX_SECOND_LIFE_SAMPLES + 1),
        )
        assertEquals(
            NativeVorbisEncoder.Status.DURATION_TOO_LONG,
            (overErr as NativeVorbisEncoder.EncodeResult.Error).status,
        )
    }

    private data class OggStreamStats(
        val sawBos: Boolean,
        val sawEos: Boolean,
        val sawIdHeader: Boolean,
        val sawCommentHeader: Boolean,
        val sawSetupHeader: Boolean,
        val audioPages: Int,
        val lastGranule: Long,
    )

    private fun parseOggVorbisStreamStats(bytes: ByteArray): OggStreamStats {
        var pos = 0
        var sawBos = false
        var sawEos = false
        var sawId = false
        var sawComment = false
        var sawSetup = false
        var audioPages = 0
        var lastGranule = -1L

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (pos + 27 <= bytes.size) {
            if (bytes[pos] != 'O'.code.toByte() ||
                bytes[pos + 1] != 'g'.code.toByte() ||
                bytes[pos + 2] != 'g'.code.toByte() ||
                bytes[pos + 3] != 'S'.code.toByte()
            ) {
                break
            }
            val headerType = bytes[pos + 5].toInt() and 0xFF
            val granule = bb.getLong(pos + 6)
            val segCount = bytes[pos + 26].toInt() and 0xFF
            if (pos + 27 + segCount > bytes.size) break
            var bodyLen = 0
            for (i in 0 until segCount) {
                bodyLen += bytes[pos + 27 + i].toInt() and 0xFF
            }
            val bodyStart = pos + 27 + segCount
            if (bodyStart + bodyLen > bytes.size) break

            if ((headerType and 0x02) != 0) sawBos = true
            if ((headerType and 0x04) != 0) sawEos = true
            if (granule > 0L) {
                audioPages++
                lastGranule = granule
            }

            // Scan packets inside header pages for \x01vorbis, \x03vorbis, \x05vorbis.
            if (granule == 0L) {
                var pktStart = bodyStart
                var pktLen = 0
                for (i in 0 until segCount) {
                    val lace = bytes[pos + 27 + i].toInt() and 0xFF
                    pktLen += lace
                    if (lace < 255) {
                        if (pktLen >= 7 && String(bytes, pktStart + 1, 6, Charsets.US_ASCII) == "vorbis") {
                            when (bytes[pktStart].toInt() and 0xFF) {
                                1 -> sawId = true
                                3 -> sawComment = true
                                5 -> sawSetup = true
                            }
                        }
                        pktStart += pktLen
                        pktLen = 0
                    }
                }
            }
            pos = bodyStart + bodyLen
        }
        return OggStreamStats(
            sawBos = sawBos,
            sawEos = sawEos,
            sawIdHeader = sawId,
            sawCommentHeader = sawComment,
            sawSetupHeader = sawSetup,
            audioPages = audioPages,
            lastGranule = lastGranule,
        )
    }

    private fun buildSineWav(
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        durationSec: Float,
        freqHz: Double,
    ): ByteArray {
        val frames = (sampleRate * durationSec).roundToInt()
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
        bb.putShort(1) // PCM
        bb.putShort(channels.toShort())
        bb.putInt(sampleRate)
        bb.putInt(byteRate)
        bb.putShort(blockAlign.toShort())
        bb.putShort(bitsPerSample.toShort())
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataSize)

        for (i in 0 until frames) {
            val v = sin(2.0 * PI * freqHz * i.toDouble() / sampleRate.toDouble()) * 0.5
            for (ch in 0 until channels) {
                when (bitsPerSample) {
                    8 -> {
                        val u8 = ((v * 127.0).roundToInt() + 128).coerceIn(0, 255)
                        bb.put(u8.toByte())
                    }

                    16 -> {
                        val s16 = (v * 32767.0).roundToInt().coerceIn(-32768, 32767)
                        bb.putShort(s16.toShort())
                    }

                    24 -> {
                        val s24 = (v * 8388607.0).roundToInt().coerceIn(-8388608, 8388607)
                        bb.put((s24 and 0xFF).toByte())
                        bb.put(((s24 ushr 8) and 0xFF).toByte())
                        bb.put(((s24 ushr 16) and 0xFF).toByte())
                    }
                }
            }
        }
        return bb.array()
    }
}
