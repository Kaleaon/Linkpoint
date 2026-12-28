package app.linkpoint.viewer.diagnostics

import android.content.SharedPreferences
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AutoBugReporterUndoTest {
    @Test
    fun snapshotClearAndRestoreRoundTripsCapturedBugReports() {
        val reportsDir = Files.createTempDirectory("bug-reporter-undo-test").toFile()
        try {
            val testDispatcher = StandardTestDispatcher()
            val prefs = Prefs(InMemorySharedPreferences())
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            reporter.captureException(
                throwable = IllegalStateException("Synthetic failure 1"),
                title = "First crash",
                syncToDisk = true,
            )
            reporter.captureException(
                throwable = IllegalArgumentException("Synthetic failure 2"),
                title = "Second crash",
                syncToDisk = true,
            )

            assertEquals(2, reporter.reports.value.size)
            val beforeIds = reporter.reports.value.map { it.id }

            val snapshot = reporter.snapshotReports()
            reporter.clearAll()
            assertTrue("clearAll must empty reports list", reporter.reports.value.isEmpty())
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(
                "clearAll must clear persisted json files",
                reportsDir.listFiles()?.isEmpty() != false,
            )

            reporter.restoreReports(snapshot)
            assertEquals(2, reporter.reports.value.size)
            assertEquals(
                beforeIds.toSet(),
                reporter.reports.value
                    .map { it.id }
                    .toSet(),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            // Verify restored reports were also re-persisted on disk for a fresh instance.
            val reloaded =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                beforeIds.toSet(),
                reloaded.reports.value
                    .map { it.id }
                    .toSet(),
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(
            key: String?,
            defValue: String?,
        ): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(
            key: String?,
            defValues: MutableSet<String>?,
        ): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(
            key: String?,
            defValue: Int,
        ): Int = (data[key] as? Int) ?: defValue

        override fun getLong(
            key: String?,
            defValue: Long,
        ): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(
            key: String?,
            defValue: Float,
        ): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(
            key: String?,
            defValue: Boolean,
        ): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl(data)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private class EditorImpl(
            private val target: LinkedHashMap<String, Any?>,
        ) : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(
                key: String?,
                value: String?,
            ) = apply { if (key != null) pending[key] = value }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ) = apply {
                if (key !=
                    null
                ) {
                    pending[key] = values?.toSet()
                }
            }

            override fun putInt(
                key: String?,
                value: Int,
            ) = apply { if (key != null) pending[key] = value }

            override fun putLong(
                key: String?,
                value: Long,
            ) = apply { if (key != null) pending[key] = value }

            override fun putFloat(
                key: String?,
                value: Float,
            ) = apply { if (key != null) pending[key] = value }

            override fun putBoolean(
                key: String?,
                value: Boolean,
            ) = apply { if (key != null) pending[key] = value }

            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) target.clear()
                for ((k, v) in pending) {
                    if (v == null) target.remove(k) else target[k] = v
                }
            }
        }
    }
}
