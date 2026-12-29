package app.linkpoint.viewer

import android.Manifest
import android.app.GameManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.SurfaceHolder
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.DevicePowerDisplayMonitor
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GameModeBridge
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.ThermalHeadroomPoller
import app.linkpoint.viewer.world.ThermalPressure
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.WorldRenderer
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import app.linkpoint.viewer.world.runBoundedCloseAction
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * On-device thermal stability and telemetry export instrumentation suite.
 *
 * Exercises real [DevicePowerDisplayMonitor] (`PowerManager.currentThermalStatus`,
 * `PowerManager.getThermalHeadroom(10)`, `DisplayManager`, `BatteryManager`, `GameManager`),
 * [ThermalHeadroomPoller], [GameModeBridge], [SharedFramePacingCoordinator],
 * [AdaptiveFrameGovernor], and live [WorldRenderer] (Filament) / [GlesWorldRenderer] (GLES)
 * render loops against [AndroidLoopbackMockGrid].
 *
 * Supports live hardware thermal sensor reads on physical devices and deterministic thermal step
 * injection on GMD emulators (`pixel6Api34Atd` with `swiftshader_indirect`), writes both the
 * thermal stability summary JSON and captured [SceneDiagnosticsSnapshot] JSON files into
 * `additionalTestOutputDir`, and validates tier step-down, ADPF `preferPowerEfficiency` toggles,
 * and bounded oscillation.
 */
@RunWith(AndroidJUnit4::class)
class ThermalStabilityInstrumentationTest {

    @get:Rule
    val grantNotificationPermissionRule: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    @Test
    fun devicePowerDisplayMonitorLifecycleAndPlatformBridgesOnAndroid() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val powerManager = context.getSystemService(PowerManager::class.java)
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)

        // 1. Live PowerManager.currentThermalStatus and PowerManager.getThermalHeadroom(10) reads.
        val liveThermalStatus = runCatching {
            powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        assertTrue("Expected non-negative thermal status, got $liveThermalStatus", liveThermalStatus >= PowerManager.THERMAL_STATUS_NONE)

        val poller = ThermalHeadroomPoller(
            sdkInt = Build.VERSION.SDK_INT,
            headroomProvider = { forecastSeconds ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    powerManager?.getThermalHeadroom(forecastSeconds)
                } else {
                    null
                }
            },
        )
        val polledHeadroom = poller.poll()
        if (polledHeadroom != null) {
            assertTrue("Sanitized thermal headroom must be finite and >= 0f", polledHeadroom.isFinite() && polledHeadroom >= 0f)
        }

        // 2. Live GameModeBridge query & state reporting without crashing on API 34.
        val gameManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { context.getSystemService(GameManager::class.java) }.getOrNull()
        } else {
            null
        }
        val gameModeBridge = GameModeBridge(
            sdkInt = Build.VERSION.SDK_INT,
            platformModeProvider = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) gameManager?.gameMode else null
            },
            platformStateReporter = { _, _ -> },
        )
        assertNotNull(gameModeBridge.queryGameMode())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assertTrue(gameModeBridge.reportGameState(isLoading = true, interactive = false))
            assertFalse("Duplicate game state report should be deduplicated", gameModeBridge.reportGameState(isLoading = true, interactive = false))
            assertTrue(gameModeBridge.reportGameState(isLoading = false, interactive = true))
        }

        // 3. Real DevicePowerDisplayMonitor lifecycle registration (start -> refresh -> override -> stop).
        val monitor = DevicePowerDisplayMonitor(context)
        try {
            monitor.start(defaultDisplay)
            monitor.refresh(displayOverride = defaultDisplay)
            monitor.reportGameState(isLoading = true, interactive = false)
            monitor.reportGameState(isLoading = false, interactive = true)
            monitor.updateAppBatterySaver(true)
            assertTrue(monitor.telemetry.value.powerState.appBatterySaver)
            monitor.updateAppBatterySaver(false)
            assertFalse(monitor.telemetry.value.powerState.appBatterySaver)

            // 4. Deterministic on-device governor ramp fed by real DevicePowerDisplayMonitor telemetry.
            val ramp = runDeterministicGovernorRamp(monitor)
            assertTrue("Expected FULL -> BALANCED -> CONSERVE step-down in ramp: $ramp", ramp.sawFullToBalanced && ramp.sawBalancedToConserve)
            assertTrue("Expected CONSERVE -> BALANCED -> FULL recovery in ramp: $ramp", ramp.sawConserveToBalanced && ramp.sawBalancedToFull)
            assertTrue("Expected ADPF preferPowerEfficiency to engage under thermal pressure", ramp.sawPreferPowerEfficiencyTrue)
            assertTrue("Expected ADPF preferPowerEfficiency to clear after thermal recovery", ramp.sawPreferPowerEfficiencyFalseAfterRecovery)
            assertTrue(
                "Governor ramp oscillation count ${ramp.oscillationCount} exceeded limit $MAX_RAMP_OSCILLATIONS",
                ramp.oscillationCount <= MAX_RAMP_OSCILLATIONS,
            )
        } finally {
            monitor.setThermalOverrideForTesting(null)
            monitor.stop()
        }
    }

    @Test
    fun filamentThermalStabilityAndDiagnosticsExport() {
        runLiveBackendThermalStability(backendName = "filament", useGles = false)
    }

    @Test
    fun glesThermalStabilityAndDiagnosticsExport() {
        runLiveBackendThermalStability(backendName = "gles", useGles = true)
    }

    private fun runLiveBackendThermalStability(
        backendName: String,
        useGles: Boolean,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Expected LinkpointApp application instance", context is LinkpointApp)
        val app = context as LinkpointApp
        val host = app.host

        // Stage progress markers & wedge watchdog modeled on MultiTeleportPssSoakInstrumentationTest.
        val currentStage = AtomicReference("start")
        val stageSinceMs = AtomicLong(System.currentTimeMillis())
        fun markStage(stage: String) {
            currentStage.set(stage)
            stageSinceMs.set(System.currentTimeMillis())
            Log.i(LOG_TAG, "stage[$backendName]: $stage")
            val _ = runCatching {
                val dir = resolveOutputDir(context)
                val _ = dir.mkdirs()
                File(dir, "thermal-stability-progress-$backendName.txt")
                    .appendText("$stage\n", Charsets.UTF_8)
            }
        }
        markStage("start")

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
                Log.i(LOG_TAG, "watchdog[$backendName]: stage=${currentStage.get()} ageMs=$stageAgeMs")
                val dumpThresholdMs = if (currentStage.get() == "teardown" || currentStage.get() == "scenario-close") 8_000L else 25_000L
                if (stageAgeMs > dumpThresholdMs) {
                    val mainThread = Looper.getMainLooper().thread
                    Log.e(LOG_TAG, "wedge-watchdog[$backendName]: stage=${currentStage.get()} ageMs=$stageAgeMs main state=${mainThread.state}")
                    for (frame in mainThread.stackTrace.take(24)) {
                        Log.e(LOG_TAG, "wedge-watchdog[$backendName]:   at $frame")
                    }
                }
            }
        }
        watchdog.isDaemon = true
        watchdog.name = "thermal-stability-watchdog-$backendName"
        watchdog.start()

        val profile = MemoryBudgetProfile.forAndroidContext(
            context = app,
            vramBudgetMb = host.prefs.vramBudgetMb,
            deviceTier = DeviceTier.STANDARD,
        )
        val localGrid = AndroidLoopbackMockGrid(regionCount = 2, textureSizePx = 64).start()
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

        fun runOnMainBounded(
            label: String,
            timeoutSeconds: Long = 20L,
            block: () -> Unit,
        ) {
            val latch = CountDownLatch(1)
            val err = AtomicReference<Throwable?>()
            val _ = Handler(Looper.getMainLooper()).post {
                try {
                    block()
                } catch (t: Throwable) {
                    err.set(t)
                } finally {
                    latch.countDown()
                }
            }
            assertTrue(
                "Main thread wedged >${timeoutSeconds}s during $label at stage ${currentStage.get()}",
                latch.await(timeoutSeconds, TimeUnit.SECONDS),
            )
            err.get()?.let { throw AssertionError("Error during $label", it) }
        }

        try {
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
                                deviceTier = DeviceTier.STANDARD,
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
                                deviceTier = DeviceTier.STANDARD,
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
                        grid = Grid("thermal", "Thermal Mock Grid", localGrid.loginUrl),
                        name = "Thermal Resident",
                        password = "pw",
                        remember = false,
                        start = "last",
                        mfaToken = "",
                        tosAccepted = true,
                    )
                    markStage("login-dispatched")
                    assertTrue(
                        "Timed out connecting to loopback grid (state=${host.session.state.value})",
                        awaitCondition(timeoutMs = 20_000L) {
                            host.session.state.value == ConnectionState.CONNECTED &&
                                host.session.region.value != null
                        },
                    )
                    markStage("connected")
                    // Allow initial frames to pump on the live render loop.
                    Thread.sleep(600L)

                    fun applyThermalOverride(override: DevicePowerDisplayMonitor.ThermalSensorOverride?) {
                        runOnMainBounded("setThermalOverride") {
                            if (useGles) {
                                glesRenderer?.setThermalOverrideForTesting(override)
                            } else {
                                filamentRenderer?.setThermalOverrideForTesting(override)
                            }
                        }
                    }

                    fun captureSnapshot(): SceneDiagnosticsSnapshot {
                        val ref = AtomicReference<SceneDiagnosticsSnapshot>()
                        runOnMainBounded("captureSceneDiagnostics") {
                            val snap = if (useGles) {
                                glesRenderer!!.captureSceneDiagnostics(
                                    includeMeshIntegrityCheck = false,
                                    includeAllRegionObjects = false,
                                )
                            } else {
                                filamentRenderer!!.captureSceneDiagnostics(
                                    includeMeshIntegrityCheck = false,
                                    includeAllRegionObjects = false,
                                )
                            }
                            ref.set(snap)
                        }
                        return ref.get()
                    }

                    val powerManager = context.getSystemService(PowerManager::class.java)
                    val osBatterySaverActive = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
                    val phases = listOf(
                        ThermalPhaseSpec(
                            name = "nominal",
                            override = DevicePowerDisplayMonitor.ThermalSensorOverride(
                                thermalHeadroom = 0.25f,
                                thermalThrottling = false,
                                isSevereThermal = false,
                            ),
                            expectedPressure = "NONE",
                            expectedHeadroomTier = "NORMAL",
                            expectedPreferPowerEfficiency = osBatterySaverActive,
                        ),
                        ThermalPhaseSpec(
                            name = "elevated",
                            override = DevicePowerDisplayMonitor.ThermalSensorOverride(
                                thermalHeadroom = 0.82f,
                                thermalThrottling = false,
                                isSevereThermal = false,
                            ),
                            expectedPressure = "ELEVATED",
                            expectedHeadroomTier = "PRE_THROTTLE",
                            expectedPreferPowerEfficiency = true,
                        ),
                        ThermalPhaseSpec(
                            name = "throttling",
                            override = DevicePowerDisplayMonitor.ThermalSensorOverride(
                                thermalHeadroom = 0.96f,
                                thermalThrottling = true,
                                isSevereThermal = true,
                            ),
                            expectedPressure = "THROTTLING",
                            expectedHeadroomTier = "THROTTLED",
                            expectedPreferPowerEfficiency = true,
                        ),
                        ThermalPhaseSpec(
                            name = "recovery",
                            override = DevicePowerDisplayMonitor.ThermalSensorOverride(
                                thermalHeadroom = 0.20f,
                                thermalThrottling = false,
                                isSevereThermal = false,
                            ),
                            expectedPressure = "NONE",
                            expectedHeadroomTier = "NORMAL",
                            expectedPreferPowerEfficiency = osBatterySaverActive,
                        ),
                    )

                    val phaseSummaries = ArrayList<ThermalPhaseSummary>(phases.size)
                    val observedTierSequence = ArrayList<String>()

                    for (phase in phases) {
                        markStage("phase-${phase.name}")
                        applyThermalOverride(phase.override)

                        // Wait until the live render loop syncs the injected thermal phase (bounded for SwiftShader).
                        val synced = awaitCondition(timeoutMs = 8_000L) {
                            val tg = captureSnapshot().thermalGovernor
                            tg != null &&
                                tg.thermalPressure == phase.expectedPressure &&
                                tg.thermalHeadroomTier == phase.expectedHeadroomTier &&
                                tg.preferPowerEfficiency == phase.expectedPreferPowerEfficiency
                        }
                        assertTrue(
                            "[$backendName] Phase ${phase.name} did not sync expected thermal state in live render loop",
                            synced,
                        )

                        // Capture 3 bounded samples across the phase to measure tier stability / oscillation.
                        val sampleTiers = ArrayList<String>(SAMPLES_PER_PHASE)
                        var lastSnapshot: SceneDiagnosticsSnapshot? = null
                        repeat(SAMPLES_PER_PHASE) { sampleIdx ->
                            if (sampleIdx > 0) Thread.sleep(PHASE_SAMPLE_INTERVAL_MS)
                            val snap = captureSnapshot()
                            lastSnapshot = snap
                            val tg = requireNotNull(snap.thermalGovernor) {
                                "[$backendName] Expected thermalGovernor in SceneDiagnosticsSnapshot"
                            }
                            sampleTiers += tg.budgetTier
                            observedTierSequence += tg.budgetTier
                        }

                        val finalSnap = requireNotNull(lastSnapshot)
                        val finalTg = requireNotNull(finalSnap.thermalGovernor)
                        val diagnosticsJson = SceneDiagnosticsFormatter.toJson(finalSnap, prettyPrint = false)
                        val diagnosticsFileName = "thermal-stability-diagnostics-$backendName-${phase.name}.json"
                        writeArtifactFile(context, diagnosticsFileName, diagnosticsJson)

                        // Validate exported SceneDiagnostics JSON schema immediately.
                        val parsedTg = Json.parseToJsonElement(diagnosticsJson).jsonObject["thermalGovernor"]!!.jsonObject
                        assertEquals(finalTg.budgetTier, parsedTg["budgetTier"]!!.jsonPrimitive.content)
                        assertEquals(phase.expectedPressure, parsedTg["thermalPressure"]!!.jsonPrimitive.content)
                        assertEquals(phase.expectedHeadroomTier, parsedTg["thermalHeadroomTier"]!!.jsonPrimitive.content)
                        assertEquals(
                            phase.expectedPreferPowerEfficiency.toString(),
                            parsedTg["preferPowerEfficiency"]!!.jsonPrimitive.content,
                        )

                        if (phase.name == "elevated") {
                            assertTrue(
                                "[$backendName] Elevated phase must step down from FULL (got ${finalTg.budgetTier})",
                                finalTg.budgetTier == BudgetTier.BALANCED.name || finalTg.budgetTier == BudgetTier.CONSERVE.name,
                            )
                        }
                        if (phase.name == "throttling") {
                            assertEquals(
                                "[$backendName] Throttling phase must force CONSERVE",
                                BudgetTier.CONSERVE.name,
                                finalTg.budgetTier,
                            )
                        }

                        phaseSummaries += ThermalPhaseSummary(
                            phase = phase.name,
                            budgetTier = finalTg.budgetTier,
                            emaFrameTimeMs = finalTg.emaFrameTimeMs,
                            targetFrameTimeMs = finalTg.targetFrameTimeMs,
                            thermalPressure = finalTg.thermalPressure,
                            thermalHeadroom = finalTg.thermalHeadroom,
                            thermalHeadroomTier = finalTg.thermalHeadroomTier,
                            effectiveBatterySaver = finalTg.effectiveBatterySaver,
                            androidGameMode = finalTg.androidGameMode,
                            preferPowerEfficiency = finalTg.preferPowerEfficiency,
                            gpuOverloaded = finalTg.gpuOverloaded,
                            diagnosticsArtifact = diagnosticsFileName,
                            sampledBudgetTiers = sampleTiers,
                        )
                    }

                    // Restore live hardware sensor reads and confirm snapshot capture remains healthy.
                    markStage("restore-live-sensors")
                    applyThermalOverride(null)
                    val liveSnapshot = captureSnapshot()
                    assertNotNull("Live sensor snapshot must include thermalGovernor", liveSnapshot.thermalGovernor)

                    // Deterministic on-device ramp verification alongside live loop summary.
                    val monitor = DevicePowerDisplayMonitor(context)
                    val governorRamp = try {
                        monitor.start(null)
                        runDeterministicGovernorRamp(monitor)
                    } finally {
                        monitor.setThermalOverrideForTesting(null)
                        monitor.stop()
                    }

                    val oscillationCount = countTierTransitions(observedTierSequence)
                    val passed = oscillationCount <= MAX_LIVE_OSCILLATIONS &&
                        governorRamp.sawFullToBalanced &&
                        governorRamp.sawBalancedToConserve &&
                        governorRamp.sawConserveToBalanced &&
                        governorRamp.sawBalancedToFull &&
                        governorRamp.sawPreferPowerEfficiencyTrue &&
                        governorRamp.sawPreferPowerEfficiencyFalseAfterRecovery

                    val report = ThermalStabilityReport(
                        schemaVersion = 1,
                        suiteName = "ThermalStabilityInstrumentationTest",
                        backend = backendName,
                        deviceSdkInt = Build.VERSION.SDK_INT,
                        phases = phaseSummaries,
                        oscillationCount = oscillationCount,
                        maxAllowedOscillations = MAX_LIVE_OSCILLATIONS,
                        governorRamp = governorRamp,
                        passed = passed,
                    )
                    val reportJson = reportJsonEncoder.encodeToString(report)
                    markStage("report-emitted")
                    writeArtifactFile(context, "thermal-stability-report-$backendName.json", reportJson)
                    Log.i(LOG_TAG, "THERMAL_STABILITY_REPORT[$backendName]: passed=$passed oscillations=$oscillationCount")

                    assertTrue(
                        "[$backendName] Live tier oscillation count $oscillationCount exceeded max $MAX_LIVE_OSCILLATIONS (tiers=$observedTierSequence)",
                        oscillationCount <= MAX_LIVE_OSCILLATIONS,
                    )
                    assertTrue("[$backendName] Thermal stability report did not pass: $reportJson", passed)
                } catch (t: Throwable) {
                    Log.e(LOG_TAG, "thermal-failure[$backendName] stage=${currentStage.get()}: $t")
                    throw t
                } finally {
                    markStage("teardown")
                    val teardownHandler = Handler(Looper.getMainLooper())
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
                    val _ = stopLatch.await(5, TimeUnit.SECONDS)
                    if (host.session.state.value != ConnectionState.DISCONNECTED) {
                        val _ = runCatching { host.logout() }
                        val _ = awaitCondition(timeoutMs = 3_000L) {
                            host.session.state.value == ConnectionState.DISCONNECTED
                        }
                    }
                    val teardownLatch = CountDownLatch(1)
                    val _ = teardownHandler.post {
                        try {
                            destroyActiveRenderersOnMainThread()
                        } finally {
                            teardownLatch.countDown()
                        }
                    }
                    val _ = teardownLatch.await(20, TimeUnit.SECONDS)
                    markStage("scenario-close")
                }
            } finally {
                val _ = runBoundedCloseAction(
                    timeoutMs = SCENARIO_CLOSE_TIMEOUT_MS,
                    threadName = "thermal-scenario-close-$backendName",
                    action = { scenario.close() },
                    onError = { err ->
                        Log.w(LOG_TAG, "scenario-close[$backendName]: error closing ActivityScenario", err)
                    },
                    onTimeout = {
                        Log.e(LOG_TAG, "scenario-close[$backendName]: ActivityScenario.close() timed out")
                    },
                )
            }
        } finally {
            if (filamentRenderer != null || glesRenderer != null) {
                val cleanupLatch = CountDownLatch(1)
                val _ = Handler(Looper.getMainLooper()).post {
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
            localGrid.close()
            watchdogStop.set(true)
            watchdog.interrupt()
        }
    }

    private fun runDeterministicGovernorRamp(
        monitor: DevicePowerDisplayMonitor,
    ): GovernorRampSummary {
        val coordinator = SharedFramePacingCoordinator(
            deviceTier = DeviceTier.STANDARD,
            vsyncController = AdaptiveVSyncController(),
            frameGovernor = AdaptiveFrameGovernor(
                stepDownThresholdFrames = 3,
                stepUpThresholdFrames = 5,
                deviceTier = DeviceTier.STANDARD,
            ),
        )
        val tierHistory = ArrayList<String>()
        var sawPreferPowerEfficiencyTrue = false
        var sawPreferPowerEfficiencyFalseAfterRecovery = false
        var nowNs = 1_000_000_000L
        val healthyFrameWorkNs = 6_000_000L

        fun pumpPhase(
            override: DevicePowerDisplayMonitor.ThermalSensorOverride,
            frames: Int,
            isRecovery: Boolean = false,
        ) {
            monitor.setThermalOverrideForTesting(override)
            val telemetry = monitor.telemetry.value.copy(
                refreshRateHz = 60f,
                powerState = monitor.telemetry.value.powerState.copy(
                    osPowerSaveMode = false,
                    appBatterySaver = false,
                    isCharging = true,
                    batteryPercent = 100,
                ),
            )
            val sync = coordinator.syncDisplayTelemetry(
                telemetry = telemetry,
                vsyncMode = VSyncMode.ADAPTIVE,
                frameRateCap = FrameRateCap.AUTO,
                batterySaverEnabled = false,
                forceSync = true,
            )
            if (sync.preferPowerEfficiency) {
                sawPreferPowerEfficiencyTrue = true
            }
            if (isRecovery && !sync.preferPowerEfficiency) {
                sawPreferPowerEfficiencyFalseAfterRecovery = true
            }
            tierHistory += coordinator.currentBudget.tier.name
            val intervalNs = (1_000_000_000.0 / sync.decision.targetFps.coerceIn(24f, 144f)).toLong()
            repeat(frames) {
                nowNs += intervalNs
                val res = coordinator.recordRenderedFrame(
                    frameTimeNanos = nowNs,
                    workNanos = healthyFrameWorkNs,
                    batterySaverEnabled = false,
                    thermalPressure = telemetry.powerState.thermalPressure,
                    targetFps = sync.decision.targetFps,
                )
                tierHistory += res.budget.tier.name
            }
        }

        // Phase 1: Nominal (FULL)
        pumpPhase(
            override = DevicePowerDisplayMonitor.ThermalSensorOverride(thermalHeadroom = 0.25f),
            frames = 6,
        )
        // Phase 2: Elevated (FULL -> BALANCED)
        pumpPhase(
            override = DevicePowerDisplayMonitor.ThermalSensorOverride(thermalHeadroom = 0.82f),
            frames = 8,
        )
        // Phase 3: Throttling (BALANCED -> CONSERVE)
        pumpPhase(
            override = DevicePowerDisplayMonitor.ThermalSensorOverride(
                thermalHeadroom = 0.96f,
                thermalThrottling = true,
                isSevereThermal = true,
            ),
            frames = 8,
        )
        // Phase 4: Recovery (CONSERVE -> BALANCED -> FULL)
        pumpPhase(
            override = DevicePowerDisplayMonitor.ThermalSensorOverride(thermalHeadroom = 0.20f),
            frames = 25,
            isRecovery = true,
        )

        val transitions = buildTransitionSequence(tierHistory)
        return GovernorRampSummary(
            tierTransitions = transitions,
            oscillationCount = (transitions.size - 1).coerceAtLeast(0),
            sawFullToBalanced = hasDirectedEdge(transitions, BudgetTier.FULL.name, BudgetTier.BALANCED.name),
            sawBalancedToConserve = hasDirectedEdge(transitions, BudgetTier.BALANCED.name, BudgetTier.CONSERVE.name),
            sawConserveToBalanced = hasDirectedEdge(transitions, BudgetTier.CONSERVE.name, BudgetTier.BALANCED.name),
            sawBalancedToFull = hasDirectedEdge(transitions, BudgetTier.BALANCED.name, BudgetTier.FULL.name),
            sawPreferPowerEfficiencyTrue = sawPreferPowerEfficiencyTrue,
            sawPreferPowerEfficiencyFalseAfterRecovery = sawPreferPowerEfficiencyFalseAfterRecovery,
        )
    }

    private fun buildTransitionSequence(samples: List<String>): List<String> {
        val result = ArrayList<String>()
        for (tier in samples) {
            if (result.isEmpty() || result.last() != tier) {
                result += tier
            }
        }
        return result
    }

    private fun hasDirectedEdge(
        transitions: List<String>,
        from: String,
        to: String,
    ): Boolean {
        for (i in 0 until transitions.lastIndex) {
            if (transitions[i] == from && transitions[i + 1] == to) return true
        }
        return false
    }

    private fun countTierTransitions(samples: List<String>): Int {
        var count = 0
        for (i in 1 until samples.size) {
            if (samples[i] != samples[i - 1]) count++
        }
        return count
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

    private fun resolveOutputDir(context: Context): File {
        val additionalDir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        return if (!additionalDir.isNullOrBlank()) {
            File(additionalDir)
        } else {
            File(context.filesDir, "thermal_reports")
        }
    }

    private fun writeArtifactFile(
        context: Context,
        fileName: String,
        content: String,
    ) {
        val additionalDir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        if (!additionalDir.isNullOrBlank()) {
            val _ = runCatching {
                val dir = File(additionalDir)
                val _ = dir.mkdirs()
                File(dir, fileName).writeText(content, Charsets.UTF_8)
            }
        }
        val _ = runCatching {
            val fallbackDir = File(context.filesDir, "thermal_reports")
            val _ = fallbackDir.mkdirs()
            File(fallbackDir, fileName).writeText(content, Charsets.UTF_8)
        }
    }

    private data class ThermalPhaseSpec(
        val name: String,
        val override: DevicePowerDisplayMonitor.ThermalSensorOverride,
        val expectedPressure: String,
        val expectedHeadroomTier: String,
        val expectedPreferPowerEfficiency: Boolean,
    )

    @Serializable
    private data class ThermalPhaseSummary(
        val phase: String,
        val budgetTier: String,
        val emaFrameTimeMs: Float,
        val targetFrameTimeMs: Float,
        val thermalPressure: String,
        val thermalHeadroom: Float?,
        val thermalHeadroomTier: String,
        val effectiveBatterySaver: Boolean,
        val androidGameMode: String,
        val preferPowerEfficiency: Boolean,
        val gpuOverloaded: Boolean,
        val diagnosticsArtifact: String,
        val sampledBudgetTiers: List<String>,
    )

    @Serializable
    private data class GovernorRampSummary(
        val tierTransitions: List<String>,
        val oscillationCount: Int,
        val sawFullToBalanced: Boolean,
        val sawBalancedToConserve: Boolean,
        val sawConserveToBalanced: Boolean,
        val sawBalancedToFull: Boolean,
        val sawPreferPowerEfficiencyTrue: Boolean,
        val sawPreferPowerEfficiencyFalseAfterRecovery: Boolean,
    )

    @Serializable
    private data class ThermalStabilityReport(
        val schemaVersion: Int,
        val suiteName: String,
        val backend: String,
        val deviceSdkInt: Int,
        val phases: List<ThermalPhaseSummary>,
        val oscillationCount: Int,
        val maxAllowedOscillations: Int,
        val governorRamp: GovernorRampSummary,
        val passed: Boolean,
    )

    companion object {
        private const val LOG_TAG = "ThermalStabilitySuite"
        private const val SAMPLES_PER_PHASE = 3
        private const val PHASE_SAMPLE_INTERVAL_MS = 250L
        private const val MAX_LIVE_OSCILLATIONS = 8
        private const val MAX_RAMP_OSCILLATIONS = 6
        private const val SCENARIO_CLOSE_TIMEOUT_MS = 15_000L

        private val reportJsonEncoder = Json {
            prettyPrint = true
            encodeDefaults = true
            explicitNulls = true
        }
    }
}
