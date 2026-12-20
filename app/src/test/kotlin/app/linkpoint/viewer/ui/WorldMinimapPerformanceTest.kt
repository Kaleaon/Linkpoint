package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.linkpoint.core.parcel.ParcelOverlayFlags
import app.linkpoint.core.parcel.ParcelOverlayGrid
import app.linkpoint.core.parcel.ParcelOverlaySnapshot
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.MiniMapZoom
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Canvas as AndroidCanvas

/**
 * Behavioral Robolectric Compose and unit tests verifying that [WorldMinimapOverlay]:
 * - Defers live `cameraYaw` and `agentPosition` reads to the draw/graphics-layer/pointerInput phases.
 * - Throttles integer coordinate header and accessibility updates via `derivedStateOf`.
 * - Caches the 64x64 parcel overlay bitmap keyed on [ParcelOverlaySnapshot.version],
 *   [ParcelOverlaySnapshot.receivedChunkMask], toggle flags, and zoom scale bucket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorldMinimapPerformanceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun drawViewFrame(view: View) {
        composeRule.runOnUiThread {
            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(bmp)
            view.draw(canvas)
            bmp.recycle()
        }
    }

    @Test
    fun cameraYawUpdatesDoNotRecomposeMenuChipsOrHeaderWhileRadarRedraws() {
        val probe = MinimapPerfProbe()
        val agentPosFlow = MutableStateFlow<Vec3?>(Vec3(128.2f, 128.3f, 25f))
        val cameraYawFlow = MutableStateFlow(0f)
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            val agentPosState = agentPosFlow.collectAsState()
            val selfPosState = remember(agentPosState) {
                derivedStateOf { agentPosState.value ?: Vec3(128f, 128f, 25f) }
            }
            val cameraYawState = cameraYawFlow.collectAsState()
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                CompositionLocalProvider(LocalMinimapPerfProbe provides probe) {
                    WorldMinimapOverlay(
                        state = MiniMapState(visible = true, rotateWithCamera = true),
                        selfPosState = selfPosState,
                        selfId = null,
                        cameraYawRadState = cameraYawState,
                        nearbyAvatars = emptyList(),
                        rlvaCanShowMinimap = true,
                        rlvaCanShowLocation = true,
                        onTapWalk = { _, _ -> },
                        onLongPressTeleport = { _, _ -> },
                        onCycleZoom = {},
                        onToggleRotate = {},
                        onClose = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val view = checkNotNull(hostView)
        drawViewFrame(view)
        val initialOverlayCompositions = probe.overlayCompositions
        val initialHeaderCompositions = probe.headerCompositions
        val initialMenuCompositions = probe.menuCompositions
        val initialBottomChipsCompositions = probe.bottomChipsCompositions
        val initialRadarDraws = probe.radarCanvasDraws
        assertTrue("Radar canvas must draw on initial mount", initialRadarDraws >= 1)

        for (i in 1..60) {
            composeRule.runOnUiThread {
                cameraYawFlow.value = i * 0.1f
            }
            composeRule.waitForIdle()
            drawViewFrame(view)
        }

        assertEquals(
            "WorldMinimapOverlay container must recompose 0 times during 60 camera yaw updates",
            0,
            probe.overlayCompositions - initialOverlayCompositions,
        )
        assertEquals(
            "Coordinate header must recompose 0 times during 60 camera yaw updates",
            0,
            probe.headerCompositions - initialHeaderCompositions,
        )
        assertEquals(
            "Overflow menu must recompose 0 times during 60 camera yaw updates",
            0,
            probe.menuCompositions - initialMenuCompositions,
        )
        assertEquals(
            "Bottom chips must recompose 0 times during 60 camera yaw updates",
            0,
            probe.bottomChipsCompositions - initialBottomChipsCompositions,
        )
        assertTrue(
            "Radar canvas must redraw when camera yaw changes (initial=$initialRadarDraws, final=${probe.radarCanvasDraws})",
            probe.radarCanvasDraws > initialRadarDraws,
        )
    }

    @Test
    fun subMeterPositionUpdatesDoNotRecomposeHeaderMenuOrOverlay() {
        val probe = MinimapPerfProbe()
        val agentPosFlow = MutableStateFlow<Vec3?>(Vec3(128.0f, 128.0f, 25.0f))
        val cameraYawFlow = MutableStateFlow(0.5f)
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            val agentPosState = agentPosFlow.collectAsState()
            val selfPosState = remember(agentPosState) {
                derivedStateOf { agentPosState.value ?: Vec3(128f, 128f, 25f) }
            }
            val cameraYawState = cameraYawFlow.collectAsState()
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                CompositionLocalProvider(LocalMinimapPerfProbe provides probe) {
                    WorldMinimapOverlay(
                        state = MiniMapState(visible = true, rotateWithCamera = true),
                        selfPosState = selfPosState,
                        selfId = null,
                        cameraYawRadState = cameraYawState,
                        nearbyAvatars = emptyList(),
                        rlvaCanShowMinimap = true,
                        rlvaCanShowLocation = true,
                        onTapWalk = { _, _ -> },
                        onLongPressTeleport = { _, _ -> },
                        onCycleZoom = {},
                        onToggleRotate = {},
                        onClose = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val view = checkNotNull(hostView)
        drawViewFrame(view)
        val _ = composeRule.onNodeWithText("128, 128").assertIsDisplayed()
        val initialOverlayCompositions = probe.overlayCompositions
        val initialHeaderCompositions = probe.headerCompositions
        val initialMenuCompositions = probe.menuCompositions
        val initialBottomChipsCompositions = probe.bottomChipsCompositions
        val initialRadarDraws = probe.radarCanvasDraws

        // 60 sub-meter updates strictly within [127.6, 128.4] so rounded integer coords stay (128, 128).
        for (i in 1..60) {
            val offset = ((i % 40) - 20) * 0.015f // -0.30f .. +0.285f
            composeRule.runOnUiThread {
                agentPosFlow.value = Vec3(128.0f + offset, 128.0f - offset, 25.0f + offset * 0.5f)
            }
            composeRule.waitForIdle()
            drawViewFrame(view)
        }

        assertEquals(
            "WorldMinimapOverlay container must recompose 0 times on sub-meter movement",
            0,
            probe.overlayCompositions - initialOverlayCompositions,
        )
        assertEquals(
            "Coordinate header must recompose 0 times on sub-meter movement within the same integer meter",
            0,
            probe.headerCompositions - initialHeaderCompositions,
        )
        assertEquals(
            "Overflow menu must recompose 0 times on sub-meter movement",
            0,
            probe.menuCompositions - initialMenuCompositions,
        )
        assertEquals(
            "Bottom chips must recompose 0 times on sub-meter movement",
            0,
            probe.bottomChipsCompositions - initialBottomChipsCompositions,
        )
        assertTrue(
            "Radar canvas must redraw on sub-meter movement",
            probe.radarCanvasDraws > initialRadarDraws,
        )
    }

    @Test
    fun coordinateHeaderUpdatesImmediatelyOnIntegerMeterBoundaryWithoutRecomposingMenu() {
        val probe = MinimapPerfProbe()
        val agentPosFlow = MutableStateFlow<Vec3?>(Vec3(128.2f, 128.1f, 25f))
        val cameraYawFlow = MutableStateFlow(0f)

        composeRule.setContent {
            val agentPosState = agentPosFlow.collectAsState()
            val selfPosState = remember(agentPosState) {
                derivedStateOf { agentPosState.value ?: Vec3(128f, 128f, 25f) }
            }
            val cameraYawState = cameraYawFlow.collectAsState()
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                CompositionLocalProvider(LocalMinimapPerfProbe provides probe) {
                    WorldMinimapOverlay(
                        state = MiniMapState(visible = true),
                        selfPosState = selfPosState,
                        selfId = null,
                        cameraYawRadState = cameraYawState,
                        nearbyAvatars = emptyList(),
                        rlvaCanShowMinimap = true,
                        rlvaCanShowLocation = true,
                        onTapWalk = { _, _ -> },
                        onLongPressTeleport = { _, _ -> },
                        onCycleZoom = {},
                        onToggleRotate = {},
                        onClose = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("128, 128").assertIsDisplayed()
        val initialOverlayCompositions = probe.overlayCompositions
        val initialHeaderCompositions = probe.headerCompositions
        val initialMenuCompositions = probe.menuCompositions
        val initialBottomChipsCompositions = probe.bottomChipsCompositions

        composeRule.runOnUiThread {
            agentPosFlow.value = Vec3(129.1f, 130.2f, 25f)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("129, 130").assertIsDisplayed()
        assertEquals(
            "Coordinate header must recompose once when crossing an integer meter boundary",
            1,
            probe.headerCompositions - initialHeaderCompositions,
        )
        assertEquals(
            "WorldMinimapOverlay container must not recompose when crossing an integer meter boundary",
            0,
            probe.overlayCompositions - initialOverlayCompositions,
        )
        assertEquals(
            "Overflow menu must not recompose when crossing an integer meter boundary",
            0,
            probe.menuCompositions - initialMenuCompositions,
        )
        assertEquals(
            "Bottom chips must not recompose when crossing an integer meter boundary",
            0,
            probe.bottomChipsCompositions - initialBottomChipsCompositions,
        )
    }

    @Test
    fun parcelOverlayGridRunsOncePerSnapshotVersionAndZeroTimesAcrossYawAndPositionFrames() {
        val probe = MinimapPerfProbe()
        val grid = ParcelOverlayGrid()
        val chunk0 = ByteArray(ParcelOverlayGrid.CHUNK_SIZE) { i ->
            val owner = if (i % 2 == 0) ParcelOverlayFlags.OWNER_SELF else ParcelOverlayFlags.OWNER_FOR_SALE
            val lines = if (i % 4 == 0) ParcelOverlayFlags.FLAG_WEST_LINE or ParcelOverlayFlags.FLAG_SOUTH_LINE else 0
            (owner or lines).toByte()
        }
        val _ = grid.applyChunk(0, chunk0)
        var snapshot by mutableStateOf(grid.snapshot())
        val agentPosFlow = MutableStateFlow<Vec3?>(Vec3(128f, 128f, 25f))
        val cameraYawFlow = MutableStateFlow(0f)
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            val agentPosState = agentPosFlow.collectAsState()
            val selfPosState = remember(agentPosState) {
                derivedStateOf { agentPosState.value ?: Vec3(128f, 128f, 25f) }
            }
            val cameraYawState = cameraYawFlow.collectAsState()
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                CompositionLocalProvider(LocalMinimapPerfProbe provides probe) {
                    WorldMinimapOverlay(
                        state = MiniMapState(visible = true, rotateWithCamera = true),
                        selfPosState = selfPosState,
                        selfId = null,
                        cameraYawRadState = cameraYawState,
                        nearbyAvatars = emptyList(),
                        rlvaCanShowMinimap = true,
                        rlvaCanShowLocation = true,
                        onTapWalk = { _, _ -> },
                        onLongPressTeleport = { _, _ -> },
                        onCycleZoom = {},
                        onToggleRotate = {},
                        onClose = {},
                        parcelOverlaySnapshot = snapshot,
                        showPropertyLines = true,
                        showLandOwners = true,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val view = checkNotNull(hostView)
        drawViewFrame(view)
        val _ = composeRule.onNodeWithTag("minimap_parcel_overlay").assertIsDisplayed()
        assertEquals("64x64 parcel grid must render exactly once for initial snapshot version", 1, probe.parcelGridRenders)

        for (i in 1..30) {
            composeRule.runOnUiThread {
                cameraYawFlow.value = i * 0.15f
                agentPosFlow.value = Vec3(128f + i * 0.05f, 128f + i * 0.03f, 25f)
            }
            composeRule.waitForIdle()
            drawViewFrame(view)
        }

        assertEquals(
            "64x64 parcel grid must run 0 additional times across repeated yaw and position frames",
            1,
            probe.parcelGridRenders,
        )

        // Applying a second chunk increments ParcelOverlaySnapshot.version and receivedChunkMask.
        val chunk1 = ByteArray(ParcelOverlayGrid.CHUNK_SIZE) { ParcelOverlayFlags.OWNER_GROUP.toByte() }
        val _ = grid.applyChunk(1, chunk1)
        composeRule.runOnUiThread {
            snapshot = grid.snapshot()
        }
        composeRule.waitForIdle()
        drawViewFrame(view)

        assertEquals(
            "64x64 parcel grid must re-render exactly once when ParcelOverlaySnapshot.version changes",
            2,
            probe.parcelGridRenders,
        )
    }

    @Test
    fun parcelOverlayCacheInvalidatesOnlyWhenKeyInputsChange() {
        val cache = MinimapParcelOverlayCache()
        val density = Density(2f)
        val grid = ParcelOverlayGrid()
        val _ = grid.applyChunk(0, ByteArray(ParcelOverlayGrid.CHUNK_SIZE) { ParcelOverlayFlags.OWNER_SELF.toByte() })
        val snap1 = grid.snapshot()

        val bmp1 = cache.getOrRender(
            snapshot = snap1,
            showLandOwners = true,
            showPropertyLines = true,
            zoomScale = 2f,
            widthPx = 160,
            heightPx = 160,
            density = density,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertNotNull(bmp1)
        assertEquals(1, cache.renderCount)

        // Same key -> cache hit, returns exact same ImageBitmap instance.
        val bmp1Again = cache.getOrRender(
            snapshot = snap1,
            showLandOwners = true,
            showPropertyLines = true,
            zoomScale = 2f,
            widthPx = 160,
            heightPx = 160,
            density = density,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertSame(bmp1, bmp1Again)
        assertEquals(1, cache.renderCount)

        // Toggling showLandOwners invalidates cache.
        val bmpNoOwners = cache.getOrRender(
            snapshot = snap1,
            showLandOwners = false,
            showPropertyLines = true,
            zoomScale = 2f,
            widthPx = 160,
            heightPx = 160,
            density = density,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertNotNull(bmpNoOwners)
        assertEquals(2, cache.renderCount)

        // Changing zoom scale bucket invalidates cache.
        val bmpZoomed = cache.getOrRender(
            snapshot = snap1,
            showLandOwners = false,
            showPropertyLines = true,
            zoomScale = 256f / MiniMapZoom.CLOSE_48M.spanMeters,
            widthPx = 160,
            heightPx = 160,
            density = density,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertNotNull(bmpZoomed)
        assertEquals(3, cache.renderCount)

        // Updating snapshot version/receivedChunkMask invalidates cache.
        val _ = grid.applyChunk(1, ByteArray(ParcelOverlayGrid.CHUNK_SIZE) { ParcelOverlayFlags.OWNER_OTHER.toByte() })
        val snap2 = grid.snapshot()
        val bmpV2 = cache.getOrRender(
            snapshot = snap2,
            showLandOwners = false,
            showPropertyLines = true,
            zoomScale = 256f / MiniMapZoom.CLOSE_48M.spanMeters,
            widthPx = 160,
            heightPx = 160,
            density = density,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertNotNull(bmpV2)
        assertEquals(4, cache.renderCount)
    }

    @Test
    fun tapGestureReadsLatestLivePoseAfterDeferredUpdates() {
        val agentPosFlow = MutableStateFlow<Vec3?>(Vec3(128f, 128f, 25f))
        val cameraYawFlow = MutableStateFlow(0f)
        var tappedX = -1f
        var tappedY = -1f

        composeRule.setContent {
            val agentPosState = agentPosFlow.collectAsState()
            val selfPosState = remember(agentPosState) {
                derivedStateOf { agentPosState.value ?: Vec3(128f, 128f, 25f) }
            }
            val cameraYawState = cameraYawFlow.collectAsState()
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true, rotateWithCamera = false),
                    selfPosState = selfPosState,
                    selfId = null,
                    cameraYawRadState = cameraYawState,
                    nearbyAvatars = emptyList(),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    onTapWalk = { x, y ->
                        tappedX = x
                        tappedY = y
                    },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                )
            }
        }

        composeRule.waitForIdle()

        // Move avatar without recomposing WorldMinimapOverlay, then tap center of minimap canvas.
        composeRule.runOnUiThread {
            agentPosFlow.value = Vec3(160f, 140f, 25f)
            cameraYawFlow.value = 1.2f
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_canvas").performTouchInput {
            click(center)
        }
        composeRule.waitForIdle()

        assertEquals("Tap walk X must use latest live agentPosition", 160f, tappedX, 2f)
        assertEquals("Tap walk Y must use latest live agentPosition", 140f, tappedY, 2f)
    }
}
