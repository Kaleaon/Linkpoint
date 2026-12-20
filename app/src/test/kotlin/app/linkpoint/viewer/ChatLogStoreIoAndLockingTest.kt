package app.linkpoint.viewer

import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ChatLogStoreIoAndLockingTest {
    @Test
    fun `bounded loadWindow avoids scanning older segments on warm and cold stores while preserving counts and channels`() {
        val tempDir = Files.createTempDirectory("chat_log_bounded_window").toFile()
        try {
            val store = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 1024L * 1024L,
                maxSegmentBytes = 512L,
            )
            val account = "agni_Window_User"

            // Seed 120 records across many 512-byte segments with a channel that only appears in the oldest segment.
            store.append(
                account,
                ChatLogRecord(
                    timestampMs = 1_700_000_000_000L,
                    channelKey = "im_oldest",
                    channelLabel = "IM · Oldest",
                    senderName = "OldestPeer",
                    message = "ancient message",
                    outgoing = false,
                ),
            )
            for (i in 1..119) {
                val isIm = i % 10 == 0
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 1_700_000_000_000L + i * 1_000L,
                        channelKey = if (isIm) "im_recent" else ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = if (isIm) "IM · Recent" else "Local Chat",
                        senderName = if (isIm) "RecentPeer" else "Resident",
                        message = "bounded-entry-$i-${"a".repeat(48)}",
                        outgoing = i % 2 == 0,
                    ),
                )
            }

            val totalSegments = store.logFilesForAccount(account).size
            assertTrue("Expected >= 15 segments, got $totalSegments", totalSegments >= 15)

            // Warm store: bounded window of 5 entries must read only the newest 1-2 segments, not all segments.
            val readsBeforeWarm = store.diskSegmentReadCount.get()
            val warmWindow = store.loadWindow(
                accountKey = account,
                query = "",
                channelKey = ChatLogStore.CHANNEL_ALL,
                limit = 5,
            )
            val warmSegmentsRead = store.diskSegmentReadCount.get() - readsBeforeWarm

            assertEquals(5, warmWindow.records.size)
            assertEquals(120, warmWindow.totalStoredCount)
            assertEquals(120, warmWindow.totalMatchingCount)
            assertTrue(warmWindow.hasMore)
            assertTrue(warmWindow.records.first().message.startsWith("bounded-entry-119-"))
            assertTrue(warmWindow.records.last().message.startsWith("bounded-entry-115-"))
            assertTrue("Channel from oldest segment must be preserved via summary", warmWindow.channels.any { it.first == "im_oldest" })
            assertTrue("Expected warm bounded loadWindow to read <= 2 segments, read $warmSegmentsRead of $totalSegments", warmSegmentsRead <= 2L)

            // Cold store reopened from disk: persisted segments.idx avoids scanning sealed older segments too.
            val reopened = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 1024L * 1024L,
                maxSegmentBytes = 512L,
            )
            val readsBeforeCold = reopened.diskSegmentReadCount.get()
            val coldWindow = reopened.loadWindow(
                accountKey = account,
                query = "",
                channelKey = ChatLogStore.CHANNEL_ALL,
                limit = 5,
            )
            val coldSegmentsRead = reopened.diskSegmentReadCount.get() - readsBeforeCold

            assertEquals(warmWindow.records, coldWindow.records)
            assertEquals(120, coldWindow.totalStoredCount)
            assertEquals(120, coldWindow.totalMatchingCount)
            assertTrue(coldWindow.hasMore)
            assertTrue("Channel from oldest segment must be preserved on cold open", coldWindow.channels.any { it.first == "im_oldest" })
            assertTrue("Expected cold bounded loadWindow to read <= 2 segments, read $coldSegmentsRead of $totalSegments", coldSegmentsRead <= 2L)

            // Channel-filtered bounded window skips segments that have 0 records for that channel.
            val readsBeforeChannel = reopened.diskSegmentReadCount.get()
            val rareChannelWindow = reopened.loadWindow(
                accountKey = account,
                query = "",
                channelKey = "im_oldest",
                limit = 5,
            )
            val channelSegmentsRead = reopened.diskSegmentReadCount.get() - readsBeforeChannel
            assertEquals(1, rareChannelWindow.records.size)
            assertEquals("ancient message", rareChannelWindow.records.first().message)
            assertEquals(120, rareChannelWindow.totalStoredCount)
            assertEquals(1, rareChannelWindow.totalMatchingCount)
            assertFalse(rareChannelWindow.hasMore)
            assertTrue(
                "Expected channel-filtered loadWindow to read <= 2 segments (oldest + uncached active), read $channelSegmentsRead of $totalSegments",
                channelSegmentsRead <= 2L,
            )

            // Query-filtered bounded window stops once limit + hasMore are satisfied.
            val readsBeforeQuery = store.diskSegmentReadCount.get()
            val queryWindow = store.loadWindow(
                accountKey = account,
                query = "bounded-entry",
                channelKey = ChatLogStore.CHANNEL_ALL,
                limit = 3,
            )
            val querySegmentsRead = store.diskSegmentReadCount.get() - readsBeforeQuery
            assertEquals(3, queryWindow.records.size)
            assertTrue(queryWindow.hasMore)
            assertEquals(120, queryWindow.totalStoredCount)
            assertTrue(
                "Expected query-filtered bounded loadWindow to stop early (<= 3 segments), read $querySegmentsRead of $totalSegments",
                querySegmentsRead <= 3L,
            )
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `exportPlainText streams in a single pass and matches formatPlainTextExport for both small and spilled large exports`() {
        val tempDir = Files.createTempDirectory("chat_log_single_pass_export").toFile()
        try {
            val store = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 2L * 1024L * 1024L,
                maxSegmentBytes = 1024L,
            )
            val account = "agni_SinglePass_Export"

            // Write enough data (> 96 KiB formatted) to exercise temp-file spill in ExportBodySpool (> 64 KiB).
            val padding = "z".repeat(140)
            for (i in 1..600) {
                val isRareIm = i % 100 == 0
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 1_700_000_000_000L + i * 1_000L,
                        channelKey = if (isRareIm) "im_rare" else ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = if (isRareIm) "IM · Rare" else "Local Chat",
                        senderName = if (isRareIm) "RarePeer" else "Resident",
                        message = "export-line-$i-$padding",
                        outgoing = i % 3 == 0,
                    ),
                )
            }

            val totalSegments = store.logFilesForAccount(account).size
            assertTrue("Expected many segments, got $totalSegments", totalSegments >= 20)

            // Large export (> 64 KiB, spills to temp file): must read each segment at most ONCE.
            val readsBeforeLarge = store.diskSegmentReadCount.get()
            val largeOut = ByteArrayOutputStream()
            val largeCount = store.exportPlainText(
                accountKey = account,
                output = largeOut,
                accountLabel = "Jane Doe",
                query = "export-line",
                channelKey = ChatLogStore.CHANNEL_ALL,
                channelLabel = "All Channels",
            )
            val largeReads = store.diskSegmentReadCount.get() - readsBeforeLarge
            assertEquals(600, largeCount)
            assertEquals("exportPlainText must scan each segment exactly once", totalSegments.toLong(), largeReads)
            val largeText = largeOut.toString(Charsets.UTF_8.name())
            assertTrue("Expected > 64 KiB export to exercise temp-file spill", largeText.length > 64 * 1024)

            val expectedLarge = ChatLogStore.formatPlainTextExport(
                records = store.loadAll(account),
                accountLabel = "Jane Doe",
                channelLabel = "All Channels",
            )
            assertEquals(expectedLarge, largeText)

            // Small channel-filtered export (< 64 KiB, in-memory spool): must skip non-matching segments and read matching ones once.
            val readsBeforeRare = store.diskSegmentReadCount.get()
            val rareOut = ByteArrayOutputStream()
            val rareCount = store.exportPlainText(
                accountKey = account,
                output = rareOut,
                accountLabel = "Jane Doe",
                query = "export-line",
                channelKey = "im_rare",
                channelLabel = "IM · Rare",
            )
            val rareReads = store.diskSegmentReadCount.get() - readsBeforeRare
            assertEquals(6, rareCount)
            assertTrue("Expected rare-channel export to read <= 6 segments, read $rareReads of $totalSegments", rareReads <= 6L)

            val expectedRare = ChatLogStore.formatPlainTextExport(
                records = ChatLogStore.filter(store.loadAll(account), query = "export-line", channelKey = "im_rare"),
                accountLabel = "Jane Doe",
                channelLabel = "IM · Rare",
            )
            assertEquals(expectedRare, rareOut.toString(Charsets.UTF_8.name()))
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `live chat appends are not blocked while exportPlainText is blocked on a slow OutputStream`() {
        val tempDir = Files.createTempDirectory("chat_log_nonblocking_export").toFile()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val store = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 1024L * 1024L,
                maxSegmentBytes = 512L,
            )
            val account = "agni_Concurrent_User"
            for (i in 1..20) {
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 1_700_000_000_000L + i * 1_000L,
                        channelKey = ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = "Local Chat",
                        senderName = "Resident",
                        message = "initial-msg-$i",
                        outgoing = false,
                    ),
                )
            }

            val exportStartedWriting = CountDownLatch(1)
            val releaseExportWrite = CountDownLatch(1)
            val exportBuffer = ByteArrayOutputStream()
            val blockingOutput = object : OutputStream() {
                override fun write(b: Int) {
                    exportStartedWriting.countDown()
                    assertTrue(releaseExportWrite.await(5, TimeUnit.SECONDS))
                    exportBuffer.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    exportStartedWriting.countDown()
                    assertTrue(releaseExportWrite.await(5, TimeUnit.SECONDS))
                    exportBuffer.write(b, off, len)
                }
            }

            val exportError = AtomicReference<Throwable?>(null)
            val exportedCountRef = AtomicReference<Int?>(null)
            val exportFuture = executor.submit {
                try {
                    exportedCountRef.set(
                        store.exportPlainText(
                            accountKey = account,
                            output = blockingOutput,
                            accountLabel = "Concurrent User",
                        ),
                    )
                } catch (t: Throwable) {
                    exportError.set(t)
                }
            }

            // Wait until exportPlainText is actively blocked inside OutputStream.write().
            assertTrue("Export should start writing promptly", exportStartedWriting.await(5, TimeUnit.SECONDS))

            // Live chat appends MUST complete immediately while exportPlainText is blocked!
            val appendsDone = CountDownLatch(1)
            val appendError = AtomicReference<Throwable?>(null)
            val appendFuture = executor.submit {
                try {
                    for (i in 1..15) {
                        store.append(
                            account,
                            ChatLogRecord(
                                timestampMs = 1_700_001_000_000L + i * 1_000L,
                                channelKey = ChatLogStore.CHANNEL_LOCAL,
                                channelLabel = "Local Chat",
                                senderName = "LiveSender",
                                message = "live-during-export-$i",
                                outgoing = false,
                            ),
                        )
                    }
                    appendsDone.countDown()
                } catch (t: Throwable) {
                    appendError.set(t)
                }
            }

            assertTrue(
                "Live appends must not be blocked by an in-flight export",
                appendsDone.await(3, TimeUnit.SECONDS),
            )
            appendFuture.get(3, TimeUnit.SECONDS)
            assertEquals(null, appendError.get())

            // Release the blocked export and verify snapshot consistency + durability of all live appends.
            releaseExportWrite.countDown()
            exportFuture.get(5, TimeUnit.SECONDS)
            assertEquals(null, exportError.get())
            assertEquals(20, exportedCountRef.get())

            val exportedText = exportBuffer.toString(Charsets.UTF_8.name())
            assertTrue(exportedText.contains("# Entries: 20"))
            assertTrue(exportedText.contains("initial-msg-20"))
            assertFalse("Snapshot export must not contain writes appended after snapshot", exportedText.contains("live-during-export-"))

            val allAfter = store.loadAll(account)
            assertEquals(35, allAfter.size)
            assertEquals("live-during-export-15", allAfter.last().message)
        } finally {
            val _ = executor.shutdownNow()
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `concurrent appends, loadWindow, loadRecentByChannel, and exportPlainText remain consistent and race-free`() {
        val tempDir = Files.createTempDirectory("chat_log_concurrent_stress").toFile()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val store = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 1024L * 1024L,
                maxSegmentBytes = 512L,
            )
            val account = "agni_Stress_User"
            val writerDone = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>(null)

            val writerFuture = executor.submit {
                try {
                    for (i in 1..200) {
                        store.append(
                            account,
                            ChatLogRecord(
                                timestampMs = 1_700_000_000_000L + i * 100L,
                                channelKey = if (i % 4 == 0) "im_stress" else ChatLogStore.CHANNEL_LOCAL,
                                channelLabel = if (i % 4 == 0) "IM · Stress" else "Local Chat",
                                senderName = "Resident",
                                message = "stress-msg-$i",
                                outgoing = i % 2 == 0,
                            ),
                        )
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                } finally {
                    writerDone.countDown()
                }
            }

            val windowFuture = executor.submit {
                try {
                    while (writerDone.count > 0L && failure.get() == null) {
                        val window = store.loadWindow(account, limit = 15)
                        assertTrue(window.records.size <= 15)
                        assertTrue(window.totalStoredCount >= window.records.size)
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                }
            }

            val recentFuture = executor.submit {
                try {
                    while (writerDone.count > 0L && failure.get() == null) {
                        val recent = store.loadRecentByChannel(account, maxPerChannel = 10, maxThreads = 5)
                        for ((_, list) in recent) {
                            assertTrue(list.size <= 10)
                        }
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                }
            }

            val exportFuture = executor.submit {
                try {
                    while (writerDone.count > 0L && failure.get() == null) {
                        val out = ByteArrayOutputStream()
                        val count = store.exportPlainText(account, out, accountLabel = "Stress User")
                        val text = out.toString(Charsets.UTF_8.name())
                        assertTrue("Header entry count must match exported count", text.contains("# Entries: $count"))
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                }
            }

            writerFuture.get(15, TimeUnit.SECONDS)
            windowFuture.get(15, TimeUnit.SECONDS)
            recentFuture.get(15, TimeUnit.SECONDS)
            exportFuture.get(15, TimeUnit.SECONDS)
            assertEquals(null, failure.get())

            val finalAll = store.loadAll(account)
            assertEquals(200, finalAll.size)
            assertEquals("stress-msg-200", finalAll.last().message)
        } finally {
            val _ = executor.shutdownNow()
            val _ = tempDir.deleteRecursively()
        }
    }
}
