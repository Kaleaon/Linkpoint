package app.linkpoint.viewer

import android.content.SharedPreferences
import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FilamentInitStatus
import app.linkpoint.viewer.world.FilamentRuntimeState
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderFallbackReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies adaptive lazy 3D initialization, tab-gated avatar prefetching, RAM-tier default
 * background retention, idle Choreographer pause, and aggressive trimMemory release.
 */
class Lazy3dInitAndIdlePauseTest {
    @Before
    fun setUp() {
        NativeGraphicsLoader.resetForTesting()
    }

    @After
    fun tearDown() {
        NativeGraphicsLoader.resetForTesting()
    }

    @Test
    fun `NativeGraphicsLoader leaves Filament NOT_ATTEMPTED until ensureInitialized and is idempotent across threads`() {
        assertEquals(FilamentInitStatus.NOT_ATTEMPTED, FilamentRuntimeState.status)
        assertFalse(FilamentRuntimeState.isInitialized)

        val initCalls = AtomicInteger(0)
        NativeGraphicsLoader.registerAppInitializer {
            val _ = NativeGraphicsLoader.initializeFilament(
                initFilament = { initCalls.incrementAndGet() },
                onFilamentFailure = { throw AssertionError("Unexpected failure: $it") },
            )
        }

        // Still NOT_ATTEMPTED before any 3D screen requests initialization.
        assertEquals(FilamentInitStatus.NOT_ATTEMPTED, FilamentRuntimeState.status)
        assertEquals(0, initCalls.get())

        val threads = 8
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) {
                pool.execute {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        NativeGraphicsLoader.ensureInitialized()
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Concurrent ensureInitialized calls timed out", doneGate.await(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(1, initCalls.get())
        assertEquals(FilamentInitStatus.INITIALIZED, FilamentRuntimeState.status)
        assertTrue(FilamentRuntimeState.isInitialized)
        assertNull(FilamentRuntimeState.initError)

        // Subsequent calls remain no-ops.
        NativeGraphicsLoader.ensureInitialized()
        assertEquals(1, initCalls.get())
    }

    @Test
    fun `NativeGraphicsLoader captures UnsatisfiedLinkError via AutoBugReporter and falls back to OpenGL ES`() {
        val reportsDir = Files.createTempDirectory("linkpoint-lazy-filament-error").toFile()
        try {
            val reporter = AutoBugReporter(
                context = null,
                prefs = Prefs(InMemoryPrefs()),
                reportsDir = reportsDir,
                installDefaultHandler = false,
            )
            val linkError = UnsatisfiedLinkError("dlopen failed: libfilament-jni.so")
            NativeGraphicsLoader.registerAppInitializer {
                val _ = NativeGraphicsLoader.initializeFilament(
                    initFilament = { throw linkError },
                    onFilamentFailure = { error ->
                        val _ = reporter.captureException(
                            throwable = error,
                            severity = BugReportSeverity.RENDERER_ERROR,
                            title = "Filament native init failed",
                            syncToDisk = true,
                        )
                    },
                )
            }

            NativeGraphicsLoader.ensureInitialized(reporter)

            assertEquals(FilamentInitStatus.FAILED, FilamentRuntimeState.status)
            assertTrue(FilamentRuntimeState.hasFailed)
            assertSame(linkError, FilamentRuntimeState.initError)
            assertEquals(1, reporter.reports.value.size)
            assertEquals("Filament native init failed", reporter.reports.value.first().title)

            val preFlight = RenderBackendProbe.evaluatePreFlight(
                requested = RenderEngineBackend.FILAMENT,
                glesMajor = 3,
                glesMinor = 2,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
            )
            assertEquals(RenderEngineBackend.OPENGL_ES, preFlight.activeBackend)
            assertTrue(preFlight.fallbackOccurred)
            assertNotNull(preFlight.fallbackReason as? RenderFallbackReason.FilamentInitFailed)
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun `Prefs resolves keepWorldSceneInBackground default from device RAM tier and respects explicit overrides`() {
        val twoGb = 2L * 1024L * 1024L * 1024L
        val threeGb = 3L * 1024L * 1024L * 1024L
        val fourGb = 4L * 1024L * 1024L * 1024L
        val eightGb = 8L * 1024L * 1024L * 1024L

        assertFalse(Prefs.resolveDefaultKeepWorldSceneInBackground(isLowRamDevice = true, totalMemBytes = eightGb))
        assertFalse(Prefs.resolveDefaultKeepWorldSceneInBackground(isLowRamDevice = false, totalMemBytes = twoGb))
        assertFalse(Prefs.resolveDefaultKeepWorldSceneInBackground(isLowRamDevice = false, totalMemBytes = threeGb))
        assertTrue(Prefs.resolveDefaultKeepWorldSceneInBackground(isLowRamDevice = false, totalMemBytes = fourGb))
        assertTrue(Prefs.resolveDefaultKeepWorldSceneInBackground(isLowRamDevice = false, totalMemBytes = eightGb))

        // Low-RAM device defaults to false unless explicitly overridden by user.
        val lowRamSp = InMemoryPrefs()
        val lowRamPrefs = Prefs(lowRamSp, defaultKeepWorldSceneInBackground = false)
        assertFalse(lowRamPrefs.keepWorldSceneInBackground)
        lowRamPrefs.keepWorldSceneInBackground = true
        assertTrue(Prefs(lowRamSp, defaultKeepWorldSceneInBackground = false).keepWorldSceneInBackground)

        // High-RAM device defaults to true unless explicitly overridden by user.
        val highRamSp = InMemoryPrefs()
        val highRamPrefs = Prefs(highRamSp, defaultKeepWorldSceneInBackground = true)
        assertTrue(highRamPrefs.keepWorldSceneInBackground)
        highRamPrefs.keepWorldSceneInBackground = false
        assertFalse(Prefs(highRamSp, defaultKeepWorldSceneInBackground = true).keepWorldSceneInBackground)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `avatar prefetcher stays suspended on 2D tabs and resumes when worldTabActive becomes true`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = Files.createTempDirectory("linkpoint-tab-prefetch-test").toFile()
        val bgScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val cacheManager = AssetCacheManager(
                initialRootDir = cacheDir,
                initialTotalLimitBytes = 16L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val backgroundCache = BackgroundAssetCacheEngine(
                cacheManager = cacheManager,
                scope = bgScope,
                sweepIntervalMs = 60_000L,
                ioDispatcher = dispatcher,
            )

            fun avatarTextureEntry(vararg slots: Pair<Int, UUID>): TextureEntry = TextureEntry.parse(
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces = slots.toMap().mapValues { (_, id) ->
                        FaceAppearance(id, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
                    },
                ).serialize(),
            )!!

            val scene = SceneStore()
            val selfId = UUID.randomUUID()
            scene.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(128f, 128f, 25f),
                    textures = avatarTextureEntry(AvatarTextureSlots.HEAD_BAKED to UUID.randomUUID()),
                ),
            )

            val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
            val worldTabActive = MutableStateFlow(false)
            val combinedEnabled = combine(powerProfile, worldTabActive) { profile, active ->
                profile.avatarPrefetchEnabled && active
            }.stateIn(bgScope, SharingStarted.Eagerly, false)

            val requestedTextures = AtomicInteger(0)
            val requestedMeshes = AtomicInteger(0)
            backgroundCache.startAvatarPrefetcher(
                sceneProvider = { scene },
                selfIdProvider = { selfId },
                hooks = AvatarPrefetchHooks(
                    requestMesh = { requestedMeshes.incrementAndGet() },
                    requestMaterial = {},
                    peekMaterial = { null },
                    requestTexture = { requestedTextures.incrementAndGet() },
                    requestSculpt = {},
                    requestAnim = {},
                ),
                pollIntervalMs = 500L,
                enabled = combinedEnabled,
            )

            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(
                "2D tabs must issue zero 3D avatar texture prefetch requests",
                0,
                requestedTextures.get(),
            )
            assertEquals(0, requestedMeshes.get())

            // Switching to World tab wakes the prefetcher for a single pass.
            worldTabActive.value = true
            runCurrent()
            assertTrue("Expected avatar prefetch once World tab is active", requestedTextures.get() > 0)

            val countAfterFirstPass = requestedTextures.get()
            // Leaving World tab suspends prefetching even if scene changes.
            worldTabActive.value = false
            runCurrent()
            scene.putForTest(
                SimObject(
                    localId = 2L,
                    fullId = UUID.randomUUID(),
                    pcode = PCode.AVATAR,
                    position = Vec3(130f, 128f, 25f),
                    textures = avatarTextureEntry(AvatarTextureSlots.UPPER_BAKED to UUID.randomUUID()),
                ),
            )
            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(
                "Leaving World tab must suspend avatar prefetching",
                countAfterFirstPass,
                requestedTextures.get(),
            )

            backgroundCache.stop()
        } finally {
            bgScope.cancel()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `source contracts enforce lazy init in WorldScreen and PlanetScreen, idle stop, and trimMemory release`() {
        val linkpointApp = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/LinkpointApp.kt").readText()
        val worldScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val planetScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt").readText()
        val viewerHost = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        val root = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()

        // LinkpointApp.onCreate must not eagerly initialize Filament or MobileMaterialCompiler.
        val onCreateBody = linkpointApp.substringAfter("override fun onCreate()").substringBefore("/**")
        assertTrue(onCreateBody.contains("NativeGraphicsLoader.registerAppInitializer"))
        assertFalse(onCreateBody.contains("MobileMaterialCompiler.ensureInitialized()"))
        assertFalse(linkpointApp.contains("import app.linkpoint.viewer.world.MobileMaterialCompiler"))

        // WorldScreen and PlanetScreen both invoke NativeGraphicsLoader.ensureInitialized before probing/creating Filament.
        val wsInitIdx = worldScreen.indexOf("NativeGraphicsLoader.ensureInitialized(host.bugReporter)")
        val wsProbeIdx = worldScreen.indexOf("RenderBackendProbe.evaluatePreFlight(")
        assertTrue("WorldScreen must call NativeGraphicsLoader.ensureInitialized before evaluatePreFlight", wsInitIdx in 1 until wsProbeIdx)

        val psInitIdx = planetScreen.indexOf("NativeGraphicsLoader.ensureInitialized(host.bugReporter)")
        val psProbeIdx = planetScreen.indexOf("RenderBackendProbe.createPlanetRendererWithFallback(")
        assertTrue(
            "PlanetScreen must call NativeGraphicsLoader.ensureInitialized before creating/probing the planet renderer",
            psInitIdx in 1 until psProbeIdx,
        )

        // PiP policy remains intact in WorldScreen while hidden tabs always call renderer.stop().
        assertTrue(worldScreen.contains("PictureInPicturePolicy.shouldRenderWorldViewport("))
        assertFalse(worldScreen.contains("shouldWarmInBackground"))

        // ViewerHost gates avatar prefetcher on _worldTabActive and signals releaseParkedWorldSignal on aggressive trim.
        assertTrue(viewerHost.contains("val worldTabActive: StateFlow<Boolean>"))
        assertTrue(viewerHost.contains("profile.avatarPrefetchEnabled && worldActive"))
        assertTrue(viewerHost.contains("if (aggressive && (!_worldTabActive.value || !appInForeground.value))"))
        assertTrue(viewerHost.contains("_releaseParkedWorldSignal.value += 1L"))

        // Root updates host.setWorldTabActive and clears worldVisited when releaseParkedWorldSignal fires on a 2D tab.
        assertTrue(root.contains("host.setWorldTabActive(isWorld)"))
        assertTrue(root.contains("host.releaseParkedWorldSignal.collectAsState()"))
        assertTrue(root.contains("worldVisited = false"))
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    private class InMemoryPrefs : SharedPreferences {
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
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                data.putAll(staged)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
