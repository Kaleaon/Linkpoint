package app.linkpoint.viewer

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import android.view.SurfaceHolder
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.NativeJ2kDecoder
import app.linkpoint.viewer.world.NativeTextureCompressor
import app.linkpoint.viewer.world.WorldRenderer
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import app.linkpoint.viewer.world.runBoundedCloseAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * On-device multi-teleport PSS soak and memory-trim instrumentation suite.
 *
 * Exercises real `NativeJ2kDecoder` (`liblinkpoint_j2k.so`), `NativeTextureCompressor`
 * (`liblinkpoint_texcomp.so`), Filament [WorldRenderer], and [GlesWorldRenderer] across at least
 * 10 consecutive region teleports against a deterministic multi-region mock grid.
 *
 * Samples `android.os.Debug.MemoryInfo` (`dalvikPss`, `nativePss`, `summary.graphics`, `totalPss`)
 * after each teleport settles, asserts post-warmup PSS remains on a bounded plateau within ceilings
 * derived from [MemoryBudgetProfile], dispatches `TRIM_MEMORY_UI_HIDDEN`, `TRIM_MEMORY_BACKGROUND`,
 * and `onLowMemory` to [LinkpointApp], verifies active cache residency and graphics/native PSS
 * reclamation after `ViewerHost.trimMemory` and renderer `drainPendingTrim`, and emits structured
 * JSON reports for CI archiving.
 */
@RunWith(AndroidJUnit4::class)
class MultiTeleportPssSoakInstrumentationTest {

    @get:Rule
    val grantNotificationPermissionRule: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    @Test
    fun filamentMultiTeleportPssSoakAndTrimReclamation() {
        runMultiTeleportSoakAndTrim(backendName = "filament", useGles = false)
    }

    @Test
    fun glesMultiTeleportPssSoakAndTrimReclamation() {
        runMultiTeleportSoakAndTrim(backendName = "gles", useGles = true)
    }

    @Test
    fun simulatedLeakAndBypassedTrimFailEvaluatorsOnDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profile = MemoryBudgetProfile.forAndroidContext(context)
        val ceiling = MemorySoakBudgetCeiling.fromProfile(profile, warmupCycles = 2)

        // Simulated leak: +16 MB retained every teleport across 10+ cycles.
        val leakingSamples = List(12) { idx ->
            val leakedKb = idx * 16_384
            PssMemorySample(
                label = "Leak Region %02d".format(idx),
                cycleIndex = idx,
                dalvikPssKb = 60_000,
                nativePssKb = 100_000 + leakedKb / 2,
                graphicsPssKb = 50_000 + leakedKb / 2,
                totalPssKb = 210_000 + leakedKb,
                gpuTextureBytes = (16L + idx * 8L) * 1024L * 1024L,
                gpuGeometryBytes = (4L + idx * 2L) * 1024L * 1024L,
            )
        }
        val leakEval = MemorySoakEvaluator.evaluatePlateau(leakingSamples, ceiling)
        assertFalse("Simulated GPU/native leak must fail plateau evaluation", leakEval.passed)

        // Simulated bypassed trim: residency and PSS unchanged.
        val preTrim = leakingSamples.last()
        val bypassedEval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "bypassed-onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = preTrim.copy(label = "post-bypass"),
        )
        assertFalse("Bypassed trim must fail reclamation evaluation", bypassedEval.passed)
    }

    private fun runMultiTeleportSoakAndTrim(
        backendName: String,
        useGles: Boolean,
    ) {
        assertTrue(
            "Expected liblinkpoint_j2k.so to be available on Android runtime",
            NativeJ2kDecoder.isAvailable,
        )
        assertTrue(
            "Expected NativeJ2kDecoder.installIfAvailable() to succeed",
            NativeJ2kDecoder.installIfAvailable(),
        )
        assertTrue(
            "Expected liblinkpoint_texcomp.so to be available on Android runtime",
            NativeTextureCompressor.isAvailable,
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Expected LinkpointApp application instance", context is LinkpointApp)
        val app = context as LinkpointApp
        val host = app.host

        // Crash-stage diagnostics (Publish #637-#644): this test dies with
        // "Process crashed" / status -1 and no stack, logcat, or soak JSON
        // reaches CI, so the faulting stage is unknown. Append a flushed
        // marker to the additional-test-output dir (pulled by AGP even when
        // the instrumentation process dies) before each stage; the last
        // marker in the uploaded artifact names where the process died.
        // Diagnostics only: no assertion, timeout, or workload change.
        val currentStage = AtomicReference("start")
        val stageSinceMs = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        fun markStage(stage: String) {
            currentStage.set(stage)
            stageSinceMs.set(System.currentTimeMillis())
            Log.i(LOG_TAG, "stage[$backendName]: $stage")
            val _ = runCatching {
                val additionalDir = InstrumentationRegistry.getArguments()
                    .getString("additionalTestOutputDir")
                val dir = if (!additionalDir.isNullOrBlank()) {
                    File(additionalDir)
                } else {
                    File(context.filesDir, "soak_reports")
                }
                val _ = dir.mkdirs()
                File(dir, "multi-teleport-soak-progress-$backendName.txt")
                    .appendText("$stage\n", Charsets.UTF_8)
            }
        }
        markStage("start")

        // Wedge watchdog (Publish #649/#650): both runs hung ~139 s with no
        // logcat after a teleport-cycle marker and were killed by the
        // instrumentation timeout, leaving no stack. If a stage makes no
        // progress for 25 s, dump the main/render/test thread stacks to
        // logcat every 10 s so the wedge site reaches CI. Diagnostics only:
        // no assertion, timeout, or workload change.
        val watchdogStop = AtomicBoolean(false)
        val watchdog = Thread {
            while (!watchdogStop.get()) {
                try {
                    Thread.sleep(10_000L)
                } catch (_: InterruptedException) {
                    break
                }
                if (watchdogStop.get()) break
                val stageAgeMs = System.currentTimeMillis() - stageSinceMs.get()
                // Heartbeat every tick (Publish #651): the #650 watchdog's
                // single multi-KB dump never reached logcat, so heartbeat
                // lines prove whether this process is still scheduling.
                Log.i(
                    LOG_TAG,
                    "watchdog[$backendName]: stage=${currentStage.get()} ageMs=$stageAgeMs",
                )
                val dumpThresholdMs = if (currentStage.get() == "teardown" || currentStage.get() == "scenario-close") 8_000L else 25_000L
                if (stageAgeMs > dumpThresholdMs) {
                    val mainThread = android.os.Looper.getMainLooper().thread
                    Log.e(
                        LOG_TAG,
                        "wedge-watchdog[$backendName]: stage=${currentStage.get()} ageMs=$stageAgeMs main state=${mainThread.state}",
                    )
                    for (frame in mainThread.stackTrace.take(24)) {
                        Log.e(LOG_TAG, "wedge-watchdog[$backendName]:   at $frame")
                    }
                }
            }
        }
        watchdog.isDaemon = true
        watchdog.name = "pss-soak-wedge-watchdog"
        watchdog.start()

        val profile = MemoryBudgetProfile.forAndroidContext(
            context = app,
            vramBudgetMb = host.prefs.vramBudgetMb,
            deviceTier = app.deviceTier,
        )
        val ceiling = MemorySoakBudgetCeiling.fromProfile(profile, warmupCycles = WARMUP_CYCLES)

        val externalLoginUrl = InstrumentationRegistry.getArguments().getString("mockGridLoginUrl")
            ?.takeIf { it.isNotBlank() }
        val localGrid = if (externalLoginUrl == null) {
            AndroidLoopbackMultiRegionGrid(regionCount = TELEPORT_COUNT + 2).start()
        } else {
            null
        }
        val loginUrl = externalLoginUrl ?: localGrid!!.loginUrl

        var filamentRenderer: WorldRenderer? = null
        var glesRenderer: GlesWorldRenderer? = null
        val filamentTeardownAbandoned = AtomicBoolean(false)

        fun stopActiveRenderersOnMainThread() {
            filamentRenderer?.let { renderer ->
                val _ = runCatching { host.unregisterActiveRenderEngine(renderer) }
                val _ = runCatching { renderer.stop() }
            }
            glesRenderer?.let { renderer ->
                val _ = runCatching { host.unregisterActiveRenderEngine(renderer) }
                val _ = runCatching { renderer.stop() }
            }
        }

        fun destroyActiveRenderersOnMainThread() {
            filamentRenderer?.let { renderer ->
                filamentRenderer = null
                val _ = runCatching { host.unregisterActiveRenderEngine(renderer) }
                val _ = runCatching { renderer.stop() }
                val _ = runCatching { renderer.destroy() }
                if (renderer.teardownAbandoned) {
                    filamentTeardownAbandoned.set(true)
                }
            }
            glesRenderer?.let { renderer ->
                glesRenderer = null
                val _ = runCatching { host.unregisterActiveRenderEngine(renderer) }
                val _ = runCatching { renderer.stop() }
                val _ = runCatching { renderer.destroy() }
            }
        }

        fun frameDiagnosticsSummary(): String = if (useGles) {
            "backend=gles"
        } else {
            val r = filamentRenderer
            if (r == null) {
                "rendered=-1 skipped=-1 consecutiveSkipped=-1"
            } else {
                "rendered=${r.renderedFrameCount} skipped=${r.skippedBeginFrameCount} consecutiveSkipped=${r.consecutiveSkippedBeginFrames}"
            }
        }

        try {
            // Disconnect any prior session before launching MainActivity so Root composes only
            // LoginScreen rather than spinning up a competing WorldScreen/WorldRenderer instance
            // that would be torn down mid-initialization by activity.setContentView(surfaceView).
            if (host.session.state.value != ConnectionState.DISCONNECTED) {
                host.logout()
                val _ = awaitCondition(timeoutMs = 3_000L) {
                    host.session.state.value == ConnectionState.DISCONNECTED
                }
            }

            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                assertEquals(Lifecycle.State.RESUMED, scenario.state)
                val attachError = AtomicReference<Throwable?>()
                val surfaceAttached = CountDownLatch(1)
                val surfaceReady = CountDownLatch(1)
                val surfaceReadyCallbackRef = AtomicReference<Pair<SurfaceHolder, SurfaceHolder.Callback>?>(null)

                scenario.onActivity { activity ->
                    try {
                        val surfaceView = WorldSurfaceView(activity).apply {
                            layoutParams = ViewGroup.LayoutParams(512, 512)
                        }
                        val holder = surfaceView.holder
                        val readyCallback = object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) {
                                surfaceReady.countDown()
                            }

                            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
                                if (width > 0 && height > 0) {
                                    surfaceReady.countDown()
                                }
                            }

                            override fun surfaceDestroyed(h: SurfaceHolder) = Unit
                        }
                        holder.addCallback(readyCallback)
                        surfaceReadyCallbackRef.set(holder to readyCallback)
                        activity.setContentView(surfaceView)
                        if (holder.surface?.isValid == true) {
                            surfaceReady.countDown()
                        }
                        if (useGles) {
                            val renderer = GlesWorldRenderer(
                                context = activity,
                                session = host.session,
                                meshes = host.meshes,
                                textureFetcher = host.textures,
                                sculpts = host.sculpts,
                                materialFetcher = host.materials,
                                sharedPool = host.sharedRenderPool,
                                memoryBudgetProfile = profile,
                                deviceTier = app.deviceTier,
                            )
                            renderer.backgroundWarmupEnabled = false
                            glesRenderer = renderer
                            host.registerActiveRenderEngine(renderer)
                            renderer.attach(surfaceView)
                            renderer.start()
                        } else {
                            NativeGraphicsLoader.ensureInitialized(host.bugReporter)
                            val renderer = WorldRenderer(
                                context = activity,
                                session = host.session,
                                meshes = host.meshes,
                                textureFetcher = host.textures,
                                sculpts = host.sculpts,
                                materialFetcher = host.materials,
                                sharedPool = host.sharedRenderPool,
                                requestedFilamentApi = FilamentBackendApi.OPENGL_ES,
                                memoryBudgetProfile = profile,
                                deviceTier = app.deviceTier,
                            )
                            renderer.backgroundWarmupEnabled = false
                            filamentRenderer = renderer
                            host.registerActiveRenderEngine(renderer)
                            renderer.attach(surfaceView)
                            renderer.start()
                        }
                    } catch (t: Throwable) {
                        attachError.set(t)
                        surfaceReady.countDown()
                    } finally {
                        surfaceAttached.countDown()
                    }
                }
                markStage("renderer-attached")
                assertTrue("Timed out attaching $backendName renderer", surfaceAttached.await(15, TimeUnit.SECONDS))
                attachError.get()?.let { throw AssertionError("Failed attaching $backendName renderer", it) }
                assertTrue("Timed out waiting for $backendName SurfaceView creation", surfaceReady.await(15, TimeUnit.SECONDS))

                try {
                    host.login(
                        grid = Grid("soak", "Soak Mock Grid", loginUrl),
                        name = "Soak Resident",
                        password = "pw",
                        remember = false,
                        start = "last",
                        mfaToken = "",
                        tosAccepted = true,
                    )
                    markStage("login-dispatched")
                    assertTrue(
                        "Timed out connecting to multi-region mock grid at $loginUrl (state=${host.session.state.value})",
                        awaitCondition(timeoutMs = 20_000L) {
                            host.session.state.value == ConnectionState.CONNECTED
                        },
                    )

                    fun snapshotResidency(): RendererMemoryResidency {
                        // Bounded main-thread hop (Publish #650): runOnMainSync
                        // blocks forever when the main thread wedges inside a
                        // frame, so the settle deadline is never rechecked and
                        // the run dies at the instrumentation timeout with no
                        // stack. Fail labelled instead; the wedge watchdog
                        // dumps the stacks.
                        val result = AtomicReference(RendererMemoryResidency(0L, 0L, false, 0))
                        val latch = CountDownLatch(1)
                        val handler = android.os.Handler(android.os.Looper.getMainLooper())
                        val _ = handler.post {
                            try {
                                result.set(
                                    if (useGles) {
                                        glesRenderer?.memoryResidencySnapshot() ?: RendererMemoryResidency(0L, 0L, false, 0)
                                    } else {
                                        filamentRenderer?.memoryResidencySnapshot() ?: RendererMemoryResidency(0L, 0L, false, 0)
                                    },
                                )
                            } finally {
                                latch.countDown()
                            }
                        }
                        assertTrue(
                            "Main thread wedged >30s during residency snapshot at stage ${currentStage.get()}",
                            latch.await(30, TimeUnit.SECONDS),
                        )
                        return result.get()
                    }

                    markStage("connected")
                    // Wait for initial region 0 objects, capabilities, assets, and first render frames to settle.
                    waitForRegionSettled(
                        host = host,
                        expectedRegionName = localGrid?.regions?.first()?.name ?: "Mock Isle",
                        snapshotResidency = ::snapshotResidency,
                        localGrid = localGrid,
                        expectedRegion = localGrid?.regions?.first(),
                        frameDiagnostics = ::frameDiagnosticsSummary,
                    )

                    val teleportSamples = ArrayList<PssMemorySample>(TELEPORT_COUNT + 1)
                    teleportSamples += captureMemorySample(
                        label = host.session.region.value?.name ?: "Region 00",
                        cycleIndex = 0,
                        host = host,
                        residency = snapshotResidency(),
                    )

                    // Execute >= 10 consecutive cross-region teleports with distinct assets per region.
                    markStage("initial-region-settled")
                    for (cycle in 1..TELEPORT_COUNT) {
                        markStage("teleport-cycle-$cycle")
                        val targetRegion = localGrid?.regions?.get(cycle)
                        val targetName = targetRegion?.name ?: "Mock Region %02d".format(cycle)
                        runBlocking {
                            host.session.teleport(targetName)
                        }
                        waitForRegionSettled(
                            host = host,
                            expectedRegionName = targetName,
                            snapshotResidency = ::snapshotResidency,
                            localGrid = localGrid,
                            expectedRegion = targetRegion,
                            frameDiagnostics = ::frameDiagnosticsSummary,
                        )
                        android.util.Log.i(
                            "PssSoakSuite",
                            "cycle-$cycle assets texture=${localGrid?.textureRequests?.size} mesh=${localGrid?.meshRequests?.size} caps=${host.session.capabilities.value.keys} region=${host.session.region.value?.name} scene=${host.session.scene.snapshot().map { it.localId }} residency=${snapshotResidency()}",
                        )
                        requestGcAndSettle()
                        teleportSamples += captureMemorySample(
                            label = targetName,
                            cycleIndex = cycle,
                            host = host,
                            residency = snapshotResidency(),
                        )
                    }

                    if (localGrid != null) {
                        markStage("await-assets")
                        val assetsRequested = awaitCondition(timeoutMs = 5_000L) {
                            localGrid.textureRequests.size >= TELEPORT_COUNT &&
                                localGrid.meshRequests.size >= TELEPORT_COUNT
                        }
                        android.util.Log.i(
                            "PssSoakSuite",
                            "asset-wait requested=$assetsRequested texture=${localGrid.textureRequests.size} mesh=${localGrid.meshRequests.size}",
                        )
                        android.util.Log.i(
                            "PssSoakSuite",
                            "asset-requests texture=${localGrid.textureRequests.size} mesh=${localGrid.meshRequests.size}",
                        )
                        android.util.Log.i("PssSoakSuite", "mesh-request-ids=${localGrid.meshRequests}")
                        android.util.Log.i("PssSoakSuite", "texture-request-ids=${localGrid.textureRequests}")
                        assertTrue(
                            "Expected >= $TELEPORT_COUNT texture requests across teleports, got ${localGrid.textureRequests.size}",
                            localGrid.textureRequests.size >= TELEPORT_COUNT,
                        )
                        assertTrue(
                            "Expected >= $TELEPORT_COUNT mesh requests across teleports, got ${localGrid.meshRequests.size}",
                            localGrid.meshRequests.size >= TELEPORT_COUNT,
                        )
                    }

                    markStage("teleports-complete")
                    val plateauEval = MemorySoakEvaluator.evaluatePlateau(teleportSamples, ceiling)

                    // Capture pre-trim baseline while the 3D scene and caches are populated.
                    val preTrimSample = captureMemorySample(
                        label = "pre-trim",
                        cycleIndex = TELEPORT_COUNT + 1,
                        host = host,
                        residency = snapshotResidency(),
                    )

                    val trimEvaluations = ArrayList<MemoryTrimEvaluation>()

                    markStage("trim-ui-hidden")
                    // Stage 1: TRIM_MEMORY_UI_HIDDEN
                    dispatchTrimOnMainThread(scenario) {
                        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                    }
                    waitForTrimDrained(::snapshotResidency)
                    requestGcAndSettle()
                    val postUiHidden = captureMemorySample(
                        label = "post-TRIM_MEMORY_UI_HIDDEN",
                        cycleIndex = TELEPORT_COUNT + 2,
                        host = host,
                        residency = snapshotResidency(),
                    )
                    trimEvaluations += MemorySoakEvaluator.evaluateTrimReclamation(
                        stageName = "TRIM_MEMORY_UI_HIDDEN",
                        preTrimSample = preTrimSample,
                        postTrimSample = postUiHidden,
                        requireCacheResidencyDrop = false,
                        requireNativeOrGraphicsPssDrop = false,
                    )

                    markStage("trim-background")
                    // Stage 2: TRIM_MEMORY_BACKGROUND (stop active rendering loop as Android backgrounds the UI)
                    dispatchTrimOnMainThread(scenario) {
                        if (useGles) glesRenderer?.stop() else filamentRenderer?.stop()
                        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                    }
                    waitForTrimDrained(::snapshotResidency)
                    requestGcAndSettle()
                    val postBackground = captureMemorySample(
                        label = "post-TRIM_MEMORY_BACKGROUND",
                        cycleIndex = TELEPORT_COUNT + 3,
                        host = host,
                        residency = snapshotResidency(),
                    )
                    val backgroundTrimEval = MemorySoakEvaluator.evaluateTrimReclamation(
                        stageName = "TRIM_MEMORY_BACKGROUND",
                        preTrimSample = preTrimSample,
                        postTrimSample = postBackground,
                        requireCacheResidencyDrop = true,
                        requireNativeOrGraphicsPssDrop = true,
                    )
                    trimEvaluations += backgroundTrimEval

                    markStage("trim-on-low-memory")
                    // Stage 3: onLowMemory (AGGRESSIVE full cache reclamation)
                    dispatchTrimOnMainThread(scenario) {
                        app.onLowMemory()
                    }
                    waitForTrimDrained(::snapshotResidency)
                    requestGcAndSettle()
                    val postLowMemory = captureMemorySample(
                        label = "post-onLowMemory",
                        cycleIndex = TELEPORT_COUNT + 4,
                        host = host,
                        residency = snapshotResidency(),
                    )
                    val finalTrimEval = MemorySoakEvaluator.evaluateTrimReclamation(
                        stageName = "onLowMemory",
                        preTrimSample = preTrimSample,
                        postTrimSample = postLowMemory,
                        requireCacheResidencyDrop = true,
                        requireNativeOrGraphicsPssDrop = true,
                    )
                    trimEvaluations += finalTrimEval

                    val report = MemorySoakReport(
                        suiteName = "MultiTeleportPssSoakInstrumentationTest",
                        backend = backendName,
                        regionCount = TELEPORT_COUNT,
                        budgetCeiling = ceiling,
                        teleportSamples = teleportSamples,
                        plateauEvaluation = plateauEval,
                        trimEvaluations = trimEvaluations,
                    )
                    markStage("report-emitted")
                    emitSoakReport(context, backendName, report)

                    assertTrue(
                        "[$backendName] Post-warmup PSS plateau failed: ${plateauEval.violations.joinToString("; ")}",
                        plateauEval.passed,
                    )
                    assertTrue(
                        "[$backendName] Post-TRIM_MEMORY_BACKGROUND reclamation failed: ${backgroundTrimEval.violations.joinToString("; ")}",
                        backgroundTrimEval.passed,
                    )
                    assertTrue(
                        "[$backendName] Post-onLowMemory reclamation failed: ${finalTrimEval.violations.joinToString("; ")}",
                        finalTrimEval.passed,
                    )
                } catch (t: Throwable) {
                    // Publish #667: all 10 teleports settled, then teardown
                    // wedged and the real failure never reported. Log it
                    // before teardown so logcat always carries the cause.
                    android.util.Log.i("PssSoakSuite", "soak-failure stage=${currentStage.get()}: $t")
                    throw t
                } finally {
                    markStage("teardown")
                    val teardownStartMs = System.currentTimeMillis()
                    val teardownHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    // Stop Choreographer frame submission first so Filament's backend thread
                    // (SwiftShader) can drain any in-flight frame while we disconnect the session,
                    // before WorldRenderer.destroy() calls flushAndWait + engine.destroy().
                    val stopLatch = CountDownLatch(1)
                    val _ = teardownHandler.post {
                        try {
                            surfaceReadyCallbackRef.getAndSet(null)?.let { (holder, callback) ->
                                holder.removeCallback(callback)
                            }
                            stopActiveRenderersOnMainThread()
                        } finally {
                            stopLatch.countDown()
                        }
                    }
                    val stopped = stopLatch.await(5, TimeUnit.SECONDS)
                    if (host.session.state.value != ConnectionState.DISCONNECTED) {
                        val _ = runCatching { host.logout() }
                        val _ = awaitCondition(timeoutMs = 3_000L) {
                            host.session.state.value == ConnectionState.DISCONNECTED
                        }
                    }
                    // Destroy the renderer while MainActivity and its SurfaceView are still alive
                    // (before ActivityScenario.close() tears down the window/surface). Wait long
                    // enough for SwiftShader to finish engine.destroy() so ActivityScenario.close()
                    // never races with Filament teardown or hits an Activity destroy ANR.
                    val teardownLatch = CountDownLatch(1)
                    val _ = teardownHandler.post {
                        try {
                            destroyActiveRenderersOnMainThread()
                        } finally {
                            teardownLatch.countDown()
                        }
                    }
                    val destroyed = teardownLatch.await(20, TimeUnit.SECONDS)
                    val teardownElapsedMs = System.currentTimeMillis() - teardownStartMs
                    Log.i(
                        LOG_TAG,
                        "teardown[$backendName]: stopped=$stopped destroyed=$destroyed abandoned=${filamentTeardownAbandoned.get()} elapsedMs=$teardownElapsedMs",
                    )
                    if (!destroyed) {
                        val mainThread = android.os.Looper.getMainLooper().thread
                        Log.e(LOG_TAG, "teardown[$backendName]: renderer destroy timed out; main state=${mainThread.state}")
                        for (frame in mainThread.stackTrace.take(24)) {
                            Log.e(LOG_TAG, "teardown[$backendName]:   at $frame")
                        }
                    }
                    markStage("scenario-close")
                }
            } finally {
                val abandoned = filamentTeardownAbandoned.get()
                val closeStartMs = System.currentTimeMillis()
                val closed = runBoundedCloseAction(
                    timeoutMs = SCENARIO_CLOSE_TIMEOUT_MS,
                    threadName = "soak-scenario-close-$backendName",
                    action = { scenario.close() },
                    onError = { err ->
                        Log.w(LOG_TAG, "scenario-close[$backendName]: error closing ActivityScenario", err)
                    },
                    onTimeout = {
                        val mainThread = android.os.Looper.getMainLooper().thread
                        val state = runCatching { scenario.state }.getOrNull()
                        Log.e(
                            LOG_TAG,
                            "scenario-close[$backendName]: ActivityScenario.close() timed out after ${SCENARIO_CLOSE_TIMEOUT_MS}ms " +
                                "(state=$state abandoned=$abandoned mainState=${mainThread.state})",
                        )
                        for (frame in mainThread.stackTrace.take(24)) {
                            Log.e(LOG_TAG, "scenario-close[$backendName]:   at $frame")
                        }
                    },
                )
                Log.i(
                    LOG_TAG,
                    "scenario-close[$backendName]: closed=$closed abandoned=$abandoned elapsedMs=${System.currentTimeMillis() - closeStartMs}",
                )
            }
        } finally {
            if (filamentRenderer != null || glesRenderer != null) {
                val cleanupLatch = CountDownLatch(1)
                val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                val _ = mainHandler.post {
                    try {
                        destroyActiveRenderersOnMainThread()
                    } finally {
                        cleanupLatch.countDown()
                    }
                }
                val _ = cleanupLatch.await(3, TimeUnit.SECONDS)
            }
            if (host.session.state.value != ConnectionState.DISCONNECTED) {
                val _ = runCatching { host.logout() }
                val _ = awaitCondition(timeoutMs = 3_000L) {
                    host.session.state.value == ConnectionState.DISCONNECTED
                }
            }
            localGrid?.close()
            watchdogStop.set(true)
            watchdog.interrupt()
        }
    }

    private fun dispatchTrimOnMainThread(
        scenario: ActivityScenario<MainActivity>,
        action: () -> Unit,
    ) {
        val latch = CountDownLatch(1)
        scenario.onActivity {
            try {
                action()
            } finally {
                latch.countDown()
            }
        }
        assertTrue("Timed out dispatching trim on main thread", latch.await(10, TimeUnit.SECONDS))
    }

    private fun waitForRegionSettled(
        host: ViewerHost,
        expectedRegionName: String,
        snapshotResidency: () -> RendererMemoryResidency,
        localGrid: AndroidLoopbackMultiRegionGrid? = null,
        expectedRegion: AndroidLoopbackMultiRegionGrid.SoakRegion? = null,
        timeoutMs: Long = 20_000L,
        frameDiagnostics: () -> String = { "" },
    ) {
        val minSceneSize = if (localGrid != null && expectedRegion != null) 8 else 6
        val expectedMeshId = expectedRegion?.meshAssetId?.toString()
        val expectedTexIds = expectedRegion?.primTextureIds?.map { it.toString() }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val currentRegion = host.session.region.value
            val sceneSize = host.session.scene.snapshot().size
            val residency = snapshotResidency()
            val assetsReady = if (localGrid != null && expectedMeshId != null && expectedTexIds != null) {
                expectedMeshId in localGrid.meshRequests &&
                    expectedTexIds.any { it in localGrid.textureRequests }
            } else {
                true
            }
            if (currentRegion != null &&
                currentRegion.name.equals(expectedRegionName, ignoreCase = true) &&
                sceneSize >= minSceneSize &&
                (residency.gpuTextureBytes > 0L || residency.drawnCount > 0) &&
                assetsReady
            ) {
                // Allow a brief settle window for remaining texture/mesh uploads to complete.
                Thread.sleep(350L)
                return
            }
            Thread.sleep(100L)
        }
        val actual = host.session.region.value?.name ?: "<none>"
        val sceneSize = host.session.scene.snapshot().size
        val residency = runCatching { snapshotResidency() }.getOrNull()
        val capsSettled = host.session.capabilitiesSettled.value
        val meshRequested = expectedMeshId != null && localGrid != null && expectedMeshId in localGrid.meshRequests
        val texRequestedCount = if (expectedTexIds != null && localGrid != null) {
            expectedTexIds.count { it in localGrid.textureRequests }
        } else {
            -1
        }
        val frameInfo = frameDiagnostics()
        android.util.Log.i(
            "PssSoakSuite",
            "settle-timeout expected=$expectedRegionName actual=$actual " +
                "sceneSize=$sceneSize/$minSceneSize residency=$residency " +
                "capsSettled=$capsSettled meshRequested=$meshRequested " +
                "regionTexRequested=$texRequestedCount " +
                "totalTex=${localGrid?.textureRequests?.size ?: -1} " +
                "totalMesh=${localGrid?.meshRequests?.size ?: -1} " +
                frameInfo,
        )
        fail(
            "Timed out waiting to settle in $expectedRegionName " +
                "(actual=$actual, sceneSize=$sceneSize/$minSceneSize, residency=$residency, " +
                "capsSettled=$capsSettled, meshRequested=$meshRequested, " +
                "regionTexRequested=$texRequestedCount, " +
                "totalTex=${localGrid?.textureRequests?.size ?: -1}, " +
                "totalMesh=${localGrid?.meshRequests?.size ?: -1}, $frameInfo)",
        )
    }

    private fun awaitCondition(
        timeoutMs: Long,
        predicate: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(50L)
        }
        return predicate()
    }

    private fun waitForTrimDrained(
        snapshotResidency: () -> RendererMemoryResidency,
        timeoutMs: Long = 10_000L,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!snapshotResidency().pendingTrim) {
                Thread.sleep(250L)
                return
            }
            Thread.sleep(50L)
        }
        assertFalse("Timed out waiting for renderer drainPendingTrim()", snapshotResidency().pendingTrim)
    }

    private fun requestGcAndSettle() {
        Runtime.getRuntime().gc()
        Thread.sleep(200L)
    }

    private fun captureMemorySample(
        label: String,
        cycleIndex: Int,
        host: ViewerHost,
        residency: RendererMemoryResidency,
    ): PssMemorySample {
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        val graphicsKb = memInfo.getMemoryStat("summary.graphics")?.toIntOrNull() ?: 0
        val sharedBytes = host.sharedRenderPool.texturePoolBytes + host.sharedRenderPool.geometryPoolBytes
        return PssMemorySample(
            label = label,
            cycleIndex = cycleIndex,
            dalvikPssKb = memInfo.dalvikPss,
            nativePssKb = memInfo.nativePss,
            graphicsPssKb = graphicsKb,
            totalPssKb = memInfo.totalPss,
            gpuTextureBytes = residency.gpuTextureBytes,
            gpuGeometryBytes = residency.gpuGeometryBytes,
            sharedPoolBytes = sharedBytes,
            activeDrawnCount = residency.drawnCount,
            timestampMs = System.currentTimeMillis(),
        )
    }

    private fun emitSoakReport(
        context: Context,
        backendName: String,
        report: MemorySoakReport,
    ) {
        val json = report.toJson()
        val fileName = "multi-teleport-pss-soak-report-$backendName.json"

        val additionalDir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        if (!additionalDir.isNullOrBlank()) {
            val _ = runCatching {
                val dir = File(additionalDir)
                val _ = dir.mkdirs()
                File(dir, fileName).writeText(json, Charsets.UTF_8)
            }
        }
        val _ = runCatching {
            val fallbackDir = File(context.filesDir, "soak_reports")
            val _ = fallbackDir.mkdirs()
            File(fallbackDir, fileName).writeText(json, Charsets.UTF_8)
        }

        Log.i(
            LOG_TAG,
            "backend=$backendName passed=${report.plateauEvaluation.passed} " +
                "peakTotalPssKb=${report.plateauEvaluation.peakTotalPssKb} " +
                "slopeKbPerCycle=${report.plateauEvaluation.slopeKbPerCycle} " +
                "medianGrowthKb=${report.plateauEvaluation.medianGrowthKb}",
        )
        println("PSS_SOAK_REPORT[$backendName]: $json")
    }

    companion object {
        private const val LOG_TAG = "PssSoakSuite"
        private const val TELEPORT_COUNT = 10
        private const val WARMUP_CYCLES = 2
        private const val SCENARIO_CLOSE_TIMEOUT_MS = 15_000L
    }
}
