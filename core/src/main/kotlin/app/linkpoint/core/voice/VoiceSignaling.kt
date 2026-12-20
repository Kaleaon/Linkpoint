package app.linkpoint.core.voice

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.net.Http
import java.util.UUID

/**
 * HTTPS LLSD capability transport for WebRTC voice signaling.
 *
 * SL voice signaling is HTTPS POSTs of XML LLSD to per-region caps — not
 * WebSockets. This class is the only place in the voice stack that
 * touches the wire; it follows the pattern the rest of the core uses
 * (see Caps / ViewerSession.fetchInventoryFolder): an LLSD XML body, the
 * LLSD Accept header, replies parsed with [Llsd]. Payload shapes follow
 * the official viewer's `llvoicewebrtc.cpp` flow.
 */
class VoiceSignaling(private val http: Http) {

    companion object {
        private const val MAX_SIGNALING_RESPONSE_BYTES: Int = 1 * 1024 * 1024

        /** True for HTTP statuses representing transient server, gateway, timeout, or throttling failures. */
        internal fun isTransientHttpStatus(httpCode: Int): Boolean = httpCode >= 500 || httpCode == 408 || httpCode == 429
    }

    /** Structured outcome of a ProvisionVoiceAccountRequest POST, preserving HTTP status classification. */
    sealed interface ProvisionResult {
        data class Success(val answer: ProvisionAnswer) : ProvisionResult

        data class Failure(
            val httpCode: Int?,
            val reason: String,
            val retryable: Boolean,
        ) : ProvisionResult
    }

    /** One POST's outcome: HTTP status plus the parsed LLSD reply, if any. */
    class Reply(val httpCode: Int, val body: Map<String, Any?>?) {
        val successful: Boolean get() = httpCode in 200..299
    }

    suspend fun post(capUrl: String, body: Map<String, Any?>): Reply {
        val r = http.post(
            capUrl,
            Llsd.toXml(body).encodeToByteArray(),
            "application/llsd+xml",
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
            maxResponseBytes = MAX_SIGNALING_RESPONSE_BYTES,
        )
        val parsed = if (r.ok) {
            try {
                Llsd.parseXml(r.body).asLlsdMap()
            } catch (e: Exception) {
                null
            }
        } else {
            null
        }
        return Reply(r.status, parsed)
    }

    // ------------------------------------------------------------------
    // SimulatorFeatures (the gate)
    // ------------------------------------------------------------------

    /**
     * Fetch the region's SimulatorFeatures from its seed capability.
     * Returns the features map, or null when the region does not answer
     * (the gate then stays [VoiceAvailability.Unknown]).
     */
    suspend fun simulatorFeatures(seedUrl: String): Map<String, Any?>? {
        val r = http.post(
            seedUrl,
            Llsd.toXml(listOf("SimulatorFeatures")).encodeToByteArray(),
            "application/llsd+xml",
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
            maxResponseBytes = MAX_SIGNALING_RESPONSE_BYTES,
        )
        if (!r.ok) return null
        val root = try {
            Llsd.parseXml(r.body).asLlsdMap()
        } catch (e: Exception) {
            null
        } ?: return null
        // The seed answers with the features nested under the cap name;
        // some grids answer with the features map at the top level.
        return root["SimulatorFeatures"].asLlsdMap() ?: root
    }

    /** Fetch SimulatorFeatures via GET from a resolved capability URL without re-POSTing seed_capability. */
    suspend fun simulatorFeaturesFromCapUrl(capUrl: String): Map<String, Any?>? {
        val r = http.get(
            capUrl,
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
            maxResponseBytes = MAX_SIGNALING_RESPONSE_BYTES,
        )
        if (!r.ok) return null
        val root = try {
            Llsd.parseXml(r.body).asLlsdMap()
        } catch (e: Exception) {
            null
        } ?: return null
        return root["SimulatorFeatures"].asLlsdMap() ?: root
    }

    // ------------------------------------------------------------------
    // Typed cap operations
    // ------------------------------------------------------------------

    /** POST an empty map to ParcelVoiceInfoRequest. Null on any failure. */
    suspend fun parcelVoiceInfo(capUrl: String): ParcelVoiceInfo? {
        val root = post(capUrl, emptyMap()).body ?: return null
        val creds = root["voice_credentials"].asLlsdMap()
        return ParcelVoiceInfo(
            parcelLocalId = (root["parcel_local_id"] as? Number)?.toInt() ?: 0,
            regionName = root["region_name"]?.toString() ?: "",
            channelUri = creds?.get("channel_uri")?.toString() ?: "",
            channelCredentials = creds?.get("channel_credentials")?.toString() ?: "",
            voiceServerType = creds?.get("voice_server_type")?.toString() ?: "",
        )
    }

    /**
     * POST a provision request (spatial "local" or "multiagent") to
     * ProvisionVoiceAccountRequest and parse the answer, preserving HTTP
     * status outcomes so callers can distinguish transient (5xx, 408, 429)
     * from permanent (4xx client refusal, malformed reply) failures.
     * Transport exceptions propagate directly to the caller.
     */
    suspend fun provisionResult(
        capUrl: String,
        channelFields: Map<String, Any?>,
        offerSdp: String,
    ): ProvisionResult {
        val fields = LinkedHashMap<String, Any?>(channelFields)
        fields["voice_server_type"] = WEBRTC_VOICE_SERVER_TYPE
        fields["jsep"] = mapOf("type" to "offer", "sdp" to offerSdp)
        val reply = post(capUrl, fields)
        if (!reply.successful) {
            return ProvisionResult.Failure(
                httpCode = reply.httpCode,
                reason = "ProvisionVoiceAccountRequest failed (HTTP ${reply.httpCode})",
                retryable = isTransientHttpStatus(reply.httpCode),
            )
        }
        val root = reply.body ?: return ProvisionResult.Failure(
            httpCode = reply.httpCode,
            reason = "ProvisionVoiceAccountRequest returned unparseable reply",
            retryable = false,
        )
        val jsep = root["jsep"].asLlsdMap() ?: return ProvisionResult.Failure(
            httpCode = reply.httpCode,
            reason = "ProvisionVoiceAccountRequest reply missing jsep",
            retryable = false,
        )
        val answerSdp = jsep["sdp"] as? String ?: return ProvisionResult.Failure(
            httpCode = reply.httpCode,
            reason = "ProvisionVoiceAccountRequest reply missing jsep.sdp",
            retryable = false,
        )
        val viewerSession = root["viewer_session"] as? String ?: return ProvisionResult.Failure(
            httpCode = reply.httpCode,
            reason = "ProvisionVoiceAccountRequest reply missing viewer_session",
            retryable = false,
        )
        return ProvisionResult.Success(
            ProvisionAnswer(viewerSession, answerSdp, parseIceServers(root["ice_servers"])),
        )
    }

    /**
     * POST a provision request (spatial "local" or "multiagent") to
     * ProvisionVoiceAccountRequest and parse the answer. The caller
     * builds the channel-specific fields; this adds voice_server_type +
     * jsep. Null on any failure (HTTP error, unparseable reply, missing
     * jsep or viewer_session).
     */
    suspend fun provision(
        capUrl: String,
        channelFields: Map<String, Any?>,
        offerSdp: String,
    ): ProvisionAnswer? = (provisionResult(capUrl, channelFields, offerSdp) as? ProvisionResult.Success)?.answer

    /**
     * POST a moderation action to SpatialVoiceModerationRequest (U-62).
     * The body is exactly the viewer's (`llnearbyvoicemoderation.cpp`
     * @ cf586871): `{operand, agent_id?}` — the `_all` forms omit
     * `agent_id`. Fire-and-forget by design: the viewer only logs
     * success/failure, and the result arrives over the SLData channel
     * as `"m"` frames, so the caller checks [Reply.successful] for the
     * POST itself and nothing more. The caller supplies the cap URL
     * from the right region: the target avatar's region for individual
     * mutes, the moderator's own region for `_all`.
     */
    suspend fun moderate(capUrl: String, operand: VoiceModeration.Operand, agentId: UUID?): Reply {
        val fields = LinkedHashMap<String, Any?>()
        fields["operand"] = operand.wire
        if (agentId != null) fields["agent_id"] = agentId
        return post(capUrl, fields)
    }

    /**
     * POST the session logout. HTTP 404 is benign (the server already
     * reaped the session) and counts as success.
     */
    suspend fun logout(capUrl: String, viewerSession: String): Boolean {
        val reply = post(
            capUrl,
            mapOf(
                "logout" to true,
                "viewer_session" to viewerSession,
                "voice_server_type" to WEBRTC_VOICE_SERVER_TYPE,
            ),
        )
        return reply.successful || reply.httpCode == 404
    }

    /**
     * POST a mid-session SDP re-offer (e.g. ICE restart) to VoiceSignalingRequest
     * and parse the remote SDP answer. Null on any failure (HTTP error, unparseable
     * reply, or missing/blank `jsep.sdp`).
     */
    suspend fun reoffer(
        capUrl: String,
        viewerSession: String,
        offerSdp: String,
    ): String? {
        val fields = LinkedHashMap<String, Any?>()
        fields["viewer_session"] = viewerSession
        fields["voice_server_type"] = WEBRTC_VOICE_SERVER_TYPE
        fields["jsep"] = mapOf("type" to "offer", "sdp" to offerSdp)
        val root = post(capUrl, fields).body ?: return null
        val jsep = root["jsep"].asLlsdMap() ?: return null
        return (jsep["sdp"] as? String)?.takeIf { it.isNotBlank() }
    }

    /**
     * POST one trickle batch to VoiceSignalingRequest. The caller passes
     * EITHER a candidates array OR the completion sentinel — the two keys
     * must never appear in the same request (protocol invariant, enforced
     * here by construction): [candidates] non-null sends the batch form;
     * the sentinel is sent only by passing candidates = null,
     * completed = true. Passing neither sends nothing and returns false.
     */
    suspend fun trickle(
        capUrl: String,
        viewerSession: String,
        candidates: List<VoiceCandidate>?,
        completed: Boolean,
    ): Boolean {
        val fields = LinkedHashMap<String, Any?>()
        fields["viewer_session"] = viewerSession
        fields["voice_server_type"] = WEBRTC_VOICE_SERVER_TYPE
        if (candidates != null) {
            fields["candidates"] = candidates.map { c ->
                mapOf(
                    "candidate" to c.candidate,
                    "sdpMid" to (c.sdpMid ?: ""),
                    "sdpMLineIndex" to c.sdpMLineIndex,
                )
            }
        } else if (completed) {
            fields["candidate"] = mapOf("completed" to true)
        } else {
            return false // neither form requested: nothing legal to send
        }
        return post(capUrl, fields).successful
    }

    private fun parseIceServers(node: Any?): List<IceServerConfig> {
        val array = node.asLlsdList() ?: return emptyList()
        val servers = ArrayList<IceServerConfig>(array.size)
        for (entry in array) {
            val map = entry.asLlsdMap() ?: continue
            val urls = when (val u = map["urls"]) {
                is List<*> -> u.mapNotNull { it as? String }
                is String -> listOf(u)
                else -> emptyList()
            }
            if (urls.isEmpty()) continue
            servers.add(
                IceServerConfig(
                    urls = urls,
                    username = map["username"] as? String,
                    credential = map["credential"] as? String,
                ),
            )
        }
        return servers
    }
}
