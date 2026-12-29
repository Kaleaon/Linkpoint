package app.linkpoint.viewer

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.opengl.GLES20
import android.os.Build
import android.os.Debug
import android.util.Log
import android.view.SurfaceHolder
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.diagnostics.CacheResidencySample
import app.linkpoint.viewer.diagnostics.PssBudgetCeilings
import app.linkpoint.viewer.diagnostics.PssMemorySample
import app.linkpoint.viewer.diagnostics.TeleportCycleSample
import app.linkpoint.viewer.diagnostics.TeleportPssSoakEvaluator
import app.linkpoint.viewer.diagnostics.TeleportPssSoakSummary
import app.linkpoint.viewer.diagnostics.TrimReclamationSample
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.NativeJ2kDecoder
import app.linkpoint.viewer.world.NativeTextureCompressor
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldRenderer
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.gles.GlesContextManager
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import app.linkpoint.viewer.world.runBoundedCloseAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * On-device multi-teleport PSS soak and memory-trim instrumentation suite.
 *
 * Exercises live Filament ([WorldRenderer]), OpenGL ES ([GlesWorldRenderer]), native OpenJPEG
 * ([NativeJ2kDecoder]), and native texture compression ([NativeTextureCompressor]) across
 * 12 consecutive region teleports (2 warmup + 10 measured), samples [Debug.MemoryInfo] against
 * [MemoryBudgetProfile] ceilings, dispatches [LinkpointApp.onTrimMemory] / [LinkpointApp.onLowMemory],
 * and archives structured JSON PSS summaries for CI.
 */
@RunWith(AndroidJUnit4::class)
class TeleportPssSoakInstrumentationTest {

    @get:Rule
    val grantNotificationPermissionRule: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    @Test
    fun filamentMultiTeleportSoakStaysOnBoundedPssPlateauAndTrimReclaimsMemory() {
        runMultiTeleportSoakAndTrim(RenderEngineBackend.FILAMENT)
    }

    @Test
    fun glesMultiTeleportSoakStaysOnBoundedPssPlateauAndTrimReclaimsMemory() {
        runMultiTeleportSoakAndTrim(RenderEngineBackend.OPENGL_ES)
    }

    @Test
    fun soakEvaluatorDetectsSimulatedGpuHandleLeakAcrossTeleports() {
        val glContext = GlesContextManager()
        assumeTrue("GLES offscreen EGL context unavailable", glContext.initialize() && glContext.makeCurrentOffscreen())
        val leakedTextureIds = ArrayList<Int>()
        val leakedNativeBuffers = ArrayList<ByteBuffer>()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(
                profile = MemoryBudgetProfile.forAndroidContext(context),
                maxSlopeKbPerTeleport = 1_024.0,
                maxWindowMedianGrowthKb = 4_096L,
            )
            val samples = ArrayList<TeleportCycleSample>()
            val leakChunkBytes = 2 * 1024 * 1024 // 2 MiB texture + 2 MiB direct buffer retained per cycle
            val texSide = 512 // 512x512 RGBA = 1 MiB

            for (cycle in 0 until TOTAL_TELEPORTS) {
                // Intentionally retain GPU texture handles and direct native pixel buffers across cycles.
                val buf = ByteBuffer.allocateDirect(leakChunkBytes)
                for (i in 0 until leakChunkBytes step 4096) {
                    buf.put(i, ((cycle + i) and 0xFF).toByte())
                }
                leakedNativeBuffers += buf

                val texOut = IntArray(1)
                GLES20.glGenTextures(1, texOut, 0)
                if (texOut[0] != 0) {
                    leakedTextureIds += texOut[0]
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texOut[0])
                    buf.position(0)
                    buf.limit(texSide * texSide * 4)
                    GLES20.glTexImage2D(
                        GLES20.GL_TEXTURE_2D,
                        0,
                        GLES20.GL_RGBA,
                        texSide,
                        texSide,
                        0,
                        GLES20.GL_RGBA,
                        GLES20.GL_UNSIGNED_BYTE,
                        buf,
                    )
                    GLES20.glFinish()
                }
                val livePss = samplePss()
                // Combine live process PSS with retained leaked allocation footprint so driver pooling
                // cannot mask an intentional handle leak.
                val retainedLeakKb = (leakedNativeBuffers.size.toLong() * leakChunkBytes / 1024L).toInt()
                val observedPss = livePss.copy(
                    nativePssKb = livePss.nativePssKb + retainedLeakKb,
                    totalPssKb = livePss.totalPssKb + retainedLeakKb,
                )
                samples += TeleportCycleSample(
                    cycleIndex = cycle,
                    regionIndex = cycle,
                    regionName = "Leak Region $cycle",
                    isWarmup = cycle < WARMUP_TELEPORTS,
                    pss = observedPss,
                    cache = CacheResidencySample(
                        sharedTexturePoolBytes = leakedNativeBuffers.size.toLong() * leakChunkBytes,
                        sharedGeometryPoolBytes = 0L,
                        gpuVramUsedMb = leakedTextureIds.size,
                    ),
                )
            }

            val evaluation = TeleportPssSoakEvaluator.evaluateSoakPlateau(samples, ceilings)
            assertFalse(
                "Expected soak evaluator to fail when GPU handles leak across teleports " +
                    "(slope=${evaluation.postWarmupSlopeKbPerTeleport}, windowGrowth=${evaluation.windowMedianGrowthKb})",
                evaluation.passed,
            )
        } finally {
            if (leakedTextureIds.isNotEmpty()) {
                val arr = leakedTextureIds.toIntArray()
                GLES20.glDeleteTextures(arr.size, arr, 0)
                GLES20.glFinish()
            }
            leakedNativeBuffers.clear()
            glContext.destroy()
        }
    }

    @Test
    fun trimVerifierDetectsBypassedTrimAndDrain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Expected LinkpointApp", context is LinkpointApp)
        val app = context as LinkpointApp
        val host = app.host

        // Populate shared render pool without dispatching ViewerHost.trimMemory / drainPendingTrim.
        val beforeCache = sampleCacheResidency(host, renderer = null)
        val beforePss = samplePss()
        val afterCache = sampleCacheResidency(host, renderer = null)
        val afterPss = samplePss()

        val evaluation = TeleportPssSoakEvaluator.evaluateTrimReclamation(
            beforePss = beforePss,
            afterPss = afterPss,
            beforeCache = beforeCache,
            afterCache = afterCache,
        )
        assertFalse(
            "Expected trim verifier to fail when ViewerHost.trimMemory and drainPendingTrim are bypassed",
            evaluation.passed,
        )
    }

    private fun runMultiTeleportSoakAndTrim(backend: RenderEngineBackend) {
        assertTrue("Expected liblinkpoint_j2k.so to be available", NativeJ2kDecoder.isAvailable)
        assertTrue("Expected NativeJ2kDecoder.installIfAvailable() to succeed", NativeJ2kDecoder.installIfAvailable())
        assertTrue("Expected liblinkpoint_texcomp.so to be available", NativeTextureCompressor.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Expected LinkpointApp application instance", context is LinkpointApp)
        val app = context as LinkpointApp
        val host = app.host
        val profile = MemoryBudgetProfile.forAndroidContext(context)
        val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(profile)

        val externalLoginUrl = InstrumentationRegistry.getArguments()
            .getString(ARG_MOCKGRID_LOGIN_URL)
            ?.takeIf { it.isNotBlank() }

        val localGrid = if (externalLoginUrl == null) {
            AndroidLoopbackMockGrid(regionCount = TOTAL_TELEPORTS + 1).start()
        } else {
            null
        }

        try {
            val loginUrl = externalLoginUrl ?: localGrid!!.loginUrl
            if (backend == RenderEngineBackend.FILAMENT) {
                NativeGraphicsLoader.ensureInitialized(host.bugReporter)
            }

            // Disconnect any prior session before launching MainActivity so Root composes only
            // LoginScreen rather than spinning up a competing WorldScreen/WorldRenderer instance.
            if (host.session.state.value != ConnectionState.DISCONNECTED) {
                host.logout()
                val _ = waitUntil(timeoutMs = 10_000L) {
                    host.session.state.value == ConnectionState.DISCONNECTED
                }
            }

            val scenario = ActivityScenario.launch(MainActivity::class.java)
            val filamentTeardownAbandoned = AtomicBoolean(false)
            try {
                val rendererRef = AtomicReference<WorldRenderEngine?>(null)
                val surfaceViewRef = AtomicReference<WorldSurfaceView?>(null)
                val initErrorRef = AtomicReference<Throwable?>(null)
                val surfaceReady = CountDownLatch(1)
                val surfaceReadyCallbackRef = AtomicReference<Pair<SurfaceHolder, SurfaceHolder.Callback>?>(null)

                scenario.onActivity { activity ->
                    try {
                        val surfaceView = WorldSurfaceView(activity)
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
                        surfaceViewRef.set(surfaceView)
                        val renderer: WorldRenderEngine = when (backend) {
                            RenderEngineBackend.FILAMENT -> WorldRenderer(
                                context = activity,
                                session = host.session,
                                meshes = host.meshes,
                                textureFetcher = host.textures,
                                sculpts = host.sculpts,
                                materialFetcher = host.materials,
                                animFetcher = host.animations,
                                sharedPool = host.sharedRenderPool,
                                legacyMaterialFetcher = host.legacyMaterials,
                                requestedFilamentApi = FilamentBackendApi.OPENGL_ES,
                                memoryBudgetProfile = profile,
                            )

                            RenderEngineBackend.OPENGL_ES -> GlesWorldRenderer(
                                context = activity,
                                session = host.session,
                                meshes = host.meshes,
                                textureFetcher = host.textures,
                                sculpts = host.sculpts,
                                materialFetcher = host.materials,
                                animFetcher = host.animations,
                                sharedPool = host.sharedRenderPool,
                                legacyMaterialFetcher = host.legacyMaterials,
                                memoryBudgetProfile = profile,
                            )
                        }
                        renderer.backgroundWarmupEnabled = false
                        rendererRef.set(renderer)
                        host.registerActiveRenderEngine(renderer)
                        renderer.attach(surfaceView)
                        renderer.start()
                    } catch (t: Throwable) {
                        initErrorRef.set(t)
                        surfaceReady.countDown()
                    }
                }

                val initErr = initErrorRef.get()
                if (initErr != null) {
                    throw AssertionError(
                        "Failed initializing $backend renderer on device/emulator: ${initErr.message}",
                        initErr,
                    )
                }
                assertTrue("Timed out waiting for $backend SurfaceView creation", surfaceReady.await(15, TimeUnit.SECONDS))
                val renderer = rendererRef.get()
                assertNotNull("Expected active $backend renderer", renderer)
                val activeRenderer = renderer!!

                try {
                    // Disconnect any prior session cleanly before logging into the soak grid.
                    if (host.session.state.value != ConnectionState.DISCONNECTED) {
                        host.logout()
                        val _ = waitUntil(timeoutMs = 10_000L) {
                            host.session.state.value == ConnectionState.DISCONNECTED
                        }
                    }

                    val soakGrid = Grid(
                        key = "pss_soak_${backend.key}",
                        label = "PSS Soak ${backend.shortLabel}",
                        loginUrl = loginUrl,
                    )
                    host.login(
                        grid = soakGrid,
                        name = "Mock Resident",
                        password = "secret",
                        remember = false,
                        start = "last",
                        mfaToken = "",
                        tosAccepted = true,
                    )

                    assertTrue(
                        "Timed out waiting for ViewerSession CONNECTED on $loginUrl",
                        waitUntil(timeoutMs = 20_000L) {
                            host.session.state.value == ConnectionState.CONNECTED &&
                                host.session.region.value != null
                        },
                    )

                    // Allow initial region objects and render frames to settle.
                    val _ = waitUntil(timeoutMs = 10_000L) {
                        host.session.scene.size >= 6 && activeRenderer.stats.drawn > 0
                    }

                    val samples = ArrayList<TeleportCycleSample>(TOTAL_TELEPORTS)

                    for (cycle in 0 until TOTAL_TELEPORTS) {
                        val targetIndex = cycle + 1
                        val targetName = "Mock Region $targetIndex"
                        val targetHandle = localGrid?.regions?.getOrNull(targetIndex)?.regionHandle

                        if (targetHandle != null) {
                            val started = host.session.teleportByRegionHandle(
                                regionHandle = targetHandle,
                                x = 122f,
                                y = 122f,
                                z = 26f,
                                destinationLabel = targetName,
                                recordHistory = false,
                            )
                            assertTrue("Expected teleportByRegionHandle to succeed for $targetName", started)
                        } else {
                            runBlocking { host.session.teleport(targetName) }
                        }

                        assertTrue(
                            "Timed out waiting for teleport arrival at $targetName (cycle=$cycle, " +
                                "actual=${host.session.region.value?.name}, state=${host.session.state.value})",
                            waitUntil(timeoutMs = 15_000L) {
                                host.session.region.value?.name == targetName
                            },
                        )

                        // Wait for region objects and renderer sync to populate new textures/meshes.
                        val _ = waitUntil(timeoutMs = 10_000L) {
                            host.session.scene.size >= 6 &&
                                activeRenderer.stats.drawn > 0 &&
                                activeRenderer.stats.texturesPending == 0
                        }

                        // Explicitly exercise NativeJ2kDecoder + NativeTextureCompressor on region assets.
                        val nativeDecodedCount = exerciseNativeDecodeAndCompress(localGrid, targetIndex)
                        val meshesCount = localGrid?.regions?.getOrNull(targetIndex)?.meshIds?.size ?: 1

                        // Allow render frames to settle and GC to stabilize before sampling PSS.
                        settleFramesAndGc()

                        val pss = samplePss()
                        val cache = sampleCacheResidency(host, activeRenderer)
                        samples += TeleportCycleSample(
                            cycleIndex = cycle,
                            regionIndex = targetIndex,
                            regionName = targetName,
                            isWarmup = cycle < WARMUP_TELEPORTS,
                            pss = pss,
                            cache = cache,
                            texturesDecoded = nativeDecodedCount,
                            meshesDecoded = meshesCount,
                        )
                        Log.i(
                            TAG,
                            "[${backend.key}] cycle=$cycle region=$targetName " +
                                "dalvik=${pss.dalvikPssKb}KiB native=${pss.nativePssKb}KiB " +
                                "graphics=${pss.summaryGraphicsKb}KiB total=${pss.totalPssKb}KiB " +
                                "sharedTex=${cache.sharedTexturePoolBytes}B vram=${cache.gpuVramUsedMb}MiB",
                        )
                    }

                    val plateauEval = TeleportPssSoakEvaluator.evaluateSoakPlateau(samples, ceilings)

                    // Populate/measure pre-trim state, then dispatch onTrimMemory + onLowMemory to LinkpointApp.
                    val preTrimPss = samplePss()
                    val preTrimCache = sampleCacheResidency(host, activeRenderer)

                    val trimLatch = CountDownLatch(1)
                    scenario.onActivity {
                        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                        app.onLowMemory()
                        // Stop renderer to trigger stopped-handler GPU flush (drainPendingTrimWhenStopped).
                        activeRenderer.stop()
                        trimLatch.countDown()
                    }
                    val _ = trimLatch.await(10, TimeUnit.SECONDS)

                    // Wait for the stopped-trim drain runnable posted by activeRenderer.stop()
                    // to complete on the main Looper before sampling post-trim cache residency/PSS.
                    val drainBarrier = CountDownLatch(1)
                    val _ = android.os.Handler(android.os.Looper.getMainLooper()).post {
                        drainBarrier.countDown()
                    }
                    val _ = drainBarrier.await(15, TimeUnit.SECONDS)

                    settleFramesAndGc()

                    val postTrimPss = samplePss()
                    val postTrimCache = sampleCacheResidency(host, activeRenderer)
                    val trimSample = TrimReclamationSample(
                        levelsDispatched = listOf(
                            "TRIM_MEMORY_UI_HIDDEN",
                            "TRIM_MEMORY_BACKGROUND",
                            "onLowMemory",
                        ),
                        beforePss = preTrimPss,
                        afterPss = postTrimPss,
                        beforeCache = preTrimCache,
                        afterCache = postTrimCache,
                    )
                    val trimEval = TeleportPssSoakEvaluator.evaluateTrimReclamation(
                        beforePss = preTrimPss,
                        afterPss = postTrimPss,
                        beforeCache = preTrimCache,
                        afterCache = postTrimCache,
                    )

                    val summary = TeleportPssSoakSummary(
                        backend = backend.key,
                        totalTeleports = TOTAL_TELEPORTS,
                        warmupTeleports = WARMUP_TELEPORTS,
                        ceilings = ceilings,
                        samples = samples,
                        plateau = plateauEval,
                        trimSample = trimSample,
                        trimEvaluation = trimEval,
                    )
                    writeSoakReport(
                        context = context,
                        fileName = "teleport_pss_soak_${backend.key}.json",
                        json = summary.toJson(),
                    )

                    assertTrue(
                        "PSS plateau check failed for ${backend.key}: ${plateauEval.failureReasons}",
                        plateauEval.passed,
                    )
                    assertTrue(
                        "Trim reclamation check failed for ${backend.key}: ${trimEval.failureReasons}",
                        trimEval.passed,
                    )
                } finally {
                    val teardownLatch = CountDownLatch(1)
                    val _ = runCatching {
                        scenario.onActivity {
                            try {
                                surfaceReadyCallbackRef.getAndSet(null)?.let { (holder, callback) ->
                                    holder.removeCallback(callback)
                                }
                                val _ = runCatching { activeRenderer.stop() }
                                val _ = runCatching { host.unregisterActiveRenderEngine(activeRenderer) }
                                val _ = runCatching { activeRenderer.destroy() }
                                if ((activeRenderer as? WorldRenderer)?.teardownAbandoned == true) {
                                    filamentTeardownAbandoned.set(true)
                                }
                            } finally {
                                teardownLatch.countDown()
                            }
                        }
                    }.onFailure {
                        teardownLatch.countDown()
                    }
                    val _ = teardownLatch.await(30, TimeUnit.SECONDS)
                    if (host.session.state.value != ConnectionState.DISCONNECTED) {
                        host.logout()
                        val _ = waitUntil(timeoutMs = 10_000L) {
                            host.session.state.value == ConnectionState.DISCONNECTED
                        }
                    }
                }
            } finally {
                val abandoned = filamentTeardownAbandoned.get()
                val _ = runBoundedCloseAction(
                    timeoutMs = 15_000L,
                    threadName = "teleport-soak-scenario-close-${backend.key}",
                    action = { scenario.close() },
                    onError = { err ->
                        Log.w(TAG, "[${backend.key}] error closing ActivityScenario", err)
                    },
                    onTimeout = {
                        val mainThread = android.os.Looper.getMainLooper().thread
                        Log.e(
                            TAG,
                            "[${backend.key}] ActivityScenario.close() timed out after 15000ms (abandoned=$abandoned mainState=${mainThread.state})",
                        )
                    },
                )
            }
        } finally {
            localGrid?.close()
        }
    }

    private fun exerciseNativeDecodeAndCompress(
        localGrid: AndroidLoopbackMockGrid?,
        regionIndex: Int,
    ): Int {
        val region = localGrid?.regions?.getOrNull(regionIndex) ?: return 0
        var count = 0
        for (texId in region.textureIds) {
            val j2kBytes = localGrid.textureBytesFor(texId)
            val decoded = NativeJ2kDecoder.decode(
                bytes = j2kBytes,
                discardLevels = 0,
                maxSourcePixels = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
            )
            assertNotNull("Expected NativeJ2kDecoder to decode region texture $texId", decoded)
            val img = decoded!!
            val astc = NativeTextureCompressor.compressMipChain(
                rgbaTopDown = img.data,
                width = img.width,
                height = img.height,
                format = TexturePixelFormat.ASTC_4X4,
                usage = TextureUsage.LINEAR_DATA,
            )
            assertNotNull("Expected ASTC mip chain from NativeTextureCompressor", astc)
            val etc2 = NativeTextureCompressor.compressMipChain(
                rgbaTopDown = img.data,
                width = img.width,
                height = img.height,
                format = TexturePixelFormat.ETC2_EAC_RGBA8,
                usage = TextureUsage.LINEAR_DATA,
            )
            assertNotNull("Expected ETC2 mip chain from NativeTextureCompressor", etc2)
            count++
        }
        return count
    }

    private fun samplePss(): PssMemorySample {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        val graphicsKb = info.getMemoryStat("summary.graphics")?.toIntOrNull() ?: 0
        return PssMemorySample(
            dalvikPssKb = info.dalvikPss,
            nativePssKb = info.nativePss,
            summaryGraphicsKb = graphicsKb,
            totalPssKb = info.totalPss,
        )
    }

    private fun sampleCacheResidency(
        host: ViewerHost,
        renderer: WorldRenderEngine?,
    ): CacheResidencySample {
        val stats = renderer?.stats
        return CacheResidencySample(
            sharedTexturePoolBytes = host.sharedRenderPool.texturePoolBytes,
            sharedGeometryPoolBytes = host.sharedRenderPool.geometryPoolBytes,
            gpuVramUsedMb = stats?.vramUsedMb ?: 0,
            drawnObjects = stats?.drawn ?: 0,
            texturesPending = stats?.texturesPending ?: 0,
            meshesPending = stats?.meshesPending ?: 0,
        )
    }

    private fun settleFramesAndGc() {
        Runtime.getRuntime().gc()
        System.runFinalization()
        Thread.sleep(350L)
        Runtime.getRuntime().gc()
        Thread.sleep(150L)
    }

    private fun waitUntil(timeoutMs: Long, pollIntervalMs: Long = 50L, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(pollIntervalMs)
        }
        return condition()
    }

    private fun writeSoakReport(context: Context, fileName: String, json: String) {
        Log.i(TAG, "REPORT $fileName:\n$json")
        val argsDir = InstrumentationRegistry.getArguments()
            .getString("additionalTestOutputDir")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
        val targetDir = argsDir
            ?: context.getExternalFilesDir("pss_soak")
            ?: File(context.filesDir, "pss_soak")
        val _ = targetDir.mkdirs()
        val outFile = File(targetDir, fileName)
        outFile.writeText(json, Charsets.UTF_8)
        Log.i(TAG, "Wrote PSS soak report to ${outFile.absolutePath}")
    }

    companion object {
        private const val TAG = "TeleportPssSoak"
        private const val ARG_MOCKGRID_LOGIN_URL = "linkpoint.mockgrid.loginUrl"
        private const val WARMUP_TELEPORTS = 2
        private const val MEASURED_TELEPORTS = 10
        private const val TOTAL_TELEPORTS = WARMUP_TELEPORTS + MEASURED_TELEPORTS
    }
}
