package app.linkpoint.core

import app.linkpoint.core.chat.ChatHistoryDeduplicator
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.GridPlatform
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.ServerDmHistoryClient
import app.linkpoint.core.net.ServerDmHistoryPage
import app.linkpoint.core.net.ServerDmMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ServerDmHistoryTest {
    private val agentId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val peerId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val secondPeerId = UUID.fromString("33333333-3333-3333-3333-333333333333")

    // Valid RFC 4122 UUIDv1 strings ordered chronologically: T1 < T2 < T3.
    private val msgId1 = "10000000-0000-11f1-8000-000000000001"
    private val msgId2 = "20000000-0000-11f1-8000-000000000002"
    private val msgId3 = "30000000-0000-11f1-8000-000000000003"

    @Test
    fun `Caps wantedFor includes server DM history on Second Life and excludes OpenSim and LocalGrid`() {
        val slWanted = Caps.wantedFor(GridPlatform.SECOND_LIFE)
        val unknownWanted = Caps.wantedFor(GridPlatform.UNKNOWN)
        val openSimWanted = Caps.wantedFor(GridPlatform.OPENSIM)
        val localWanted = Caps.wantedFor(GridPlatform.LOCAL)

        assertTrue(Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS in slWanted)
        assertTrue(Caps.CAP_PERSISTENT_CHAT_HISTORY in slWanted)
        assertTrue(Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS in unknownWanted)
        assertTrue(Caps.CAP_PERSISTENT_CHAT_HISTORY in unknownWanted)

        assertFalse(Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS in openSimWanted)
        assertFalse(Caps.CAP_PERSISTENT_CHAT_HISTORY in openSimWanted)

        assertFalse(Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS in localWanted)
        assertFalse(Caps.CAP_PERSISTENT_CHAT_HISTORY in localWanted)
    }

    @Test
    fun `parseConversationList parses direct threads and ignores group, adhoc, and null system rows`() {
        val convId = ServerDmHistoryClient.directConversationId(agentId, peerId)
        val systemConvId = ServerDmHistoryClient.directConversationId(agentId, Messages.NULL_UUID)
        val payload = listOf(
            mapOf(
                "conversation_type" to "direct",
                "conversation_id" to convId,
                "other_participant_id" to peerId.toString(),
                "last_msg_id" to msgId2,
            ),
            mapOf(
                "conversation_type" to "group",
                "conversation_id" to "group-1234",
            ),
            mapOf(
                "conversation_type" to "adhoc",
                "conversation_id" to "adhoc-5678",
            ),
            mapOf(
                "conversation_type" to "direct",
                "conversation_id" to systemConvId,
                "other_participant_id" to Messages.NULL_UUID.toString(),
                "last_msg_id" to msgId1,
            ),
        )
        val xml = Llsd.toXml(payload).toByteArray(Charsets.UTF_8)
        val parsed = ServerDmHistoryClient.parseConversationList(xml, agentId)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.size)
        assertEquals(peerId, parsed.single().residentId)
        assertEquals(convId, parsed.single().conversationId)
        assertEquals(msgId2, parsed.single().lastMsgId)
    }

    @Test
    fun `parseConversationList rejects duplicate participants and mismatched conversation IDs`() {
        val convId = ServerDmHistoryClient.directConversationId(agentId, peerId)
        val duplicatePayload = listOf(
            mapOf(
                "conversation_type" to "direct",
                "conversation_id" to convId,
                "other_participant_id" to peerId.toString(),
                "last_msg_id" to msgId2,
            ),
            mapOf(
                "conversation_type" to "direct",
                "conversation_id" to convId,
                "other_participant_id" to peerId.toString(),
                "last_msg_id" to msgId1,
            ),
        )
        assertNull(
            ServerDmHistoryClient.parseConversationList(
                Llsd.toXml(duplicatePayload).toByteArray(Charsets.UTF_8),
                agentId,
            ),
        )

        val mismatchedPayload = listOf(
            mapOf(
                "conversation_type" to "direct",
                "conversation_id" to "wrong_conversation_id",
                "other_participant_id" to peerId.toString(),
                "last_msg_id" to msgId2,
            ),
        )
        assertNull(
            ServerDmHistoryClient.parseConversationList(
                Llsd.toXml(mismatchedPayload).toByteArray(Charsets.UTF_8),
                agentId,
            ),
        )
    }

    @Test
    fun `parseHistoryPage validates descending UUIDv1 order, cursor echo, and returns chronological rows`() {
        val convId = ServerDmHistoryClient.directConversationId(agentId, peerId)
        val headPayload = mapOf(
            "conversation_id" to convId,
            "limit" to 100,
            "messages" to listOf(
                mapOf(
                    "conversation_id" to convId,
                    "msg_id" to msgId3,
                    "from_id" to agentId.toString(),
                    "from_name" to "Me Resident",
                    "message" to "On my way!",
                    "dialog" to 0,
                    "created_at" to "2026-11-24T18:31:00Z",
                ),
                mapOf(
                    "conversation_id" to convId,
                    "msg_id" to msgId2,
                    "from_id" to peerId.toString(),
                    "from_name" to "Aria Vance",
                    "message" to "See you at the sandbox?",
                    "dialog" to 0,
                    "created_at" to "2026-11-24T18:30:00",
                ),
            ),
        )
        val page = ServerDmHistoryClient.parseHistoryPage(
            bytes = Llsd.toXml(headPayload).toByteArray(Charsets.UTF_8),
            agentId = agentId,
            residentId = peerId,
            requestedCursor = null,
        )
        assertNotNull(page)
        assertFalse(page!!.terminal)
        assertEquals(msgId2, page.nextCursor)
        assertEquals(listOf(msgId2, msgId3), page.messages.map { it.msgId })
        assertEquals(listOf("See you at the sandbox?", "On my way!"), page.messages.map { it.message })
        assertTrue(page.messages[0].timestampMs < page.messages[1].timestampMs)

        // Older page with before_msg_id cursor echoed and strictly older message.
        val olderPayload = mapOf(
            "conversation_id" to convId,
            "limit" to 100,
            "before_msg_id" to msgId2,
            "messages" to listOf(
                mapOf(
                    "conversation_id" to convId,
                    "msg_id" to msgId1,
                    "from_id" to peerId.toString(),
                    "from_name" to "Aria Vance",
                    "message" to "Hey there",
                    "dialog" to 0,
                    "created_at" to "2026-11-24T18:25:00.500Z",
                ),
            ),
        )
        val olderPage = ServerDmHistoryClient.parseHistoryPage(
            bytes = Llsd.toXml(olderPayload).toByteArray(Charsets.UTF_8),
            agentId = agentId,
            residentId = peerId,
            requestedCursor = msgId2,
        )
        assertNotNull(olderPage)
        assertEquals(listOf(msgId1), olderPage!!.messages.map { it.msgId })
        assertEquals(msgId1, olderPage.nextCursor)

        // Terminal empty page clears nextCursor.
        val emptyPayload = mapOf(
            "conversation_id" to convId,
            "limit" to 100,
            "before_msg_id" to msgId1,
            "messages" to emptyList<Any>(),
        )
        val terminalPage = ServerDmHistoryClient.parseHistoryPage(
            bytes = Llsd.toXml(emptyPayload).toByteArray(Charsets.UTF_8),
            agentId = agentId,
            residentId = peerId,
            requestedCursor = msgId1,
        )
        assertNotNull(terminalPage)
        assertTrue(terminalPage!!.terminal)
        assertNull(terminalPage.nextCursor)
        assertTrue(terminalPage.messages.isEmpty())
    }

    @Test
    fun `fetchConversationSummaries and fetchHistoryPage enforce EndpointPolicy, byte cap, and silent degradation`() = runBlocking {
        val publicPolicy = EndpointPolicy.withResolver(allowsLocal = false) { host ->
            if (host == "sim.agni.lindenlab.com") {
                listOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
            } else {
                listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
            }
        }
        val recordedMaxBytes = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                recordedMaxBytes.set(maxResponseBytes)
                if (url.contains("error500")) return HttpResponse(500, ByteArray(0))
                if (url.contains("timeout")) throw IOException("Read timed out")
                if (url.contains("cancel")) throw CancellationException("Disconnected")
                return HttpResponse(200, Llsd.toXml(emptyList<Any>()).toByteArray(Charsets.UTF_8))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                recordedMaxBytes.set(maxResponseBytes)
                return HttpResponse(503, ByteArray(0))
            }
        }

        // Private loopback URL rejected by EndpointPolicy.PUBLIC_ONLY without calling HTTP.
        assertNull(
            ServerDmHistoryClient.fetchConversationSummaries(
                http = http,
                conversationsUrl = "http://127.0.0.1:9000/cap/convs",
                agentId = agentId,
                endpointPolicy = publicPolicy,
            ),
        )
        assertEquals(0, recordedMaxBytes.get())

        // Valid URL passes Caps.MAX_CAPABILITY_RESPONSE_BYTES and succeeds.
        val ok = ServerDmHistoryClient.fetchConversationSummaries(
            http = http,
            conversationsUrl = "https://sim.agni.lindenlab.com/cap/convs",
            agentId = agentId,
            endpointPolicy = publicPolicy,
        )
        assertNotNull(ok)
        assertEquals(Caps.MAX_CAPABILITY_RESPONSE_BYTES, recordedMaxBytes.get())

        // HTTP 500 and IOException degrade silently to null.
        assertNull(
            ServerDmHistoryClient.fetchConversationSummaries(
                http = http,
                conversationsUrl = "https://sim.agni.lindenlab.com/cap/error500",
                agentId = agentId,
                endpointPolicy = publicPolicy,
            ),
        )
        assertNull(
            ServerDmHistoryClient.fetchConversationSummaries(
                http = http,
                conversationsUrl = "https://sim.agni.lindenlab.com/cap/timeout",
                agentId = agentId,
                endpointPolicy = publicPolicy,
            ),
        )
        assertNull(
            ServerDmHistoryClient.fetchHistoryPage(
                http = http,
                historyUrl = "https://sim.agni.lindenlab.com/cap/history",
                agentId = agentId,
                residentId = peerId,
                endpointPolicy = publicPolicy,
            ),
        )

        // CancellationException must propagate for clean disconnect cancellation.
        var cancelled = false
        try {
            val _ = ServerDmHistoryClient.fetchConversationSummaries(
                http = http,
                conversationsUrl = "https://sim.agni.lindenlab.com/cap/cancel",
                agentId = agentId,
                endpointPolicy = publicPolicy,
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("CancellationException must propagate on disconnect", cancelled)
    }

    @Test
    fun `ChatHistoryDeduplicator deduplicates across timestamp skew and preserves genuine repeats 1-to-1`() {
        val imSession = Messages.imSessionId(agentId, peerId)
        val serverMsg = ChatEntry(
            id = -10L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Aria Vance",
            text = "Meet at  the sandbox!",
            sessionId = imSession,
            outgoing = false,
            timestampMs = 1_700_000_000_000L,
            peerName = "Aria Vance",
            isHistorical = true,
            serverMessageId = msgId1,
        )
        val localSkewedDuplicate = ChatEntry(
            id = -20L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Aria Vance",
            text = "  Meet at the sandbox! ",
            sessionId = imSession,
            outgoing = false,
            timestampMs = 1_700_000_045_000L, // 45s clock skew
            peerName = "Aria Vance",
            isHistorical = true,
        )
        val localGenuineSecond = ChatEntry(
            id = -21L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Aria Vance",
            text = "Meet at the sandbox!",
            sessionId = imSession,
            outgoing = false,
            timestampMs = 1_700_000_050_000L, // Second distinct occurrence within window
            peerName = "Aria Vance",
            isHistorical = true,
        )
        val merged = ChatHistoryDeduplicator.mergeImSources(
            primary = listOf(serverMsg),
            secondary = listOf(localSkewedDuplicate, localGenuineSecond),
        )
        assertEquals(2, merged.size)
        assertEquals(msgId1, merged[0].serverMessageId)
        assertEquals(-21L, merged[1].id)

        // Live ReadOfflineMsgs entry matching serverMsg suppresses the historical duplicate.
        val offlineLive = ChatEntry(
            id = 1L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Aria Vance",
            text = "Meet at the sandbox!",
            sessionId = imSession,
            outgoing = false,
            timestampMs = 1_700_000_002_000L,
            peerName = "Aria Vance",
            isHistorical = false,
        )
        val afterLive = ChatHistoryDeduplicator.filterHistoricalDuplicatesAgainstLive(
            historical = merged,
            live = listOf(offlineLive),
        )
        assertEquals(1, afterLive.size)
        assertEquals(-21L, afterLive.single().id)
    }

    @Test
    fun `ChatHistoryDeduplicator normalizeText matches legacy whitespace and newline collapsing`() {
        val legacyRegex = Regex("\\s+")
        fun legacyNormalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').trim().replace(legacyRegex, " ")

        val samples = listOf(
            "",
            "   ",
            "\r\n\t  \r ",
            "hello",
            "hello world",
            "  hello world  ",
            "hello  world",
            "hello   world   again",
            "line1\r\nline2\rline3\nline4",
            "  \tMeet\r\nat  \t the\nsandbox! \r\n",
            "a\tb\nc\rd\r\ne",
            "already normalized text 123",
        )
        for (sample in samples) {
            assertEquals("Mismatch for sample: ${sample.replace("\r", "\\r").replace("\n", "\\n")}", legacyNormalize(sample), ChatHistoryDeduplicator.normalizeText(sample))
        }
    }

    @Test
    fun `ChatHistoryDeduplicator matches brute-force reference semantics across randomized inputs`() {
        fun referenceMerge(
            primary: List<ChatEntry>,
            secondary: List<ChatEntry>,
            windowMs: Long,
        ): List<ChatEntry> {
            if (primary.isEmpty()) return secondary.sortedBy { it.timestampMs }
            if (secondary.isEmpty()) return primary.sortedBy { it.timestampMs }
            val merged = ArrayList<ChatEntry>(primary.size + secondary.size)
            val primaryIms = ArrayList<ChatEntry>()
            for (entry in primary) {
                merged.add(entry)
                if (entry.kind == ChatKind.IM) primaryIms.add(entry)
            }
            val consumed = BooleanArray(primaryIms.size)
            val matched = BooleanArray(secondary.size)
            for (sIdx in secondary.indices) {
                val sec = secondary[sIdx]
                val secId = sec.serverMessageId?.takeIf { it.isNotBlank() } ?: continue
                if (sec.kind != ChatKind.IM) continue
                val matchIdx = primaryIms.indices.firstOrNull { pIdx ->
                    !consumed[pIdx] && primaryIms[pIdx].serverMessageId == secId
                }
                if (matchIdx != null) {
                    consumed[matchIdx] = true
                    matched[sIdx] = true
                }
            }
            for (sIdx in secondary.indices) {
                if (matched[sIdx]) continue
                val sec = secondary[sIdx]
                if (sec.kind != ChatKind.IM) {
                    merged.add(sec)
                    continue
                }
                var bestIdx = -1
                var bestDelta = Long.MAX_VALUE
                for (pIdx in primaryIms.indices) {
                    if (consumed[pIdx]) continue
                    val pri = primaryIms[pIdx]
                    if (ChatHistoryDeduplicator.isDuplicateIm(pri, sec, windowMs)) {
                        val delta = kotlin.math.abs(pri.timestampMs - sec.timestampMs)
                        if (delta < bestDelta) {
                            bestDelta = delta
                            bestIdx = pIdx
                        }
                    }
                }
                if (bestIdx >= 0) {
                    consumed[bestIdx] = true
                    matched[sIdx] = true
                } else {
                    merged.add(sec)
                }
            }
            merged.sortWith(compareBy<ChatEntry> { it.timestampMs }.thenBy { it.id })
            return merged
        }

        val rng = java.util.Random(42L)
        val sessions = listOf(
            Messages.imSessionId(agentId, peerId),
            Messages.imSessionId(agentId, secondPeerId),
            null,
        )
        val texts = listOf("ok", "  ok ", "ok\r\n", "hello  world", "hello\tworld", "unique")
        val msgIds = listOf(null, "", "   ", msgId1, msgId2, msgId3, "srv-shared-1", "srv-shared-2")
        val kinds = listOf(ChatKind.IM, ChatKind.IM, ChatKind.IM, ChatKind.LOCAL, ChatKind.SYSTEM)
        val baseTs = 1_700_000_000_000L

        fun randomEntries(count: Int, idOffset: Long): List<ChatEntry> = List(count) { idx ->
            ChatEntry(
                id = idOffset - idx.toLong(),
                kind = kinds[rng.nextInt(kinds.size)],
                fromId = peerId,
                fromName = "Peer",
                text = texts[rng.nextInt(texts.size)],
                sessionId = sessions[rng.nextInt(sessions.size)],
                outgoing = rng.nextBoolean(),
                timestampMs = baseTs + (rng.nextInt(25) - 12) * 10_000L,
                isHistorical = true,
                serverMessageId = msgIds[rng.nextInt(msgIds.size)],
            )
        }

        for (windowMs in listOf(-1L, 0L, 10_000L, ChatHistoryDeduplicator.DEFAULT_TIMESTAMP_WINDOW_MS)) {
            repeat(15) { trial ->
                val primary = randomEntries(35, -1_000L * (trial + 1))
                val secondary = randomEntries(30, -50_000L * (trial + 1))
                val expected = referenceMerge(primary, secondary, windowMs)
                val actual = ChatHistoryDeduplicator.mergeImSources(primary, secondary, windowMs)
                assertEquals("mergeImSources mismatch on window=$windowMs trial=$trial", expected, actual)
            }
        }
    }

    @Test
    fun `ChatHistoryDeduplicator preserves edge-case semantics for ties, distinct serverMessageIds, repeats, and non-IMs`() {
        val imSession = Messages.imSessionId(agentId, peerId)
        val baseTs = 1_700_000_000_000L

        // Timestamp window boundary in isDuplicateIm
        val baseIm = ChatEntry(
            id = -1L,
            kind = ChatKind.IM,
            fromId = peerId,
            fromName = "Aria Vance",
            text = "Boundary check",
            sessionId = imSession,
            outgoing = false,
            timestampMs = baseTs,
            isHistorical = true,
        )
        assertTrue(
            ChatHistoryDeduplicator.isDuplicateIm(
                baseIm,
                baseIm.copy(id = -2L, timestampMs = baseTs + ChatHistoryDeduplicator.DEFAULT_TIMESTAMP_WINDOW_MS),
            ),
        )
        assertFalse(
            ChatHistoryDeduplicator.isDuplicateIm(
                baseIm,
                baseIm.copy(id = -3L, timestampMs = baseTs + ChatHistoryDeduplicator.DEFAULT_TIMESTAMP_WINDOW_MS + 1L),
            ),
        )

        // Distinct non-blank serverMessageIds never match heuristically even with identical text and timestamp.
        val serverA = baseIm.copy(id = -10L, text = "ok", timestampMs = baseTs, serverMessageId = msgId1)
        val serverB = baseIm.copy(id = -11L, text = "ok", timestampMs = baseTs, serverMessageId = msgId2)
        assertFalse(ChatHistoryDeduplicator.isDuplicateIm(serverA, serverB))

        val distinctIdMerged = ChatHistoryDeduplicator.mergeImSources(
            primary = listOf(serverA),
            secondary = listOf(serverB),
        )
        assertEquals(listOf(-11L, -10L), distinctIdMerged.map { it.id })

        val distinctIdFiltered = ChatHistoryDeduplicator.filterHistoricalDuplicatesAgainstLive(
            historical = listOf(serverA),
            live = listOf(serverB.copy(isHistorical = false)),
        )
        assertEquals(listOf(-10L), distinctIdFiltered.map { it.id })

        // Exact serverMessageId match takes precedence over a closer-timestamp heuristic candidate.
        val priExactId = baseIm.copy(
            id = -20L,
            text = "edited text",
            timestampMs = baseTs + 500_000L, // outside heuristic window
            serverMessageId = msgId3,
        )
        val priHeuristic = baseIm.copy(
            id = -21L,
            text = "hello",
            timestampMs = baseTs,
            serverMessageId = null,
        )
        val secExactId = baseIm.copy(
            id = -22L,
            text = "hello",
            timestampMs = baseTs,
            serverMessageId = msgId3,
        )
        val secHeuristic = baseIm.copy(
            id = -23L,
            text = "hello",
            timestampMs = baseTs + 1_000L,
            serverMessageId = null,
        )
        val precedenceMerged = ChatHistoryDeduplicator.mergeImSources(
            primary = listOf(priExactId, priHeuristic),
            secondary = listOf(secExactId, secHeuristic),
        )
        // secExactId consumes priExactId by serverMessageId, leaving priHeuristic to consume secHeuristic.
        assertEquals(listOf(-21L, -20L), precedenceMerged.map { it.id })

        // Clock-skew tie-breaking: equidistant primary entries break ties by lowest original primary index.
        val tieEarlier = baseIm.copy(id = -30L, text = "tie", timestampMs = baseTs - 10_000L)
        val tieLater = baseIm.copy(id = -31L, text = "tie", timestampMs = baseTs + 10_000L)
        val secMiddle = baseIm.copy(id = -32L, text = "tie", timestampMs = baseTs)
        val secCloserToEarlier = baseIm.copy(id = -33L, text = "tie", timestampMs = baseTs - 12_000L)
        val tieMerged = ChatHistoryDeduplicator.mergeImSources(
            primary = listOf(tieLater, tieEarlier), // tieLater is index 0, tieEarlier is index 1
            secondary = listOf(secMiddle, secCloserToEarlier),
        )
        // secMiddle ties between tieLater (idx 0) and tieEarlier (idx 1) -> consumes tieLater (idx 0);
        // secCloserToEarlier then consumes tieEarlier (idx 1).
        assertEquals(listOf(-30L, -31L), tieMerged.map { it.id })

        // Repeated identical text: 2 in primary, 3 in secondary -> 1-to-1 consumption leaves 3 total.
        val repPri = listOf(
            baseIm.copy(id = -40L, text = "ok", timestampMs = baseTs),
            baseIm.copy(id = -41L, text = "ok", timestampMs = baseTs + 5_000L),
        )
        val repSec = listOf(
            baseIm.copy(id = -42L, text = "  ok ", timestampMs = baseTs + 1_000L),
            baseIm.copy(id = -43L, text = "ok\r\n", timestampMs = baseTs + 6_000L),
            baseIm.copy(id = -44L, text = "ok", timestampMs = baseTs + 7_000L),
        )
        val repMerged = ChatHistoryDeduplicator.mergeImSources(primary = repPri, secondary = repSec)
        assertEquals(listOf(-40L, -41L, -44L), repMerged.map { it.id })

        // Non-IM entries pass through untouched in both mergeImSources and filterHistoricalDuplicatesAgainstLive.
        val localChatPri = ChatEntry(
            id = -50L,
            kind = ChatKind.LOCAL,
            fromId = peerId,
            fromName = "Aria Vance",
            text = "Local line",
            timestampMs = baseTs,
            isHistorical = true,
        )
        val localChatSec = localChatPri.copy(id = -51L)
        val systemSec = ChatEntry(
            id = -52L,
            kind = ChatKind.SYSTEM,
            fromId = null,
            fromName = "System",
            text = "Notice",
            timestampMs = baseTs + 1_000L,
            isHistorical = true,
        )
        val nonImMerged = ChatHistoryDeduplicator.mergeImSources(
            primary = listOf(localChatPri, baseIm),
            secondary = listOf(localChatSec, systemSec),
        )
        assertEquals(listOf(-51L, -50L, -1L, -52L), nonImMerged.map { it.id })

        val nonImFiltered = ChatHistoryDeduplicator.filterHistoricalDuplicatesAgainstLive(
            historical = listOf(localChatPri, baseIm, systemSec),
            live = listOf(localChatPri.copy(isHistorical = false), baseIm.copy(id = 100L, isHistorical = false)),
        )
        assertEquals(listOf(-50L, -52L), nonImFiltered.map { it.id })
    }

    @Test
    fun `ChatHistoryDeduplicator handles 2000-by-1000 merge and live filtering within tight latency budget`() {
        val threadCount = 20
        val sessions = List(threadCount) { idx ->
            val peer = UUID(0L, (idx + 100).toLong())
            peer to Messages.imSessionId(agentId, peer)
        }
        val baseTs = 1_700_000_000_000L

        val primary = ArrayList<ChatEntry>(2_000)
        for (i in 0 until 2_000) {
            val (peer, sessionId) = sessions[i % threadCount]
            // Mix unique messages with dense repeated "ok" messages to exercise bucket lookup & skip pointers.
            val text = if (i % 10 == 0) "ok" else "Server message #$i\r\nwith  spacing"
            primary.add(
                ChatEntry(
                    id = -(i + 1).toLong(),
                    kind = ChatKind.IM,
                    fromId = if (i % 2 == 0) peer else agentId,
                    fromName = "Peer ${i % threadCount}",
                    text = text,
                    sessionId = sessionId,
                    outgoing = i % 2 == 1,
                    timestampMs = baseTs + i * 1_000L,
                    isHistorical = true,
                    serverMessageId = "srv-msg-$i",
                ),
            )
        }

        val secondary = ArrayList<ChatEntry>(1_000)
        for (i in 0 until 1_000) {
            val (peer, sessionId) = sessions[i % threadCount]
            val isDuplicate = i < 700
            val text = when {
                !isDuplicate -> "Local-only message #$i"
                i % 10 == 0 -> "  ok  "
                else -> "Server message #$i with spacing"
            }
            secondary.add(
                ChatEntry(
                    id = -(10_000 + i).toLong(),
                    kind = ChatKind.IM,
                    fromId = if (i % 2 == 0) peer else agentId,
                    fromName = "Peer ${i % threadCount}",
                    text = text,
                    sessionId = sessionId,
                    outgoing = i % 2 == 1,
                    timestampMs = baseTs + i * 1_000L + 2_500L, // 2.5s skew
                    isHistorical = true,
                    serverMessageId = if (isDuplicate && i % 3 == 0) "srv-msg-$i" else null,
                ),
            )
        }

        val live = ArrayList<ChatEntry>(500)
        for (i in 1_500 until 2_000) {
            val (peer, sessionId) = sessions[i % threadCount]
            val text = if (i % 10 == 0) "ok" else "Server message #$i with spacing"
            live.add(
                ChatEntry(
                    id = (i + 1).toLong(),
                    kind = ChatKind.IM,
                    fromId = if (i % 2 == 0) peer else agentId,
                    fromName = "Peer ${i % threadCount}",
                    text = text,
                    sessionId = sessionId,
                    outgoing = i % 2 == 1,
                    timestampMs = baseTs + i * 1_000L + 1_000L,
                    isHistorical = false,
                ),
            )
        }

        // Warm up JIT before timing.
        val warmupMerged = ChatHistoryDeduplicator.mergeImSources(primary, secondary)
        val warmupFiltered = ChatHistoryDeduplicator.filterHistoricalDuplicatesAgainstLive(warmupMerged, live)
        assertEquals(2_300, warmupMerged.size)
        assertEquals(1_800, warmupFiltered.size)

        val startNanos = System.nanoTime()
        val merged = ChatHistoryDeduplicator.mergeImSources(primary, secondary)
        val filtered = ChatHistoryDeduplicator.filterHistoricalDuplicatesAgainstLive(merged, live)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertEquals(2_300, merged.size)
        assertEquals(1_800, filtered.size)
        assertTrue(
            "Expected indexed 2,000x1,000 merge + live filter to complete within 500ms, took ${elapsedMs}ms",
            elapsedMs < 500L,
        )
    }

    @Test
    fun `ViewerSession hydrateChatHistory deduplicates against live IMs and clearHistoricalChat wipes server DMs`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http = noHttp, scope = scope)
            val imSession = Messages.imSessionId(agentId, secondPeerId)

            val hist1 = ChatEntry(
                id = -100L,
                kind = ChatKind.IM,
                fromId = secondPeerId,
                fromName = "Kaelen Frost",
                text = "Sent from desktop",
                sessionId = imSession,
                outgoing = false,
                timestampMs = 1_700_000_100_000L,
                peerName = "Kaelen Frost",
                isHistorical = true,
                serverMessageId = msgId1,
            )
            session.hydrateChatHistory(listOf(hist1))
            assertEquals(1, session.chat.value.size)
            assertEquals(0, session.chatUnreadState.value.totalCount)

            // clearHistoricalChat strips hydrated server entries cleanly.
            session.clearHistoricalChat()
            assertTrue(session.chat.value.isEmpty())
            assertTrue(session.serverDmHistory.value.isEmpty())
            assertTrue(session.serverDmHasMore.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    private fun serverDmMsg(
        peer: UUID,
        msgId: String,
        fromId: UUID,
        fromName: String,
        text: String,
        timestampMs: Long,
    ): ServerDmMessage {
        val convId = ServerDmHistoryClient.directConversationId(agentId, peer)
        return ServerDmMessage(
            conversationId = convId,
            msgId = msgId,
            fromId = fromId,
            fromName = fromName,
            message = text,
            dialog = 0,
            createdAtIso = "2026-11-24T18:30:00Z",
            timestampMs = timestampMs,
            key = ServerDmHistoryClient.parseTimeUuid(msgId)!!,
        )
    }

    @Test
    fun `applyServerDmHistoryPage scopes merge to affected imSession, handles scrollback, and skips empty terminal pages`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http = noHttp, scope = scope)
            val peerASession = Messages.imSessionId(agentId, peerId)
            val peerBSession = Messages.imSessionId(agentId, secondPeerId)

            val localChat = ChatEntry(
                id = -1L,
                kind = ChatKind.LOCAL,
                fromId = null,
                fromName = "Bystander",
                text = "Local greeting",
                timestampMs = 1_000_000L,
                isHistorical = true,
            )
            val peerBLocalIm = ChatEntry(
                id = -2L,
                kind = ChatKind.IM,
                fromId = secondPeerId,
                fromName = "Kaelen Frost",
                text = "Unrelated peer IM",
                sessionId = peerBSession,
                outgoing = false,
                timestampMs = 2_000_000L,
                peerName = "Kaelen Frost",
                isHistorical = true,
            )
            val peerALocalOverlap = ChatEntry(
                id = -3L,
                kind = ChatKind.IM,
                fromId = peerId,
                fromName = "Aria Vance",
                text = "See you at the sandbox?",
                sessionId = peerASession,
                outgoing = false,
                timestampMs = 3_010_000L, // 10s skew against server msgId2
                peerName = "Aria Vance",
                isHistorical = true,
            )
            session.hydrateChatHistory(listOf(localChat, peerBLocalIm, peerALocalOverlap))

            val chatEmissions = AtomicInteger(0)
            val collector = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                var first = true
                session.chat.collect {
                    if (first) first = false else chatEmissions.incrementAndGet()
                }
            }
            try {
                // Page 1 (head) for peer A: msgId2 overlaps local IM, msgId3 is desktop-only.
                val convA = ServerDmHistoryClient.directConversationId(agentId, peerId)
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = ServerDmHistoryPage(
                        conversationId = convA,
                        residentId = peerId,
                        messages = listOf(
                            serverDmMsg(peerId, msgId2, peerId, "Aria Vance", "See you at the sandbox?", 3_000_000L),
                            serverDmMsg(peerId, msgId3, agentId, "Me", "On my way!", 4_000_000L),
                        ),
                        nextCursor = msgId2,
                        terminal = false,
                    ),
                )
                assertEquals(1, chatEmissions.get())
                val afterPage1 = session.chat.value
                assertEquals(4, afterPage1.size)
                assertSame("Local chat entry must stay untouched", localChat, afterPage1[0])
                assertSame("Unrelated peer B entry must stay untouched", peerBLocalIm, afterPage1[1])
                assertEquals(msgId2, afterPage1[2].serverMessageId)
                assertEquals(msgId3, afterPage1[3].serverMessageId)

                // Page 2 (scrollback) for peer A: older msgId1 merges chronologically before peerBLocalIm.
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = ServerDmHistoryPage(
                        conversationId = convA,
                        residentId = peerId,
                        messages = listOf(
                            serverDmMsg(peerId, msgId1, peerId, "Aria Vance", "Earlier scrollback msg", 1_500_000L),
                        ),
                        nextCursor = msgId1,
                        terminal = false,
                    ),
                )
                assertEquals(2, chatEmissions.get())
                val afterPage2 = session.chat.value
                assertEquals(
                    listOf("Local greeting", "Earlier scrollback msg", "Unrelated peer IM", "See you at the sandbox?", "On my way!"),
                    afterPage2.map { it.text },
                )
                assertSame(localChat, afterPage2[0])
                assertSame(peerBLocalIm, afterPage2[2])

                // Terminal empty page must NOT emit a redundant _chat update.
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = ServerDmHistoryPage(
                        conversationId = convA,
                        residentId = peerId,
                        messages = emptyList(),
                        nextCursor = null,
                        terminal = true,
                    ),
                )
                assertEquals(2, chatEmissions.get())
                assertEquals(false, session.serverDmHasMore.value[peerId])
            } finally {
                collector.cancel()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `hydrateChatHistory atomically preserves concurrently arrived server DMs regardless of arrival order`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val peerASession = Messages.imSessionId(agentId, peerId)
            val peerBSession = Messages.imSessionId(agentId, secondPeerId)
            val convA = ServerDmHistoryClient.directConversationId(agentId, peerId)

            val localEntries = listOf(
                ChatEntry(
                    id = -10L,
                    kind = ChatKind.LOCAL,
                    fromId = null,
                    fromName = "Bystander",
                    text = "Local chat line",
                    timestampMs = 1_000_000L,
                    isHistorical = true,
                ),
                ChatEntry(
                    id = -11L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Aria Vance",
                    text = "Local-only older IM",
                    sessionId = peerASession,
                    outgoing = false,
                    timestampMs = 1_500_000L,
                    peerName = "Aria Vance",
                    isHistorical = true,
                ),
                ChatEntry(
                    id = -12L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Aria Vance",
                    text = "Overlapping IM",
                    sessionId = peerASession,
                    outgoing = false,
                    timestampMs = 2_015_000L, // 15s skew against server msgId1
                    peerName = "Aria Vance",
                    isHistorical = true,
                ),
                ChatEntry(
                    id = -13L,
                    kind = ChatKind.IM,
                    fromId = secondPeerId,
                    fromName = "Kaelen Frost",
                    text = "Other peer local IM",
                    sessionId = peerBSession,
                    outgoing = false,
                    timestampMs = 2_500_000L,
                    peerName = "Kaelen Frost",
                    isHistorical = true,
                ),
            )
            val serverPage = ServerDmHistoryPage(
                conversationId = convA,
                residentId = peerId,
                messages = listOf(
                    serverDmMsg(peerId, msgId1, peerId, "Aria Vance", "Overlapping IM", 2_000_000L),
                    serverDmMsg(peerId, msgId2, agentId, "Me", "Desktop-only reply", 3_000_000L),
                ),
                nextCursor = null,
                terminal = true,
            )

            // Order 1: Server DM page arrives FIRST, then hydrateChatHistory completes concurrently.
            val serverFirst = createTestViewerSession(http = noHttp, scope = scope)
            serverFirst.applyServerDmHistoryPage(agentId, serverPage)
            serverFirst.hydrateChatHistory(localEntries)

            // Order 2: hydrateChatHistory completes FIRST, then server DM page arrives.
            val localFirst = createTestViewerSession(http = noHttp, scope = scope)
            localFirst.hydrateChatHistory(localEntries)
            localFirst.applyServerDmHistoryPage(agentId, serverPage)

            assertEquals(
                listOf("Local chat line", "Local-only older IM", "Overlapping IM", "Other peer local IM", "Desktop-only reply"),
                serverFirst.chat.value.map { it.text },
            )
            assertEquals(
                localFirst.chat.value.map { Triple(it.kind, it.text, it.serverMessageId) },
                serverFirst.chat.value.map { Triple(it.kind, it.text, it.serverMessageId) },
            )
            // Overlapping IM kept the authoritative server entry (serverMessageId == msgId1).
            val overlapEntry = serverFirst.chat.value.first { it.text == "Overlapping IM" }
            assertEquals(msgId1, overlapEntry.serverMessageId)

            // Toggling server DM sync off strips server entries while keeping local entries, and
            // re-hydrating local logs restores the local copy of "Overlapping IM".
            serverFirst.setServerDmSyncEnabled(false)
            assertFalse(serverFirst.chat.value.any { it.serverMessageId != null })
            assertEquals(
                listOf("Local chat line", "Local-only older IM", "Other peer local IM"),
                serverFirst.chat.value.map { it.text },
            )
            serverFirst.hydrateChatHistory(localEntries)
            assertEquals(
                listOf("Local chat line", "Local-only older IM", "Overlapping IM", "Other peer local IM"),
                serverFirst.chat.value.map { it.text },
            )
            assertNull(serverFirst.chat.value.first { it.text == "Overlapping IM" }.serverMessageId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `applyServerDmHistoryPage and hydrateChatHistory never leak or preserve server DMs when sync is disabled`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http = noHttp, scope = scope)
            val peerASession = Messages.imSessionId(agentId, peerId)
            val convA = ServerDmHistoryClient.directConversationId(agentId, peerId)

            val serverPage = ServerDmHistoryPage(
                conversationId = convA,
                residentId = peerId,
                messages = listOf(
                    serverDmMsg(peerId, msgId1, peerId, "Aria Vance", "Leaked server DM", 2_000_000L),
                ),
                nextCursor = msgId1,
                terminal = false,
            )
            val localIm = ChatEntry(
                id = -42L,
                kind = ChatKind.IM,
                fromId = peerId,
                fromName = "Aria Vance",
                text = "Local IM only",
                sessionId = peerASession,
                outgoing = false,
                timestampMs = 1_500_000L,
                peerName = "Aria Vance",
                isHistorical = true,
            )

            // Disable sync and attempt to apply an in-flight server DM page: must no-op cleanly.
            session.setServerDmSyncEnabled(false)
            session.applyServerDmHistoryPage(agentId, serverPage)

            assertTrue("serverDmHistory must remain empty when sync is disabled", session.serverDmHistory.value.isEmpty())
            assertTrue("serverDmHasMore must remain empty when sync is disabled", session.serverDmHasMore.value.isEmpty())
            assertTrue("chat must not contain server DMs when sync is disabled", session.chat.value.isEmpty())

            // Hydrating local history while sync is disabled must not preserve any server DMs.
            session.hydrateChatHistory(listOf(localIm))
            assertEquals(listOf("Local IM only"), session.chat.value.map { it.text })
            assertFalse(session.chat.value.any { it.serverMessageId != null })

            // Enable, apply a server DM, then disable and re-hydrate: server DM must stay gone.
            session.setServerDmSyncEnabled(true)
            session.applyServerDmHistoryPage(agentId, serverPage)
            assertTrue(session.chat.value.any { it.serverMessageId == msgId1 })

            session.setServerDmSyncEnabled(false)
            session.applyServerDmHistoryPage(agentId, serverPage)
            session.hydrateChatHistory(listOf(localIm))

            assertTrue(session.serverDmHistory.value.isEmpty())
            assertEquals(listOf("Local IM only"), session.chat.value.map { it.text })
            assertFalse(session.chat.value.any { it.serverMessageId != null })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `concurrent applyServerDmHistoryPage vs setServerDmSyncEnabled false never leaks server DM state`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http = noHttp, scope = scope)
            val agentId = UUID.fromString("11111111-1111-4111-8111-111111111111")
            val peerId = UUID.fromString("22222222-2222-4222-8222-222222222222")
            val convId = ServerDmHistoryClient.directConversationId(agentId, peerId)
            val localEntry = ChatEntry(
                id = -100L,
                kind = ChatKind.LOCAL,
                fromId = peerId,
                fromName = "Bystander",
                text = "Local baseline",
                sessionId = null,
                outgoing = false,
                timestampMs = 1_000_000L,
                isHistorical = true,
            )

            val iterations = 250
            repeat(iterations) { idx ->
                session.setServerDmSyncEnabled(true)
                session.hydrateChatHistory(listOf(localEntry))
                val msgId = testTimeUuid(idx)
                val terminal = (idx % 2 == 1)
                val page = ServerDmHistoryPage(
                    conversationId = convId,
                    residentId = peerId,
                    messages = listOf(
                        serverDmMsg(peerId, msgId, peerId, "Aria Vance", "Race message $idx", 2_000_000L + idx),
                    ),
                    nextCursor = if (terminal) null else msgId,
                    terminal = terminal,
                )

                val barrier = java.util.concurrent.CyclicBarrier(2)
                val applyFuture = executor.submit {
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    session.applyServerDmHistoryPage(agentId, page)
                }
                val disableFuture = executor.submit {
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    session.setServerDmSyncEnabled(false)
                }

                applyFuture.get(5, java.util.concurrent.TimeUnit.SECONDS)
                disableFuture.get(5, java.util.concurrent.TimeUnit.SECONDS)

                assertFalse("Iteration $idx: sync must be disabled", session.serverDmSyncEnabled.value)
                assertTrue(
                    "Iteration $idx: serverDmHistory must be empty after disable",
                    session.serverDmHistory.value.isEmpty(),
                )
                assertTrue(
                    "Iteration $idx: serverDmHasMore must be empty after disable",
                    session.serverDmHasMore.value.isEmpty(),
                )
                assertEquals(
                    "Iteration $idx: serverDmCursors must be empty after disable",
                    0,
                    session.serverDmCursorCount,
                )
                assertEquals(
                    "Iteration $idx: serverDmTerminalPeers must be empty after disable",
                    0,
                    session.serverDmTerminalPeerCount,
                )
                assertFalse(
                    "Iteration $idx: _chat must not contain leaked server DMs after disable",
                    session.chat.value.any { it.serverMessageId != null },
                )
                assertEquals(
                    "Iteration $idx: local chat entry must be preserved",
                    listOf("Local baseline"),
                    session.chat.value.map { it.text },
                )
            }
        } finally {
            val _ = executor.shutdownNow()
            scope.cancel()
        }
    }

    private fun testPeerId(index: Int): UUID = UUID.fromString("44444444-4444-4444-8444-%012x".format(index + 1))

    private fun testTimeUuid(index: Int): String = "%08x-0000-11f1-8000-%012x".format(index + 1, index + 1)

    private fun conversationsXml(me: UUID, peers: List<UUID>): ByteArray {
        val payload = peers.mapIndexed { idx, peer ->
            mapOf(
                "conversation_type" to "direct",
                "conversation_id" to ServerDmHistoryClient.directConversationId(me, peer),
                "other_participant_id" to peer.toString(),
                "last_msg_id" to testTimeUuid(idx),
            )
        }
        return Llsd.toXml(payload).toByteArray(Charsets.UTF_8)
    }

    private fun historyPageXml(
        me: UUID,
        peer: UUID,
        idx: Int,
        limit: Int = ServerDmHistoryClient.DEFAULT_PAGE_LIMIT,
    ): ByteArray {
        val convId = ServerDmHistoryClient.directConversationId(me, peer)
        val payload = mapOf(
            "conversation_id" to convId,
            "limit" to limit,
            "messages" to listOf(
                mapOf(
                    "conversation_id" to convId,
                    "msg_id" to testTimeUuid(idx),
                    "from_id" to peer.toString(),
                    "from_name" to "Peer $idx",
                    "message" to "Hello from peer $idx",
                    "dialog" to 0,
                    "created_at" to "2026-11-24T18:%02d:00Z".format(idx % 60),
                ),
            ),
        )
        return Llsd.toXml(payload).toByteArray(Charsets.UTF_8)
    }

    private fun extractRequestedConversationId(body: ByteArray): String {
        val parsed = Llsd.parseXml(body) as Map<*, *>
        return parsed["conversation_id"] as String
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `fetchInitialServerDmHistory bounds concurrency, runs in parallel waves, and emits once`() = runTest {
        val threadCount = ViewerSession.MAX_INITIAL_SERVER_DM_THREADS
        val peers = (0 until threadCount).map { testPeerId(it) }
        val peerByConvId = peers.withIndex().associate { (idx, peer) ->
            ServerDmHistoryClient.directConversationId(agentId, peer) to (idx to peer)
        }
        val convUrl = "https://sim.agni.lindenlab.com/cap/convs"
        val histUrl = "https://sim.agni.lindenlab.com/cap/history"
        val perRequestDelayMs = 100L

        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val postCalls = AtomicInteger(0)

        val mockHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, conversationsXml(agentId, peers))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = postCalls.incrementAndGet()
                val active = inFlight.incrementAndGet()
                val _ = maxInFlight.accumulateAndGet(active, ::maxOf)
                try {
                    delay(perRequestDelayMs)
                    val convId = extractRequestedConversationId(body)
                    val (idx, peer) = peerByConvId.getValue(convId)
                    return HttpResponse(200, historyPageXml(agentId, peer, idx))
                } finally {
                    val _ = inFlight.decrementAndGet()
                }
            }
        }

        val session = createTestViewerSession(http = mockHttp, scope = backgroundScope)
        session.configureConnectedForServerDmTest(agentId = agentId)

        val historyEmissions = AtomicInteger(0)
        val hasMoreEmissions = AtomicInteger(0)
        val chatEmissions = AtomicInteger(0)
        val collectorDispatcher = UnconfinedTestDispatcher(testScheduler)
        val historyCollector = backgroundScope.launch(collectorDispatcher) {
            session.serverDmHistory.drop(1).collect { val _ = historyEmissions.incrementAndGet() }
        }
        val hasMoreCollector = backgroundScope.launch(collectorDispatcher) {
            session.serverDmHasMore.drop(1).collect { val _ = hasMoreEmissions.incrementAndGet() }
        }
        val chatCollector = backgroundScope.launch(collectorDispatcher) {
            session.chat.drop(1).collect { val _ = chatEmissions.incrementAndGet() }
        }

        val startVirtualMs = currentTime
        session.fetchInitialServerDmHistory(
            conversationsUrl = convUrl,
            historyUrl = histUrl,
            me = agentId,
        )
        val elapsedVirtualMs = currentTime - startVirtualMs

        historyCollector.cancel()
        hasMoreCollector.cancel()
        chatCollector.cancel()

        assertEquals(threadCount, postCalls.get())
        assertEquals(
            "Peak concurrent fetchHistoryPage calls must equal SERVER_DM_FETCH_CONCURRENCY",
            ViewerSession.SERVER_DM_FETCH_CONCURRENCY,
            maxInFlight.get(),
        )
        val expectedWaves = (threadCount + ViewerSession.SERVER_DM_FETCH_CONCURRENCY - 1) / ViewerSession.SERVER_DM_FETCH_CONCURRENCY
        assertEquals(
            "20 threads must complete in ceil(20 / SERVER_DM_FETCH_CONCURRENCY) wave times",
            expectedWaves * perRequestDelayMs,
            elapsedVirtualMs,
        )
        assertEquals("_serverDmHistory must emit once for the entire initial batch", 1, historyEmissions.get())
        assertEquals("_serverDmHasMore must emit once for the entire initial batch", 1, hasMoreEmissions.get())
        assertEquals("_chat must emit once for the entire initial batch", 1, chatEmissions.get())
        assertEquals(peers.toSet(), session.serverDmHistory.value.keys)
        assertEquals(threadCount, session.chat.value.size)
    }

    @Test
    fun `fetchInitialServerDmHistory filters muted residents upfront before launching HTTP requests`() = runTest {
        val peers = (0 until 6).map { testPeerId(it) }
        val mutedPeers = setOf(peers[1], peers[4])
        val unmutedPeers = peers.filterNot { it in mutedPeers }
        val peerByConvId = peers.withIndex().associate { (idx, peer) ->
            ServerDmHistoryClient.directConversationId(agentId, peer) to (idx to peer)
        }
        val requestedConvIds = Collections.synchronizedList(mutableListOf<String>())

        val mockHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, conversationsXml(agentId, peers))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val convId = extractRequestedConversationId(body)
                val _ = requestedConvIds.add(convId)
                val (idx, peer) = peerByConvId.getValue(convId)
                return HttpResponse(200, historyPageXml(agentId, peer, idx))
            }
        }

        val session = createTestViewerSession(http = mockHttp, scope = backgroundScope)
        session.configureConnectedForServerDmTest(agentId = agentId, mutedIds = mutedPeers)

        session.fetchInitialServerDmHistory(
            conversationsUrl = "https://sim.agni.lindenlab.com/cap/convs",
            historyUrl = "https://sim.agni.lindenlab.com/cap/history",
            me = agentId,
        )

        val mutedConvIds = mutedPeers.map { ServerDmHistoryClient.directConversationId(agentId, it) }.toSet()
        assertTrue("Muted residents must never trigger fetchHistoryPage requests", requestedConvIds.none { it in mutedConvIds })
        assertEquals(unmutedPeers.size, requestedConvIds.size)
        assertEquals(unmutedPeers.toSet(), session.serverDmHistory.value.keys)
        assertEquals(unmutedPeers.size, session.chat.value.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `fetchInitialServerDmHistory isolates per-thread failures without aborting sibling fetches`() = runTest {
        val peers = (0 until 10).map { testPeerId(it) }
        val peerByConvId = peers.withIndex().associate { (idx, peer) ->
            ServerDmHistoryClient.directConversationId(agentId, peer) to (idx to peer)
        }
        val failingIndices = setOf(1, 3, 5, 7)

        val mockHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, conversationsXml(agentId, peers))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val convId = extractRequestedConversationId(body)
                val (idx, peer) = peerByConvId.getValue(convId)
                return when (idx) {
                    1 -> HttpResponse(500, ByteArray(0))
                    3 -> throw IOException("Read timed out")
                    5 -> HttpResponse(200, "<not-valid-llsd".toByteArray(Charsets.UTF_8))
                    7 -> throw IllegalStateException("Unexpected error")
                    else -> HttpResponse(200, historyPageXml(agentId, peer, idx))
                }
            }
        }

        val session = createTestViewerSession(http = mockHttp, scope = backgroundScope)
        session.configureConnectedForServerDmTest(agentId = agentId)

        val historyEmissions = AtomicInteger(0)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            session.serverDmHistory.drop(1).collect { val _ = historyEmissions.incrementAndGet() }
        }

        session.fetchInitialServerDmHistory(
            conversationsUrl = "https://sim.agni.lindenlab.com/cap/convs",
            historyUrl = "https://sim.agni.lindenlab.com/cap/history",
            me = agentId,
        )
        collector.cancel()

        val expectedHealthyPeers = peers.filterIndexed { idx, _ -> idx !in failingIndices }.toSet()
        assertEquals(1, historyEmissions.get())
        assertEquals(expectedHealthyPeers, session.serverDmHistory.value.keys)
        assertEquals(expectedHealthyPeers.size, session.chat.value.size)
    }

    @Test
    fun `disabling sync or disconnecting mid-sync cancels in-flight fetches and leaves history empty`() = runBlocking {
        suspend fun verifyMidSyncCancellation(triggerCancel: suspend (ViewerSession) -> Unit) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val peers = (0 until ViewerSession.MAX_INITIAL_SERVER_DM_THREADS).map { testPeerId(it) }
                val inFlight = AtomicInteger(0)
                val cancelled = AtomicInteger(0)
                val firstWaveActive = CompletableDeferred<Unit>()
                val holdGate = CompletableDeferred<Unit>()
                val allExited = CompletableDeferred<Unit>()

                val mockHttp = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = HttpResponse(200, conversationsXml(agentId, peers))

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        val active = inFlight.incrementAndGet()
                        if (active >= ViewerSession.SERVER_DM_FETCH_CONCURRENCY) {
                            val _ = firstWaveActive.complete(Unit)
                        }
                        try {
                            holdGate.await()
                            return HttpResponse(200, ByteArray(0))
                        } catch (e: CancellationException) {
                            val _ = cancelled.incrementAndGet()
                            throw e
                        } finally {
                            if (inFlight.decrementAndGet() == 0 && firstWaveActive.isCompleted) {
                                val _ = allExited.complete(Unit)
                            }
                        }
                    }
                }

                val session = createTestViewerSession(http = mockHttp, scope = scope)
                session.configureConnectedForServerDmTest(agentId = agentId)
                session.launchServerDmHistoryHydration(
                    mapOf(
                        Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS to "https://sim.agni.lindenlab.com/cap/convs",
                        Caps.CAP_PERSISTENT_CHAT_HISTORY to "https://sim.agni.lindenlab.com/cap/history",
                    ),
                )

                withTimeout(2_000L) { firstWaveActive.await() }
                triggerCancel(session)
                withTimeout(2_000L) { allExited.await() }

                assertTrue(
                    "All in-flight wave fetches must be cancelled, got ${cancelled.get()}",
                    cancelled.get() >= ViewerSession.SERVER_DM_FETCH_CONCURRENCY,
                )
                assertTrue("serverDmHistory must remain empty after mid-sync cancel", session.serverDmHistory.value.isEmpty())
                assertTrue("chat must remain empty after mid-sync cancel", session.chat.value.isEmpty())
            } finally {
                scope.cancel()
            }
        }

        verifyMidSyncCancellation { session -> session.setServerDmSyncEnabled(false) }
        verifyMidSyncCancellation { session -> session.logout() }
    }

    private fun extractRequestedLimit(body: ByteArray): Int {
        val parsed = Llsd.parseXml(body) as Map<*, *>
        return parsed["limit"] as Int
    }

    private fun syntheticServerDmPage(
        me: UUID,
        peer: UUID,
        messageCount: Int,
        msgIndexBase: Int,
        terminal: Boolean = false,
    ): app.linkpoint.core.net.ServerDmHistoryPage {
        val convId = ServerDmHistoryClient.directConversationId(me, peer)
        val msgs = (0 until messageCount).map { offset ->
            val idIndex = msgIndexBase + offset
            val msgId = testTimeUuid(idIndex)
            app.linkpoint.core.net.ServerDmMessage(
                conversationId = convId,
                msgId = msgId,
                fromId = peer,
                fromName = "Peer $peer",
                message = "Msg #$idIndex",
                dialog = 0,
                createdAtIso = "2026-11-24T18:00:00Z",
                timestampMs = 1_700_000_000_000L + idIndex * 1_000L,
                key = ServerDmHistoryClient.parseTimeUuid(msgId)!!,
            )
        }
        return app.linkpoint.core.net.ServerDmHistoryPage(
            conversationId = convId,
            residentId = peer,
            messages = msgs,
            nextCursor = if (terminal) null else msgs.firstOrNull()?.msgId,
            terminal = terminal,
        )
    }

    @Test
    fun `fetchInitialServerDmHistory respects CONSTRAINED tier thread count and page limit`() = runTest {
        val allPeers = (0 until 20).map { testPeerId(it) }
        val peerByConvId = allPeers.withIndex().associate { (idx, peer) ->
            ServerDmHistoryClient.directConversationId(agentId, peer) to (idx to peer)
        }
        val requestedLimits = Collections.synchronizedList(mutableListOf<Int>())
        val requestedConvIds = Collections.synchronizedList(mutableListOf<String>())

        val mockHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, conversationsXml(agentId, allPeers))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val convId = extractRequestedConversationId(body)
                val limit = extractRequestedLimit(body)
                val _ = requestedConvIds.add(convId)
                val _ = requestedLimits.add(limit)
                val (idx, peer) = peerByConvId.getValue(convId)
                return HttpResponse(200, historyPageXml(agentId, peer, idx, limit = limit))
            }
        }

        val session = createTestViewerSession(
            http = mockHttp,
            scope = backgroundScope,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        session.configureConnectedForServerDmTest(agentId = agentId)

        session.fetchInitialServerDmHistory(
            conversationsUrl = "https://sim.agni.lindenlab.com/cap/convs",
            historyUrl = "https://sim.agni.lindenlab.com/cap/history",
            me = agentId,
        )

        val expectedThreads = DeviceTierDefaults.CONSTRAINED.serverDmInitialPrefetchThreads
        val expectedLimit = DeviceTierDefaults.CONSTRAINED.serverDmPageLimit
        assertEquals(expectedThreads, requestedConvIds.size)
        assertTrue(
            "Every constrained login fetch must use CONSTRAINED page limit ($expectedLimit)",
            requestedLimits.all { it == expectedLimit },
        )
        // conversationsXml assigns increasing UUIDv1 timestamps by index, so the last N peers are newest.
        val expectedNewestPeers = allPeers.takeLast(expectedThreads).toSet()
        assertEquals(expectedNewestPeers, session.serverDmHistory.value.keys)
    }

    @Test
    fun `server DM cache enforces LRU peer cap, recency touch, companion cleanup, and evicted peer reload`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val maxPeers = DeviceTierDefaults.CONSTRAINED.serverDmMaxRetainedPeers
            val peers = (0 until maxPeers + 2).map { testPeerId(it) }
            val peerByConvId = peers.withIndex().associate { (idx, peer) ->
                ServerDmHistoryClient.directConversationId(agentId, peer) to (idx to peer)
            }
            val requestedLimits = Collections.synchronizedList(mutableListOf<Int>())
            val reloadedSignal = CompletableDeferred<Unit>()
            val postCount = AtomicInteger(0)

            val mockHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    val _ = postCount.incrementAndGet()
                    val limit = extractRequestedLimit(body)
                    val _ = requestedLimits.add(limit)
                    val convId = extractRequestedConversationId(body)
                    val (idx, peer) = peerByConvId.getValue(convId)
                    return HttpResponse(200, historyPageXml(agentId, peer, idx, limit = limit)).also {
                        val _ = reloadedSignal.complete(Unit)
                    }
                }
            }

            val session = createTestViewerSession(
                http = mockHttp,
                scope = scope,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            session.configureConnectedForServerDmTest(
                agentId = agentId,
                capabilities = mapOf(Caps.CAP_PERSISTENT_CHAT_HISTORY to "https://sim.agni.lindenlab.com/cap/history"),
            )

            // Populate exactly maxPeers peers (peer 1 marked terminal, others with cursors).
            for (i in 0 until maxPeers) {
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = syntheticServerDmPage(
                        me = agentId,
                        peer = peers[i],
                        messageCount = 2,
                        msgIndexBase = i * 10,
                        terminal = (i == 1),
                    ),
                )
            }
            assertEquals(maxPeers, session.serverDmHistory.value.size)
            assertTrue(session.isServerDmTerminalPeer(peers[1]))
            assertTrue(session.hasServerDmCursor(peers[0]))

            // Touch peers[0] (oldest LRU) via ensureServerDmThreadLoaded: must NOT fetch, must promote to MRU.
            session.ensureServerDmThreadLoaded(peers[0])
            assertEquals("Cached peer must not trigger HTTP fetch", 0, postCount.get())

            // Adding a new peer exceeds maxPeers -> peers[1] (now oldest LRU) must be evicted, peers[0] retained.
            session.applyServerDmHistoryPage(
                me = agentId,
                page = syntheticServerDmPage(
                    me = agentId,
                    peer = peers[maxPeers],
                    messageCount = 2,
                    msgIndexBase = maxPeers * 10,
                    terminal = false,
                ),
            )
            assertEquals(maxPeers, session.serverDmHistory.value.size)
            assertTrue("Touched peer must be retained", peers[0] in session.serverDmHistory.value)
            assertFalse("Least recently used peer must be evicted", peers[1] in session.serverDmHistory.value)
            assertFalse("Evicted peer must be removed from serverDmHasMore", peers[1] in session.serverDmHasMore.value)
            assertFalse("Evicted peer must be removed from serverDmCursors", session.hasServerDmCursor(peers[1]))
            assertFalse("Evicted peer must be removed from serverDmTerminalPeers", session.isServerDmTerminalPeer(peers[1]))

            // Reopening evicted peer[1] via ensureServerDmThreadLoaded must re-fetch with tier page limit.
            session.ensureServerDmThreadLoaded(peers[1])
            withTimeout(2_000L) { reloadedSignal.await() }
            // Wait for applyServerDmHistoryPage to finish publishing.
            withTimeout(2_000L) {
                val _ = session.serverDmHistory.first { peers[1] in it }
            }
            assertEquals(1, postCount.get())
            assertEquals(listOf(DeviceTierDefaults.CONSTRAINED.serverDmPageLimit), requestedLimits)
            assertTrue(peers[1] in session.serverDmHistory.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `applyServerDmHistoryPage enforces per-peer and total message caps with companion cleanup`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(
                http = noHttp,
                scope = scope,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            session.configureConnectedForServerDmTest(agentId = agentId)

            val maxPerPeer = DeviceTierDefaults.CONSTRAINED.serverDmMaxMessagesPerPeer
            val maxTotal = DeviceTierDefaults.CONSTRAINED.serverDmMaxTotalMessages

            // 1. Single peer with > maxPerPeer messages gets trimmed to newest maxPerPeer messages.
            val peer0 = testPeerId(0)
            val oversizedCount = maxPerPeer + 25
            session.applyServerDmHistoryPage(
                me = agentId,
                page = syntheticServerDmPage(me = agentId, peer = peer0, messageCount = oversizedCount, msgIndexBase = 0),
            )
            val retained0 = session.serverDmHistory.value.getValue(peer0)
            assertEquals(maxPerPeer, retained0.size)
            assertEquals(testTimeUuid(oversizedCount - maxPerPeer), retained0.first().msgId)
            assertEquals(testTimeUuid(oversizedCount - 1), retained0.last().msgId)

            // 2. Adding enough peers at maxPerPeer each to exceed maxTotal evicts oldest peers so total <= maxTotal.
            val peersNeededToExceedTotal = (maxTotal / maxPerPeer) + 2
            val allPeers = (0 until peersNeededToExceedTotal).map { testPeerId(it) }
            for (i in 1 until peersNeededToExceedTotal) {
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = syntheticServerDmPage(
                        me = agentId,
                        peer = allPeers[i],
                        messageCount = maxPerPeer,
                        msgIndexBase = i * 1_000,
                    ),
                )
            }
            val totalRetained = session.serverDmHistory.value.values.sumOf { it.size }
            assertTrue("Total retained messages ($totalRetained) must not exceed $maxTotal", totalRetained <= maxTotal)
            assertFalse("Oldest peer must be evicted under total message cap", peer0 in session.serverDmHistory.value)
            assertFalse(session.hasServerDmCursor(peer0))
            assertFalse(peer0 in session.serverDmHasMore.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `applyDeviceTier downgrade to CONSTRAINED trims populated serverDmHistory and companion maps`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(
                http = noHttp,
                scope = scope,
                deviceTier = DeviceTier.STANDARD,
            )
            session.configureConnectedForServerDmTest(agentId = agentId)

            val peers = (0 until 12).map { testPeerId(it) }
            for (i in peers.indices) {
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = syntheticServerDmPage(
                        me = agentId,
                        peer = peers[i],
                        messageCount = 80,
                        msgIndexBase = i * 1_000,
                        terminal = (i % 2 == 0),
                    ),
                )
            }
            assertEquals(12, session.serverDmHistory.value.size)
            assertEquals(960, session.serverDmHistory.value.values.sumOf { it.size })

            session.applyDeviceTier(DeviceTier.CONSTRAINED)

            val constrained = DeviceTierDefaults.CONSTRAINED
            assertEquals(constrained.serverDmInitialPrefetchThreads, session.currentServerDmInitialPrefetchThreads)
            assertEquals(constrained.serverDmPageLimit, session.currentServerDmPageLimit)
            assertEquals(constrained.serverDmMaxRetainedPeers, session.currentServerDmMaxRetainedPeers)
            assertEquals(constrained.serverDmMaxMessagesPerPeer, session.currentServerDmMaxMessagesPerPeer)
            assertEquals(constrained.serverDmMaxTotalMessages, session.currentServerDmMaxTotalMessages)

            val after = session.serverDmHistory.value
            assertTrue("Retained peers (${after.size}) must be <= ${constrained.serverDmMaxRetainedPeers}", after.size <= constrained.serverDmMaxRetainedPeers)
            assertTrue(
                "Every retained peer must have <= ${constrained.serverDmMaxMessagesPerPeer} messages",
                after.values.all { it.size <= constrained.serverDmMaxMessagesPerPeer },
            )
            val totalAfter = after.values.sumOf { it.size }
            assertTrue("Total messages ($totalAfter) must be <= ${constrained.serverDmMaxTotalMessages}", totalAfter <= constrained.serverDmMaxTotalMessages)

            // Every evicted peer must be cleaned from companion maps.
            for (peer in peers) {
                if (peer !in after) {
                    assertFalse(peer in session.serverDmHasMore.value)
                    assertFalse(session.hasServerDmCursor(peer))
                    assertFalse(session.isServerDmTerminalPeer(peer))
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `trimNavigationCaches trims server DM caches by tier, protects in-flight fetches, preserves live chat, and allows reload`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val peers = (0 until 6).map { testPeerId(it) }
            val peerByConvId = peers.withIndex().associate { (idx, peer) ->
                ServerDmHistoryClient.directConversationId(agentId, peer) to (idx to peer)
            }
            val inFlightStarted = CompletableDeferred<Unit>()
            val releaseInFlight = CompletableDeferred<Unit>()
            val reloadCompleted = CompletableDeferred<Unit>()
            val postCount = AtomicInteger(0)

            val mockHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    val callNum = postCount.incrementAndGet()
                    val convId = extractRequestedConversationId(body)
                    val (idx, peer) = peerByConvId.getValue(convId)
                    if (callNum == 1) {
                        val _ = inFlightStarted.complete(Unit)
                        releaseInFlight.await()
                        // Return terminal empty older page for the in-flight older request.
                        val emptyPayload = mapOf(
                            "conversation_id" to convId,
                            "limit" to DeviceTierDefaults.STANDARD.serverDmPageLimit,
                            "before_msg_id" to (Llsd.parseXml(body) as Map<*, *>)["before_msg_id"],
                            "messages" to emptyList<Any>(),
                        )
                        return HttpResponse(200, Llsd.toXml(emptyPayload).toByteArray(Charsets.UTF_8))
                    }
                    return HttpResponse(200, historyPageXml(agentId, peer, idx)).also {
                        val _ = reloadCompleted.complete(Unit)
                    }
                }
            }

            val session = createTestViewerSession(
                http = mockHttp,
                scope = scope,
                deviceTier = DeviceTier.STANDARD,
            )
            session.configureConnectedForServerDmTest(
                agentId = agentId,
                capabilities = mapOf(Caps.CAP_PERSISTENT_CHAT_HISTORY to "https://sim.agni.lindenlab.com/cap/history"),
            )

            // Add a live non-historical chat message that must survive all trim tiers.
            session.appendSystemMessage("Live session notice")
            assertEquals(1, session.chat.value.count { !it.isHistorical })

            for (i in peers.indices) {
                session.applyServerDmHistoryPage(
                    me = agentId,
                    page = syntheticServerDmPage(
                        me = agentId,
                        peer = peers[i],
                        messageCount = 2,
                        msgIndexBase = i * 10,
                        terminal = (i == 1),
                    ),
                )
            }
            assertEquals(6, session.serverDmHistory.value.size)

            // Start an in-flight older-page fetch for peers[2] and keep it active during MODERATE and NORMAL trims.
            // (peers[2] is near the LRU end after peers[0], peers[1] so it would be evicted if unprotected.)
            val protectedPeer = peers[2]
            session.requestOlderServerDmPage(protectedPeer)
            withTimeout(2_000L) { inFlightStarted.await() }

            // Touch peers[4] and peers[5] so protectedPeer is older than them in LRU order.
            session.ensureServerDmThreadLoaded(peers[4])
            session.ensureServerDmThreadLoaded(peers[5])

            // MODERATE halves 6 retained peers -> 3 retained, protecting in-flight protectedPeer.
            session.trimNavigationCaches(MemoryTrimTier.MODERATE)
            assertEquals(3, session.serverDmHistory.value.size)
            assertTrue("In-flight peer must be protected during MODERATE trim", protectedPeer in session.serverDmHistory.value)
            assertFalse("Evicted LRU peer[0] must be removed", peers[0] in session.serverDmHistory.value)
            assertFalse("Evicted LRU peer[0] cursor must be removed", session.hasServerDmCursor(peers[0]))
            assertFalse("Evicted LRU peer[1] terminal marker must be removed", session.isServerDmTerminalPeer(peers[1]))
            assertFalse("Evicted LRU peer[0] hasMore must be removed", peers[0] in session.serverDmHasMore.value)
            assertEquals(1, session.chat.value.count { !it.isHistorical })

            // NORMAL trims down to floor (1) while still protecting in-flight protectedPeer.
            session.trimNavigationCaches(MemoryTrimTier.NORMAL)
            assertTrue("In-flight peer must be protected during NORMAL trim", protectedPeer in session.serverDmHistory.value)
            assertTrue("NORMAL trim must reduce retained peers to floor", session.serverDmHistory.value.size <= 2)
            assertEquals(1, session.chat.value.count { !it.isHistorical })

            // Release the in-flight fetch and wait for it to finish.
            val _ = releaseInFlight.complete(Unit)
            withTimeout(2_000L) {
                val _ = session.serverDmLoadingPeers.first { protectedPeer !in it }
            }

            // AGGRESSIVE clears all cached server DM history and companion maps while preserving live chat.
            session.trimNavigationCaches(MemoryTrimTier.AGGRESSIVE)
            assertTrue(session.serverDmHistory.value.isEmpty())
            assertTrue(session.serverDmHasMore.value.isEmpty())
            assertEquals(0, session.serverDmCursorCount)
            assertEquals(0, session.serverDmTerminalPeerCount)
            assertEquals(1, session.chat.value.count { !it.isHistorical })
            assertEquals("Live session notice", session.chat.value.first { !it.isHistorical }.text)

            // Reopening an evicted peer via ensureServerDmThreadLoaded must re-fetch cleanly from server.
            session.ensureServerDmThreadLoaded(peers[0])
            withTimeout(2_000L) { reloadCompleted.await() }
            withTimeout(2_000L) {
                val _ = session.serverDmHistory.first { peers[0] in it }
            }
            assertTrue(peers[0] in session.serverDmHistory.value)
        } finally {
            scope.cancel()
        }
    }
}
