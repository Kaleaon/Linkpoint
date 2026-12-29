package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSelection
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.EnvironmentSettingsKind
import app.linkpoint.core.env.EnvironmentSettingsParser
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.env.SettingsAssetFetcher
import app.linkpoint.core.env.Water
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
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class EepSettingsPipelineTest {

    private fun customSky(starBrightness: Double = 215.0) = EnvironmentSerializer.withSunAngles(
        base = Env.DEFAULT_SKY,
        azimuthDeg = 120.0,
        elevationDeg = 24.0,
        sunlight = doubleArrayOf(0.95, 0.72, 0.45),
        ambient = doubleArrayOf(0.26, 0.24, 0.28),
        blueHorizon = doubleArrayOf(0.80, 0.52, 0.38),
        starBrightness = starBrightness,
    )

    private fun customWater(fogDensity: Double = 6.25) = Water(
        fogColor = doubleArrayOf(0.11, 0.44, 0.55),
        fogDensity = fogDensity,
        fogMod = 0.6,
        fresnelOffset = 0.35,
        fresnelScale = 0.75,
        blurMultiplier = 0.08,
        normalScale = Env.DEFAULT_WATER.normalScale,
        scaleAbove = Env.DEFAULT_WATER.scaleAbove,
        scaleBelow = Env.DEFAULT_WATER.scaleBelow,
        wave1Direction = doubleArrayOf(1.5, -0.5),
        wave2Direction = doubleArrayOf(1.6, -1.2),
        normalMap = Env.DEFAULT_WATER_NORMAL,
        transparentTexture = Env.DEFAULT_WATER_TRANSPARENT,
    )

    private fun setSessionConnectedAndCaps(session: ViewerSession, caps: Map<String, String>) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

        val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
        capsField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (capsField.get(session) as MutableStateFlow<Map<String, String>>).value = caps
    }

    @Test
    fun parserDecodesSkyWaterAndDayCycleLlsdXml() {
        val skyXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.skyToLlsd(customSky(starBrightness = 310.0), "Alpine Dawn"),
        )
        val parsedSky = EnvironmentSettingsParser.parseXml(skyXml)
        assertTrue(parsedSky is ParsedEnvironmentSettings.SkySettings)
        val skySettings = parsedSky as ParsedEnvironmentSettings.SkySettings
        assertEquals(EnvironmentSettingsKind.SKY, skySettings.kind)
        assertEquals("Alpine Dawn", skySettings.name)
        assertEquals(310.0, skySettings.sky.starBrightness, 1e-3)
        assertEquals(0.95, skySettings.sky.sunlightColor[0], 1e-3)

        val waterXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.waterToLlsd(customWater(fogDensity = 5.5), "Lagoon Teal"),
        )
        val parsedWater = EnvironmentSettingsParser.parseXml(waterXml)
        assertTrue(parsedWater is ParsedEnvironmentSettings.WaterSettings)
        val waterSettings = parsedWater as ParsedEnvironmentSettings.WaterSettings
        assertEquals(EnvironmentSettingsKind.WATER, waterSettings.kind)
        assertEquals("Lagoon Teal", waterSettings.name)
        assertEquals(5.5, waterSettings.water.fogDensity, 1e-3)
        assertEquals(0.44, waterSettings.water.fogColor[1], 1e-3)

        val dayXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.presetFourPointDayCycle(customSky(), customWater(), "Desert Cycle"),
        )
        val parsedDay = EnvironmentSettingsParser.parseXml(dayXml)
        assertTrue(parsedDay is ParsedEnvironmentSettings.DayCycleSettings)
        val daySettings = parsedDay as ParsedEnvironmentSettings.DayCycleSettings
        assertEquals(EnvironmentSettingsKind.DAY_CYCLE, daySettings.kind)
        assertEquals("Desert Cycle", daySettings.name)
        assertEquals(14400.0, daySettings.dayLength, 1e-6)
    }

    @Test
    fun parserRejectsInvalidAndEmptyPayloadsSafely() {
        val invalidPayloads = listOf(
            "",
            "   ",
            "not xml at all",
            "<llsd><string>hello</string></llsd>",
            "<llsd><map/></llsd>",
            "<llsd><map><key>foo</key><string>bar</string></map></llsd>",
            "<llsd><map><key>type</key><string>unknown</string></map></llsd>",
            "<llsd><map><key>type</key><string>daycycle</string><key>frames</key><map/><key>tracks</key><array/></map></llsd>",
            "<llsd><map><key>type</key><string>sky</string></map></llsd>",
        )
        for (payload in invalidPayloads) {
            try {
                val _ = EnvironmentSettingsParser.parseXml(payload)
                fail("Expected IllegalArgumentException for payload: $payload")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test
    fun settingsAssetFetcherCachesInRamAndDiskWithoutExtraHttpDownloads() = runBlocking {
        val assetId = UUID.randomUUID()
        val skyXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.skyToLlsd(customSky(starBrightness = 190.0), "Cached Sky"),
        )
        val getCount = AtomicInteger(0)
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                val _ = getCount.incrementAndGet()
                assertTrue("Expected settings_id query param, got $url", url.contains("settings_id=$assetId"))
                return HttpResponse(200, skyXml.toByteArray(Charsets.UTF_8))
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        }
        val cacheDir = Files.createTempDirectory("linkpoint-settings-cache").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 1024L * 1024L)
            val fetcher = SettingsAssetFetcher(
                http = fakeHttp,
                scope = scope,
                capability = { "https://sim.example/cap/ViewerAsset" },
                diskCache = diskCache,
            )

            val first = fetcher.fetch(assetId)
            val second = fetcher.fetch(assetId)
            assertEquals("Cached Sky", first.name)
            assertEquals("Cached Sky", second.name)
            assertEquals(1, getCount.get())
            assertNotNull(fetcher.peek(assetId))

            // Even after RAM trim, disk cache satisfies the next fetch with zero extra HTTP GETs.
            fetcher.trimMemory()
            assertNull(fetcher.peek(assetId))
            val third = fetcher.fetch(assetId)
            assertEquals("Cached Sky", third.name)
            assertEquals(1, getCount.get())
        } finally {
            scope.cancel()
            val _ = cacheDir.deleteRecursively()
        }
    }

    @Test
    fun applySettingsAssetLocallyPreservesUnchangedSlotInstallsDayCycleAndRespectsRlva() = runBlocking {
        val skyId = UUID.randomUUID()
        val waterId = UUID.randomUUID()
        val dayId = UUID.randomUUID()
        val skyXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.skyToLlsd(customSky(starBrightness = 275.0), "Warm Sky"),
        )
        val waterXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.waterToLlsd(customWater(fogDensity = 7.75), "Deep Water"),
        )
        val dayXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.presetFourPointDayCycle(customSky(starBrightness = 15.0), customWater(fogDensity = 3.25), "Full Day"),
        )

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("settings_id=$skyId") -> HttpResponse(200, skyXml.toByteArray(Charsets.UTF_8))
                url.contains("settings_id=$waterId") -> HttpResponse(200, waterXml.toByteArray(Charsets.UTF_8))
                url.contains("settings_id=$dayId") -> HttpResponse(200, dayXml.toByteArray(Charsets.UTF_8))
                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(fakeHttp, scope)
            setSessionConnectedAndCaps(session, mapOf("ViewerAsset" to "https://sim.example/cap/ViewerAsset"))

            // Start with custom water so applying a Sky asset must preserve it.
            session.setFixedEnvironment(Env.DEFAULT_SKY, customWater(fogDensity = 4.2), null)

            val appliedSky = session.applySettingsAssetLocally(skyId)
            assertTrue(appliedSky is ParsedEnvironmentSettings.SkySettings)
            assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)
            assertEquals(skyId, session.fixedSkyAssetId.value)
            assertTrue(session.environment.value.isFixed)
            val afterSky = session.environment.value.sample(0.0)
            assertEquals(275.0, afterSky.sky.starBrightness, 1e-2)
            assertEquals(4.2, afterSky.water.fogDensity, 1e-2)

            // Applying a Water asset must preserve the active Sky (starBrightness = 275.0).
            val appliedWater = session.applySettingsAssetLocally(waterId)
            assertTrue(appliedWater is ParsedEnvironmentSettings.WaterSettings)
            assertEquals(waterId, session.fixedSkyAssetId.value)
            val afterWater = session.environment.value.sample(0.0)
            assertEquals(275.0, afterWater.sky.starBrightness, 1e-2)
            assertEquals(7.75, afterWater.water.fogDensity, 1e-2)

            // Applying a Day Cycle asset installs a local animated RegionEnvironment (isFixed == false).
            val appliedDay = session.applySettingsAssetLocally(dayId)
            assertTrue(appliedDay is ParsedEnvironmentSettings.DayCycleSettings)
            assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)
            assertEquals(dayId, session.fixedSkyAssetId.value)
            assertFalse(session.environment.value.isFixed)
            assertEquals(dayId, session.environment.value.fixedAssetId)

            // RLVa @setenv=n blocks local settings application and leaves active asset unchanged.
            session.rlva.enabled = true
            val _ = session.rlva.processCommand(UUID.randomUUID(), "Collar", "@setenv=n")
            assertFalse(session.rlva.canSetEnvironment())
            val blocked = session.applySettingsAssetLocally(skyId)
            assertNull(blocked)
            assertEquals(dayId, session.fixedSkyAssetId.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applySettingsAssetToGridPushesParcelUpdateAndFailsGracefullyWithoutViewerAsset() = runBlocking {
        val skyId = UUID.randomUUID()
        val skyXml = EnvironmentSerializer.toSettingsAssetXml(
            EnvironmentSerializer.skyToLlsd(customSky(starBrightness = 111.0), "Parcel Sky"),
        )
        var putUrl: String? = null
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url.contains("settings_id=$skyId")) {
                HttpResponse(200, skyXml.toByteArray(Charsets.UTF_8))
            } else {
                HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                putUrl = url
                return HttpResponse(200, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(fakeHttp, scope)
            setSessionConnectedAndCaps(session, mapOf("ExtEnvironment" to "https://sim.example/cap/ExtEnvironment"))

            // Missing ViewerAsset cap throws IOException gracefully.
            try {
                val _ = session.applySettingsAssetLocally(skyId)
                fail("Expected IOException when ViewerAsset capability is missing")
            } catch (_: IOException) {
                // Expected
            }

            // With both caps present, parcel PUT succeeds.
            setSessionConnectedAndCaps(
                session,
                mapOf(
                    "ViewerAsset" to "https://sim.example/cap/ViewerAsset",
                    "ExtEnvironment" to "https://sim.example/cap/ExtEnvironment",
                ),
            )
            val parsed = session.applySettingsAssetToGrid(skyId, parcelLocalId = 12)
            assertEquals("Parcel Sky", parsed.name)
            assertEquals("https://sim.example/cap/ExtEnvironment?parcelid=12", putUrl)
            assertEquals(EnvironmentSelection.REGION, session.environmentSelection.value)
            assertEquals(111.0, session.environment.value.sample(0.0).sky.starBrightness, 1e-2)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applySettingsAssetToGridForwardsDayOffsetAndTeardownClearsSettingsCache() = runBlocking {
        val dayId = UUID.randomUUID()
        val dayCycleMap = EnvironmentSerializer.presetFourPointDayCycle(
            customSky(starBrightness = 42.0),
            customWater(fogDensity = 2.5),
            "Offset Day",
        ) + mapOf("day_length" to 21600.0, "day_offset" to 5400.0)
        val dayXml = EnvironmentSerializer.toSettingsAssetXml(dayCycleMap)
        var putBodyXml: String? = null
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url.contains("settings_id=$dayId")) {
                HttpResponse(200, dayXml.toByteArray(Charsets.UTF_8))
            } else {
                HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                putBodyXml = body.toString(Charsets.UTF_8)
                return HttpResponse(200, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(fakeHttp, scope)
            setSessionConnectedAndCaps(
                session,
                mapOf(
                    "ViewerAsset" to "https://sim.example/cap/ViewerAsset",
                    "ExtEnvironment" to "https://sim.example/cap/ExtEnvironment",
                ),
            )
            val parsed = session.applySettingsAssetToGrid(dayId, parcelLocalId = 7)
            assertTrue(parsed is ParsedEnvironmentSettings.DayCycleSettings)
            assertNotNull(session.settingsAssets.peek(dayId))
            assertEquals(21600.0, session.environment.value.dayLength, 1e-6)
            val xml = putBodyXml
            assertNotNull(xml)
            val putMap = app.linkpoint.core.llsd.Llsd.parseXml(xml!!) as? Map<*, *>
            assertNotNull(putMap)
            val envMap = putMap!!["environment"] as? Map<*, *>
            assertNotNull(envMap)
            assertEquals(5400.0, (envMap!!["day_offset"] as Number).toDouble(), 1e-6)
            assertEquals(21600.0, (envMap["day_length"] as Number).toDouble(), 1e-6)

            // Teardown must clear cached settings assets so stale or failed entries do not persist.
            session.cancelConnection()
            assertNull(session.settingsAssets.peek(dayId))
        } finally {
            scope.cancel()
        }
    }
}
