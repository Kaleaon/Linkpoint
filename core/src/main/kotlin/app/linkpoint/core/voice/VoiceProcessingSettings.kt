package app.linkpoint.core.voice

/**
 * Voice-processing settings (design §14 U-62, the "AI noise suppression"
 * half) — the CORE half only: the three-setting model and the
 * per-account file format. No DSP lives in commonMain; the engine
 * applies these where its platform allows (see
 * [VoiceEngine.applyVoiceProcessing]).
 *
 * The model is the official viewer's, pinned from `llwebrtc.cpp:579-612`
 * @ cf586871 (which builds `AudioProcessing::Config` from settings) and
 * the viewer `settings.xml` defaults:
 * - `VoiceEchoCancellation` Boolean, default 1 (on).
 * - `VoiceAutomaticGainControl` Boolean, default 1 (on).
 * - `VoiceNoiseSuppressionLevel` U32, default 4 (= VeryHigh): the scale
 *   is None 0 / Low 1 / Moderate 2 / High 3 / VeryHigh 4.
 *
 * The three surfaces the survey names (sessions 303/334) are NOT one
 * feature, and this file names which is which:
 * - WebRTC software APM (echo canceller / AGC / NS level) — what these
 *   settings drive; the engine's libwebrtc gets them free when it
 *   enables the APM.
 * - Windows Voice Clarity (26.3) — an OS effect, not viewer code: the
 *   viewer engages it by opening communications devices (commit
 *   `71d2d1524`, Jul 20, 2026) and toggling the Deep Noise Suppression
 *   stream effect. That is the U-32 engine half: use Communications
 *   mode + expose the toggle — no DSP to write here.
 * - Apple VoiceProcessingIO + `AVAudioSessionModeVoiceChat` — the
 *   engine half on Apple (output-subtraction black box, no knobs;
 *   iOS 18.2+ `prefersEchoCancelledInput` as the alternative).
 */
data class VoiceProcessingSettings(
    /** Echo cancellation on (viewer `VoiceEchoCancellation`, default 1). */
    val echoCancellation: Boolean = true,
    /** Automatic gain control on (viewer `VoiceAutomaticGainControl`, default 1). */
    val automaticGainControl: Boolean = true,
    /**
     * Noise suppression level, 0..4: None 0 / Low 1 / Moderate 2 /
     * High 3 / VeryHigh 4 (viewer `VoiceNoiseSuppressionLevel`,
     * default 4). Out-of-range values clamp on parse.
     */
    val noiseSuppressionLevel: Int = NS_VERY_HIGH,
) {
    /** Serializes to the shell's per-account file format (D56.5 pattern). */
    fun serialize(): String = buildString {
        appendLine("# linkpoint-voice-processing-settings v1")
        appendLine("echo_cancellation=$echoCancellation")
        appendLine("automatic_gain_control=$automaticGainControl")
        appendLine("noise_suppression_level=$noiseSuppressionLevel")
    }

    companion object {
        const val NS_NONE: Int = 0
        const val NS_LOW: Int = 1
        const val NS_MODERATE: Int = 2
        const val NS_HIGH: Int = 3
        const val NS_VERY_HIGH: Int = 4

        val DEFAULT = VoiceProcessingSettings()

        /**
         * Parses the per-account file format. Tolerant by design:
         * blank lines, `#` comments and unknown keys are ignored; a
         * missing or unparseable value fails safe to its default, and a
         * noise level outside 0..4 clamps into range — a bad file can
         * never silently disable processing.
         */
        fun parse(text: String): VoiceProcessingSettings {
            var echo = DEFAULT.echoCancellation
            var agc = DEFAULT.automaticGainControl
            var ns = DEFAULT.noiseSuppressionLevel
            for (rawLine in text.lines()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf('=')
                if (eq < 0) continue
                val key = line.substring(0, eq).trim()
                val value = line.substring(eq + 1).trim()
                when (key) {
                    "echo_cancellation" -> parseBool(value)?.let { echo = it }
                    "automatic_gain_control" -> parseBool(value)?.let { agc = it }
                    "noise_suppression_level" -> ns = value.toIntOrNull()?.coerceIn(NS_NONE, NS_VERY_HIGH) ?: DEFAULT.noiseSuppressionLevel
                }
            }
            return VoiceProcessingSettings(echo, agc, ns)
        }

        /** "true"/"1" → true, "false"/"0" → false, anything else → null (keep the default). */
        private fun parseBool(value: String): Boolean? = when (value.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }
}
