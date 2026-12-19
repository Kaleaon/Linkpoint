package app.linkpoint.viewer.diagnostics

import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AutoBugReporterThreadingTest {
    private class TrackingSharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        val commitCount = AtomicInteger(0)
        val applyCount = AtomicInteger(0)

        override fun getAll(): MutableMap<String, *> = synchronized(data) { LinkedHashMap(data) }

        override fun getString(key: String?, defValue: String?): String? = synchronized(data) { (data[key] as? String) ?: defValue }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = synchronized(data) { (data[key] as? Set<String>)?.toMutableSet() ?: defValues }

        override fun getInt(key: String?, defValue: Int): Int = synchronized(data) { (data[key] as? Int) ?: defValue }

        override fun getLong(key: String?, defValue: Long): Long = synchronized(data) { (data[key] as? Long) ?: defValue }

        override fun getFloat(key: String?, defValue: Float): Float = synchronized(data) { (data[key] as? Float) ?: defValue }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = synchronized(data) { (data[key] as? Boolean) ?: defValue }

        override fun contains(key: String?): Boolean = synchronized(data) { data.containsKey(key) }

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

            private fun flush() {
                synchronized(data) {
                    if (clearAll) data.clear()
                    removals.forEach { data.remove(it) }
                    data.putAll(staged)
                }
            }

            override fun commit(): Boolean {
                commitCount.incrementAndGet()
                flush()
                return true
            }

            override fun apply() {
                applyCount.incrementAndGet()
                flush()
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    @Test
    fun `constructor defers mkdirs and disk load to ioDispatcher without main-thread commit`() {
        val parentDir = Files.createTempDirectory("bug-reporter-init-threading").toFile()
        val reportsDir = File(parentDir, "nested_reports_dir")
        val gate = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "bug-reporter-test-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        // Block the single IO worker so we can observe constructor side effects before IO runs.
        executor.execute { val _ = gate.await(5, TimeUnit.SECONDS) }

        try {
            val sp = TrackingSharedPreferences()
            sp.edit().putString("bug_unacknowledged_crash_id", "stale-crash-id").apply()
            sp.applyCount.set(0)
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(sp),
                reportsDir = reportsDir,
                installDefaultHandler = false,
                ioDispatcher = dispatcher,
            )

            assertFalse(
                "Constructor must not call reportsDir.mkdirs() synchronously on the caller thread",
                reportsDir.exists(),
            )
            assertEquals("Constructor must not call SharedPreferences.commit()", 0, sp.commitCount.get())

            gate.countDown()
            runBlocking { reporter.awaitPendingDiskWork() }

            assertTrue("reportsDir should be created on ioDispatcher", reportsDir.exists())
            assertEquals("Startup load must use apply(), never commit()", 0, sp.commitCount.get())
            assertTrue("Startup load should use async apply()", sp.applyCount.get() > 0)
        } finally {
            gate.countDown()
            dispatcher.close()
            val _ = executor.shutdownNow()
            val _ = parentDir.deleteRecursively()
        }
    }

    @Test
    fun `ui mutations serialize disk IO on ioDispatcher with zero commits while UncaughtExceptionHandler still commits`() {
        val reportsDir = Files.createTempDirectory("bug-reporter-mutations-threading").toFile()
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "bug-reporter-mutations-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()

        try {
            val sp = TrackingSharedPreferences()
            val prefs = Prefs(sp)
            val launchedUrls = mutableListOf<String>()
            val reporter = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                urlLauncher = { _, url ->
                    launchedUrls += url
                    true
                },
                ioDispatcher = dispatcher,
            )
            runBlocking { reporter.awaitPendingDiskWork() }
            assertEquals(0, sp.commitCount.get())

            // Fatal UncaughtExceptionHandler MUST still use synchronous commit() + disk write.
            reporter.createUncaughtExceptionHandler(null)
                .uncaughtException(Thread("main"), IllegalStateException("Synthetic fatal crash"))
            assertEquals("UncaughtExceptionHandler must commit synchronously", 1, sp.commitCount.get())
            val crashReport = reporter.pendingCrashPrompt.value
            assertNotNull(crashReport)

            // Reset commit baseline: no normal UI mutation may invoke commit().
            val commitsAfterFatal = sp.commitCount.get()

            reporter.dismissCrashPrompt(crashReport!!.id)
            assertNull(reporter.pendingCrashPrompt.value)
            assertEquals(commitsAfterFatal, sp.commitCount.get())

            reporter.reopenCrashPrompt(crashReport.id)
            assertNotNull(reporter.pendingCrashPrompt.value)
            assertEquals(commitsAfterFatal, sp.commitCount.get())

            val payload = reporter.sendBugReportToGitHub(ctx = null, report = crashReport)
            assertEquals(1, launchedUrls.size)
            assertEquals(payload.issueUrl, launchedUrls.single())
            assertEquals(BugReportStatus.SENT, reporter.reports.value.first { it.id == crashReport.id }.status)
            assertEquals(commitsAfterFatal, sp.commitCount.get())

            val extra = reporter.captureEvent(
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "Second report",
                message = "Details",
            )!!
            assertEquals(commitsAfterFatal, sp.commitCount.get())

            runBlocking {
                val snapshot = reporter.snapshotReportsAsync()
                assertEquals(2, snapshot.reports.size)
                reporter.clearAllAsync()
                assertTrue(reporter.reports.value.isEmpty())
                assertTrue(reportsDir.listFiles()?.isEmpty() != false)

                reporter.restoreReportsAsync(snapshot)
                assertEquals(2, reporter.reports.value.size)

                reporter.deleteReport(extra.id)
                reporter.awaitPendingDiskWork()
            }

            assertEquals(1, reporter.reports.value.size)
            assertFalse(File(reportsDir, "${extra.id}.json").exists())
            assertEquals(
                "Zero SharedPreferences.commit() calls allowed outside UncaughtExceptionHandler",
                commitsAfterFatal,
                sp.commitCount.get(),
            )
        } finally {
            dispatcher.close()
            val _ = executor.shutdownNow()
            val _ = reportsDir.deleteRecursively()
        }
    }
}
