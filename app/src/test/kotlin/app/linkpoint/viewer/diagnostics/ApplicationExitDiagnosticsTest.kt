package app.linkpoint.viewer.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ApplicationExitDiagnosticsTest {
    private val forbidNetworkUpload: (String, ByteArray, Map<String, String>) -> Int = { endpoint, _, _ ->
        throw AssertionError("Unexpected network upload to $endpoint during unit test")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun historicalExitDiagnosticsIncludeStructuredMetadataAndPreserveFingerprint() = runTest {
        val reportsDir = Files.createTempDirectory("linkpoint-exit-diagnostics").toFile()
        try {
            val sp = InMemorySharedPreferences()
            sp.edit().putBoolean("bug_auto_upload", false).commit()
            val prefs = Prefs(sp)
            val testDispatcher = StandardTestDispatcher()
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()

            // First startup crash with bare "crash" description and no traceInputStream (issue #852 shape).
            reporter.ingestHistoricalExitRecords(
                listOf(
                    AutoBugReporter.HistoricalExitRecord(
                        reason = ApplicationExitInfo.REASON_CRASH,
                        status = 0,
                        timestampMs = 1_797_372_665_000L,
                        processName = "app.linkpoint.viewer",
                        description = "crash",
                        traceText = "",
                        importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                        pssKb = 84_200L,
                        rssKb = 142_000L,
                        pid = 12345,
                        traceSource = "unavailable",
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            val firstReport = reporter.reports.value.firstOrNull()
            assertNotNull(firstReport)
            assertEquals(BugReportSeverity.FATAL_CRASH, firstReport!!.severity)
            assertTrue(firstReport.message.contains("crash"))
            assertTrue(firstReport.message.contains("reason=REASON_CRASH(4)"))
            assertTrue(firstReport.message.contains("status=0"))
            assertTrue(firstReport.message.contains("importance=IMPORTANCE_FOREGROUND(100)"))
            assertTrue(firstReport.message.contains("pid=12345"))
            assertTrue(firstReport.message.contains("pss=84200KB"))
            assertTrue(firstReport.message.contains("rss=142000KB"))
            assertTrue(firstReport.message.contains("trace=unavailable"))
            assertTrue(firstReport.stackTrace.contains("ApplicationExitInfo (traceInputStream: unavailable):"))
            assertTrue(firstReport.stackTrace.contains("reason: REASON_CRASH (4)"))
            assertTrue(firstReport.stackTrace.contains("importance: IMPORTANCE_FOREGROUND (100)"))

            val firstFingerprint = firstReport.fingerprint

            // Second occurrence with different pid/pss/timestamp must deduplicate onto the same fingerprint.
            reporter.ingestHistoricalExitRecords(
                listOf(
                    AutoBugReporter.HistoricalExitRecord(
                        reason = ApplicationExitInfo.REASON_CRASH,
                        status = 0,
                        timestampMs = 1_797_372_725_000L,
                        processName = "app.linkpoint.viewer",
                        description = "crash",
                        traceText = "",
                        importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                        pssKb = 91_000L,
                        rssKb = 155_000L,
                        pid = 54321,
                        traceSource = "unavailable",
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(1, reporter.reports.value.size)
            val deduped = reporter.reports.value.first()
            assertEquals(firstFingerprint, deduped.fingerprint)
            assertEquals(2, deduped.occurrenceCount)

            // Native SIGSEGV crash includes symbolic POSIX signal name and redacted trace.
            reporter.ingestHistoricalExitRecords(
                listOf(
                    AutoBugReporter.HistoricalExitRecord(
                        reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
                        status = 11,
                        timestampMs = 1_797_372_800_000L,
                        processName = "app.linkpoint.viewer",
                        description = "native crash token=ghp_superSecretNativeToken123456789",
                        traceText =
                        "backtrace:\n  #00 pc 00042a10 libfilament-jni.so " +
                            "(cap=https://sim.agni.lindenlab.com:12043/cap/secret-cap-id)",
                        importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                        pssKb = 110_000L,
                        rssKb = 190_000L,
                        pid = 67890,
                        traceSource = "binary_tombstone",
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            val nativeReport = reporter.reports.value.first { it.severity == BugReportSeverity.NATIVE_OR_ANR }
            assertTrue(nativeReport.message.contains("status=11 (SIGSEGV)"))
            assertTrue(nativeReport.message.contains("reason=REASON_CRASH_NATIVE(5)"))
            assertTrue(nativeReport.message.contains("trace=binary_tombstone"))
            assertFalse(nativeReport.message.contains("ghp_superSecretNativeToken123456789"))
            assertTrue(nativeReport.stackTrace.contains("libfilament-jni.so"))
            assertFalse(nativeReport.stackTrace.contains("secret-cap-id"))
            assertTrue(
                "Generic non-Vulkan native crash must not latch Vulkan Auto fallback",
                prefs.vulkanAutoFallbackFingerprint.isEmpty(),
            )

            // Filament Vulkan CommandBufferAgeCounter native abort (issue #2286) must latch Auto fallback.
            reporter.ingestHistoricalExitRecords(
                listOf(
                    AutoBugReporter.HistoricalExitRecord(
                        reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
                        status = 6,
                        timestampMs = 1_797_372_900_000L,
                        processName = "app.linkpoint.viewer",
                        description = "crash",
                        traceText =
                        "SIGABRT\n" +
                            "terminating due to uncaught exception of type N5utils17PreconditionPanicE: Precondition\n" +
                            "in count:153\n" +
                            "reason: CommandBufferAgeCounter: 91 ages in flight exceeds MAX_ACTIVE=90\n" +
                            "base.apk!libfilament-jni.so",
                        importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                        pssKb = 130_000L,
                        rssKb = 227_959L,
                        pid = 16960,
                        traceSource = "binary_tombstone",
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(
                "Filament Vulkan CommandBufferAgeCounter crash must latch vulkanAutoFallbackFingerprint",
                prefs.vulkanAutoFallbackFingerprint.isNotEmpty(),
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun extractBoundedExitTraceHandlesTextTruncationRedactionAndBinaryTombstones() {
        // 1. Null and empty streams.
        val unavailable = AutoBugReporter.extractBoundedExitTrace(null)
        assertEquals("", unavailable.text)
        assertEquals("unavailable", unavailable.source)

        val empty = AutoBugReporter.extractBoundedExitTrace(ByteArray(0).inputStream())
        assertEquals("", empty.text)
        assertEquals("empty", empty.source)

        // 2. Oversized plain-text trace is bounded and redacted.
        val bigText =
            buildString {
                appendLine("Cmd line: app.linkpoint.viewer")
                appendLine("Authorization: Bearer superSecretBearerToken999")
                appendLine("Cap: https://sim.agni.lindenlab.com:12043/cap/abcdef123456")
                for (i in 1..200) {
                    appendLine("  at app.linkpoint.viewer.StartupStep.step$i(StartupStep.kt:$i)")
                }
            }
        val textTrace =
            AutoBugReporter.extractBoundedExitTrace(
                inputStream = bigText.toByteArray(Charsets.UTF_8).inputStream(),
                maxReadBytes = 8_192,
                maxLines = 20,
                maxChars = 1_500,
            )
        assertEquals("text", textTrace.source)
        assertTrue(textTrace.text.contains("app.linkpoint.viewer"))
        assertTrue(textTrace.text.contains("... (trace truncated)"))
        assertTrue(textTrace.text.length <= 1_500)
        assertFalse(textTrace.text.contains("superSecretBearerToken999"))
        assertFalse(textTrace.text.contains("abcdef123456"))

        // 3. Binary protobuf tombstone (Android 12+ REASON_CRASH_NATIVE) extracts printable frames safely.
        val binaryTombstone =
            byteArrayOf(0x08, 0x00, 0x12, 0x10) +
                "SIGSEGV_SEGV_MAPERR".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x00, 0x01, 0x02, 0x03) +
                "libfilament-jni.so".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x00, 0x1A, 0x20) +
                "user@example.com".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x00, 0x00, 0xFF.toByte())
        val binaryTrace = AutoBugReporter.extractBoundedExitTrace(binaryTombstone.inputStream())
        assertEquals("binary_tombstone", binaryTrace.source)
        assertTrue(binaryTrace.text.contains("[Extracted printable strings from binary tombstone trace]"))
        assertTrue(binaryTrace.text.contains("SIGSEGV_SEGV_MAPERR"))
        assertTrue(binaryTrace.text.contains("libfilament-jni.so"))
        assertFalse(binaryTrace.text.contains("user@example.com"))
        assertFalse(binaryTrace.text.contains('\u0000'))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values?.toSet() }

            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }

            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }

            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }

            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }

            override fun remove(key: String?) = apply { if (key != null) updates[key] = null }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in updates) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
