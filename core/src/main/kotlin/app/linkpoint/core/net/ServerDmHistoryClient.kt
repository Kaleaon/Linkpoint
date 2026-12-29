package app.linkpoint.core.net

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import kotlinx.coroutines.CancellationException
import java.nio.ByteBuffer
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Cassandra-compatible UUIDv1 ordering key matching Second Life Viewer 26.5
 * (`LLChatServiceHistoryCore::TimeUuidKey`): compares unsigned 60-bit UUIDv1 timestamp ticks first
 * and the final 8 bytes as signed bytes on tie.
 */
data class TimeUuidKey(
    val ticks: Long,
    val tail: ByteArray,
) : Comparable<TimeUuidKey> {
    init {
        require(tail.size == 8) { "UUIDv1 tail must be 8 bytes, got ${tail.size}" }
    }

    override fun compareTo(other: TimeUuidKey): Int {
        val tickCmp = ticks.toULong().compareTo(other.ticks.toULong())
        if (tickCmp != 0) return tickCmp
        for (i in 0 until 8) {
            val byteCmp = tail[i].compareTo(other.tail[i])
            if (byteCmp != 0) return byteCmp
        }
        return 0
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TimeUuidKey) return false
        return ticks == other.ticks && tail.contentEquals(other.tail)
    }

    override fun hashCode(): Int = 31 * ticks.hashCode() + tail.contentHashCode()
}

/** One-to-one direct message thread summary returned by `PersistentChatConversationsRequest`. */
data class ServerDmConversationSummary(
    val residentId: UUID,
    val conversationId: String,
    val lastMsgId: String,
    val lastMsgKey: TimeUuidKey,
)

/** One-to-one direct message row returned by `PersistentChatHistoryRequest`. */
data class ServerDmMessage(
    val conversationId: String,
    val msgId: String,
    val fromId: UUID,
    val fromName: String,
    val message: String,
    val dialog: Int,
    val createdAtIso: String,
    val timestampMs: Long,
    val key: TimeUuidKey,
)

/** Validated history page returned by `PersistentChatHistoryRequest`, with [messages] in ascending chronological order. */
data class ServerDmHistoryPage(
    val conversationId: String,
    val residentId: UUID,
    val messages: List<ServerDmMessage>,
    val nextCursor: String?,
    val terminal: Boolean,
)

/**
 * HTTPS client and strict LLSD XML parser for Second Life Viewer 26.5 persistent one-to-one direct
 * message history (`PersistentChatConversationsRequest` and `PersistentChatHistoryRequest`).
 *
 * Scoped strictly to resident-to-resident direct messages (`conversation_type == "direct"`).
 * Group chats, ad-hoc conferences, and nearby chat are excluded.
 */
object ServerDmHistoryClient {
    const val DEFAULT_PAGE_LIMIT: Int = 100
    const val DEFAULT_TIMEOUT_MS: Int = 30_000
    const val MAX_CONVERSATIONS: Int = 10_000
    private const val MAX_CONVERSATION_ID_LENGTH: Int = 512
    private const val MAX_SENDER_NAME_LENGTH: Int = 256
    private const val MAX_MESSAGE_LENGTH: Int = 1024

    /** Dialog codes persisted by Second Life's direct-message history service (`persistedDirectDialog`). */
    val PERSISTED_DIRECT_DIALOGS: Set<Int> = setOf(0, 3, 4, 20, 22, 26, 38)

    private val ISO_TIMESTAMP_REGEX = Regex(
        """^(\d{4})-(\d{2})-(\d{2})T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d+)?(Z|[+-](?:[01]\d|2[0-3]):[0-5]\d)?$""",
    )

    /**
     * Canonical deterministic direct conversation ID matching Second Life Viewer 26.5
     * (`LLChatServiceHistoryCore::directConversationId`): lowercase UUIDs sorted lexicographically
     * (identical to unsigned byte order for canonical UUID strings) joined with `_`.
     */
    fun directConversationId(agentId: UUID, residentId: UUID): String {
        val left = agentId.toString().lowercase()
        val right = residentId.toString().lowercase()
        return if (left < right) "${left}_$right" else "${right}_$left"
    }

    /** Parses a strict 36-character lowercase canonical UUID string, or returns null. */
    fun parseCanonicalUuid(text: String): UUID? {
        if (text.length != 36 || text != text.lowercase()) return null
        val parsed = runCatching { UUID.fromString(text) }.getOrNull() ?: return null
        return if (parsed.toString() == text) parsed else null
    }

    /** Parses a canonical lowercase RFC 4122 UUIDv1 string into a Cassandra-comparable [TimeUuidKey]. */
    fun parseTimeUuid(text: String): TimeUuidKey? {
        val uuid = parseCanonicalUuid(text) ?: return null
        val bytes = ByteArray(16)
        val bb = ByteBuffer.wrap(bytes)
        val _ = bb.putLong(uuid.mostSignificantBits)
        val _ = bb.putLong(uuid.leastSignificantBits)
        val version = (bytes[6].toInt() ushr 4) and 0x0F
        val variant = bytes[8].toInt() and 0xC0
        if (version != 1 || variant != 0x80) return null

        val timeLow = ((bytes[0].toLong() and 0xFFL) shl 24) or
            ((bytes[1].toLong() and 0xFFL) shl 16) or
            ((bytes[2].toLong() and 0xFFL) shl 8) or
            (bytes[3].toLong() and 0xFFL)
        val timeMid = ((bytes[4].toLong() and 0xFFL) shl 8) or
            (bytes[5].toLong() and 0xFFL)
        val timeHigh = ((bytes[6].toLong() and 0x0FL) shl 8) or
            (bytes[7].toLong() and 0xFFL)
        val ticks = (timeHigh shl 48) or (timeMid shl 32) or timeLow
        val tail = bytes.copyOfRange(8, 16)
        return TimeUuidKey(ticks = ticks, tail = tail)
    }

    fun isPersistedDirectDialog(dialog: Int): Boolean = dialog in PERSISTED_DIRECT_DIALOGS

    /**
     * Parses an ISO-8601 `created_at` timestamp (treating offset-less strings as UTC) into epoch
     * milliseconds, or returns null if malformed.
     */
    fun parseCreatedAtMs(text: String): Long? {
        val match = ISO_TIMESTAMP_REGEX.matchEntire(text) ?: return null
        val normalized = if (match.groupValues[4].isEmpty()) "${text}Z" else text
        return runCatching {
            if (normalized.endsWith("Z")) {
                Instant.parse(normalized).toEpochMilli()
            } else {
                OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
            }
        }.getOrNull()
    }

    /**
     * Strict all-or-nothing parser for `PersistentChatConversationsRequest` LLSD XML responses.
     * Filters to resident-to-resident `"direct"` conversations (ignoring `"group"`, `"adhoc"`, and
     * null-UUID system traffic) and returns null on malformed payloads.
     */
    fun parseConversationList(bytes: ByteArray, agentId: UUID): List<ServerDmConversationSummary>? {
        if (bytes.isEmpty()) return null
        val root = runCatching { Llsd.parseXml(bytes) }.getOrNull() ?: return null
        return parseConversationListLlsd(root, agentId)
    }

    fun parseConversationListLlsd(root: Any?, agentId: UUID): List<ServerDmConversationSummary>? {
        val array = root.asLlsdList() ?: return null
        if (array.size > MAX_CONVERSATIONS) return null

        val seenResidents = HashSet<UUID>()
        val results = ArrayList<ServerDmConversationSummary>()
        for (item in array) {
            val map = item.asLlsdMap() ?: return null
            val type = map["conversation_type"] as? String ?: return null
            val conversationId = map["conversation_id"] as? String ?: return null
            if (conversationId.isEmpty() || !isCleanText(conversationId, MAX_CONVERSATION_ID_LENGTH)) {
                return null
            }
            if (type != "direct" && type != "group" && type != "adhoc") {
                return null
            }
            if (type != "direct") continue

            val residentText = map["other_participant_id"] as? String ?: return null
            val lastMsgId = map["last_msg_id"] as? String ?: return null
            val residentId = parseCanonicalUuid(residentText) ?: return null
            if (residentId == agentId) return null
            val lastMsgKey = parseTimeUuid(lastMsgId) ?: return null
            if (conversationId != directConversationId(agentId, residentId)) return null
            if (!seenResidents.add(residentId)) return null

            if (residentId != Messages.NULL_UUID) {
                results.add(
                    ServerDmConversationSummary(
                        residentId = residentId,
                        conversationId = conversationId,
                        lastMsgId = lastMsgId,
                        lastMsgKey = lastMsgKey,
                    ),
                )
            }
        }
        return results
    }

    /**
     * Strict all-or-nothing parser for `PersistentChatHistoryRequest` LLSD XML responses.
     * Validates echoed conversation ID, limit, optional `before_msg_id` cursor, strictly descending
     * UUIDv1 message keys below the cursor, participant membership, and direct dialog types.
     * Returns messages in ascending chronological order for direct timeline merging.
     */
    fun parseHistoryPage(
        bytes: ByteArray,
        agentId: UUID,
        residentId: UUID,
        requestedCursor: String? = null,
        requestedLimit: Int = DEFAULT_PAGE_LIMIT,
    ): ServerDmHistoryPage? {
        if (bytes.isEmpty()) return null
        val root = runCatching { Llsd.parseXml(bytes) }.getOrNull() ?: return null
        return parseHistoryPageLlsd(root, agentId, residentId, requestedCursor, requestedLimit)
    }

    fun parseHistoryPageLlsd(
        root: Any?,
        agentId: UUID,
        residentId: UUID,
        requestedCursor: String? = null,
        requestedLimit: Int = DEFAULT_PAGE_LIMIT,
    ): ServerDmHistoryPage? {
        val map = root.asLlsdMap() ?: return null
        val expectedConversationId = directConversationId(agentId, residentId)
        val conversationId = map["conversation_id"] as? String ?: return null
        if (conversationId != expectedConversationId) return null

        val limit = map["limit"] as? Int ?: return null
        if (limit != requestedLimit || limit !in 1..DEFAULT_PAGE_LIMIT) return null

        val messagesRaw = map["messages"].asLlsdList() ?: return null
        if (messagesRaw.size > limit) return null

        val echoedCursor = map["before_msg_id"]
        if (requestedCursor.isNullOrEmpty()) {
            if (echoedCursor != null) return null
        } else {
            if (echoedCursor !is String || echoedCursor != requestedCursor) return null
        }

        val cursorKey = if (!requestedCursor.isNullOrEmpty()) {
            parseTimeUuid(requestedCursor) ?: return null
        } else {
            null
        }

        var previousKey: TimeUuidKey? = null
        var oldestMsgId: String? = null
        val descending = ArrayList<ServerDmMessage>(messagesRaw.size)

        for (item in messagesRaw) {
            val row = item.asLlsdMap() ?: return null
            val rowConversationId = row["conversation_id"] as? String ?: return null
            val msgId = row["msg_id"] as? String ?: return null
            val fromText = row["from_id"] as? String ?: return null
            val fromName = row["from_name"] as? String ?: return null
            val message = row["message"] as? String ?: return null
            val dialog = row["dialog"] as? Int ?: return null
            val createdAt = row["created_at"] as? String ?: return null

            if (rowConversationId != expectedConversationId) return null
            val msgKey = parseTimeUuid(msgId) ?: return null
            val fromId = parseCanonicalUuid(fromText) ?: return null
            if (fromId != agentId && fromId != residentId) return null
            if (!isCleanText(fromName, MAX_SENDER_NAME_LENGTH)) return null
            if (!isCleanText(message, MAX_MESSAGE_LENGTH)) return null
            if (!isPersistedDirectDialog(dialog)) return null
            val timestampMs = parseCreatedAtMs(createdAt) ?: return null

            val prev = previousKey
            if (prev != null && msgKey >= prev) return null
            if (cursorKey != null && msgKey >= cursorKey) return null

            previousKey = msgKey
            oldestMsgId = msgId
            descending.add(
                ServerDmMessage(
                    conversationId = rowConversationId,
                    msgId = msgId,
                    fromId = fromId,
                    fromName = fromName,
                    message = message,
                    dialog = dialog,
                    createdAtIso = createdAt,
                    timestampMs = timestampMs,
                    key = msgKey,
                ),
            )
        }

        val terminal = messagesRaw.isEmpty()
        val nextCursor = if (terminal) null else oldestMsgId
        descending.reverse()
        return ServerDmHistoryPage(
            conversationId = expectedConversationId,
            residentId = residentId,
            messages = descending,
            nextCursor = nextCursor,
            terminal = terminal,
        )
    }

    /**
     * Fetches direct conversation summaries from `PersistentChatConversationsRequest`.
     * Validates [conversationsUrl] against [endpointPolicy] and bounds the response size to
     * [maxResponseBytes] (defaulting to [Caps.MAX_CAPABILITY_RESPONSE_BYTES]).
     * Returns null on HTTP/network/validation failure while propagating [CancellationException].
     */
    suspend fun fetchConversationSummaries(
        http: Http,
        conversationsUrl: String,
        agentId: UUID,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        maxResponseBytes: Int = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
    ): List<ServerDmConversationSummary>? {
        val resp = try {
            val _ = endpointPolicy.validateUrl(conversationsUrl, allowUnresolvedHost = true)
            http.get(
                url = conversationsUrl,
                headers = mapOf("Accept" to "application/llsd+xml"),
                timeoutMs = timeoutMs,
                maxResponseBytes = maxResponseBytes,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return null
        }
        if (!resp.ok) return null
        return parseConversationList(resp.body, agentId)
    }

    /**
     * Fetches one page of one-to-one direct messages for [residentId] from
     * `PersistentChatHistoryRequest`. Omit [beforeMsgId] to fetch the latest head page, or pass a
     * previous page's `nextCursor` to fetch older messages.
     * Validates [historyUrl] against [endpointPolicy] and bounds the response size to
     * [maxResponseBytes] (defaulting to [Caps.MAX_CAPABILITY_RESPONSE_BYTES]).
     * Returns null on HTTP/network/validation failure while propagating [CancellationException].
     */
    suspend fun fetchHistoryPage(
        http: Http,
        historyUrl: String,
        agentId: UUID,
        residentId: UUID,
        beforeMsgId: String? = null,
        limit: Int = DEFAULT_PAGE_LIMIT,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        maxResponseBytes: Int = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
    ): ServerDmHistoryPage? {
        val clampedLimit = limit.coerceIn(1, DEFAULT_PAGE_LIMIT)
        val payload = LinkedHashMap<String, Any?>(3)
        payload["conversation_id"] = directConversationId(agentId, residentId)
        payload["limit"] = clampedLimit
        if (!beforeMsgId.isNullOrEmpty()) {
            payload["before_msg_id"] = beforeMsgId
        }
        val body = Llsd.toXml(payload).toByteArray(Charsets.UTF_8)

        val resp = try {
            val _ = endpointPolicy.validateUrl(historyUrl, allowUnresolvedHost = true)
            http.post(
                url = historyUrl,
                body = body,
                contentType = "application/llsd+xml",
                headers = mapOf("Accept" to "application/llsd+xml"),
                timeoutMs = timeoutMs,
                maxResponseBytes = maxResponseBytes,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return null
        }
        if (!resp.ok) return null
        return parseHistoryPage(
            bytes = resp.body,
            agentId = agentId,
            residentId = residentId,
            requestedCursor = beforeMsgId,
            requestedLimit = clampedLimit,
        )
    }

    private fun isCleanText(text: String, maxBytes: Int): Boolean {
        val utf8Size = text.toByteArray(Charsets.UTF_8).size
        if (utf8Size > maxBytes) return false
        for (ch in text) {
            if (ch == '\u0000') return false
        }
        return true
    }
}
