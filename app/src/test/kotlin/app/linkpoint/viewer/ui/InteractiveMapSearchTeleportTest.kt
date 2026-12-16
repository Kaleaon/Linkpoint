package app.linkpoint.viewer.ui

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.tools.MapTiles
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class InteractiveMapSearchTeleportTest {

    private fun readRepoFile(relPath: String): String {
        val candidates = listOf(
            File(relPath),
            File("app", relPath),
            File("..", relPath),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun worldMapViewportMapsScreenCoordinatesToGridAndBack() {
        val viewport = WorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 100f)
        val width = 400f
        val height = 400f

        // Center of canvas maps back to viewport center
        val (cx, cy) = viewport.screenToGrid(200f, 200f, width, height)
        assertEquals(1000.5f, cx, 0.001f)
        assertEquals(1000.5f, cy, 0.001f)

        // 100px right = +1 grid X (East); 100px up = +1 grid Y (North)
        val (ex, ny) = viewport.screenToGrid(300f, 100f, width, height)
        assertEquals(1001.5f, ex, 0.001f)
        assertEquals(1001.5f, ny, 0.001f)

        val screen = viewport.gridToScreen(1001.5f, 1001.5f, width, height)
        assertEquals(300f, screen.x, 0.001f)
        assertEquals(100f, screen.y, 0.001f)
    }

    @Test
    fun worldMapViewportPanZoomAndVisibleBoundsWorkCorrectly() {
        val start = WorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 100f)
        // Dragging finger right by 100px moves map East content right, so viewport center moves West (-1)
        val panned = start.panByPixels(100f, -50f)
        assertEquals(999.5f, panned.centerGridX, 0.001f)
        assertEquals(1000.0f, panned.centerGridY, 0.001f)

        val stepped = start.panByRegions(dx = 2f, dy = -1f)
        assertEquals(1002.5f, stepped.centerGridX, 0.001f)
        assertEquals(999.5f, stepped.centerGridY, 0.001f)

        val zoomedIn = start.zoomBy(10f)
        assertEquals(WorldMapViewport.MAX_TILE_SIZE_PX, zoomedIn.tileSizePx, 0.001f)
        val zoomedOut = start.zoomBy(0.01f)
        assertEquals(WorldMapViewport.MIN_TILE_SIZE_PX, zoomedOut.tileSizePx, 0.001f)

        val bounds = start.visibleGridBounds(widthPx = 300f, heightPx = 300f, paddingTiles = 1)
        assertEquals(998, bounds.minX)
        assertEquals(1003, bounds.maxX)
        assertEquals(998, bounds.minY)
        assertEquals(1003, bounds.maxY)
    }

    @Test
    fun worldMapViewportEnforces24DpMinimumTileSizeAcrossDensities() {
        val expectedMinPxByDensity = listOf(
            0.75f to 48f,
            1f to 48f,
            2f to 48f,
            3f to 72f,
            4f to 96f,
            5f to 120f,
        )
        val start = WorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 112f)

        for ((density, expectedMinPx) in expectedMinPxByDensity) {
            val minPx = WorldMapViewport.minTileSizePxForDensity(density)
            assertEquals("Unexpected minTileSizePxForDensity at ${density}x", expectedMinPx, minPx, 0.001f)
            assertTrue(
                "Tile size must be at least 24dp at ${density}x density",
                minPx / density.coerceAtLeast(1f) >= WorldMapViewport.MIN_TILE_SIZE_DP,
            )

            val zoomedOut = start.zoomBy(0.01f, minTileSizePx = minPx)
            assertEquals("zoomBy floor mismatch at ${density}x", expectedMinPx, zoomedOut.tileSizePx, 0.001f)

            val zoomedIn = start.zoomBy(10f, minTileSizePx = minPx)
            assertEquals("zoomBy ceiling mismatch at ${density}x", WorldMapViewport.MAX_TILE_SIZE_PX, zoomedIn.tileSizePx, 0.001f)
        }

        // Caller passing a value below MIN_TILE_SIZE_PX still respects MIN_TILE_SIZE_PX
        val belowFloor = start.zoomBy(0.01f, minTileSizePx = 16f)
        assertEquals(WorldMapViewport.MIN_TILE_SIZE_PX, belowFloor.tileSizePx, 0.001f)

        // Extreme density where 24dp exceeds MAX_TILE_SIZE_PX never throws in coerceIn
        val extremeMinPx = WorldMapViewport.minTileSizePxForDensity(12f)
        assertEquals(288f, extremeMinPx, 0.001f)
        assertEquals(extremeMinPx, start.zoomBy(0.5f, minTileSizePx = extremeMinPx).tileSizePx, 0.001f)
        assertEquals(extremeMinPx, start.zoomBy(2.0f, minTileSizePx = extremeMinPx).tileSizePx, 0.001f)
    }

    @Test
    fun renderGridBoundsIsCenterAnchoredAndNeverDropsCenterOnLargeScreens() {
        val viewport = WorldMapViewport(
            centerGridX = 1000.5f,
            centerGridY = 1000.5f,
            tileSizePx = WorldMapViewport.MIN_TILE_SIZE_PX,
        )
        // Simulate a 1080p / tablet screen zoomed all the way out
        val visible = viewport.visibleGridBounds(widthPx = 2200f, heightPx = 1600f, paddingTiles = 1)
        val rendered = viewport.renderGridBounds(visible, maxHalfSpan = WorldMapViewport.MAX_RENDER_HALF_SPAN)

        assertEquals(1000 - WorldMapViewport.MAX_RENDER_HALF_SPAN, rendered.minX)
        assertEquals(1000 + WorldMapViewport.MAX_RENDER_HALF_SPAN, rendered.maxX)
        assertEquals(1000 - WorldMapViewport.MAX_RENDER_HALF_SPAN, rendered.minY)
        assertEquals(1000 + WorldMapViewport.MAX_RENDER_HALF_SPAN, rendered.maxY)
        assertTrue("Center region X must always be rendered", 1000 in rendered.minX..rendered.maxX)
        assertTrue("Center region Y must always be rendered", 1000 in rendered.minY..rendered.maxY)
    }

    @Test
    fun worldMapViewportBlocksOfflineWaterTapsAndResolvesOnlineRegions() {
        val viewport = WorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 100f)
        val blocks = mapOf(
            (1000 to 1000) to MapBlockInfo(1000, 1000, "Linkpoint Local", access = 13, regionFlags = 0L, waterHeight = 20, agents = 1, mapImageId = app.linkpoint.core.net.Messages.NULL_UUID),
            (1001 to 1000) to MapBlockInfo(1001, 1000, "Neighbor East", access = 21, regionFlags = 0L, waterHeight = 20, agents = 4, mapImageId = app.linkpoint.core.net.Messages.NULL_UUID),
            (999 to 1000) to MapBlockInfo(999, 1000, "Down Sim", access = 254, regionFlags = 0L, waterHeight = 20, agents = 0, mapImageId = app.linkpoint.core.net.Messages.NULL_UUID),
        )

        // Tap center of neighbor East (1001, 1000)
        val eastHit = viewport.resolveTap(
            tapX = 300f,
            tapY = 200f,
            widthPx = 400f,
            heightPx = 400f,
            blocks = blocks,
            currentGridX = 1000,
            currentGridY = 1000,
            currentRegionName = "Linkpoint Local",
            currentAccess = 13,
        )
        assertTrue(eastHit is MapTapResult.OnlineRegion)
        val online = eastHit as MapTapResult.OnlineRegion
        assertEquals(1001, online.gridX)
        assertEquals(1000, online.gridY)
        assertEquals("Neighbor East", online.regionName)
        assertEquals(128f, online.localX, 0.5f)
        assertEquals(128f, online.localY, 0.5f)
        assertEquals(MapTiles.regionHandle(1001, 1000), online.regionHandle)

        // Tap offline region (999, 1000) -> OfflineWater
        val offlineHit = viewport.resolveTap(
            tapX = 100f,
            tapY = 200f,
            widthPx = 400f,
            heightPx = 400f,
            blocks = blocks,
            currentGridX = 1000,
            currentGridY = 1000,
            currentRegionName = "Linkpoint Local",
            currentAccess = 13,
        )
        assertTrue(offlineHit is MapTapResult.OfflineWater)

        // Tap unknown water tile (1000, 1001) -> OfflineWater
        val waterHit = viewport.resolveTap(
            tapX = 200f,
            tapY = 100f,
            widthPx = 400f,
            heightPx = 400f,
            blocks = blocks,
            currentGridX = 1000,
            currentGridY = 1000,
            currentRegionName = "Linkpoint Local",
            currentAccess = 13,
        )
        assertTrue(waterHit is MapTapResult.OfflineWater)
    }

    @Test
    fun mapTileLruCacheEvictsLeastRecentlyUsedEntries() {
        val cache = MapTileBitmapLruCache<String>(maxEntries = 3)
        cache.put("a", "1")
        cache.put("b", "2")
        cache.put("c", "3")
        // Touch "a" so "b" becomes least recently used
        assertEquals("1", cache.get("a"))
        cache.put("d", "4")
        assertEquals(3, cache.size())
        assertNull(cache.get("b"))
        assertEquals("1", cache.get("a"))
        assertEquals("3", cache.get("c"))
        assertEquals("4", cache.get("d"))
    }

    @Test
    fun mapAndRadarNeverHardcodeSecondLifeMapServerHost() {
        val mapTilesSrc = readRepoFile("core/src/main/kotlin/app/linkpoint/core/tools/MapTiles.kt")
        val mapScreenSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt")
        val peopleScreensSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt")

        assertFalse("MapTiles.kt must not hardcode map.secondlife.com", mapTilesSrc.contains("map.secondlife.com"))
        assertFalse("MapScreen.kt must not hardcode map.secondlife.com", mapScreenSrc.contains("map.secondlife.com"))
        assertFalse("PeopleScreens.kt must not hardcode map.secondlife.com", peopleScreensSrc.contains("map.secondlife.com"))
    }

    @Test
    fun resolveLandingAltitudeResetsRemoteSkyboxAndPreservesSameRegionHeight() {
        // Remote region resets a 3,200 m skybox altitude back to safe ground default (30 m)
        assertEquals(
            30f,
            MapScreenAccessibility.resolveLandingAltitude(
                isSameRegion = false,
                agentZ = 3200f,
                targetWaterHeight = 20,
            ),
            0.001f,
        )
        // Missing or zero water height falls back to SlurlParser.DEFAULT_Z (30 m)
        assertEquals(
            30f,
            MapScreenAccessibility.resolveLandingAltitude(
                isSameRegion = false,
                agentZ = 2500f,
                targetWaterHeight = null,
            ),
            0.001f,
        )
        assertEquals(
            30f,
            MapScreenAccessibility.resolveLandingAltitude(
                isSameRegion = false,
                agentZ = 2500f,
                targetWaterHeight = 0,
            ),
            0.001f,
        )
        // High water height in a remote region keeps landing safely above water
        assertEquals(
            55f,
            MapScreenAccessibility.resolveLandingAltitude(
                isSameRegion = false,
                agentZ = 3200f,
                targetWaterHeight = 45,
            ),
            0.001f,
        )
        // Same-region tap preserves current skybox altitude
        assertEquals(
            3200f,
            MapScreenAccessibility.resolveLandingAltitude(
                isSameRegion = true,
                agentZ = 3200f,
                targetWaterHeight = 20,
            ),
            0.001f,
        )
        // Same-region tap with null agentZ falls back to safe ground default
        assertEquals(
            30f,
            MapScreenAccessibility.resolveLandingAltitude(
                isSameRegion = true,
                agentZ = null,
                targetWaterHeight = 20,
            ),
            0.001f,
        )
    }

    @Test
    fun parseCoordinateOverrideClampsRangesAndFallsBackSafely() {
        // Valid X/Y values clamp to 0..255
        assertEquals(128f, MapScreenAccessibility.parseCoordinateOverride("128", 64f, isZ = false), 0.001f)
        assertEquals(0f, MapScreenAccessibility.parseCoordinateOverride("-15", 64f, isZ = false), 0.001f)
        assertEquals(255f, MapScreenAccessibility.parseCoordinateOverride("310", 64f, isZ = false), 0.001f)

        // Valid Z values clamp to 0..4096
        assertEquals(30f, MapScreenAccessibility.parseCoordinateOverride("30", 50f, isZ = true), 0.001f)
        assertEquals(0f, MapScreenAccessibility.parseCoordinateOverride("-10", 50f, isZ = true), 0.001f)
        assertEquals(4096f, MapScreenAccessibility.parseCoordinateOverride("9999", 50f, isZ = true), 0.001f)

        // Blank, invalid, or non-finite inputs fall back to clamped default
        assertEquals(64f, MapScreenAccessibility.parseCoordinateOverride("", 64f, isZ = false), 0.001f)
        assertEquals(64f, MapScreenAccessibility.parseCoordinateOverride("abc", 64f, isZ = false), 0.001f)
        assertEquals(30f, MapScreenAccessibility.parseCoordinateOverride("NaN", 30f, isZ = true), 0.001f)
        assertEquals(30f, MapScreenAccessibility.parseCoordinateOverride("Infinity", 30f, isZ = true), 0.001f)
        assertEquals(64f, MapScreenAccessibility.parseCoordinateOverride("1,2,3", 64f, isZ = false), 0.001f)
        assertEquals(64f, MapScreenAccessibility.parseCoordinateOverride("1.2,3", 64f, isZ = false), 0.001f)

        // Localized comma, Arabic-Indic digits, Arabic decimal separator, Unicode minus, and directional marks
        assertEquals(128.5f, MapScreenAccessibility.parseCoordinateOverride("128,5", 64f, isZ = false), 0.001f)
        assertEquals(250.25f, MapScreenAccessibility.parseCoordinateOverride("  250,25  ", 64f, isZ = false), 0.001f)
        assertEquals(128.5f, MapScreenAccessibility.parseCoordinateOverride("١٢٨٫٥", 64f, isZ = false), 0.001f)
        assertEquals(512.75f, MapScreenAccessibility.parseCoordinateOverride("\u200F٥١٢٫٧٥\u200E", 30f, isZ = true), 0.001f)
        assertEquals(0f, MapScreenAccessibility.parseCoordinateOverride("−15,5", 64f, isZ = false), 0.001f)
        assertEquals(255f, MapScreenAccessibility.parseCoordinateOverride("٣٠٠٫٥", 64f, isZ = false), 0.001f)
    }

    @Test
    fun parseCoordinateOverrideSupportsCommaAndDotDecimalsAcrossLocales() {
        val locales = listOf(
            java.util.Locale.US,
            java.util.Locale.GERMANY,
            java.util.Locale.FRANCE,
            java.util.Locale.forLanguageTag("pt-BR"),
        )
        for (locale in locales) {
            assertEquals(
                128.5f,
                MapScreenAccessibility.parseCoordinateOverride("128,5", 64f, isZ = false, locale = locale),
                0.001f,
            )
            assertEquals(
                128.5f,
                MapScreenAccessibility.parseCoordinateOverride("128.5", 64f, isZ = false, locale = locale),
                0.001f,
            )
            assertEquals(
                64.25f,
                MapScreenAccessibility.parseCoordinateOverride("  +64,25  ", 10f, isZ = false, locale = locale),
                0.001f,
            )
            assertEquals(
                0f,
                MapScreenAccessibility.parseCoordinateOverride("-12,5", 10f, isZ = false, locale = locale),
                0.001f,
            )
            assertEquals(
                255f,
                MapScreenAccessibility.parseCoordinateOverride("310,75", 10f, isZ = false, locale = locale),
                0.001f,
            )
            assertEquals(
                1200.5f,
                MapScreenAccessibility.parseCoordinateOverride("1200,5", 30f, isZ = true, locale = locale),
                0.001f,
            )

            assertEquals(
                128.5f,
                MapScreenAccessibility.parseCoordinateOverrideOrNull("128,5", isZ = false, locale = locale)!!,
                0.001f,
            )
            assertEquals(
                128.5f,
                MapScreenAccessibility.parseCoordinateOverrideOrNull("128.5", isZ = false, locale = locale)!!,
                0.001f,
            )
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("", isZ = false, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("   ", isZ = true, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("12,,5", isZ = false, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("12.3,4", isZ = false, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("12,5m", isZ = true, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("abc", isZ = false, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("NaN", isZ = true, locale = locale))
            assertNull(MapScreenAccessibility.parseCoordinateOverrideOrNull("Infinity", isZ = true, locale = locale))
        }
    }

    @Test
    fun portraitLayoutKeepsMapCanvasFixedAboveScrollableInspectorAndUsesSafeAltitude() {
        // Portrait map height stays bounded on tall, standard, and short screens
        assertEquals(360f, MapScreenAccessibility.computePortraitMapHeightDp(844f), 0.001f)
        assertEquals(270f, MapScreenAccessibility.computePortraitMapHeightDp(600f), 0.001f)
        assertEquals(180f, MapScreenAccessibility.computePortraitMapHeightDp(400f), 0.001f)
        assertEquals(150f, MapScreenAccessibility.computePortraitMapHeightDp(300f), 0.001f)

        val mapSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt")
        val portraitBranch = mapSrc.substringAfter("} else if (availW >= 600.dp) {").substringAfter("} else {").substringBefore("if (showBookmarkDialog)")
        assertFalse(
            "Portrait world map container must not wrap worldMapCanvas in verticalScroll",
            portraitBranch.contains(".verticalScroll("),
        )
        assertTrue(
            "Portrait inspector sheet must take remaining height with weight(1f)",
            portraitBranch.contains("activeInspectorSheet(Modifier.fillMaxWidth().weight(1f))"),
        )
        assertTrue(
            "Inspector sheet must scroll internally",
            mapSrc.contains("map_inspector_scroll"),
        )
        assertTrue(
            "Inspector sheet must expose editable X/Y/Z coordinate override inputs",
            mapSrc.contains("map_coord_x_input") &&
                mapSrc.contains("map_coord_y_input") &&
                mapSrc.contains("map_coord_z_input"),
        )
        assertTrue(
            "MapScreen must compute landing altitude via resolveLandingAltitude",
            mapSrc.contains("MapScreenAccessibility.resolveLandingAltitude("),
        )
    }

    @Test
    fun gridSearchResolvesPlacesEventsAndGroupsThroughProtocolInspectors() {
        val searchSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt")
        assertTrue("Places must resolve ParcelInfoRequest", searchSrc.contains("requestParcelInfo("))
        assertTrue("Events must resolve EventInfoRequest", searchSrc.contains("requestEventInfo("))
        assertTrue("Groups must resolve GroupProfileRequest", searchSrc.contains("requestGroupProfileAsync("))
        assertTrue("Groups must support JoinGroupRequest", searchSrc.contains("joinGroup("))
        assertTrue("Search teleports must use teleportByRegionHandle", searchSrc.contains("teleportByRegionHandle("))
        assertFalse("Places must not teleport using parcel title as region name", searchSrc.contains("session.teleport(p.name)"))
    }

    @Test
    fun slashTeleportCoroutineGuardsFailuresWithRunCatchingAndSystemNotice() {
        val chatBarSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        assertTrue("Slash /tp must guard coroutine with runCatching", chatBarSrc.contains("runCatching {"))
        assertTrue("Slash /tp must rethrow CancellationException", chatBarSrc.contains("if (err is CancellationException) throw err"))
        assertTrue("Slash /tp must log failure via appendSystemMessage", chatBarSrc.contains("session.appendSystemMessage("))
    }

    @Test
    fun dispatchChatOrSlashCommandHandlesFailedTeleportWithoutUncaughtException() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-slash-tp-test").toFile()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, throwable -> uncaught.add(throwable) }
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
        try {
            val session = ViewerSession(
                http = http,
                scope = sessionScope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            // Disconnected session returns false without throwing
            assertFalse(dispatchChatOrSlashCommand(session, "/tp NonExistentRegion", scope = uiScope))

            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Slash Tester", "local", deviceId = "dev-slash"))
                session.connect(login)

                // 1. Failed /tp with scope logs a local system notice and never throws an uncaught exception
                val dispatched = dispatchChatOrSlashCommand(
                    session = session,
                    raw = "/tp NonExistentRegion 128 128 25",
                    scope = uiScope,
                )
                assertTrue(dispatched)

                val deadline = System.currentTimeMillis() + 5_000L
                while (
                    System.currentTimeMillis() < deadline &&
                    session.chat.value.none {
                        it.kind == ChatKind.SYSTEM &&
                            it.text.contains("Teleport to \"NonExistentRegion\" failed:")
                    }
                ) {
                    delay(25)
                }

                assertTrue(
                    "Expected system error notice in local chat, got: ${session.chat.value.map { it.text }}",
                    session.chat.value.any {
                        it.kind == ChatKind.SYSTEM &&
                            it.text.contains("Teleport to \"NonExistentRegion\" failed:")
                    },
                )
                assertTrue("Expected zero uncaught coroutine exceptions, got: $uncaught", uncaught.isEmpty())

                // 2. /tp to remote region without a scope appends a clean system notice
                val dispatchedNoScope = dispatchChatOrSlashCommand(
                    session = session,
                    raw = "/tp AnotherMissingRegion",
                    scope = null,
                )
                assertTrue(dispatchedNoScope)
                assertTrue(
                    session.chat.value.any {
                        it.kind == ChatKind.SYSTEM &&
                            it.text.contains("Teleport to \"AnotherMissingRegion\" could not be started")
                    },
                )

                // 3. Plain chat dispatches cleanly through onSendChat
                var sentText: String? = null
                assertTrue(
                    dispatchChatOrSlashCommand(
                        session = session,
                        raw = "Hello from test",
                        onSendChat = { text, _, _ -> sentText = text },
                    ),
                )
                assertEquals("Hello from test", sentText)

                session.logout()
            }
        } finally {
            uiScope.cancel()
            sessionScope.cancel()
            dir.deleteRecursively()
        }
        Unit
    }
}
