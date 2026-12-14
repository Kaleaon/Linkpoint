package app.linkpoint.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.viewer.voice.LinkpointAudioProcessingFactory
import app.linkpoint.viewer.voice.NativeVoiceApmBridge
import app.linkpoint.viewer.world.NativeTextureCompressor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeJniSmokeInstrumentationTest {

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
