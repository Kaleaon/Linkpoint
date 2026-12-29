package app.linkpoint.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measures Compose login UI and 3D viewport camera-pan frame pacing
 * (P50, P90, P95, P99 frame durations and overruns) using [ResilientFrameTimingMetric]
 * across both `RenderEngineBackend.FILAMENT` and `RenderEngineBackend.OPENGL_ES`
 * and across multi-tier deterministic workloads (`local`, `sparse-baseline`,
 * `dense-pbr`, `crowded-avatars`, `teleport-churn`).
 *
 * Primary cases run with [CompilationMode.Partial] backed by `app/src/main/baseline-prof.txt`,
 * with a [CompilationMode.None] login-screen smoke case for uncompiled comparison.
 *
 * Filter execution with instrumentation arguments:
 *   -Pandroid.testInstrumentationRunnerArguments.linkpoint.benchmark.backend=opengl_es
 *   -Pandroid.testInstrumentationRunnerArguments.linkpoint.benchmark.workload=dense-pbr
 *   -Pandroid.testInstrumentationRunnerArguments.linkpoint.benchmark.suiteTier=pr
 */
@RunWith(AndroidJUnit4::class)
class FrameTimingBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun loginScreenFrameTiming() {
        assumeTrue(
            "Skipping loginScreenFrameTiming due to benchmark filter",
            BenchmarkConfig.shouldRunCase(tier = BenchmarkSuiteTier.PR),
        )
        measureLoginScreen(CompilationMode.Partial())
    }

    @Test
    fun loginScreenFrameTimingUncompiled() {
        assumeTrue(
            "Skipping loginScreenFrameTimingUncompiled on PR tier or benchmark filter",
            BenchmarkConfig.shouldRunCase(tier = BenchmarkSuiteTier.FULL),
        )
        measureLoginScreen(CompilationMode.None())
    }

    @Test
    fun viewportFilamentLocalFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.FILAMENT,
            workload = BenchmarkWorkload.LOCAL,
            tier = BenchmarkSuiteTier.PR,
        )
    }

    @Test
    fun viewportGlesLocalFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.OPENGL_ES,
            workload = BenchmarkWorkload.LOCAL,
            tier = BenchmarkSuiteTier.PR,
        )
    }

    @Test
    fun viewportFilamentDensePbrFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.FILAMENT,
            workload = BenchmarkWorkload.DENSE_PBR,
            tier = BenchmarkSuiteTier.PR,
        )
    }

    @Test
    fun viewportGlesDensePbrFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.OPENGL_ES,
            workload = BenchmarkWorkload.DENSE_PBR,
            tier = BenchmarkSuiteTier.FULL,
        )
    }

    @Test
    fun viewportFilamentSparseBaselineFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.FILAMENT,
            workload = BenchmarkWorkload.SPARSE_BASELINE,
            tier = BenchmarkSuiteTier.FULL,
        )
    }

    @Test
    fun viewportFilamentCrowdedAvatarsFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.FILAMENT,
            workload = BenchmarkWorkload.CROWDED_AVATARS,
            tier = BenchmarkSuiteTier.FULL,
        )
    }

    @Test
    fun viewportFilamentTeleportChurnFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.FILAMENT,
            workload = BenchmarkWorkload.TELEPORT_CHURN,
            tier = BenchmarkSuiteTier.FULL,
        )
    }

    @Test
    fun viewportGlesTeleportChurnFrameTiming() {
        measureViewportWorkload(
            backend = BenchmarkBackend.OPENGL_ES,
            workload = BenchmarkWorkload.TELEPORT_CHURN,
            tier = BenchmarkSuiteTier.FULL,
        )
    }

    private fun measureLoginScreen(compilationMode: CompilationMode) {
        val iterations = BenchmarkConfig.resolveIterations(BenchmarkConfig.DEFAULT_FRAME_ITERATIONS)
        var iterationIndex = 0
        var processResetForTest = false
        try {
            benchmarkRule.measureRepeated(
                packageName = BenchmarkConfig.TARGET_PACKAGE,
                metrics = listOf(ResilientFrameTimingMetric()),
                compilationMode = compilationMode,
                iterations = iterations,
                startupMode = null,
                setupBlock = {
                    BenchmarkConfig.grantNotificationPermission(device)
                    if (!processResetForTest || !BenchmarkConfig.isLoginScreenReadyInForeground(device)) {
                        if (!processResetForTest) {
                            killProcess()
                            processResetForTest = true
                        }
                        pressHome()
                        startActivityAndWait { intent ->
                            BenchmarkConfig.applyBenchmarkModeExtras(intent)
                        }
                        val loginReady = BenchmarkConfig.waitForLoginScreen(device)
                        if (!loginReady) {
                            val diagnostics = BenchmarkConfig.captureDiagnosticSummary(device)
                            assertTrue(
                                "Expected Linkpoint login screen to appear before measuring frame timing ($diagnostics)",
                                false,
                            )
                        }
                    }
                    BenchmarkConfig.dismissUpdateDialogIfPresent(device)
                    BenchmarkConfig.closeLoginGridMenuIfOpen(device)
                    BenchmarkConfig.dismissImeIfOpen(device)
                    BenchmarkConfig.ensureLoginTopVisible(device)
                },
            ) {
                iterationIndex += 1
                BenchmarkConfig.assertTargetAppInForeground(device, "loginScreenFrameTiming iter=$iterationIndex")
                val gridSelector =
                    device.findObject(By.res(BenchmarkConfig.TAG_LOGIN_GRID_SELECTOR))
                        ?: device.wait(Until.findObject(By.res(BenchmarkConfig.TAG_LOGIN_GRID_SELECTOR)), 2_000L)
                        ?: throw AssertionError(
                            "Expected ${BenchmarkConfig.TAG_LOGIN_GRID_SELECTOR} during loginScreenFrameTiming " +
                                "(${BenchmarkConfig.captureDiagnosticSummary(device)})",
                        )
                gridSelector.click()
                device.waitForIdle()
                if (BenchmarkConfig.waitForLoginGridMenuOpen(device)) {
                    BenchmarkConfig.closeLoginGridMenuIfOpen(device)
                }
                val baseName = BenchmarkConfig.resolveAvatarName()
                val typedName = if (iterationIndex % 2 == 1) baseName else "$baseName $iterationIndex"
                BenchmarkConfig.setTextSafely(
                    device = device,
                    resourceTag = BenchmarkConfig.TAG_LOGIN_NAME_INPUT,
                    value = typedName,
                )
                BenchmarkConfig.dismissImeIfOpen(device)
                val scrollDownContainer =
                    BenchmarkConfig.findLoginScrollContainer(device)
                        ?: throw AssertionError(
                            "Expected ${BenchmarkConfig.TAG_LOGIN_SCROLL_CONTAINER} during loginScreenFrameTiming " +
                                "(${BenchmarkConfig.captureDiagnosticSummary(device)})",
                        )
                val _ = scrollDownContainer.scroll(Direction.DOWN, 0.8f)
                device.waitForIdle()
                BenchmarkConfig.findLoginScrollContainer(device)?.let { scrollable ->
                    val _ = scrollable.fling(Direction.DOWN)
                    device.waitForIdle()
                }
                BenchmarkConfig.findLoginScrollContainer(device)?.let { scrollable ->
                    val _ = scrollable.scroll(Direction.UP, 0.8f)
                    device.waitForIdle()
                }
                BenchmarkConfig.findLoginScrollContainer(device)?.let { scrollable ->
                    val _ = scrollable.fling(Direction.UP)
                    device.waitForIdle()
                }
            }
        } finally {
            BenchmarkConfig.forceStopTargetApp()
        }
    }

    private fun measureViewportWorkload(
        backend: BenchmarkBackend,
        workload: BenchmarkWorkload,
        tier: BenchmarkSuiteTier,
        compilationMode: CompilationMode = CompilationMode.Partial(),
    ) {
        assumeTrue(
            "Skipping ${backend.argValue}/${workload.argValue} due to suiteTier/backend/workload filter",
            BenchmarkConfig.shouldRunCase(backend = backend, workload = workload, tier = tier),
        )
        // GLSurfaceView renders on GLThread, so Choreographer+RenderThread may emit as few as
        // one paired frame per iteration on headless aosp-atd. Enforce at least 5 iterations for
        // OpenGL ES cases so ResilientFrameTimingMetric always meets report_benchmarks.py's
        // minSamples=5 floor without relying on extra UI invalidations.
        val minIterations = if (backend == BenchmarkBackend.OPENGL_ES) MIN_GLES_FRAME_ITERATIONS else 1
        val iterations =
            BenchmarkConfig.resolveIterations(BenchmarkConfig.DEFAULT_FRAME_ITERATIONS)
                .coerceAtLeast(minIterations)
        val server = if (workload == BenchmarkWorkload.LOCAL) {
            null
        } else {
            BenchmarkWorkloadServer(workload = workload).start()
        }
        try {
            var teleportStep = 0
            var processResetForTest = false
            benchmarkRule.measureRepeated(
                packageName = BenchmarkConfig.TARGET_PACKAGE,
                metrics = listOf(ResilientFrameTimingMetric()),
                compilationMode = compilationMode,
                iterations = iterations,
                startupMode = null,
                setupBlock = {
                    BenchmarkConfig.grantNotificationPermission(device)
                    if (!processResetForTest || !BenchmarkConfig.isViewportReadyInForeground(device)) {
                        if (!processResetForTest) {
                            killProcess()
                            processResetForTest = true
                        }
                        pressHome()
                        startActivityAndWait { intent ->
                            BenchmarkConfig.applyBenchmarkExtras(
                                intent = intent,
                                backend = backend,
                                workload = workload,
                                loginUrl = server?.loginUrl,
                            )
                        }
                        val ready = if (workload == BenchmarkWorkload.LOCAL) {
                            BenchmarkConfig.loginToMockGridAndWaitForViewport(device)
                        } else {
                            BenchmarkConfig.waitForViewport(device)
                        }
                        if (!ready) {
                            val diagnostics = BenchmarkConfig.captureDiagnosticSummary(
                                device = device,
                                extraContext = buildString {
                                    append("backend=${backend.argValue}, workload=${workload.argValue}")
                                    if (server != null) {
                                        append(", ${server.diagnosticSummary()}")
                                    }
                                },
                            )
                            assertTrue(
                                "Expected Linkpoint to connect (${backend.argValue}/${workload.argValue}) " +
                                    "and render world_surface_view ($diagnostics)",
                                false,
                            )
                        }
                    } else {
                        BenchmarkConfig.dismissUpdateDialogIfPresent(device)
                    }
                },
            ) {
                BenchmarkConfig.assertTargetAppInForeground(
                    device = device,
                    context = "${backend.argValue}/${workload.argValue} measureBlock",
                )
                if (workload == BenchmarkWorkload.TELEPORT_CHURN && server != null) {
                    teleportStep += 1
                    val nextRegion = server.regions[teleportStep % server.regions.size]
                    BenchmarkConfig.triggerBenchmarkTeleport(device, nextRegion.name)
                }
                BenchmarkConfig.performViewportCameraPan(device)
            }
        } finally {
            server?.close()
            BenchmarkConfig.forceStopTargetApp()
        }
    }

    companion object {
        private const val MIN_GLES_FRAME_ITERATIONS = 5
    }
}
