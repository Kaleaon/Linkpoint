package app.linkpoint.core

import app.linkpoint.core.env.AuroraAtmosphere
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuroraAtmosphereTest {

    private fun sampleWithLight(
        sunDir: DoubleArray,
        moonDir: DoubleArray = doubleArrayOf(-sunDir[0], -sunDir[1], -sunDir[2]),
        sunlightColor: DoubleArray = doubleArrayOf(1.0, 0.85, 0.65),
    ): EnvSample {
        val sky = Env.normalizeSky(mapOf("sunlight_color" to sunlightColor.toList()))
        val state = Env.skyState(sky, sunDir, moonDir)
        return EnvSample(
            sky = sky,
            water = Env.DEFAULT_WATER,
            state = state,
            estimated = false,
        )
    }

    @Test
    fun sunGodRaysPeakWhenFacingLowSunAndZeroOutBehindOrUnderwater() {
        val camera = CameraPose(
            eye = Vec3(128f, 128f, 25f),
            center = Vec3(138f, 128f, 26f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        // Low sun almost straight ahead along +X (+Z slight elevation).
        val facingSun = sampleWithLight(sunDir = doubleArrayOf(0.97, 0.04, 0.22))
        val facingFrame = AuroraAtmosphere.evaluate(
            sample = facingSun,
            cameraPose = camera,
            aspectRatio = 16f / 9f,
            waterHeight = 20f,
            timeSeconds = 4f,
            settings = AuroraRenderSettings(godRaysEnabled = true, godRaysIntensity = 0.8f),
        )
        assertTrue("Facing low sun must produce visible god rays", facingFrame.godRaysStrength > 0.25f)
        assertTrue(facingFrame.sunScreenU in 0.45f..0.55f)
        assertFalse(facingFrame.underwater)

        // Looking away from sun yields 0 god rays.
        val awaySun = sampleWithLight(sunDir = doubleArrayOf(-0.97, 0.0, 0.22))
        val awayFrame = AuroraAtmosphere.evaluate(
            sample = awaySun,
            cameraPose = camera,
            aspectRatio = 16f / 9f,
            waterHeight = 20f,
            timeSeconds = 4f,
        )
        assertEquals(0f, awayFrame.godRaysStrength, 1e-4f)

        // Underwater suppresses god rays and boosts water fog density.
        val underwaterPose = camera.copy(eye = Vec3(128f, 128f, 12f), center = Vec3(138f, 128f, 13f))
        val underFrame = AuroraAtmosphere.evaluate(
            sample = facingSun,
            cameraPose = underwaterPose,
            aspectRatio = 16f / 9f,
            waterHeight = 20f,
            timeSeconds = 4f,
        )
        assertTrue(underFrame.underwater)
        assertEquals(0f, underFrame.godRaysStrength, 1e-4f)
        assertEquals(0f, underFrame.auroraStrength, 1e-4f)
        assertTrue("Underwater fog must exceed dry atmospheric fog", underFrame.fogDensity > facingFrame.fogDensity)
    }

    @Test
    fun moonGodRaysUseCoolTintAndSkyAuroraAppearsAtNightOrForcePreview() {
        val camera = CameraPose(
            eye = Vec3(128f, 128f, 30f),
            center = Vec3(138f, 128f, 32f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        val nightMoon = sampleWithLight(
            sunDir = doubleArrayOf(-0.92, 0.0, -0.39),
            moonDir = doubleArrayOf(0.92, 0.0, 0.39),
            sunlightColor = doubleArrayOf(0.20, 0.25, 0.40),
        )
        val nightFrame = AuroraAtmosphere.evaluate(
            sample = nightMoon,
            cameraPose = camera,
            aspectRatio = 1.5f,
            waterHeight = 20f,
            timeSeconds = 10f,
            settings = AuroraRenderSettings(skyAuroraIntensity = 0.7f, godRaysIntensity = 0.9f),
        )
        assertFalse(nightFrame.lightIsSun)
        assertTrue("Moon god rays must be active when facing bright moon", nightFrame.godRaysStrength > 0.1f)
        assertTrue(
            "Moon ray tint should skew cooler blue than red",
            nightFrame.godRaysColor[2] > nightFrame.godRaysColor[0],
        )
        assertTrue("Night sky must reveal sky aurora curtains", nightFrame.auroraStrength > 0.4f)

        // High noon suppresses aurora unless PhotoTools force-preview is enabled.
        val highNoon = sampleWithLight(sunDir = doubleArrayOf(0.15, 0.0, 0.98))
        val noonNormal = AuroraAtmosphere.evaluate(
            sample = highNoon,
            cameraPose = camera,
            aspectRatio = 1.5f,
            waterHeight = 20f,
            timeSeconds = 10f,
            settings = AuroraRenderSettings(skyAuroraIntensity = 0.7f, skyAuroraForcePreview = false),
        )
        assertEquals(0f, noonNormal.auroraStrength, 1e-4f)

        val noonPreview = AuroraAtmosphere.evaluate(
            sample = highNoon,
            cameraPose = camera,
            aspectRatio = 1.5f,
            waterHeight = 20f,
            timeSeconds = 10f,
            settings = AuroraRenderSettings(skyAuroraIntensity = 0.7f, skyAuroraForcePreview = true),
        )
        assertEquals(0.7f, noonPreview.auroraStrength, 1e-4f)
    }

    @Test
    fun bloomAndFogRespectSettingsAndGlowToggle() {
        val camera = CameraPose(Vec3(128f, 128f, 30f), Vec3(138f, 128f, 30f), Vec3(0f, 0f, 1f))
        val day = sampleWithLight(sunDir = doubleArrayOf(0.8, 0.0, 0.6))

        val noGlow = AuroraAtmosphere.evaluate(
            sample = day,
            cameraPose = camera,
            aspectRatio = 1.6f,
            waterHeight = 20f,
            timeSeconds = 0f,
            settings = AuroraRenderSettings(bloomStrength = 1.2f, fogDensityMultiplier = 2.0f),
            glowEnabled = false,
        )
        assertFalse(noGlow.bloomEnabled)
        assertEquals(0f, noGlow.bloomStrength, 1e-4f)

        val zeroFog = AuroraAtmosphere.evaluate(
            sample = day,
            cameraPose = camera,
            aspectRatio = 1.6f,
            waterHeight = 20f,
            timeSeconds = 0f,
            settings = AuroraRenderSettings(bloomStrength = 1.2f, fogDensityMultiplier = 0.0f),
            glowEnabled = true,
        )
        assertTrue(zeroFog.bloomEnabled)
        assertEquals(1.2f, zeroFog.bloomStrength, 1e-4f)
        assertEquals(0f, zeroFog.fogDensity, 1e-5f)
        assertTrue(noGlow.fogDensity > zeroFog.fogDensity)
    }

    @Test
    fun skyFogParametersRemainAboveWaterHazeWhenCameraDives() {
        val abovePose = CameraPose(Vec3(128f, 128f, 30f), Vec3(138f, 128f, 30f), Vec3(0f, 0f, 1f))
        val belowPose = abovePose.copy(eye = Vec3(128f, 128f, 12f), center = Vec3(138f, 128f, 12f))
        val day = sampleWithLight(sunDir = doubleArrayOf(0.8, 0.0, 0.6))

        val above = AuroraAtmosphere.evaluate(
            sample = day,
            cameraPose = abovePose,
            aspectRatio = 16f / 9f,
            waterHeight = 20f,
            timeSeconds = 2f,
        )
        val below = AuroraAtmosphere.evaluate(
            sample = day,
            cameraPose = belowPose,
            aspectRatio = 16f / 9f,
            waterHeight = 20f,
            timeSeconds = 2f,
        )

        assertFalse(above.underwater)
        assertTrue(below.underwater)
        assertEquals(above.skyFogDensity, below.skyFogDensity, 1e-6f)
        assertEquals(above.skyFogHeightFalloff, below.skyFogHeightFalloff, 1e-6f)
        assertEquals(above.skyFogHorizonColor[0], below.skyFogHorizonColor[0], 1e-6f)
        assertEquals(above.skyFogHorizonColor[1], below.skyFogHorizonColor[1], 1e-6f)
        assertEquals(above.skyFogHorizonColor[2], below.skyFogHorizonColor[2], 1e-6f)
        assertTrue("Underwater fogDensity must still reflect EEP water density", below.fogDensity > below.skyFogDensity)
    }
}
