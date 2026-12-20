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

/**
 * Behavioral and contrast tests for the measured 3D HUD slot coordinator,
 * mutually exclusive transient overlay state, Back dismissal order, and unified [ThemedHudSurface]
 * contrast across all 17 layout packs. Rendered Compose overlay tags and 48dp touch targets are
 * verified in [WorldHudOverlaysComposeRobolectricTest].
 */
class WorldHudCoordinatorTest {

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
    fun topCenterBannerQueuePrioritizesModeAndSafetyBannersAndComputesMinimapClearance() {
        assertEquals(
            TopCenterBannerKind.HUD_ADJUST,
            WorldHudBannerQueue.selectHighestPriority(
                hudAdjustActive = true,
                mcpApprovalPending = true,
                autopilotActive = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.MCP_APPROVAL,
            WorldHudBannerQueue.selectHighestPriority(
                mcpApprovalPending = true,
                lovenseConsentPending = true,
                autopilotActive = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.AUTOPILOT,
            WorldHudBannerQueue.selectHighestPriority(
                autopilotActive = true,
                captureStatusVisible = true,
                cameraDecoupled = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.CAPTURE_STATUS,
            WorldHudBannerQueue.selectHighestPriority(
                captureStatusVisible = true,
                cameraDecoupled = true,
            ),
        )
        assertEquals(
            TopCenterBannerKind.CAMERA_RESET,
            WorldHudBannerQueue.selectHighestPriority(
                cameraDecoupled = true,
            ),
        )

        val baseClearance = computeHudTopClearance(56.dp)
        val minimapNoBanner = computeMinimapTopClearance(
            hudTopClearance = baseClearance,
            measuredBannerHeight = 0.dp,
            isCompactPhone = true,
            bannerActive = false,
        )
        val minimapWithBanner = computeMinimapTopClearance(
            hudTopClearance = baseClearance,
            measuredBannerHeight = 64.dp,
            isCompactPhone = true,
            bannerActive = true,
        )
        assertEquals(baseClearance, minimapNoBanner)
        assertTrue(
            "Minimap top clearance with active banner ($minimapWithBanner) must clear banner height + gutter",
            minimapWithBanner >= baseClearance + 64.dp + HUD_SLOT_VERTICAL_GUTTER,
        )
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
                        val groundSitStates = if (isSeated) listOf(false, true) else listOf(false)
                        for (isGroundSitting in groundSitStates) {
                            for (hasWornHud in listOf(false, true)) {
                                val geom = WorldHudSlotLayout.solveBottomSlots(
                                    viewportWidthDp = width,
                                    viewportHeightDp = height,
                                    placement = placement,
                                    useDpad = useDpad,
                                    movementPadRevealed = true,
                                    isSeated = isSeated,
                                    isGroundSitting = isGroundSitting,
                                    hasWornHud = hasWornHud,
                                    hudAdjustActive = false,
                                    chatBarVisible = true,
                                )
                                val label = "${width.toInt()}x${height.toInt()} $placement dpad=$useDpad seated=$isSeated groundSit=$isGroundSitting hud=$hasWornHud"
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
    }

    @Test
    fun solveBottomSlotsIncludesSitChipBoundsWhileSeatedOnObjectAndHidesWhenGroundSitting() {
        // Narrow phone (390x844dp): seated on an object shows [Sit] row above [Cam] row; ground-sitting hides [Sit].
        val narrowObjectSeat = WorldHudSlotLayout.solveBottomSlots(
            viewportWidthDp = 390f,
            viewportHeightDp = 844f,
            isSeated = true,
            isGroundSitting = false,
            isFlying = false,
            hasWornHud = false,
        )
        val narrowGroundSit = WorldHudSlotLayout.solveBottomSlots(
            viewportWidthDp = 390f,
            viewportHeightDp = 844f,
            isSeated = true,
            isGroundSitting = true,
            isFlying = false,
            hasWornHud = false,
        )
        assertTrue(
            "Narrow action cluster height must include the Sit chip row while seated on an object",
            narrowObjectSeat.actionClusterBounds.height > narrowGroundSit.actionClusterBounds.height,
        )
        val narrowStand = requireNotNull(narrowObjectSeat.standButtonBounds)
        assertFalse(
            "Stand button must not overlap narrow action cluster when Sit chip is shown",
            narrowStand.overlaps(narrowObjectSeat.actionClusterBounds),
        )

        // Wide viewport (600x800dp): seated on an object includes Sit chip width alongside Cam/HUD; ground-sitting hides Sit.
        val wideObjectSeat = WorldHudSlotLayout.solveBottomSlots(
            viewportWidthDp = 600f,
            viewportHeightDp = 800f,
            isSeated = true,
            isGroundSitting = false,
            isFlying = false,
            hasWornHud = true,
        )
        val wideGroundSit = WorldHudSlotLayout.solveBottomSlots(
            viewportWidthDp = 600f,
            viewportHeightDp = 800f,
            isSeated = true,
            isGroundSitting = true,
            isFlying = false,
            hasWornHud = true,
        )
        assertTrue(
            "Wide action cluster width must include Sit chip while seated on an object",
            wideObjectSeat.actionClusterBounds.width > wideGroundSit.actionClusterBounds.width,
        )
    }

    @Test
    fun compactSlotClearanceHelpersRespondDynamicallyToMeasuredDimensions() {
        val narrowEndPad = computeHudTopStartEndPadding(measuredTopEndWidth = 56.dp)
        val wideEndPad = computeHudTopStartEndPadding(measuredTopEndWidth = 180.dp)
        assertTrue(
            "Top-start end padding must grow when top-end controls widen ($wideEndPad > $narrowEndPad)",
            wideEndPad > narrowEndPad,
        )

        val standLow = computeBottomCenterBandBottomPadding(
            hudBottomClearance = 72.dp,
            measuredMovementPadHeight = 104.dp,
            measuredActionClusterHeight = 104.dp,
            isCompactPhone = true,
            bottomClustersVisible = true,
        )
        val standTall = computeBottomCenterBandBottomPadding(
            hudBottomClearance = 72.dp,
            measuredMovementPadHeight = 160.dp,
            measuredActionClusterHeight = 120.dp,
            isCompactPhone = true,
            bottomClustersVisible = true,
        )
        assertTrue(
            "Seated Stand band padding must rise above taller movement pad ($standTall > $standLow)",
            standTall > standLow,
        )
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
        // Normal (124dp chrome): 240dp open vertical gap -> caps canvas to 240 - 124 = 116dp without collapsing.
        val capped = computeMinimapBudget(viewportWidthDp = 720.dp, availableHeightDp = 240.dp)
        assertFalse("240dp gap should cap minimap canvas rather than collapsing", capped.collapsedToPill)
        assertEquals(116.dp, capped.canvasSizeDp)
        assertEquals(240.dp, capped.totalHeightDp)

        // Normal (124dp chrome): tight gap below min canvas + chrome (88 + 124 = 212dp) -> collapses to 48dp pill.
        val collapsed = computeMinimapBudget(viewportWidthDp = 720.dp, availableHeightDp = 200.dp)
        assertTrue("200dp gap must collapse normal minimap to compact pill", collapsed.collapsedToPill)
        assertEquals(HUD_MINIMAP_COLLAPSED_PILL_HEIGHT, collapsed.totalHeightDp)

        // Panned (124 + 54 = 178dp chrome): 290dp gap -> caps canvas to 290 - 178 = 112dp without collapsing.
        val pannedCapped = computeMinimapBudget(viewportWidthDp = 720.dp, availableHeightDp = 290.dp, isPanned = true)
        assertFalse("290dp gap should cap panned minimap canvas rather than collapsing", pannedCapped.collapsedToPill)
        assertEquals(112.dp, pannedCapped.canvasSizeDp)
        assertEquals(290.dp, pannedCapped.totalHeightDp)

        // Panned (178dp chrome): 240dp gap is below min canvas + panned chrome (88 + 178 = 266dp) -> collapses to pill.
        val pannedCollapsed = computeMinimapBudget(viewportWidthDp = 720.dp, availableHeightDp = 240.dp, isPanned = true)
        assertTrue("240dp gap must collapse panned minimap to compact pill", pannedCollapsed.collapsedToPill)
        assertEquals(HUD_MINIMAP_COLLAPSED_PILL_HEIGHT, pannedCollapsed.totalHeightDp)

        // solveTopSlots propagates isPanned into minimap chrome budgeting (640 - 320 - 8 - 66 = 246dp gap).
        val topNormal = WorldHudSlotLayout.solveTopSlots(
            viewportWidthDp = 390f,
            viewportHeightDp = 640f,
            minimapVisible = true,
            bottomReservedHeightDp = 320f,
            isPanned = false,
        )
        assertFalse("Unpanned minimap with 246dp gap (>= 212dp) must stay expanded", topNormal.minimapCollapsedToPill)
        val topPanned = WorldHudSlotLayout.solveTopSlots(
            viewportWidthDp = 390f,
            viewportHeightDp = 640f,
            minimapVisible = true,
            bottomReservedHeightDp = 320f,
            isPanned = true,
        )
        assertTrue("Panned minimap with 246dp gap (< 266dp) must collapse to pill", topPanned.minimapCollapsedToPill)
    }

    @Test
    fun midWidth600dpSeatedStandElevatesWhenHorizontalClearanceIsTightWhile720x360StaysOnBottomRow() {
        // 600dp tablet/foldable seated with worn HUD: action cluster (228dp) + 12dp edge leaves only 52dp half-span
        // after 8dp gutter (< 64dp half of 128dp Stand button), so Stand must elevate above bottom clusters.
        val crowded600 = WorldHudSlotLayout.solveBottomSlots(
            viewportWidthDp = 600f,
            viewportHeightDp = 800f,
            placement = ThumbstickPlacement.LEFT,
            isSeated = true,
            isGroundSitting = false,
            hasWornHud = true,
            chatBarVisible = true,
        )
        val stand600 = requireNotNull(crowded600.standButtonBounds)
        assertFalse("600dp seated Stand must not overlap movement pad", stand600.overlaps(crowded600.movementPadBounds))
        assertFalse("600dp seated Stand must not overlap opposing action cluster", stand600.overlaps(crowded600.actionClusterBounds))
        assertTrue(
            "600dp seated Stand must sit >= 8dp above movement pad when horizontally crowded",
            stand600.verticalGapTo(crowded600.movementPadBounds) >= 8f,
        )
        assertTrue(
            "600dp seated Stand must sit >= 8dp above action cluster when horizontally crowded",
            stand600.verticalGapTo(crowded600.actionClusterBounds) >= 8f,
        )

        // Direct helper check for 600dp width with crowded opposing clusters (156dp + 312dp -> 108dp gap).
        val elevatedPadding = computeBottomCenterBandBottomPadding(
            hudBottomClearance = 70.dp,
            measuredMovementPadHeight = 192.dp,
            measuredActionClusterHeight = 102.dp,
            isCompactPhone = false,
            bottomClustersVisible = true,
            viewportWidthDp = 600.dp,
            measuredMovementPadWidth = 156.dp,
            measuredActionClusterWidth = 312.dp,
        )
        assertEquals(70.dp + 192.dp + HUD_SLOT_VERTICAL_GUTTER, elevatedPadding)

        // 720x360dp landscape phone: horizontal clearance fits 128dp Stand + 8dp gutters, so Stand stays on bottom row.
        for (hasWornHud in listOf(false, true)) {
            val landscape720 = WorldHudSlotLayout.solveBottomSlots(
                viewportWidthDp = 720f,
                viewportHeightDp = 360f,
                placement = ThumbstickPlacement.LEFT,
                isSeated = true,
                isGroundSitting = false,
                hasWornHud = hasWornHud,
                chatBarVisible = true,
            )
            val stand720 = requireNotNull(landscape720.standButtonBounds)
            assertEquals(
                "720x360dp landscape Stand button must stay on bottom row (wornHud=$hasWornHud)",
                70f,
                landscape720.standButtonBottomPaddingDp,
                1e-3f,
            )
            assertFalse("720x360dp Stand must not overlap movement pad", stand720.overlaps(landscape720.movementPadBounds))
            assertFalse("720x360dp Stand must not overlap action cluster", stand720.overlaps(landscape720.actionClusterBounds))
            assertTrue(
                "720x360dp Stand must leave >= 8dp horizontal gap from movement pad",
                landscape720.movementPadBounds.horizontalGapTo(stand720) >= 8f,
            )
            assertTrue(
                "720x360dp Stand must leave >= 8dp horizontal gap from action cluster",
                stand720.horizontalGapTo(landscape720.actionClusterBounds) >= 8f,
            )
        }
    }

    @Test
    fun dockedTrailingDrawerElevatesSeatedStandAcross600To835dpViewports() {
        for (widthDp in listOf(600f, 720f, 835f)) {
            val dockedLayout = computeDockedToolHostLayout(
                viewportWidthDp = widthDp.dp,
                viewportHeightDp = 800.dp,
                hudTopClearance = 66.dp,
            )
            assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, dockedLayout.placement)
            val trailingClearance = dockedLayout.trailingReservedWidthDp

            val elevatedPadding = computeBottomCenterBandBottomPadding(
                hudBottomClearance = 70.dp,
                measuredMovementPadHeight = 192.dp,
                measuredActionClusterHeight = 48.dp,
                isCompactPhone = false,
                bottomClustersVisible = true,
                viewportWidthDp = widthDp.dp,
                measuredMovementPadWidth = 156.dp,
                measuredActionClusterWidth = 160.dp,
                trailingOcclusionWidthDp = trailingClearance,
            )
            assertEquals(
                "Seated Stand on ${widthDp.toInt()}dp with docked trailing drawer must elevate above bottom clusters",
                70.dp + 192.dp + HUD_SLOT_VERTICAL_GUTTER,
                elevatedPadding,
            )

            val bottom = WorldHudSlotLayout.solveBottomSlots(
                viewportWidthDp = widthDp,
                viewportHeightDp = 800f,
                placement = ThumbstickPlacement.LEFT,
                isSeated = true,
                isGroundSitting = false,
                hasWornHud = false,
                chatBarVisible = true,
                trailingDrawerClearanceDp = trailingClearance.value,
            )
            val stand = requireNotNull(bottom.standButtonBounds)
            assertFalse(
                "${widthDp.toInt()}dp seated Stand with trailing drawer must not overlap movement pad",
                stand.overlaps(bottom.movementPadBounds),
            )
            assertFalse(
                "${widthDp.toInt()}dp seated Stand with trailing drawer must not overlap action cluster",
                stand.overlaps(bottom.actionClusterBounds),
            )
            assertTrue(
                "${widthDp.toInt()}dp seated Stand with trailing drawer must sit >= 8dp above movement pad",
                stand.verticalGapTo(bottom.movementPadBounds) >= 8f,
            )
            assertTrue(
                "${widthDp.toInt()}dp seated Stand with trailing drawer must sit >= 8dp above action cluster",
                stand.verticalGapTo(bottom.actionClusterBounds) >= 8f,
            )
        }

        // Wide tablet (960dp) with docked trailing drawer (360dp) still leaves 600dp unobstructed,
        // enough for 128dp Stand + 8dp gutters between 156dp movement pad and 160dp action cluster.
        val wideDockedLayout = computeDockedToolHostLayout(
            viewportWidthDp = 960.dp,
            viewportHeightDp = 800.dp,
            hudTopClearance = 66.dp,
        )
        val wideBottom = WorldHudSlotLayout.solveBottomSlots(
            viewportWidthDp = 960f,
            viewportHeightDp = 800f,
            placement = ThumbstickPlacement.LEFT,
            isSeated = true,
            isGroundSitting = false,
            hasWornHud = false,
            chatBarVisible = true,
            trailingDrawerClearanceDp = wideDockedLayout.trailingReservedWidthDp.value,
        )
        val wideStand = requireNotNull(wideBottom.standButtonBounds)
        assertEquals(70f, wideBottom.standButtonBottomPaddingDp, 1e-3f)
        assertFalse("960dp seated Stand with trailing drawer must not overlap movement pad", wideStand.overlaps(wideBottom.movementPadBounds))
        assertFalse("960dp seated Stand with trailing drawer must not overlap action cluster", wideStand.overlaps(wideBottom.actionClusterBounds))
        assertTrue(
            "960dp seated Stand with trailing drawer must keep >= 8dp gap from movement pad",
            wideBottom.movementPadBounds.horizontalGapTo(wideStand) >= 8f,
        )
        assertTrue(
            "960dp seated Stand with trailing drawer must keep >= 8dp gap from action cluster",
            wideStand.horizontalGapTo(wideBottom.actionClusterBounds) >= 8f,
        )
    }

    @Test
    fun narrowRightHandMovementPadFallbackAccountsForTwoByTwoToolbarDpadAndAutoHide() {
        // Narrow (< 430dp) joystick mode uses 2x2 toolbar (102dp tall) + 8dp spacing + 112dp joystick = 222dp
        // (54dp taller than the previous 112 + 56 = 168dp undercount).
        val (narrowJoyW, narrowJoyH) = computeMovementPadFallbackSizeDp(
            isNarrowToolbar = true,
            useDpad = false,
            autoHideWhenIdle = false,
            movementPadRevealed = true,
            joystickDiameterDp = HUD_COMPACT_JOYSTICK_DIAMETER,
        )
        assertEquals(112.dp, narrowJoyW)
        assertEquals(222.dp, narrowJoyH)

        // D-pad mode uses single-row toolbar (48dp) + 8dp spacing + 152dp D-pad = 208dp.
        val (dpadW, dpadH) = computeMovementPadFallbackSizeDp(
            isNarrowToolbar = true,
            useDpad = true,
            autoHideWhenIdle = false,
            movementPadRevealed = true,
            joystickDiameterDp = HUD_COMPACT_JOYSTICK_DIAMETER,
        )
        assertEquals(152.dp, dpadW)
        assertEquals(208.dp, dpadH)

        // Auto-hidden unrevealed mode collapses to a single 48x48dp reveal button.
        val (hiddenW, hiddenH) = computeMovementPadFallbackSizeDp(
            isNarrowToolbar = true,
            useDpad = false,
            autoHideWhenIdle = true,
            movementPadRevealed = false,
            joystickDiameterDp = HUD_COMPACT_JOYSTICK_DIAMETER,
        )
        assertEquals(48.dp, hiddenW)
        assertEquals(48.dp, hiddenH)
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
    }

    @Test
    fun computeDockedToolHostLayoutSelectsBottomSheetOnCompactPhonesAndTrailingDrawerOnTablets() {
        // Compact phone (< 600.dp): bottom-center sheet capped at 56% expanded height with zero trailing reserve.
        val phone = computeDockedToolHostLayout(
            viewportWidthDp = 412.dp,
            viewportHeightDp = 915.dp,
            hudTopClearance = 66.dp,
        )
        assertEquals(DockedToolHostPlacement.BOTTOM_SHEET, phone.placement)
        assertEquals(388.dp, phone.widthDp) // 412 - 24
        assertEquals(
            DockedViewportDetentMath.heightForDetent(DockedViewportDetent.EXPANDED, 915.dp),
            phone.maxHeightDp,
        )
        assertEquals(0.dp, phone.trailingReservedWidthDp)
        assertFalse(phone.isShortViewport)

        // Expanded Destinations WebView on compact phone gets taller viewport height cap.
        val phoneExpanded = computeDockedToolHostLayout(
            viewportWidthDp = 412.dp,
            viewportHeightDp = 915.dp,
            hudTopClearance = 66.dp,
            expandedFullWidth = true,
        )
        assertEquals(DockedToolHostPlacement.BOTTOM_SHEET, phoneExpanded.placement)
        assertTrue(
            "Expanded phone Places WebView (${phoneExpanded.maxHeightDp}) should exceed standard 56% cap (${phone.maxHeightDp})",
            phoneExpanded.maxHeightDp > phone.maxHeightDp,
        )

        // Tablet (>= 600.dp): 340.dp trailing side drawer docked below top-end controls with trailing clearance.
        val tablet = computeDockedToolHostLayout(
            viewportWidthDp = 1024.dp,
            viewportHeightDp = 768.dp,
            hudTopClearance = 66.dp,
        )
        assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, tablet.placement)
        assertEquals(HUD_DOCKED_SIDE_DRAWER_WIDTH, tablet.widthDp)
        assertEquals(66.dp, tablet.topClearanceDp)
        assertEquals(690.dp, tablet.maxHeightDp) // 768 - 66 - 12
        assertEquals(360.dp, tablet.trailingReservedWidthDp) // 340 + 12 + 8
        assertFalse(tablet.isShortViewport)

        // Exact 600.dp breakpoint selects trailing side drawer.
        val breakpoint = computeDockedToolHostLayout(
            viewportWidthDp = 600.dp,
            viewportHeightDp = 900.dp,
            hudTopClearance = 66.dp,
        )
        assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, breakpoint.placement)
        assertEquals(HUD_DOCKED_SIDE_DRAWER_WIDTH, breakpoint.widthDp)

        // Expanded Destinations WebView on tablet expands beyond 340.dp while respecting horizontal margins.
        val tabletExpanded = computeDockedToolHostLayout(
            viewportWidthDp = 1024.dp,
            viewportHeightDp = 768.dp,
            hudTopClearance = 66.dp,
            expandedFullWidth = true,
        )
        assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, tabletExpanded.placement)
        assertEquals(1000.dp, tabletExpanded.widthDp) // 1024 - 24
    }

    @Test
    fun computeDockedToolHostLayoutPreservesScrollableHeightOnShortLandscapeViewportsAndBannerClearance() {
        // Landscape phone: wide (>= 600.dp) but short (< 480.dp), with tall Top-Start perf overlay (186.dp).
        val landscape = computeDockedToolHostLayout(
            viewportWidthDp = 720.dp,
            viewportHeightDp = 360.dp,
            hudTopClearance = 186.dp,
        )
        assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, landscape.placement)
        assertTrue(landscape.isShortViewport)
        assertEquals(HUD_DOCKED_SIDE_DRAWER_WIDTH, landscape.widthDp)
        // Must clear Top-End bar (66.dp) without being crushed by Top-Start perf monitor (186.dp).
        assertEquals(66.dp, landscape.topClearanceDp)
        assertEquals(282.dp, landscape.maxHeightDp) // 360 - 66 - 12
        assertTrue("Short landscape trailing drawer must keep >= 240.dp vertical room", landscape.maxHeightDp >= 240.dp)

        // Top-center banner clears trailing drawer occlusion on wide tablet viewports.
        val bannerWidth = computeTopBannerMaxWidth(
            viewportWidthDp = 1024.dp,
            minimapVisible = false,
            minimapWidthDp = 196.dp,
            trailingOcclusionWidthDp = 360.dp,
        )
        // Trailing left = 1024 - 360 = 664; center = 512; halfClearSpan = 152 -> maxWidth = 304.dp.
        assertEquals(304.dp, bannerWidth)
    }

    @Test
    fun rootSuppressesGlobalPlacesModalOnWorldAndKeepsFallbackOnNonWorldDestinations() {
        assertFalse(
            "Root must suppress global modal PlacesDrawer on NavDestination.WORLD",
            shouldShowRootPlacesDrawerOverlay(placesDrawerOpen = true, destination = NavDestination.WORLD),
        )
        assertFalse(
            "Root must not show PlacesDrawer when placesDrawerOpen is false",
            shouldShowRootPlacesDrawerOverlay(placesDrawerOpen = false, destination = NavDestination.MAP),
        )
        for (dest in NavDestination.entries.filter { it != NavDestination.WORLD }) {
            assertTrue(
                "Root must keep standalone modal PlacesDrawer fallback active on $dest",
                shouldShowRootPlacesDrawerOverlay(placesDrawerOpen = true, destination = dest),
            )
        }
    }
}
