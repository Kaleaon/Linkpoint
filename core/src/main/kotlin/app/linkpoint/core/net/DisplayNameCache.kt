package app.linkpoint.core.net

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.SetDisplayNameResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM Second Life Display Name cache modeled after Official Viewer & Firestorm
 * `LLAvatarNameCache`:
 * - Batches `GetDisplayNames` HTTP GET requests up to [MAX_BATCH_SIZE] (90) UUIDs per query.
 * - Tracks per-entry server expiration timestamps (`Expires` / `Cache-Control: max-age`, bounded).
 * - Honors HTTP 429 / 503 `Retry-After` and exponential backoff so crowds never throttle the cap.
 * - Handles live `DisplayNameUpdate` Event Queue notifications.
 * - Falls back transparently to legacy UDP `UUIDNameRequest` when `GetDisplayNames` is unavailable
 *   or fails.
 */
class DisplayNameCache(
    private val http: Http,
    private val capabilityUrl: () -> String?,
    private val onFallbackUdp: (List<UUID>) -> Unit,
    private val onUpdated: (Map<UUID, AvatarName>) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }
    private val entries = ConcurrentHashMap<UUID, AvatarName>()
    private val inFlight = ConcurrentHashMap<UUID, Long>()
    private val backoffUntilMs = AtomicLong(0L)
    private val consecutiveThrottleCount = AtomicInteger(0)
    private val generation = AtomicLong(0L)
    private val activeJobs = ConcurrentHashMap.newKeySet<Job>()

    /** Return the cached [AvatarName] if present and not expired, else null. */
    fun get(agentId: UUID): AvatarName? {
        val entry = entries[agentId] ?: return null
        return if (entry.isExpired(clock())) null else entry
    }

    /** Return the cached [AvatarName] even if expired (for stale-while-revalidate UI display). */
    fun getEvenIfExpired(agentId: UUID): AvatarName? = entries[agentId]

    /** Snapshot of all cached [AvatarName] entries (including non-expired and seeded legacy entries). */
    fun snapshot(): Map<UUID, AvatarName> = entries.toMap()

    /** Remove a single resident entry from the cache (e.g. on invalidation). */
    fun invalidate(agentId: UUID) {
        entries.remove(agentId)
    }

    /** Clear all cached entries, cancel active batch fetches, and reset backoff state (on disconnect/session teardown). */
    fun clear() {
        val _ = generation.incrementAndGet()
        val jobs = ArrayList(activeJobs)
        activeJobs.clear()
        entries.clear()
        inFlight.clear()
        backoffUntilMs.set(0L)
        consecutiveThrottleCount.set(0)
        for (job in jobs) {
            job.cancel()
        }
    }

    /**
     * Seed or update an entry from a legacy UDP `UUIDNameReply`.
     * Does not overwrite a fresh capability-backed entry unless it is expired.
     */
    fun seedFromLegacyName(agentId: UUID, firstName: String, lastName: String): AvatarName {
        val now = clock()
        val existing = entries[agentId]
        if (existing != null && !existing.isExpired(now) && existing.username.isNotBlank() && !existing.isDisplayNameDefault) {
            return existing
        }
        val legacy = AvatarName.fromLegacy(
            agentId = agentId,
            firstName = firstName,
            lastName = lastName,
            expiresAtMs = now + defaultTtlMs,
        )
        entries[agentId] = legacy
        evictIfNeeded(now)
        onUpdated(mapOf(agentId to legacy))
        return legacy
    }

    /**
     * Batch-seed or update entries from a legacy UDP `UUIDNameReply`.
     * Does not overwrite fresh capability-backed entries; stores all newly seeded entries
     * first and invokes [onUpdated] once at the end when at least one entry was seeded.
     */
    fun seedFromLegacyNames(entries: Collection<Triple<UUID, String, String>>): Map<UUID, AvatarName> {
        if (entries.isEmpty()) return emptyMap()
        val now = clock()
        val updated = LinkedHashMap<UUID, AvatarName>(entries.size)
        for ((agentId, firstName, lastName) in entries) {
            val existing = this.entries[agentId]
            if (existing != null && !existing.isExpired(now) && existing.username.isNotBlank() && !existing.isDisplayNameDefault) {
                continue
            }
            val legacy = AvatarName.fromLegacy(
                agentId = agentId,
                firstName = firstName,
                lastName = lastName,
                expiresAtMs = now + defaultTtlMs,
            )
            this.entries[agentId] = legacy
            updated[agentId] = legacy
        }
        if (updated.isNotEmpty()) {
            evictIfNeeded(now)
            onUpdated(updated)
        }
        return updated
    }

    /**
     * Queue asynchronous resolution for [ids] on [scope].
     * Non-expired cached IDs and in-flight IDs are skipped.
     */
    fun request(ids: Collection<UUID>, scope: CoroutineScope) {
        val requestGeneration = generation.get()
        val now = clock()
        val missing = ids.asSequence()
            .filter { it != Messages.NULL_UUID }
            .distinct()
            .filter { id ->
                val cached = entries[id]
                (cached == null || cached.isExpired(now)) && inFlight.putIfAbsent(id, requestGeneration) == null
            }
            .toList()
        if (missing.isEmpty()) return

        if (generation.get() != requestGeneration) {
            for (id in missing) {
                val _ = inFlight.remove(id, requestGeneration)
            }
            return
        }

        val cap = capabilityUrl()?.takeIf { it.isNotBlank() }
        if (cap == null) {
            for (id in missing) {
                val _ = inFlight.remove(id, requestGeneration)
            }
            if (generation.get() == requestGeneration) {
                onFallbackUdp(missing)
            }
            return
        }

        for (batch in missing.chunked(MAX_BATCH_SIZE)) {
            if (generation.get() != requestGeneration) {
                for (id in batch) {
                    val _ = inFlight.remove(id, requestGeneration)
                }
                continue
            }
            val job = scope.launch {
                fetchBatch(cap, batch, requestGeneration)
            }
            val _ = activeJobs.add(job)
            val _ = job.invokeOnCompletion {
                val _ = activeJobs.remove(job)
            }
            if (generation.get() != requestGeneration) {
                val _ = activeJobs.remove(job)
                job.cancel()
                for (id in batch) {
                    val _ = inFlight.remove(id, requestGeneration)
                }
            }
        }
    }

    /**
     * Direct suspending batch fetch (also used by unit tests for deterministic execution).
     */
    suspend fun fetchBatch(
        capUrl: String,
        batch: List<UUID>,
        requestGeneration: Long = generation.get(),
    ) {
        if (batch.isEmpty()) return
        try {
            if (generation.get() != requestGeneration) return
            val queryUrl = buildQueryUrl(capUrl, batch)
            var attempt = 0
            while (attempt <= MAX_THROTTLE_RETRIES) {
                if (generation.get() != requestGeneration) return
                val now = clock()
                val waitUntil = backoffUntilMs.get()
                if (waitUntil > now) {
                    delayFn(waitUntil - now)
                    if (generation.get() != requestGeneration) return
                }
                val response = try {
                    http.get(
                        url = queryUrl,
                        headers = mapOf("Accept" to "application/llsd+xml"),
                        timeoutMs = REQUEST_TIMEOUT_MS,
                        maxResponseBytes = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    if (generation.get() == requestGeneration) {
                        onFallbackUdp(batch)
                    }
                    return
                }
                if (generation.get() != requestGeneration) return

                when {
                    response.ok -> {
                        if (generation.get() != requestGeneration) return
                        consecutiveThrottleCount.set(0)
                        backoffUntilMs.set(0L)
                        val receivedNow = clock()
                        val expiresAtMs = parseExpirationMs(response.headers, receivedNow, defaultTtlMs)
                        val parsed = parseGetDisplayNamesResponse(response.body, expiresAtMs)
                        if (generation.get() != requestGeneration) return
                        if (parsed.agents.isNotEmpty()) {
                            for ((id, avatarName) in parsed.agents) {
                                entries[id] = avatarName
                            }
                            evictIfNeeded(receivedNow)
                            if (generation.get() != requestGeneration) return
                            onUpdated(parsed.agents)
                        }
                        if (generation.get() != requestGeneration) return
                        val unresolved = batch.filter { it !in parsed.agents && it !in parsed.badIds }
                        if (unresolved.isNotEmpty()) {
                            onFallbackUdp(unresolved)
                        }
                        return
                    }

                    response.status == 429 || response.status == 503 -> {
                        if (generation.get() != requestGeneration) return
                        val throttles = consecutiveThrottleCount.incrementAndGet()
                        val retryMs = computeBackoffMs(response.headers, throttles, clock())
                        backoffUntilMs.set(clock() + retryMs)
                        if (attempt < MAX_THROTTLE_RETRIES) {
                            attempt++
                            delayFn(retryMs)
                            if (generation.get() != requestGeneration) return
                        } else {
                            if (generation.get() == requestGeneration) {
                                onFallbackUdp(batch)
                            }
                            return
                        }
                    }

                    else -> {
                        if (generation.get() == requestGeneration) {
                            onFallbackUdp(batch)
                        }
                        return
                    }
                }
            }
        } finally {
            for (id in batch) {
                val _ = inFlight.remove(id, requestGeneration)
            }
        }
    }

    /**
     * Handle a `DisplayNameUpdate` Event Queue notification.
     * Updates the cached [AvatarName] immediately when `agent` data is present, or invalidates
     * the agent's cached entry so the next lookup fetches fresh data.
     */
    fun onDisplayNameUpdate(body: Map<String, Any?>): AvatarName? {
        val now = clock()
        val expiresAtMs = now + defaultTtlMs
        val agentMap = body["agent"].asLlsdMap()
        if (agentMap != null) {
            val parsed = parseAgentEntry(agentMap, expiresAtMs)
            if (parsed != null) {
                entries[parsed.agentId] = parsed
                evictIfNeeded(now)
                onUpdated(mapOf(parsed.agentId to parsed))
                return parsed
            }
        }
        val rawId = parseUuid(body["agent_id"] ?: body["id"] ?: agentMap?.get("id"))
        if (rawId != null) {
            entries.remove(rawId)
        }
        return null
    }

    /**
     * Store a confirmed [AvatarName] directly (e.g. from `SetDisplayNameReply`).
     */
    fun putConfirmed(avatarName: AvatarName) {
        val now = clock()
        val effective = if (avatarName.expiresAtMs > 0L) {
            avatarName
        } else {
            avatarName.copy(expiresAtMs = now + defaultTtlMs)
        }
        entries[effective.agentId] = effective
        evictIfNeeded(now)
        onUpdated(mapOf(effective.agentId to effective))
    }

    private fun evictIfNeeded(now: Long) {
        if (entries.size <= maxEntries) return
        for ((key, value) in entries.entries) {
            if (value.isExpired(now)) {
                entries.remove(key, value)
            }
        }
        val overflow = entries.size - maxEntries
        if (overflow <= 0) return
        val victims = entries.entries
            .sortedBy { it.value.expiresAtMs }
            .take(overflow)
        for ((key, value) in victims) {
            entries.remove(key, value)
        }
    }

    data class ParsedBatch(
        val agents: Map<UUID, AvatarName>,
        val badIds: Set<UUID>,
    )

    companion object {
        /** Second Life `GetDisplayNames` capability maximum UUIDs per HTTP GET request. */
        const val MAX_BATCH_SIZE: Int = 90

        /** Default maximum cached resident entries before expired and earliest-expiring eviction. */
        const val DEFAULT_MAX_ENTRIES: Int = 4_096

        /** Default cache entry TTL when the simulator omits `Expires` and `Cache-Control` (1 hour). */
        const val DEFAULT_TTL_MS: Long = 3_600_000L

        /** Minimum clamped server TTL (60 seconds) to prevent thrashing. */
        const val MIN_TTL_MS: Long = 60_000L

        /** Maximum clamped server TTL (24 hours). */
        const val MAX_TTL_MS: Long = 86_400_000L

        private const val REQUEST_TIMEOUT_MS: Int = 15_000
        private const val BASE_BACKOFF_MS: Long = 1_000L
        private const val MAX_BACKOFF_MS: Long = 60_000L
        private const val MAX_THROTTLE_RETRIES: Int = 2

        /** Build the `GetDisplayNames` GET URL with repeated `ids=<uuid>` parameters. */
        fun buildQueryUrl(capUrl: String, ids: List<UUID>): String {
            val separator = if ('?' in capUrl) '&' else '?'
            val query = ids.joinToString("&") { "ids=$it" }
            return "$capUrl$separator$query"
        }

        /** Parse an LLSD XML response from `GetDisplayNames`. */
        fun parseGetDisplayNamesResponse(body: ByteArray, expiresAtMs: Long): ParsedBatch {
            val root = runCatching { Llsd.parseXml(body).asLlsdMap() }.getOrNull()
                ?: return ParsedBatch(emptyMap(), emptySet())
            val agents = LinkedHashMap<UUID, AvatarName>()
            for (item in root["agents"].asLlsdList().orEmpty()) {
                val map = item.asLlsdMap() ?: continue
                val parsed = parseAgentEntry(map, expiresAtMs) ?: continue
                agents[parsed.agentId] = parsed
            }
            val badIds = LinkedHashSet<UUID>()
            for (raw in root["bad_ids"].asLlsdList().orEmpty()) {
                parseUuid(raw)?.let { badIds += it }
            }
            return ParsedBatch(agents, badIds)
        }

        /** Parse a single LLSD agent map from `GetDisplayNames`, `DisplayNameUpdate`, or `SetDisplayNameReply`. */
        fun parseAgentEntry(map: Map<String, Any?>, expiresAtMs: Long): AvatarName? {
            val id = parseUuid(map["id"]) ?: return null
            if (id == Messages.NULL_UUID) return null
            val username = (map["username"] as? String).orEmpty().trim()
            val displayName = (map["display_name"] as? String).orEmpty().trim()
            val legacyFirst = (map["legacy_first_name"] as? String).orEmpty().trim()
            val legacyLast = (map["legacy_last_name"] as? String).orEmpty().trim()
            val isDefault = when (val raw = map["is_display_name_default"]) {
                is Boolean -> raw
                is Number -> raw.toInt() != 0
                is String -> raw.equals("true", ignoreCase = true) || raw == "1"
                else -> displayName.isEmpty() || displayName.equals("$legacyFirst $legacyLast".trim(), ignoreCase = true)
            }
            val nextUpdateMs = parseTimestampMs(map["display_name_next_update"])
            return AvatarName(
                agentId = id,
                username = username,
                displayName = displayName,
                legacyFirstName = legacyFirst,
                legacyLastName = legacyLast,
                isDisplayNameDefault = isDefault,
                nextUpdateMs = nextUpdateMs,
                expiresAtMs = expiresAtMs,
            )
        }

        /** Parse a `SetDisplayNameReply` Event Queue payload into a typed [SetDisplayNameResult]. */
        fun parseSetDisplayNameReply(body: Map<String, Any?>, nowMs: Long, defaultTtlMs: Long = DEFAULT_TTL_MS): SetDisplayNameResult {
            val status = (body["status"] as? Number)?.toInt() ?: 500
            val reason = (body["reason"] as? String).orEmpty().trim()
            val content = body["content"].asLlsdMap()
            if (status in 200..299 && content != null) {
                val parsed = parseAgentEntry(content, nowMs + defaultTtlMs)
                if (parsed != null) {
                    return SetDisplayNameResult.Accepted(parsed)
                }
            }
            val nextUpdate = parseTimestampMs(content?.get("display_name_next_update") ?: body["display_name_next_update"])
            if (status == 403 || status == 429 || nextUpdate > nowMs || reason.contains("cooldown", ignoreCase = true) || reason.contains("too soon", ignoreCase = true)) {
                return SetDisplayNameResult.Cooldown(
                    nextUpdateMs = nextUpdate,
                    reason = reason.ifBlank { "Display name can only be changed once every 7 days." },
                )
            }
            return SetDisplayNameResult.Rejected(
                reason = reason.ifBlank { "Display name update was rejected (HTTP $status)." },
            )
        }

        /**
         * Derive cache expiration timestamp (epoch ms) from HTTP `Cache-Control: max-age=N` or `Expires`
         * header, clamped to [[MIN_TTL_MS], [MAX_TTL_MS]].
         */
        fun parseExpirationMs(headers: Map<String, String>, nowMs: Long, defaultTtlMs: Long = DEFAULT_TTL_MS): Long {
            val cacheControl = headers.entries.firstOrNull { it.key.equals("cache-control", ignoreCase = true) }?.value
            if (!cacheControl.isNullOrBlank()) {
                val match = Regex("""max-age\s*=\s*(\d+)""", RegexOption.IGNORE_CASE).find(cacheControl)
                val maxAgeSec = match?.groupValues?.getOrNull(1)?.toLongOrNull()
                if (maxAgeSec != null) {
                    val ttlMs = (maxAgeSec * 1_000L).coerceIn(MIN_TTL_MS, MAX_TTL_MS)
                    return nowMs + ttlMs
                }
            }
            val expiresHeader = headers.entries.firstOrNull { it.key.equals("expires", ignoreCase = true) }?.value
            if (!expiresHeader.isNullOrBlank()) {
                val parsedMs = runCatching {
                    ZonedDateTime.parse(expiresHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                }.getOrNull()
                if (parsedMs != null) {
                    val delta = (parsedMs - nowMs).coerceIn(MIN_TTL_MS, MAX_TTL_MS)
                    return nowMs + delta
                }
            }
            return nowMs + defaultTtlMs.coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        }

        /** Compute backoff delay in ms from HTTP 429/503 `Retry-After` header or exponential backoff. */
        fun computeBackoffMs(headers: Map<String, String>, attempt: Int, nowMs: Long): Long {
            val retryAfter = headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value?.trim()
            if (!retryAfter.isNullOrEmpty()) {
                retryAfter.toLongOrNull()?.let { seconds ->
                    return (seconds * 1_000L).coerceIn(BASE_BACKOFF_MS, MAX_BACKOFF_MS)
                }
                val dateMs = runCatching {
                    ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                }.getOrNull()
                if (dateMs != null) {
                    return (dateMs - nowMs).coerceIn(BASE_BACKOFF_MS, MAX_BACKOFF_MS)
                }
            }
            val shift = (attempt - 1).coerceIn(0, 6)
            return (BASE_BACKOFF_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
        }

        internal fun parseUuid(raw: Any?): UUID? = when (raw) {
            is UUID -> raw
            is String -> raw.trim().takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            else -> null
        }

        internal fun parseTimestampMs(raw: Any?): Long = when (raw) {
            is LlsdDate -> parseIsoDateMs(raw.iso)

            is Number -> {
                val d = raw.toDouble()
                if (d <= 0.0 || d.isNaN()) {
                    0L
                } else if (d > 1e12) {
                    d.toLong()
                } else {
                    (d * 1_000.0).toLong()
                }
            }

            is String -> raw.trim().let { s ->
                if (s.isEmpty()) {
                    0L
                } else {
                    s.toDoubleOrNull()?.let { d -> if (d > 1e12) d.toLong() else (d * 1_000.0).toLong() }
                        ?: parseIsoDateMs(s)
                }
            }

            else -> 0L
        }

        private fun parseIsoDateMs(iso: String): Long {
            val clean = iso.trim()
            if (clean.isEmpty()) return 0L
            return runCatching { Instant.parse(clean).toEpochMilli() }.getOrDefault(0L)
        }
    }
}
