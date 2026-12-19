package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.worlds.LocalWorldSession
import app.linkpoint.core.worlds.PlanetParams
import app.linkpoint.core.worlds.Quatd
import app.linkpoint.core.worlds.Vec3d
import app.linkpoint.viewer.MemoryTrimTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI

class PlanetRendererOptimizationTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `writeAvatarTransform produces identity rotation and translation and clears stale entries`() {
        val m = FloatArray(16) { 99f }
        writeAvatarTransform(Vec3d(10.5, -2.25, 64.0), Quatd.IDENTITY, m)

        val expected = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            10.5f, -2.25f, 64.0f, 1f,
        )
        for (i in 0 until 16) {
            assertEquals("element $i", expected[i], m[i], 1e-6f)
        }
    }

    @Test
    fun `writeAvatarTransform matches column-major rotation for 90-degree yaw`() {
        val q = Quatd.fromAxisAngle(Vec3d.Y, PI / 2.0)
        val m = FloatArray(16)
        writeAvatarTransform(Vec3d(1.0, 2.0, 3.0), q, m)

        // +90 deg around +Y maps +X -> -Z, +Y -> +Y, +Z -> +X (column-major).
        assertEquals(0f, m[0], 1e-5f)
        assertEquals(0f, m[1], 1e-5f)
        assertEquals(-1f, m[2], 1e-5f)
        assertEquals(0f, m[3], 1e-5f)

        assertEquals(0f, m[4], 1e-5f)
        assertEquals(1f, m[5], 1e-5f)
        assertEquals(0f, m[6], 1e-5f)
        assertEquals(0f, m[7], 1e-5f)

        assertEquals(1f, m[8], 1e-5f)
        assertEquals(0f, m[9], 1e-5f)
        assertEquals(0f, m[10], 1e-5f)
        assertEquals(0f, m[11], 1e-5f)

        assertEquals(1f, m[12], 1e-5f)
        assertEquals(2f, m[13], 1e-5f)
        assertEquals(3f, m[14], 1e-5f)
        assertEquals(1f, m[15], 1e-5f)
    }

    @Test
    fun `PlanetMeshLoader generates off-thread and uploads on uploadDispatcher`() = runBlocking {
        val computeThreadName = AtomicReference<String?>()
        val uploadThreadName = AtomicReference<String?>()
        val computeExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "planet-compute-test") }
        val uploadExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "planet-upload-test") }
        val computeDispatcher = computeExecutor.asCoroutineDispatcher()
        val uploadDispatcher = uploadExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)

        try {
            val baseSession = LocalWorldSession(PlanetParams(seed = 42L), "Tester")
            val instrumentedSession = object : app.linkpoint.core.worlds.WorldSession by baseSession {
                override fun heightAt(direction: Vec3d): Double {
                    computeThreadName.compareAndSet(null, Thread.currentThread().name)
                    return baseSession.heightAt(direction)
                }
            }
            val uploaded = CompletableDeferred<GeneratedPlanetMeshes>()

            val job = PlanetMeshLoader.launchLoad(
                scope = scope,
                session = instrumentedSession,
                computeDispatcher = computeDispatcher,
                uploadDispatcher = uploadDispatcher,
                isDestroyed = { false },
                onReady = { meshes ->
                    uploadThreadName.set(Thread.currentThread().name)
                    val _ = uploaded.complete(meshes)
                },
            )

            val meshes = uploaded.await()
            job.join()

            assertTrue(
                "Expected compute thread prefix, got ${computeThreadName.get()}",
                computeThreadName.get()?.startsWith("planet-compute-test") == true,
            )
            assertTrue(
                "Expected upload thread prefix, got ${uploadThreadName.get()}",
                uploadThreadName.get()?.startsWith("planet-upload-test") == true,
            )
            assertEquals(
                6 * (PlanetMeshLoader.TERRAIN_RESOLUTION + 1) * (PlanetMeshLoader.TERRAIN_RESOLUTION + 1),
                meshes.terrain.vertexCount,
            )
            assertEquals(
                6 * (PlanetMeshLoader.SEA_RESOLUTION + 1) * (PlanetMeshLoader.SEA_RESOLUTION + 1),
                meshes.sea.vertexCount,
            )
        } finally {
            scope.cancel()
            computeDispatcher.close()
            uploadDispatcher.close()
            computeExecutor.shutdownNow()
            uploadExecutor.shutdownNow()
        }
    }

    @Test
    fun `PlanetMeshLoader skips upload when renderer is destroyed before completion`() = runBlocking {
        val destroyed = AtomicBoolean(false)
        val uploaded = AtomicBoolean(false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val baseSession = LocalWorldSession(PlanetParams(seed = 7L), "Tester")
            val session = object : app.linkpoint.core.worlds.WorldSession by baseSession {
                override fun heightAt(direction: Vec3d): Double {
                    destroyed.set(true)
                    return baseSession.heightAt(direction)
                }
            }

            val job = PlanetMeshLoader.launchLoad(
                scope = scope,
                session = session,
                computeDispatcher = Dispatchers.Default,
                uploadDispatcher = Dispatchers.Default,
                isDestroyed = { destroyed.get() },
                onReady = { uploaded.set(true) },
            )
            job.join()

            assertFalse("onReady must not run after renderer is destroyed", uploaded.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `PlanetRenderer pre-allocates avatarTransform and avoids per-frame allocations in doFrame`() {
        val source = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/PlanetRenderer.kt")
        assertTrue(
            "PlanetRenderer must pre-allocate avatarTransform = FloatArray(16)",
            source.contains("private val avatarTransform = FloatArray(16)"),
        )
        assertTrue(
            "PlanetRenderer must offload mesh generation to Dispatchers.Default",
            source.contains("Dispatchers.Default"),
        )

        val doFrameStart = source.indexOf("override fun doFrame(")
        val destroyStart = source.indexOf("fun destroy()", startIndex = doFrameStart)
        assertTrue(doFrameStart > 0 && destroyStart > doFrameStart)
        val doFrameBody = source.substring(doFrameStart, destroyStart)

        assertFalse("doFrame must not allocate FloatArray(16)", doFrameBody.contains("FloatArray(16)"))
        assertFalse("doFrame must not allocate listOf(...)", doFrameBody.contains("listOf("))
        assertFalse("doFrame must not allocate DynamicResolutionOptions", doFrameBody.contains("DynamicResolutionOptions("))
        assertTrue(
            "doFrame must gate rendering via WorldRenderOptimization.shouldRenderFrame",
            doFrameBody.contains("WorldRenderOptimization.shouldRenderFrame("),
        )
        assertNotNull(doFrameBody)
    }

    @Test
    fun `PlanetRenderer 30 FPS pacing skips intermediate 60Hz vsyncs under CONSTRAINED, Battery Saver, and THROTTLED`() {
        val frameStep60HzNs = 16_666_667L
        val cappedProfiles = listOf(
            PlanetRendererConfig.resolveRenderProfile(DeviceTier.CONSTRAINED),
            PlanetRendererConfig.resolveRenderProfile(DeviceTier.STANDARD, batterySaverEnabled = true),
            PlanetRendererConfig.resolveRenderProfile(DeviceTier.HIGH_END, thermalTier = ThermalHeadroomTier.THROTTLED),
        )

        for (profile in cappedProfiles) {
            assertTrue("Expected capTo30Fps=true for $profile", profile.capTo30Fps)
            var renderedFrames = 0
            var lastRenderedNs = 0L
            for (tick in 0 until 60) {
                val frameTimeNs = 1_000_000_000L + tick * frameStep60HzNs
                if (WorldRenderOptimization.shouldRenderFrame(
                        frameTimeNanos = frameTimeNs,
                        lastRenderedFrameNanos = lastRenderedNs,
                        batterySaverEnabled = profile.capTo30Fps,
                    )
                ) {
                    renderedFrames++
                    lastRenderedNs = frameTimeNs
                }
            }
            assertEquals("60 Hz display capped to 30 FPS must render 30 of 60 vsyncs", 30, renderedFrames)
        }

        val uncappedProfile = PlanetRendererConfig.resolveRenderProfile(DeviceTier.STANDARD)
        assertFalse(uncappedProfile.capTo30Fps)
        var uncappedRendered = 0
        var lastUncappedNs = 0L
        for (tick in 0 until 60) {
            val frameTimeNs = 1_000_000_000L + tick * frameStep60HzNs
            if (WorldRenderOptimization.shouldRenderFrame(
                    frameTimeNanos = frameTimeNs,
                    lastRenderedFrameNanos = lastUncappedNs,
                    batterySaverEnabled = uncappedProfile.capTo30Fps,
                )
            ) {
                uncappedRendered++
                lastUncappedNs = frameTimeNs
            }
        }
        assertEquals("Uncapped STANDARD profile renders all 60 vsyncs", 60, uncappedRendered)
    }

    @Test
    fun `RenderThreadTrimDispatcher drains trim when started or stopped and never runs after destroy`() {
        val pendingTrim = PendingTrimSignal()
        val posted = ArrayDeque<Runnable>()
        var started = true
        var destroyed = false
        val drainedTiers = mutableListOf<MemoryTrimTier>()

        val dispatcher = RenderThreadTrimDispatcher(
            pendingTrim = pendingTrim,
            postToMain = { posted.addLast(it) },
            removeFromMain = { posted.remove(it) },
            isStarted = { started },
            isDestroyed = { destroyed },
            onDrainStopped = {
                pendingTrim.consumeTier()?.let { drainedTiers += it }
            },
        )

        // While started, trim stays pending for doFrame rather than posting a stopped drain.
        dispatcher.requestTrim(MemoryTrimTier.MODERATE)
        assertTrue(pendingTrim.isPending)
        assertTrue("No stopped drain posted while started", posted.isEmpty())
        assertEquals(MemoryTrimTier.MODERATE, pendingTrim.consumeTier())

        // While stopped, trim posts a single coalesced drain runnable to the main thread.
        started = false
        dispatcher.requestTrim(MemoryTrimTier.NORMAL)
        dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)
        assertEquals("Coalesced to a single main-thread drain runnable", 1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(MemoryTrimTier.AGGRESSIVE), drainedTiers)

        // Pending trim requested just before stop() drains via onStopped().
        started = true
        dispatcher.requestTrim(MemoryTrimTier.NORMAL)
        started = false
        dispatcher.onStopped()
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(MemoryTrimTier.AGGRESSIVE, MemoryTrimTier.NORMAL), drainedTiers)

        // After cancel() / destroy(), queued or new trim requests must not execute.
        dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)
        assertEquals(1, posted.size)
        destroyed = true
        dispatcher.cancel()
        assertTrue("cancel() removes queued main-thread drain runnable", posted.isEmpty())
        dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)
        assertTrue("No drain scheduled after destroy()", posted.isEmpty())
        assertFalse(pendingTrim.isPending)
    }

    @Test
    fun `PlanetScreen uses lifecycle-scoped coroutine instead of raw Thread sleep for jump impulse`() {
        val source = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt")
        assertFalse("PlanetScreen must not spawn raw Thread { ... }", source.contains("Thread {"))
        assertFalse("PlanetScreen must not call Thread.sleep", source.contains("Thread.sleep"))
        assertTrue(
            "PlanetScreen must scope HoldPad tap impulses to rememberCoroutineScope",
            source.contains("rememberCoroutineScope()") && source.contains("tapPulseJob"),
        )
    }
}
