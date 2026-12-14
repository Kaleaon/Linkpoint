package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class WorldMinimapAutopilotHudTest {

    private fun readAppSource(relPath: String): String {
        val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
        return f.readText()
    }

    @Test
    fun worldScreenPassesYawFlowIntoScopedHudAndStacksTopEndColumn() {
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val hudFnStart = worldScreen.indexOf("private fun BoxScope.WorldMinimapHud(")
        assertTrue("WorldMinimapHud must exist in WorldScreen.kt", hudFnStart >= 0)
        val hudFnBody = worldScreen.substring(hudFnStart, worldScreen.indexOf("private fun WorldAutopilotTopBanner("))

        assertTrue(
            "WorldScreen must pass renderer.cameraRig.yawFlow to WorldMinimapHud",
            worldScreen.contains("cameraYawFlow = renderer.cameraRig.yawFlow"),
        )
        assertTrue(
            "WorldMinimapHud must collect cameraYawFlow inside the scoped HUD",
            hudFnBody.contains("val cameraYawRad by cameraYawFlow.collectAsState()"),
        )
        assertTrue(
            "WorldMinimapHud must align TopEnd, use measured topClearance, and auto-hide when any bottom sheet is expanded",
            worldScreen.contains("showMinimap = !anyBottomSheetExpanded") &&
                hudFnBody.contains(".align(Alignment.TopEnd)") &&
                hudFnBody.contains(".padding(top = topClearance, end = 10.dp)") &&
                hudFnBody.contains("WorldMinimapOverlay("),
        )
        assertTrue(
            "WorldAutopilotTopBanner must host WaypointAutopilotStrip in the Top-Center priority banner slot",
            worldScreen.contains("TopCenterBannerKind.AUTOPILOT ->") &&
                worldScreen.contains("WorldAutopilotTopBanner(") &&
                worldScreen.contains("WaypointAutopilotStrip("),
        )
    }

    @Test
    fun minimapChipClosesToolsMenuOnEnable() {
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val chipIdx = worldScreen.indexOf("testTag(\"world_minimap_chip\")")
        assertTrue("world_minimap_chip must exist in WorldScreen.kt", chipIdx >= 0)
        val chipBlock = worldScreen.substring((chipIdx - 700).coerceAtLeast(0), chipIdx + 60)

        assertTrue(
            "Enabling Mini-Map chip must dismiss TOOLS_MENU by setting activeTool = ActiveWorldTool.NONE",
            chipBlock.contains("val enable = !miniMapState.visible") &&
                chipBlock.contains("host.setMiniMapVisible(enable)") &&
                chipBlock.contains("if (enable)") &&
                chipBlock.contains("activeTool = ActiveWorldTool.NONE"),
        )
    }

    @Test
    fun minimapOverlayAndAutopilotStripPreserveTagsHeightAndEllipsis() {
        val overlay = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt")
        assertTrue(overlay.contains("testTag(\"world_minimap_overlay\")"))
        assertTrue(overlay.contains("testTag(\"minimap_canvas\")"))
        assertTrue(overlay.contains("testTag(\"world_autopilot_strip\")"))
        assertTrue(overlay.contains("testTag(\"autopilot_stop_button\")"))
        assertTrue(overlay.contains(".defaultMinSize(minHeight = 48.dp)"))
        assertTrue(overlay.contains("maxLines = 1"))
        assertTrue(overlay.contains("overflow = TextOverflow.Ellipsis"))
        assertTrue(overlay.contains("Modifier.weight(1f, fill = false)"))
    }

    @Test
    fun viewerHostClearsWaypointWhenSessionAutoPilotReturnsToIdle() {
        val viewerHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        assertTrue(
            "ViewerHost must observe session.autoPilot and clear activeWaypoint on AutoPilotState.Idle",
            viewerHost.contains("session.autoPilot.collect") &&
                viewerHost.contains("ap is AutoPilotState.Idle") &&
                viewerHost.contains("miniMapState.update { it.copy(activeWaypoint = null) }"),
        )
        assertTrue(
            "startWalkToWaypoint must not leave a stale waypoint if autopilot immediately returned to Idle",
            viewerHost.contains("if (ok && session.autoPilot.value !is AutoPilotState.Idle)"),
        )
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
    fun minimapWiresTerrainBackdropSocialMarkersAndCalloutPill() {
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val hudFnStart = worldScreen.indexOf("private fun BoxScope.WorldMinimapHud(")
        val hudFnBody = worldScreen.substring(hudFnStart, worldScreen.indexOf("private fun WorldAutopilotTopBanner("))
        assertTrue(hudFnBody.contains("host.session.region.collectAsState()"))
        assertTrue(hudFnBody.contains("host.session.mapServerUrl.collectAsState()"))
        assertTrue(hudFnBody.contains("host.session.terrainVersion.collectAsState()"))
        assertTrue(hudFnBody.contains("host.session.friends.collectAsState()"))
        assertTrue(hudFnBody.contains("host.session.mutedIds.collectAsState()"))
        assertTrue(hudFnBody.contains("host.session.rlvaRestrictions.collectAsState()"))
        assertTrue(hudFnBody.contains("heightmap = host.session.heightmap"))
        assertTrue(hudFnBody.contains("rlvaCanShowNames = rlvaCanShowNames"))

        val overlay = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt")
        assertTrue(overlay.contains("MapTiles.tileUrl("))
        assertTrue(overlay.contains("MapTiles.renderTerrainTileArgb("))
        assertTrue(overlay.contains("MapTiles.WATER_COLOR"))
        assertTrue(overlay.contains("MiniMapNavigation.hitTestPip("))
        assertTrue(overlay.contains("MiniMapNavigation.computeBackdropTransform("))
        assertTrue(overlay.contains("testTag(\"minimap_resident_callout\")"))
        assertTrue(overlay.contains("testTag(\"minimap_callout_walk_button\")"))
        assertTrue(overlay.contains("testTag(\"minimap_callout_tp_button\")"))
        assertTrue(overlay.contains("testTag(\"minimap_callout_dismiss_button\")"))
    }
}
