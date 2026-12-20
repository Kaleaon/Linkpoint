package app.linkpoint.viewer.world

import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.viewer.world.gles.GlesEglStatus
import app.linkpoint.viewer.world.gles.GlesEnvironmentPasses
import app.linkpoint.viewer.world.gles.GlesGeometryBuilder
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.runGlesMemoryTrim
import app.linkpoint.viewer.world.gles.runGlesStoppedTrimDrain
import app.linkpoint.viewer.world.shared.FramePacingTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behavioral unit tests covering the GLES `onLowMemory` / stopped-trim reclamation path:
 * - Synchronous `glFinish()` completion after stopped offscreen trim drain
 * - Context-loss and uninitialized-GL handling in stopped trim drain
 * - Full aggressive trim reclamation (textures, geometry caches, particle/weather/terrain staging,
 *   geometry scratch buffers, and bloom/shadow targets)
 * - Direct native staging buffer release in [GlesEnvironmentPasses], [GlesGeometryBuilder], and
 *   standalone [GlesTextureCache]
 */
class GlesLowMemoryTrimReclamationTest {

    @Test
    fun stoppedTrimDrainExecutesDrainThenSynchronousGlFinishOnOkStatus() {
        val events = mutableListOf<String>()
        runGlesStoppedTrimDrain(
            destroyed = false,
            isPending = true,
            glInitialized = true,
            consumePendingTier = { events += "consume" },
            makeCurrentOffscreenStatus = {
                events += "makeCurrentOffscreen"
                GlesEglStatus.OK
            },
            drainTrim = { events += "drainTrim" },
            finishGl = { events += "glFinish" },
            onContextLost = { events += "contextLost" },
        )
        assertEquals(
            listOf("makeCurrentOffscreen", "drainTrim", "glFinish"),
            events,
        )
    }

    @Test
    fun stoppedTrimDrainHandlesContextLostUninitializedDestroyedAndNotReady() {
        val contextLostEvents = mutableListOf<String>()
        runGlesStoppedTrimDrain(
            destroyed = false,
            isPending = true,
            glInitialized = true,
            consumePendingTier = { contextLostEvents += "consume" },
            makeCurrentOffscreenStatus = { GlesEglStatus.CONTEXT_LOST },
            drainTrim = { contextLostEvents += "drainTrim" },
            finishGl = { contextLostEvents += "glFinish" },
            onContextLost = { contextLostEvents += "contextLost" },
        )
        assertEquals(listOf("consume", "contextLost"), contextLostEvents)

        val uninitEvents = mutableListOf<String>()
        runGlesStoppedTrimDrain(
            destroyed = false,
            isPending = true,
            glInitialized = false,
            consumePendingTier = { uninitEvents += "consume" },
            makeCurrentOffscreenStatus = {
                uninitEvents += "makeCurrentOffscreen"
                GlesEglStatus.OK
            },
            drainTrim = { uninitEvents += "drainTrim" },
            finishGl = { uninitEvents += "glFinish" },
            onContextLost = { uninitEvents += "contextLost" },
        )
        assertEquals(listOf("consume"), uninitEvents)

        val notReadyEvents = mutableListOf<String>()
        runGlesStoppedTrimDrain(
            destroyed = false,
            isPending = true,
            glInitialized = true,
            consumePendingTier = { notReadyEvents += "consume" },
            makeCurrentOffscreenStatus = { GlesEglStatus.NOT_READY },
            drainTrim = { notReadyEvents += "drainTrim" },
            finishGl = { notReadyEvents += "glFinish" },
            onContextLost = { notReadyEvents += "contextLost" },
        )
        assertTrue("NOT_READY must leave trim pending without calling glFinish", notReadyEvents.isEmpty())

        val destroyedEvents = mutableListOf<String>()
        runGlesStoppedTrimDrain(
            destroyed = true,
            isPending = true,
            glInitialized = true,
            consumePendingTier = { destroyedEvents += "consume" },
            makeCurrentOffscreenStatus = {
                destroyedEvents += "makeCurrentOffscreen"
                GlesEglStatus.OK
            },
            drainTrim = { destroyedEvents += "drainTrim" },
            finishGl = { destroyedEvents += "glFinish" },
            onContextLost = { destroyedEvents += "contextLost" },
        )
        assertTrue("Destroyed renderer must ignore stopped trim drain", destroyedEvents.isEmpty())
    }

    @Test
    fun aggressiveStoppedMemoryTrimReclaimsAllGlesCachesStagingAndOffscreenTargets() {
        val events = mutableListOf<String>()
        var observedTier: MemoryTrimTier? = null
        var observedProtectActiveFrame: Boolean? = null
        var observedAggressiveGeometry: Boolean? = null

        runGlesMemoryTrim(
            tier = MemoryTrimTier.AGGRESSIVE,
            protectActiveFrame = false,
            trimTextures = { tier, protect ->
                observedTier = tier
                observedProtectActiveFrame = protect
                events += "trimTextures"
            },
            clearLegacyBumpLuminanceCache = { events += "clearLegacyBump" },
            trimAndSweepGeometry = { aggressive ->
                observedAggressiveGeometry = aggressive
                events += "trimAndSweepGeometry"
            },
            releaseParticleBuffers = { events += "releaseParticleBuffers" },
            releaseWeatherBuffers = { events += "releaseWeatherBuffers" },
            releaseTerrainStagingBuffers = { events += "releaseTerrainStagingBuffers" },
            releaseGeometryScratchBuffers = { events += "releaseGeometryScratchBuffers" },
            clearSculptFaceCache = { events += "clearSculptFaceCache" },
            releasePostTargets = { events += "releasePostTargets" },
            releaseShadowTargets = { events += "releaseShadowTargets" },
            refreshGpuMemoryStats = { events += "refreshGpuMemoryStats" },
        )

        assertEquals(MemoryTrimTier.AGGRESSIVE, observedTier)
        assertEquals(false, observedProtectActiveFrame)
        assertEquals(true, observedAggressiveGeometry)
        assertEquals(
            listOf(
                "trimTextures",
                "clearLegacyBump",
                "trimAndSweepGeometry",
                "releaseParticleBuffers",
                "releaseWeatherBuffers",
                "releaseTerrainStagingBuffers",
                "releaseGeometryScratchBuffers",
                "clearSculptFaceCache",
                "releasePostTargets",
                "releaseShadowTargets",
                "refreshGpuMemoryStats",
            ),
            events,
        )
    }

    @Test
    fun normalForegroundMemoryTrimReclaimsStagingBuffersWithoutDroppingOffscreenTargets() {
        val events = mutableListOf<String>()
        var observedProtectActiveFrame: Boolean? = null
        var observedAggressiveGeometry: Boolean? = null

        runGlesMemoryTrim(
            tier = MemoryTrimTier.NORMAL,
            protectActiveFrame = true,
            trimTextures = { _, protect ->
                observedProtectActiveFrame = protect
                events += "trimTextures"
            },
            clearLegacyBumpLuminanceCache = { events += "clearLegacyBump" },
            trimAndSweepGeometry = { aggressive ->
                observedAggressiveGeometry = aggressive
                events += "trimAndSweepGeometry"
            },
            releaseParticleBuffers = { events += "releaseParticleBuffers" },
            releaseWeatherBuffers = { events += "releaseWeatherBuffers" },
            releaseTerrainStagingBuffers = { events += "releaseTerrainStagingBuffers" },
            releaseGeometryScratchBuffers = { events += "releaseGeometryScratchBuffers" },
            clearSculptFaceCache = { events += "clearSculptFaceCache" },
            releasePostTargets = { events += "releasePostTargets" },
            releaseShadowTargets = { events += "releaseShadowTargets" },
            refreshGpuMemoryStats = { events += "refreshGpuMemoryStats" },
        )

        assertEquals(true, observedProtectActiveFrame)
        assertEquals(false, observedAggressiveGeometry)
        assertTrue("Expected terrain staging release on NORMAL trim", "releaseTerrainStagingBuffers" in events)
        assertTrue("Expected geometry scratch release on NORMAL trim", "releaseGeometryScratchBuffers" in events)
        assertTrue("Expected GPU memory stats refresh on NORMAL trim", "refreshGpuMemoryStats" in events)
        assertFalse("NORMAL trim should keep offscreen post targets", "releasePostTargets" in events)
        assertFalse("NORMAL trim should keep shadow targets", "releaseShadowTargets" in events)
        assertFalse("NORMAL trim should keep sculpt face cache", "clearSculptFaceCache" in events)
    }

    @Test
    fun recordGpuMemoryUpdatesTrackedVramAfterTrimWithoutMutatingFrameSamples() {
        val telemetry = FramePacingTelemetry()
        telemetry.recordRenderLoopFrame(
            frameDurationNanos = 16_000_000L,
            deadlineMissed = false,
            syncNanos = 1_000_000L,
            avatarSkinNanos = 500_000L,
            uiNanos = 500_000L,
            swapNanos = 2_000_000L,
            drawCalls = 42,
            triangleCount = 12_000,
            textureBytes = 4L * 1024L * 1024L,
            geometryBytes = 2L * 1024L * 1024L,
            shadowBufferBytes = 16L * 1024L * 1024L,
        )
        val before = telemetry.snapshot(nowNanos = 100_000_000L)
        assertEquals(1, before.sampleCount)
        assertEquals(22, before.trackedGpuMemoryMb)
        assertEquals(4, before.textureMemoryMb)
        assertEquals(2, before.geometryMemoryMb)
        assertEquals(16, before.shadowBufferMemoryMb)

        // Simulate stopped aggressive trim evicting textures, geometry, and shadow/post targets.
        telemetry.recordGpuMemory(
            textureBytes = 0L,
            geometryBytes = 0L,
            shadowBufferBytes = 0L,
        )
        val after = telemetry.snapshot(nowNanos = 200_000_000L)
        assertEquals(1, after.sampleCount)
        assertEquals(0, after.trackedGpuMemoryMb)
        assertEquals(0, after.textureMemoryMb)
        assertEquals(0, after.geometryMemoryMb)
        assertEquals(0, after.shadowBufferMemoryMb)
    }

    @Test
    fun releaseTerrainStagingAndGeometryScratchBuffersAreIdempotentAndClearRetainedBytes() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = HttpResponse(404, ByteArray(0))

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = HttpResponse(404, ByteArray(0))
                },
                scope = scope,
                capability = { null },
            )
            val cache = GlesTextureCache(fetcher = fetcher, isEs3 = true, sharedPool = null)
            val envPasses = GlesEnvironmentPasses(textures = cache, isEs3 = true)

            envPasses.releaseTerrainStagingBuffers()
            assertEquals(0L, envPasses.terrainStagingPoolPooledBytes)

            GlesGeometryBuilder.releaseScratchBuffers()
            assertEquals(0L, GlesGeometryBuilder.scratchPoolPooledBytes)

            Geometry.releaseScratchBuffers()
            assertEquals(0L, Geometry.scratchPoolPooledBytes)

            cache.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
            assertEquals(0L, cache.localUploadPoolPooledBytes)
        } finally {
            scope.cancel()
        }
    }
}
