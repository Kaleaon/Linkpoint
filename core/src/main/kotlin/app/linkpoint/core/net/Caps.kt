package app.linkpoint.core.net

import app.linkpoint.core.diagnostics.BugReportSanitizer
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

/**
 * A failure retrying the same request cannot fix (e.g. the endpoint is gone).
 * [ErrorRecoveryManager] stops after the first attempt for these and does not
 * raise its active-error / bug-report path: a known grid condition is not a crash.
 */
open class PermanentFailureException(message: String) : java.io.IOException(message)

/**
 * The simulator answered 404/410 for a capability URL: that capability set no
 * longer exists server-side (region restart, agent re-established elsewhere, or
 * a duplicate login revoked it). Retrying the same dead URL can never succeed;
 * only a fresh seed (re-login / new region entry) or the sim re-creating the
 * caps at the same seed can restore them.
 */
class CapabilityGoneException(val status: Int, what: String) : PermanentFailureException("$what answered HTTP $status (capability gone)")

/** Capabilities: HTTP endpoints a simulator hands out through its seed capability. */
object Caps {
    const val CAP_PERSISTENT_CHAT_CONVERSATIONS: String = "PersistentChatConversationsRequest"
    const val CAP_PERSISTENT_CHAT_HISTORY: String = "PersistentChatHistoryRequest"

    val WANTED = listOf(
        "EventQueueGet",
        "GetTexture",
        "ViewerAsset",
        "GetMesh",
        "GetMesh2",
        "FetchInventory2",
        "FetchInventoryDescendents2",
        "FetchLib2",
        "FetchLibDescendents2",
        "InventoryAPIv3",
        "ExtEnvironment",
        "ParcelVoiceInfoRequest",
        "ProvisionVoiceAccountRequest",
        "VoiceSignalingRequest",
        "SpatialVoiceModerationRequest",
        "RenderMaterials",
        "ModifyMaterialParams",
        "ObjectMedia",
        "ObjectMediaNavigate",
        "NewFileAgentInventory",
        "MeshUploadFlag",
        "UpdateScriptTask",
        "UpdateScriptAgent",
        "UpdateNotecardTaskInventory",
        "UpdateNotecardAgentInventory",
        "UpdateGestureAgentInventory",
        "ChatSessionRequest",
        CAP_PERSISTENT_CHAT_CONVERSATIONS,
        CAP_PERSISTENT_CHAT_HISTORY,
        "ReadOfflineMsgs",
        "SimulatorFeatures",
        "AgentPreferences",
        "UpdateAgentInformation",
        "GetDisplayNames",
        "SetDisplayName",
        "UpdateAvatarAppearance",
        "FetchInventory2",
        "MapLayer",
        "ServerReleaseNotes",
        "UploadBakedTexture",
        "SendUserReportWithScreenshot",
        "GroupBanList",
        "GetObjectPhysicsData",
        "GetObjectCost",
        "AttachmentResources",
        "LandResources",
        "ParcelPropertiesUpdate",
        "RemoteParcelRequest",
        "UpdateAgentExperiences",
        "GetExperienceInfo",
        "AgentExperiences",
        "RegionExperiences",
        "FindExperienceByName",
        "EstateChangeInfo",
    )

    private val LOCAL_WANTED = listOf(
        "EventQueueGet",
        "GetTexture",
        "ViewerAsset",
        "GetMesh",
        "GetMesh2",
        "FetchInventoryDescendents2",
        "FetchInventory2",
        "FetchLibDescendents2",
        "FetchLib2",
        "SimulatorFeatures",
    )

    private val OPENSIM_EXCLUDED = setOf(
        "InventoryAPIv3",
        "VoiceSignalingRequest",
        "SpatialVoiceModerationRequest",
        "UpdateAgentExperiences",
        "GetExperienceInfo",
        "AgentExperiences",
        "RegionExperiences",
        "FindExperienceByName",
        CAP_PERSISTENT_CHAT_CONVERSATIONS,
        CAP_PERSISTENT_CHAT_HISTORY,
    )

    /**
     * Platform-separated capability request list so LocalGrid and OpenSim grids do not receive
     * Second Life-only capability requests unnecessarily while preserving [WANTED] as the full default.
     */
    fun wantedFor(platform: GridPlatform): List<String> = when (platform) {
        GridPlatform.LOCAL -> LOCAL_WANTED
        GridPlatform.OPENSIM -> WANTED.filterNot { it in OPENSIM_EXCLUDED }
        GridPlatform.SECOND_LIFE, GridPlatform.UNKNOWN -> WANTED
    }

    data class SeedResult(
        val caps: Map<String, String>,
        val simulatorFeatures: Map<String, Any?>? = null,
    )

    // Small fixed-shape capability replies (SetDisplayName, SimulatorFeatures,
    // GetDisplayNames, legacy material) stay tightly capped.
    const val MAX_CAPABILITY_RESPONSE_BYTES: Int = 1 * 1024 * 1024

    // The seed reply embeds the full capability map plus inline
    // SimulatorFeatures, and an EventQueueGet batch scales with queued
    // activity; neither is a small fixed-shape document, and capping either
    // at 1 MiB can break connect/session outright. Still bounded.
    const val MAX_SEED_RESPONSE_BYTES: Int = 8 * 1024 * 1024
    const val MAX_EVENT_QUEUE_RESPONSE_BYTES: Int = 8 * 1024 * 1024

    private fun normalizeHost(host: String): String = host.trim().removeSurrounding("[", "]").lowercase()

    suspend fun fetchWithFeatures(
        http: Http,
        seedUrl: String,
        names: List<String> = WANTED,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
        maxResponseBytes: Int = MAX_SEED_RESPONSE_BYTES,
    ): SeedResult {
        val seedUri = endpointPolicy.validateUrl(seedUrl, allowUnresolvedHost = true)
        val hostAllowedCache = HashMap<String, Boolean>()
        hostAllowedCache["${seedUri.scheme.lowercase()}:${normalizeHost(seedUri.host)}"] = true
        val r = http.post(
            seedUrl,
            Llsd.toXml(names).toByteArray(),
            "application/llsd+xml",
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
            maxResponseBytes = maxResponseBytes,
        )
        if (r.status == 404 || r.status == 410) throw CapabilityGoneException(r.status, "Seed capability")
        if (!r.ok) throw HttpStatusException(r.status, "Seed capability answered HTTP ${r.status}")
        val map = Llsd.parseXml(r.body).asLlsdMap() ?: return SeedResult(emptyMap(), null)
        val caps = map.mapNotNull { (k, v) ->
            val url = v as? String ?: return@mapNotNull null
            val uri = try {
                EndpointPolicy.parseHttpUri(url)
            } catch (_: Exception) {
                return@mapNotNull null
            }
            val isHttps = uri.scheme.equals("https", ignoreCase = true)
            val cacheKey = "${uri.scheme.lowercase()}:${normalizeHost(uri.host)}"
            val allowed = hostAllowedCache.getOrPut(cacheKey) {
                try {
                    val _ = endpointPolicy.resolveAndValidate(uri.host, allowTrustedGridPrivateProxy = isHttps)
                    true
                } catch (_: java.net.UnknownHostException) {
                    true
                } catch (_: Exception) {
                    false
                }
            }
            if (allowed) k to url else null
        }.toMap()
        val inlineFeatures = map["SimulatorFeatures"].asLlsdMap()
        return SeedResult(caps, inlineFeatures)
    }

    suspend fun fetch(
        http: Http,
        seedUrl: String,
        names: List<String> = WANTED,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
        maxResponseBytes: Int = MAX_SEED_RESPONSE_BYTES,
    ): Map<String, String> = fetchWithFeatures(http, seedUrl, names, endpointPolicy, maxResponseBytes).caps
}

class SimEvent(val message: String, val body: Map<String, Any?>)

enum class EventQueueExit { CANCELLED, GONE_404, MAX_FAILURES }

/** Immutable snapshot of [EventQueue] long-poll latency metrics. */
data class EventQueuePollTelemetry(
    val pollCount: Long = 0L,
    val lastPollMs: Long? = null,
    val avgPollMs: Float? = null,
    val maxPollMs: Long? = null,
)

/**
 * Long-polls the EventQueueGet capability. Teleports, region crossings and many other messages
 * reach a viewer only this way.
 */
class EventQueue(
    private val http: Http,
    private val url: String,
    private val isOnline: StateFlow<Boolean>? = null,
    private val maxTransientFailures: Int = 15,
    private val baseBackoffMs: Long = 1_000L,
    private val initialAck: Int? = null,
    private val onAckUpdated: (Int) -> Unit = {},
    private val pollTimeoutMs: Int = 45_000,
    private val maxResponseBytes: Int = Caps.MAX_EVENT_QUEUE_RESPONSE_BYTES,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val minHeldPollMs: Long = DEFAULT_MIN_HELD_POLL_MS,
) {
    companion object {
        const val DEFAULT_MIN_HELD_POLL_MS: Long = 5_000L
        const val MAX_BACKOFF_MS: Long = 30_000L
        const val MAX_ERROR_BODY_SNIPPET_CHARS: Int = 200

        /**
         * Bounded, sanitized snippet of a non-2xx event-queue response body, for
         * transient-failure telemetry (issue #32: held HTTP 500s at ~30s could not be
         * told apart from a long-poll expiry because the body was never read). URLs are
         * dropped wholesale (capability URLs are bearer secrets), the shared bug-report
         * sanitizer redacts token/seed/secret assignments, whitespace is collapsed, and
         * the result is capped. Empty/blank bodies yield an empty suffix.
         */
        internal fun sanitizedErrorBodySuffix(body: ByteArray): String {
            if (body.isEmpty()) return ""
            val text = String(body, Charsets.UTF_8)
            val noUrls = text.replace(Regex("""https?://\S+"""), "[REDACTED_URL]")
            val cleaned = BugReportSanitizer.sanitize(noUrls)
                .replace(Regex("""[\s\p{Cc}]+"""), " ")
                .trim()
            if (cleaned.isEmpty()) return ""
            return " body=\"" + cleaned.take(MAX_ERROR_BODY_SNIPPET_CHARS) + "\""
        }
    }

    private val pollCountCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val pollTotalMsCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val pollLastMsCounter = java.util.concurrent.atomic.AtomicLong(-1L)
    private val pollMaxMsCounter = java.util.concurrent.atomic.AtomicLong(-1L)

    private fun recordPollElapsed(elapsedMs: Long) {
        val clamped = elapsedMs.coerceAtLeast(0L)
        val _ = pollCountCounter.incrementAndGet()
        val _ = pollTotalMsCounter.addAndGet(clamped)
        pollLastMsCounter.set(clamped)
        var prev = pollMaxMsCounter.get()
        while (clamped > prev && !pollMaxMsCounter.compareAndSet(prev, clamped)) {
            prev = pollMaxMsCounter.get()
        }
    }

    /** Compute an immutable snapshot of EventQueue poll count and last/avg/max latency in ms. */
    fun pollLatencySnapshot(): EventQueuePollTelemetry {
        val count = pollCountCounter.get()
        if (count <= 0L) return EventQueuePollTelemetry()
        val last = pollLastMsCounter.get().takeIf { it >= 0L }
        val max = pollMaxMsCounter.get().takeIf { it >= 0L }
        val avg = (pollTotalMsCounter.get().toDouble() / count.toDouble()).toFloat()
        return EventQueuePollTelemetry(
            pollCount = count,
            lastPollMs = last,
            avgPollMs = avg,
            maxPollMs = max,
        )
    }

    private fun transientBackoffMs(failures: Int): Long {
        if (baseBackoffMs <= 0L) return 0L
        val exp = 1L shl (failures - 1).coerceIn(0, 10)
        val cap = minOf(baseBackoffMs * 30L, MAX_BACKOFF_MS)
        return minOf(baseBackoffMs * exp, cap)
    }

    suspend fun run(
        scope: CoroutineScope,
        onEvent: suspend (SimEvent) -> Unit,
        onError: (String) -> Unit = {},
        onPollSuccess: () -> Unit = {},
        onTransientFailure: (failures: Int, message: String?) -> Unit = { _, _ -> },
        onAck: (Int) -> Unit = {},
        onStatus: (Int) -> Unit = {},
        onEventError: (messageName: String, error: Throwable) -> Unit = { _, _ -> },
        onPollElapsed: (elapsedMs: Long, status: Int) -> Unit = { _, _ -> },
    ): EventQueueExit {
        var ack: Int? = initialAck
        var failures = 0
        while (scope.isActive) {
            if (isOnline != null && !isOnline.value) {
                isOnline.first { it }
                if (!scope.isActive) return EventQueueExit.CANCELLED
                failures = 0
            }
            try {
                val req = Llsd.toXml(mapOf("ack" to ack, "done" to false))
                val pollStartedAt = clock()
                val r = http.post(
                    url,
                    req.toByteArray(),
                    "application/llsd+xml",
                    mapOf("Accept" to "application/llsd+xml"),
                    pollTimeoutMs,
                    maxResponseBytes = maxResponseBytes,
                )
                val elapsedMs = (clock() - pollStartedAt).coerceAtLeast(0L)
                onStatus(r.status)
                when {
                    r.status == 404 || r.status == 410 -> {
                        onError("The event queue is gone (HTTP ${r.status})")
                        return EventQueueExit.GONE_404
                    }

                    (r.status == 499 || r.status == 502) && elapsedMs >= minHeldPollMs -> {
                        // Held-poll timed out with no events; keep ack and continue.
                        recordPollElapsed(elapsedMs)
                        onPollElapsed(elapsedMs, r.status)
                        failures = 0
                        onPollSuccess()
                        continue
                    }

                    !r.ok -> throw HttpStatusException(
                        r.status,
                        "Event queue answered HTTP ${r.status} after ${elapsedMs}ms" +
                            sanitizedErrorBodySuffix(r.body),
                    )
                }
                recordPollElapsed(elapsedMs)
                onPollElapsed(elapsedMs, r.status)
                failures = 0
                onPollSuccess()
                val root = Llsd.parseXml(r.body).asLlsdMap() ?: continue
                (root["id"] as? Number)?.toInt()?.let {
                    ack = it
                    onAckUpdated(it)
                    onAck(it)
                }
                for (e in root["events"].asLlsdList().orEmpty()) {
                    val m = e.asLlsdMap() ?: continue
                    val name = m["message"] as? String ?: continue
                    try {
                        onEvent(SimEvent(name, m["body"].asLlsdMap() ?: emptyMap()))
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (err: Exception) {
                        onEventError(name, err)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Treat all transport errors—including both connect and read SocketTimeoutExceptions—
                // as transient failures. Healthy idle long-polls return held HTTP 499/502 responses
                // above; a silent read timeout indicates a half-open or blackholed socket and must
                // not refresh liveness or reset the failure counter.
                if (isOnline != null && !isOnline.value) {
                    isOnline.first { it }
                    if (!scope.isActive) return EventQueueExit.CANCELLED
                    failures = 0
                    continue
                }
                failures++
                onTransientFailure(failures, e.message)
                if (failures >= maxTransientFailures) {
                    onError("The event queue keeps failing: ${e.message}")
                    return EventQueueExit.MAX_FAILURES
                }
                val backoff = transientBackoffMs(failures)
                if (backoff > 0L) delay(backoff)
            } catch (e: StackOverflowError) {
                if (isOnline != null && !isOnline.value) {
                    isOnline.first { it }
                    if (!scope.isActive) return EventQueueExit.CANCELLED
                    failures = 0
                    continue
                }
                failures++
                val detail = e.message ?: e::class.simpleName
                onTransientFailure(failures, detail)
                if (failures >= maxTransientFailures) {
                    onError("The event queue keeps failing: $detail")
                    return EventQueueExit.MAX_FAILURES
                }
                val backoff = transientBackoffMs(failures)
                if (backoff > 0L) delay(backoff)
            }
        }
        return EventQueueExit.CANCELLED
    }
}
