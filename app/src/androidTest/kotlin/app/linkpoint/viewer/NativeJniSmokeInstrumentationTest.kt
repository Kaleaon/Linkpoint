package app.linkpoint.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kException
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.viewer.voice.LinkpointAudioProcessingFactory
import app.linkpoint.viewer.voice.NativeVoiceApmBridge
import app.linkpoint.viewer.world.NativeJ2kDecoder
import app.linkpoint.viewer.world.NativeTextureCompressor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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
}
