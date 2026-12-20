package app.linkpoint.viewer

import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID

class ChatLogStoreSegmentedTest {
    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun `appending 10000 700-byte lines rotates segments without rewriting and stays within tier ceiling plus active segment`() {
        val tempDir = Files.createTempDirectory("chat_log_segmented_10k").toFile()
        try {
            val maxLogBytes = DeviceTierDefaults.CONSTRAINED.chatLogMaxBytes // 1 MiB
            val maxSegmentBytes = ChatLogStore.DEFAULT_SEGMENT_BYTES // 256 KiB
            val store = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = maxLogBytes,
                maxSegmentBytes = maxSegmentBytes,
            )
            val account = "agni_Aria_Vance"
            val payload = "x".repeat(640) // ~700 bytes per encoded line

            // Track sealed segments (all files except the newest active one) to ensure they are never rewritten.
            val sealedSizes = HashMap<String, Long>()
            val sealedFirstLines = HashMap<String, String>()

            for (i in 1..10_000) {
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 1_700_000_000_000L + i,
                        channelKey = ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = "Local Chat",
                        senderName = "Resident",
                        message = "line-$i-$payload",
                        outgoing = i % 2 == 0,
                    ),
                )

                if (i % 500 == 0) {
                    val files = store.logFilesForAccount(account)
                    assertTrue("Expected numbered segments, not legacy transcript.log", files.none { it.name == ChatLogStore.LEGACY_FILENAME })
                    assertTrue(
                        "Total bytes (${store.totalBytesOnDisk(account)}) must not exceed maxLogBytes + maxSegmentBytes (${maxLogBytes + maxSegmentBytes})",
                        store.totalBytesOnDisk(account) <= maxLogBytes + maxSegmentBytes,
                    )
                    // Verify any previously sealed segment still present has never been modified.
                    for (sealed in files.dropLast(1)) {
                        val prevSize = sealedSizes[sealed.name]
                        if (prevSize != null) {
                            assertEquals("Sealed segment ${sealed.name} must never be rewritten", prevSize, sealed.length())
                            assertEquals(
                                "Sealed segment ${sealed.name} content must never change",
                                sealedFirstLines[sealed.name],
                                sealed.bufferedReader(Charsets.UTF_8).use { it.readLine() },
                            )
                        } else {
                            sealedSizes[sealed.name] = sealed.length()
                            sealedFirstLines[sealed.name] = sealed.bufferedReader(Charsets.UTF_8).use { it.readLine() } ?: ""
                        }
                    }
                }
            }

            val finalBytes = store.totalBytesOnDisk(account)
            assertTrue(
                "Final bytes ($finalBytes) must stay <= maxLogBytes + maxSegmentBytes (${maxLogBytes + maxSegmentBytes})",
                finalBytes <= maxLogBytes + maxSegmentBytes,
            )
            val finalFiles = store.logFilesForAccount(account)
            assertTrue("Expected multiple rolling segments", finalFiles.size >= 2)
            assertTrue("Newest record must be retained", store.loadAll(account).last().message.startsWith("line-10000-"))
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `legacy transcript_log is readable, chronologically ordered before new segments, and cleared by clear()`() {
        val tempDir = Files.createTempDirectory("chat_log_legacy_compat").toFile()
        try {
            val account = "agni_Legacy_User"
            val safeDir = File(tempDir, ChatLogStore.sanitizeKey(account)).apply { val _ = mkdirs() }
            val legacyFile = File(safeDir, ChatLogStore.LEGACY_FILENAME)
            val legacyRecord1 = ChatLogRecord(1_000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "OldFriend", "legacy-one", false)
            val legacyRecord2 = ChatLogRecord(2_000L, "im_111", "IM · OldFriend", "OldFriend", "legacy-im", false)
            legacyFile.writeText(
                listOf(legacyRecord1, legacyRecord2).joinToString("\n", postfix = "\n") { ChatLogStore.encodeRecord(it) },
                Charsets.UTF_8,
            )

            val store = ChatLogStore(rootDir = tempDir, maxLogBytes = 1024L * 1024L, maxSegmentBytes = 4096L)
            val newRecord = ChatLogRecord(3_000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Me", "new-segment-msg", true)
            store.append(account, newRecord)

            // Both legacy and new segment records are readable in chronological order.
            val all = store.loadAll(account)
            assertEquals(listOf("legacy-one", "legacy-im", "new-segment-msg"), all.map { it.message })

            // Streaming hydration sees both legacy and new segments.
            val recent = store.loadRecentByChannel(account)
            assertEquals(listOf("legacy-one", "new-segment-msg"), recent[ChatLogStore.CHANNEL_LOCAL]?.map { it.message })
            assertEquals(listOf("legacy-im"), recent["im_111"]?.map { it.message })

            // clear() deletes both legacy transcript.log and numbered segments.
            store.clear(account)
            assertFalse("Legacy transcript.log must be deleted by clear()", legacyFile.exists())
            assertTrue("All log files must be cleared", store.logFilesForAccount(account).isEmpty())
            assertTrue(store.loadAll(account).isEmpty())
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `loadRecentByChannel streams across multiple segments with identical chronological results`() {
        val tempDir = Files.createTempDirectory("chat_log_streaming_hydration").toFile()
        try {
            // Small segment size (1 KiB) forces many rotated segments.
            val store = ChatLogStore(rootDir = tempDir, maxLogBytes = 256L * 1024L, maxSegmentBytes = 1024L)
            val account = "agni_Hydrate_User"

            for (i in 1..80) {
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 10_000L + i * 10L,
                        channelKey = ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = "Local Chat",
                        senderName = "Resident",
                        message = "local-msg-$i",
                        outgoing = false,
                    ),
                )
            }
            for (threadIdx in 1..25) {
                val sid = UUID(0L, threadIdx.toLong())
                for (m in 1..5) {
                    store.append(
                        account,
                        ChatLogRecord(
                            timestampMs = 100_000L + threadIdx * 1_000L + m,
                            channelKey = "im_$sid",
                            channelLabel = "IM · Peer $threadIdx",
                            senderName = "Peer $threadIdx",
                            message = "t$threadIdx-m$m",
                            outgoing = m % 2 == 0,
                        ),
                    )
                }
            }

            assertTrue("Test should span multiple segments", store.logFilesForAccount(account).size > 5)

            val recent = store.loadRecentByChannel(account, maxPerChannel = 50, maxThreads = 20)
            val local = recent[ChatLogStore.CHANNEL_LOCAL]
            assertEquals(50, local?.size)
            assertEquals("local-msg-31", local?.first()?.message)
            assertEquals("local-msg-80", local?.last()?.message)

            val nonLocalKeys = recent.keys.filter { it != ChatLogStore.CHANNEL_LOCAL }
            assertEquals(20, nonLocalKeys.size)
            val newestThreadKey = "im_${UUID(0L, 25L)}"
            val oldestKeptThreadKey = "im_${UUID(0L, 6L)}"
            val evictedThreadKey = "im_${UUID(0L, 5L)}"
            assertEquals(listOf("t25-m1", "t25-m2", "t25-m3", "t25-m4", "t25-m5"), recent[newestThreadKey]?.map { it.message })
            assertTrue(oldestKeptThreadKey in nonLocalKeys)
            assertFalse(evictedThreadKey in nonLocalKeys)
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `exportPlainText streams identical output to formatPlainTextExport and loadWindow enforces display bounds`() {
        val tempDir = Files.createTempDirectory("chat_log_stream_export").toFile()
        try {
            val store = ChatLogStore(rootDir = tempDir, maxLogBytes = 256L * 1024L, maxSegmentBytes = 512L)
            val account = "agni_Export_User"
            for (i in 1..30) {
                val isIm = i % 3 == 0
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 1_700_000_000_000L + i * 1_000L,
                        channelKey = if (isIm) "im_peer" else ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = if (isIm) "IM · Aria" else "Local Chat",
                        senderName = if (isIm) "Aria" else "Bystander",
                        message = if (i % 2 == 0) "hello world $i" else "sandbox chat $i",
                        outgoing = i % 5 == 0,
                    ),
                )
            }

            // Streaming export matches formatPlainTextExport byte-for-byte.
            val expectedFiltered = ChatLogStore.filter(store.loadAll(account), query = "hello", channelKey = "im_peer")
            val expectedText = ChatLogStore.formatPlainTextExport(
                records = expectedFiltered,
                accountLabel = "Jane Doe",
                channelLabel = "IM · Aria",
            )
            val out = ByteArrayOutputStream()
            val exportedCount = store.exportPlainText(
                accountKey = account,
                output = out,
                accountLabel = "Jane Doe",
                query = "hello",
                channelKey = "im_peer",
                channelLabel = "IM · Aria",
            )
            assertEquals(expectedFiltered.size, exportedCount)
            assertEquals(expectedText, out.toString(Charsets.UTF_8.name()))

            // loadWindow returns bounded newest-first page with accurate totals and channels.
            val window = store.loadWindow(accountKey = account, query = "", channelKey = ChatLogStore.CHANNEL_ALL, limit = 10)
            assertEquals(10, window.records.size)
            assertEquals(30, window.totalStoredCount)
            assertEquals(30, window.totalMatchingCount)
            assertTrue(window.hasMore)
            assertEquals("hello world 30", window.records.first().message)
            assertEquals("sandbox chat 21", window.records.last().message)
            assertEquals(ChatLogStore.CHANNEL_ALL, window.channels.first().first)
            assertTrue(window.channels.any { it.first == "im_peer" })
            assertTrue(window.channels.any { it.first == ChatLogStore.CHANNEL_LOCAL })
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ViewerHost and PresenceAndLogsUi wire IO notice logging, debounced background search, and FileProvider URI share`() {
        val viewerHost = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        val noticeFnStart = viewerHost.indexOf("private fun startGroupNoticeChatLogging()")
        assertTrue("startGroupNoticeChatLogging must exist", noticeFnStart >= 0)
        val noticeFnSnippet = viewerHost.substring(noticeFnStart, (noticeFnStart + 180).coerceAtMost(viewerHost.length))
        assertTrue(
            "startGroupNoticeChatLogging must execute on Dispatchers.IO",
            noticeFnSnippet.contains("scope.launch(Dispatchers.IO)"),
        )
        assertTrue(
            "ViewerHost must pass DeviceTierDefaults.chatLogMaxBytes to ChatLogStore",
            viewerHost.contains("maxLogBytes = prefs.deviceTierDefaults.chatLogMaxBytes"),
        )

        val presenceLogs = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PresenceAndLogsUi.kt").readText()
        val sheetStart = presenceLogs.indexOf("fun ChatLogHistorySheet(")
        assertTrue("ChatLogHistorySheet must exist", sheetStart >= 0)
        val sheetCode = presenceLogs.substring(sheetStart)
        assertTrue("ChatLogHistorySheet must debounce search input", sheetCode.contains("delay(180L)"))
        assertTrue("ChatLogHistorySheet must run ChatLogStore.filter on Dispatchers.Default", sheetCode.contains("withContext(Dispatchers.Default)"))
        assertTrue("ChatLogHistorySheet must stream SAF and share exports via exportChatLogsToStream", sheetCode.contains("host.exportChatLogsToStream("))
        assertTrue("ChatLogHistorySheet must share via FileProvider and Intent.EXTRA_STREAM", sheetCode.contains("FileProvider.getUriForFile(") && sheetCode.contains("Intent.EXTRA_STREAM"))
        assertFalse("ChatLogHistorySheet must not pass transcript strings via Intent.EXTRA_TEXT", sheetCode.contains("Intent.EXTRA_TEXT"))
    }

    @Test
    fun `updateMaxLogBytes prunes inactive canonical and legacy accounts and enforces global cap while preserving active segments`() {
        val tempDir = Files.createTempDirectory("chat_log_downgrade_inactive").toFile()
        try {
            val hashA = "a".repeat(64)
            val hashB = "b".repeat(64)
            val inactiveCanonical = "agni_$hashA"
            val activeCanonical = "osgrid_$hashB"
            val inactiveLegacy = "legacy_inactive_user"

            // Populate all three accounts with multiple segments using an initial store instance.
            val seedStore = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 64L * 1024L,
                maxSegmentBytes = 256L,
                maxGlobalLogBytes = 256L * 1024L,
            )
            val payload = "m".repeat(160)
            for (i in 1..12) {
                seedStore.append(
                    inactiveCanonical,
                    ChatLogRecord(1_000L + i, ChatLogStore.CHANNEL_LOCAL, "Local", "Alice", "a-$i-$payload", false),
                )
                seedStore.append(
                    activeCanonical,
                    ChatLogRecord(2_000L + i, ChatLogStore.CHANNEL_LOCAL, "Local", "Bob", "b-$i-$payload", false),
                )
                seedStore.append(
                    inactiveLegacy,
                    ChatLogRecord(3_000L + i, ChatLogStore.CHANNEL_LOCAL, "Local", "Carl", "c-$i-$payload", false),
                )
            }
            assertTrue(seedStore.logFilesForAccount(inactiveCanonical).size >= 4)
            assertTrue(seedStore.logFilesForAccount(inactiveLegacy).size >= 4)

            // Reopen a fresh store where only activeCanonical is touched (inactive accounts are NOT in activeSegments).
            val reopened = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 64L * 1024L,
                maxSegmentBytes = 256L,
                maxGlobalLogBytes = 256L * 1024L,
            )
            reopened.append(
                activeCanonical,
                ChatLogRecord(9_000L, ChatLogStore.CHANNEL_LOCAL, "Local", "Bob", "latest-active", true),
            )

            val perGridBefore = reopened.perGridBytesOnDisk()
            assertTrue((perGridBefore["agni"] ?: 0L) > 0L)
            assertTrue((perGridBefore["osgrid"] ?: 0L) > 0L)
            assertTrue(reopened.sharedLegacyBytesOnDisk() > 0L)
            assertEquals(
                perGridBefore.values.sum() + reopened.sharedLegacyBytesOnDisk(),
                reopened.totalBytesOnDisk(),
            )

            // Downgrade per-account and global limits: inactive accounts must be pruned too!
            val inactiveCanonicalBefore = reopened.totalBytesOnDisk(inactiveCanonical)
            val inactiveLegacyBefore = reopened.totalBytesOnDisk(inactiveLegacy)
            reopened.updateMaxLogBytes(newMaxLogBytes = 600L, newMaxGlobalLogBytes = 1_600L)

            assertTrue(
                "Inactive canonical account must be pruned on tier downgrade",
                reopened.totalBytesOnDisk(inactiveCanonical) < inactiveCanonicalBefore,
            )
            assertTrue(
                "Inactive legacy account must be pruned on tier downgrade",
                reopened.totalBytesOnDisk(inactiveLegacy) < inactiveLegacyBefore,
            )
            assertTrue(reopened.logFilesForAccount(inactiveCanonical).isNotEmpty())
            assertTrue(reopened.logFilesForAccount(inactiveLegacy).isNotEmpty())
            assertTrue(reopened.logFilesForAccount(activeCanonical).isNotEmpty())
            assertEquals("latest-active", reopened.loadAll(activeCanonical).last().message)

            // Reclaim trims older segments from inactive accounts first and never deletes any account's latest segment.
            val reclaimed = reopened.reclaimBytes(10_000_000L)
            assertTrue(reclaimed.bytesFreed >= 0L)
            assertEquals(1, reopened.logFilesForAccount(inactiveCanonical).size)
            assertEquals(1, reopened.logFilesForAccount(inactiveLegacy).size)
            assertEquals(1, reopened.logFilesForAccount(activeCanonical).size)
            assertEquals("latest-active", reopened.loadAll(activeCanonical).last().message)
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }
}
