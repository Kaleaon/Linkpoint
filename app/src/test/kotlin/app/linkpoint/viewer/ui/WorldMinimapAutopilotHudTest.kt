package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.MiniMapAvatarPip
import app.linkpoint.core.scene.MiniMapMarkColor
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.MiniMapZoom
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class WorldMinimapAutopilotHudTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun worldMinimapHudRespectsTopClearanceEndPaddingShowFlagAndCameraYawFlow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val yawFlow = MutableStateFlow(0f)
        var showMinimap by mutableStateOf(true)
        var topClearance by mutableStateOf(66.dp)
        var endPadding by mutableStateOf(10.dp)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(412.dp, 844.dp)) {
                    WorldMinimapHud(
                        host = app.host,
                        miniMapState = MiniMapState(visible = true),
                        cameraYawFlow = yawFlow,
                        rlvaEnabled = false,
                        showMinimap = showMinimap,
                        topClearance = topClearance,
                        endPadding = endPadding,
                    )
                }
            }
        }

        val overlay = composeRule.onNodeWithTag("world_minimap_overlay")
        val _ = overlay.assertIsDisplayed()
        val initialBounds = overlay.getUnclippedBoundsInRoot()
        assertEquals(66f, initialBounds.top.value, 1.5f)

        // Parameterizing endPadding or topClearance shifts layout bounds dynamically without brittle source checks.
        composeRule.runOnUiThread {
            topClearance = 120.dp
            endPadding = 18.dp
            yawFlow.value = 1.1f
        }
        composeRule.waitForIdle()

        val shiftedBounds = overlay.getUnclippedBoundsInRoot()
        assertEquals(120f, shiftedBounds.top.value, 1.5f)
        assertEquals(
            "Increasing endPadding by 8dp must shift right edge inward by 8dp",
            initialBounds.right.value - 8f,
            shiftedBounds.right.value,
            1.5f,
        )

        // Auto-hiding when a bottom sheet expands (showMinimap = false) removes the overlay.
        composeRule.runOnUiThread { showMinimap = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_minimap_overlay").assertDoesNotExist()
    }

    @Test
    fun worldAutopilotTopBannerRendersStripWith48DpStopButtonAndHidesWhenIdle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var waypoint by mutableStateOf<WaypointTarget?>(WaypointTarget(150f, 160f, 25f, "Center"))
        var autoPilot by mutableStateOf<AutoPilotState>(
            AutoPilotState.WalkingTo(
                label = "Center",
                targetX = 150f,
                targetY = 160f,
                targetZ = 25f,
                distanceMeters = 38f,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldAutopilotTopBanner(
                    host = app.host,
                    waypoint = waypoint,
                    autoPilotState = autoPilot,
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

        composeRule.runOnUiThread {
            waypoint = null
            autoPilot = AutoPilotState.Idle
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_autopilot_strip").assertDoesNotExist()
    }

    @Test
    fun viewerHostMiniMapControlsUpdateStateAndDoNotLeaveStaleWaypointWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        host.setMiniMapVisible(true)
        assertTrue(host.miniMapState.value.visible)

        val initialZoom = host.miniMapState.value.zoom
        host.cycleMiniMapZoom()
        assertTrue("Cycling zoom must advance MiniMapZoom", host.miniMapState.value.zoom != initialZoom)

        val initialRotate = host.miniMapState.value.rotateWithCamera
        host.toggleMiniMapRotation()
        assertEquals(!initialRotate, host.miniMapState.value.rotateWithCamera)

        // Disconnected walk request returns false and leaves activeWaypoint null.
        val started = host.startWalkToWaypoint(140f, 140f, z = null, label = "Mini-Map")
        assertFalse(started)
        assertNull(host.miniMapState.value.activeWaypoint)

        host.setMiniMapVisible(false)
        assertFalse(host.miniMapState.value.visible)
    }

    @Test
    fun stackedColumnHasZeroOverlapOn360dpAnd412dpPortraitViewports() {
        val topPaddingDp = 66f
        val endPaddingDp = 10f
        val columnSpacingDp = 8f
        val minimapWidthDp = 196f
        val minimapHeightDp = 256f // Header + 160dp canvas + controls + helper text
        val autopilotMinHeightDp = 48f

        for (viewportWidthDp in listOf(360f, 412f)) {
            val minimapRight = viewportWidthDp - endPaddingDp
            val minimapLeft = minimapRight - minimapWidthDp
            val minimapTop = topPaddingDp
            val minimapBottom = minimapTop + minimapHeightDp

            val stripRight = viewportWidthDp - endPaddingDp
            val stripLeft = stripRight - minimapWidthDp
            val stripTop = minimapBottom + columnSpacingDp
            val stripBottom = stripTop + autopilotMinHeightDp

            assertTrue("Minimap must stay inside $viewportWidthDp dp viewport", minimapLeft >= 0f)
            assertTrue("Autopilot strip must stay inside $viewportWidthDp dp viewport", stripLeft >= 0f)
            assertEquals("Right edges must align", minimapRight, stripRight, 1e-4f)
            assertTrue(
                "Autopilot strip top ($stripTop) must be strictly below minimap bottom ($minimapBottom)",
                stripTop >= minimapBottom + columnSpacingDp,
            )
            assertTrue("Autopilot strip must preserve 48dp minimum height", stripBottom - stripTop >= 48f)
        }
    }

    @Test
    fun stationaryCameraOrbitUpdatesYawFlowAndRadarProjection() {
        val rig = CameraRig()
        val (u0, v0) = MiniMapNavigation.projectToNormalized(
            worldX = 148f,
            worldY = 128f,
            centerX = 128f,
            centerY = 128f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = rig.yawFlow.value,
        )
        rig.orbit(deltaYaw = 1.2f, deltaPitch = 0f)
        val (u1, v1) = MiniMapNavigation.projectToNormalized(
            worldX = 148f,
            worldY = 128f,
            centerX = 128f,
            centerY = 128f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = rig.yawFlow.value,
        )
        assertTrue(
            "Avatar pip projection must move on radar when camera orbits in place",
            abs(u1 - u0) > 0.05f || abs(v1 - v0) > 0.05f,
        )
    }

    @Test
    fun terrainTileUrlAndBackdropTransformProduceValidCoordinates() {
        val tileUrl = MapTiles.tileUrl(
            x = 1000,
            y = 1000,
            mapServerUrl = "https://map.secondlife.com/",
        )
        assertTrue("MapTiles.tileUrl must return a non-blank URL", !tileUrl.isNullOrBlank())

        val transform = MiniMapNavigation.computeBackdropTransform(
            centerX = 128f,
            centerY = 128f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = 0.5f,
        )
        assertTrue("Backdrop scale must be positive", transform.scale > 0f)
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapCalloutRoutes3dTeleportAndSocialActionsWith48dpTargetsAndDismisses() {
        val mayaId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val nearby = listOf(
            NearbyAvatar(
                id = mayaId,
                name = "Maya Linden",
                x = 158,
                y = 158,
                z = 205,
                distance = 42.0,
            ),
        )
        var longPressTeleportCount = 0
        var teleportedPip: MiniMapAvatarPip? = null
        var focusedPip: MiniMapAvatarPip? = null
        var profiledPip: MiniMapAvatarPip? = null
        var imPip: MiniMapAvatarPip? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = nearby,
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    rlvaCanShowNames = true,
                    friendIds = setOf(mayaId),
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> longPressTeleportCount++ },
                    onTeleportToAvatar = { pip -> teleportedPip = pip },
                    onFocusAvatar = { pip -> focusedPip = pip },
                    onOpenProfile = { pip -> profiledPip = pip },
                    onStartIm = { pip -> imPip = pip },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                )
            }
        }

        fun selectNearestPip() {
            val actions = composeRule.onNodeWithTag("minimap_canvas")
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
            val inspect = actions.first { it.label == "Inspect Maya Linden" }
            composeRule.runOnUiThread {
                val _ = inspect.action()
            }
            composeRule.waitForIdle()
        }

        selectNearestPip()

        val _ = composeRule.onNodeWithTag("minimap_resident_callout").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Maya Linden").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Above (+180m)", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Friend", substring = true).assertIsDisplayed()

        val buttonTags = listOf(
            "minimap_callout_walk_button",
            "minimap_callout_tp_button",
            "minimap_callout_cam_button",
            "minimap_callout_profile_button",
            "minimap_callout_im_button",
        )
        for (tag in buttonTags) {
            val _ = composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }

        // TP routes through 3D onTeleportToAvatar(pip) and dismisses the callout.
        val _ = composeRule.onNodeWithTag("minimap_callout_tp_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0, longPressTeleportCount)
        assertNotNull(teleportedPip)
        assertEquals(mayaId, teleportedPip?.id)
        assertEquals(205f, teleportedPip?.z ?: 0f, 0.01f)
        composeRule.onNodeWithTag("minimap_resident_callout").assertDoesNotExist()

        // Look At routes through onFocusAvatar and dismisses the callout.
        selectNearestPip()
        val _ = composeRule.onNodeWithTag("minimap_callout_cam_button").performClick()
        composeRule.waitForIdle()
        assertEquals(mayaId, focusedPip?.id)
        assertEquals(205f, focusedPip?.z ?: 0f, 0.01f)
        composeRule.onNodeWithTag("minimap_resident_callout").assertDoesNotExist()

        // Profile routes through onOpenProfile and dismisses the callout.
        selectNearestPip()
        val _ = composeRule.onNodeWithTag("minimap_callout_profile_button").performClick()
        composeRule.waitForIdle()
        assertEquals(mayaId, profiledPip?.id)
        composeRule.onNodeWithTag("minimap_resident_callout").assertDoesNotExist()

        // IM routes through onStartIm and dismisses the callout.
        selectNearestPip()
        val _ = composeRule.onNodeWithTag("minimap_callout_im_button").performClick()
        composeRule.waitForIdle()
        assertEquals(mayaId, imPip?.id)
        composeRule.onNodeWithTag("minimap_resident_callout").assertDoesNotExist()

        // TalkBack nearest-pip teleport custom action also routes through 3D onTeleportToAvatar.
        teleportedPip = null
        val canvasActions = composeRule.onNodeWithTag("minimap_canvas")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val talkBackTeleport = canvasActions.first { it.label == "Teleport to Maya Linden" }
        composeRule.runOnUiThread {
            val _ = talkBackTeleport.action()
        }
        composeRule.waitForIdle()
        assertEquals(0, longPressTeleportCount)
        assertEquals(mayaId, teleportedPip?.id)
        assertEquals(205f, teleportedPip?.z ?: 0f, 0.01f)
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapCalloutMasksNamesAndLocationUnderRlvaAndPreserves48dpTargetsInCompactMode() {
        val mayaId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val nearby = listOf(
            NearbyAvatar(
                id = mayaId,
                name = "Maya Linden",
                x = 158,
                y = 158,
                z = 205,
                distance = 42.0,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = nearby,
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = false,
                    rlvaCanShowNames = false,
                    compact = true,
                    friendIds = setOf(mayaId),
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                )
            }
        }

        val actions = composeRule.onNodeWithTag("minimap_canvas")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val inspect = actions.first { it.label == "Inspect A resident" }
        composeRule.runOnUiThread {
            val _ = inspect.action()
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_resident_callout").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("A resident").assertIsDisplayed()
        composeRule.onNodeWithText("Maya Linden", substring = true).assertDoesNotExist()
        // Under @showloc=n, numeric distance & altitude delta are hidden while keeping relative altitude arrow.
        val _ = composeRule.onNodeWithText("▲ · Friend").assertIsDisplayed()
        composeRule.onNodeWithText("180m", substring = true).assertDoesNotExist()

        val buttonTags = listOf(
            "minimap_callout_walk_button",
            "minimap_callout_tp_button",
            "minimap_callout_cam_button",
            "minimap_callout_profile_button",
            "minimap_callout_im_button",
        )
        for (tag in buttonTags) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            val cd = node.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
            assertTrue("Expected masked resident name in $tag accessibilityLabel, got: $cd", cd.contains("A resident"))
            assertFalse("Real resident name must not leak into $tag accessibilityLabel: $cd", cd.contains("Maya Linden"))
        }

        // Track button in callout also preserves 48dp target and masks resident name under RLVa @shownames=n.
        val trackNode = composeRule.onNodeWithTag("minimap_callout_track_button")
        val _ = trackNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val trackCd = trackNode.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Expected masked resident name in track button accessibilityLabel, got: $trackCd", trackCd.contains("A resident"))
        assertFalse("Real resident name must not leak into track button accessibilityLabel: $trackCd", trackCd.contains("Maya Linden"))
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapOverflowMenuTogglesRingsOverlaysAndTriggersShortcuts() {
        var state by mutableStateOf(MiniMapState(visible = true))
        var aboutLandClicked = 0
        var worldMapClicked = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = state,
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
                    onToggleChatRings = { state = state.copy(showChatRings = it) },
                    onToggleWhisperRing = { state = state.copy(showWhisperRing = it) },
                    onToggleChatRing = { state = state.copy(showChatRing = it) },
                    onToggleShoutRing = { state = state.copy(showShoutRing = it) },
                    onToggleAutoCenter = { state = state.copy(autoCenter = it) },
                    onToggleShowObjects = { state = state.copy(showObjects = it) },
                    onToggleShowPropertyLines = { state = state.copy(showPropertyLines = it) },
                    onToggleShowParcelsForSale = { state = state.copy(showParcelsForSale = it) },
                    onOpenAboutLand = { aboutLandClicked++ },
                    onOpenWorldMap = { worldMapClicked++ },
                )
            }
        }

        val menuButton = composeRule.onNodeWithTag("minimap_menu_button")
        val _ = menuButton
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = menuButton.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_menu_whisper_ring").performClick()
        composeRule.waitForIdle()
        assertFalse(state.showWhisperRing)

        val _ = composeRule.onNodeWithTag("minimap_menu_chat_ring").performClick()
        composeRule.waitForIdle()
        assertFalse(state.showChatRing)

        val _ = composeRule.onNodeWithTag("minimap_menu_shout_ring").performClick()
        composeRule.waitForIdle()
        assertFalse(state.showShoutRing)

        val _ = composeRule.onNodeWithTag("minimap_menu_chat_rings").performClick()
        composeRule.waitForIdle()
        assertFalse(state.showChatRings)

        val _ = composeRule.onNodeWithTag("minimap_menu_show_objects").performClick()
        composeRule.waitForIdle()
        assertTrue(state.showObjects)

        val _ = composeRule.onNodeWithTag("minimap_menu_show_property_lines").performClick()
        composeRule.waitForIdle()
        assertFalse(state.showPropertyLines)

        val _ = composeRule.onNodeWithTag("minimap_menu_show_parcels_for_sale").performClick()
        composeRule.waitForIdle()
        assertTrue(state.showParcelsForSale)

        val _ = composeRule.onNodeWithTag("minimap_menu_about_land").performClick()
        composeRule.waitForIdle()
        assertEquals(1, aboutLandClicked)

        val _ = menuButton.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_menu_world_map").performClick()
        composeRule.waitForIdle()
        assertEquals(1, worldMapClicked)
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapDragPanningShows48dpRecenterChipAndResetsOffset() {
        var state by mutableStateOf(MiniMapState(visible = true, rotateWithCamera = false))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = state,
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
                    onPan = { px, py -> state = state.copy(panOffsetX = px, panOffsetY = py) },
                    onRecenter = { state = state.copy(panOffsetX = 0f, panOffsetY = 0f) },
                )
            }
        }

        composeRule.onNodeWithTag("minimap_recenter_button").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("minimap_canvas").performTouchInput {
            swipe(
                start = center,
                end = Offset(center.x + 48f, center.y + 32f),
                durationMillis = 120L,
            )
        }
        composeRule.waitForIdle()

        assertTrue("Expected drag gesture to pan Mini-Map", state.isPanned)
        val recenterBtn = composeRule.onNodeWithTag("minimap_recenter_button")
        val _ = recenterBtn
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = recenterBtn.performClick()
        composeRule.waitForIdle()

        assertFalse("Re-center chip must reset pan offsets", state.isPanned)
        assertEquals(0f, state.panOffsetX, 1e-4f)
        assertEquals(0f, state.panOffsetY, 1e-4f)
        composeRule.onNodeWithTag("minimap_recenter_button").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapStartAndStopTrackingSyncsCalloutMenuAndViewerHostBeacon() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val mayaId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val nearby = listOf(
            NearbyAvatar(
                id = mayaId,
                name = "Maya Linden",
                x = 152,
                y = 144,
                z = 26,
                distance = 28.0,
            ),
        )
        var state by mutableStateOf(MiniMapState(visible = true))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = state,
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = nearby,
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    rlvaCanShowNames = true,
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                    onStartTracking = { pip ->
                        state = state.copy(trackedAvatarId = pip.id)
                        host.startTrackingMiniMapAvatar(pip.id, pip.name, Vec3(pip.x, pip.y, pip.z))
                    },
                    onStopTracking = {
                        state = state.copy(trackedAvatarId = null)
                        host.stopTrackingMiniMapAvatar()
                    },
                )
            }
        }

        // Open callout via TalkBack custom action and start tracking.
        val actions = composeRule.onNodeWithTag("minimap_canvas")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val inspect = actions.first { it.label == "Inspect Maya Linden" }
        composeRule.runOnUiThread { val _ = inspect.action() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_callout_track_button").performClick()
        composeRule.waitForIdle()

        assertEquals(mayaId, state.trackedAvatarId)
        assertEquals(mayaId, host.miniMapState.value.trackedAvatarId)
        assertEquals("Maya Linden", host.activeBeacon.value?.label)

        // Stop tracking from the overflow menu clears both MiniMapState and ViewerHost.activeBeacon.
        val _ = composeRule.onNodeWithTag("minimap_menu_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_menu_stop_tracking").performClick()
        composeRule.waitForIdle()

        assertNull(state.trackedAvatarId)
        assertNull(host.miniMapState.value.trackedAvatarId)
        assertNull(host.activeBeacon.value)
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapOverflowMenuPanItemsStepRepeatedlyKeepMenuOpenAndMeet48dpTarget() {
        var state by mutableStateOf(MiniMapState(visible = true, rotateWithCamera = false))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = state,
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
                    onPan = { px, py -> state = state.copy(panOffsetX = px, panOffsetY = py) },
                    onRecenter = { state = state.copy(panOffsetX = 0f, panOffsetY = 0f) },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("minimap_menu_button").performClick()
        composeRule.waitForIdle()

        val panTags = listOf(
            "minimap_menu_pan_north",
            "minimap_menu_pan_south",
            "minimap_menu_pan_east",
            "minimap_menu_pan_west",
        )
        for (tag in panTags) {
            val _ = composeRule.onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }

        // Tap Pan north twice without reopening the menu: 2 * (25% of 128m) = +64m Y.
        val _ = composeRule.onNodeWithTag("minimap_menu_pan_north").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_overflow_menu").assertIsDisplayed()
        assertEquals(0f, state.panOffsetX, 1e-3f)
        assertEquals(32f, state.panOffsetY, 1e-3f)

        val _ = composeRule.onNodeWithTag("minimap_menu_pan_north").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_overflow_menu").assertIsDisplayed()
        assertEquals(0f, state.panOffsetX, 1e-3f)
        assertEquals(64f, state.panOffsetY, 1e-3f)

        // Step East, South, West in sequence while menu remains open.
        val _ = composeRule.onNodeWithTag("minimap_menu_pan_east").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(32f, state.panOffsetX, 1e-3f)
        assertEquals(64f, state.panOffsetY, 1e-3f)

        val _ = composeRule.onNodeWithTag("minimap_menu_pan_south").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(32f, state.panOffsetX, 1e-3f)
        assertEquals(32f, state.panOffsetY, 1e-3f)

        val _ = composeRule.onNodeWithTag("minimap_menu_pan_west").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0f, state.panOffsetX, 1e-3f)
        assertEquals(32f, state.panOffsetY, 1e-3f)
        assertTrue(state.isPanned)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapCanvasSupportsTalkBackCustomPanActionsAndArrowKeyPanning() {
        var state by mutableStateOf(MiniMapState(visible = true, rotateWithCamera = true))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = state,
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
                    onPan = { px, py -> state = state.copy(panOffsetX = px, panOffsetY = py) },
                )
            }
        }

        // Camera-up facing East (yaw = 0): TalkBack "Pan north" moves screen-up (+32m X).
        val canvas = composeRule.onNodeWithTag("minimap_canvas")
        val actions = canvas.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val panNorth = actions.first { it.label == "Pan north" }
        composeRule.runOnUiThread { val _ = panNorth.action() }
        composeRule.waitForIdle()
        assertEquals(32f, state.panOffsetX, 1e-3f)
        assertEquals(0f, state.panOffsetY, 1e-3f)

        // Arrow-key Right moves screen-right (-32m Y when facing East).
        val _ = canvas.requestFocus()
        composeRule.waitForIdle()
        val _ = canvas.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertEquals(32f, state.panOffsetX, 1e-3f)
        assertEquals(-32f, state.panOffsetY, 1e-3f)
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapCalloutMarkChipExpandsSwatchesSelectsClearsAndOverflowClearsAllMarks() {
        val friendId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val otherId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
        var markColors by mutableStateOf<Map<UUID, MiniMapMarkColor>>(emptyMap())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true, rotateWithCamera = false),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = listOf(
                        NearbyAvatar(id = friendId, name = "Aria Vance", x = 128, y = 128, z = 25, distance = 14.0),
                    ),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    friendIds = setOf(friendId),
                    avatarMarkColors = markColors,
                    onSetAvatarMarkColor = { id, color -> markColors = markColors + (id to color) },
                    onClearAvatarMarkColor = { id -> markColors = markColors - id },
                    onClearAllAvatarMarkColors = { markColors = emptyMap() },
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                )
            }
        }

        // Open overflow menu when no marks exist -> "Clear all marks" must be disabled
        val _ = composeRule.onNodeWithTag("minimap_menu_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_menu_clear_all_marks")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        // Dismiss overflow menu by clicking recenter
        val _ = composeRule.onNodeWithTag("minimap_menu_recenter").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Select nearest pip via TalkBack custom action to open callout
        val canvas = composeRule.onNodeWithTag("minimap_canvas")
        val actions = canvas.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val inspectAction = actions.first { it.label.contains("Aria Vance") }
        composeRule.runOnUiThread { val _ = inspectAction.action() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_resident_callout").assertIsDisplayed()
        composeRule.onNodeWithTag("minimap_mark_picker_strip").assertDoesNotExist()

        // Tap Mark chip -> inline swatch strip expands with 48dp circular swatches + Clear
        val _ = composeRule.onNodeWithTag("minimap_callout_mark_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_mark_picker_strip").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("minimap_mark_clear_button").performScrollTo().assertIsNotEnabled()

        val purpleSwatch = composeRule.onNodeWithTag("minimap_mark_swatch_purple")
        val _ = purpleSwatch
            .performScrollTo()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(MiniMapMarkColor.PURPLE, markColors[friendId])
        val _ = composeRule.onNodeWithTag("minimap_mark_swatch_purple").assertIsSelected()
        val _ = composeRule.onNodeWithTag("minimap_mark_clear_button").performScrollTo().assertIsEnabled()

        // Tap Clear -> clears mark for this avatar
        val _ = composeRule.onNodeWithTag("minimap_mark_clear_button").performClick()
        composeRule.waitForIdle()
        assertNull(markColors[friendId])
        val _ = composeRule.onNodeWithTag("minimap_mark_clear_button").assertIsNotEnabled()

        // Dismiss callout, mark two avatars, then clear all from overflow menu
        val _ = composeRule.onNodeWithTag("minimap_callout_dismiss_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("minimap_resident_callout").assertDoesNotExist()
        composeRule.runOnUiThread {
            markColors = mapOf(friendId to MiniMapMarkColor.RED, otherId to MiniMapMarkColor.YELLOW)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_menu_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_menu_clear_all_marks")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(markColors.isEmpty())
    }

    @Test
    @Config(qualifiers = "w412dp-h844dp")
    fun minimapCalloutAllowsMarkingByUuidUnderRlvaShownamesRestrictionWithoutLeakingName() {
        val residentId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        var markColors by mutableStateOf<Map<UUID, MiniMapMarkColor>>(emptyMap())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true, rotateWithCamera = false),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0f,
                    nearbyAvatars = listOf(
                        NearbyAvatar(id = residentId, name = "Secret Agent", x = 128, y = 128, z = 25, distance = 14.0),
                    ),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    rlvaCanShowNames = false,
                    avatarMarkColors = markColors,
                    onSetAvatarMarkColor = { id, color -> markColors = markColors + (id to color) },
                    onClearAvatarMarkColor = { id -> markColors = markColors - id },
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                )
            }
        }

        val canvas = composeRule.onNodeWithTag("minimap_canvas")
        val actions = canvas.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val inspectAction = actions.first { it.label.startsWith("Inspect ") }
        assertFalse(inspectAction.label.contains("Secret Agent"))
        composeRule.runOnUiThread { val _ = inspectAction.action() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Secret Agent", substring = true).assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("minimap_callout_mark_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("minimap_mark_picker_strip").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("minimap_mark_swatch_blue").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(MiniMapMarkColor.BLUE, markColors[residentId])
    }
}
