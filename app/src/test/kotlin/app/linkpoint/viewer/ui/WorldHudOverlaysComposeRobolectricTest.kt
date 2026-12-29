package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.diagnostics.AssetFetcherTelemetry
import app.linkpoint.core.diagnostics.AssetPipelineTelemetry
import app.linkpoint.core.diagnostics.NetworkTelemetry
import app.linkpoint.core.diagnostics.TextureStreamerTelemetry
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ProjectedWorldLabelKind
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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
    fun performanceMonitorOverlayDisplaysMeasuredPacingPhasesDrawLoadAndMemoryRows() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldPerformanceMonitorOverlay(
                    stats = WorldStats(
                        fps = 58,
                        targetFps = 60,
                        frameTimeMs = 17.2f,
                        p50FrameMs = 16.4f,
                        p95FrameMs = 21.8f,
                        p99FrameMs = 28.5f,
                        cpuFrameMs = 6.2f,
                        gpuFrameMs = 9.7f,
                        jankFrames = 4,
                        frameSampleCount = 120,
                        jankPercent = 3.3f,
                        uiToSwapMs = 11.4f,
                        frameMetricsActive = true,
                        syncPhaseMs = 2.1f,
                        avatarSkinPhaseMs = 1.4f,
                        uiPhaseMs = 0.8f,
                        swapPhaseMs = 3.6f,
                        drawCalls = 312,
                        triangleCount = 148_500,
                        textureMemoryMb = 96,
                        geometryMemoryMb = 44,
                        shadowBufferMemoryMb = 8,
                        trackedGpuMemoryMb = 148,
                        nativePssMb = 185,
                        graphicsPssMb = 142,
                        totalPssMb = 420,
                    ),
                    vramBudgetMb = 256,
                    preloadTelemetry = PredictivePreloadTelemetry(),
                    diagnosticHudEnabled = false,
                    onDisableOverlay = {},
                    maxWidth = 220.dp,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_perf_overlay_pacing_row")
            .assertIsDisplayed()
            .assertTextContains("16.4", substring = true)
            .assertTextContains("21.8", substring = true)
            .assertTextContains("28.5", substring = true)
            .assertTextContains("4", substring = true)
            .assertTextContains("3.3%", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_cpu_gpu_row")
            .assertIsDisplayed()
            .assertTextContains("6.2", substring = true)
            .assertTextContains("9.7", substring = true)
            .assertTextContains("11.4", substring = true)
            .assertTextContains("FrameMetrics", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_phases_row")
            .assertIsDisplayed()
            .assertTextContains("2.1", substring = true)
            .assertTextContains("1.4", substring = true)
            .assertTextContains("0.8", substring = true)
            .assertTextContains("3.6", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_draw_load_row")
            .assertIsDisplayed()
            .assertTextContains("312", substring = true)
            .assertTextContains("148.5", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_memory_row")
            .assertIsDisplayed()
            .assertTextContains("148", substring = true)
            .assertTextContains("T:96", substring = true)
            .assertTextContains("G:44", substring = true)
            .assertTextContains("S:8", substring = true)
            .assertTextContains("185", substring = true)
            .assertTextContains("142", substring = true)
            .assertTextContains("420", substring = true)
    }

    @Test
    fun performanceMonitorOverlayFormatsUnmeasuredTelemetryWithEmDash() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldPerformanceMonitorOverlay(
                    stats = WorldStats(),
                    vramBudgetMb = 256,
                    preloadTelemetry = PredictivePreloadTelemetry(),
                    diagnosticHudEnabled = false,
                    onDisableOverlay = {},
                    maxWidth = 220.dp,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_perf_overlay_pacing_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_cpu_gpu_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
            .assertTextContains("Fallback", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_phases_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_draw_load_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)

        val _ = composeRule.onNodeWithTag("world_perf_overlay_memory_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
    }

    @Test
    fun performanceMonitorOverlayCollapsibleAssetAndNetworkSectionsExpandLiveTelemetry() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldPerformanceMonitorOverlay(
                    stats = WorldStats(fps = 60, targetFps = 60, frameTimeMs = 16.6f),
                    vramBudgetMb = 256,
                    preloadTelemetry = PredictivePreloadTelemetry(),
                    diagnosticHudEnabled = false,
                    onDisableOverlay = {},
                    maxWidth = 260.dp,
                    assetTelemetry = AssetPipelineTelemetry(
                        textures = AssetFetcherTelemetry(
                            ramHits = 80,
                            diskHits = 10,
                            misses = 10,
                            httpErrors = 1,
                            activeHttpRequests = 2,
                            decodeCount = 10,
                            decodeAvgMs = 4.5f,
                            decodeMaxMs = 11.0f,
                            decodeLastMs = 3.0f,
                        ),
                        meshes = AssetFetcherTelemetry(
                            ramHits = 20,
                            diskHits = 5,
                            misses = 5,
                            decodeCount = 5,
                            decodeAvgMs = 2.2f,
                            decodeMaxMs = 5.0f,
                            decodeLastMs = 2.0f,
                        ),
                        materials = AssetFetcherTelemetry(
                            ramHits = 10,
                            decodeCount = 3,
                            decodeAvgMs = 0.8f,
                            decodeMaxMs = 1.2f,
                            decodeLastMs = 0.7f,
                        ),
                    ),
                    streamerStats = TextureStreamerTelemetry(
                        queuedCount = 7,
                        activeCount = 2,
                        readyForGpuCount = 14,
                        readyForGpuBytes = 4L * 1024L * 1024L,
                        failedStreams = 1,
                        asyncStreamsCompleted = 42,
                    ),
                    networkTelemetry = NetworkTelemetry(
                        udpInKbps = 128.4f,
                        udpOutKbps = 24.6f,
                        packetsSent = 500,
                        packetsReceived = 800,
                        packetsResent = 4,
                        packetsLost = 1,
                        packetLossRatio = 0.002f,
                        windowPacketLossRatio = 0.015f,
                        bytesOut = 50_000,
                        bytesIn = 240_000,
                        pingRttMs = 48,
                        eventQueuePollCount = 12,
                        eventQueueLastPollMs = 140,
                        eventQueueAvgPollMs = 185.5f,
                        eventQueueMaxPollMs = 420,
                    ),
                    simTelemetry = SimTelemetry(
                        timeDilation = 0.99f,
                        simFps = 44.8f,
                        physicsFps = 45.0f,
                        activeAgents = 18,
                        activeScripts = 320,
                        pingRttMs = 48,
                        updatedAtMs = 1_735_000_000_000L,
                    ),
                )
            }
        }

        // Both sections start collapsed by default with >= 48dp touch targets.
        val assetToggle = composeRule.onNodeWithTag("world_perf_overlay_asset_toggle")
        val _ = assetToggle.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("world_perf_overlay_asset_section").assertDoesNotExist()

        val networkToggle = composeRule.onNodeWithTag("world_perf_overlay_network_toggle")
        val _ = networkToggle.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("world_perf_overlay_network_section").assertDoesNotExist()

        // Expand Asset Pipeline section and verify live telemetry rows.
        val _ = assetToggle.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_section").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_decode_row")
            .assertIsDisplayed()
            .assertTextContains("4.5", substring = true)
            .assertTextContains("2.2", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_cache_row")
            .assertIsDisplayed()
            .assertTextContains("15", substring = true)
            .assertTextContains("2", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_streamer_row")
            .assertIsDisplayed()
            .assertTextContains("7", substring = true)
            .assertTextContains("14", substring = true)
            .assertTextContains("4.0", substring = true)

        // Expand Network & Simulator section and verify live telemetry rows.
        val _ = networkToggle.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_section").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_udp_row")
            .assertIsDisplayed()
            .assertTextContains("128.4", substring = true)
            .assertTextContains("24.6", substring = true)
            .assertTextContains("1.5%", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_eq_row")
            .assertIsDisplayed()
            .assertTextContains("48", substring = true)
            .assertTextContains("140", substring = true)
            .assertTextContains("420", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_sim_row")
            .assertIsDisplayed()
            .assertTextContains("44.8", substring = true)
            .assertTextContains("0.99", substring = true)
            .assertTextContains("18", substring = true)
            .assertTextContains("320", substring = true)
    }

    @Test
    fun performanceMonitorOverlayAssetAndNetworkSectionsFallbackToEmDashWhenUnmeasured() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldPerformanceMonitorOverlay(
                    stats = WorldStats(),
                    vramBudgetMb = 256,
                    preloadTelemetry = PredictivePreloadTelemetry(),
                    diagnosticHudEnabled = false,
                    onDisableOverlay = {},
                    maxWidth = 260.dp,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_toggle").performClick()
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_toggle").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_decode_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_cache_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_asset_streamer_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_udp_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_eq_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("world_perf_overlay_network_sim_row")
            .assertIsDisplayed()
            .assertTextContains("—", substring = true)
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

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun compactWorldChatBarPreserves180DpInputWidthAndProvidesOverflowTranslateAndSend() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val focusRequester = FocusRequester()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(
                    modifier = Modifier
                        .width(360.dp)
                        .padding(horizontal = 8.dp),
                ) {
                    WorldChatBar(
                        host = app.host,
                        focusRequester = focusRequester,
                        onOpenFullChat = {},
                        compactLayout = true,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val inputBounds = composeRule.onNodeWithTag("world_chat_input").getUnclippedBoundsInRoot()
        assertTrue(
            "Compact WorldChatBar input width (${inputBounds.width}) must be >= 180.dp on 360.dp phone",
            inputBounds.width >= 180.dp,
        )

        // Secondary actions collapse into compact overflow menu with >= 48dp target
        val overflowToggle = composeRule.onNodeWithTag("world_chat_overflow_toggle")
        val _ = overflowToggle.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_chat_overflow_menu").assertIsDisplayed()
        val translateItem = composeRule.onNodeWithTag("world_chat_translate_toggle")
        val _ = translateItem.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        // Active outgoing translation banner remains visible in compact mode
        val _ = composeRule.onNodeWithTag("chat_outgoing_translation_preview").assertIsDisplayed()

        // Typing reveals the 48dp send button in the trailing slot
        composeRule.onNodeWithTag("world_chat_input").performTextInput("Hello world")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_chat_send").assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun minimapCompactHeaderStacksCoordinatesAboveButtonsAt2xFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(modifier = Modifier.width(320.dp)) {
                        WorldMinimapOverlay(
                            state = MiniMapState(visible = true),
                            selfPos = Vec3(256f, 256f, 25f),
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
                            compact = true,
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val coordsBounds = composeRule.onNodeWithTag("minimap_coords_label").getUnclippedBoundsInRoot()
        val menuBounds = composeRule.onNodeWithTag("minimap_menu_button").getUnclippedBoundsInRoot()
        val closeBounds = composeRule.onNodeWithTag("minimap_close_button").getUnclippedBoundsInRoot()

        assertTrue(
            "Stacked coordinate label width (${coordsBounds.width}) must be >= 140.dp instead of crushed 56.dp",
            coordsBounds.width >= 140.dp,
        )
        assertTrue(
            "Coordinate label (${coordsBounds.bottom}) must sit above header buttons (${menuBounds.top})",
            coordsBounds.bottom <= menuBounds.top,
        )
        assertTrue("Close button must preserve >= 48.dp touch target", closeBounds.width >= 48.dp && closeBounds.height >= 48.dp)
    }

    @Test
    fun contextualFireButtonExpandsGracefullyAt2xFontScaleWithoutClipping() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    ContextualFireButton(
                        pressed = false,
                        onPressedChanged = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val bounds = composeRule.onNodeWithTag("world_fire_button").getUnclippedBoundsInRoot()
        assertTrue("Fire button width (${bounds.width}) must be >= 64.dp", bounds.width >= 64.dp)
        assertTrue("Fire button height (${bounds.height}) must be >= 64.dp", bounds.height >= 64.dp)
    }

    @Test
    fun themedFlowActionRowWrapsButtonsOntoMultipleLinesAt320DpWidthAnd2xFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(modifier = Modifier.width(320.dp)) {
                        ThemedFlowActionRow {
                            ThemedButton(
                                onClick = {},
                                modifier = Modifier.defaultMinSize(minWidth = 120.dp, minHeight = 48.dp).testTag("flow_btn_1"),
                            ) { Text("Owner Profile") }
                            ThemedButton(
                                onClick = {},
                                modifier = Modifier.defaultMinSize(minWidth = 120.dp, minHeight = 48.dp).testTag("flow_btn_2"),
                            ) { Text("Activate Tag") }
                            ThemedButton(
                                onClick = {},
                                modifier = Modifier.defaultMinSize(minWidth = 120.dp, minHeight = 48.dp).testTag("flow_btn_3"),
                            ) { Text("Group Chat") }
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val btn1 = composeRule.onNodeWithTag("flow_btn_1").getUnclippedBoundsInRoot()
        val btn3 = composeRule.onNodeWithTag("flow_btn_3").getUnclippedBoundsInRoot()
        assertTrue("Button 1 right (${btn1.right}) must stay within 320.dp", btn1.right <= 320.dp)
        assertTrue("Button 3 right (${btn3.right}) must stay within 320.dp", btn3.right <= 320.dp)
        assertTrue(
            "Third button (${btn3.top}) must wrap onto a subsequent line below first button (${btn1.bottom})",
            btn3.top >= btn1.bottom,
        )
    }

    @Test
    fun worldModeBannersWrapActionsWithin320DpWidthAt2xFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Column(modifier = Modifier.width(320.dp)) {
                        HudAdjustModeBanner(
                            activeHudLabel = "Long HUD Attachment Name",
                            hudScalePercent = 125,
                            onReset = {},
                            onDone = {},
                        )
                        DiagnosticPickModeBanner(
                            onInspectReticle = {},
                            onCancel = {},
                        )
                        RenderFallbackModeBanner(
                            fallbackMessage = "Vulkan device unavailable; running OpenGL ES 3.2 fallback.",
                            onOpenSettings = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        for (tag in listOf(
            "world_hud_adjust_bar",
            "world_hud_adjust_reset",
            "world_hud_adjust_done",
            "world_diagnostic_pick_banner",
            "world_diagnostic_pick_reticle",
            "world_diagnostic_pick_cancel",
            "render_fallback_banner",
            "render_fallback_settings_button",
            "render_fallback_dismiss_button",
        )) {
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag right (${bounds.right}) must stay within 320.dp", bounds.right <= 320.dp)
        }
    }

    @Test
    fun projectedWorldLabelOverlayDefersEmptyStateToDrawAndHandlesLiveUpdatesAndThemeSwitch() {
        val labelsFlow = MutableStateFlow<List<ProjectedWorldLabel>>(emptyList())
        var visible by mutableStateOf(false)
        var allowAvatarNames by mutableStateOf(true)
        var palette by mutableStateOf(Palettes.byKey("ink"))

        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                ProjectedWorldLabelOverlay(
                    labelsFlow = labelsFlow,
                    visible = visible,
                    allowAvatarNames = allowAvatarNames,
                )
            }
        }

        // Hidden when visible == false.
        composeRule.onNodeWithTag("world_projected_label_overlay").assertDoesNotExist()

        // Canvas remains mounted even when labelsFlow is empty (empty check deferred to draw phase).
        composeRule.runOnUiThread { visible = true }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_projected_label_overlay").assertExists()

        // Emit avatar nameplate + hover text (including low-alpha and zero-alpha hover text).
        labelsFlow.value = listOf(
            ProjectedWorldLabel(
                localId = 1L,
                kind = ProjectedWorldLabelKind.AVATAR_NAMEPLATE,
                text = "Maya Chen",
                secondaryText = "8.4 m",
                screenX = 240f,
                screenY = 320f,
                distanceMeters = 8.4f,
            ),
            ProjectedWorldLabel(
                localId = 2L,
                kind = ProjectedWorldLabelKind.HOVER_TEXT,
                text = "Welcome to Linkpoint",
                screenX = 480f,
                screenY = 400f,
                distanceMeters = 5.0f,
                textColorArgb = 0x20FFC640,
            ),
            ProjectedWorldLabel(
                localId = 3L,
                kind = ProjectedWorldLabelKind.HOVER_TEXT,
                text = "Hidden script text",
                screenX = 500f,
                screenY = 420f,
                distanceMeters = 6.0f,
                textColorArgb = 0x00FFFFFF,
            ),
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_projected_label_overlay").assertExists()

        // Simulate 30 Hz coordinate update, theme switch, and avatar nameplate toggle.
        labelsFlow.value = labelsFlow.value.map { it.copy(screenX = it.screenX + 2f, screenY = it.screenY - 1f) }
        composeRule.runOnUiThread {
            palette = Palettes.byKey("retro_os")
            allowAvatarNames = false
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_projected_label_overlay").assertExists()
    }

    @Test
    fun wornHudPanelShowsFrontIndicatorAnd48DpFrontButtonForCoveredVisibleHuds() {
        val hudAlpha = HudOption(
            localId = 101L,
            pointId = 31,
            pointName = "HUD Center",
            label = "Alpha HUD",
        )
        val hudBeta = HudOption(
            localId = 102L,
            pointId = 32,
            pointName = "HUD Top",
            label = "Beta HUD",
        )
        val hudHidden = HudOption(
            localId = 103L,
            pointId = 33,
            pointName = "HUD Bottom",
            label = "Hidden HUD",
        )
        var visibleHudIds by mutableStateOf(listOf(101L, 102L))
        var canShowHuds by mutableStateOf(true)
        val promotedIds = mutableListOf<Long>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornHudPanel(
                    wornHuds = listOf(hudAlpha, hudBeta, hudHidden),
                    visibleHudIds = visibleHudIds,
                    detachedHuds = emptyList(),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { false },
                    hasSharedMedia = { false },
                    statusMessage = null,
                    statusIsError = false,
                    canShowHuds = canShowHuds,
                    onShowAll = {},
                    onHideAll = {},
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = {},
                    onBringHudToFront = { option ->
                        promotedIds += option.localId
                        visibleHudIds = visibleHudIds.filterNot { it == option.localId } + option.localId
                    },
                    onOpenHudMedia = {},
                    onAdjustHud = {},
                    onDetachHud = {},
                    onReattachHud = {},
                    onClose = {},
                )
            }
        }

        // Alpha (background visible) shows 48dp Front button; Beta (front-most) shows Front badge in metadata; Hidden shows neither.
        val alphaFrontBtn = composeRule.onNodeWithTag("world_hud_front_101")
        val _ = alphaFrontBtn
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Bring Alpha HUD to front", substring = true)
        composeRule.onNodeWithTag("world_hud_front_102").assertDoesNotExist()
        composeRule.onNodeWithTag("world_hud_front_103").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("world_hud_meta_102")
            .performScrollTo()
            .assertTextContains("Front", substring = true)

        // Tapping Front on Alpha promotes Alpha to front and swaps the Front button to Beta.
        val _ = alphaFrontBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(101L), promotedIds)
        composeRule.onNodeWithTag("world_hud_front_101").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("world_hud_front_102")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("world_hud_meta_101")
            .performScrollTo()
            .assertTextContains("Front", substring = true)

        // When only one HUD is visible, no Front button is rendered.
        composeRule.runOnUiThread { visibleHudIds = listOf(101L) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_hud_front_101").assertDoesNotExist()
        composeRule.onNodeWithTag("world_hud_front_102").assertDoesNotExist()

        // When RLVa disables HUD visibility (canShowHuds = false), no Front button is rendered.
        composeRule.runOnUiThread {
            visibleHudIds = listOf(101L, 102L)
            canShowHuds = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_hud_front_101").assertDoesNotExist()
        composeRule.onNodeWithTag("world_hud_front_102").assertDoesNotExist()
    }
}
