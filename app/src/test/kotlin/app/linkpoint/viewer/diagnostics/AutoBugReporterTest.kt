package app.linkpoint.viewer.diagnostics

import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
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
            val second = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                reportUploader = { _, _, _ ->
                    uploads.incrementAndGet()
                    Thread.sleep(300)
                    200
                },
                ioDispatcher = deferredDispatcher,
            )
            second.flushPendingReportsBlocking()
            assertEquals("Normal cold start must not synchronously scan disk", 0, second.diskLoadCount.get())
            assertEquals("Normal cold start must not spawn or join a flush thread", 0, second.startupFlushThreadJoinCount.get())
            assertEquals("Normal cold start must not block on upload", 0, uploads.get())
            assertTrue("Reports must remain unloaded on the calling thread", second.reports.value.isEmpty())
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
            val second = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                appKey = "test-key",
                reportUploader = { _, _, _ ->
                    uploads.incrementAndGet()
                    Thread.sleep(150)
                    200
                },
            )
            val startedMs = System.currentTimeMillis()
            second.flushPendingReportsBlocking()
            val elapsedMs = System.currentTimeMillis() - startedMs
            assertTrue("flush must wait for the in-flight upload", elapsedMs >= 100)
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
