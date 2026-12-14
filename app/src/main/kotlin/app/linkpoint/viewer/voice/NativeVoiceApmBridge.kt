package app.linkpoint.viewer.voice

import app.linkpoint.core.voice.VoiceApmConfig
import app.linkpoint.core.voice.VoiceProcessingSettings
import org.webrtc.AudioProcessingFactory

/**
 * Thin JNI bridge to `liblinkpoint_voice_apm.so` for applying [VoiceApmConfig]
 * (including all five Second Life noise suppression levels) to native
 * `webrtc::AudioProcessing::Config`.
 *
 * When the packaged `stream-webrtc-android` binary hides or mismatches native
 * C++ symbols (or on JVM unit tests where the `.so` is absent), [isAvailable]
 * returns `false` and [AndroidWebRtcVoiceEngine] falls back cleanly to
 * `MediaConstraints` capture.
 */
object NativeVoiceApmBridge {

    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("linkpoint_voice_apm")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = libraryLoaded && runCatching { nativeIsAvailable() }.getOrDefault(false)

    fun createAndConfigure(config: VoiceApmConfig): Long {
        if (!libraryLoaded) return 0L
        return runCatching {
            nativeCreateAndConfigure(
                echoCancellerEnabled = config.echoCancellerEnabled,
                echoCancellerMobileMode = config.echoCancellerMobileMode,
                gainController1Enabled = config.gainController1Enabled,
                gainController2Enabled = config.gainController2Enabled,
                gainController2AdaptiveDigital = config.gainController2AdaptiveDigital,
                highPassFilterEnabled = config.highPassFilterEnabled,
                transientSuppressionEnabled = config.transientSuppressionEnabled,
                noiseSuppressionEnabled = config.noiseSuppressionEnabled,
                noiseSuppressionLevel = encodeNoiseLevel(config.noiseSuppressionLevel),
                pipelineMultiChannelRender = config.pipelineMultiChannelRender,
                pipelineMultiChannelCapture = config.pipelineMultiChannelCapture,
                sampleRateHz = config.sampleRateHz,
                channels = config.channels,
            )
        }.getOrDefault(0L)
    }

    fun applyConfig(apmPtr: Long, config: VoiceApmConfig): Boolean {
        if (!libraryLoaded || apmPtr == 0L) return false
        return runCatching {
            nativeApplyConfig(
                apmPtr = apmPtr,
                echoCancellerEnabled = config.echoCancellerEnabled,
                echoCancellerMobileMode = config.echoCancellerMobileMode,
                gainController1Enabled = config.gainController1Enabled,
                gainController2Enabled = config.gainController2Enabled,
                gainController2AdaptiveDigital = config.gainController2AdaptiveDigital,
                highPassFilterEnabled = config.highPassFilterEnabled,
                transientSuppressionEnabled = config.transientSuppressionEnabled,
                noiseSuppressionEnabled = config.noiseSuppressionEnabled,
                noiseSuppressionLevel = encodeNoiseLevel(config.noiseSuppressionLevel),
                pipelineMultiChannelRender = config.pipelineMultiChannelRender,
                pipelineMultiChannelCapture = config.pipelineMultiChannelCapture,
                sampleRateHz = config.sampleRateHz,
                channels = config.channels,
            )
        }.getOrDefault(false)
    }

    internal fun encodeNoiseLevel(level: VoiceApmConfig.NoiseSuppressionLevel?): Int = when (level) {
        null -> -1
        VoiceApmConfig.NoiseSuppressionLevel.LOW -> 0
        VoiceApmConfig.NoiseSuppressionLevel.MODERATE -> 1
        VoiceApmConfig.NoiseSuppressionLevel.HIGH -> 2
        VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH -> 3
    }

    private external fun nativeIsAvailable(): Boolean

    private external fun nativeCreateAndConfigure(
        echoCancellerEnabled: Boolean,
        echoCancellerMobileMode: Boolean,
        gainController1Enabled: Boolean,
        gainController2Enabled: Boolean,
        gainController2AdaptiveDigital: Boolean,
        highPassFilterEnabled: Boolean,
        transientSuppressionEnabled: Boolean,
        noiseSuppressionEnabled: Boolean,
        noiseSuppressionLevel: Int,
        pipelineMultiChannelRender: Boolean,
        pipelineMultiChannelCapture: Boolean,
        sampleRateHz: Int,
        channels: Int,
    ): Long

    private external fun nativeApplyConfig(
        apmPtr: Long,
        echoCancellerEnabled: Boolean,
        echoCancellerMobileMode: Boolean,
        gainController1Enabled: Boolean,
        gainController2Enabled: Boolean,
        gainController2AdaptiveDigital: Boolean,
        highPassFilterEnabled: Boolean,
        transientSuppressionEnabled: Boolean,
        noiseSuppressionEnabled: Boolean,
        noiseSuppressionLevel: Int,
        pipelineMultiChannelRender: Boolean,
        pipelineMultiChannelCapture: Boolean,
        sampleRateHz: Int,
        channels: Int,
    ): Boolean
}

/**
 * Custom [AudioProcessingFactory] backed by [NativeVoiceApmBridge] that applies
 * [VoiceApmConfig.fromSettings] at factory creation and mutates the live native
 * `AudioProcessing` instance when settings change mid-call.
 */
class LinkpointAudioProcessingFactory(
    initialSettings: VoiceProcessingSettings,
) : AudioProcessingFactory {

    @Volatile
    private var currentConfig: VoiceApmConfig = VoiceApmConfig.fromSettings(initialSettings)

    @Volatile
    private var apmPtr: Long = 0L

    val isNativeActive: Boolean
        get() = apmPtr != 0L

    override fun createNative(): Long {
        val ptr = NativeVoiceApmBridge.createAndConfigure(currentConfig)
        apmPtr = ptr
        return ptr
    }

    fun applySettings(settings: VoiceProcessingSettings): Boolean {
        val config = VoiceApmConfig.fromSettings(settings)
        currentConfig = config
        val ptr = apmPtr
        if (ptr == 0L) return false
        return NativeVoiceApmBridge.applyConfig(ptr, config)
    }

    fun release() {
        apmPtr = 0L
    }
}
