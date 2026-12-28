package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSelection
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.KnownSkies
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs

class EepSerializerTest {

    @Test fun skyRoundTripsThroughLlsdAndNormalizeSky() {
        val customSky = EnvironmentSerializer.withSunAngles(
            base = Env.DEFAULT_SKY,
            azimuthDeg = 135.0,
            elevationDeg = 32.0,
            sunlight = doubleArrayOf(0.92, 0.65, 0.44),
            ambient = doubleArrayOf(0.28, 0.24, 0.26),
            blueHorizon = doubleArrayOf(0.75, 0.48, 0.36),
            starBrightness = 140.0,
        )
        val map = EnvironmentSerializer.skyToLlsd(customSky, "Golden Test Sky")
        val parsed = Llsd.parseXml(Llsd.toXml(map)).asLlsdMap()
        assertNotNull(parsed)
        val restored = Env.normalizeSky(parsed)
        assertEquals(0.92, restored.sunlightColor[0], 1e-4)
        assertEquals(0.65, restored.sunlightColor[1], 1e-4)
        assertEquals(140.0, restored.starBrightness, 1e-4)

        val (az, el) = EnvironmentSerializer.quatToAzimuthAltitudeDeg(restored.sunRotation)
        assertEquals(135f, az, 0.5f)
        assertEquals(32f, el, 0.5f)
    }

    @Test fun withSunAnglesAppliesOptionalBlueDensityAndHazeHorizon() {
        val sky = EnvironmentSerializer.withSunAngles(
            base = Env.DEFAULT_SKY,
            azimuthDeg = 245.0,
            elevationDeg = 18.0,
            blueDensity = doubleArrayOf(0.32, 0.42, 0.64),
            hazeHorizon = 0.34,
        )
        assertEquals(0.32, sky.blueDensity[0], 1e-6)
        assertEquals(0.42, sky.blueDensity[1], 1e-6)
        assertEquals(0.64, sky.blueDensity[2], 1e-6)
        assertEquals(0.34, sky.hazeHorizon, 1e-6)
        assertEquals(Env.DEFAULT_SKY.hazeDensity, sky.hazeDensity, 1e-6)
        assertEquals(Env.DEFAULT_SKY.starBrightness, sky.starBrightness, 1e-6)
    }

    @Test fun waterAndDayCycleRoundTripThroughRegionEnvironment() {
        val cycle = EnvironmentSerializer.presetFourPointDayCycle(Env.DEFAULT_SKY, Env.DEFAULT_WATER)
        val payload = EnvironmentSerializer.extEnvironmentPayload(cycle, dayLength = 7200.0, dayOffset = 1800.0)
        val xml = EnvironmentSerializer.toSettingsAssetXml(payload)
        val parsed = Llsd.parseXml(xml).asLlsdMap()
        val regionEnv = RegionEnvironment.fromLlsd(parsed)
        assertNotNull(regionEnv)
        assertEquals(7200.0, regionEnv!!.dayLength, 1e-6)
        assertFalse(regionEnv.estimated)
        assertFalse(regionEnv.isFixed)
        val midnight = regionEnv.sample(0.0)
        val midday = regionEnv.sample(3600.0)
        assertTrue(abs(midnight.sky.starBrightness - midday.sky.starBrightness) > 10.0)
    }

    @Test fun applyEnvironmentToGridClearsLocalOverrideAndPublishesUpdatedEnvironment() = runBlocking {
        var putUrl: String? = null
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                putUrl = url
                return HttpResponse(200, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(fakeHttp, scope)
            val stateField = ViewerSession::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED
            val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
            capsField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (capsField.get(session) as MutableStateFlow<Map<String, String>>).value =
                mapOf("ExtEnvironment" to "https://sim.example/cap/ExtEnvironment")

            // Install a local fixed preview override first (like previewLocally() does)
            session.setFixedEnvironment(Env.DEFAULT_SKY, Env.DEFAULT_WATER, KnownSkies.SUNSET)
            assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)
            assertTrue(session.environment.value.isFixed)
            assertEquals(KnownSkies.SUNSET, session.fixedSkyAssetId.value)

            val tunedSky = EnvironmentSerializer.withSunAngles(
                base = Env.DEFAULT_SKY,
                azimuthDeg = 180.0,
                elevationDeg = 45.0,
                sunlight = doubleArrayOf(1.1, 0.9, 0.7),
                ambient = doubleArrayOf(0.3, 0.3, 0.3),
                blueHorizon = doubleArrayOf(0.4, 0.6, 0.9),
                starBrightness = 75.0,
            )
            session.applyEnvironmentToGrid(
                sky = tunedSky,
                water = Env.DEFAULT_WATER,
                parcelLocalId = 7,
                dayLength = 21600.0,
            )

            assertEquals("https://sim.example/cap/ExtEnvironment?parcelid=7", putUrl)
            assertEquals(EnvironmentSelection.REGION, session.environmentSelection.value)
            assertNull(session.fixedSkyAssetId.value)
            assertFalse(session.environment.value.isFixed)
            assertEquals(21600.0, session.environment.value.dayLength, 1e-6)
            assertEquals(75.0, session.environment.value.sample(0.0).sky.starBrightness, 1e-2)
        } finally {
            scope.cancel()
        }
    }

    @Test fun applyEnvironmentToGridRejectsCleartextRemoteCapAndAllowsLoopback() = runBlocking {
        var putCount = 0
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                putCount++
                return HttpResponse(200, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(fakeHttp, scope)
            val stateField = ViewerSession::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED
            val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
            capsField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val caps = capsField.get(session) as MutableStateFlow<Map<String, String>>

            caps.value = mapOf("ExtEnvironment" to "http://sim.example/cap/ExtEnvironment")
            var rejected = false
            try {
                session.applyEnvironmentToGrid(sky = Env.DEFAULT_SKY, water = Env.DEFAULT_WATER)
            } catch (e: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("cleartext remote cap must be refused", rejected)
            assertEquals(0, putCount)

            caps.value = mapOf("ExtEnvironment" to "http://127.0.0.1:9000/cap/ExtEnvironment")
            session.applyEnvironmentToGrid(sky = Env.DEFAULT_SKY, water = Env.DEFAULT_WATER)
            assertEquals(1, putCount)
        } finally {
            scope.cancel()
        }
    }

    @Test fun setPreviewDayCycleUpdatesEnvironmentAndResetWorks() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }, scope)
            val cycle = EnvironmentSerializer.presetFourPointDayCycle(Env.DEFAULT_SKY, Env.DEFAULT_WATER)
            session.setPreviewDayCycle(cycle, dayLength = 14400.0, scrubFraction = 0.75)
            assertTrue(session.environment.value.isFixed)
            session.clearFixedEnvironment()
            assertFalse(session.environment.value.isFixed)
        } finally {
            scope.cancel()
        }
    }

    @Test fun quatToAzimuthAltitudeRoundTripHandlesNegativeElevation() {
        val q = Env.convertAzimuthAltitudeToQuat(Math.toRadians(265.0), Math.toRadians(-18.0))
        val (az, el) = EnvironmentSerializer.quatToAzimuthAltitudeDeg(q)
        assertEquals(265f, az, 0.5f)
        assertEquals(-18f, el, 0.5f)
    }

    @Test fun httpPutDefaultCompilesForExtEnvironment() = runBlocking {
        val fake = object : Http {
            var lastMethod = ""
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(200, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                lastMethod = "POST_FALLBACK"
                return HttpResponse(200, ByteArray(0))
            }
            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                lastMethod = "PUT"
                return HttpResponse(200, ByteArray(0))
            }
        }
        val resp = fake.put("https://sim.example/cap/ExtEnvironment?parcelid=4", "<llsd/>".toByteArray(), "application/llsd+xml")
        assertTrue(resp.ok)
        assertEquals("PUT", fake.lastMethod)
        assertNotNull(UUID.randomUUID())
    }
}
