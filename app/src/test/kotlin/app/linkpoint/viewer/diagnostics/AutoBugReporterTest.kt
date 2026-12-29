package app.linkpoint.viewer.diagnostics

import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.BugBreadcrumb
import app.linkpoint.core.diagnostics.BugReportFormatter
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.diagnostics.PersistedSessionContext
import app.linkpoint.core.diagnostics.SceneMeshScanSummary
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.data.Prefs
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * Regression checks for bug-report ingest credentials in debug builds: a key
 * explicitly configured for a debug / AI Studio build (Joe, Dec 14, 2026) must
 * reach BuildConfig so emulator reports upload, while unit-test runs must
 * never POST to the production endpoint even when a key is present.
 */
class AutoBugReporterTest {

    @Test
    fun debugBuildConfigEndpointIsConfigured() {
        assertTrue(
            "BuildConfig.BUG_REPORT_ENDPOINT must default to the collector endpoint",
            BuildConfig.BUG_REPORT_ENDPOINT.startsWith("https://"),
        )
    }

    @Test
    fun unitTestsNeverUploadToRemoteEndpointEvenWithKey() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-key-test").toFile()
        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
            )
            assertTrue(
                "Explicitly configured ingest key must be carried by the reporter",
                reporter.hasConfiguredAppKey,
            )
            assertTrue(
                "Unit-test runs must never upload to a remote reporting endpoint",
                reporter.isRemoteUploadBlocked(BuildConfig.BUG_REPORT_ENDPOINT),
            )
            assertFalse(
                "Loopback endpoints stay usable for local upload tests",
                reporter.isRemoteUploadBlocked("http://127.0.0.1:18789/report"),
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun normalColdStartDoesZeroSynchronousDiskScansOrThreadJoins() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-cold-start-test").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences()).apply {
                bugUploadEndpoint = "https://example.invalid/report"
            }
            val first = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val captured = first.captureException(
                throwable = IllegalStateException("non-startup error"),
                title = "Background error",
                syncToDisk = true,
            )
            assertTrue("sync capture must persist a report", captured != null)
            assertFalse(
                "Normal capture without markPreUiCrash must not create the pre-UI crash marker",
                File(reportsDir, AutoBugReporter.PRE_UI_CRASH_MARKER_NAME).exists(),
            )

            val deferredDispatcher = QueuedDispatcher()
            val uploads = AtomicInteger(0)
            val releaseUpload = CountDownLatch(1)
            val second = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                reportUploader = { _, _, _ ->
                    val _ = uploads.incrementAndGet()
                    val _ = releaseUpload.await(5, TimeUnit.SECONDS)
                    200
                },
                ioDispatcher = deferredDispatcher,
            )
            try {
                second.flushPendingReportsBlocking()
                assertEquals("Normal cold start must not synchronously scan disk", 0, second.diskLoadCount.get())
                assertEquals("Normal cold start must not spawn or join a flush thread", 0, second.startupFlushThreadJoinCount.get())
                assertEquals("Normal cold start must not block on upload", 0, uploads.get())
                assertTrue("Reports must remain unloaded on the calling thread", second.reports.value.isEmpty())
            } finally {
                releaseUpload.countDown()
            }
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun startupFlushBlockingUploadsPersistedReportWhenPreUiMarkerExistsAndClearsMarker() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-flush-test").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences()).apply {
                bugUploadEndpoint = "https://example.invalid/report"
            }
            val first = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val captured = first.captureException(
                throwable = IllegalStateException("startup boom"),
                title = "ViewerHost init failed",
                syncToDisk = true,
            )
            first.markPreUiCrash()
            assertTrue("sync capture must persist a report", captured != null)
            val markerFile = File(reportsDir, AutoBugReporter.PRE_UI_CRASH_MARKER_NAME)
            assertTrue("markPreUiCrash must create the marker file", markerFile.exists())

            val uploads = AtomicInteger(0)
            val uploadStarted = CountDownLatch(1)
            val allowUploadFinish = CountDownLatch(1)
            val flushFinished = CountDownLatch(1)
            val flushReturned = AtomicBoolean(false)
            val flushReturnedBeforeUploadCompleted = AtomicBoolean(false)
            val second = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                reportUploader = { _, _, _ ->
                    val _ = uploads.incrementAndGet()
                    uploadStarted.countDown()
                    val released = allowUploadFinish.await(5, TimeUnit.SECONDS)
                    assertTrue("Test must release upload barrier", released)
                    if (flushReturned.get()) {
                        flushReturnedBeforeUploadCompleted.set(true)
                    }
                    200
                },
            )
            val flushExecutor = Executors.newSingleThreadExecutor()
            try {
                val flushFuture = flushExecutor.submit {
                    try {
                        second.flushPendingReportsBlocking()
                        flushReturned.set(true)
                    } finally {
                        flushFinished.countDown()
                    }
                }
                assertTrue("Expected flush to start in-flight upload", uploadStarted.await(5, TimeUnit.SECONDS))
                assertFalse("flush must remain blocked while upload is in-flight", flushReturned.get())
                allowUploadFinish.countDown()
                assertTrue("Expected flush to complete after upload finishes", flushFinished.await(5, TimeUnit.SECONDS))
                val _ = flushFuture.get(5, TimeUnit.SECONDS)
                assertFalse(
                    "flush must wait for the in-flight upload to complete before returning",
                    flushReturnedBeforeUploadCompleted.get(),
                )
            } finally {
                allowUploadFinish.countDown()
                val _ = flushExecutor.shutdownNow()
            }
            assertEquals(1, second.startupFlushThreadJoinCount.get())
            assertEquals(1, uploads.get())
            assertEquals(
                BugReportStatus.SENT,
                second.reports.value.first { it.id == captured?.id }.status,
            )
            assertFalse("Pre-UI crash marker must be deleted once reports are uploaded", markerFile.exists())
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun reportsDirByteCapEvictsOldestNonCrashAndDropsSnapshotsBeforeUnacknowledgedCrashMetadata() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-cap-test").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences())
            // Cap large enough to hold the first user report + snapshot (~13 KB), but too small
            // once an unacknowledged fatal crash with a 14 KB snapshot is added.
            val capBytes = 18_000L
            val reporter = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                maxReportsDirBytes = capBytes,
            )

            // 1. Capture an older non-crash user report with a large snapshot (~10 KB).
            val oldUserReport = reporter.captureEvent(
                severity = BugReportSeverity.USER_FEEDBACK,
                title = "Old visual glitch",
                message = "Older non-crash report with snapshot",
                userNotes = "Older non-crash report with snapshot",
                snapshotJpegBytes = ByteArray(10_000) { 0x42 },
                snapshotWidthPx = 640,
                snapshotHeightPx = 360,
            )
            assertNotNull(oldUserReport)
            assertTrue(File(reportsDir, "${oldUserReport!!.id}.json").isFile)

            // 2. Capture an unacknowledged fatal crash synchronously.
            val crash = reporter.captureException(
                throwable = RuntimeException("fatal renderer crash"),
                severity = BugReportSeverity.FATAL_CRASH,
                title = "Fatal crash",
                syncToDisk = true,
            )
            assertNotNull(crash)

            // Attach a large snapshot file to the crash and re-trigger cap via a fresh loadFromDisk.
            val crashSnap = File(reportsDir, "${crash!!.id}.snapshot.jpg")
            crashSnap.writeBytes(ByteArray(14_000) { 0x7F })

            val reloaded = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                maxReportsDirBytes = capBytes,
            )

            val totalBytes = reportsDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
            assertTrue("bug_reports directory ($totalBytes B) must be capped at $capBytes B", totalBytes <= capBytes)
            assertFalse("Old non-crash report must be evicted first", reloaded.reports.value.any { it.id == oldUserReport.id })
            assertFalse("Large crash snapshot must be dropped before crash metadata", crashSnap.exists())
            val survivingCrash = reloaded.reports.value.firstOrNull { it.id == crash.id }
            assertNotNull("Unacknowledged crash metadata must be preserved", survivingCrash)
            assertNull("Dropped snapshotFileName must be cleared on surviving crash", survivingCrash?.snapshotFileName)
            assertEquals(crash.id, reloaded.pendingCrashPrompt.value?.id)
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun sweepExpiredSharedExportsDeletesOnlyFilesOlderThan24Hours() {
        val sharedDir = Files.createTempDirectory("linkpoint-shared-ttl-test").toFile()
        try {
            val nowMs = 1_800_000_000_000L
            val expiredMd = File(sharedDir, "linkpoint-bug-old.md").apply {
                writeText("old report")
                val _ = setLastModified(nowMs - AutoBugReporter.SHARED_EXPORT_TTL_MS - 60_000L)
            }
            val expiredIcs = File(sharedDir, "old-event.ics").apply {
                writeText("BEGIN:VCALENDAR")
                val _ = setLastModified(nowMs - AutoBugReporter.SHARED_EXPORT_TTL_MS - 1_000L)
            }
            val freshExport = File(sharedDir, "recent-export.md").apply {
                writeText("fresh report")
                val _ = setLastModified(nowMs - 60_000L)
            }
            val boundaryExport = File(sharedDir, "boundary-event.ics").apply {
                writeText("BEGIN:VCALENDAR")
                val _ = setLastModified(nowMs - AutoBugReporter.SHARED_EXPORT_TTL_MS)
            }

            val deleted = AutoBugReporter.sweepExpiredSharedExports(sharedDir, nowMs = nowMs)
            assertEquals(2, deleted)
            assertFalse("Expired markdown export must be deleted", expiredMd.exists())
            assertFalse("Expired ICS export must be deleted", expiredIcs.exists())
            assertTrue("Fresh export within 24h must be kept", freshExport.exists())
            assertTrue("Export at exact 24h boundary must be kept", boundaryExport.exists())
        } finally {
            sharedDir.deleteRecursively()
        }
    }

    @Test
    fun markerGatedFlushAndAsyncInitLoadFromDiskOnlyOnce() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-dedupe-load-test").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences()).apply {
                bugUploadEndpoint = "https://example.invalid/report"
            }
            val first = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val _ = first.captureException(
                throwable = IllegalStateException("startup boom"),
                title = "Filament native init failed",
                syncToDisk = true,
            )
            first.markPreUiCrash()

            val deferredDispatcher = QueuedDispatcher()
            val second = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = deferredDispatcher,
            )
            second.flushPendingReportsBlocking()
            assertEquals("Blocking startup flush should load from disk once", 1, second.diskLoadCount.get())

            deferredDispatcher.drainAll()
            assertEquals(
                "Async init coroutine must not duplicate loadFromDisk after blocking flush",
                1,
                second.diskLoadCount.get(),
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun startupFlushTimeoutIsCappedAt500Ms() {
        assertTrue(
            "STARTUP_FLUSH_TIMEOUT_MS must be capped to <= 500ms",
            AutoBugReporter.STARTUP_FLUSH_TIMEOUT_MS <= 500L,
        )
    }

    @Test
    fun meshIntegrityScanEmitsAtMostOneDeduplicatedReportPerScan() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-mesh-scan-test").toFile()
        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val summary = SceneMeshScanSummary(
                timestampMs = 1_797_283_727_987L,
                totalAssetsScanned = 1,
                healthyCount = 0,
                flaggedCount = 1,
                reversedNormalsCount = 0,
                invertedUvsCount = 1,
                negativeScalingCount = 0,
                reports = emptyList(),
            )

            val first = reporter.captureMeshIntegrityScanReport(summary)
            val second = reporter.captureMeshIntegrityScanReport(summary)

            assertNotNull("First mesh scan capture should produce a BugReport", first)
            assertNotNull("Second mesh scan capture should return the deduplicated BugReport", second)
            assertEquals("Repeated captures of the same scan must share one fingerprint", first!!.fingerprint, second!!.fingerprint)
            assertEquals("Repeated captures of the same scan must share one report ID", first.id, second.id)
            assertEquals("A single 3D Mesh Integrity Scan must emit at most one report", 1, reporter.reports.value.size)
            assertEquals(BugReportSeverity.RENDERER_ERROR, first.severity)
            assertEquals(
                "3D Mesh Integrity Scan: 1 flagged (normals=0, uvs=1, scale=0)",
                first.title,
            )
            assertEquals(
                "Automated 3D asset metadata audit found 1 flagged asset(s) out of 1 scanned.",
                first.message,
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun meshIntegrityScanDoesNotFileErrorReportForMirroredUvOnlyScan() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-mirrored-uv-test").toFile()
        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val mirroredUvOnlySummary = SceneMeshScanSummary(
                timestampMs = 1_797_283_727_987L,
                totalAssetsScanned = 2,
                healthyCount = 2,
                flaggedCount = 0,
                reversedNormalsCount = 0,
                invertedUvsCount = 1,
                negativeScalingCount = 0,
                reports = emptyList(),
            )

            val skipped = reporter.captureMeshIntegrityScanReport(mirroredUvOnlySummary)
            assertEquals("Mirrored-UV-only scan must not create a RENDERER_ERROR report", null, skipped)
            assertTrue("No bug report should be stored for a 0-flagged scan", reporter.reports.value.isEmpty())

            val reversedNormalsSummary = SceneMeshScanSummary(
                timestampMs = 1_797_283_727_988L,
                totalAssetsScanned = 2,
                healthyCount = 1,
                flaggedCount = 1,
                reversedNormalsCount = 1,
                invertedUvsCount = 1,
                negativeScalingCount = 0,
                reports = emptyList(),
            )
            val filed = reporter.captureMeshIntegrityScanReport(reversedNormalsSummary)
            assertNotNull("Reversed-normals scan must still file a BugReport", filed)
            assertEquals(BugReportSeverity.RENDERER_ERROR, filed!!.severity)
            assertEquals(1, reporter.reports.value.size)
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun meshScannerPanelUsesSingleCanonicalReportEmitterAndCopyDoesNotEmitReport() {
        val bugUiFile = File("src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt")
        assertTrue("BugReportUi.kt must exist at ${bugUiFile.path}", bugUiFile.exists())
        val src = bugUiFile.readText()
        val scannerSection = src
            .substringAfter("fun MeshAssetIntegrityScannerPanel(")
            .substringBefore("private fun MeshAssetReportRow(")

        assertFalse(
            "MeshAssetIntegrityScannerPanel must not call captureEvent directly with divergent mesh scan titles",
            scannerSection.contains("captureEvent("),
        )
        val canonicalEmitterCalls = Regex("""captureMeshIntegrityScanReport\(""").findAll(scannerSection).count()
        assertEquals(
            "MeshAssetIntegrityScannerPanel must have exactly one captureMeshIntegrityScanReport call site",
            1,
            canonicalEmitterCalls,
        )
        val copyButtonRegion = scannerSection
            .substringAfter("fun ensureCapturedScanReport()")
            .substringAfter("Row(")
            .substringBefore("mesh_diag_copy_button")
        assertTrue(
            "Copy Report button must copy diagnostic markdown directly without emitting an auto-report",
            copyButtonRegion.contains("copyDiagnosticMarkdownToClipboard(") &&
                !copyButtonRegion.contains("ensureCapturedScanReport(") &&
                !copyButtonRegion.contains("captureMeshIntegrityScanReport("),
        )
    }

    @Test
    fun updateMaxReportsDirBytesAndReclaimBytesPreserveUnacknowledgedCrashAndPreUiMarker() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-reclaim-test").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences())
            val reporter = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                maxReportsDirBytes = 10L * 1024L * 1024L,
            )

            val reviewedOld = reporter.captureException(
                throwable = IllegalStateException("old-non-crash"),
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "Old Reviewed Error",
                syncToDisk = true,
            )!!
            reporter.markReviewed(reviewedOld.id)
            val reviewedOldSnap = File(reportsDir, "${reviewedOld.id}.snapshot.jpg").apply {
                writeBytes(ByteArray(4_096) { 0x11 })
            }

            val unackCrash = reporter.captureException(
                throwable = RuntimeException("fatal-unack-crash"),
                severity = BugReportSeverity.FATAL_CRASH,
                title = "Fatal Crash",
                syncToDisk = true,
            )!!
            reporter.markPreUiCrash()
            val crashSnap = File(reportsDir, "${unackCrash.id}.snapshot.jpg").apply {
                writeBytes(ByteArray(4_096) { 0x22 })
            }

            val latestNonCrash = reporter.captureException(
                throwable = IllegalArgumentException("latest-non-crash"),
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "Latest Error",
                syncToDisk = true,
            )!!
            reporter.markReviewed(latestNonCrash.id)

            val orphanSnap = File(reportsDir, "orphan-report.snapshot.jpg").apply {
                writeBytes(ByteArray(2_048) { 0x33 })
            }
            val preUiMarker = File(reportsDir, AutoBugReporter.PRE_UI_CRASH_MARKER_NAME)
            assertTrue(preUiMarker.isFile)
            assertTrue(reporter.totalReportsDirBytes() > 10_000L)

            val reclaimed = reporter.reclaimBytes(100_000L)
            assertTrue("Expected reclaimBytes to free bytes", reclaimed.bytesFreed > 0L)
            assertFalse("Orphan snapshot must be deleted", orphanSnap.exists())
            assertFalse("Old reviewed non-crash report must be deleted", File(reportsDir, "${reviewedOld.id}.json").exists())
            assertFalse("Old reviewed snapshot must be deleted", reviewedOldSnap.exists())
            assertFalse("Crash snapshot attachment may be stripped under pressure", crashSnap.exists())
            assertTrue("Unacknowledged fatal crash JSON must be preserved", File(reportsDir, "${unackCrash.id}.json").exists())
            assertTrue("Pre-UI crash marker must never be deleted during reclamation", preUiMarker.exists())
            assertTrue("At least one latest report must be preserved", File(reportsDir, "${latestNonCrash.id}.json").exists())

            reporter.updateMaxReportsDirBytes(4L * 1024L * 1024L)
            assertEquals(4L * 1024L * 1024L, reporter.maxReportsDirBytes)
        } finally {
            val _ = reportsDir.deleteRecursively()
        }
    }

    @Test
    fun startupLoadsPreviousSessionContextBeforeOverwritingOnDiskQueue() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-startup-ctx-test").toFile()
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "bug-reporter-startup-ctx-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        val gate = CountDownLatch(1)
        executor.execute { val _ = gate.await(5, TimeUnit.SECONDS) }

        try {
            val exitTimeMs = System.currentTimeMillis()
            val previousContext = PersistedSessionContext(
                savedAtMs = exitTimeMs - 5_000L,
                currentScreen = "WorldTab",
                gridName = "Second Life",
                avatarName = "Test Resident",
                regionName = "Ahern",
                connectionState = "CONNECTED",
                breadcrumbs = listOf(
                    BugBreadcrumb(exitTimeMs - 6_000L, "nav", "Screen: WorldTab"),
                ),
            )
            val sessionFile = File(reportsDir, ".session_context")
            sessionFile.writeBytes(
                BugReportFormatter.persistedContextToJson(previousContext).toByteArray(Charsets.UTF_8),
            )

            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = dispatcher,
            )

            // Record a new breadcrumb before ioDispatcher has even started startup loading.
            reporter.noteCurrentScreen("LoginScreen")
            reporter.recordBreadcrumb("startup", "New run breadcrumb before IO runs")

            // File on disk must still hold the previous run's context until ioDispatcher runs.
            val beforeDrain = BugReportFormatter.persistedContextFromJson(
                sessionFile.readBytes().decodeToString(),
            )
            assertNotNull(beforeDrain)
            assertEquals("WorldTab", beforeDrain!!.currentScreen)
            assertEquals("Ahern", beforeDrain.regionName)

            // Release ioDispatcher and wait for startup + diskQueue to drain.
            gate.countDown()
            runBlocking { reporter.awaitPendingDiskWork() }

            // Exit ingestion must still receive the previous run's context that was loaded
            // before diskQueue overwrote .session_context.
            reporter.ingestHistoricalExitRecords(
                listOf(
                    AutoBugReporter.HistoricalExitRecord(
                        reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
                        status = 11,
                        timestampMs = exitTimeMs,
                        processName = "app.linkpoint.viewer",
                        description = "SIGSEGV",
                    ),
                ),
            )
            val exitReport = reporter.reports.value.firstOrNull {
                it.severity == BugReportSeverity.NATIVE_OR_ANR
            }
            assertNotNull("Expected native crash report to be created", exitReport)
            assertEquals("WorldTab", exitReport!!.currentScreen)
            assertEquals("Ahern", exitReport.regionName)
            assertTrue(
                "Expected previous run breadcrumb on exit report",
                exitReport.breadcrumbs.any { it.message == "Screen: WorldTab" },
            )

            // Meanwhile, .session_context on disk now holds the current run's persisted context.
            val afterDrain = BugReportFormatter.persistedContextFromJson(
                sessionFile.readBytes().decodeToString(),
            )
            assertNotNull(afterDrain)
            assertEquals("LoginScreen", afterDrain!!.currentScreen)
            assertTrue(
                "Expected current run breadcrumb to be persisted after startup load",
                afterDrain.breadcrumbs.any { it.message == "New run breadcrumb before IO runs" },
            )
        } finally {
            gate.countDown()
            dispatcher.close()
            val _ = executor.shutdownNow()
            val _ = reportsDir.deleteRecursively()
        }
    }

    @Test
    fun concurrentRecordBreadcrumbCallsDoNotCorruptSessionContext() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-concurrent-ctx-test").toFile()
        val ioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "bug-reporter-concurrent-io").apply { isDaemon = true }
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val workerCount = 6
        val iterationsPerWorker = 40
        val workers = Executors.newFixedThreadPool(workerCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(workerCount)
        val workerFailure = AtomicBoolean(false)

        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = ioDispatcher,
            )

            repeat(workerCount) { workerId ->
                workers.execute {
                    try {
                        val _ = startLatch.await(5, TimeUnit.SECONDS)
                        repeat(iterationsPerWorker) { i ->
                            reporter.recordBreadcrumb("worker-$workerId", "event-$workerId-$i")
                        }
                    } catch (_: Throwable) {
                        workerFailure.set(true)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startLatch.countDown()
            assertTrue("Worker threads did not finish in time", doneLatch.await(10, TimeUnit.SECONDS))
            assertFalse("Concurrent recordBreadcrumb threw an exception", workerFailure.get())

            // Record a deterministic final breadcrumb after all workers finish and wait for diskQueue.
            reporter.recordBreadcrumb("final", "all-workers-complete")
            runBlocking { reporter.awaitPendingDiskWork() }

            val sessionFile = File(reportsDir, ".session_context")
            val tmpFile = File(reportsDir, ".session_context.tmp")
            assertTrue("Expected .session_context to exist", sessionFile.isFile)
            assertFalse("Expected no leftover .session_context.tmp", tmpFile.exists())

            val parsed = BugReportFormatter.persistedContextFromJson(
                sessionFile.readBytes().decodeToString(),
            )
            assertNotNull("Expected .session_context to remain valid JSON", parsed)
            assertTrue(
                "Expected final coalesced breadcrumb to be persisted",
                parsed!!.breadcrumbs.any { it.message == "all-workers-complete" },
            )
        } finally {
            startLatch.countDown()
            val _ = workers.shutdownNow()
            ioDispatcher.close()
            val _ = ioExecutor.shutdownNow()
            val _ = reportsDir.deleteRecursively()
        }
    }

    @Test
    fun recordBreadcrumbReturnsWithoutBlockingOnIoDispatcher() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-nonblocking-ctx-test").toFile()
        val ioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "bug-reporter-blocked-io").apply { isDaemon = true }
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val gate = CountDownLatch(1)
        ioExecutor.execute { val _ = gate.await(5, TimeUnit.SECONDS) }

        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = ioDispatcher,
            )

            // With ioDispatcher completely blocked, caller-thread APIs must return immediately
            // without touching disk.
            reporter.contextProvider = {
                AutoBugReporter.SessionContextSnapshot(
                    gridName = "Second Life",
                    regionName = "Sandboxes",
                    currentScreen = "InventoryTab",
                )
            }
            reporter.noteCurrentScreen("ChatTab")
            reporter.recordBreadcrumb("ui", "Opened local chat")
            reporter.recordBreadcrumb("ui", "Sent message")

            val sessionFile = File(reportsDir, ".session_context")
            assertFalse(
                "recordBreadcrumb/noteCurrentScreen/contextProvider must not write .session_context synchronously",
                sessionFile.exists(),
            )

            gate.countDown()
            runBlocking { reporter.awaitPendingDiskWork() }

            assertTrue("Expected .session_context to be written on ioDispatcher", sessionFile.isFile)
            val parsed = BugReportFormatter.persistedContextFromJson(
                sessionFile.readBytes().decodeToString(),
            )
            assertNotNull(parsed)
            assertEquals("InventoryTab", parsed!!.currentScreen)
            assertEquals("Sandboxes", parsed.regionName)
            assertTrue(
                "Expected latest breadcrumb in coalesced snapshot",
                parsed.breadcrumbs.any { it.message == "Sent message" },
            )
        } finally {
            gate.countDown()
            ioDispatcher.close()
            val _ = ioExecutor.shutdownNow()
            val _ = reportsDir.deleteRecursively()
        }
    }

    @Test
    fun isValidEndpointRejectsPrivateLoopbackLinkLocalAndCgnatUnderPublicOnly() {
        val blockedUnderPublicOnly = listOf(
            "https://192.168.0.1/probe",
            "https://10.0.0.1/probe",
            "https://172.16.0.1/probe",
            "https://100.64.0.1/probe",
            "https://169.254.169.254/latest/meta-data/",
            "https://127.0.0.1:8443/probe",
            "https://localhost:8443/probe",
            "https://[::1]:8443/probe",
            "https://[fe80::1]/probe",
            "https://[fc00::1]/probe",
            "https://[::ffff:127.0.0.1]/probe",
            "http://127.0.0.1:8080/ingest",
            "http://localhost:9000/reports",
            "http://bugs.example.com/ingest",
        )
        for (url in blockedUnderPublicOnly) {
            assertFalse(
                "Expected PUBLIC_ONLY to reject $url",
                AutoBugReporter.isValidEndpoint(url, EndpointPolicy.PUBLIC_ONLY),
            )
            assertFalse(
                "Expected default policy (PUBLIC_ONLY) to reject $url",
                AutoBugReporter.isValidEndpoint(url),
            )
        }

        assertTrue(AutoBugReporter.isValidEndpoint("https://bugs.example.com/ingest"))
        assertTrue(AutoBugReporter.isValidEndpoint(AutoBugReporter.DEFAULT_ENDPOINT))
        assertTrue(AutoBugReporter.isValidEndpoint("http://127.0.0.1:8080/ingest", EndpointPolicy.ALLOW_LOCAL))
        assertTrue(AutoBugReporter.isValidEndpoint("http://localhost:9000/reports", EndpointPolicy.ALLOW_LOCAL))
        assertTrue(AutoBugReporter.isValidEndpoint("https://127.0.0.1:8443/probe", EndpointPolicy.ALLOW_LOCAL))
        assertTrue(AutoBugReporter.isValidEndpoint("https://localhost:8443/probe", EndpointPolicy.ALLOW_LOCAL))
        assertFalse(AutoBugReporter.isValidEndpoint("http://bugs.example.com/ingest", EndpointPolicy.ALLOW_LOCAL))
    }

    @Test
    fun uploadSingleReportRejectsDnsRebindingToPrivateIpWithoutRetrying() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-rebind-test").toFile()
        try {
            val dnsLookups = AtomicInteger(0)
            val rebindingPolicy = EndpointPolicy.withResolver(allowsLocal = false) { _ ->
                val _ = dnsLookups.incrementAndGet()
                listOf(InetAddress.getByAddress("rebind.attacker.example", byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())))
            }
            val prefs = Prefs(InMemorySharedPreferences()).apply {
                bugAutoUploadEnabled = false
                bugUploadEndpoint = "https://rebind.attacker.example/ingest"
            }
            val reporter = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                endpointPolicy = rebindingPolicy,
            ).apply {
                bypassTestEnvironmentUploadGuard = true
            }
            val report = reporter.captureEvent(
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "DNS rebinding guard test",
                message = "Should fail immediately on EndpointBlockedException",
            )!!

            val result = runBlocking { reporter.uploadReportByIdNow(report.id) }

            assertFalse("DNS-rebinding upload must fail under PUBLIC_ONLY", result.uploaded)
            assertEquals(
                "Upload failed for report ${report.fingerprint} (Blocked non-public endpoint [REDACTED_IP] (rebind.attacker.example) under public-only policy).",
                result.message,
            )
            assertEquals("Blocked upload must not retry DNS resolution", 1, dnsLookups.get())
            assertEquals(
                BugReportStatus.FAILED,
                reporter.reports.value.first { it.id == report.id }.status,
            )
        } finally {
            val _ = reportsDir.deleteRecursively()
        }
    }

    @Test
    fun setUploadEndpointAndReloadPreferencesRejectNonPublicEndpointsWhileAllowingBlank() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-endpoint-policy-test").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences()).apply {
                bugAutoUploadEnabled = false
                bugUploadEndpoint = "https://bugs.example.com/ingest"
            }
            val reporter = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                endpointPolicy = EndpointPolicy.PUBLIC_ONLY,
            )

            // Attempting to set private/link-local/loopback endpoints must be ignored
            reporter.setUploadEndpoint("https://192.168.0.1/probe")
            assertEquals("https://bugs.example.com/ingest", reporter.uploadEndpoint.value)
            assertEquals("https://bugs.example.com/ingest", prefs.bugUploadEndpoint)

            reporter.setUploadEndpoint("https://169.254.169.254/latest/meta-data/")
            assertEquals("https://bugs.example.com/ingest", reporter.uploadEndpoint.value)

            reporter.setUploadEndpoint("https://127.0.0.1:8443/probe")
            assertEquals("https://bugs.example.com/ingest", reporter.uploadEndpoint.value)

            // Empty string remains valid to disable uploads
            reporter.setUploadEndpoint("")
            assertEquals("", reporter.uploadEndpoint.value)
            assertEquals("", prefs.bugUploadEndpoint)

            // Persisted non-public endpoint (e.g. from tampered prefs) must be cleared on reloadPreferences
            prefs.bugUploadEndpoint = "https://192.168.0.1/probe"
            reporter.reloadPreferences()
            assertEquals("", reporter.uploadEndpoint.value)
            assertEquals("", prefs.bugUploadEndpoint)
        } finally {
            val _ = reportsDir.deleteRecursively()
        }
    }

    @Test
    fun uploadToLocalTestServerSucceedsWithAllowLocalAndBlocksUnderPublicOnly() {
        val reportsDir = Files.createTempDirectory("linkpoint-autobugreporter-local-policy-test").toFile()
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ingest") { exchange ->
            val _ = requestCount.incrementAndGet()
            val _ = exchange.requestBody.readBytes()
            val resp = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val localUrl = "http://127.0.0.1:${server.address.port}/ingest"

            // Under PUBLIC_ONLY, local HTTP server is rejected and receives zero requests
            val publicPrefs = Prefs(InMemorySharedPreferences()).apply {
                bugAutoUploadEnabled = false
                bugUploadEndpoint = localUrl
            }
            val publicReporter = AutoBugReporter(
                context = null,
                prefs = publicPrefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                endpointPolicy = EndpointPolicy.PUBLIC_ONLY,
            )
            val blockedReport = publicReporter.captureEvent(
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "Blocked local upload",
                message = "Must not contact 127.0.0.1 under PUBLIC_ONLY",
            )!!
            val blockedResult = runBlocking { publicReporter.uploadReportByIdNow(blockedReport.id) }
            assertFalse(blockedResult.uploaded)
            assertEquals(0, requestCount.get())

            // Under ALLOW_LOCAL, local HTTP test server upload succeeds via OkHttp
            val localPrefs = Prefs(InMemorySharedPreferences()).apply {
                bugAutoUploadEnabled = false
                bugUploadEndpoint = localUrl
            }
            val localReporter = AutoBugReporter(
                context = null,
                prefs = localPrefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val allowedReport = localReporter.captureEvent(
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "Allowed local upload",
                message = "Should succeed under ALLOW_LOCAL",
            )!!
            val allowedResult = runBlocking { localReporter.uploadReportByIdNow(allowedReport.id) }
            assertTrue("Expected ALLOW_LOCAL upload to succeed, got: ${allowedResult.message}", allowedResult.uploaded)
            assertEquals(1, requestCount.get())
        } finally {
            server.stop(0)
            val _ = reportsDir.deleteRecursively()
        }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ConcurrentLinkedQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val _ = queue.add(block)
        }

        fun drainAll() {
            while (true) {
                val next = queue.poll() ?: break
                next.run()
            }
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
                if (value == null) {
                    removals += key
                } else {
                    removals -= key
                    staged[key] = value
                }
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (values == null) {
                    removals += key
                } else {
                    removals -= key
                    staged[key] = values.toSet()
                }
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun remove(key: String): SharedPreferences.Editor = apply {
                staged.remove(key)
                removals += key
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                staged.clear()
                removals.clear()
            }

            override fun commit(): Boolean {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(staged)
                return true
            }

            override fun apply() {
                commit()
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }
}
