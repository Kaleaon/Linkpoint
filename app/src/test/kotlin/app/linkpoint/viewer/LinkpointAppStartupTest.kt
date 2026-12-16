package app.linkpoint.viewer

import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FilamentInitStatus
import app.linkpoint.viewer.world.FilamentRuntimeState
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderFallbackReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for early startup hardening in [LinkpointApp.onCreate] (Refs #577):
 * - Catching [UnsatisfiedLinkError] / [LinkageError] / [Throwable] from `Filament.init()`
 * - Capturing the failure via [AutoBugReporter] without crashing pre-splash
 * - Skipping `MobileMaterialCompiler.ensureInitialized()` when Filament failed to initialize
 * - Graceful downstream fallback to OpenGL ES via [RenderBackendProbe.evaluatePreFlight]
 */
class LinkpointAppStartupTest {

    @Before
    fun setUp() {
        FilamentRuntimeState.resetForTesting()
    }

    @After
    fun tearDown() {
        FilamentRuntimeState.resetForTesting()
    }

    @Test
    fun `healthy startup initializes Filament and filamat-android without errors`() {
        val filamentCalls = AtomicInteger(0)
        val filamatCalls = AtomicInteger(0)
        val filamentFailures = mutableListOf<Throwable>()
        val filamatFailures = mutableListOf<Throwable>()
        val filamatSkipped = AtomicBoolean(false)

        val result = initializeStartupGraphics(
            initFilament = { filamentCalls.incrementAndGet() },
            initMobileMaterialCompiler = { filamatCalls.incrementAndGet() },
            onFilamentFailure = { filamentFailures += it },
            onFilamatSkipped = { filamatSkipped.set(true) },
            onFilamatFailure = { filamatFailures += it },
        )

        assertTrue(result.filamentInitialized)
        assertNull(result.filamentInitError)
        assertTrue(result.filamatAttempted)
        assertTrue(result.filamatInitialized)
        assertNull(result.filamatInitError)
        assertEquals(1, filamentCalls.get())
        assertEquals(1, filamatCalls.get())
        assertFalse(filamatSkipped.get())
        assertTrue(filamentFailures.isEmpty())
        assertTrue(filamatFailures.isEmpty())

        assertEquals(FilamentInitStatus.INITIALIZED, FilamentRuntimeState.status)
        assertTrue(FilamentRuntimeState.isInitialized)
        assertFalse(FilamentRuntimeState.hasFailed)
        assertNull(FilamentRuntimeState.initError)

        val preFlight = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
        )
        assertEquals(RenderEngineBackend.FILAMENT, preFlight.activeBackend)
        assertFalse(preFlight.fallbackOccurred)
        assertNull(preFlight.fallbackReason)
    }

    @Test
    fun `Filament UnsatisfiedLinkError is caught, captured by AutoBugReporter, skips filamat, and falls back to OpenGL ES`() {
        val reportsDir = Files.createTempDirectory("linkpoint-startup-filament-error-test").toFile()
        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemorySharedPreferences()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val linkError = UnsatisfiedLinkError("dlopen failed: libfilament-jni.so rejected under targetSdk 37")
            val filamatCalled = AtomicBoolean(false)
            val filamatSkipped = AtomicBoolean(false)

            val result = initializeStartupGraphics(
                initFilament = { throw linkError },
                initMobileMaterialCompiler = { filamatCalled.set(true) },
                onFilamentFailure = { error ->
                    val _ = reporter.captureException(
                        throwable = error,
                        severity = BugReportSeverity.RENDERER_ERROR,
                        title = "Filament native init failed",
                    )
                },
                onFilamatSkipped = {
                    filamatSkipped.set(true)
                    reporter.recordBreadcrumb(
                        category = "renderer",
                        message = "Skipped filamat-android init because Filament native init failed",
                    )
                },
                onFilamatFailure = { error ->
                    val _ = reporter.captureException(
                        throwable = error,
                        severity = BugReportSeverity.RENDERER_ERROR,
                        title = "filamat-android mobile init failed",
                    )
                },
            )

            assertFalse(result.filamentInitialized)
            assertSame(linkError, result.filamentInitError)
            assertFalse("filamat-android must be skipped when Filament.init() failed", filamatCalled.get())
            assertFalse(result.filamatAttempted)
            assertFalse(result.filamatInitialized)
            assertTrue(filamatSkipped.get())

            assertEquals(FilamentInitStatus.FAILED, FilamentRuntimeState.status)
            assertFalse(FilamentRuntimeState.isInitialized)
            assertTrue(FilamentRuntimeState.hasFailed)
            assertSame(linkError, FilamentRuntimeState.initError)

            val captured = reporter.reports.value
            assertEquals(1, captured.size)
            assertEquals(BugReportSeverity.RENDERER_ERROR, captured.first().severity)
            assertEquals("Filament native init failed", captured.first().title)
            assertEquals(UnsatisfiedLinkError::class.java.name, captured.first().exceptionClass)
            assertTrue(
                "Expected skip breadcrumb to be recorded",
                reporter.recentBreadcrumbs().any { it.message.contains("Skipped filamat-android init") },
            )

            // Downstream 3D renderer pre-flight degrades gracefully to OpenGL ES without calling Engine.create().
            val preFlight = RenderBackendProbe.evaluatePreFlight(
                requested = RenderEngineBackend.FILAMENT,
                glesMajor = 3,
                glesMinor = 2,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
            )
            assertEquals(RenderEngineBackend.OPENGL_ES, preFlight.activeBackend)
            assertTrue(preFlight.fallbackOccurred)
            val reason = preFlight.fallbackReason as? RenderFallbackReason.FilamentInitFailed
            assertNotNull("Expected FilamentInitFailed fallback reason", reason)
            assertTrue(reason!!.detail.contains("libfilament-jni.so"))
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun `Filament generic LinkageError or ExceptionInInitializerError is caught without crashing`() {
        val initError = ExceptionInInitializerError(RuntimeException("JNI static final mutation denied"))
        val filamatCalled = AtomicBoolean(false)
        var capturedError: Throwable? = null

        val result = initializeStartupGraphics(
            initFilament = { throw initError },
            initMobileMaterialCompiler = { filamatCalled.set(true) },
            onFilamentFailure = { capturedError = it },
            onFilamatFailure = {},
        )

        assertFalse(result.filamentInitialized)
        assertSame(initError, result.filamentInitError)
        assertSame(initError, capturedError)
        assertFalse(filamatCalled.get())
        assertTrue(FilamentRuntimeState.hasFailed)
    }

    @Test
    fun `filamat-android failure after healthy Filament init keeps Filament initialized and captures error`() {
        val filamatError = UnsatisfiedLinkError("libfilamat-jni.so missing")
        var capturedFilamatError: Throwable? = null

        val result = initializeStartupGraphics(
            initFilament = {},
            initMobileMaterialCompiler = { throw filamatError },
            onFilamentFailure = { throw AssertionError("Filament should not have failed") },
            onFilamatFailure = { capturedFilamatError = it },
        )

        assertTrue(result.filamentInitialized)
        assertNull(result.filamentInitError)
        assertTrue(result.filamatAttempted)
        assertFalse(result.filamatInitialized)
        assertSame(filamatError, result.filamatInitError)
        assertSame(filamatError, capturedFilamatError)
        assertTrue(FilamentRuntimeState.isInitialized)
        assertFalse(FilamentRuntimeState.hasFailed)
    }

    @Test
    fun `LinkpointApp onCreate guards Filament init and Coil installation`() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/LinkpointApp.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/LinkpointApp.kt"),
        )
        val source = candidates.first { it.isFile }.readText()
        assertTrue("LinkpointApp must expose isFilamentInitialized", source.contains("var isFilamentInitialized: Boolean"))
        assertTrue("LinkpointApp must expose filamentInitError", source.contains("var filamentInitError: Throwable?"))
        assertTrue(
            "LinkpointApp must register lazy native graphics init via NativeGraphicsLoader",
            source.contains("NativeGraphicsLoader.registerAppInitializer { initNativeGraphics() }"),
        )
        assertTrue(
            "LinkpointApp.initNativeGraphics must route Filament.init() through NativeGraphicsLoader.initializeFilament",
            source.contains("NativeGraphicsLoader.initializeFilament("),
        )
        assertTrue("LinkpointApp must guard installCoilImageLoader()", source.contains("Coil image loader init failed"))
        val markerGateIndex = source.indexOf("PRE_UI_CRASH_MARKER_NAME")
        val flushIndex = source.indexOf("flushPendingReportsBlocking()")
        val registerGraphicsIndex = source.indexOf("NativeGraphicsLoader.registerAppInitializer { initNativeGraphics() }")
        val viewerHostIndex = source.indexOf("ViewerHost(this, prefs, bugReporter)")
        assertTrue(
            "LinkpointApp must gate flushPendingReportsBlocking() on the pre-UI crash marker before heavy init (issue #577)",
            markerGateIndex in 0 until flushIndex &&
                flushIndex in 0 until registerGraphicsIndex &&
                registerGraphicsIndex in 0 until viewerHostIndex,
        )
        assertTrue("LinkpointApp must sync-persist ViewerHost init failure", source.contains("ViewerHost init failed"))
        assertEquals(
            "LinkpointApp must write the pre-UI crash marker in both syncToDisk startup catch blocks",
            2,
            Regex("""bugReporter\.markPreUiCrash\(\)""").findAll(source).count(),
        )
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
                staged.clear()
                removals.clear()
                clearAll = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                for (key in removals) data.remove(key)
                data.putAll(staged)
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
