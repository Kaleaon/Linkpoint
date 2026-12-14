package app.linkpoint.viewer.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.data.ThumbstickPlacement
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import app.linkpoint.viewer.ui.components.hudSurfaceColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral, contrast, and contract tests for the measured 3D HUD slot coordinator,
 * mutually exclusive transient overlay state, Back dismissal order, unified [ThemedHudSurface]
 * adoption across all 17 layout packs, and 48dp minimum touch target compliance.
 */
class WorldHudCoordinatorTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun computeHudTopClearancePreventsOverlapAcrossAllTopStackHeights() {
        // Before first layout pass (0dp measured), clearance still clears the 58dp top-end controls + 8dp gutter.
        assertEquals(66.dp, computeHudTopClearance(0.dp))

        // Compact essentials row only (48dp chips + 8dp top padding = 56dp): clears 58dp top-end bar + 8dp gutter.
        val essentialsOnlyBottom = 56.dp
        val essentialsClearance = computeHudTopClearance(essentialsOnlyBottom)
        assertTrue(
            "Drawer top ($essentialsClearance) must clear essentials bar ($essentialsOnlyBottom) by >= 8dp",
            essentialsClearance >= essentialsOnlyBottom + HUD_SLOT_VERTICAL_GUTTER,
        )

        // Performance monitor (116dp) + 6dp gap + essentials row (48dp) + 8dp top padding = 178dp on a 360x780 phone.
        val perfStackBottom = 178.dp
        val perfClearance = computeHudTopClearance(perfStackBottom)
        assertEquals(186.dp, perfClearance)
        assertTrue("Zero overlap with performance monitor stack", perfClearance >= perfStackBottom + 8.dp)

        // Performance monitor + render fallback banner (82dp) + gaps + essentials row = 266dp.
        val perfAndFallbackBottom = 266.dp
        val perfAndFallbackClearance = computeHudTopClearance(perfAndFallbackBottom)
        assertEquals(274.dp, perfAndFallbackClearance)
        assertTrue("Zero overlap with performance + fallback banner stack", perfAndFallbackClearance >= perfAndFallbackBottom + 8.dp)
    }

    @Test
    fun expandingCameraControlsClosesOpenToolDrawerAndPickSheet() {
        val withDrawer = WorldHudOverlayState().openTool(ActiveWorldTool.QUICK_PREFS)
        assertEquals(ActiveWorldTool.QUICK_PREFS, withDrawer.activeTool)
        assertFalse(withDrawer.camControlsExpanded)

        val camExpanded = withDrawer.setCameraControlsExpanded(true)
        assertTrue("Camera controls must expand", camExpanded.camControlsExpanded)
        assertEquals("Expanding camera controls must close open tool drawer", ActiveWorldTool.NONE, camExpanded.activeTool)
        assertFalse("Expanding camera controls must clear pick sheet", camExpanded.hasSelectedPick)
        assertTrue("Expanded camera controls must count toward anyTransientOverlayOpen", camExpanded.anyTransientOverlayOpen)

        val withPick = WorldHudOverlayState().openPick()
        assertTrue(withPick.hasSelectedPick)
        val camFromPick = withPick.setCameraControlsExpanded(true)
        assertTrue(camFromPick.camControlsExpanded)
        assertFalse("Expanding camera controls must close pick sheet", camFromPick.hasSelectedPick)
    }

    @Test
    fun openingToolDrawerOrPickCollapsesCameraControlsAndHoverPopover() {
        val camAndHover = WorldHudOverlayState()
            .setCameraControlsExpanded(true)
            .setHoverPopoverVisible(true)
        assertTrue(camAndHover.camControlsExpanded)
        assertTrue(camAndHover.showHoverPopover)

        for (tool in ActiveWorldTool.entries.filter { it != ActiveWorldTool.NONE }) {
            val afterTool = camAndHover.openTool(tool)
            assertEquals(tool, afterTool.activeTool)
            assertFalse("Opening $tool must collapse camera controls", afterTool.camControlsExpanded)
            assertFalse("Opening $tool must collapse hover popover", afterTool.showHoverPopover)
            assertFalse("Opening $tool must clear selectedPick", afterTool.hasSelectedPick)
        }

        val afterPick = camAndHover.openPick()
        assertTrue(afterPick.hasSelectedPick)
        assertEquals(ActiveWorldTool.NONE, afterPick.activeTool)
        assertFalse("Opening pick sheet must collapse camera controls", afterPick.camControlsExpanded)
        assertFalse("Opening pick sheet must collapse hover popover", afterPick.showHoverPopover)
    }

    @Test
    fun backDismissalClosesHoverPopoverThenCameraControlsAndRestoresViewportFocus() {
        var state = WorldHudOverlayState(
            diagnosticPickMode = true,
            hudEditLayoutMode = true,
            showHoverPopover = true,
            hudMenuOpen = true,
            camControlsExpanded = true,
            hasSelectedPick = true,
            activeTool = ActiveWorldTool.TOOLS_MENU,
        )

        // 1. Diagnostic pick mode
        state = state.dismissTopOverlayOnBack()
        assertFalse(state.diagnosticPickMode)
        assertTrue(state.hudEditLayoutMode)

        // 2. HUD Adjust mode
        state = state.dismissTopOverlayOnBack()
        assertFalse(state.hudEditLayoutMode)
        assertTrue(state.showHoverPopover)

        // 3. Hover popover closes before HUD menu and camera controls
        state = state.dismissTopOverlayOnBack()
        assertFalse(state.showHoverPopover)
        assertTrue(state.hudMenuOpen)
        assertTrue(state.camControlsExpanded)

        // 4. HUD menu
        state = state.dismissTopOverlayOnBack()
        assertFalse(state.hudMenuOpen)
        assertTrue(state.camControlsExpanded)

        // 5. Camera controls panel
        state = state.dismissTopOverlayOnBack()
        assertFalse(state.camControlsExpanded)
        assertTrue(state.hasSelectedPick)

        // 6. Pick sheet
        state = state.dismissTopOverlayOnBack()
        assertFalse(state.hasSelectedPick)
        assertEquals(ActiveWorldTool.TOOLS_MENU, state.activeTool)

        // 7. Tool drawer -> viewport focus restored (no overlays open)
        state = state.dismissTopOverlayOnBack()
        assertEquals(ActiveWorldTool.NONE, state.activeTool)
        assertFalse("No overlays should remain after final Back press", state.anyTransientOverlayOpen)
        assertFalse("BackHandler should disable once all overlays close", state.hasBackDismissibleOverlay)
    }

    @Test
    fun themedHudSurfaceMaintainsWcagAaContrastAcrossAllPalettesAnd17LayoutPacks() {
        val typo = Typography()
        for (palette in Palettes.ALL) {
            for (pack in LayoutPacks.ALL) {
                val cs = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)

                // Default pack surface
                val (fg, bg) = hudSurfaceColors(
                    pack = pack,
                    accentColor = cs.primary,
                    colorScheme = cs,
                    typography = typo,
                    extra = extra,
                )
                val defaultRatio = ColorContrast.contrastRatio(fg, bg)
                assertTrue(
                    "${palette.key}x${pack.key} default ThemedHudSurface contrast $defaultRatio < 4.5",
                    defaultRatio >= ColorContrast.WCAG_AA_TEXT,
                )

                // Semantic warning/autopilot override (tertiaryContainer)
                val (warnFg, warnBg) = hudSurfaceColors(
                    pack = pack,
                    accentColor = cs.tertiary,
                    colorScheme = cs,
                    typography = typo,
                    extra = extra,
                    containerColorOverride = cs.tertiaryContainer,
                    contentColorOverride = cs.onTertiaryContainer,
                )
                val warnRatio = ColorContrast.contrastRatio(warnFg, warnBg)
                assertTrue(
                    "${palette.key}x${pack.key} tertiaryContainer ThemedHudSurface contrast $warnRatio < 4.5",
                    warnRatio >= ColorContrast.WCAG_AA_TEXT,
                )

                // Semantic error override (errorContainer)
                val (errFg, errBg) = hudSurfaceColors(
                    pack = pack,
                    accentColor = cs.error,
                    colorScheme = cs,
                    typography = typo,
                    extra = extra,
                    containerColorOverride = cs.errorContainer,
                    contentColorOverride = cs.onErrorContainer,
                )
                val errRatio = ColorContrast.contrastRatio(errFg, errBg)
                assertTrue(
                    "${palette.key}x${pack.key} errorContainer ThemedHudSurface contrast $errRatio < 4.5",
                    errRatio >= ColorContrast.WCAG_AA_TEXT,
                )
            }
        }
    }

    @Test
    fun worldScreenUsesMeasuredTopClearanceUnifiedTopCenterStackAndExclusiveCameraBackHandling() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        // Top-start HUD stack must measure its rendered height dynamically via onSizeChanged
        assertTrue("WorldScreen must measure top HUD height with onSizeChanged", world.contains(".onSizeChanged { topHudHeightPx = it.height }"))
        assertTrue("WorldScreen must compute hudTopClearance via computeHudTopClearance", world.contains("computeHudTopClearance("))

        // Hardcoded 60.dp, 64.dp, and 112.dp top offsets must be eliminated
        assertFalse("WorldScreen must not hardcode top = 60.dp", world.contains("top = 60.dp"))
        assertFalse("WorldScreen must not hardcode top = 64.dp", world.contains("top = 64.dp"))
        assertFalse("WorldScreen must not hardcode top = 112.dp", world.contains("top = 112.dp"))

        // Non-modal docked Camera Controls must stay excluded from anyOverlayOpen while BackHandler still dismisses it
        val anyOverlayBlock = world.substringAfter("val anyOverlayOpen =").substringBefore("val viewportHoldsFocus")
        assertFalse("anyOverlayOpen must exclude non-modal camControlsExpanded", anyOverlayBlock.contains("camControlsExpanded"))

        val backBlock = world.substringAfter("BackHandler(enabled =").substringBefore("val owner = LocalLifecycleOwner.current")
        val menuIdx = backBlock.indexOf("hudMenuOpen ->")
        val camIdx = backBlock.indexOf("camControlsExpanded ->")
        val pickIdx = backBlock.indexOf("selectedPick != null ->")
        assertTrue("BackHandler must dismiss camControlsExpanded right after hudMenuOpen", menuIdx in 0 until camIdx)
        assertTrue("BackHandler must dismiss camControlsExpanded before selectedPick", camIdx in 0 until pickIdx)

        // Consolidated Cam ModalBottomSheet preserves required testTags
        assertTrue("world_cam_bottom_sheet tag must be preserved", world.contains("world_cam_bottom_sheet"))
        assertTrue("world_camera_controls_panel tag must be preserved", world.contains("world_camera_controls_panel"))
        assertTrue("world_cam_controls_toggle tag must be preserved", world.contains("world_cam_controls_toggle"))

        // Quick-touch open sheet button must meet 48dp minimum height
        val quickTouchIdx = world.indexOf("world_quick_touch_open_sheet")
        assertTrue("world_quick_touch_open_sheet must exist", quickTouchIdx >= 0)
        val quickTouchWindow = world.substring((quickTouchIdx - 120).coerceAtLeast(0), quickTouchIdx)
        assertTrue("world_quick_touch_open_sheet must enforce 48.dp minHeight", quickTouchWindow.contains("minHeight = 48.dp"))

        // TopEnd minimap uses measured topClearance and Top-Center priority banner slot (hosting MCP approval & autopilot) uses hudTopClearance
        val hudFnBody = world.substringAfter("private fun BoxScope.WorldMinimapHud(")
        assertTrue("WorldMinimapHud must apply measured topClearance", hudFnBody.contains(".padding(top = topClearance, end = 10.dp)"))
        val topBannerBlock = world
            .substringAfter("// Slot 3 (Top-Center):")
            .substringBefore("TopCenterBannerKind.HUD_ADJUST ->")
        assertTrue("Top-Center priority banner slot must use measured hudTopClearance", topBannerBlock.contains("hudTopClearance"))
        assertTrue("Top-Center priority banner slot must use computeHudTopClearance(0.dp) in Zen mode", topBannerBlock.contains("computeHudTopClearance(0.dp)"))

        // 10 Hz agentPosition collection must stay scoped outside WorldScreen main body
        val worldScreenBody = world.substringAfter("fun WorldScreen(").substringBefore("private fun DirectionalPadButton(")
        assertFalse(
            "WorldScreen body must not collect 10 Hz agentPosition directly",
            worldScreenBody.contains("agentPosition.collectAsState()"),
        )
    }

    @Test
    fun persistentOverlaysAdoptThemedToolChromeAndMeet48DpTouchTargets() {
        val minimap = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt")
        val perf = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldPerformanceOverlay.kt")
        val mcp = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpHudOverlays.kt")

        // ThemedToolChrome adoption
        assertTrue("WorldMinimapOverlay must use ThemedHudSurface", minimap.contains("ThemedHudSurface("))
        assertTrue("WorldMinimapOverlay zoom/rotate controls must use ThemedHudChip", minimap.contains("ThemedHudChip("))
        assertTrue("WorldMinimapOverlay container must widen to 196.dp", minimap.contains(".width(196.dp)"))
        assertTrue("WorldPerformanceMonitorOverlay must use ThemedHudSurface", perf.contains("ThemedHudSurface("))
        assertTrue("McpHudKillSwitchChip must use ThemedHudChip", mcp.contains("ThemedHudChip("))
        assertTrue("McpApprovalOverlayCard must use ThemedHudSurface", mcp.contains("ThemedHudSurface("))

        // Required testTags preserved
        for (tag in listOf("world_minimap_overlay", "minimap_close_button", "minimap_zoom_button", "minimap_rotate_button", "world_autopilot_strip", "autopilot_stop_button")) {
            assertTrue("WorldMinimapOverlay.kt must preserve testTag $tag", minimap.contains("\"$tag\""))
        }
        assertTrue("WorldPerformanceOverlay.kt must preserve world_performance_monitor_overlay", perf.contains("\"world_performance_monitor_overlay\""))
        assertTrue("McpHudOverlays.kt must preserve world_mcp_kill_switch_chip", mcp.contains("\"world_mcp_kill_switch_chip\""))
        assertTrue("McpHudOverlays.kt must preserve mcp_approval_card", mcp.contains("\"mcp_approval_card\""))

        // 48dp touch targets on minimap and autopilot controls (no 32dp or 36dp undersized buttons remaining)
        assertFalse("WorldMinimapOverlay must not contain undersized 32.dp touch targets", minimap.contains(".size(32.dp)"))
        assertFalse("WorldMinimapOverlay must not contain undersized 36.dp touch targets", minimap.contains("36.dp"))
        for (tag in listOf("minimap_close_button", "minimap_zoom_button", "minimap_rotate_button", "autopilot_stop_button")) {
            val idx = minimap.indexOf("\"$tag\"")
            val snippet = minimap.substring((idx - 140).coerceAtLeast(0), idx)
            assertTrue("$tag must declare 48.dp minimum touch target", snippet.contains("minHeight = 48.dp"))
        }
    }

    @Test
    fun topBannerAndMinimapSlotsHaveZeroOverlapAcrossCompactPhoneViewports() {
        val viewports = listOf(360f to 780f, 390f to 844f, 412f to 915f)
        val mcpCases = listOf(
            Triple(false, 0f, "MCP off"),
            Triple(true, 112f, "MCP running (Kill MCP)"),
            Triple(true, 124f, "MCP halted (MCP Halted)"),
        )
        val bannerCases = listOf(
            Triple(false, 0f, "No banner"),
            Triple(true, 56f, "Autopilot strip"),
            Triple(true, 180f, "MCP approval card"),
        )

        for ((width, _) in viewports) {
            for ((mcpVisible, mcpWidth, mcpLabel) in mcpCases) {
                for ((bannerActive, bannerHeight, bannerLabel) in bannerCases) {
                    val geom = WorldHudSlotLayout.solveTopSlots(
                        viewportWidthDp = width,
                        zenMode = false,
                        mcpKillSwitchVisible = mcpVisible,
                        mcpKillSwitchWidthDp = mcpWidth,
                        bannerActive = bannerActive,
                        bannerHeightDp = bannerHeight,
                        minimapVisible = true,
                    )
                    val topStart = requireNotNull(geom.topStartBounds)
                    val minimap = requireNotNull(geom.minimapBounds)

                    assertFalse(
                        "Top-start must not overlap top-end at ${width}dp ($mcpLabel)",
                        topStart.overlaps(geom.topEndBounds),
                    )
                    assertTrue(
                        "Top-start must leave >= 8dp gap before top-end at ${width}dp ($mcpLabel), got ${topStart.horizontalGapTo(geom.topEndBounds)}",
                        topStart.horizontalGapTo(geom.topEndBounds) >= 8f,
                    )
                    assertEquals(
                        "Compact phone minimap (< 420dp) must be 168dp wide at ${width}dp",
                        168f,
                        minimap.width,
                        1e-3f,
                    )
                    assertFalse(
                        "Minimap must not overlap top-end at ${width}dp",
                        minimap.overlaps(geom.topEndBounds),
                    )
                    assertFalse(
                        "Minimap must not overlap top-start at ${width}dp",
                        minimap.overlaps(topStart),
                    )

                    val banner = geom.bannerBounds
                    if (banner != null) {
                        assertFalse(
                            "Banner ($bannerLabel) must not overlap top-start at ${width}dp",
                            banner.overlaps(topStart),
                        )
                        assertFalse(
                            "Banner ($bannerLabel) must not overlap top-end at ${width}dp",
                            banner.overlaps(geom.topEndBounds),
                        )
                        assertFalse(
                            "Minimap must not overlap $bannerLabel at ${width}dp",
                            minimap.overlaps(banner),
                        )
                        assertTrue(
                            "Minimap must sit >= 8dp below $bannerLabel at ${width}dp, got ${banner.verticalGapTo(minimap)}",
                            banner.verticalGapTo(minimap) >= 8f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun bottomThumbZoneSlotsHaveZeroOverlapAcrossPlacementsControlStylesAndSeatedHudStates() {
        val viewports = listOf(360f to 780f, 390f to 844f, 412f to 915f)
        for ((width, height) in viewports) {
            for (placement in ThumbstickPlacement.entries) {
                for (useDpad in listOf(false, true)) {
                    for (isSeated in listOf(false, true)) {
                        for (hasWornHud in listOf(false, true)) {
                            val geom = WorldHudSlotLayout.solveBottomSlots(
                                viewportWidthDp = width,
                                viewportHeightDp = height,
                                placement = placement,
                                useDpad = useDpad,
                                movementPadRevealed = true,
                                isSeated = isSeated,
                                hasWornHud = hasWornHud,
                                hudAdjustActive = false,
                                chatBarVisible = true,
                            )
                            val label = "${width.toInt()}x${height.toInt()} $placement dpad=$useDpad seated=$isSeated hud=$hasWornHud"
                            assertTrue("Compact action rows expected at $label", geom.compactActionRows)
                            assertFalse(
                                "Movement pad must not overlap opposing action cluster ($label)",
                                geom.movementPadBounds.overlaps(geom.actionClusterBounds),
                            )
                            val chatBar = requireNotNull(geom.chatBarBounds)
                            assertFalse(
                                "Movement pad must not overlap chat bar ($label)",
                                geom.movementPadBounds.overlaps(chatBar),
                            )
                            assertFalse(
                                "Action cluster must not overlap chat bar ($label)",
                                geom.actionClusterBounds.overlaps(chatBar),
                            )
                            if (isSeated) {
                                val stand = requireNotNull(geom.standButtonBounds)
                                assertFalse(
                                    "Seated Stand button must not overlap movement pad ($label)",
                                    stand.overlaps(geom.movementPadBounds),
                                )
                                assertFalse(
                                    "Seated Stand button must not overlap opposing action cluster ($label)",
                                    stand.overlaps(geom.actionClusterBounds),
                                )
                                assertFalse(
                                    "Seated Stand button must not overlap chat bar ($label)",
                                    stand.overlaps(chatBar),
                                )
                                assertTrue(
                                    "Seated Stand button must sit >= 8dp above movement pad ($label)",
                                    stand.verticalGapTo(geom.movementPadBounds) >= 8f,
                                )
                                assertTrue(
                                    "Seated Stand button must sit >= 8dp above action cluster ($label)",
                                    stand.verticalGapTo(geom.actionClusterBounds) >= 8f,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun worldScreenMeasuresTopEndWidthBannerHeightAndBottomClustersForCompactSlots() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val minimap = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt")

        assertTrue("WorldScreen must measure top-end row width dynamically", world.contains(".onSizeChanged { topEndHudWidthPx = it.width }"))
        assertTrue("WorldScreen must compute top-start trailing padding via computeHudTopStartEndPadding", world.contains("computeHudTopStartEndPadding("))
        assertFalse("WorldScreen must not hardcode end = 64.dp on top-start column", world.contains("end = 64.dp"))
        assertTrue("WorldScreen must measure top-center banner height", world.contains(".onSizeChanged { topBannerHeightPx = it.height }"))
        assertTrue("WorldScreen must compute minimap clearance via computeMinimapTopClearance", world.contains("computeMinimapTopClearance("))
        assertTrue("WorldScreen must compute seated Stand band via computeBottomCenterBandBottomPadding", world.contains("computeBottomCenterBandBottomPadding("))
        assertTrue("WorldMinimapOverlay must support 168.dp compact width", minimap.contains(".width(168.dp)"))
        assertTrue("WorldMinimapOverlay must use 140.dp compact radar canvas constant", minimap.contains("HUD_MINIMAP_COMPACT_CANVAS"))
    }

    @Test
    fun twoDimensionalViewportBudgetsPreventOverlapsAcross360x640_390x844_And720x360() {
        val viewports = listOf(
            360f to 640f,
            390f to 844f,
            720f to 360f,
        )
        for ((width, height) in viewports) {
            for (placement in ThumbstickPlacement.entries) {
                for (bannerActive in listOf(false, true)) {
                    val bottom = WorldHudSlotLayout.solveBottomSlots(
                        viewportWidthDp = width,
                        viewportHeightDp = height,
                        placement = placement,
                        useDpad = false,
                        movementPadRevealed = true,
                        isSeated = false,
                        hasWornHud = false,
                        chatBarVisible = true,
                    )
                    val rightBottomTop = if (WorldHudSlotLayout.resolve(placement).camFlyHorizontalAlignment == androidx.compose.ui.Alignment.End) {
                        bottom.actionClusterBounds.top
                    } else {
                        bottom.movementPadBounds.top
                    }
                    val top = WorldHudSlotLayout.solveTopSlots(
                        viewportWidthDp = width,
                        viewportHeightDp = height,
                        zenMode = false,
                        mcpKillSwitchVisible = true,
                        mcpKillSwitchWidthDp = 112f,
                        bannerActive = bannerActive,
                        bannerHeightDp = 56f,
                        minimapVisible = true,
                        bottomReservedHeightDp = (height - rightBottomTop).coerceAtLeast(0f),
                    )
                    val label = "${width.toInt()}x${height.toInt()} $placement banner=$bannerActive"
                    val topStart = requireNotNull(top.topStartBounds)
                    val minimap = requireNotNull(top.minimapBounds)
                    val chatBar = requireNotNull(bottom.chatBarBounds)

                    assertFalse("Top-start must not overlap top-end ($label)", topStart.overlaps(top.topEndBounds))
                    assertFalse("Minimap must not overlap top-start ($label)", minimap.overlaps(topStart))
                    assertFalse("Minimap must not overlap top-end ($label)", minimap.overlaps(top.topEndBounds))
                    assertFalse("Minimap must not overlap movement pad ($label)", minimap.overlaps(bottom.movementPadBounds))
                    assertFalse("Minimap must not overlap action cluster ($label)", minimap.overlaps(bottom.actionClusterBounds))
                    assertFalse("Minimap must not overlap chat bar ($label)", minimap.overlaps(chatBar))
                    assertFalse("Movement pad must not overlap action cluster ($label)", bottom.movementPadBounds.overlaps(bottom.actionClusterBounds))
                    assertFalse("Movement pad must not overlap chat bar ($label)", bottom.movementPadBounds.overlaps(chatBar))
                    assertFalse("Action cluster must not overlap chat bar ($label)", bottom.actionClusterBounds.overlaps(chatBar))

                    val banner = top.bannerBounds
                    if (banner != null) {
                        assertFalse("Banner must not overlap top-start ($label)", banner.overlaps(topStart))
                        assertFalse("Banner must not overlap top-end ($label)", banner.overlaps(top.topEndBounds))
                        assertFalse("Banner must not overlap minimap ($label)", banner.overlaps(minimap))
                        assertFalse("Banner must not overlap movement pad ($label)", banner.overlaps(bottom.movementPadBounds))
                        assertFalse("Banner must not overlap action cluster ($label)", banner.overlaps(bottom.actionClusterBounds))
                    }

                    if (height < HUD_SHORT_VIEWPORT_MAX_HEIGHT.value) {
                        assertEquals(
                            "Short-height viewport ($label) must scale joystick down to 88dp",
                            HUD_SHORT_JOYSTICK_DIAMETER.value,
                            bottom.joystickDiameterDp,
                            1e-3f,
                        )
                        assertTrue(
                            "720x360dp landscape viewport ($label) must collapse minimap to compact 48dp pill",
                            top.minimapCollapsedToPill && minimap.height == HUD_MINIMAP_COLLAPSED_PILL_HEIGHT.value,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun shortViewportMinimapCapsCanvasHeightBeforeCollapsingToPill() {
        // Intermediate open vertical gap (200dp) -> caps canvas to 200 - 96 = 104dp without collapsing.
        val capped = computeMinimapBudget(viewportWidthDp = 720.dp, availableHeightDp = 200.dp)
        assertFalse("200dp gap should cap minimap canvas rather than collapsing", capped.collapsedToPill)
        assertEquals(104.dp, capped.canvasSizeDp)
        assertEquals(200.dp, capped.totalHeightDp)

        // Tight vertical gap below min canvas + chrome (184dp) -> collapses to 48dp pill.
        val collapsed = computeMinimapBudget(viewportWidthDp = 720.dp, availableHeightDp = 120.dp)
        assertTrue("120dp gap must collapse minimap to compact pill", collapsed.collapsedToPill)
        assertEquals(HUD_MINIMAP_COLLAPSED_PILL_HEIGHT, collapsed.totalHeightDp)
    }

    @Test
    fun narrow360dpViewportWithAllJoystickTogglesMaintainsEightDpHorizontalGap() {
        for (placement in ThumbstickPlacement.entries) {
            for (hasWornHud in listOf(false, true)) {
                val geom = WorldHudSlotLayout.solveBottomSlots(
                    viewportWidthDp = 360f,
                    viewportHeightDp = 640f,
                    placement = placement,
                    useDpad = false,
                    movementPadRevealed = true,
                    isSeated = false,
                    hasWornHud = hasWornHud,
                    hudAdjustActive = hasWornHud,
                    chatBarVisible = true,
                )
                val (leftRect, rightRect) = if (geom.movementPadBounds.left < geom.actionClusterBounds.left) {
                    geom.movementPadBounds to geom.actionClusterBounds
                } else {
                    geom.actionClusterBounds to geom.movementPadBounds
                }
                val gap = leftRect.horizontalGapTo(rightRect)
                assertTrue(
                    "Expected >= 8dp horizontal gap on 360dp viewport ($placement, wornHud=$hasWornHud), got ${gap}dp",
                    gap >= 8f,
                )
            }
        }
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue(
            "WorldScreen must render compact 2-column joystick toolbar grid on narrow widths",
            world.contains("world_joystick_toolbar_grid"),
        )
    }

    @Test
    fun performanceMonitorOverlayFitsInsideSlot1On360dpViewportWithMcpKillSwitch() {
        for (mcpWidth in listOf(112f, 124f)) {
            val top = WorldHudSlotLayout.solveTopSlots(
                viewportWidthDp = 360f,
                viewportHeightDp = 640f,
                zenMode = false,
                mcpKillSwitchVisible = true,
                mcpKillSwitchWidthDp = mcpWidth,
            )
            val topStart = requireNotNull(top.topStartBounds)
            val topStartEndPadding = computeHudTopStartEndPadding(
                measuredTopEndWidth = (mcpWidth + 8f + 48f + 8f).dp,
            )
            val perfMaxWidth = computeTopStartAvailableWidth(
                viewportWidthDp = 360.dp,
                topStartEndPadding = topStartEndPadding,
            )
            assertTrue(
                "Slot 1 perf overlay maxWidth ($perfMaxWidth) must be >= 148.dp on 360dp viewport with MCP chip (${mcpWidth}dp)",
                perfMaxWidth >= HUD_PERF_OVERLAY_MIN_WIDTH,
            )
            val perfRect = HudRect(
                left = topStart.left,
                top = topStart.bottom + 6f,
                right = topStart.left + perfMaxWidth.value,
                bottom = topStart.bottom + 122f,
            )
            assertFalse(
                "Performance overlay ($perfRect) must not overlap Slot 2 (${top.topEndBounds}) on 360dp viewport",
                perfRect.right > top.topEndBounds.left - HUD_SLOT_HORIZONTAL_GUTTER.value,
            )
        }
        val perfSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldPerformanceOverlay.kt")
        assertTrue("WorldPerformanceMonitorOverlay must accept dynamic maxWidth", perfSrc.contains("maxWidth: Dp"))
        assertTrue("WorldPerformanceMonitorOverlay must allow shrinking down to HUD_PERF_OVERLAY_MIN_WIDTH (148.dp)", perfSrc.contains("HUD_PERF_OVERLAY_MIN_WIDTH"))
        assertFalse("WorldPerformanceMonitorOverlay must not hardcode min = 240.dp", perfSrc.contains("min = 240.dp"))
    }

    @Test
    fun rootSuppressesLovenseAndAutopilotBannersOnWorldWhileKeepingNonWorldDestinationsActive() {
        assertFalse(
            "Root must suppress LovenseConsentBanner when NavDestination.WORLD is active",
            shouldShowRootLovenseConsentBanner(isZen = false, destination = NavDestination.WORLD),
        )
        assertFalse(
            "Root must suppress AutoPilotFloatingChip when NavDestination.WORLD is active",
            shouldShowRootAutoPilotChip(isZen = false, destination = NavDestination.WORLD),
        )
        for (dest in listOf(NavDestination.CHAT, NavDestination.INVENTORY, NavDestination.MORE)) {
            assertTrue(
                "Root must keep LovenseConsentBanner active on $dest",
                shouldShowRootLovenseConsentBanner(isZen = false, destination = dest),
            )
            assertTrue(
                "Root must keep AutoPilotFloatingChip active on $dest",
                shouldShowRootAutoPilotChip(isZen = false, destination = dest),
            )
            assertFalse(
                "Root must suppress LovenseConsentBanner in Zen mode on $dest",
                shouldShowRootLovenseConsentBanner(isZen = true, destination = dest),
            )
            assertFalse(
                "Root must suppress AutoPilotFloatingChip in Zen mode on $dest",
                shouldShowRootAutoPilotChip(isZen = true, destination = dest),
            )
        }
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Root.kt must gate LovenseConsentBanner with shouldShowRootLovenseConsentBanner", rootSrc.contains("shouldShowRootLovenseConsentBanner("))
        assertTrue("Root.kt must gate AutoPilotFloatingChip with shouldShowRootAutoPilotChip", rootSrc.contains("shouldShowRootAutoPilotChip("))
    }

    @Test
    fun chatMiniFeedExpansionCoordinatesOverlayStateMinimapHidingAndBackDismissal() {
        val initial = WorldHudOverlayState()
        assertFalse(initial.chatMiniFeedExpanded)
        assertFalse(initial.anyTransientOverlayOpen)

        val expanded = initial.setChatMiniFeedExpanded(true)
        assertTrue("Expanding chat mini-feed must update WorldHudOverlayState", expanded.chatMiniFeedExpanded)
        assertTrue("Expanded chat mini-feed must count toward anyTransientOverlayOpen", expanded.anyTransientOverlayOpen)
        assertTrue("Expanded chat mini-feed must be Back-dismissible", expanded.hasBackDismissibleOverlay)

        val dismissed = expanded.dismissTopOverlayOnBack()
        assertFalse("Back press must dismiss expanded chat mini-feed", dismissed.chatMiniFeedExpanded)
        assertFalse("No transient overlays should remain after dismissing chat mini-feed", dismissed.anyTransientOverlayOpen)

        val chatBarSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue("WorldChatBar must expose feedExpanded parameter", chatBarSrc.contains("feedExpanded: Boolean? = null"))
        assertTrue("WorldChatBar must expose onFeedExpandedChange callback", chatBarSrc.contains("onFeedExpandedChange: ((Boolean) -> Unit)? = null"))
        assertTrue("WorldScreen must wire chatMiniFeedExpanded into WorldChatBar", worldSrc.contains("feedExpanded = chatMiniFeedExpanded"))
        assertTrue("WorldScreen must hide minimap via anyBottomSheetExpanded when chatMiniFeedExpanded is true", worldSrc.contains("chatMiniFeedExpanded") && worldSrc.contains("showMinimap = !anyBottomSheetExpanded"))
        assertTrue("WorldScreen must fade movement pad when chatMiniFeedExpanded is true", worldSrc.contains("chatMiniFeedExpanded -> 0.3f"))
    }
}
