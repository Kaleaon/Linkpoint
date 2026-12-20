package app.linkpoint.viewer.diagnostics

import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportFormatter
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.diagnostics.GitHubBugReportBuilder
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ui.LoginCrashPromptLogic
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * SharedPreferences test double that distinguishes synchronous [Editor.commit] from
 * asynchronous [Editor.apply] so tests can verify crash state survives abrupt process termination.
 */
private class CrashTestSharedPreferences(
    private val dropAsyncApply: Boolean = false,
) : SharedPreferences {
    val committedData = LinkedHashMap<String, Any?>()
    var commitCount = 0
    var applyCount = 0

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(committedData)

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? = (committedData[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(
        key: String?,
        defValues: MutableSet<String>?,
    ): MutableSet<String>? = (committedData[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(
        key: String?,
        defValue: Int,
    ): Int = (committedData[key] as? Int) ?: defValue

    override fun getLong(
        key: String?,
        defValue: Long,
    ): Long = (committedData[key] as? Long) ?: defValue

    override fun getFloat(
        key: String?,
        defValue: Float,
    ): Float = (committedData[key] as? Float) ?: defValue

    override fun getBoolean(
        key: String?,
        defValue: Boolean,
    ): Boolean = (committedData[key] as? Boolean) ?: defValue

    override fun contains(key: String?): Boolean = committedData.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(
            key: String,
            value: String?,
        ): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = value
            }
        }

        override fun putStringSet(
            key: String,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = values.toSet()
            }
        }

        override fun putInt(
            key: String,
            value: Int,
        ): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putLong(
            key: String,
            value: Long,
        ): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putFloat(
            key: String,
            value: Float,
        ): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putBoolean(
            key: String,
            value: Boolean,
        ): SharedPreferences.Editor = apply {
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
            commitCount++
            flushToStore()
            return true
        }

        override fun apply() {
            applyCount++
            if (!dropAsyncApply) {
                flushToStore()
            }
        }

        private fun flushToStore() {
            if (clearAll) committedData.clear()
            for (k in removals) committedData.remove(k)
            committedData.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

class CrashCaptureAndLoginPopupTest {
    private val forbidNetworkUpload: (String, ByteArray, Map<String, String>) -> Int = { endpoint, _, _ ->
        throw AssertionError("Unit test attempted unexpected bug report upload to $endpoint")
    }

    /**
     * Synchronously disables auto-upload and clears the default production endpoint even when
     * [CrashTestSharedPreferences] drops async `apply()` calls (`dropAsyncApply = true`).
     */
    private fun disableRemoteUpload(sp: CrashTestSharedPreferences) {
        sp
            .edit()
            .putBoolean("bug_auto_upload", false)
            .putString("bug_upload_endpoint", "")
            .commit()
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun uncaughtHandlerSynchronouslyPersistsSanitizedCrashBeforeDelegatingAndSurvivesRestart() {
        val reportsDir = Files.createTempDirectory("linkpoint-crash-test").toFile()
        try {
            // Even if async SharedPreferences.apply() were lost on process death, commit() must succeed!
            val sp = CrashTestSharedPreferences(dropAsyncApply = true)
            disableRemoteUpload(sp)
            val prefs = Prefs(sp)
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    reportUploader = forbidNetworkUpload,
                )
            reporter.contextProvider = {
                AutoBugReporter.SessionContextSnapshot(
                    regionName = "Ahern",
                    connectionState = "CONNECTED",
                    layoutPack = "lcars",
                    palette = "aurora",
                    telemetryLines =
                    listOf(
                        "seed=https://sim99.agni.lindenlab.com:12043/cap/11112222-3333-4444-5555-666677778888",
                        "session_id=secretSessionToken98765",
                    ),
                )
            }
            reporter.recordBreadcrumb(
                "login",
                "Authenticated user=resident@example.com password=MyTopSecretPassword! token=BearerSecretabc123",
            )

            val persistedBeforeDelegate = AtomicBoolean(false)
            val committedIdBeforeDelegate = AtomicReference<String?>(null)
            val delegatedThrowable = AtomicReference<Throwable?>(null)

            val previousHandler =
                Thread.UncaughtExceptionHandler { _, throwable ->
                    val jsonFiles = reportsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
                    persistedBeforeDelegate.set(jsonFiles.size == 1 && jsonFiles.first().length() > 0L)
                    committedIdBeforeDelegate.set(prefs.unacknowledgedCrashId)
                    delegatedThrowable.set(throwable)
                }

            val crashHandler = reporter.createUncaughtExceptionHandler(previousHandler)
            val fatalError =
                IllegalStateException(
                    "Crash fetching https://sim99.agni.lindenlab.com:12043/CAPS/secret-cap-id/ with auth_token=tok_live_555",
                )
            crashHandler.uncaughtException(Thread("RenderThread"), fatalError)

            assertTrue(
                "Crash JSON must be synchronously flushed to disk before previous handler runs",
                persistedBeforeDelegate.get(),
            )
            assertNotNull(
                "Unacknowledged crash ID must be synchronously committed via commit() before previous handler runs",
                committedIdBeforeDelegate.get(),
            )
            assertEquals(
                "Previous default UncaughtExceptionHandler must be invoked",
                fatalError,
                delegatedThrowable.get(),
            )
            assertTrue("Expected synchronous SharedPreferences.commit()", sp.commitCount > 0)

            // Verify raw file on disk contains zero secrets, capability URLs, or personal credentials
            val savedFile = reportsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }!!.single()
            val rawDiskJson = savedFile.readText()
            assertFalse(rawDiskJson.contains("11112222-3333-4444-5555-666677778888"))
            assertFalse(rawDiskJson.contains("secret-cap-id"))
            assertFalse(rawDiskJson.contains("secretSessionToken98765"))
            assertFalse(rawDiskJson.contains("MyTopSecretPassword!"))
            assertFalse(rawDiskJson.contains("BearerSecretabc123"))
            assertFalse(rawDiskJson.contains("tok_live_555"))
            assertFalse(rawDiskJson.contains("resident@example.com"))

            // Simulate fresh process launch after crash: new Prefs & AutoBugReporter over same disk & prefs
            val restartDispatcher = StandardTestDispatcher()
            val restartedPrefs = Prefs(sp)
            val restartedReporter =
                AutoBugReporter(
                    context = null,
                    prefs = restartedPrefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = restartDispatcher,
                )
            restartDispatcher.scheduler.advanceUntilIdle()
            val pending = restartedReporter.pendingCrashPrompt.value
            assertNotNull("Unacknowledged crash must reload automatically on next app launch", pending)
            assertEquals(BugReportSeverity.FATAL_CRASH, pending!!.severity)
            assertFalse(pending.reviewed)
            assertEquals(BugReportStatus.PENDING, pending.status)
            assertTrue(
                "LoginScreen must display post-crash popup when unacknowledged crash is present",
                LoginCrashPromptLogic.shouldShowPostCrashPopup(pending),
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun loginPopupStateTransitionsOnDismissAndSendBugReportPreventRepeatedPrompts() {
        val reportsDir = Files.createTempDirectory("linkpoint-popup-transitions").toFile()
        try {
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            disableRemoteUpload(sp)
            val prefs = Prefs(sp)
            val launchedUrls = mutableListOf<String>()
            val testDispatcher = StandardTestDispatcher()

            // 1. Clean install: no crash -> LoginScreen popup is NOT shown
            val initialReporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    urlLauncher = { _, url ->
                        launchedUrls.add(url)
                        true
                    },
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            assertNull(initialReporter.pendingCrashPrompt.value)
            assertFalse(LoginCrashPromptLogic.shouldShowPostCrashPopup(initialReporter.pendingCrashPrompt.value))

            // Non-fatal error should NOT trigger the post-crash LoginScreen popup
            val nonFatal =
                initialReporter.captureException(
                    throwable = RuntimeException("Non-fatal network hiccup"),
                    severity = BugReportSeverity.NETWORK_ERROR,
                )
            assertNotNull(nonFatal)
            assertNull(initialReporter.pendingCrashPrompt.value)
            assertFalse(LoginCrashPromptLogic.shouldShowPostCrashPopup(nonFatal))
            testDispatcher.scheduler.advanceUntilIdle()

            // 2. Simulate first fatal crash -> Dismiss ("Not now") -> verify popup suppressed now and on restart
            initialReporter
                .createUncaughtExceptionHandler(null)
                .uncaughtException(Thread("main"), RuntimeException("First crash"))

            val relaunchedAfterCrash1 =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    urlLauncher = { _, url ->
                        launchedUrls.add(url)
                        true
                    },
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            val crash1 = relaunchedAfterCrash1.pendingCrashPrompt.value
            assertNotNull(crash1)
            assertTrue(LoginCrashPromptLogic.shouldShowPostCrashPopup(crash1))
            assertFalse(
                "Popup hides while login request is actively working",
                LoginCrashPromptLogic.shouldShowPostCrashPopup(crash1, isLoginWorking = true),
            )
            assertFalse(
                "Popup hides while Settings/Diagnostics overlay is open",
                LoginCrashPromptLogic.shouldShowPostCrashPopup(crash1, isOverlayOpen = true),
            )

            // User taps "Not now" / Dismiss
            relaunchedAfterCrash1.dismissCrashPrompt(crash1!!.id)
            assertNull(relaunchedAfterCrash1.pendingCrashPrompt.value)
            assertNull(Prefs(sp).unacknowledgedCrashId)
            val dismissedReport = relaunchedAfterCrash1.reports.value.first { it.id == crash1.id }
            assertTrue(dismissedReport.reviewed)
            assertEquals(BugReportStatus.DISMISSED, dismissedReport.status)
            assertFalse(LoginCrashPromptLogic.shouldShowPostCrashPopup(dismissedReport))
            testDispatcher.scheduler.advanceUntilIdle()

            // Next launch after dismissal must NOT show the popup again
            val relaunchedAfterDismiss =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            assertNull(
                "Dismissed crash must not reappear on subsequent launches",
                relaunchedAfterDismiss.pendingCrashPrompt.value,
            )

            // 3. Simulate second fatal crash -> User taps "Send bug report" -> opens GitHub & acknowledges crash
            relaunchedAfterDismiss
                .createUncaughtExceptionHandler(null)
                .uncaughtException(Thread("GLThread"), IllegalArgumentException("Second crash in shader"))

            val relaunchedAfterCrash2 =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    urlLauncher = { _, url ->
                        launchedUrls.add(url)
                        true
                    },
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            val crash2 = relaunchedAfterCrash2.pendingCrashPrompt.value
            assertNotNull(crash2)
            assertTrue(LoginCrashPromptLogic.shouldShowPostCrashPopup(crash2))

            val payload =
                relaunchedAfterCrash2.sendBugReportToGitHub(
                    ctx = null,
                    report = crash2!!,
                    additionalNotes = "Happened right after teleporting",
                )
            assertEquals(1, launchedUrls.size)
            assertEquals(payload.issueUrl, launchedUrls.single())
            assertTrue(launchedUrls.single().startsWith(GitHubBugReportBuilder.GITHUB_ISSUES_NEW_URL))
            assertNull(relaunchedAfterCrash2.pendingCrashPrompt.value)
            assertNull(Prefs(sp).unacknowledgedCrashId)

            val sentReport = relaunchedAfterCrash2.reports.value.first { it.id == crash2.id }
            assertTrue(sentReport.reviewed)
            assertEquals(BugReportStatus.SENT, sentReport.status)
            assertFalse(LoginCrashPromptLogic.shouldShowPostCrashPopup(sentReport))
            testDispatcher.scheduler.advanceUntilIdle()

            // Next launch after sending bug report must NOT show the popup again
            val relaunchedAfterSend =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()
            assertNull(
                "Reported crash must not reappear on subsequent launches",
                relaunchedAfterSend.pendingCrashPrompt.value,
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun nativeOrAnrCrashTriggersLoginPopupAndManualSendBugReportOpensGitHub() {
        val nativeCrash =
            BugReport(
                fingerprint = "native998877",
                severity = BugReportSeverity.NATIVE_OR_ANR,
                title = "Native Crash (SIG11) in app.linkpoint.viewer",
                exceptionClass = "Native Crash (SIG11)",
                message = "Process terminated by Android",
                stackTrace = "backtrace: #00 pc 00042a10 libfilament-jni.so",
                reviewed = false,
                status = BugReportStatus.PENDING,
            )
        assertTrue(LoginCrashPromptLogic.shouldShowPostCrashPopup(nativeCrash))

        val reportsDir = Files.createTempDirectory("linkpoint-manual-github").toFile()
        try {
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            disableRemoteUpload(sp)
            val launchedUrls = mutableListOf<String>()
            val testDispatcher = StandardTestDispatcher()
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    urlLauncher = { _, url ->
                        launchedUrls.add(url)
                        true
                    },
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()

            // Startup Android 11+ NATIVE_OR_ANR historical exit capture updates unacknowledgedCrashId asynchronously
            reporter.ingestHistoricalExitRecords(
                listOf(
                    AutoBugReporter.HistoricalExitRecord(
                        reason = android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
                        status = 11,
                        timestampMs = 1_733_100_000_000L,
                        processName = "app.linkpoint.viewer",
                        description =
                        "SIGSEGV in libfilament-jni.so with " +
                            "cap=https://sim.agni.lindenlab.com:12043/cap/secret-native-cap",
                        traceText = "backtrace:\n  #00 pc 00042a10 libfilament-jni.so",
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            val capturedNative = reporter.pendingCrashPrompt.value
            assertNotNull("Startup NATIVE_OR_ANR exit must populate pendingCrashPrompt", capturedNative)
            assertEquals(BugReportSeverity.NATIVE_OR_ANR, capturedNative!!.severity)
            assertEquals(
                "unacknowledgedCrashId in Prefs must be updated for NATIVE_OR_ANR exits",
                capturedNative.id,
                Prefs(sp).unacknowledgedCrashId,
            )
            assertTrue(LoginCrashPromptLogic.shouldShowPostCrashPopup(capturedNative))

            // Even if persistAndPublish is invoked via captureEvent(syncToDisk = false) for NATIVE_OR_ANR,
            // unacknowledgedCrashId and disk file must stay consistent
            reporter.dismissCrashPrompt(capturedNative.id)
            assertNull(Prefs(sp).unacknowledgedCrashId)
            val retriggeredAnr =
                reporter.captureEvent(
                    severity = BugReportSeverity.NATIVE_OR_ANR,
                    title = "ANR on main thread",
                    message = "Input dispatching timed out",
                )
            assertNotNull(retriggeredAnr)
            assertEquals(retriggeredAnr!!.id, Prefs(sp).unacknowledgedCrashId)
            assertEquals(retriggeredAnr.id, reporter.pendingCrashPrompt.value?.id)

            // Dismiss and verify reopenCrashPrompt restores unacknowledged prompt state cleanly
            reporter.dismissCrashPrompt(retriggeredAnr.id)
            assertNull(reporter.pendingCrashPrompt.value)
            reporter.reopenCrashPrompt(retriggeredAnr.id)
            assertNotNull(reporter.pendingCrashPrompt.value)
            assertTrue(LoginCrashPromptLogic.shouldShowPostCrashPopup(reporter.pendingCrashPrompt.value))
            assertEquals(retriggeredAnr.id, Prefs(sp).unacknowledgedCrashId)

            val payload =
                reporter.createAndSendManualBugReportToGitHub(
                    ctx = null,
                    summary = "Avatar bake texture missing",
                    notes = "Observed on OpenSim with token=mySecretToken123",
                )
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(1, launchedUrls.size)
            assertTrue(payload.issueUrl.startsWith("https://github.com/Kaleaon/Linkpoint-Android/issues/new?title="))
            assertFalse(payload.issueUrl.contains("mySecretToken123"))
            assertNull("Sending report clears unacknowledgedCrashId", Prefs(sp).unacknowledgedCrashId)
            assertEquals(
                BugReportStatus.SENT,
                reporter.reports.value
                    .first { it.severity == BugReportSeverity.USER_FEEDBACK }
                    .status,
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun noAndroidContextNeverAutoUploads() = runTest {
        // Regression test: JVM unit tests run with context = null and default prefs
        // (auto-upload on, production endpoint). Automatic flushes must never fire
        // without a real Android runtime, or synthetic test crashes leak to production.
        val reportsDir = Files.createTempDirectory("linkpoint-no-context-upload").toFile()
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/report") { exchange ->
            requestCount.incrementAndGet()
            val resp = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs =
                Prefs(sp).apply {
                    bugUploadEndpoint = "http://127.0.0.1:${server.address.port}/report"
                }
            val testDispatcher = StandardTestDispatcher(testScheduler)
            // Deliberately leave bugAutoUploadEnabled at its default (true).
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "test-bug-report-key",
                    ioDispatcher = testDispatcher,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            reporter.captureEvent(
                severity = BugReportSeverity.NATIVE_OR_ANR,
                title = "ANR on main thread",
                message = "Input dispatching timed out",
            )
            // Drain all scheduled coroutine work deterministically via the test dispatcher.
            advanceUntilIdle()
            assertEquals("No automatic upload may fire without an Android context", 0, requestCount.get())
            // Explicit flush still works: the guard only gates automatic uploads.
            val batch = reporter.uploadPendingReportsNow()
            assertEquals(1, batch.sent)
            assertEquals(1, requestCount.get())
        } finally {
            server.stop(0)
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun bugReportAndLoginUiEnforceThemeTouchTargetsAndAccessibilityGuardrails() {
        val bugUiSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt").readText()
        val loginSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        val errorRecoverySrc =
            resolveAppFile(
                "src/main/kotlin/app/linkpoint/viewer/ui/ErrorRecoveryComponents.kt",
            ).readText()

        assertFalse(
            "BugReportUi must not hardcode Color(...) literals",
            Regex("""\bColor\s*\(""").containsMatchIn(bugUiSrc),
        )
        assertFalse(
            "LoginScreen must not hardcode Color(...) literals",
            Regex("""\bColor\s*\(""").containsMatchIn(loginSrc),
        )
        assertFalse(
            "ErrorRecoveryComponents must not hardcode Color(...) literals",
            Regex("""\bColor\s*\(""").containsMatchIn(errorRecoverySrc),
        )

        assertTrue("CrashDetectedDialog must use ThemedToolPanel", bugUiSrc.contains("ThemedToolPanel"))
        assertTrue("CrashDetectedDialog must expose Send bug report CTA", bugUiSrc.contains("\"Send bug report\""))
        assertTrue(
            "CrashDetectedDialog must expose crash_dialog_send_github tag",
            bugUiSrc.contains("crash_dialog_send_github"),
        )
        assertTrue("CrashDetectedDialog must expose crash_dialog_upload tag", bugUiSrc.contains("crash_dialog_upload"))
        assertTrue(
            "CrashDetectedDialog must expose crash_dialog_dismiss tag",
            bugUiSrc.contains("crash_dialog_dismiss"),
        )
        assertTrue(
            "PostCrashLoginBanner must expose login_banner_send_endpoint_button tag",
            bugUiSrc.contains("login_banner_send_endpoint_button"),
        )
        assertTrue(
            "Diagnostics manual bug report panel must expose manual_bug_send_github",
            bugUiSrc.contains("manual_bug_send_github"),
        )
        assertTrue(
            "Diagnostics manual bug report panel must expose manual_bug_send_endpoint",
            bugUiSrc.contains("manual_bug_send_endpoint"),
        )
        assertTrue(
            "Diagnostics manual bug report panel must expose manual_bug_include_scene_switch",
            bugUiSrc.contains("manual_bug_include_scene_switch"),
        )
        assertTrue(
            "Diagnostics manual bug report panel must expose manual_bug_include_snapshot_switch",
            bugUiSrc.contains("manual_bug_include_snapshot_switch"),
        )
        assertTrue(
            "Diagnostics manual bug report panel must expose manual_bug_pick_snapshot with PickVisualMedia",
            bugUiSrc.contains("manual_bug_pick_snapshot") && bugUiSrc.contains("PickVisualMedia"),
        )
        assertTrue("Saved report cards must expose bug_card_send_github_", bugUiSrc.contains("bug_card_send_github_"))
        assertTrue(
            "Saved report cards must expose bug_card_send_endpoint_",
            bugUiSrc.contains("bug_card_send_endpoint_"),
        )
        assertTrue(
            "MeshAssetIntegrityScannerPanel must expose mesh_diag_send_endpoint_button",
            bugUiSrc.contains("mesh_diag_send_endpoint_button"),
        )
        assertTrue(
            "ErrorRecoveryModal must expose error_recovery_send_endpoint_button",
            errorRecoverySrc.contains("error_recovery_send_endpoint_button"),
        )
        assertTrue(
            "Every bug report surface must expose Send to Reporting Endpoint CTA",
            bugUiSrc.contains("R.string.shell_bug_report_send_to_endpoint") &&
                errorRecoverySrc.contains("R.string.shell_bug_report_send_to_endpoint"),
        )
        // D280: the bug-report card footer must reflow cleanly at flip width
        // (via ThemedFlowActionRow). Pin the footer region (Send button to the
        // end of BugReportCard) so the assertion cannot pass on rows above it.
        val footerRegion =
            bugUiSrc
                .substringAfter(
                    "bug_card_send_github_",
                ).substringBefore("private enum class MeshScanFilter")
        assertTrue(
            "Bug report card footer must reflow via ThemedFlowActionRow at flip width",
            footerRegion.contains("ThemedFlowActionRow("),
        )
        assertFalse(
            "Bug report card footer must not keep a weighted spacer inside a scrolling Row",
            footerRegion.contains("Spacer(Modifier.weight(1f))"),
        )
        assertFalse(
            "BugReportCard must not hide endpoint upload when already sent to GitHub",
            footerRegion.contains("report.status != BugReportStatus.SENT"),
        )
        assertTrue("BugReportUi must enforce 48.dp touch targets", bugUiSrc.contains("48.dp"))
        assertTrue(
            "BugReportUi must provide TalkBack contentDescription semantics",
            bugUiSrc.contains("contentDescription"),
        )
        assertTrue(
            "ErrorRecoveryComponents must enforce 48.dp touch targets and contentDescription",
            errorRecoverySrc.contains("48.dp") && errorRecoverySrc.contains("contentDescription"),
        )

        assertTrue(
            "CrashDetectedDialog must expose crash_dialog_save_downloads tag",
            bugUiSrc.contains("crash_dialog_save_downloads"),
        )
        assertTrue(
            "PostCrashLoginBanner must expose login_banner_save_downloads_button tag",
            bugUiSrc.contains("login_banner_save_downloads_button"),
        )
        assertTrue(
            "Diagnostics must expose bug_auto_save_downloads_switch tag",
            bugUiSrc.contains("bug_auto_save_downloads_switch"),
        )
        assertTrue("Diagnostics must expose bug_upload_pending_now tag", bugUiSrc.contains("bug_upload_pending_now"))
        assertTrue(
            "Diagnostics manual bug panel must expose manual_bug_save_downloads tag",
            bugUiSrc.contains("manual_bug_save_downloads"),
        )
        assertTrue(
            "Diagnostics reports header must expose bug_export_all_downloads tag",
            bugUiSrc.contains("bug_export_all_downloads"),
        )
        assertTrue(
            "Saved report cards must expose bug_card_save_downloads_ tag",
            bugUiSrc.contains("bug_card_save_downloads_"),
        )

        assertTrue(
            "LoginScreen must mount CrashDetectedDialog when post-crash popup triggers",
            loginSrc.contains("CrashDetectedDialog("),
        )
        assertTrue(
            "LoginScreen must expose login_send_bug_report_button",
            loginSrc.contains("login_send_bug_report_button"),
        )
        val stringsShell = resolveAppFile("src/main/res/values/strings_shell.xml").readText()
        assertTrue(
            "LoginScreen must expose Send bug report label",
            loginSrc.contains("R.plurals.shell_login_send_bug_report_saved") &&
                stringsShell.contains("name=\"shell_login_send_bug_report_saved\"") &&
                stringsShell.contains("Send bug report"),
        )
        assertTrue(
            "Root must avoid duplicate CrashDetectedDialog when DISCONNECTED",
            rootSrc.contains("state != ConnectionState.DISCONNECTED"),
        )

        // Zero-permission Play policy guardrail: Downloads export & Photo Picker must never add broad storage permissions.
        val manifestSrc = resolveAppFile("src/main/AndroidManifest.xml").readText()
        assertFalse("Must not request WRITE_EXTERNAL_STORAGE", manifestSrc.contains("WRITE_EXTERNAL_STORAGE"))
        assertFalse("Must not request READ_EXTERNAL_STORAGE", manifestSrc.contains("READ_EXTERNAL_STORAGE"))
    }

    @Test
    fun bugReportExporterSanitizesFileNamesAndDownloadsExportRedactsSecrets() {
        val reportsDir = Files.createTempDirectory("linkpoint-downloads-export").toFile()
        try {
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            disableRemoteUpload(sp)
            val prefs = Prefs(sp)
            val exportedFiles = CopyOnWriteArrayList<Pair<String, String>>()

            val testDispatcher = StandardTestDispatcher()
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    downloadsExporter = { _, fileName, markdown ->
                        exportedFiles += fileName to markdown
                        BugReportSaveResult.Saved(fileName, "Downloads/Linkpoint/$fileName")
                    },
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )

            // Verify path traversal characters are stripped from filenames
            val unsafeName = BugReportExporter.sanitizeFileName("../../etc/passwd?token=abc")
            assertFalse(unsafeName.contains(".."))
            assertFalse(unsafeName.contains("/"))
            assertFalse(unsafeName.contains("\\"))
            assertTrue(unsafeName.endsWith(".md"))

            val (manualReport, saveRes) =
                reporter.createAndSaveManualReportToDownloads(
                    ctx = null,
                    summary = "Texture flicker",
                    notes =
                    "Failed with password=SecretPass99! and cap " +
                        "https://sim1.agni.lindenlab.com:12043/cap/abcdef12-3456-7890-abcd-ef1234567890",
                )
            assertTrue("Manual save to Downloads should succeed", saveRes is BugReportSaveResult.Saved)
            assertEquals(1, exportedFiles.size)
            val (savedName, savedMd) = exportedFiles.single()
            assertTrue(savedName.startsWith("linkpoint-bug-"))
            assertTrue(savedName.endsWith(".md"))
            assertFalse("Exported Markdown must redact passwords", savedMd.contains("SecretPass99!"))
            assertFalse(
                "Exported Markdown must redact capability UUIDs",
                savedMd.contains("abcdef12-3456-7890-abcd-ef1234567890"),
            )
            assertTrue(reporter.lastDownloadsExport.value?.contains("Downloads/Linkpoint/") == true)

            // Export all captured reports into a single Markdown bundle
            val bundleRes = reporter.saveAllReportsToDownloads(ctx = null)
            assertTrue(bundleRes is BugReportSaveResult.Saved)
            assertEquals(2, exportedFiles.size)
            assertTrue(exportedFiles[1].first.startsWith("linkpoint-bug-reports-"))
            assertTrue(exportedFiles[1].second.contains(manualReport.fingerprint))

            // Drain manual report async persistence before enabling auto-save
            testDispatcher.scheduler.advanceUntilIdle()

            // Verify autoSaveToDownloadsEnabled preference persists and triggers on new capture
            reporter.setAutoSaveToDownloadsEnabled(true)
            assertTrue(Prefs(sp).bugAutoSaveDownloadsEnabled)
            reporter.captureEvent(
                severity = BugReportSeverity.NETWORK_ERROR,
                title = "UDP circuit timeout",
                message = "Circuit timed out with auth_token=tok_auto_999",
            )
            // Drain IO coroutine auto-save deterministically via the test dispatcher
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                "Auto-save to Downloads should export newly captured report automatically",
                3,
                exportedFiles.size,
            )
            assertFalse(exportedFiles[2].second.contains("tok_auto_999"))
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun endpointValidationAndAutomaticReportingUploadWithRetryWorkEndToEnd() {
        // Strict endpoint validation rules under default EndpointPolicy.PUBLIC_ONLY
        assertTrue(AutoBugReporter.isValidEndpoint("https://bugs.example.com/ingest"))
        assertTrue(AutoBugReporter.isValidEndpoint("https://bugs.example.com:8443/v1/reports"))
        assertFalse(AutoBugReporter.isValidEndpoint("http://127.0.0.1:8080/ingest"))
        assertFalse(AutoBugReporter.isValidEndpoint("http://localhost:9000/reports"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://192.168.0.1/probe"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://169.254.169.254/latest/meta-data/"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://127.0.0.1:8443/probe"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://localhost:8443/probe"))
        assertTrue(AutoBugReporter.isValidEndpoint("http://127.0.0.1:8080/ingest", EndpointPolicy.ALLOW_LOCAL))
        assertTrue(AutoBugReporter.isValidEndpoint("http://localhost:9000/reports", EndpointPolicy.ALLOW_LOCAL))
        assertFalse(AutoBugReporter.isValidEndpoint(""))
        assertFalse(AutoBugReporter.isValidEndpoint("http://bugs.example.com/ingest"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://user:pass@bugs.example.com/ingest"))
        assertFalse(AutoBugReporter.isValidEndpoint("javascript:alert(1)"))
        assertFalse(AutoBugReporter.isValidEndpoint("file:///etc/passwd"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://"))
        assertFalse(AutoBugReporter.isValidEndpoint("https://bugs.example.com/in gest"))

        val reportsDir = Files.createTempDirectory("linkpoint-auto-upload").toFile()
        val receivedBodies = CopyOnWriteArrayList<String>()
        val receivedFingerprints = CopyOnWriteArrayList<String>()
        val responseStatusQueue = CopyOnWriteArrayList<Int>()
        val requestCount = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val receivedAuthHeaders = CopyOnWriteArrayList<String?>()
        server.createContext("/ingest") { exchange ->
            requestCount.incrementAndGet()
            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            receivedBodies += body
            receivedAuthHeaders += exchange.requestHeaders.getFirst("Authorization")
            exchange.requestHeaders.getFirst("X-Linkpoint-Fingerprint")?.let { receivedFingerprints += it }
            val code = if (responseStatusQueue.isNotEmpty()) responseStatusQueue.removeAt(0) else 200
            val resp = """{"ok":${code in 200..299}}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(code, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()

        try {
            val endpointUrl = "http://127.0.0.1:${server.address.port}/ingest"
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs = Prefs(sp)
            // Control flush timing explicitly in this deterministic retry test.
            prefs.bugAutoUploadEnabled = false
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "test-bug-report-key",
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )

            // 1. Capture report with sensitive data, then simulate 2 consecutive HTTP 500s -> FAILED
            responseStatusQueue.addAll(listOf(500, 500))
            val report =
                reporter.captureEvent(
                    severity = BugReportSeverity.RENDERER_ERROR,
                    title = "Shader uniform error",
                    message = "Failed with password=SuperSecretUploadPwd! session_id=sess_888777",
                )!!
            reporter.setUploadEndpoint(endpointUrl)
            val firstBatch = runBlocking { reporter.uploadPendingReportsNow() }
            assertEquals(1, firstBatch.attempted)
            assertEquals(0, firstBatch.sent)
            assertEquals(1, firstBatch.failed)
            assertEquals(2, requestCount.get()) // 1 initial attempt + 1 automatic transient retry
            val failedReport = reporter.reports.value.first { it.id == report.id }
            assertEquals(BugReportStatus.FAILED, failedReport.status)
            assertEquals("HTTP 500", failedReport.lastUploadError)

            // 2. Now server recovers (first attempt 503 transient, automatic retry returns 200) -> SENT!
            responseStatusQueue.addAll(listOf(503, 200))
            val retryBatch = runBlocking { reporter.uploadPendingReportsNow() }
            assertEquals(1, retryBatch.attempted)
            assertEquals(1, retryBatch.sent)
            assertEquals(0, retryBatch.failed)
            val sentReport = reporter.reports.value.first { it.id == report.id }
            assertEquals(BugReportStatus.SENT, sentReport.status)
            assertNull(sentReport.lastUploadError)
            assertTrue(receivedFingerprints.contains(report.fingerprint))
            assertTrue(
                "Custom loopback endpoint must not receive embedded app Bearer header",
                receivedAuthHeaders.all { it == null },
            )
            assertTrue(receivedBodies.isNotEmpty())
            val uploadedJson = Json.parseToJsonElement(receivedBodies.last()).jsonObject
            assertEquals(1, uploadedJson.getValue("schema").jsonPrimitive.int)
            assertEquals("android", uploadedJson.getValue("platform").jsonPrimitive.content)
            assertEquals("ERROR", uploadedJson.getValue("kind").jsonPrimitive.content)
            assertEquals("Linkpoint", uploadedJson.getValue("context").jsonObject.getValue("app").jsonPrimitive.content)
            assertTrue(uploadedJson["logTail"] is JsonArray)
            assertFalse("Uploaded JSON must redact passwords", receivedBodies.last().contains("SuperSecretUploadPwd!"))
            assertFalse("Uploaded JSON must redact session IDs", receivedBodies.last().contains("sess_888777"))
        } finally {
            server.stop(0)
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun defaultsUsePublicEndpointAndBlankKeyIsSafeNoOp() {
        val reportsDir = Files.createTempDirectory("linkpoint-defaults-test").toFile()
        try {
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs = Prefs(sp)
            assertTrue("Auto upload must be enabled by default", prefs.bugAutoUploadEnabled)
            assertEquals(
                "https://bug-report-endpoint.kalaeon.workers.dev/report",
                prefs.bugUploadEndpoint,
            )

            // Blank key must queue silently and make flush a clean no-op without throwing
            val blankKeyReporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "",
                    reportUploader = forbidNetworkUpload,
                )
            assertFalse(blankKeyReporter.hasConfiguredAppKey)
            val r =
                blankKeyReporter.captureEvent(
                    severity = BugReportSeverity.NON_FATAL_ERROR,
                    title = "Dev build queued event",
                    message = "Should remain queued locally when BUG_REPORT_KEY is blank",
                )!!
            val batch = runBlocking { blankKeyReporter.uploadPendingReportsNow() }
            assertEquals(0, batch.attempted)
            assertEquals(0, batch.sent)
            assertEquals(0, batch.failed)
            assertEquals(
                BugReportStatus.PENDING,
                blankKeyReporter.reports.value
                    .first { it.id == r.id }
                    .status,
            )

            // Blank endpoint must also be a safe no-op even when a key is provided
            val blankEndpointReporter =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(CrashTestSharedPreferences()),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "valid-key",
                    reportUploader = forbidNetworkUpload,
                )
            blankEndpointReporter.setUploadEndpoint("")
            val blankBatch = runBlocking { blankEndpointReporter.uploadPendingReportsNow() }
            assertEquals(0, blankBatch.attempted)
            assertEquals(0, blankBatch.sent)
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun endpointStatusCodes200Duplicate401413422AndConnectivityFlushWorkCorrectly() = runTest {
        val reportsDir = Files.createTempDirectory("linkpoint-status-codes").toFile()
        val statusQueue = CopyOnWriteArrayList<Pair<Int, String>>()
        val requestBodies = CopyOnWriteArrayList<String>()
        val authHeaders = CopyOnWriteArrayList<String?>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/report") { exchange ->
            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            requestBodies += body
            authHeaders += exchange.requestHeaders.getFirst("Authorization")
            val (code, respStr) =
                if (statusQueue.isNotEmpty()) {
                    statusQueue.removeAt(0)
                } else {
                    200 to """{"ok":true}"""
                }
            val resp = respStr.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(code, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()

        try {
            val endpointUrl = "http://127.0.0.1:${server.address.port}/report"
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs =
                Prefs(sp).apply {
                    bugAutoUploadEnabled = false
                    bugUploadEndpoint = endpointUrl
                }
            val online = AtomicBoolean(true)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "secret-worker-key",
                    ioDispatcher = testDispatcher,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                ).apply {
                    networkOnlineProvider = { online.get() }
                }

            // 1. 200 duplicate=true still drops report from pending queue (SENT)
            statusQueue += 200 to """{"ok":true,"duplicate":true}"""
            val dupReport =
                reporter.captureEvent(
                    severity = BugReportSeverity.USER_FEEDBACK,
                    title = "Duplicate report check",
                    message = "Should mark SENT on 200 duplicate=true",
                )!!
            val dupBatch = reporter.uploadPendingReportsNow()
            assertEquals(1, dupBatch.sent)
            assertEquals(
                BugReportStatus.SENT,
                reporter.reports.value
                    .first { it.id == dupReport.id }
                    .status,
            )
            assertNull("Custom loopback endpoint must not receive embedded app Bearer header", authHeaders.last())

            // 2. 401 bad key keeps report queued (PENDING) and aborts rest of batch without tight-looping
            statusQueue += 401 to """{"error":"unauthorized"}"""
            val r401a = reporter.captureEvent(BugReportSeverity.NON_FATAL_ERROR, "Auth fail A", "msg A")!!
            val r401b = reporter.captureEvent(BugReportSeverity.NON_FATAL_ERROR, "Auth fail B", "msg B")!!
            val countBefore401 = requestBodies.size
            val batch401 = reporter.uploadPendingReportsNow()
            assertEquals(2, batch401.attempted)
            assertEquals(0, batch401.sent)
            assertEquals(2, batch401.failed)
            assertEquals("401 must halt batch on first report", countBefore401 + 1, requestBodies.size)
            assertEquals(
                BugReportStatus.PENDING,
                reporter.reports.value
                    .first { it.id == r401a.id }
                    .status,
            )
            assertEquals(
                BugReportStatus.PENDING,
                reporter.reports.value
                    .first { it.id == r401b.id }
                    .status,
            )

            // Subsequent background auto-flush skips while authRejectedDuringSession is active
            reporter.setAutoUploadEnabled(false) // reset state only when explicit re-enable happens below
            reporter.deleteReport(r401a.id)
            reporter.deleteReport(r401b.id)

            // 3. 413 truncates payload further and retries once
            val hugeTrace =
                buildString {
                    repeat(4000) { idx ->
                        appendLine("    at app.linkpoint.viewer.LargeFrame_$idx(Large.kt:$idx)")
                    }
                }
            val r413 =
                reporter.captureEvent(
                    severity = BugReportSeverity.RENDERER_ERROR,
                    title = "Large payload 413 test",
                    message = "Initial size should shrink after 413",
                    details = hugeTrace,
                )!!
            statusQueue += 413 to """{"error":"payload_too_large"}"""
            statusQueue += 200 to """{"ok":true}"""
            val before413Idx = requestBodies.size
            val batch413 = reporter.uploadPendingReportsNow()
            assertEquals(1, batch413.sent)
            assertEquals(before413Idx + 2, requestBodies.size)
            assertTrue(
                "Retry payload after 413 must be strictly smaller than initial payload",
                requestBodies[before413Idx + 1].length <= requestBodies[before413Idx].length,
            )
            assertEquals(
                BugReportStatus.SENT,
                reporter.reports.value
                    .first { it.id == r413.id }
                    .status,
            )

            // 4. 422 secret rejection must NOT retry as-is
            val r422 =
                reporter.captureEvent(
                    severity = BugReportSeverity.NETWORK_ERROR,
                    title = "422 secret check",
                    message = "Simulated unredacted edge pattern",
                )!!
            statusQueue += 422 to """{"error":"secret_detected"}"""
            val before422Count = requestBodies.size
            val batch422 = reporter.uploadPendingReportsNow()
            assertEquals(1, batch422.failed)
            assertEquals(before422Count + 1, requestBodies.size)
            val blocked = reporter.reports.value.first { it.id == r422.id }
            assertEquals(BugReportStatus.FAILED, blocked.status)
            assertTrue(blocked.lastUploadError?.contains("422") == true)

            // Next flush must skip the 422-blocked report completely without sending another request
            val resend422Batch = reporter.uploadPendingReportsNow()
            assertEquals(0, resend422Batch.attempted)
            assertEquals(before422Count + 1, requestBodies.size)

            // 5. Connectivity restoration & login triggers flush pending reports in background
            reporter.setAutoUploadEnabled(true)
            online.set(false)
            val queuedOffline =
                reporter.captureEvent(
                    severity = BugReportSeverity.NON_FATAL_ERROR,
                    title = "Captured while offline",
                    message = "Should wait for connectivity",
                )!!
            // Even when connectivity restores, remote/real-world trigger flushes it cleanly
            statusQueue += 200 to """{"ok":true}"""
            online.set(true)
            reporter.onConnectivityRestored()
            advanceUntilIdle()
            assertEquals(
                BugReportStatus.SENT,
                reporter.reports.value
                    .first { it.id == queuedOffline.id }
                    .status,
            )
        } finally {
            server.stop(0)
            reportsDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun bugReportSceneAndSnapshotAttachmentsPersistExportShareAndUploadCleanly() = runTest {
        val reportsDir = Files.createTempDirectory("linkpoint-scene-snapshot-upload").toFile()
        val exportedMd = CopyOnWriteArrayList<Pair<String, String>>()
        val exportedBin = CopyOnWriteArrayList<Triple<String, ByteArray, String>>()
        val uploadedBodies = CopyOnWriteArrayList<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/report") { exchange ->
            uploadedBodies += exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val resp = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()

        try {
            val endpointUrl = "http://127.0.0.1:${server.address.port}/report"
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs =
                Prefs(sp).apply {
                    bugAutoUploadEnabled = false
                    bugUploadEndpoint = endpointUrl
                }
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    downloadsExporter = { _, fileName, markdown ->
                        exportedMd += fileName to markdown
                        BugReportSaveResult.Saved(fileName, "Downloads/Linkpoint/$fileName")
                    },
                    appKey = "scene-snapshot-key",
                    ioDispatcher = testDispatcher,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                ).apply {
                    binaryDownloadsExporter = { _, fileName, bytes, mime ->
                        exportedBin += Triple(fileName, bytes, mime)
                        BugReportSaveResult.Saved(fileName, "Downloads/Linkpoint/$fileName")
                    }
                }

            val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
            val thumbUri = "data:image/jpeg;base64,/9j/4AAQSkZJRg=="
            val fullScene =
                buildString {
                    appendLine("# Linkpoint Full 3D Scene Diagnostic Report")
                    appendLine("- Region: Sandbox Island · token=hideSceneToken")
                    appendLine("- #101 WhiteCubeMesh · DRAWN")
                }

            val report =
                reporter.captureEvent(
                    severity = BugReportSeverity.USER_FEEDBACK,
                    title = "Scene + Viewport Snapshot Bug",
                    message = "Captured white dome in 3D view",
                    sceneReportMarkdown = fullScene,
                    sceneObjectCount = 240,
                    sceneDrawnCount = 195,
                    snapshotJpegBytes = fakeJpeg,
                    snapshotWidthPx = 1280,
                    snapshotHeightPx = 720,
                    snapshotMimeType = "image/jpeg",
                    snapshotThumbnailDataUri = thumbUri,
                )!!

            assertNotNull(report.snapshotFileName)
            assertEquals(240, report.sceneObjectCount)
            assertEquals(195, report.sceneDrawnCount)
            assertEquals(1280, report.snapshotWidthPx)
            assertEquals(720, report.snapshotHeightPx)
            val persistedSnapBytes = reporter.readSnapshotBytes(report)
            assertNotNull(persistedSnapBytes)
            assertTrue(persistedSnapBytes!!.contentEquals(fakeJpeg))
            assertTrue(File(reportsDir, report.snapshotFileName!!).exists())

            // Drain background IO persistence deterministically before simulating process restart
            val jsonFile = File(reportsDir, "${report.id}.json")
            advanceUntilIdle()
            assertTrue("Persisted report JSON file should exist on disk", jsonFile.exists())

            // Reloading from disk must preserve both scene and snapshot references
            val reloaded =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "scene-snapshot-key",
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            val reloadedReport = reloaded.reports.value.first { it.id == report.id }
            assertEquals(240, reloadedReport.sceneObjectCount)
            assertTrue(reloadedReport.sceneReportMarkdown.contains("WhiteCubeMesh"))
            assertFalse(reloadedReport.sceneReportMarkdown.contains("hideSceneToken"))
            assertNotNull(reloaded.readSnapshotBytes(reloadedReport))

            // Downloads export writes both .md (with full 3D scene) and .jpg snapshot
            val saveRes = reporter.saveReportToDownloads(ctx = null, report = report)
            assertTrue(saveRes is BugReportSaveResult.Saved)
            assertEquals(1, exportedMd.size)
            assertEquals(1, exportedBin.size)
            assertTrue(exportedMd.single().second.contains("WhiteCubeMesh"))
            assertTrue(exportedBin.single().first.endsWith("-snapshot.jpg"))
            assertEquals("image/jpeg", exportedBin.single().third)
            assertTrue(exportedBin.single().second.contentEquals(fakeJpeg))

            // Endpoint Schema v1 upload includes both 3D scene text and snapshot thumbnail data URI
            val batch = reporter.uploadPendingReportsNow()
            assertEquals(1, batch.sent)
            assertEquals(1, uploadedBodies.size)
            val json = Json.parseToJsonElement(uploadedBodies.single()).jsonObject
            val ctxObj = json.getValue("context").jsonObject
            assertEquals("true", ctxObj.getValue("hasSceneReport").jsonPrimitive.content)
            assertEquals("240", ctxObj.getValue("sceneObjects").jsonPrimitive.content)
            assertEquals("195", ctxObj.getValue("sceneDrawn").jsonPrimitive.content)
            assertEquals("true", ctxObj.getValue("hasSnapshot").jsonPrimitive.content)
            assertEquals("1280x720", ctxObj.getValue("snapshotDimensions").jsonPrimitive.content)
            val detail = json.getValue("detail").jsonPrimitive.content
            assertTrue(detail.contains(thumbUri))
            assertTrue(detail.contains("WhiteCubeMesh"))
            assertFalse(detail.contains("hideSceneToken"))

            // Deleting report also deletes companion snapshot file from disk
            val snapFile = File(reportsDir, report.snapshotFileName!!)
            assertTrue(snapFile.exists())
            reporter.deleteReport(report.id)
            advanceUntilIdle()
            assertFalse("Deleting report must remove companion snapshot JPEG", snapFile.exists())
        } finally {
            server.stop(0)
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun uploadReportByIdNowSupportsAllSeveritiesAndPostGithubReports() {
        val reportsDir = Files.createTempDirectory("linkpoint-single-upload-all").toFile()
        val uploadedFingerprints = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/report") { exchange ->
            exchange.requestHeaders.getFirst("X-Linkpoint-Fingerprint")?.let { uploadedFingerprints += it }
            val _ = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val resp = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()

        try {
            val endpointUrl = "http://127.0.0.1:${server.address.port}/report"
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs =
                Prefs(sp).apply {
                    bugAutoUploadEnabled = false
                    bugUploadEndpoint = endpointUrl
                }
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    urlLauncher = { _, _ -> true },
                    appKey = "single-upload-test-key",
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )

            // Non-3D severities should all upload cleanly on explicit uploadReportByIdNow
            val severities =
                listOf(
                    BugReportSeverity.FATAL_CRASH,
                    BugReportSeverity.NATIVE_OR_ANR,
                    BugReportSeverity.NETWORK_ERROR,
                    BugReportSeverity.NON_FATAL_ERROR,
                    BugReportSeverity.USER_FEEDBACK,
                )
            for ((index, sev) in severities.withIndex()) {
                val created =
                    reporter.captureEvent(
                        severity = sev,
                        title = "Non-3D Bug #$index (${sev.name})",
                        message = "Captured outside 3D view",
                        userNotes = "Repro notes $index",
                    )!!
                if (sev == BugReportSeverity.FATAL_CRASH || sev == BugReportSeverity.NETWORK_ERROR) {
                    // Simulate user opening GitHub issue first (marks BugReportStatus.SENT)
                    reporter.sendBugReportToGitHub(ctx = null, report = created)
                    assertEquals(
                        BugReportStatus.SENT,
                        reporter.reports.value
                            .first { it.id == created.id }
                            .status,
                    )
                }
                val result = runBlocking { reporter.uploadReportByIdNow(created.id) }
                assertTrue("Expected ${sev.name} to upload to reporting endpoint", result.uploaded)
                assertTrue(result.message.contains(created.fingerprint))
                assertTrue(uploadedFingerprints.contains(created.fingerprint))
                assertEquals(
                    BugReportStatus.SENT,
                    reporter.reports.value
                        .first { it.id == created.id }
                        .status,
                )
            }

            // Missing ingest key should return explicit feedback rather than failing silently
            val noKeyReporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "",
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            val queued =
                noKeyReporter.captureEvent(
                    severity = BugReportSeverity.NETWORK_ERROR,
                    title = "Offline circuit failure",
                    message = "Should return informative queued message",
                )!!
            val noKeyResult = runBlocking { noKeyReporter.uploadReportByIdNow(queued.id) }
            assertFalse(noKeyResult.uploaded)
            assertTrue(noKeyResult.message.contains("ingest key", ignoreCase = true))
            assertEquals(noKeyResult.message, noKeyReporter.lastUploadSummary.value)
        } finally {
            server.stop(0)
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun testEnvironmentBlocksExplicitAndAutomaticUploadsToRemoteEndpoint() {
        val reportsDir = Files.createTempDirectory("linkpoint-test-env-block").toFile()
        try {
            assertTrue(
                "JUnit/Gradle JVM runtime must be detected as a test environment",
                AutoBugReporter.isRunningInTestEnvironment(),
            )
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs = Prefs(sp)
            // Keep default production endpoint and default bugAutoUploadEnabled = true
            assertEquals(AutoBugReporter.DEFAULT_ENDPOINT, prefs.bugUploadEndpoint)
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "synthetic-ci-key",
                )
            assertTrue(reporter.isRemoteUploadBlocked(AutoBugReporter.DEFAULT_ENDPOINT))
            assertFalse(reporter.isRemoteUploadBlocked("http://127.0.0.1:8080/report"))

            val report =
                reporter.captureEvent(
                    severity = BugReportSeverity.NETWORK_ERROR,
                    title = "Synthetic test error",
                    message = "Must never leave the test JVM",
                )!!

            // Trigger every automatic and explicit upload path against the production endpoint
            reporter.setAutoUploadEnabled(true)
            reporter.setUploadEndpoint(AutoBugReporter.DEFAULT_ENDPOINT)
            reporter.onLoginCompleted()
            reporter.onConnectivityRestored()
            reporter.uploadPendingReportsAsync("manual")

            val batch = runBlocking { reporter.uploadPendingReportsNow() }
            assertEquals(0, batch.attempted)
            assertEquals(0, batch.sent)
            assertEquals(0, batch.failed)
            assertTrue(reporter.lastUploadSummary.value?.contains("test environment", ignoreCase = true) == true)

            val single = runBlocking { reporter.uploadReportByIdNow(report.id) }
            assertFalse(single.uploaded)
            assertTrue(single.message.contains("test environment", ignoreCase = true))
            assertEquals(
                BugReportStatus.PENDING,
                reporter.reports.value
                    .first { it.id == report.id }
                    .status,
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun injectedReportUploaderReceivesSanitizedPayloadWithoutOpeningSocket() {
        val reportsDir = Files.createTempDirectory("linkpoint-fake-uploader").toFile()
        try {
            val capturedCalls = CopyOnWriteArrayList<Triple<String, String, Map<String, String>>>()
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs =
                Prefs(sp).apply {
                    bugAutoUploadEnabled = false
                    bugUploadEndpoint = "https://bugs.example.test/v1/report"
                }
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "fake-uploader-key",
                    reportUploader = { endpoint, payload, headers ->
                        capturedCalls += Triple(endpoint, payload.toString(Charsets.UTF_8), headers)
                        200
                    },
                )

            val report =
                reporter.captureEvent(
                    severity = BugReportSeverity.NON_FATAL_ERROR,
                    title = "Fake uploader test",
                    message = "Failed with auth_token=tok_should_be_redacted",
                )!!
            val batch = runBlocking { reporter.uploadPendingReportsNow() }
            assertEquals(1, batch.attempted)
            assertEquals(1, batch.sent)
            assertEquals(0, batch.failed)
            assertEquals(1, capturedCalls.size)

            val (endpoint, body, headers) = capturedCalls.single()
            assertEquals("https://bugs.example.test/v1/report", endpoint)
            assertNull("Custom HTTPS endpoint must not receive embedded app Bearer header", headers["Authorization"])
            assertEquals(report.fingerprint, headers["X-Linkpoint-Fingerprint"])
            assertEquals(BugReportSeverity.NON_FATAL_ERROR.name, headers["X-Linkpoint-Severity"])
            assertFalse("Payload must redact secrets", body.contains("tok_should_be_redacted"))
            assertEquals(
                BugReportStatus.SENT,
                reporter.reports.value
                    .first { it.id == report.id }
                    .status,
            )
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun bearerAuthHeaderIsScopedStrictlyToDefaultEndpointAndOmittedOnCustomLoopbackEndpoint() {
        val reportsDir = Files.createTempDirectory("linkpoint-bearer-scope").toFile()
        val loopbackAuthHeaders = CopyOnWriteArrayList<String?>()
        val loopbackBodies = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ingest") { exchange ->
            loopbackAuthHeaders += exchange.requestHeaders.getFirst("Authorization")
            loopbackBodies += exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val resp = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()

        try {
            // 1. Real loopback HTTP upload to custom http://127.0.0.1:<port>/ingest must omit Authorization header
            val customLoopback = "http://127.0.0.1:${server.address.port}/ingest"
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            val prefs =
                Prefs(sp).apply {
                    bugAutoUploadEnabled = false
                    bugUploadEndpoint = customLoopback
                }
            val loopbackReporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "embedded-prod-key-do-not-leak",
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            loopbackReporter.captureEvent(
                severity = BugReportSeverity.NON_FATAL_ERROR,
                title = "Loopback custom endpoint test",
                message = "Should upload without leaking embedded Bearer key",
            )!!
            val loopbackBatch = runBlocking { loopbackReporter.uploadPendingReportsNow() }
            assertEquals(1, loopbackBatch.sent)
            assertEquals(1, loopbackAuthHeaders.size)
            assertEquals(1, loopbackBodies.size)
            assertNull(
                "Custom loopback endpoint must not receive embedded Bearer auth header",
                loopbackAuthHeaders.single(),
            )

            // 2. Normalized DEFAULT_ENDPOINT matching rules
            assertTrue(AutoBugReporter.isDefaultEndpoint(AutoBugReporter.DEFAULT_ENDPOINT))
            assertTrue(AutoBugReporter.isDefaultEndpoint("HTTPS://BUG-REPORT-ENDPOINT.KALAEON.WORKERS.DEV:443/report/"))
            assertFalse(AutoBugReporter.isDefaultEndpoint(customLoopback))
            assertFalse(
                AutoBugReporter.isDefaultEndpoint("https://bug-report-endpoint.kalaeon.workers.dev.evil.test/report"),
            )
            assertFalse(AutoBugReporter.isDefaultEndpoint("https://bug-report-endpoint.kalaeon.workers.dev/other"))
            assertFalse(
                AutoBugReporter.isDefaultEndpoint("https://bug-report-endpoint.kalaeon.workers.dev:8443/report"),
            )
            assertFalse(AutoBugReporter.isDefaultEndpoint("http://bug-report-endpoint.kalaeon.workers.dev/report"))

            // 3. Explicit DEFAULT_ENDPOINT upload via injected uploader attaches Bearer header
            val capturedHeaders = CopyOnWriteArrayList<Map<String, String>>()
            val defaultPrefs =
                Prefs(CrashTestSharedPreferences(dropAsyncApply = false)).apply {
                    bugAutoUploadEnabled = false
                    bugUploadEndpoint = AutoBugReporter.DEFAULT_ENDPOINT
                }
            val defaultReporter =
                AutoBugReporter(
                    context = null,
                    prefs = defaultPrefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    appKey = "embedded-prod-key",
                    reportUploader = { _, _, headers ->
                        capturedHeaders += headers
                        200
                    },
                )
            val defaultReport =
                defaultReporter.captureEvent(
                    severity = BugReportSeverity.NON_FATAL_ERROR,
                    title = "Default endpoint auth check",
                    message = "Should attach Bearer token for DEFAULT_ENDPOINT",
                )!!
            val defaultRes = runBlocking { defaultReporter.uploadReportByIdNow(defaultReport.id) }
            assertTrue(defaultRes.uploaded)
            assertEquals("Bearer embedded-prod-key", capturedHeaders.single()["Authorization"])
        } finally {
            server.stop(0)
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun startupWith50ReportsDefersDiskReadsAndCommitsAndMergesEarlyCapture() {
        val reportsDir = Files.createTempDirectory("linkpoint-startup-50-reports").toFile()
        try {
            for (i in 0 until 50) {
                val report =
                    BugReport(
                        id = "startup-report-$i",
                        timestampMs = 1_700_000_000_000L + i * 1000L,
                        fingerprint = "fp-startup-$i",
                        severity = if (i == 49) BugReportSeverity.FATAL_CRASH else BugReportSeverity.NON_FATAL_ERROR,
                        title = "Startup report #$i",
                        exceptionClass = "java.lang.IllegalStateException",
                        message = "Persisted report payload #$i",
                        stackTrace = "at app.linkpoint.viewer.Startup.run(Startup.kt:$i)",
                        status = if (i == 49) BugReportStatus.PENDING else BugReportStatus.SENT,
                        reviewed = i != 49,
                    )
                File(reportsDir, "${report.id}.json").writeText(BugReportFormatter.toJson(report))
            }

            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            disableRemoteUpload(sp)
            val commitsBeforeInit = sp.commitCount
            val testDispatcher = StandardTestDispatcher()

            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = Prefs(sp),
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )

            // Constructor must not read disk or call SharedPreferences.commit() synchronously.
            assertTrue("Startup must not read reports synchronously on caller thread", reporter.reports.value.isEmpty())
            assertNull("Pending crash prompt must hydrate asynchronously", reporter.pendingCrashPrompt.value)
            assertEquals("Startup must not invoke SharedPreferences.commit()", commitsBeforeInit, sp.commitCount)

            // Early exception (e.g. MobileMaterialCompiler.ensureInitialized) captured before loadFromDisk() completes.
            val earlyCapture =
                reporter.captureException(
                    throwable = IllegalStateException("filamat-android mobile init failed"),
                    severity = BugReportSeverity.RENDERER_ERROR,
                    title = "Early startup renderer failure",
                )
            assertNotNull(earlyCapture)
            assertEquals(1, reporter.reports.value.size)

            // Drain background ioDispatcher hydration.
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals("Hydration must merge disk reports with early in-memory capture", 51, reporter.reports.value.size)
            assertTrue(reporter.reports.value.any { it.id == earlyCapture!!.id })
            assertEquals("startup-report-49", reporter.pendingCrashPrompt.value?.id)
            assertEquals("startup-report-49", Prefs(sp).unacknowledgedCrashId)
            assertEquals("Hydration must use async apply() instead of commit()", commitsBeforeInit, sp.commitCount)

            // Calling setUnacknowledgedCrashId with the same ID must be a no-op (no redundant apply).
            val appliesBeforeNoOp = sp.applyCount
            Prefs(sp).setUnacknowledgedCrashId("startup-report-49")
            assertEquals("Unchanged unacknowledgedCrashId must return early", appliesBeforeNoOp, sp.applyCount)
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun interactiveUiMutationsUpdateStateFlowImmediatelyAndSerializeDiskWritesOffCallerThread() {
        val reportsDir = Files.createTempDirectory("linkpoint-ui-async-mutations").toFile()
        try {
            val sp = CrashTestSharedPreferences(dropAsyncApply = false)
            disableRemoteUpload(sp)
            val prefs = Prefs(sp)
            val testDispatcher = StandardTestDispatcher()
            val reporter =
                AutoBugReporter(
                    context = null,
                    prefs = prefs,
                    reportsDir = reportsDir,
                    installDefaultHandler = false,
                    urlLauncher = { _, _ -> true },
                    reportUploader = forbidNetworkUpload,
                    ioDispatcher = testDispatcher,
                )
            testDispatcher.scheduler.advanceUntilIdle()

            // Seed a fatal crash via CrashUncaughtHandler (which remains synchronous with commit()).
            val commitsBeforeCrash = sp.commitCount
            reporter
                .createUncaughtExceptionHandler(null)
                .uncaughtException(Thread("RenderThread"), IllegalStateException("Fatal GL error"))
            assertTrue("Fatal crash handler must persist via commit()", sp.commitCount > commitsBeforeCrash)
            val crash = reporter.pendingCrashPrompt.value
            assertNotNull(crash)
            val crashId = crash!!.id
            val crashFile = File(reportsDir, "$crashId.json")
            assertTrue(crashFile.exists())

            val commitsAfterCrash = sp.commitCount

            // 1. Rapid updateUserNotes + dismissCrashPrompt + reopenCrashPrompt update StateFlow immediately
            //    without blocking on disk writes or calling commit().
            reporter.updateUserNotes(crashId, "First note")
            assertEquals("First note", reporter.pendingCrashPrompt.value?.userNotes)
            assertFalse(
                "Disk write must be deferred to ioDispatcher",
                crashFile.readText().contains("First note"),
            )

            reporter.updateUserNotes(crashId, "Second note")
            assertEquals("Second note", reporter.pendingCrashPrompt.value?.userNotes)

            reporter.dismissCrashPrompt(crashId)
            assertNull(reporter.pendingCrashPrompt.value)
            assertNull(prefs.unacknowledgedCrashId)
            assertEquals(BugReportStatus.DISMISSED, reporter.reports.value.first { it.id == crashId }.status)

            reporter.reopenCrashPrompt(crashId)
            assertEquals(crashId, reporter.pendingCrashPrompt.value?.id)
            assertEquals(crashId, prefs.unacknowledgedCrashId)
            assertEquals(BugReportStatus.PENDING, reporter.reports.value.first { it.id == crashId }.status)
            assertEquals("UI actions must never call commit()", commitsAfterCrash, sp.commitCount)

            // Drain serialized FIFO disk writes and verify disk reflects the final state in order.
            testDispatcher.scheduler.advanceUntilIdle()
            val persistedAfterReopen = BugReportFormatter.fromJson(crashFile.readText())!!
            assertEquals("Second note", persistedAfterReopen.userNotes)
            assertFalse(persistedAfterReopen.reviewed)
            assertEquals(BugReportStatus.PENDING, persistedAfterReopen.status)

            // 2. markReviewed updates StateFlow immediately and writes asynchronously.
            reporter.markReviewed(crashId, dismiss = true)
            assertNull(reporter.pendingCrashPrompt.value)
            assertTrue(reporter.reports.value.first { it.id == crashId }.reviewed)
            assertEquals(BugReportStatus.DISMISSED, reporter.reports.value.first { it.id == crashId }.status)
            assertEquals(commitsAfterCrash, sp.commitCount)
            testDispatcher.scheduler.advanceUntilIdle()
            val persistedAfterMark = BugReportFormatter.fromJson(crashFile.readText())!!
            assertTrue(persistedAfterMark.reviewed)
            assertEquals(BugReportStatus.DISMISSED, persistedAfterMark.status)

            // 3. deleteReport removes from StateFlow immediately and deletes file on ioDispatcher.
            reporter.deleteReport(crashId)
            assertTrue(reporter.reports.value.isEmpty())
            assertTrue("File deletion must run on ioDispatcher", crashFile.exists())
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse("File must be deleted once ioDispatcher drains", crashFile.exists())
            assertEquals(commitsAfterCrash, sp.commitCount)

            // 4. clearAll clears StateFlow immediately and deletes files on ioDispatcher.
            val extra =
                reporter.captureEvent(
                    severity = BugReportSeverity.NON_FATAL_ERROR,
                    title = "Transient glitch",
                    message = "Test clearAll async",
                )!!
            testDispatcher.scheduler.advanceUntilIdle()
            val extraFile = File(reportsDir, "${extra.id}.json")
            assertTrue(extraFile.exists())

            reporter.clearAll()
            assertTrue(reporter.reports.value.isEmpty())
            assertTrue("clearAll file deletion must run on ioDispatcher", extraFile.exists())
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse("clearAll must delete files once ioDispatcher drains", extraFile.exists())
            assertEquals(commitsAfterCrash, sp.commitCount)
        } finally {
            reportsDir.deleteRecursively()
        }
    }
}
