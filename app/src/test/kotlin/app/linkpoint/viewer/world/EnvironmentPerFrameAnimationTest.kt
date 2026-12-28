package app.linkpoint.viewer.world

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.WaterFog
import app.linkpoint.core.env.WaterTransitionEvaluator
import app.linkpoint.core.scene.RefractionMode
import app.linkpoint.core.scene.WaterPrimRefraction
import app.linkpoint.core.scene.WaterPrimWind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-Kotlin behavioral unit tests for the split between 1 Hz environment sync
 * and per-frame animation ([EnvironmentFrameAnimationState], [WaterFrameAnimationState],
 * and [WaterFogStateCache]).
 */
class EnvironmentPerFrameAnimationTest {

    @Test
    fun `environment updateFrame safely no-ops before first EnvSample arrives`() {
        val state = EnvironmentFrameAnimationState()
        var cloudUpdates = 0
        var starUpdates = 0
        var waterUpdates = 0
        var fogChanges = 0

        val refogNeeded = state.stepFrame(
            waterHeight = 20f,
            cameraZ = 15f,
            timeSeconds = 0.016f,
            cloudInScene = true,
            starInScene = true,
            onUpdateCloudScroll = { _, _, _ -> cloudUpdates++ },
            onUpdateStars = { _, _ -> starUpdates++ },
            onUpdateWater = { _, _ -> waterUpdates++ },
            onFogChanged = { _, _ -> fogChanges++ },
        )

        assertFalse("must not trigger refog before first EnvSample", refogNeeded)
        assertFalse(state.hasSample)
        assertEquals(0, cloudUpdates)
        assertEquals(0, starUpdates)
        assertEquals(0, waterUpdates)
        assertEquals(0, fogChanges)
    }

    @Test
    fun `cloud scroll advances continuously across per-frame ticks and 1 Hz syncs without double-stepping`() {
        val state = EnvironmentFrameAnimationState()
        val scrollRate = doubleArrayOf(2.5, -1.2)
        val basePosDensity = doubleArrayOf(0.4, 0.6, 0.85)
        var lastX = 0f
        var lastY = 0f
        var lastZ = 0f
        var cloudWrites = 0

        // Initial 1 Hz sync at t = 10.0s.
        state.recordSync(
            cloudScrollRate = scrollRate,
            cloudPosDensity1 = basePosDensity,
            waterFogDensity = 2.0,
            waterFogMod = 0.25,
            waterHeight = 20f,
            eyeUnderwater = false,
            timeSeconds = 10.0f,
            onUpdateCloudScroll = { x, y, z ->
                lastX = x
                lastY = y
                lastZ = z
                cloudWrites++
            },
        )
        assertEquals(1, cloudWrites)
        assertEquals(0.4f, lastX, 1e-5f)
        assertEquals(0.6f, lastY, 1e-5f)
        assertEquals(0.85f, lastZ, 1e-5f)

        // Same-frame per-frame tick at t = 10.0s must not double-advance delta.
        val sameFrameRefog = state.stepFrame(
            waterHeight = 20f,
            cameraZ = 25f,
            timeSeconds = 10.0f,
            cloudInScene = true,
            starInScene = false,
            onUpdateCloudScroll = { x, y, z ->
                lastX = x
                lastY = y
                lastZ = z
                cloudWrites++
            },
            onUpdateStars = { _, _ -> },
            onUpdateWater = { _, _ -> },
            onFogChanged = { _, _ -> },
        )
        assertFalse(sameFrameRefog)
        assertEquals(0.0, state.cloudScrollDelta[0], 1e-9)
        assertEquals(0.0, state.cloudScrollDelta[1], 1e-9)

        // Advance 60 frames at 60 FPS (total 1.0s) and compare against Env.accumulateCloudScroll.
        var expectedDelta = doubleArrayOf(0.0, 0.0)
        var t = 10.0f
        repeat(60) {
            val nextT = t + (1f / 60f)
            val dt = (nextT - t).toDouble()
            expectedDelta = Env.accumulateCloudScroll(expectedDelta, scrollRate, dt)
            t = nextT
            val refog = state.stepFrame(
                waterHeight = 20f,
                cameraZ = 25f,
                timeSeconds = t,
                cloudInScene = true,
                starInScene = false,
                onUpdateCloudScroll = { x, y, z ->
                    lastX = x
                    lastY = y
                    lastZ = z
                    cloudWrites++
                },
                onUpdateStars = { _, _ -> },
                onUpdateWater = { _, _ -> },
                onFogChanged = { _, _ -> },
            )
            assertFalse(refog)
        }

        assertEquals(expectedDelta[0], state.cloudScrollDelta[0], 1e-6)
        assertEquals(expectedDelta[1], state.cloudScrollDelta[1], 1e-6)
        assertEquals((basePosDensity[0] - expectedDelta[0]).toFloat(), lastX, 1e-5f)
        assertEquals((basePosDensity[1] + expectedDelta[1]).toFloat(), lastY, 1e-5f)
        assertEquals(0.85f, lastZ, 1e-5f)

        // When cloudInScene is false, uCloudPosDensity1 must NOT be written.
        val writesBeforeHide = cloudWrites
        val refogHidden = state.stepFrame(
            waterHeight = 20f,
            cameraZ = 25f,
            timeSeconds = t + 0.016f,
            cloudInScene = false,
            starInScene = false,
            onUpdateCloudScroll = { _, _, _ -> cloudWrites++ },
            onUpdateStars = { _, _ -> },
            onUpdateWater = { _, _ -> },
            onFogChanged = { _, _ -> },
        )
        assertFalse(refogHidden)
        assertEquals("cloud uniform write must be skipped when cloudInScene is false", writesBeforeHide, cloudWrites)

        // Zero scroll rate on next 1 Hz sync resets cloudScrollDelta just like Env.accumulateCloudScroll.
        state.recordSync(
            cloudScrollRate = doubleArrayOf(0.0, 0.0),
            cloudPosDensity1 = basePosDensity,
            waterFogDensity = 2.0,
            waterFogMod = 0.25,
            waterHeight = 20f,
            eyeUnderwater = false,
            timeSeconds = t + 0.032f,
            onUpdateCloudScroll = { _, _, _ -> },
        )
        assertEquals(0.0, state.cloudScrollDelta[0], 1e-9)
        assertEquals(0.0, state.cloudScrollDelta[1], 1e-9)
    }

    @Test
    fun `stars update uStarTime and uStarAngle every frame only when starInScene is true`() {
        val state = EnvironmentFrameAnimationState()
        state.recordSync(
            cloudScrollRate = doubleArrayOf(0.0, 0.0),
            cloudPosDensity1 = doubleArrayOf(0.0, 0.0, 1.0),
            waterFogDensity = 2.0,
            waterFogMod = 0.25,
            waterHeight = 20f,
            eyeUnderwater = false,
            timeSeconds = 5.0f,
            onUpdateCloudScroll = { _, _, _ -> },
        )

        val starTimes = ArrayList<Float>()
        val starAngles = ArrayList<Float>()

        // Frame 1: starInScene == false -> no star uniform writes.
        val r1 = state.stepFrame(
            waterHeight = 20f,
            cameraZ = 25f,
            timeSeconds = 5.016f,
            cloudInScene = false,
            starInScene = false,
            onUpdateCloudScroll = { _, _, _ -> },
            onUpdateStars = { t, a ->
                starTimes.add(t)
                starAngles.add(a)
            },
            onUpdateWater = { _, _ -> },
            onFogChanged = { _, _ -> },
        )
        assertFalse(r1)
        assertTrue("stars must not update when starInScene is false", starTimes.isEmpty())

        // Frames 2..4: starInScene == true -> uStarTime and uStarAngle advance every frame.
        val timestamps = floatArrayOf(5.032f, 5.048f, 5.064f)
        for (ts in timestamps) {
            val r = state.stepFrame(
                waterHeight = 20f,
                cameraZ = 25f,
                timeSeconds = ts,
                cloudInScene = false,
                starInScene = true,
                onUpdateCloudScroll = { _, _, _ -> },
                onUpdateStars = { t, a ->
                    starTimes.add(t)
                    starAngles.add(a)
                },
                onUpdateWater = { _, _ -> },
                onFogChanged = { _, _ -> },
            )
            assertFalse(r)
        }

        assertEquals(3, starTimes.size)
        for (i in timestamps.indices) {
            assertEquals(timestamps[i], starTimes[i], 1e-6f)
            assertEquals(timestamps[i] * 0.01f, starAngles[i], 1e-6f)
        }
    }

    @Test
    fun `water driver per-frame tick updates time, refraction on plane crossing, and swaps material immediately`() {
        val waterState = WaterFrameAnimationState()
        var waterUniformCalls = 0
        var refractionCalls = 0
        val swaps = ArrayList<Boolean>()
        var lastTime = 0f
        var lastOffset = 0f
        var lastEta = 0f
        var lastDisp = 0f
        var lastDepth = 0f

        // Before first sync: safe no-op.
        waterState.applyFrame(
            cameraZ = 18f,
            timeSeconds = 0.5f,
            waterHeight = 20f,
            wantUnderwater = true,
            onWaterUniforms = { _ -> waterUniformCalls++ },
            onRefractionChanged = { _, _, _, _ -> refractionCalls++ },
            onSwapMaterial = { swaps.add(it) },
        )
        assertEquals(0, waterUniformCalls)
        assertEquals(0, refractionCalls)
        assertTrue(swaps.isEmpty())

        // Initial 1 Hz sync above water with IOR refraction mode.
        waterState.recordSync(
            waterHeight = 20f,
            refractionAbove = 0.05f,
            refractionBelow = 0.25f,
            refractionMode = RefractionMode.IOR,
            refractionDepth = 3.5f,
            dispersion = 0.4f,
            eyeBelowWater = false,
            underwaterApplied = false,
        )

        // Frame 1: still above water, camera moved -> uTime updates, no refraction change, no swap.
        waterState.applyFrame(
            cameraZ = 22f,
            timeSeconds = 1.016f,
            waterHeight = 20f,
            wantUnderwater = false,
            onWaterUniforms = { t ->
                lastTime = t
                waterUniformCalls++
            },
            onRefractionChanged = { _, _, _, _ -> refractionCalls++ },
            onSwapMaterial = { swaps.add(it) },
        )
        assertEquals(1, waterUniformCalls)
        assertEquals(1.016f, lastTime, 1e-6f)
        assertEquals("refraction must not rewrite when staying above water", 0, refractionCalls)
        assertTrue("material must not swap when staying above water", swaps.isEmpty())

        // Frame 2: dive below waterHeight -> immediate refraction update + underwater material swap.
        waterState.applyFrame(
            cameraZ = 19.5f,
            timeSeconds = 1.032f,
            waterHeight = 20f,
            wantUnderwater = true,
            onWaterUniforms = { t ->
                lastTime = t
                waterUniformCalls++
            },
            onRefractionChanged = { offset, eta, disp, depth ->
                lastOffset = offset
                lastEta = eta
                lastDisp = disp
                lastDepth = depth
                refractionCalls++
            },
            onSwapMaterial = { swaps.add(it) },
        )
        val expectedBelow = WaterPrimRefraction.resolve(0.05f, 0.25f, RefractionMode.IOR, 3.5f, 0.4f, eyeBelowWater = true)
        assertEquals(2, waterUniformCalls)
        assertEquals(1, refractionCalls)
        assertEquals(expectedBelow.offsetScale, lastOffset, 1e-6f)
        assertEquals(expectedBelow.eta ?: 0f, lastEta, 1e-6f)
        assertEquals(expectedBelow.dispersion, lastDisp, 1e-6f)
        assertEquals(expectedBelow.depthMeters, lastDepth, 1e-6f)
        assertEquals(listOf(true), swaps)
        assertTrue(waterState.underwaterApplied)

        // Frame 3: stay below water -> uTime advances, no redundant swap or refraction write.
        waterState.applyFrame(
            cameraZ = 18.0f,
            timeSeconds = 1.048f,
            waterHeight = 20f,
            wantUnderwater = true,
            onWaterUniforms = { t ->
                lastTime = t
                waterUniformCalls++
            },
            onRefractionChanged = { _, _, _, _ -> refractionCalls++ },
            onSwapMaterial = { swaps.add(it) },
        )
        assertEquals(3, waterUniformCalls)
        assertEquals(1.048f, lastTime, 1e-6f)
        assertEquals(1, refractionCalls)
        assertEquals(listOf(true), swaps)

        // Frame 4: surface above waterHeight -> immediate refraction flip + swap back to waterMi.
        waterState.applyFrame(
            cameraZ = 20.5f,
            timeSeconds = 1.064f,
            waterHeight = 20f,
            wantUnderwater = false,
            onWaterUniforms = { _ -> waterUniformCalls++ },
            onRefractionChanged = { offset, eta, disp, depth ->
                lastOffset = offset
                lastEta = eta
                lastDisp = disp
                lastDepth = depth
                refractionCalls++
            },
            onSwapMaterial = { swaps.add(it) },
        )
        val expectedAbove = WaterPrimRefraction.resolve(0.05f, 0.25f, RefractionMode.IOR, 3.5f, 0.4f, eyeBelowWater = false)
        assertEquals(2, refractionCalls)
        assertEquals(expectedAbove.offsetScale, lastOffset, 1e-6f)
        assertEquals(expectedAbove.eta ?: 0f, lastEta, 1e-6f)
        assertEquals(listOf(true, false), swaps)
        assertFalse(waterState.underwaterApplied)
    }

    @Test
    fun `crossing water plane updates fog density smoothly across meniscus band with zero redundant broadcasts outside it`() {
        val envState = EnvironmentFrameAnimationState()
        val fogCache = WaterFogStateCache()
        val lighting = Lighting()
        val rawDensity = 4.0
        val fogMod = 0.25
        val waterHeight = 20f

        // Initial 1 Hz sync well above water.
        val initialAboveDensity = WaterFog.modifiedWaterFogDensity(rawDensity, fogMod, underwater = false).toFloat()
        val fullUnderwaterDensity = WaterFog.modifiedWaterFogDensity(rawDensity, fogMod, underwater = true).toFloat()
        lighting.fogDensity = initialAboveDensity
        lighting.waterHeight = waterHeight
        assertTrue("initial refog seeds fogStateCache", fogCache.updateIfChanged(lighting))

        envState.recordSync(
            cloudScrollRate = doubleArrayOf(0.0, 0.0),
            cloudPosDensity1 = doubleArrayOf(0.0, 0.0, 1.0),
            waterFogDensity = rawDensity,
            waterFogMod = fogMod,
            waterHeight = waterHeight,
            eyeUnderwater = false,
            effectiveFogDensity = initialAboveDensity,
            timeSeconds = 1.0f,
            onUpdateCloudScroll = { _, _, _ -> },
        )

        var refogBroadcasts = 0
        fun tick(cameraZ: Float, timeSeconds: Float): Boolean {
            val changed = envState.stepFrame(
                waterHeight = waterHeight,
                cameraZ = cameraZ,
                timeSeconds = timeSeconds,
                cloudInScene = false,
                starInScene = false,
                onUpdateCloudScroll = { _, _, _ -> },
                onUpdateStars = { _, _ -> },
                onUpdateWater = { _, _ -> },
                onFogChanged = { modifiedDensity, resolvedWaterHeight ->
                    lighting.fogDensity = modifiedDensity
                    lighting.waterHeight = resolvedWaterHeight
                },
            )
            if (changed && fogCache.updateIfChanged(lighting)) {
                refogBroadcasts++
            }
            return changed
        }

        // 30 frames moving well above the +/-0.18 m meniscus band -> zero refog broadcasts.
        repeat(30) { i ->
            assertFalse(tick(cameraZ = 25f - i * 0.1f, timeSeconds = 1.0f + (i + 1) * 0.016f))
        }
        assertEquals("staying above meniscus band must trigger zero refog broadcasts", 0, refogBroadcasts)
        assertEquals(initialAboveDensity, lighting.fogDensity, 1e-5f)

        // Step downward through the +/-0.18 m waterline meniscus band and verify smooth intermediate densities.
        val bandHeights = floatArrayOf(20.09f, 20.0f, 19.91f)
        var previousDensity = initialAboveDensity
        bandHeights.forEachIndexed { index, z ->
            val expected = WaterTransitionEvaluator.evaluate(
                cameraZ = z,
                waterHeight = waterHeight,
                rawFogDensity = rawDensity.toFloat(),
                fogModifier = fogMod,
            ).effectiveFogDensity
            assertTrue("crossing meniscus band at z=$z should report fog change", tick(cameraZ = z, timeSeconds = 1.5f + index * 0.016f))
            assertEquals(expected, lighting.fogDensity, 1e-5f)
            assertTrue("density should transition strictly between above and underwater endpoints", lighting.fogDensity < previousDensity && lighting.fogDensity > fullUnderwaterDensity)
            previousDensity = lighting.fogDensity
        }
        assertEquals(bandHeights.size, refogBroadcasts)

        // Sub-epsilon jitter inside the band must not trigger a redundant refog broadcast.
        val broadcastsBeforeJitter = refogBroadcasts
        assertFalse(tick(cameraZ = 19.91f - 1e-6f, timeSeconds = 1.6f))
        assertEquals("sub-epsilon jitter must not trigger refog broadcast", broadcastsBeforeJitter, refogBroadcasts)

        // Clear the bottom of the meniscus band -> reaches full underwater density in one broadcast.
        assertTrue(tick(cameraZ = 19.5f, timeSeconds = 1.65f))
        assertEquals(broadcastsBeforeJitter + 1, refogBroadcasts)
        assertEquals(fullUnderwaterDensity, lighting.fogDensity, 1e-5f)

        // 30 frames swimming well below the band -> zero additional refog broadcasts.
        val broadcastsUnderwater = refogBroadcasts
        repeat(30) { i ->
            assertFalse(tick(cameraZ = 19.4f - i * 0.1f, timeSeconds = 1.7f + i * 0.016f))
        }
        assertEquals("staying below meniscus band must trigger zero redundant refog broadcasts", broadcastsUnderwater, refogBroadcasts)

        // Surface back into the meniscus band (above waterline) -> intermediate density.
        val expectedSurfacing = WaterTransitionEvaluator.evaluate(
            cameraZ = 20.09f,
            waterHeight = waterHeight,
            rawFogDensity = rawDensity.toFloat(),
            fogModifier = fogMod,
        ).effectiveFogDensity
        assertTrue(tick(cameraZ = 20.09f, timeSeconds = 2.3f))
        assertEquals(broadcastsUnderwater + 1, refogBroadcasts)
        assertEquals(expectedSurfacing, lighting.fogDensity, 1e-5f)

        // Clear the top of the meniscus band -> restores full above-water density, then zero redundant broadcasts.
        assertTrue(tick(cameraZ = 20.5f, timeSeconds = 2.35f))
        val broadcastsAbove = refogBroadcasts
        assertEquals(broadcastsUnderwater + 2, broadcastsAbove)
        assertEquals(initialAboveDensity, lighting.fogDensity, 1e-5f)

        repeat(10) { i ->
            assertFalse(tick(cameraZ = 20.6f + i * 0.1f, timeSeconds = 2.4f + i * 0.016f))
        }
        assertEquals("staying above meniscus band after surfacing must trigger zero redundant broadcasts", broadcastsAbove, refogBroadcasts)
    }

    @Test
    fun `water prim per-frame tick advances scaled time per prim`() {
        val slowPrim = WaterFrameAnimationState().apply {
            recordSync(
                waterHeight = 30f,
                refractionAbove = 0.03f,
                refractionBelow = 0.2f,
                refractionMode = RefractionMode.SIMPLE,
                refractionDepth = 1f,
                dispersion = 0f,
                eyeBelowWater = false,
                underwaterApplied = false,
            )
        }
        val fastPrim = WaterFrameAnimationState().apply {
            recordSync(
                waterHeight = 35f,
                refractionAbove = 0.03f,
                refractionBelow = 0.2f,
                refractionMode = RefractionMode.SIMPLE,
                refractionDepth = 1f,
                dispersion = 0f,
                eyeBelowWater = false,
                underwaterApplied = false,
            )
        }

        val slowTimes = ArrayList<Float>()
        val fastTimes = ArrayList<Float>()

        val frameTimes = floatArrayOf(10.0f, 10.016f, 10.032f)
        for (t in frameTimes) {
            slowPrim.applyFrame(
                cameraZ = 32f,
                timeSeconds = WaterPrimWind.scaledTime(t, timeScale = 0.5f),
                waterHeight = 30f,
                wantUnderwater = false,
                onWaterUniforms = { scaled -> slowTimes.add(scaled) },
                onRefractionChanged = { _, _, _, _ -> },
                onSwapMaterial = { },
            )
            fastPrim.applyFrame(
                cameraZ = 32f,
                timeSeconds = WaterPrimWind.scaledTime(t, timeScale = 2.5f),
                waterHeight = 35f,
                wantUnderwater = false,
                onWaterUniforms = { scaled -> fastTimes.add(scaled) },
                onRefractionChanged = { _, _, _, _ -> },
                onSwapMaterial = { },
            )
        }

        assertEquals(3, slowTimes.size)
        assertEquals(3, fastTimes.size)
        for (i in frameTimes.indices) {
            assertEquals(frameTimes[i] * 0.5f, slowTimes[i], 1e-5f)
            assertEquals(frameTimes[i] * 2.5f, fastTimes[i], 1e-5f)
        }
    }
}
