package app.linkpoint.core.chat

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import java.util.UUID
import kotlin.math.abs

/**
 * Cross-source deduplication for one-to-one direct messages merged across local `ChatLogStore`
 * transcripts, `ReadOfflineMsgs` / live session IMs, and Second Life 26.5 server DM history.
 *
 * Matches entries by `serverMessageId` when both sides carry one, or by `(sessionId, outgoing,
 * normalizedText)` within a bounded [timestampWindowMs] using one-for-one consumption so genuine
 * repeated messages (e.g. sending "ok" twice) are preserved.
 */
object ChatHistoryDeduplicator {
    /** Default tolerance for server-vs-device clock skew and second-granularity offline IM timestamps. */
    const val DEFAULT_TIMESTAMP_WINDOW_MS: Long = 120_000L

    private data class HeuristicKey(
        val sessionId: UUID,
        val outgoing: Boolean,
        val normalizedText: String,
    )

    private class IndexedCandidate(
        val index: Int,
        val timestampMs: Long,
    )

    /**
     * Timestamp-sorted candidate bucket with union-find skip pointers so repeated lookups in
     * dense buckets with many consumed duplicates stay O(log K) + O(1) amortized.
     */
    private class SortedCandidateBucket(
        private val entries: ArrayList<IndexedCandidate>,
    ) {
        private lateinit var nextRight: IntArray
        private lateinit var nextLeft: IntArray
        private var finalized = false

        fun add(candidate: IndexedCandidate) {
            entries.add(candidate)
        }

        private fun prepare() {
            if (finalized) return
            if (entries.size > 1) {
                entries.sortWith(compareBy<IndexedCandidate> { it.timestampMs }.thenBy { it.index })
            }
            nextRight = IntArray(entries.size) { it }
            nextLeft = IntArray(entries.size) { it }
            finalized = true
        }

        private fun lowerBound(targetTs: Long): Int {
            var low = 0
            var high = entries.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (entries[mid].timestampMs < targetTs) {
                    low = mid + 1
                } else {
                    high = mid
                }
            }
            return low
        }

        private fun findRight(start: Int): Int {
            val size = nextRight.size
            var cur = start
            while (cur < size && nextRight[cur] != cur) {
                cur = nextRight[cur]
            }
            var p = start
            while (p < size && p != cur) {
                val next = nextRight[p]
                nextRight[p] = cur
                p = next
            }
            return cur
        }

        private fun findLeft(start: Int): Int {
            var cur = start
            while (cur >= 0 && nextLeft[cur] != cur) {
                cur = nextLeft[cur]
            }
            var p = start
            while (p >= 0 && p != cur) {
                val prev = nextLeft[p]
                nextLeft[p] = cur
                p = prev
            }
            return cur
        }

        fun findBestPos(targetTs: Long, timestampWindowMs: Long): Int {
            val size = entries.size
            if (size == 0) return -1
            if (!finalized) prepare()

            val insertPos = lowerBound(targetTs)
            var bestPos = -1
            var bestDelta = Long.MAX_VALUE
            var bestOrigIdx = Int.MAX_VALUE

            // Entries are sorted by (timestampMs, index) ascending, so the first unconsumed entry
            // at or after insertPos has both the smallest delta and smallest original index on the right.
            val rightPos = findRight(insertPos)
            if (rightPos < size) {
                val c = entries[rightPos]
                val delta = c.timestampMs - targetTs
                if (delta <= timestampWindowMs) {
                    bestPos = rightPos
                    bestDelta = delta
                    bestOrigIdx = c.index
                }
            }

            // Scanning left visits equal-timestamp entries in descending index order, so continue
            // while delta <= bestDelta to preserve lowest-original-index tie-breaking.
            var leftPos = findLeft(insertPos - 1)
            while (leftPos >= 0) {
                val c = entries[leftPos]
                val delta = targetTs - c.timestampMs
                if (delta > timestampWindowMs || delta > bestDelta) break
                if (delta < bestDelta || (delta == bestDelta && c.index < bestOrigIdx)) {
                    bestPos = leftPos
                    bestDelta = delta
                    bestOrigIdx = c.index
                }
                leftPos = findLeft(leftPos - 1)
            }

            return bestPos
        }

        fun candidateAt(pos: Int): IndexedCandidate = entries[pos]

        fun markConsumed(pos: Int) {
            nextRight[pos] = pos + 1
            nextLeft[pos] = pos - 1
        }
    }

    /**
     * Splits candidates by whether they carry a non-blank `serverMessageId` so queries that also
     * carry a non-blank `serverMessageId` only inspect `withoutServerId` (preserving the rule that
     * two entries with different non-blank `serverMessageId` values never match heuristically).
     */
    private class HeuristicBucket {
        private var withoutServerId: SortedCandidateBucket? = null
        private var withServerId: SortedCandidateBucket? = null

        fun add(index: Int, timestampMs: Long, hasServerMessageId: Boolean) {
            val candidate = IndexedCandidate(index, timestampMs)
            if (hasServerMessageId) {
                val bucket = withServerId ?: SortedCandidateBucket(ArrayList(2)).also { withServerId = it }
                bucket.add(candidate)
            } else {
                val bucket = withoutServerId ?: SortedCandidateBucket(ArrayList(2)).also { withoutServerId = it }
                bucket.add(candidate)
            }
        }

        fun findAndConsumeBest(
            targetTs: Long,
            timestampWindowMs: Long,
            queryHasServerMessageId: Boolean,
        ): Int {
            val noIdBucket = withoutServerId
            val noIdPos = noIdBucket?.findBestPos(targetTs, timestampWindowMs) ?: -1

            val withIdBucket = if (queryHasServerMessageId) null else withServerId
            val withIdPos = withIdBucket?.findBestPos(targetTs, timestampWindowMs) ?: -1

            if (noIdBucket != null && noIdPos >= 0 && withIdBucket != null && withIdPos >= 0) {
                val noIdCandidate = noIdBucket.candidateAt(noIdPos)
                val withIdCandidate = withIdBucket.candidateAt(withIdPos)
                val noIdDelta = abs(noIdCandidate.timestampMs - targetTs)
                val withIdDelta = abs(withIdCandidate.timestampMs - targetTs)
                return if (
                    noIdDelta < withIdDelta ||
                    (noIdDelta == withIdDelta && noIdCandidate.index < withIdCandidate.index)
                ) {
                    noIdBucket.markConsumed(noIdPos)
                    noIdCandidate.index
                } else {
                    withIdBucket.markConsumed(withIdPos)
                    withIdCandidate.index
                }
            }
            if (noIdBucket != null && noIdPos >= 0) {
                val origIdx = noIdBucket.candidateAt(noIdPos).index
                noIdBucket.markConsumed(noIdPos)
                return origIdx
            }
            if (withIdBucket != null && withIdPos >= 0) {
                val origIdx = withIdBucket.candidateAt(withIdPos).index
                withIdBucket.markConsumed(withIdPos)
                return origIdx
            }
            return -1
        }
    }

    fun normalizeText(text: String): String {
        val len = text.length
        var start = 0
        while (start < len && text[start].isWhitespace()) start++
        var end = len
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start == end) return ""

        var sb: StringBuilder? = null
        var inWhitespace = false
        for (i in start until end) {
            val ch = text[i]
            if (ch.isWhitespace()) {
                if (inWhitespace || ch != ' ') {
                    if (sb == null) {
                        sb = StringBuilder(end - start)
                        sb.append(text, start, i)
                    }
                    if (!inWhitespace) {
                        sb.append(' ')
                    }
                } else {
                    sb?.append(' ')
                }
                inWhitespace = true
            } else {
                sb?.append(ch)
                inWhitespace = false
            }
        }
        if (sb != null) return sb.toString()
        return if (start == 0 && end == len) text else text.substring(start, end)
    }

    /**
     * Returns true when [left] and [right] represent the same one-to-one direct message.
     */
    fun isDuplicateIm(
        left: ChatEntry,
        right: ChatEntry,
        timestampWindowMs: Long = DEFAULT_TIMESTAMP_WINDOW_MS,
    ): Boolean {
        if (left.kind != ChatKind.IM || right.kind != ChatKind.IM) return false
        val leftMsgId = left.serverMessageId?.takeIf { it.isNotBlank() }
        val rightMsgId = right.serverMessageId?.takeIf { it.isNotBlank() }
        if (leftMsgId != null && rightMsgId != null) {
            return leftMsgId == rightMsgId
        }
        if (left.sessionId == null || left.sessionId != right.sessionId) return false
        if (left.outgoing != right.outgoing) return false
        if (abs(left.timestampMs - right.timestampMs) > timestampWindowMs) return false
        return normalizeText(left.text) == normalizeText(right.text)
    }

    private fun buildServerIdIndex(entries: List<ChatEntry>): HashMap<String, ArrayDeque<Int>> {
        val index = HashMap<String, ArrayDeque<Int>>()
        for (i in entries.indices) {
            val msgId = entries[i].serverMessageId?.takeIf { it.isNotBlank() } ?: continue
            index.getOrPut(msgId) { ArrayDeque(1) }.addLast(i)
        }
        return index
    }

    private fun buildHeuristicIndex(
        entries: List<ChatEntry>,
        consumed: BooleanArray,
    ): HashMap<HeuristicKey, HeuristicBucket> {
        val buckets = HashMap<HeuristicKey, HeuristicBucket>()
        for (i in entries.indices) {
            if (consumed[i]) continue
            val entry = entries[i]
            val sessionId = entry.sessionId ?: continue
            val key = HeuristicKey(sessionId, entry.outgoing, normalizeText(entry.text))
            val hasServerId = !entry.serverMessageId.isNullOrBlank()
            buckets.getOrPut(key) { HeuristicBucket() }.add(i, entry.timestampMs, hasServerId)
        }
        return buckets
    }

    /**
     * Merges [primary] and [secondary] IM entries into one chronologically sorted list, consuming
     * duplicates one-for-one so [primary] entries win on overlap (e.g., server history with
     * authoritative UTC timestamps and `serverMessageId`, or local records when no server match
     * exists). Non-IM entries in [primary] are passed through untouched.
     */
    fun mergeImSources(
        primary: List<ChatEntry>,
        secondary: List<ChatEntry>,
        timestampWindowMs: Long = DEFAULT_TIMESTAMP_WINDOW_MS,
    ): List<ChatEntry> {
        if (primary.isEmpty()) return secondary.sortedBy { it.timestampMs }
        if (secondary.isEmpty()) return primary.sortedBy { it.timestampMs }

        val merged = ArrayList<ChatEntry>(primary.size + secondary.size)
        val primaryIms = ArrayList<ChatEntry>()

        for (entry in primary) {
            merged.add(entry)
            if (entry.kind == ChatKind.IM) {
                primaryIms.add(entry)
            }
        }

        if (primaryIms.isEmpty()) {
            merged.addAll(secondary)
            merged.sortWith(compareBy<ChatEntry> { it.timestampMs }.thenBy { it.id })
            return merged
        }

        val consumedPrimaryIm = BooleanArray(primaryIms.size)
        val secondaryMatched = BooleanArray(secondary.size)

        // First pass: exact serverMessageId matches take precedence over heuristic matches.
        val primaryByServerId = buildServerIdIndex(primaryIms)
        if (primaryByServerId.isNotEmpty()) {
            for (sIdx in secondary.indices) {
                val sec = secondary[sIdx]
                if (sec.kind != ChatKind.IM) continue
                val secId = sec.serverMessageId?.takeIf { it.isNotBlank() } ?: continue
                val queue = primaryByServerId[secId] ?: continue
                if (queue.isNotEmpty()) {
                    val matchIdx = queue.removeFirst()
                    consumedPrimaryIm[matchIdx] = true
                    secondaryMatched[sIdx] = true
                }
            }
        }

        // Second pass: composite (sessionId, outgoing, normalizedText, bounded timestamp window).
        val heuristicBuckets = if (timestampWindowMs >= 0L) {
            buildHeuristicIndex(primaryIms, consumedPrimaryIm)
        } else {
            emptyMap()
        }

        for (sIdx in secondary.indices) {
            if (secondaryMatched[sIdx]) continue
            val sec = secondary[sIdx]
            if (sec.kind != ChatKind.IM) {
                merged.add(sec)
                continue
            }
            val sessionId = sec.sessionId
            val matchIdx = if (sessionId != null && heuristicBuckets.isNotEmpty()) {
                val key = HeuristicKey(sessionId, sec.outgoing, normalizeText(sec.text))
                heuristicBuckets[key]?.findAndConsumeBest(
                    targetTs = sec.timestampMs,
                    timestampWindowMs = timestampWindowMs,
                    queryHasServerMessageId = !sec.serverMessageId.isNullOrBlank(),
                ) ?: -1
            } else {
                -1
            }
            if (matchIdx >= 0) {
                consumedPrimaryIm[matchIdx] = true
                secondaryMatched[sIdx] = true
            } else {
                merged.add(sec)
            }
        }

        merged.sortWith(compareBy<ChatEntry> { it.timestampMs }.thenBy { it.id })
        return merged
    }

    /**
     * Filters out historical IM entries from [historical] that already appear in [live] (such as
     * `ReadOfflineMsgs` entries delivered during connect or live messages sent/received in this
     * session), using one-for-one consumption.
     */
    fun filterHistoricalDuplicatesAgainstLive(
        historical: List<ChatEntry>,
        live: List<ChatEntry>,
        timestampWindowMs: Long = DEFAULT_TIMESTAMP_WINDOW_MS,
    ): List<ChatEntry> {
        if (historical.isEmpty() || live.isEmpty()) return historical
        val liveIms = live.filter { it.kind == ChatKind.IM }
        if (liveIms.isEmpty()) return historical

        val consumedLive = BooleanArray(liveIms.size)
        val historicalMatched = BooleanArray(historical.size)

        // First pass: exact serverMessageId matches take precedence over heuristic matches.
        val liveByServerId = buildServerIdIndex(liveIms)
        if (liveByServerId.isNotEmpty()) {
            for (hIdx in historical.indices) {
                val entry = historical[hIdx]
                if (entry.kind != ChatKind.IM) continue
                val histId = entry.serverMessageId?.takeIf { it.isNotBlank() } ?: continue
                val queue = liveByServerId[histId] ?: continue
                if (queue.isNotEmpty()) {
                    val matchIdx = queue.removeFirst()
                    consumedLive[matchIdx] = true
                    historicalMatched[hIdx] = true
                }
            }
        }

        // Second pass: composite (sessionId, outgoing, normalizedText, bounded timestamp window).
        val heuristicBuckets = if (timestampWindowMs >= 0L) {
            buildHeuristicIndex(liveIms, consumedLive)
        } else {
            emptyMap()
        }

        val filtered = ArrayList<ChatEntry>(historical.size)
        for (hIdx in historical.indices) {
            if (historicalMatched[hIdx]) continue
            val entry = historical[hIdx]
            if (entry.kind != ChatKind.IM) {
                filtered.add(entry)
                continue
            }
            val sessionId = entry.sessionId
            val matchIdx = if (sessionId != null && heuristicBuckets.isNotEmpty()) {
                val key = HeuristicKey(sessionId, entry.outgoing, normalizeText(entry.text))
                heuristicBuckets[key]?.findAndConsumeBest(
                    targetTs = entry.timestampMs,
                    timestampWindowMs = timestampWindowMs,
                    queryHasServerMessageId = !entry.serverMessageId.isNullOrBlank(),
                ) ?: -1
            } else {
                -1
            }
            if (matchIdx >= 0) {
                consumedLive[matchIdx] = true
            } else {
                filtered.add(entry)
            }
        }
        return filtered
    }
}
