package app.linkpoint.core.voice

import org.junit.Assert.*
import org.junit.Test

/**
 * The U-62 settings → native APM Config mapping (design §14 U-32,
 * session 272): the viewer mapping from `llwebrtc.cpp setAudioConfig`
 * @ cf58687, re-captured @ `a0d172be` — pure, no engine, no network.
 */
class VoiceApmConfigTest {

    @Test fun defaultsMapToViewerInitialConfig() {
        val plan = VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT)
        // The viewer defaults (settings.xml): echo on, AGC on, NS VeryHigh.
        assertTrue(plan.echoCancellerEnabled)
        assertTrue(plan.gainController2Enabled)
        assertTrue(plan.noiseSuppressionEnabled)
        assertEquals(VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH, plan.noiseSuppressionLevel)
        // The viewer initial Config: AGC1 off, adaptive_digital on,
        // high-pass + transient on, multi-channel pipeline, 48 kHz stereo.
        assertFalse(plan.echoCancellerMobileMode)
        assertFalse(plan.gainController1Enabled)
        assertTrue(plan.gainController2AdaptiveDigital)
        assertTrue(plan.highPassFilterEnabled)
        assertTrue(plan.transientSuppressionEnabled)
        assertTrue(plan.pipelineMultiChannelRender)
        assertTrue(plan.pipelineMultiChannelCapture)
        assertEquals(48000, plan.sampleRateHz)
        assertEquals(2, plan.channels)
    }

    @Test fun echoOffDisablesEchoCancellerOnly() {
        val plan = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(echoCancellation = false))
        assertFalse(plan.echoCancellerEnabled)
        assertTrue(plan.gainController2Enabled)
        assertTrue(plan.noiseSuppressionEnabled)
        assertEquals(VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH, plan.noiseSuppressionLevel)
    }

    @Test fun agcOffDisablesGainController2Only() {
        val plan = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(automaticGainControl = false))
        assertFalse(plan.gainController2Enabled)
        assertTrue(plan.echoCancellerEnabled)
        assertTrue(plan.noiseSuppressionEnabled)
        // AGC1 stays off even when AGC2 is off — the viewer never enables it.
        assertFalse(plan.gainController1Enabled)
    }

    @Test fun noiseNoneDisablesSuppressionWithNoLevel() {
        val plan = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE))
        assertFalse(plan.noiseSuppressionEnabled)
        assertNull(plan.noiseSuppressionLevel)
        assertTrue(plan.echoCancellerEnabled)
        assertTrue(plan.gainController2Enabled)
    }

    @Test fun noiseLevelsMapToNativeLevels() {
        val expected = mapOf(
            VoiceProcessingSettings.NS_LOW to VoiceApmConfig.NoiseSuppressionLevel.LOW,
            VoiceProcessingSettings.NS_MODERATE to VoiceApmConfig.NoiseSuppressionLevel.MODERATE,
            VoiceProcessingSettings.NS_HIGH to VoiceApmConfig.NoiseSuppressionLevel.HIGH,
            VoiceProcessingSettings.NS_VERY_HIGH to VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH,
        )
        for ((level, native) in expected) {
            val plan = VoiceApmConfig.fromSettings(
                VoiceProcessingSettings(noiseSuppressionLevel = level))
            assertTrue(plan.noiseSuppressionEnabled)
            assertEquals("level $level", native, plan.noiseSuppressionLevel)
        }
    }

    @Test fun allOffStillKeepsViewerInvariants() {
        val plan = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(
                echoCancellation = false,
                automaticGainControl = false,
                noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE))
        assertFalse(plan.echoCancellerEnabled)
        assertFalse(plan.gainController2Enabled)
        assertFalse(plan.noiseSuppressionEnabled)
        assertNull(plan.noiseSuppressionLevel)
        // Invariants hold regardless of the settings: AGC1 never on,
        // mobile mode never on, high-pass + transient always on,
        // pipeline always multi-channel, always 48 kHz stereo.
        assertFalse(plan.echoCancellerMobileMode)
        assertFalse(plan.gainController1Enabled)
        assertTrue(plan.gainController2AdaptiveDigital)
        assertTrue(plan.highPassFilterEnabled)
        assertTrue(plan.transientSuppressionEnabled)
        assertTrue(plan.pipelineMultiChannelRender)
        assertTrue(plan.pipelineMultiChannelCapture)
        assertEquals(VoiceApmConfig.SAMPLE_RATE_HZ, plan.sampleRateHz)
        assertEquals(VoiceApmConfig.CHANNELS, plan.channels)
    }

    @Test fun outOfRangeLevelCoercesInsteadOfCrashing() {
        val high = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(noiseSuppressionLevel = 99))
        assertTrue(high.noiseSuppressionEnabled)
        assertEquals(VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH, high.noiseSuppressionLevel)
        val low = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(noiseSuppressionLevel = -3))
        assertFalse(low.noiseSuppressionEnabled)
        assertNull(low.noiseSuppressionLevel)
    }

    @Test fun fileRoundTripPreservesThePlan() {
        val settings = VoiceProcessingSettings(
            echoCancellation = false,
            automaticGainControl = true,
            noiseSuppressionLevel = VoiceProcessingSettings.NS_HIGH)
        val parsed = VoiceProcessingSettings.parse(settings.serialize())
        val plan = VoiceApmConfig.fromSettings(parsed)
        assertFalse(plan.echoCancellerEnabled)
        assertTrue(plan.gainController2Enabled)
        assertTrue(plan.noiseSuppressionEnabled)
        assertEquals(VoiceApmConfig.NoiseSuppressionLevel.HIGH, plan.noiseSuppressionLevel)
    }
}
