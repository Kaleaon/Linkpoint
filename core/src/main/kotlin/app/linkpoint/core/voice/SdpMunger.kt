package app.linkpoint.core.voice

/**
 * Opus 48 kHz stereo SDP munging for Second Life WebRTC voice.
 *
 * The region voice server mixes 3D-spatialised audio server-side into a
 * stereo 48 kHz Opus stream per listener. A stock WebRTC offer advertises
 * mono capture/playback hints, so the offer's Opus rtpmap/fmtp lines must
 * be rewritten BEFORE setLocalDescription and before the SDP is POSTed to
 * ProvisionVoiceAccountRequest; the official viewer's `llvoicewebrtc.cpp`
 * does the equivalent rewrite. Adapted from the Lumiya tree's Kotlin port
 * (itself a port of react-linkpoint's voice-protocol.ts).
 *
 * Runs once per session establishment on the signaling path — never on
 * an audio path.
 */
object SdpMunger {

    /** Canonical Opus fmtp for SL voice (llvoicewebrtc.cpp). */
    const val SL_OPUS_FMTP: String =
        "minptime=10;useinbandfec=1;stereo=1;sprop-stereo=1;" +
            "maxplaybackrate=48000;sprop-maxplaybackrate=48000;sprop-maxcapturerate=48000"

    private val OPUS_RTPMAP = Regex("""^a=rtpmap:(\d+)\s+opus/48000(?:/\d+)?""", RegexOption.IGNORE_CASE)

    fun mungeSecondLifeOpusSdp(sdp: String): String {
        val lines = sdp.split(Regex("\r?\n"))
        val out = ArrayList<String>(lines.size + 1)
        var inAudio = false
        var opusPt: String? = null
        var wroteFmtp = false

        for (line in lines) {
            if (line.startsWith("m=audio ")) {
                inAudio = true
                opusPt = null
                wroteFmtp = false
                out.add(line)
                continue
            }
            if (inAudio && line.startsWith("m=")) {
                if (opusPt != null && !wroteFmtp) {
                    out.add("a=fmtp:$opusPt $SL_OPUS_FMTP")
                }
                inAudio = false
                out.add(line)
                continue
            }
            if (inAudio) {
                val rtpmap = OPUS_RTPMAP.find(line)
                if (rtpmap != null) {
                    opusPt = rtpmap.groupValues[1]
                    out.add("a=rtpmap:$opusPt opus/48000/2")
                    continue
                }
                val pt = opusPt
                if (pt != null && line.startsWith("a=fmtp:$pt ")) {
                    out.add("a=fmtp:$pt $SL_OPUS_FMTP")
                    wroteFmtp = true
                    continue
                }
            }
            out.add(line)
        }
        if (inAudio && opusPt != null && !wroteFmtp) {
            out.add("a=fmtp:$opusPt $SL_OPUS_FMTP")
        }
        return out.joinToString("\r\n")
    }
}
