package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.scene.CategoryBeacon
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.world.gles.GlesEnvironmentPasses
import app.linkpoint.viewer.world.gles.GlesParticleBatchPacker
import app.linkpoint.viewer.world.gles.GlesProgram
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.resolveGlesEffectBufferCapacities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Behavioral unit tests for tier-scaled lazy particle, beacon, and weather effect buffers across
 * Filament and OpenGL ES, including trim release, runtime tier reclassification, and context loss.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class EffectBufferTierScalingAndTrimTest {

    @Test
    fun `Filament particle and weather limits drop peak constrained memory by at least 75 percent while preserving HIGH_END`() {
        val constrainedParticles = resolveFilamentParticleBufferLimits(DeviceTier.CONSTRAINED)
        val standardParticles = resolveFilamentParticleBufferLimits(DeviceTier.STANDARD)
        val highEndParticles = resolveFilamentParticleBufferLimits(DeviceTier.HIGH_END)

        assertEquals(DeviceTierDefaults.CONSTRAINED.maxParticles, constrainedParticles.batchCapacity)
        assertEquals(256, constrainedParticles.batchCapacity)
        assertEquals(4, constrainedParticles.maxBatches)
        assertTrue(
            "Constrained per-batch capacity must not exceed global particle ceiling",
            constrainedParticles.batchCapacity <= DeviceTierDefaults.CONSTRAINED.maxParticles,
        )

        assertEquals(512, standardParticles.batchCapacity)
        assertEquals(8, standardParticles.maxBatches)

        assertEquals(512, highEndParticles.batchCapacity)
        assertEquals(12, highEndParticles.maxBatches)
        assertEquals(2_826_240, highEndParticles.estimatedPeakBytes)

        val constrainedWeatherDrops = WeatherRenderer.resolveCapacityForTier(DeviceTier.CONSTRAINED)
        val standardWeatherDrops = WeatherRenderer.resolveCapacityForTier(DeviceTier.STANDARD)
        val highEndWeatherDrops = WeatherRenderer.resolveCapacityForTier(DeviceTier.HIGH_END)

        assertEquals(256, constrainedWeatherDrops)
        assertEquals(640, standardWeatherDrops)
        assertEquals(1024, highEndWeatherDrops)

        val constrainedWeatherBytes = WeatherRenderer.estimatedGpuBytes(constrainedWeatherDrops)
        val highEndWeatherBytes = WeatherRenderer.estimatedGpuBytes(highEndWeatherDrops)
        assertEquals(31_744, constrainedWeatherBytes)
        assertEquals(126_976, highEndWeatherBytes)

        val constrainedTotal = constrainedParticles.estimatedPeakBytes + constrainedWeatherBytes
        val highEndTotal = highEndParticles.estimatedPeakBytes + highEndWeatherBytes
        val reductionFraction = 1.0 - (constrainedTotal.toDouble() / highEndTotal.toDouble())
        assertTrue(
            "Expected >= 75% Filament effect buffer reduction on CONSTRAINED, got ${reductionFraction * 100.0}%",
            reductionFraction >= 0.75,
        )

        // Active drop count clamping honors tier capacity.
        assertEquals(0, WeatherRenderer.resolveActiveDropCount(-1, constrainedWeatherDrops))
        assertEquals(128, WeatherRenderer.resolveActiveDropCount(128, constrainedWeatherDrops))
        assertEquals(256, WeatherRenderer.resolveActiveDropCount(1024, constrainedWeatherDrops))
        assertEquals(1024, WeatherRenderer.resolveActiveDropCount(2048, highEndWeatherDrops))
    }

    @Test
    fun `GLES effect capacities scale by DeviceTier, stay within 16-bit indices, and drop constrained memory by at least 75 percent`() {
        val constrained = resolveGlesEffectBufferCapacities(DeviceTier.CONSTRAINED)
        val standard = resolveGlesEffectBufferCapacities(DeviceTier.STANDARD)
        val highEnd = resolveGlesEffectBufferCapacities(DeviceTier.HIGH_END)

        assertEquals(256, constrained.maxParticles)
        assertEquals(RenderTierPolicy.CONSTRAINED.maxCategoryBeacons + 1, constrained.maxBeacons)
        assertEquals(17, constrained.maxBeacons)
        assertEquals(256, constrained.maxWeatherDrops)
        assertEquals(273, constrained.maxParticleAndBeaconQuads)
        assertEquals(48_048, constrained.particleDirectBytes)
        assertEquals(48_048, constrained.particleVboBytes)
        assertEquals(3_276, constrained.particleIboBytes)
        assertEquals(28_672, constrained.weatherVboBytes)
        assertEquals(3_072, constrained.weatherIboBytes)
        assertEquals(131_116, constrained.totalPeakBytes)

        assertEquals(1024, standard.maxParticles)
        assertEquals(65, standard.maxBeacons)
        assertEquals(640, standard.maxWeatherDrops)

        assertEquals(1536, highEnd.maxParticles)
        assertEquals(65, highEnd.maxBeacons)
        assertEquals(1024, highEnd.maxWeatherDrops)
        assertEquals(709_740, highEnd.totalPeakBytes)

        for (caps in listOf(constrained, standard, highEnd)) {
            assertTrue(
                caps.maxParticleAndBeaconQuads * GlesParticleBatchPacker.VERTICES_PER_QUAD <=
                    GlesParticleBatchPacker.MAX_UNSIGNED_SHORT_VERTICES,
            )
            assertTrue(
                caps.maxWeatherDrops * GlesParticleBatchPacker.VERTICES_PER_QUAD <=
                    GlesParticleBatchPacker.MAX_UNSIGNED_SHORT_VERTICES,
            )
        }

        val reductionFraction = 1.0 - (constrained.totalPeakBytes.toDouble() / highEnd.totalPeakBytes.toDouble())
        assertTrue(
            "Expected >= 75% GLES effect buffer reduction on CONSTRAINED, got ${reductionFraction * 100.0}%",
            reductionFraction >= 0.75,
        )
    }

    @Test
    fun `GlesParticleBatchPacker clamps constrained particle and beacon workloads within 16-bit index budget`() {
        val caps = resolveGlesEffectBufferCapacities(DeviceTier.CONSTRAINED)
        val packer = GlesParticleBatchPacker(
            maxParticles = caps.maxParticles,
            maxBeacons = caps.maxBeacons,
        )
        assertEquals(273, packer.maxQuads)
        assertEquals(48_048, packer.vertexBufferCapacityBytes)
        assertEquals(3_276, packer.indexBufferCapacityBytes)

        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())
        val excessSprites = List(400) { i ->
            ParticleSprite(
                x = i.toFloat(),
                y = 2f,
                z = 3f,
                sizeX = 1f,
                sizeY = 1f,
                r = 1f,
                g = 1f,
                b = 1f,
                a = 1f,
            )
        }
        val excessBeacons = List(32) { i ->
            CategoryBeacon(
                localId = i.toLong() + 1L,
                category = BeaconCategory.SCRIPTED,
                position = Vec3(i.toFloat(), 5f, 10f),
                distanceSq = 100f,
            )
        }

        val totalQuads = packer.packFrame(
            outBuffer = buffer,
            particleBatches = mapOf((UUID(0L, 1L) to false) to excessSprites),
            beacon = WorldBeacon(label = "Goal", position = Vec3(0f, 0f, 0f)),
            categoryBeacons = excessBeacons,
            rx = 1f,
            ry = 0f,
            rz = 0f,
            ux = 0f,
            uy = 0f,
            uz = 1f,
        )

        assertEquals(256 + 17, totalQuads)
        assertEquals(1, packer.particleBatchCount)
        assertEquals(256, packer.batchQuadCount(0))
        assertEquals(256, packer.beaconFirstQuad)
        assertEquals(17, packer.beaconQuadCount)
        assertEquals(packer.vertexBufferCapacityBytes, buffer.remaining())
    }

    @Test
    fun `GlesEnvironmentPasses allocates zero effect buffers at startup and stays idle when nothing draws`() {
        withGlesEnvironmentPasses(DeviceTier.CONSTRAINED) { env ->
            assertEquals(256, env.particleCapacity)
            assertEquals(17, env.beaconCapacity)
            assertEquals(256, env.weatherCapacity)
            assertFalse("Particle buffers must not be eagerly allocated", env.isParticleBuffersAllocated)
            assertFalse("Weather buffers must not be eagerly allocated", env.isWeatherBuffersAllocated)
            assertNull(getObjectField(env, "particleData"))
            assertNull(getObjectField(env, "particlePacker"))
            assertEquals(0, getIntField(env, "particleVbo"))
            assertEquals(0, getIntField(env, "particleIbo"))
            assertEquals(0, getIntField(env, "weatherVbo"))
            assertEquals(0, getIntField(env, "weatherIbo"))

            val dummyProgram = GlesProgram(
                id = GlesShaderProgramId.PARTICLE,
                handle = 1,
                glslVersionLabel = "glsl_300_es",
                maxBones = GlesShaderCatalog.MAX_GPU_BONES_ES3,
            )
            // Idle particle/beacon draw allocates nothing.
            env.drawParticlesAndBeacon(
                program = dummyProgram,
                viewProj = FloatArray(16),
                particleBatches = emptyMap(),
                beacon = null,
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
            )
            assertFalse(env.isParticleBuffersAllocated)

            // Idle weather draw (no visible precipitation) allocates nothing.
            env.drawWeatherPrecip(
                program = dummyProgram,
                viewProj = FloatArray(16),
                frame = WeatherFrame.CLEAR,
                cameraPos = floatArrayOf(0f, 0f, 0f),
                timeSeconds = 1f,
            )
            assertFalse(env.isWeatherBuffersAllocated)
        }
    }

    @Test
    fun `GlesEnvironmentPasses releaseParticleBuffers and releaseWeatherBuffers free handles and direct memory idempotently`() {
        withGlesEnvironmentPasses(DeviceTier.HIGH_END) { env ->
            seedAllocatedEffectBuffers(env, DeviceTier.HIGH_END)
            assertTrue(env.isParticleBuffersAllocated)
            assertTrue(env.isWeatherBuffersAllocated)
            assertNotNull(getObjectField(env, "particleData"))
            assertNotNull(getObjectField(env, "particlePacker"))

            env.releaseParticleBuffers()
            assertFalse(env.isParticleBuffersAllocated)
            assertNull(getObjectField(env, "particleData"))
            assertNull(getObjectField(env, "particlePacker"))
            assertEquals(0, getIntField(env, "particleVbo"))
            assertEquals(0, getIntField(env, "particleIbo"))
            assertTrue("Releasing particle buffers must not touch weather buffers", env.isWeatherBuffersAllocated)

            env.releaseWeatherBuffers()
            assertFalse(env.isWeatherBuffersAllocated)
            assertEquals(0, getIntField(env, "weatherVbo"))
            assertEquals(0, getIntField(env, "weatherIbo"))

            // Idempotent repeat calls when already unallocated.
            env.releaseParticleBuffers()
            env.releaseWeatherBuffers()
            assertFalse(env.isParticleBuffersAllocated)
            assertFalse(env.isWeatherBuffersAllocated)
        }
    }

    @Test
    fun `GlesEnvironmentPasses updateDeviceTier releases oversized buffers and applies new tier capacities`() {
        withGlesEnvironmentPasses(DeviceTier.HIGH_END) { env ->
            assertEquals(1536, env.particleCapacity)
            assertEquals(65, env.beaconCapacity)
            assertEquals(1024, env.weatherCapacity)

            seedAllocatedEffectBuffers(env, DeviceTier.HIGH_END)
            assertTrue(env.isParticleBuffersAllocated)
            assertTrue(env.isWeatherBuffersAllocated)

            env.updateDeviceTier(DeviceTier.CONSTRAINED)

            assertFalse("Tier downgrade must release resident particle buffers", env.isParticleBuffersAllocated)
            assertFalse("Tier downgrade must release resident weather buffers", env.isWeatherBuffersAllocated)
            assertEquals(256, env.particleCapacity)
            assertEquals(17, env.beaconCapacity)
            assertEquals(256, env.weatherCapacity)
        }
    }

    @Test
    fun `GlesEnvironmentPasses handleContextLost clears particle and weather handles without issuing GL deletes`() {
        withGlesEnvironmentPasses(DeviceTier.STANDARD) { env ->
            seedAllocatedEffectBuffers(env, DeviceTier.STANDARD)
            assertTrue(env.isParticleBuffersAllocated)
            assertTrue(env.isWeatherBuffersAllocated)

            env.handleContextLost()

            assertFalse(env.isParticleBuffersAllocated)
            assertFalse(env.isWeatherBuffersAllocated)
            assertEquals(0, getIntField(env, "particleVbo"))
            assertEquals(0, getIntField(env, "particleIbo"))
            assertEquals(0, getIntField(env, "weatherVbo"))
            assertEquals(0, getIntField(env, "weatherIbo"))
            assertNull(getObjectField(env, "particleData"))
            assertNull(getObjectField(env, "particlePacker"))
        }
    }

    private fun seedAllocatedEffectBuffers(
        env: GlesEnvironmentPasses,
        tier: DeviceTier,
    ) {
        val caps = resolveGlesEffectBufferCapacities(tier)
        val packer = GlesParticleBatchPacker(maxParticles = caps.maxParticles, maxBeacons = caps.maxBeacons)
        val data = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())
        setObjectField(env, "particlePacker", packer)
        setObjectField(env, "particleData", data)
        setIntField(env, "particleVbo", 101)
        setIntField(env, "particleIbo", 102)
        setIntField(env, "weatherVbo", 201)
        setIntField(env, "weatherIbo", 202)
    }

    private fun withGlesEnvironmentPasses(
        deviceTier: DeviceTier,
        block: (GlesEnvironmentPasses) -> Unit,
    ) {
        val stubHttp = object : Http {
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
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fetcher = TextureFetcher(stubHttp, scope, { null })
        val cache = GlesTextureCache(fetcher = fetcher, isEs3 = true, deviceTier = deviceTier)
        try {
            block(GlesEnvironmentPasses(cache, isEs3 = true, deviceTier = deviceTier))
        } finally {
            cache.destroy()
            scope.cancel()
        }
    }

    private fun setIntField(
        target: Any,
        name: String,
        value: Int,
    ) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.setInt(target, value)
    }

    private fun getIntField(
        target: Any,
        name: String,
    ): Int {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.getInt(target)
    }

    private fun setObjectField(
        target: Any,
        name: String,
        value: Any?,
    ) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.set(target, value)
    }

    private fun getObjectField(
        target: Any,
        name: String,
    ): Any? {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target)
    }
}
