package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.WorldStats
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests for persistent 3D World HUD overlays, verifying rendered
 * test tags, >= 48dp touch targets, adaptive widths, and interactive callbacks without reading
 * production Kotlin source files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class WorldHudOverlaysComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun minimapOverlayRendersRequiredTagsTouchTargetsAndHandlesCallbacks() {
        var zoomClicks = 0
        var rotateClicks = 0
        var closeClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = emptyList(),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = { zoomClicks++ },
                    onToggleRotate = { rotateClicks++ },
                    onClose = { closeClicks++ },
                    compact = false,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_minimap_overlay")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(196.dp)
        val _ = composeRule.onNodeWithTag("minimap_canvas").assertExists()

        val closeBtn = composeRule.onNodeWithTag("minimap_close_button")
        val _ = closeBtn.assertHeightIsAtLeast(48.dp)
        val _ = closeBtn.performClick()

        val zoomBtn = composeRule.onNodeWithTag("minimap_zoom_button")
        val _ = zoomBtn.assertHeightIsAtLeast(48.dp)
        val _ = zoomBtn.performClick()

        val rotateBtn = composeRule.onNodeWithTag("minimap_rotate_button")
        val _ = rotateBtn.assertHeightIsAtLeast(48.dp)
        val _ = rotateBtn.performClick()

        composeRule.waitForIdle()
        assertEquals(1, closeClicks)
        assertEquals(1, zoomClicks)
        assertEquals(1, rotateClicks)
    }

    @Test
    fun minimapOverlaySupportsCompactWidthAndCollapsedPillMode() {
        var compact by mutableStateOf(true)
        var collapsed by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true),
                    selfPos = Vec3(64f, 96f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = emptyList(),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                    compact = compact,
                    collapsedToPill = collapsed,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_minimap_overlay")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(168.dp)

        composeRule.runOnUiThread { collapsed = true }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_minimap_overlay")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("minimap_close_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("minimap_canvas").assertDoesNotExist()
    }

    @Test
    fun minimapOverlaySkipsTerrainSubscriptionWhenCollapsedToPillOrBackedByHttpMapServer() {
        val terrainFlow = MutableStateFlow<ImageBitmap?>(null)
        val regionHandle = ((1000L * 256L) shl 32) or (1000L * 256L)
        val region = RegionInfo(name = "Sandbox", access = 13, handle = regionHandle, waterHeight = 20f)
        var collapsed by mutableStateOf(true)
        var mapServerUrl by mutableStateOf<String?>(null)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = emptyList(),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                    collapsedToPill = collapsed,
                    region = region,
                    mapServerUrl = mapServerUrl,
                    terrainTileBitmapFlow = terrainFlow,
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(
            "Collapsed minimap pill must not subscribe to terrainTileBitmapFlow",
            0,
            terrainFlow.subscriptionCount.value,
        )

        composeRule.runOnUiThread { collapsed = false }
        composeRule.waitForIdle()
        assertEquals(
            "Expanded minimap without HTTP map server must subscribe to terrainTileBitmapFlow",
            1,
            terrainFlow.subscriptionCount.value,
        )

        composeRule.runOnUiThread { mapServerUrl = "https://map.example.com" }
        composeRule.waitForIdle()
        assertEquals(
            "Expanded minimap with HTTP map server must not subscribe to terrainTileBitmapFlow",
            0,
            terrainFlow.subscriptionCount.value,
        )
    }

    @Test
    fun waypointAutopilotStripRenders48DpStopButtonAndHidesWhenIdle() {
        var stopClicks = 0
        var state by mutableStateOf<AutoPilotState>(
            AutoPilotState.WalkingTo(
                label = "Plaza",
                targetX = 140f,
                targetY = 140f,
                targetZ = 25f,
                distanceMeters = 17f,
            ),
        )
        var waypoint by mutableStateOf<WaypointTarget?>(WaypointTarget(140f, 140f, 25f, "Plaza"))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WaypointAutopilotStrip(
                    selfPos = Vec3(128f, 128f, 25f),
                    waypoint = waypoint,
                    autoPilotState = state,
                    onStop = { stopClicks++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_autopilot_strip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val stopBtn = composeRule.onNodeWithTag("autopilot_stop_button")
        val _ = stopBtn.assertHeightIsAtLeast(48.dp)
        val _ = stopBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(1, stopClicks)

        composeRule.runOnUiThread {
            state = AutoPilotState.Idle
            waypoint = null
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_autopilot_strip").assertDoesNotExist()
    }

    @Test
    fun performanceMonitorOverlayRespectsDynamicMaxWidthAndCloseTarget() {
        var closed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldPerformanceMonitorOverlay(
                    stats = WorldStats(fps = 60, targetFps = 60, frameTimeMs = 16.6f),
                    vramBudgetMb = 256,
                    preloadTelemetry = PredictivePreloadTelemetry(),
                    diagnosticHudEnabled = false,
                    onDisableOverlay = { closed = true },
                    maxWidth = 164.dp,
                )
            }
        }

        val overlay = composeRule.onNodeWithTag("world_performance_monitor_overlay")
        val _ = overlay.assertIsDisplayed()
        val renderedWidth = overlay.getUnclippedBoundsInRoot().width
        assertTrue(
            "Performance monitor overlay width ($renderedWidth) must clamp within 164.dp",
            renderedWidth <= 165.dp,
        )

        val closeBtn = composeRule.onNodeWithTag("world_perf_overlay_close_button")
        val _ = closeBtn.assertHeightIsAtLeast(48.dp)
        val _ = closeBtn.performClick()
        composeRule.waitForIdle()
        assertTrue("Close button must invoke onDisableOverlay", closed)
    }

    @Test
    fun mcpHudKillSwitchChipAndApprovalCardMeet48DpTargetsAndWireActions() {
        var killClicks = 0
        var extendedId: String? = null
        var decisionChoice: McpApprovalChoice? = null
        val now = System.currentTimeMillis()
        val pending = McpPendingApproval(
            id = "req-1",
            clientName = "TestAgent",
            toolName = "teleport_region",
            toolTitle = "Teleport Region",
            category = McpToolCategory.NAVIGATION,
            argumentsSummary = "Region: Sandbox",
            createdAtMs = now,
            expiresAtMs = now + 60_000L,
            canApproveForSession = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    McpHudKillSwitchChip(
                        killSwitchEngaged = false,
                        pendingCount = 1,
                        onKillSwitch = { killClicks++ },
                        onOpenCenter = {},
                    )
                    McpApprovalOverlayCard(
                        pending = pending,
                        queueCount = 1,
                        onDecision = { _, choice -> decisionChoice = choice },
                        onKillSwitch = { killClicks++ },
                        onExtend = { id -> extendedId = id },
                    )
                }
            }
        }

        val killChip = composeRule.onNodeWithTag("world_mcp_kill_switch_chip")
        val _ = killChip.assertIsDisplayed()
        val _ = killChip.assertHeightIsAtLeast(48.dp)
        val _ = killChip.performClick()

        val _ = composeRule.onNodeWithTag("mcp_approval_card").assertIsDisplayed()
        val extendBtn = composeRule.onNodeWithTag("mcp_extend_button")
        val _ = extendBtn.assertHeightIsAtLeast(48.dp)
        val _ = extendBtn.performClick()

        composeRule.waitForIdle()
        assertEquals(1, killClicks)
        assertEquals("req-1", extendedId)
        assertEquals(null, decisionChoice)
    }

    @Test
    fun worldChatBarAcceptsExternalFeedExpandedState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var expanded by mutableStateOf(false)
        val focusRequester = FocusRequester()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldChatBar(
                    host = app.host,
                    focusRequester = focusRequester,
                    onOpenFullChat = {},
                    feedExpanded = expanded,
                    onFeedExpandedChange = { expanded = it },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_chat_bar").assertExists()
        composeRule.runOnUiThread { expanded = true }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_chat_bar").assertExists()
    }

    @Test
    fun decoupledCameraResetPillEnforces48DpTouchTargetSemanticsAndResetCallback() {
        var camMode by mutableStateOf(CameraMode.ORBIT)
        var focusTarget by mutableStateOf<CameraFocusTarget?>(null)
        var resetClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                DecoupledCameraResetPill(
                    camMode = camMode,
                    focusTarget = focusTarget,
                    onReset = {
                        resetClicks++
                        camMode = CameraMode.ORBIT
                        focusTarget = null
                    },
                )
            }
        }

        // Hidden in coupled ORBIT mode
        composeRule.onNodeWithTag("world_cam_reset_pill").assertDoesNotExist()

        // Shown in FREE_PAN with 48dp touch target and explicit semantics
        composeRule.runOnUiThread { camMode = CameraMode.FREE_PAN }
        composeRule.waitForIdle()
        val panPill = composeRule.onNodeWithTag("world_cam_reset_pill")
        val _ = panPill
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Camera Pan · Reset")
            .assertContentDescriptionContains("Camera Pan · Reset", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Camera pan active"))

        // Shown in FOCUS with named target
        composeRule.runOnUiThread {
            camMode = CameraMode.FOCUS
            focusTarget = CameraFocusTarget(
                fallbackPosition = Vec3(128f, 128f, 24f),
                localId = 101L,
                displayName = "Maya Chen",
            )
        }
        composeRule.waitForIdle()
        val followPill = composeRule.onNodeWithTag("world_cam_reset_pill")
        val _ = followPill
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Following Maya Chen · Reset")
            .assertContentDescriptionContains("Following Maya Chen · Reset", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Following Maya Chen"))

        // Tapping pill invokes onReset and hides pill
        val _ = followPill.performClick()
        composeRule.waitForIdle()
        assertEquals(1, resetClicks)
        composeRule.onNodeWithTag("world_cam_reset_pill").assertDoesNotExist()

        // Shown in FOCUS without target name as Free Orbit
        composeRule.runOnUiThread {
            camMode = CameraMode.FOCUS
            focusTarget = null
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_cam_reset_pill")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Free Orbit · Reset")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Free orbit active"))
    }
}
