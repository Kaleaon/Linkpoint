package app.linkpoint.core.voice

/**
 * Native WebRTC `AudioProcessing::Config` mapping matching Second Life's
 * `llwebrtc.cpp::setAudioConfig` and passed over JNI to `liblinkpoint_voice_apm.so`.
 */
data class VoiceApmConfig(
    val echoCancellerEnabled: Boolean,
    val echoCancellerMobileMode: Boolean = false,
    val gainController1Enabled: Boolean = false,
    val gainController2Enabled: Boolean,
    val gainController2AdaptiveDigital: Boolean,
    val highPassFilterEnabled: Boolean = true,
    val transientSuppressionEnabled: Boolean = true,
    val noiseSuppressionEnabled: Boolean,
    val noiseSuppressionLevel: NoiseSuppressionLevel?,
    val pipelineMultiChannelRender: Boolean = false,
    val pipelineMultiChannelCapture: Boolean = false,
    val sampleRateHz: Int = SAMPLE_RATE_HZ,
    val channels: Int = CHANNELS,
) {
    enum class NoiseSuppressionLevel {
        LOW,
        MODERATE,
        HIGH,
        VERY_HIGH,
    }

    companion object {
        const val SAMPLE_RATE_HZ: Int = 48_000
        const val CHANNELS: Int = 1

        fun fromSettings(settings: VoiceProcessingSettings): VoiceApmConfig {
            val clampedNs = settings.noiseSuppressionLevel.coerceIn(
                VoiceProcessingSettings.NS_NONE,
                VoiceProcessingSettings.NS_VERY_HIGH,
            )
            val mappedLevel = when (clampedNs) {
                VoiceProcessingSettings.NS_NONE -> null
                VoiceProcessingSettings.NS_LOW -> NoiseSuppressionLevel.LOW
                VoiceProcessingSettings.NS_MODERATE -> NoiseSuppressionLevel.MODERATE
                VoiceProcessingSettings.NS_HIGH -> NoiseSuppressionLevel.HIGH
                else -> NoiseSuppressionLevel.VERY_HIGH
            }
            return VoiceApmConfig(
                echoCancellerEnabled = settings.echoCancellation,
                echoCancellerMobileMode = false,
                gainController1Enabled = false,
                gainController2Enabled = settings.automaticGainControl,
                gainController2AdaptiveDigital = settings.automaticGainControl,
                highPassFilterEnabled = true,
                transientSuppressionEnabled = true,
                noiseSuppressionEnabled = mappedLevel != null,
                noiseSuppressionLevel = mappedLevel,
                pipelineMultiChannelRender = false,
                pipelineMultiChannelCapture = false,
                sampleRateHz = SAMPLE_RATE_HZ,
                channels = CHANNELS,
            )
        }
    }
}
