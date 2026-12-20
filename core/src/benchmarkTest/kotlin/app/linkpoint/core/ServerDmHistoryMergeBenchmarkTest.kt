package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.chat.ChatHistoryDeduplicator
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.ServerDmHistoryClient
import app.linkpoint.core.net.ServerDmHistoryPage
import app.linkpoint.core.net.ServerDmMessage
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * JVM wall-clock and allocation benchmark comparing incremental per-session
 * [ViewerSession.applyServerDmHistoryPage] merging against the legacy per-page full re-hydration
 * pattern for 20 initial server DM threads (100 messages each) plus 1,050 local log entries.
 */
class ServerDmHistoryMergeBenchmarkTest {

    private val selfId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val noopHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)

    private fun timeUuid(seq: Int): String = String.format("%08x-0000-11f1-8000-000000000001", seq)

    private fun buildWorkload(
        threadCount: Int = 20,
        msgsPerThread: Int = 100,
        localChatCount: Int = 50,
        localImPerThread: Int = 50,
    ): Pair<List<ChatEntry>, List<ServerDmHistoryPage>> {
        val baseTs = 1_760_000_000_000L
        val localEntries = ArrayList<ChatEntry>(localChatCount + threadCount * localImPerThread)
        var nextLocalId = -1L
        for (i in 0 until localChatCount) {
            localEntries.add(
                ChatEntry(
                    id = nextLocalId--,
                    kind = ChatKind.LOCAL,
                    fromId = null,
                    fromName = "Bystander",
                    text = "Local chat line $i",
                    outgoing = false,
                    timestampMs = baseTs - 1_000_000L + i * 1_000L,
                    isHistorical = true,
                ),
            )
        }

        val pages = ArrayList<ServerDmHistoryPage>(threadCount)
        var msgSeq = 1
        for (t in 0 until threadCount) {
            val peerId = UUID(0x4000L, (t + 1).toLong())
            val imSession = Messages.imSessionId(selfId, peerId)
            val convId = ServerDmHistoryClient.directConversationId(selfId, peerId)
            val peerName = "Peer ${t + 1}"

            val serverMsgs = ArrayList<ServerDmMessage>(msgsPerThread)
            for (m in 0 until msgsPerThread) {
                val idStr = timeUuid(msgSeq++)
                val ts = baseTs + (t * 1_000L + m) * 1_000L
                val outgoing = m % 2 == 0
                val text = "Thread $t message $m"
                serverMsgs.add(
                    ServerDmMessage(
                        conversationId = convId,
                        msgId = idStr,
                        fromId = if (outgoing) selfId else peerId,
                        fromName = if (outgoing) "Me" else peerName,
                        message = text,
                        dialog = 0,
                        createdAtIso = "2026-11-24T18:30:00Z",
                        timestampMs = ts,
                        key = ServerDmHistoryClient.parseTimeUuid(idStr)!!,
                    ),
                )
                // First half of local IMs overlap with server DMs (with 5s clock skew); remainder are older local-only.
                if (m < localImPerThread / 2) {
                    localEntries.add(
                        ChatEntry(
                            id = nextLocalId--,
                            kind = ChatKind.IM,
                            fromId = peerId,
                            fromName = if (outgoing) "Me" else peerName,
                            text = text,
                            sessionId = imSession,
                            outgoing = outgoing,
                            timestampMs = ts + 5_000L,
                            peerName = peerName,
                            isHistorical = true,
                        ),
                    )
                }
            }
            for (older in 0 until (localImPerThread - localImPerThread / 2)) {
                localEntries.add(
                    ChatEntry(
                        id = nextLocalId--,
                        kind = ChatKind.IM,
                        fromId = peerId,
                        fromName = peerName,
                        text = "Older local-only thread $t #$older",
                        sessionId = imSession,
                        outgoing = false,
                        timestampMs = baseTs - 500_000L + (t * 100L + older) * 1_000L,
                        peerName = peerName,
                        isHistorical = true,
                    ),
                )
            }
            pages.add(
                ServerDmHistoryPage(
                    conversationId = convId,
                    residentId = peerId,
                    messages = serverMsgs,
                    nextCursor = null,
                    terminal = true,
                ),
            )
        }
        localEntries.sortBy { it.timestampMs }
        return localEntries to pages
    }

    @Test
    fun benchmark20Threads100MessagesIncrementalVsLegacyFullRehydration() = runBlocking<Unit> {
        val threadCount = 20
        val msgsPerThread = 100
        val (localEntries, pages) = buildWorkload(
            threadCount = threadCount,
            msgsPerThread = msgsPerThread,
            localChatCount = 50,
            localImPerThread = 50,
        )
        assertEquals(1_050, localEntries.size)
        assertEquals(threadCount, pages.size)

        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean

        data class BenchResult(
            val elapsedMs: Double,
            val allocatedBytes: Long,
            val chatEmissions: Int,
            val serverEntriesConstructed: Int,
            val localEntriesConverted: Int,
            val finalSize: Int,
        )

        fun runIncremental(): BenchResult {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val emissions = AtomicInteger(0)
            val session = ViewerSession(
                http = noopHttp,
                scope = scope,
                maxChatEntries = 5_000,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val collector = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                var first = true
                session.chat.collect { value ->
                    if (first) {
                        first = false
                    } else if (value.isNotEmpty()) {
                        val _ = emissions.incrementAndGet()
                    }
                }
            }
            try {
                val tid = Thread.currentThread().threadId()
                val allocBefore = threadBean?.getThreadAllocatedBytes(tid) ?: -1L
                val startNs = System.nanoTime()

                session.hydrateChatHistory(localEntries)
                var constructedServer = 0
                for (page in pages) {
                    session.applyServerDmHistoryPage(selfId, page)
                    constructedServer += page.messages.size
                }

                val elapsedNs = System.nanoTime() - startNs
                val allocAfter = threadBean?.getThreadAllocatedBytes(tid) ?: -1L
                return BenchResult(
                    elapsedMs = elapsedNs / 1_000_000.0,
                    allocatedBytes = if (allocBefore >= 0L && allocAfter >= allocBefore) allocAfter - allocBefore else -1L,
                    chatEmissions = emissions.get(),
                    serverEntriesConstructed = constructedServer,
                    localEntriesConverted = localEntries.size,
                    finalSize = session.chat.value.size,
                )
            } finally {
                collector.cancel()
                scope.cancel()
            }
        }

        fun runLegacyFullRehydration(): BenchResult {
            val legacyChat = kotlinx.coroutines.flow.MutableStateFlow<List<ChatEntry>>(emptyList())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val emissions = AtomicInteger(0)
            val collector = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                var first = true
                legacyChat.collect { value ->
                    if (first) {
                        first = false
                    } else if (value.isNotEmpty()) {
                        val _ = emissions.incrementAndGet()
                    }
                }
            }
            try {
                val tid = Thread.currentThread().threadId()
                val allocBefore = threadBean?.getThreadAllocatedBytes(tid) ?: -1L
                val startNs = System.nanoTime()

                // Initial local hydration.
                legacyChat.value = localEntries
                var constructedServer = 0
                var convertedLocal = localEntries.size
                val accumulated = LinkedHashMap<UUID, List<ServerDmMessage>>()

                for (page in pages) {
                    // Legacy step 1: ViewerSession applied the page across all historical entries.
                    val imSession = Messages.imSessionId(selfId, page.residentId)
                    val pageEntries = page.messages.map { msg ->
                        ChatEntry(
                            id = -msg.msgId.hashCode().toLong().coerceAtLeast(1L),
                            kind = ChatKind.IM,
                            fromId = page.residentId,
                            fromName = msg.fromName,
                            text = msg.message,
                            sessionId = imSession,
                            outgoing = msg.fromId == selfId,
                            timestampMs = msg.timestampMs,
                            isHistorical = true,
                            serverMessageId = msg.msgId,
                        )
                    }
                    constructedServer += pageEntries.size
                    legacyChat.value = ChatHistoryDeduplicator.mergeImSources(
                        primary = pageEntries,
                        secondary = legacyChat.value,
                    )

                    // Legacy step 2: ViewerHost rebuilt ALL local + ALL accumulated server DMs and overwrote _chat.
                    accumulated[page.residentId] = page.messages
                    val rebuiltLocal = localEntries.map { it.copy() }
                    convertedLocal += rebuiltLocal.size
                    val rebuiltServer = ArrayList<ChatEntry>()
                    var sidCounter = -100_000L
                    for ((peerId, msgs) in accumulated) {
                        val peerSession = Messages.imSessionId(selfId, peerId)
                        for (msg in msgs) {
                            rebuiltServer.add(
                                ChatEntry(
                                    id = sidCounter--,
                                    kind = ChatKind.IM,
                                    fromId = peerId,
                                    fromName = msg.fromName,
                                    text = msg.message,
                                    sessionId = peerSession,
                                    outgoing = msg.fromId == selfId,
                                    timestampMs = msg.timestampMs,
                                    isHistorical = true,
                                    serverMessageId = msg.msgId,
                                ),
                            )
                        }
                    }
                    constructedServer += rebuiltServer.size
                    val nonIm = rebuiltLocal.filter { it.kind != ChatKind.IM }
                    val localIm = rebuiltLocal.filter { it.kind == ChatKind.IM }
                    val merged = ChatHistoryDeduplicator.mergeImSources(primary = rebuiltServer, secondary = localIm)
                    legacyChat.value = (nonIm + merged).sortedBy { it.timestampMs }
                }

                val elapsedNs = System.nanoTime() - startNs
                val allocAfter = threadBean?.getThreadAllocatedBytes(tid) ?: -1L
                return BenchResult(
                    elapsedMs = elapsedNs / 1_000_000.0,
                    allocatedBytes = if (allocBefore >= 0L && allocAfter >= allocBefore) allocAfter - allocBefore else -1L,
                    chatEmissions = emissions.get(),
                    serverEntriesConstructed = constructedServer,
                    localEntriesConverted = convertedLocal,
                    finalSize = legacyChat.value.size,
                )
            } finally {
                collector.cancel()
                scope.cancel()
            }
        }

        // Warm up both paths interleaved so JIT compilation and class loading for
        // ViewerSession, the deduplicator, and the legacy rebuild are all done
        // before measuring. A single warmup pair left the first measured samples
        // carrying compilation cost (baseline median 16.9 ms, p95 27.8 ms, vs
        // 6.7-8.2 ms medians on quieter runners).
        repeat(3) {
            val _ = runIncremental()
            val _ = runLegacyFullRehydration()
        }

        // Measure interleaved pairs, alternating which path runs first in each
        // round, so runner drift, GC state, and JIT state hit both paths
        // equally. Compare medians of 9 samples per path: the previous design
        // compared the unsorted third of 5 incremental samples against a single
        // legacy sample run last, so one noisy sample on either side (24.5 ms
        // vs 23.5 ms on 2026-12-20, both ~3x the typical median) inverted the
        // result. The strict incremental < legacy assertion is unchanged.
        val incrementalSamples = ArrayList<BenchResult>(9)
        val legacySamples = ArrayList<BenchResult>(9)
        repeat(9) { round ->
            if (round % 2 == 0) {
                incrementalSamples.add(runIncremental())
                legacySamples.add(runLegacyFullRehydration())
            } else {
                legacySamples.add(runLegacyFullRehydration())
                incrementalSamples.add(runIncremental())
            }
        }
        fun medianResult(samples: List<BenchResult>): BenchResult = samples.sortedBy { it.elapsedMs }[samples.size / 2]
        fun medianAllocatedBytes(samples: List<BenchResult>): Long = samples.map { it.allocatedBytes }.sorted()[samples.size / 2]
        val incremental = medianResult(incrementalSamples)
        val legacy = medianResult(legacySamples)
        val incrementalMedianAllocatedBytes = medianAllocatedBytes(incrementalSamples)
        val legacyMedianAllocatedBytes = medianAllocatedBytes(legacySamples)

        BenchmarkReporter.recordSamples(
            suite = "ServerDmHistoryMergeBenchmarkTest",
            metric = "incremental_merge_20x100_latency",
            unit = "ms",
            samples = incrementalSamples.map { it.elapsedMs },
        )
        if (incrementalSamples.all { it.allocatedBytes > 0L }) {
            BenchmarkReporter.recordSamples(
                suite = "ServerDmHistoryMergeBenchmarkTest",
                metric = "incremental_merge_20x100_alloc",
                unit = "MiB",
                samples = incrementalSamples.map { it.allocatedBytes / (1024.0 * 1024.0) },
            )
        }

        assertEquals(legacy.finalSize, incremental.finalSize)
        assertEquals(2_000, incremental.serverEntriesConstructed)
        assertEquals(1_050, incremental.localEntriesConverted)
        assertTrue("Expected <= 21 incremental _chat emissions, got ${incremental.chatEmissions}", incremental.chatEmissions <= 21)
        assertTrue("Expected legacy to emit more _chat updates", legacy.chatEmissions > incremental.chatEmissions)
        assertTrue(
            "Expected incremental median wall-clock (${incremental.elapsedMs} ms) < legacy median (${legacy.elapsedMs} ms)",
            incremental.elapsedMs < legacy.elapsedMs,
        )
        if (incrementalMedianAllocatedBytes > 0L && legacyMedianAllocatedBytes > 0L) {
            assertTrue(
                "Expected incremental median allocated bytes ($incrementalMedianAllocatedBytes) < legacy median ($legacyMedianAllocatedBytes)",
                incrementalMedianAllocatedBytes < legacyMedianAllocatedBytes,
            )
        }
    }
}
