package app.linkpoint.core.voice

import app.linkpoint.core.llsd.asLlsdMap
import java.util.UUID

/*
 * WebRTC voice for Second Life grids: HTTPS LLSD capability signaling in
 * this core, the media engine on the platform side. The full design —
 * flow, gate, app-facing API and the engine boundary — is linkpoint-base
 * docs/VOICE-SIGNALING.md (U-10, landed Nov 28, 2026), ported here
 * Dec 2, 2026 (session 270). Protocol behaviour follows the official
 * viewer (`llvoicewebrtc.cpp`); nothing here speaks Vivox (removed at
 * Joe's direction, Nov 25, 2026).
 *
 * Trunk substitutions (behaviour-preserving on real traffic):
 * `app.linkpoint.base.Uuid` → `java.util.UUID`.
 */

/** The only voice server type this core will ever initialise. */
const val WEBRTC_VOICE_SERVER_TYPE: String = "webrtc"

/** One ICE server, as parsed from a provision answer's `ice_servers`. */
data class IceServerConfig(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
) {
    companion object {
        /**
         * Grid-default STUN servers when provisioning returns no `ice_servers`:
         * Second Life's Agni has three hosts and Aditi has two. Non-Second Life
         * grids (OpenSim, LocalGrid, custom grids) and blank/null keys yield no
         * SL-specific STUN defaults so SL infrastructure never bleeds into other grids.
         */
        fun defaultStunServers(gridKey: String?): List<IceServerConfig> {
            val grid = gridKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
            if (!app.linkpoint.core.net.GridPlatform.isSecondLifeKey(grid)) return emptyList()
            val hosts = if (grid == "agni") 3 else 2
            return (1..hosts).map { IceServerConfig(listOf("stun:stun$it.$grid.secondlife.io:3478")) }
        }
    }
}

/** Result of ParcelVoiceInfoRequest: what voice the current parcel offers. */
data class ParcelVoiceInfo(
    val parcelLocalId: Int,
    val regionName: String,
    /** Empty when parcel voice is disabled — spatial local voice must not join. */
    val channelUri: String,
    val channelCredentials: String,
    /** The parcel's own report of its voice server type; may be empty. */
    val voiceServerType: String,
)

/** Result of a successful ProvisionVoiceAccountRequest offer POST. */
data class ProvisionAnswer(
    val viewerSession: String,
    val answerSdp: String,
    /** Server-provided ICE servers; empty -> grid STUN defaults. Arrives with the answer, so it configures reconnects, not the peer connection that made the offer. */
    val iceServers: List<IceServerConfig>,
)

/** One local ICE candidate, in VoiceSignalingRequest wire shape. */
data class VoiceCandidate(
    val candidate: String,
    val sdpMid: String?,
    val sdpMLineIndex: Int,
)

/** What kind of voice channel a session joins. */
sealed interface VoiceChannelSpec {
    /** Spatial region/parcel voice. Null parcel id = region-wide channel (the parcel is still asked first; it can veto). */
    data class Local(val parcelLocalId: Int? = null) : VoiceChannelSpec

    /** Group / conference / P2P call; channel + credentials come from ChatSessionRequest, which is app/session work above this layer. */
    data class Multiagent(val channel: String, val credentials: String) : VoiceChannelSpec
}

/** Lifecycle of one voice channel session. */
enum class VoiceSessionState { IDLE, CONNECTING, CONNECTED, CLOSING, CLOSED, FAILED }

/**
 * Whether voice may be initialised in the current region, from the
 * SimulatorFeatures `VoiceServerType` gate. Following the official
 * viewer at release 26.5.1 — where Vivox is fully removed and WebRTC is
 * the only voice module — every region selects [WebRtc]: an explicit
 * "webrtc", an empty/absent value (`getVoiceModule` and
 * `handleSimulatorFeaturesReceived` both default empty to WebRTC), and
 * any other value, which has no second stack left to select (the P2P
 * voice-server mismatch likewise defaults to WebRTC). The strict
 * per-parcel check still applies at join time: a parcel whose own
 * ParcelVoiceInfo reports a non-WebRTC server type, or no channel,
 * refuses the join there. [Unavailable] remains for callers that need
 * to force voice off; the features gate no longer produces it.
 */
sealed interface VoiceAvailability {
    /** SimulatorFeatures have not been fetched for this region yet. */
    object Unknown : VoiceAvailability

    /** VoiceServerType == "webrtc": the WebRTC stack may initialise. */
    object WebRtc : VoiceAvailability

    /** Voice is forced off (kept for callers/parcel-level refusals; the features gate no longer produces it). */
    data class Unavailable(val reason: String) : VoiceAvailability

    companion object {
        /**
         * The gate: the official viewer (26.5.1) has exactly one voice
         * module, so any fetched features map selects WebRTC —
         * "webrtc", empty and absent alike, and any legacy value
         * ("vivox") has no stack left to select and defaults to WebRTC
         * the same way the viewer's mismatch path does. Only a region
         * that never answered at all (null) stays [Unknown].
         */
        fun fromFeatures(features: Map<String, Any?>?): VoiceAvailability {
            if (features == null) return Unknown
            return WebRtc
        }
    }
}

/** One participant of the current voice channel, from SLData mixer frames. */
data class VoiceParticipant(
    val agentId: UUID,
    /** UI level in [0,1] on the official viewer's meter curve. */
    val level: Float = 0f,
    val speaking: Boolean = false,
    /** A moderator (or the local user, via the same frame) muted this participant. */
    val muted: Boolean = false,
    /** Last per-participant gain the server reported for this participant, if any. */
    val gain: Int? = null,
)

/** An incoming WebRTC voice call/session invite awaiting user Accept or Reject. */
data class IncomingVoiceCall(
    val callId: String,
    val sessionId: UUID,
    val callerId: UUID? = null,
    val callerName: String = "",
    val sessionName: String = "",
    val channelUri: String = "",
    val channelCredentials: String = "",
    val isGroupCall: Boolean = false,
    val receivedAtMs: Long = System.currentTimeMillis(),
) {
    /** Secondary constructor compatible with [VoiceChannelInfo]-based callers. */
    constructor(
        sessionId: UUID,
        label: String,
        fromAgentId: UUID? = null,
        fromName: String = "",
        channelInfo: VoiceChannelInfo,
        isGroupCall: Boolean = false,
        receivedAtMs: Long = System.currentTimeMillis(),
    ) : this(
        callId = sessionId.toString(),
        sessionId = sessionId,
        callerId = fromAgentId,
        callerName = fromName,
        sessionName = label,
        channelUri = channelInfo.channel,
        channelCredentials = channelInfo.credentials,
        isGroupCall = isGroupCall,
        receivedAtMs = receivedAtMs,
    )

    /** Display label for UI banners and notifications. */
    val label: String
        get() = when {
            isGroupCall && sessionName.isNotBlank() -> sessionName
            sessionName.isNotBlank() -> sessionName
            callerName.isNotBlank() && callerName != "—" -> callerName
            else -> "Voice Call"
        }

    /** Alias for [callerId] used by chat/voice invite banners. */
    val fromAgentId: UUID?
        get() = callerId

    /** Alias for [callerName] used by chat/voice invite banners. */
    val fromName: String
        get() = callerName

    /** Parsed [VoiceChannelInfo] when both [channelUri] and [channelCredentials] are present. */
    val channelInfo: VoiceChannelInfo?
        get() = if (channelUri.isNotBlank() && channelCredentials.isNotBlank()) {
            VoiceChannelInfo(channel = channelUri, credentials = channelCredentials)
        } else {
            null
        }
}

/** Notable voice happenings an app may want to surface; state flows carry the rest. */
sealed interface VoiceEvent {
    /** ICE trickle POST failed; the session stays up (the viewer retries the whole session from its own policy layer). */
    data class TrickleFailed(val message: String) : VoiceEvent

    /** The engine reported an ICE connection failure; the session has been torn down. */
    object IceConnectionFailed : VoiceEvent

    /**
     * A moderator muted / unmuted the LOCAL user on the spatial channel
     * (U-62). The shell maps this onto the viewer's two notifications —
     * `NearbyVoiceMutedByModerator` / `NearbyVoiceUnmutedByModerator` —
     * which the viewer only shows in the proximal channel. The
     * session already cut the microphone on mute; it never re-enables
     * it on unmute — the user presses push-to-talk again, as in the
     * viewer (`setMutedInfo` + `setUserPTTState(false)`).
     */
    data class SelfModeratorMuted(val muted: Boolean) : VoiceEvent

    /** An incoming call invite was not answered before the ring timeout elapsed. */
    data class IncomingCallTimedOut(val call: IncomingVoiceCall) : VoiceEvent

    /** An incoming call invite was explicitly rejected by the local user. */
    data class IncomingCallRejected(val call: IncomingVoiceCall) : VoiceEvent
}

/** Parsed `voice_channel_info` payload from `ChatSessionRequest` or `ChatterBox*` events. */
data class VoiceChannelInfo(
    val channel: String,
    val credentials: String,
) {
    companion object {
        fun parse(raw: Any?): VoiceChannelInfo? {
            val map = raw.asLlsdMap() ?: return null
            val channel = (map["channel"] ?: map["channel_uri"])?.toString()?.trim().orEmpty()
            val credentials = (map["credentials"] ?: map["channel_credentials"])?.toString()?.trim().orEmpty()
            if (channel.isEmpty() || credentials.isEmpty()) return null
            return VoiceChannelInfo(channel = channel, credentials = credentials)
        }
    }
}

/** Metadata for an active or recently joined multiagent voice call so residents can switch channels. */
data class ActiveVoiceCall(
    val sessionId: UUID,
    val label: String,
    val channelInfo: VoiceChannelInfo,
    val isGroupCall: Boolean = false,
)

/** Whether a voice join or signaling failure may succeed on retry or is a permanent refusal. */
enum class VoiceFailureKind {
    TRANSIENT,
    PERMANENT,
}

class VoiceException(
    message: String,
    val kind: VoiceFailureKind = VoiceFailureKind.PERMANENT,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
    val failure: VoiceFailure? = null,
) : Exception(message, cause) {
    /** True when the failure is transient and eligible for bounded recovery retries. */
    val isRetryable: Boolean get() = kind == VoiceFailureKind.TRANSIENT
}
