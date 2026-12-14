package app.linkpoint.viewer.ui

import androidx.compose.ui.Alignment
import app.linkpoint.viewer.data.ThumbstickPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit and source-contract tests for the slot-managed World HUD architecture:
 * - Unconditional safe-drawing insets
 * - 4-slot HUD layout with <= 15% default chrome on 390x844dp phones
 * - ThumbstickPlacement persistence & bottom-corner mirroring
 * - Single-item Top-Center priority banner queue
 * - Cam ModalBottomSheet and categorized World Tools ModalBottomSheet
 * - Duplicate control removal (Stand chip, Cam mode chip, QuickPrefs deduplication)
 */
class WorldHudSlotArchitectureTest {

    private fun appSource(relativePath: String): String {
        val candidates = listOf(
            File("app/src/main/kotlin/$relativePath"),
            File("src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun thumbstickPlacementRoundTripsAndDefaultsToLeft() {
        assertEquals(ThumbstickPlacement.LEFT, ThumbstickPlacement.fromKey("left"))
        assertEquals(ThumbstickPlacement.RIGHT, ThumbstickPlacement.fromKey("right"))
        assertEquals(ThumbstickPlacement.AUTO_HIDE, ThumbstickPlacement.fromKey("auto_hide"))
        assertEquals(ThumbstickPlacement.LEFT, ThumbstickPlacement.fromKey(null))
        assertEquals(ThumbstickPlacement.LEFT, ThumbstickPlacement.fromKey("unknown"))
    }

    @Test
    fun slotLayoutMirrorsMovementPadAndCamFlyClusterAcrossBottomCorners() {
        val left = WorldHudSlotLayout.resolve(ThumbstickPlacement.LEFT)
        assertEquals(Alignment.BottomStart, left.movementPadAlignment)
        assertEquals(Alignment.Start, left.movementPadHorizontalAlignment)
        assertEquals(Alignment.BottomEnd, left.camFlyAlignment)
        assertEquals(Alignment.End, left.camFlyHorizontalAlignment)
        assertFalse(left.autoHideWhenIdle)

        val right = WorldHudSlotLayout.resolve(ThumbstickPlacement.RIGHT)
        assertEquals(Alignment.BottomEnd, right.movementPadAlignment)
        assertEquals(Alignment.End, right.movementPadHorizontalAlignment)
        assertEquals(Alignment.BottomStart, right.camFlyAlignment)
        assertEquals(Alignment.Start, right.camFlyHorizontalAlignment)
        assertFalse(right.autoHideWhenIdle)

        val autoHide = WorldHudSlotLayout.resolve(ThumbstickPlacement.AUTO_HIDE)
        assertEquals(Alignment.BottomStart, autoHide.movementPadAlignment)
        assertEquals(Alignment.BottomEnd, autoHide.camFlyAlignment)
        assertTrue(autoHide.autoHideWhenIdle)
    }

    @Test
    fun defaultMobileHudChromeCoverageStaysWithinFifteenPercentOnStandardPhone() {
        val coverage = WorldHudSlotLayout.defaultChromeCoverageFraction(
            viewportWidthDp = 390f,
            viewportHeightDp = 844f,
        )
        assertTrue(
            "Expected default HUD chrome coverage <= 15% on 390x844dp phone, got ${coverage * 100f}%",
            coverage <= 0.15f,
        )
    }

    @Test
    fun topCenterBannerQueueSelectsSingleHighestPriorityBanner() {
        assertNull(WorldHudBannerQueue.selectHighestPriority())

        // Overlapping autopilot + render fallback + Lovense consent + MCP approval -> single MCP approval
        assertEquals(
            TopCenterBannerKind.MCP_APPROVAL,
            WorldHudBannerQueue.selectHighestPriority(
                mcpApprovalPending = true,
                lovenseConsentPending = true,
                renderFallbackVisible = true,
                autopilotActive = true,
                captureStatusVisible = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.HUD_ADJUST,
            WorldHudBannerQueue.selectHighestPriority(
                hudAdjustActive = true,
                diagnosticPickActive = true,
                mcpApprovalPending = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.DIAGNOSTIC_PICK,
            WorldHudBannerQueue.selectHighestPriority(
                diagnosticPickActive = true,
                mcpApprovalPending = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.LOVENSE_CONSENT,
            WorldHudBannerQueue.selectHighestPriority(
                lovenseConsentPending = true,
                renderFallbackVisible = true,
                autopilotActive = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.RENDER_FALLBACK,
            WorldHudBannerQueue.selectHighestPriority(
                renderFallbackVisible = true,
                autopilotActive = true,
                captureStatusVisible = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.AUTOPILOT,
            WorldHudBannerQueue.selectHighestPriority(
                autopilotActive = true,
                captureStatusVisible = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.CAPTURE_STATUS,
            WorldHudBannerQueue.selectHighestPriority(
                captureStatusVisible = true,
            ),
        )
    }

    @Test
    fun worldScreenAppliesSafeDrawingInsetsUnconditionallyAndRemovesDuplicateControls() {
        val src = appSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue(
            "WorldScreen must apply WindowInsets.safeDrawing unconditionally to the HUD container",
            src.contains("WindowInsets.safeDrawing"),
        )
        assertFalse(
            "Duplicate top-row world_stand_up_chip must be removed; keep only world_stand_up_button",
            src.contains("world_stand_up_chip"),
        )
        assertTrue(
            "Bottom thumb-zone world_stand_up_button must be preserved",
            src.contains("world_stand_up_button"),
        )
        assertFalse(
            "Duplicate top-row world_camera_mode_chip must be removed; camera modes belong in Cam sheet",
            src.contains("world_camera_mode_chip"),
        )
        assertTrue(
            "Camera controls and hover height must live in the Cam ModalBottomSheet",
            src.contains("world_cam_bottom_sheet"),
        )
        assertTrue(
            "Categorized World Tools ModalBottomSheet must expose world_tools_drawer testTag",
            src.contains("world_tools_drawer"),
        )
        assertTrue(
            "Floating WorldMinimapHud must hide automatically while any bottom sheet is expanded",
            src.contains("showMinimap = !anyBottomSheetExpanded"),
        )
        for (destination in listOf("GESTURES", "AREA_SEARCH", "MCP_AGENT", "DIAGNOSTICS")) {
            assertTrue(
                "World Tools sheet must route $destination to canonical MoreScreen destination",
                src.contains("onOpenMoreDestination(\"$destination\")"),
            )
        }
    }

    @Test
    fun quickPrefsDrawerRemovesDuplicatedMovementFlightHoverAndCameraSectionsAndAddsThumbstickPlacement() {
        val src = appSource("app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")
        assertTrue(
            "QuickPrefsDrawer must expose Thumbstick Placement controls",
            src.contains("quick_prefs_thumbstick_"),
        )
        assertFalse(
            "QuickPrefsDrawer must not duplicate Movement Style",
            src.contains("quick_prefs_movement_style_"),
        )
        assertFalse(
            "QuickPrefsDrawer must not duplicate Hover Height",
            src.contains("quick_prefs_hover_height_slider"),
        )
        assertFalse(
            "QuickPrefsDrawer must not duplicate Camera Presets",
            src.contains("quick_prefs_camera_preset_"),
        )
        assertFalse(
            "QuickPrefsDrawer must not duplicate Flight Mode toggle",
            src.contains("quick_prefs_fly_toggle"),
        )
    }

    @Test
    fun thumbstickPlacementIsPersistedInPrefsAndViewerHost() {
        val prefsSrc = appSource("app/linkpoint/viewer/data/Prefs.kt")
        val hostSrc = appSource("app/linkpoint/viewer/ViewerHost.kt")
        val rootSrc = appSource("app/linkpoint/viewer/ui/Root.kt")

        assertTrue(
            "Prefs must persist thumbstick_placement",
            prefsSrc.contains("thumbstick_placement"),
        )
        assertTrue(
            "ViewerHost must expose setThumbstickPlacement",
            hostSrc.contains("fun setThumbstickPlacement("),
        )
        assertTrue(
            "Root must wire onOpenMoreDestination from WorldScreen to MoreScreen with Return to World",
            rootSrc.contains("onOpenMoreDestination ="),
        )
    }

    @Test
    fun worldScreenExposesThumbZoneAlwaysRunAndJoystickHorizontalModeTogglesWithGuards() {
        val src = appSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        val padSection = src
            .substringAfter("Accessible >= 48dp Movement Pad")
            .substringBefore("bottomSlots.camFlyAlignment")

        // D-pad center slot replaces empty 48dp Spacer with Always Run toggle wired to session.
        assertTrue(
            "WorldScreen must collect host.session.alwaysRun",
            src.contains("host.session.alwaysRun.collectAsState()"),
        )
        assertTrue(
            "WorldScreen must wire AlwaysRunToggleButton to host.session.setAlwaysRun",
            padSection.contains("AlwaysRunToggleButton(") &&
                padSection.contains("host.session.setAlwaysRun("),
        )
        assertTrue(
            "AlwaysRunToggleButton must expose world_always_run_toggle testTag",
            src.contains(".testTag(\"world_always_run_toggle\")"),
        )
        assertFalse(
            "D-pad center must replace empty 48dp Spacer with AlwaysRunToggleButton",
            padSection.contains("Spacer(Modifier.size(48.dp))"),
        )

        // Joystick header row exposes Turn/Strafe toggle wired to host.setJoystickHorizontalMode.
        assertTrue(
            "Joystick header row must expose world_joystick_horizontal_mode_toggle wired to host.setJoystickHorizontalMode",
            padSection.contains(".testTag(\"world_joystick_horizontal_mode_toggle\")") &&
                padSection.contains("host.setJoystickHorizontalMode("),
        )

        // D-pad directional Row is locked to LTR so Turn Left stays physically left of Turn Right in RTL locales.
        val dpadSection = padSection.substringAfter("world_dpad")
        val ltrIdx = dpadSection.indexOf("CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr)")
        val turnLeftIdx = dpadSection.indexOf("world_turn_left")
        val turnRightIdx = dpadSection.indexOf("world_turn_right")
        assertTrue(
            "D-pad directional Row must be wrapped in CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr)",
            ltrIdx >= 0 && turnLeftIdx > ltrIdx && turnRightIdx > turnLeftIdx,
        )

        // Fly chip is hidden whenever isSeated is true.
        val flySection = src
            .substringAfter("world_sit_ground_chip")
            .substringBefore("world_hud_button")
        assertTrue(
            "world_fly_chip must be guarded by if (!isSeated)",
            flySection.contains("if (!isSeated) {") && flySection.contains(".testTag(\"world_fly_chip\")"),
        )
    }

    @Test
    fun quickPrefsDrawerMirrorsJoystickHorizontalModeWithoutDuplicatingAlwaysRun() {
        val src = appSource("app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")
        assertTrue(
            "QuickPrefsDrawer must expose Joystick Horizontal Mode chips",
            src.contains("quick_prefs_joystick_horizontal_") &&
                src.contains("host.setJoystickHorizontalMode("),
        )
        assertFalse(
            "QuickPrefsDrawer must not duplicate Always Run toggle",
            src.contains("setAlwaysRun") || src.contains("world_always_run_toggle"),
        )
    }
}
