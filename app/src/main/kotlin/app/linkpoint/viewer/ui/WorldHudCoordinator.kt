package app.linkpoint.viewer.ui

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.data.ThumbstickPlacement
import kotlin.math.PI

internal val HUD_SLOT_VERTICAL_GUTTER: Dp = 8.dp
internal val HUD_SLOT_HORIZONTAL_GUTTER: Dp = 8.dp
internal val HUD_MIN_TOP_BAR_HEIGHT: Dp = 58.dp
internal val HUD_MIN_BOTTOM_BAR_HEIGHT: Dp = 62.dp
internal val HUD_HIDDEN_BOTTOM_CLEARANCE: Dp = 16.dp
internal val HUD_MIN_TOP_END_WIDTH: Dp = 56.dp
internal val HUD_MIN_TOP_BANNER_HEIGHT: Dp = 48.dp
internal val HUD_COMPACT_PHONE_MAX_WIDTH: Dp = 600.dp
internal val HUD_SHORT_VIEWPORT_MAX_HEIGHT: Dp = 480.dp
internal val HUD_NARROW_ACTION_STACK_MAX_WIDTH: Dp = 430.dp
internal val HUD_COMPACT_MINIMAP_MAX_WIDTH: Dp = 420.dp
internal val HUD_COMPACT_CHAT_BAR_MAX_WIDTH: Dp = 420.dp
internal val HUD_MINIMAP_COMPACT_WIDTH: Dp = 168.dp
internal val HUD_MINIMAP_STANDARD_WIDTH: Dp = 196.dp
internal val HUD_MINIMAP_COMPACT_CANVAS: Dp = 140.dp
internal val HUD_MINIMAP_STANDARD_CANVAS: Dp = 160.dp
internal val HUD_MINIMAP_MIN_CANVAS: Dp = 88.dp
internal val HUD_MINIMAP_CHROME_HEIGHT: Dp = 124.dp
internal val HUD_MINIMAP_PANNED_RECENTER_HEIGHT: Dp = 54.dp
internal val HUD_MINIMAP_COLLAPSED_PILL_HEIGHT: Dp = 48.dp
internal val HUD_STAND_BUTTON_WIDTH: Dp = 128.dp
internal val HUD_BOTTOM_CLUSTER_EDGE_PADDING: Dp = 12.dp
internal val HUD_SHORT_JOYSTICK_DIAMETER: Dp = 88.dp
internal val HUD_COMPACT_JOYSTICK_DIAMETER: Dp = 112.dp
internal val HUD_STANDARD_JOYSTICK_DIAMETER: Dp = 136.dp
internal val HUD_PERF_OVERLAY_MIN_WIDTH: Dp = 148.dp
internal val HUD_PERF_OVERLAY_MAX_WIDTH: Dp = 360.dp
internal val HUD_DOCKED_SIDE_DRAWER_WIDTH: Dp = 340.dp
internal val HUD_DOCKED_BOTTOM_SHEET_MAX_WIDTH: Dp = 560.dp
internal val HUD_DOCKED_SIDE_DRAWER_MARGIN: Dp = 12.dp

/** Resolved 2D size budget for [WorldMinimapOverlay] given viewport width and open vertical gap. */
internal data class WorldMinimapBudget(
    val widthDp: Dp,
    val canvasSizeDp: Dp,
    val totalHeightDp: Dp,
    val collapsedToPill: Boolean,
)

/**
 * Computes the touch joystick diameter from both viewport width and viewport height.
 * Short-height viewports (`< 480.dp`, such as landscape phones) scale the joystick down
 * to [HUD_SHORT_JOYSTICK_DIAMETER] so top and bottom controls stay unobstructed.
 */
internal fun computeJoystickDiameter(
    viewportWidthDp: Dp,
    viewportHeightDp: Dp,
): Dp = when {
    viewportHeightDp < HUD_SHORT_VIEWPORT_MAX_HEIGHT -> HUD_SHORT_JOYSTICK_DIAMETER
    viewportWidthDp < HUD_COMPACT_PHONE_MAX_WIDTH -> HUD_COMPACT_JOYSTICK_DIAMETER
    else -> HUD_STANDARD_JOYSTICK_DIAMETER
}

/**
 * Computes the available width inside Slot 1 (Top-Start) so overlays such as
 * [WorldPerformanceMonitorOverlay] never collide with Slot 2 (Top-End) even when
 * [McpHudKillSwitchChip] is visible on a 360dp phone.
 */
internal fun computeTopStartAvailableWidth(
    viewportWidthDp: Dp,
    topStartEndPadding: Dp,
    startPadding: Dp = 8.dp,
): Dp = (viewportWidthDp - startPadding - topStartEndPadding)
    .coerceAtLeast(HUD_PERF_OVERLAY_MIN_WIDTH)
    .coerceAtMost(HUD_PERF_OVERLAY_MAX_WIDTH)

/**
 * Computes the maximum width for the centered Top-Center priority banner slot so it never
 * overlaps the top-right minimap or a tablet trailing docked drawer on wide viewports
 * (e.g. 720x360dp landscape phones or tablets).
 */
internal fun computeTopBannerMaxWidth(
    viewportWidthDp: Dp,
    minimapVisible: Boolean,
    minimapWidthDp: Dp,
    edgeMargin: Dp = 12.dp,
    minimapEndPadding: Dp = 10.dp,
    gutter: Dp = HUD_SLOT_HORIZONTAL_GUTTER,
    trailingOcclusionWidthDp: Dp = 0.dp,
): Dp {
    val defaultMax = (viewportWidthDp - edgeMargin * 2).coerceIn(0.dp, 460.dp)
    val minimapOcclusion = if (minimapVisible && viewportWidthDp >= HUD_COMPACT_PHONE_MAX_WIDTH) {
        minimapEndPadding + minimapWidthDp + gutter
    } else {
        0.dp
    }
    val effectiveTrailingOcclusion = maxOf(minimapOcclusion, trailingOcclusionWidthDp)
    if (effectiveTrailingOcclusion <= 0.dp || viewportWidthDp < HUD_COMPACT_PHONE_MAX_WIDTH) {
        return defaultMax
    }
    val trailingLeft = viewportWidthDp - effectiveTrailingOcclusion
    val halfClearSpan = (trailingLeft - viewportWidthDp * 0.5f).coerceAtLeast(0.dp)
    return minOf(defaultMax, halfClearSpan * 2f)
}

/**
 * Computes the 2D minimap size budget from viewport width and open vertical gap between
 * the minimap top clearance and the bottom HUD cluster.
 *
 * Accounts for [HUD_MINIMAP_CHROME_HEIGHT] (124dp: 8dp top/bottom padding, 48dp header,
 * 48dp bottom row, and two 6dp vertical gaps) plus [HUD_MINIMAP_PANNED_RECENTER_HEIGHT]
 * (54dp: 48dp recenter chip + 6dp gap) when [isPanned] is true.
 *
 * When [availableHeightDp] falls below [HUD_MINIMAP_MIN_CANVAS] + effective chrome height,
 * the minimap collapses to a compact 48dp pill so it never collides with bottom controls.
 */
internal fun computeMinimapBudget(
    viewportWidthDp: Dp,
    availableHeightDp: Dp,
    isPanned: Boolean = false,
): WorldMinimapBudget {
    val isCompactMinimap = viewportWidthDp < HUD_COMPACT_MINIMAP_MAX_WIDTH
    val width = if (isCompactMinimap) HUD_MINIMAP_COMPACT_WIDTH else HUD_MINIMAP_STANDARD_WIDTH
    val targetCanvas = if (isCompactMinimap) HUD_MINIMAP_COMPACT_CANVAS else HUD_MINIMAP_STANDARD_CANVAS
    val chromeHeight = HUD_MINIMAP_CHROME_HEIGHT + if (isPanned) HUD_MINIMAP_PANNED_RECENTER_HEIGHT else 0.dp
    val minExpandedHeight = HUD_MINIMAP_MIN_CANVAS + chromeHeight
    if (availableHeightDp < minExpandedHeight) {
        return WorldMinimapBudget(
            widthDp = width,
            canvasSizeDp = 0.dp,
            totalHeightDp = HUD_MINIMAP_COLLAPSED_PILL_HEIGHT,
            collapsedToPill = true,
        )
    }
    val canvas = (availableHeightDp - chromeHeight).coerceIn(HUD_MINIMAP_MIN_CANVAS, targetCanvas)
    return WorldMinimapBudget(
        widthDp = width,
        canvasSizeDp = canvas,
        totalHeightDp = canvas + chromeHeight,
        collapsedToPill = false,
    )
}

/**
 * Models the exact width and height (in dp) of the movement pad toggle toolbar
 * (`world_movement_style_toggle`, `world_always_run_toggle`, `world_joystick_horizontal_mode_toggle`,
 * and optional `world_movement_hide_button`).
 *
 * On narrow widths (`< 430.dp`) in joystick mode, the toolbar wraps into a compact 2-column,
 * 2-row grid (`<= 102dp` wide) so it stays within the joystick column width.
 */
internal fun computeMovementToolbarSizeDp(
    isNarrowToolbar: Boolean,
    useDpad: Boolean,
    autoHideWhenIdle: Boolean,
    buttonSizeDp: Float = 48f,
    spacingDp: Float = 6f,
): Pair<Float, Float> {
    val buttonCount = when {
        useDpad && autoHideWhenIdle -> 2
        useDpad -> 1
        autoHideWhenIdle -> 4
        else -> 3
    }
    return if (isNarrowToolbar && !useDpad && buttonCount > 2) {
        val cols = 2
        val rows = (buttonCount + 1) / 2
        val width = cols * buttonSizeDp + (cols - 1) * spacingDp
        val height = rows * buttonSizeDp + (rows - 1) * spacingDp
        width to height
    } else {
        val width = buttonCount * buttonSizeDp + (buttonCount - 1).coerceAtLeast(0) * spacingDp
        width to buttonSizeDp
    }
}

/**
 * Computes the pre-measurement fallback bounding size (width, height in dp) for the movement
 * pad column using [computeMovementToolbarSizeDp], 8dp vertical spacing, and the active pad
 * height (`48.dp` when auto-hidden, `152.dp` for D-pad, or [joystickDiameterDp] for joystick).
 */
internal fun computeMovementPadFallbackSizeDp(
    isNarrowToolbar: Boolean,
    useDpad: Boolean,
    autoHideWhenIdle: Boolean,
    movementPadRevealed: Boolean,
    joystickDiameterDp: Dp,
): Pair<Dp, Dp> {
    if (autoHideWhenIdle && !movementPadRevealed) {
        return 48.dp to 48.dp
    }
    val (toolbarWidth, toolbarHeight) = computeMovementToolbarSizeDp(
        isNarrowToolbar = isNarrowToolbar,
        useDpad = useDpad,
        autoHideWhenIdle = autoHideWhenIdle,
    )
    val activePadSize = if (useDpad) 152.dp else joystickDiameterDp
    return maxOf(activePadSize, toolbarWidth.dp) to (toolbarHeight.dp + HUD_SLOT_VERTICAL_GUTTER + activePadSize)
}

/**
 * Computes the pre-measurement fallback width (in dp) of the opposing Cam/Fly/Sit/HUD action
 * cluster matching [WorldHudSlotLayout.solveBottomSlots].
 */
internal fun computeActionClusterFallbackWidthDp(
    compactActionRows: Boolean,
    isSeated: Boolean,
    isGroundSitting: Boolean,
    isFlying: Boolean,
    hasWornHud: Boolean,
    hudAdjustActive: Boolean = false,
): Dp {
    val showSitChip = !isGroundSitting && !isFlying
    return if (compactActionRows) {
        when {
            hasWornHud && hudAdjustActive -> 166.dp
            !isSeated -> 158.dp
            hasWornHud -> 162.dp
            else -> 156.dp
        }
    } else {
        when {
            !isSeated && hasWornHud -> 312.dp
            (!isSeated && showSitChip) || (showSitChip && hasWornHud) -> 228.dp
            !isSeated || showSitChip || hasWornHud -> 160.dp
            else -> 96.dp
        }
    }
}

/**
 * Computes the vertical top offset for floating drawers, mini-map, autopilot strip, and MCP
 * approval cards directly below the measured top-start HUD stack with an 8dp vertical gutter.
 *
 * Enforces [minTopBarHeight] so top-end persistent controls (Zen toggle and MCP kill switch)
 * are always cleared even before the first [onSizeChanged] callback or when only the compact
 * essentials row is visible.
 */
internal fun computeHudTopClearance(
    measuredTopHudHeight: Dp,
    gutter: Dp = HUD_SLOT_VERTICAL_GUTTER,
    minTopBarHeight: Dp = HUD_MIN_TOP_BAR_HEIGHT,
): Dp = maxOf(measuredTopHudHeight, minTopBarHeight) + gutter

/**
 * Computes the vertical bottom offset for bottom HUD slots directly above the measured bottom
 * chat and live-caption column with an 8dp vertical gutter.
 *
 * When [bottomColumnVisible] is true, enforces [minBottomBarHeight] + [extraBottomPadding]
 * so the persistent chat bar is cleared even before the first `onSizeChanged` callback.
 * When [bottomColumnVisible] is false (e.g. Zen mode or active pick), returns
 * [hiddenClearance] + [extraBottomPadding].
 */
internal fun computeHudBottomClearance(
    measuredBottomHudHeight: Dp,
    bottomColumnVisible: Boolean,
    extraBottomPadding: Dp = 0.dp,
    gutter: Dp = HUD_SLOT_VERTICAL_GUTTER,
    minBottomBarHeight: Dp = HUD_MIN_BOTTOM_BAR_HEIGHT,
    hiddenClearance: Dp = HUD_HIDDEN_BOTTOM_CLEARANCE,
): Dp = if (bottomColumnVisible) {
    maxOf(measuredBottomHudHeight, minBottomBarHeight + extraBottomPadding) + gutter
} else {
    hiddenClearance + extraBottomPadding
}

/**
 * Computes the trailing end padding for the top-start essentials bar so it never collides with
 * the dynamically measured top-end control row (Zen toggle, notification bell, MCP kill switch).
 */
internal fun computeHudTopStartEndPadding(
    measuredTopEndWidth: Dp,
    gutter: Dp = HUD_SLOT_HORIZONTAL_GUTTER,
    minTopEndWidth: Dp = HUD_MIN_TOP_END_WIDTH,
): Dp = maxOf(measuredTopEndWidth, minTopEndWidth) + gutter

/**
 * Computes the vertical top offset for [WorldMinimapHud]. On compact phones (`maxWidth < 600.dp`),
 * whenever a top-center priority banner (autopilot strip, MCP approval card, etc.) is active,
 * the minimap shifts cleanly below the banner's measured height plus an 8dp gutter.
 */
internal fun computeMinimapTopClearance(
    hudTopClearance: Dp,
    measuredBannerHeight: Dp,
    isCompactPhone: Boolean,
    bannerActive: Boolean,
    gutter: Dp = HUD_SLOT_VERTICAL_GUTTER,
    minBannerHeight: Dp = HUD_MIN_TOP_BANNER_HEIGHT,
): Dp = if (isCompactPhone && bannerActive) {
    hudTopClearance + maxOf(measuredBannerHeight, minBannerHeight) + gutter
} else {
    hudTopClearance
}

/**
 * Computes the bottom padding for the bottom-center band (seated Stand button / quick-touch toast)
 * so on compact phones — or any viewport where the centered [centerBandWidth] button lacks a
 * [horizontalGutter] (8dp) margin from the opposing bottom clusters — it sits in a dedicated band
 * above both the movement pad and opposing action cluster with an 8dp vertical gutter instead of
 * colliding with them.
 */
internal fun computeBottomCenterBandBottomPadding(
    hudBottomClearance: Dp,
    measuredMovementPadHeight: Dp,
    measuredActionClusterHeight: Dp,
    isCompactPhone: Boolean,
    bottomClustersVisible: Boolean,
    minClusterHeight: Dp = 0.dp,
    gutter: Dp = HUD_SLOT_VERTICAL_GUTTER,
    viewportWidthDp: Dp = Dp.Unspecified,
    measuredMovementPadWidth: Dp = 0.dp,
    measuredActionClusterWidth: Dp = 0.dp,
    clusterEdgePadding: Dp = HUD_BOTTOM_CLUSTER_EDGE_PADDING,
    centerBandWidth: Dp = HUD_STAND_BUTTON_WIDTH,
    horizontalGutter: Dp = HUD_SLOT_HORIZONTAL_GUTTER,
    trailingOcclusionWidthDp: Dp = 0.dp,
): Dp {
    if (!bottomClustersVisible) return hudBottomClearance
    val lacksHorizontalClearance = if (viewportWidthDp != Dp.Unspecified) {
        val effectiveViewportWidth = (viewportWidthDp - trailingOcclusionWidthDp).coerceAtLeast(0.dp)
        val maxClusterExtent = clusterEdgePadding + maxOf(measuredMovementPadWidth, measuredActionClusterWidth)
        val availableHalfSpan = effectiveViewportWidth * 0.5f - maxClusterExtent - horizontalGutter
        availableHalfSpan < centerBandWidth * 0.5f
    } else {
        false
    }
    return if (isCompactPhone || lacksHorizontalClearance) {
        val clusterHeight = maxOf(measuredMovementPadHeight, measuredActionClusterHeight, minClusterHeight)
        hudBottomClearance + clusterHeight + gutter
    } else {
        hudBottomClearance
    }
}

/**
 * Computes the available horizontal width (in dp) for `BasicTextField` inside [WorldChatBar]
 * given the viewport width. On viewports narrower than 420dp, the range toggle and channel label
 * combine into a single 48dp stacked pill (`Say` over `Ch 0`), and secondary dictation/translation
 * controls collapse into the trailing 48dp overflow/send slot so the primary row renders at most
 * three 48dp buttons and leaves >= 180dp on a 360dp phone.
 */
internal fun computeChatBarInputWidthDp(
    viewportWidthDp: Float,
    outerHorizontalPaddingDp: Float = 16f,
    rowHorizontalPaddingDp: Float = 8f,
    itemSpacingDp: Float = 2f,
    historyButtonWidthDp: Float = 48f,
    sendButtonWidthDp: Float = 48f,
    compactRangeChannelWidthDp: Float = 48f,
    wideRangeWidthDp: Float = 62f,
    wideChannelWidthDp: Float = 46f,
    wideInputInnerPaddingDp: Float = 8f,
    compactInputInnerPaddingDp: Float = 4f,
    dictateButtonWidthDp: Float = 48f,
    translateButtonWidthDp: Float = 48f,
    speechRecognitionAvailable: Boolean = true,
): Float {
    val barWidth = (viewportWidthDp - outerHorizontalPaddingDp).coerceAtMost(680f).coerceAtLeast(0f)
    val isCompact = viewportWidthDp < HUD_COMPACT_CHAT_BAR_MAX_WIDTH.value
    val fixedChrome = if (isCompact) {
        // 4 row items (history, stacked range+channel pill, input box, trailing send/overflow slot) -> 3 gaps
        rowHorizontalPaddingDp +
            (itemSpacingDp * 3f) +
            historyButtonWidthDp +
            compactRangeChannelWidthDp +
            sendButtonWidthDp +
            compactInputInnerPaddingDp
    } else {
        // 5 or 6 row items (history, range, input box with channel badge, optional dictate, translate, send)
        val gapCount = if (speechRecognitionAvailable) 5f else 4f
        val dictateChrome = if (speechRecognitionAvailable) dictateButtonWidthDp else 0f
        rowHorizontalPaddingDp +
            (itemSpacingDp * gapCount) +
            historyButtonWidthDp +
            wideRangeWidthDp +
            wideChannelWidthDp +
            6f +
            dictateChrome +
            translateButtonWidthDp +
            sendButtonWidthDp +
            wideInputInnerPaddingDp
    }
    return (barWidth - fixedChrome).coerceAtLeast(0f)
}

/**
 * Immutable coordination model for mutually exclusive transient 3D HUD overlays on [WorldScreen].
 *
 * Rules:
 * - Expanding camera controls closes any open [ActiveWorldTool] drawer or object pick sheet.
 * - Opening any [ActiveWorldTool] drawer or object pick sheet collapses camera controls and
 *   the hover height popover.
 * - [camControlsExpanded] participates in [anyTransientOverlayOpen] and deterministic system
 *   Back dismissal right after [showHoverPopover] and [hudMenuOpen].
 */
internal data class WorldHudOverlayState(
    val activeTool: ActiveWorldTool = ActiveWorldTool.NONE,
    val hasSelectedPick: Boolean = false,
    val camControlsExpanded: Boolean = false,
    val showHoverPopover: Boolean = false,
    val hudMenuOpen: Boolean = false,
    val hudEditLayoutMode: Boolean = false,
    val diagnosticPickMode: Boolean = false,
    val chatMiniFeedExpanded: Boolean = false,
) {
    val anyTransientOverlayOpen: Boolean
        get() = hasSelectedPick ||
            activeTool != ActiveWorldTool.NONE ||
            camControlsExpanded ||
            hudMenuOpen ||
            hudEditLayoutMode ||
            showHoverPopover ||
            diagnosticPickMode ||
            chatMiniFeedExpanded

    val hasBackDismissibleOverlay: Boolean
        get() = diagnosticPickMode ||
            hudEditLayoutMode ||
            showHoverPopover ||
            hudMenuOpen ||
            camControlsExpanded ||
            hasSelectedPick ||
            activeTool != ActiveWorldTool.NONE ||
            chatMiniFeedExpanded

    fun openTool(tool: ActiveWorldTool): WorldHudOverlayState = if (tool == ActiveWorldTool.NONE) {
        copy(activeTool = ActiveWorldTool.NONE)
    } else {
        copy(
            activeTool = tool,
            hasSelectedPick = false,
            camControlsExpanded = false,
            showHoverPopover = false,
            chatMiniFeedExpanded = false,
        )
    }

    fun toggleTool(tool: ActiveWorldTool): WorldHudOverlayState = if (activeTool == tool) {
        copy(activeTool = ActiveWorldTool.NONE)
    } else {
        openTool(tool)
    }

    fun openPick(): WorldHudOverlayState = copy(
        hasSelectedPick = true,
        activeTool = ActiveWorldTool.NONE,
        camControlsExpanded = false,
        showHoverPopover = false,
        chatMiniFeedExpanded = false,
    )

    fun dismissPick(): WorldHudOverlayState = copy(hasSelectedPick = false)

    fun setCameraControlsExpanded(expanded: Boolean): WorldHudOverlayState = if (expanded) {
        copy(
            camControlsExpanded = true,
            activeTool = ActiveWorldTool.NONE,
            hasSelectedPick = false,
            chatMiniFeedExpanded = false,
        )
    } else {
        copy(
            camControlsExpanded = false,
            showHoverPopover = false,
        )
    }

    fun setHoverPopoverVisible(visible: Boolean): WorldHudOverlayState = copy(showHoverPopover = visible)

    fun setChatMiniFeedExpanded(expanded: Boolean): WorldHudOverlayState = if (expanded) {
        copy(
            chatMiniFeedExpanded = true,
            activeTool = ActiveWorldTool.NONE,
            hasSelectedPick = false,
            camControlsExpanded = false,
            showHoverPopover = false,
        )
    } else {
        copy(chatMiniFeedExpanded = false)
    }

    fun dismissTopOverlayOnBack(): WorldHudOverlayState = when {
        diagnosticPickMode -> copy(diagnosticPickMode = false)
        hudEditLayoutMode -> copy(hudEditLayoutMode = false)
        showHoverPopover -> copy(showHoverPopover = false)
        hudMenuOpen -> copy(hudMenuOpen = false)
        camControlsExpanded -> copy(camControlsExpanded = false)
        hasSelectedPick -> copy(hasSelectedPick = false)
        activeTool != ActiveWorldTool.NONE -> copy(activeTool = ActiveWorldTool.NONE)
        chatMiniFeedExpanded -> copy(chatMiniFeedExpanded = false)
        else -> this
    }

    fun resetForZenMode(): WorldHudOverlayState = WorldHudOverlayState()
}

/**
 * Single-item priority banner kinds rendered in the Top-Center HUD slot of [WorldScreen].
 * Ordered strictly from highest to lowest priority so overlapping status banners never stack.
 */
enum class TopCenterBannerKind {
    HUD_ADJUST,
    DIAGNOSTIC_PICK,
    MCP_APPROVAL,
    LOVENSE_CONSENT,
    GRIEF_GUARD,
    RENDER_FALLBACK,
    AUTOPILOT,
    CAPTURE_STATUS,
    WORLD_FROZEN,
    CAMERA_RESET,
}

/** Pure, JVM-testable priority resolver for the World HUD top-center banner slot. */
object WorldHudBannerQueue {
    fun selectHighestPriority(
        hudAdjustActive: Boolean = false,
        diagnosticPickActive: Boolean = false,
        mcpApprovalPending: Boolean = false,
        lovenseConsentPending: Boolean = false,
        griefGuardBannerVisible: Boolean = false,
        renderFallbackVisible: Boolean = false,
        autopilotActive: Boolean = false,
        captureStatusVisible: Boolean = false,
        worldFrozen: Boolean = false,
        cameraDecoupled: Boolean = false,
    ): TopCenterBannerKind? = when {
        hudAdjustActive -> TopCenterBannerKind.HUD_ADJUST
        diagnosticPickActive -> TopCenterBannerKind.DIAGNOSTIC_PICK
        mcpApprovalPending -> TopCenterBannerKind.MCP_APPROVAL
        lovenseConsentPending -> TopCenterBannerKind.LOVENSE_CONSENT
        griefGuardBannerVisible -> TopCenterBannerKind.GRIEF_GUARD
        renderFallbackVisible -> TopCenterBannerKind.RENDER_FALLBACK
        autopilotActive -> TopCenterBannerKind.AUTOPILOT
        captureStatusVisible -> TopCenterBannerKind.CAPTURE_STATUS
        worldFrozen -> TopCenterBannerKind.WORLD_FROZEN
        cameraDecoupled -> TopCenterBannerKind.CAMERA_RESET
        else -> null
    }
}

/** Axis-aligned bounding box in dp coordinates used by the pure JVM HUD geometry solver. */
data class HudRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun overlaps(other: HudRect): Boolean = left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun verticalGapTo(below: HudRect): Float = below.top - bottom

    fun horizontalGapTo(rightward: HudRect): Float = rightward.left - right
}

/** Resolved top-region HUD slot bounding boxes for collision verification. */
data class WorldHudTopLayoutGeometry(
    val topStartBounds: HudRect?,
    val topEndBounds: HudRect,
    val bannerBounds: HudRect?,
    val minimapBounds: HudRect?,
    val minimapCollapsedToPill: Boolean = false,
)

/** Resolved bottom-region HUD slot bounding boxes for collision verification. */
data class WorldHudBottomLayoutGeometry(
    val movementPadBounds: HudRect,
    val actionClusterBounds: HudRect,
    val standButtonBounds: HudRect?,
    val chatBarBounds: HudRect?,
    val standButtonBottomPaddingDp: Float,
    val compactActionRows: Boolean,
    val joystickDiameterDp: Float = HUD_COMPACT_JOYSTICK_DIAMETER.value,
)

/** Resolved bottom-corner alignments for the movement pad and Cam/Fly cluster. */
data class WorldHudBottomSlots(
    val movementPadAlignment: Alignment,
    val movementPadHorizontalAlignment: Alignment.Horizontal,
    val camFlyAlignment: Alignment,
    val camFlyHorizontalAlignment: Alignment.Horizontal,
    val autoHideWhenIdle: Boolean,
)

/** Pure slot coordinator for mirroring bottom thumb-zone controls across [ThumbstickPlacement] modes. */
object WorldHudSlotLayout {
    fun resolve(placement: ThumbstickPlacement): WorldHudBottomSlots = when (placement) {
        ThumbstickPlacement.LEFT -> WorldHudBottomSlots(
            movementPadAlignment = Alignment.BottomStart,
            movementPadHorizontalAlignment = Alignment.Start,
            camFlyAlignment = Alignment.BottomEnd,
            camFlyHorizontalAlignment = Alignment.End,
            autoHideWhenIdle = false,
        )

        ThumbstickPlacement.RIGHT -> WorldHudBottomSlots(
            movementPadAlignment = Alignment.BottomEnd,
            movementPadHorizontalAlignment = Alignment.End,
            camFlyAlignment = Alignment.BottomStart,
            camFlyHorizontalAlignment = Alignment.Start,
            autoHideWhenIdle = false,
        )

        ThumbstickPlacement.AUTO_HIDE -> WorldHudBottomSlots(
            movementPadAlignment = Alignment.BottomStart,
            movementPadHorizontalAlignment = Alignment.Start,
            camFlyAlignment = Alignment.BottomEnd,
            camFlyHorizontalAlignment = Alignment.End,
            autoHideWhenIdle = true,
        )
    }

    /**
     * Pure JVM-testable 2D geometry solver for the top HUD region (top-start essentials bar,
     * top-end controls including MCP Kill Switch and Zen toggle, top-center priority banner,
     * and top-end minimap).
     */
    fun solveTopSlots(
        viewportWidthDp: Float,
        viewportHeightDp: Float = 844f,
        zenMode: Boolean = false,
        mcpKillSwitchVisible: Boolean = false,
        mcpKillSwitchWidthDp: Float = 112f,
        topStartContentHeightDp: Float = 48f,
        bannerActive: Boolean = false,
        bannerHeightDp: Float = 56f,
        minimapVisible: Boolean = false,
        bottomReservedHeightDp: Float? = null,
        isPanned: Boolean = false,
    ): WorldHudTopLayoutGeometry {
        val isCompactPhone = viewportWidthDp < HUD_COMPACT_PHONE_MAX_WIDTH.value
        val edgeMargin = 8f
        val topEndContentWidth = buildList {
            if (mcpKillSwitchVisible) add(mcpKillSwitchWidthDp)
            if (zenMode) {
                add(48f) // MasterAudioMuteButton
                add(48f) // NotificationBellButton
            }
            add(48f) // world_zen_toggle
        }.let { widths ->
            widths.sum() + (widths.size - 1).coerceAtLeast(0) * 8f
        }
        val topEndFootprintFromRight = topEndContentWidth + edgeMargin
        val topEndBounds = HudRect(
            left = (viewportWidthDp - edgeMargin - topEndContentWidth).coerceAtLeast(0f),
            top = edgeMargin,
            right = viewportWidthDp - edgeMargin,
            bottom = edgeMargin + 48f,
        )

        val topStartEndPadding = computeHudTopStartEndPadding(
            measuredTopEndWidth = topEndFootprintFromRight.dp,
        ).value
        val topStartBounds = if (zenMode) {
            null
        } else {
            HudRect(
                left = edgeMargin,
                top = edgeMargin,
                right = (viewportWidthDp - topStartEndPadding).coerceAtLeast(edgeMargin),
                bottom = edgeMargin + topStartContentHeightDp,
            )
        }

        val measuredTopHudHeight = if (zenMode) 0.dp else (edgeMargin + topStartContentHeightDp).dp
        val hudTopClearance = computeHudTopClearance(measuredTopHudHeight = measuredTopHudHeight).value

        val minimapWidth = if (viewportWidthDp < HUD_COMPACT_MINIMAP_MAX_WIDTH.value) {
            HUD_MINIMAP_COMPACT_WIDTH.value
        } else {
            HUD_MINIMAP_STANDARD_WIDTH.value
        }

        val bannerBounds = if (bannerActive) {
            val bannerWidth = computeTopBannerMaxWidth(
                viewportWidthDp = viewportWidthDp.dp,
                minimapVisible = minimapVisible && !zenMode,
                minimapWidthDp = minimapWidth.dp,
            ).value
            val bannerLeft = ((viewportWidthDp - bannerWidth) * 0.5f).coerceAtLeast(12f)
            HudRect(
                left = bannerLeft,
                top = hudTopClearance,
                right = bannerLeft + bannerWidth,
                bottom = hudTopClearance + bannerHeightDp.coerceAtLeast(HUD_MIN_TOP_BANNER_HEIGHT.value),
            )
        } else {
            null
        }

        var minimapCollapsedToPill = false
        val minimapBounds = if (minimapVisible && !zenMode) {
            val minimapTop = computeMinimapTopClearance(
                hudTopClearance = hudTopClearance.dp,
                measuredBannerHeight = if (bannerActive) bannerHeightDp.dp else 0.dp,
                isCompactPhone = isCompactPhone,
                bannerActive = bannerActive,
            ).value
            val bottomReserved = bottomReservedHeightDp ?: run {
                val bottom = solveBottomSlots(
                    viewportWidthDp = viewportWidthDp,
                    viewportHeightDp = viewportHeightDp,
                )
                val rightBottomTop = minOf(bottom.movementPadBounds.top, bottom.actionClusterBounds.top)
                (viewportHeightDp - rightBottomTop).coerceAtLeast(0f)
            }
            val availableMinimapHeight = (viewportHeightDp - bottomReserved - HUD_SLOT_VERTICAL_GUTTER.value - minimapTop)
                .coerceAtLeast(0f)
            val budget = computeMinimapBudget(
                viewportWidthDp = viewportWidthDp.dp,
                availableHeightDp = availableMinimapHeight.dp,
                isPanned = isPanned,
            )
            minimapCollapsedToPill = budget.collapsedToPill
            val right = viewportWidthDp - 10f
            HudRect(
                left = (right - budget.widthDp.value).coerceAtLeast(0f),
                top = minimapTop,
                right = right,
                bottom = minimapTop + budget.totalHeightDp.value,
            )
        } else {
            null
        }

        return WorldHudTopLayoutGeometry(
            topStartBounds = topStartBounds,
            topEndBounds = topEndBounds,
            bannerBounds = bannerBounds,
            minimapBounds = minimapBounds,
            minimapCollapsedToPill = minimapCollapsedToPill,
        )
    }

    /**
     * Pure JVM-testable 2D geometry solver for the bottom thumb zone (movement pad, opposing action
     * cluster, seated Stand band, and bottom chat bar) across [ThumbstickPlacement] modes.
     */
    fun solveBottomSlots(
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        placement: ThumbstickPlacement = ThumbstickPlacement.LEFT,
        useDpad: Boolean = false,
        movementPadRevealed: Boolean = true,
        isSeated: Boolean = false,
        isGroundSitting: Boolean = false,
        isFlying: Boolean = false,
        hasWornHud: Boolean = false,
        hudAdjustActive: Boolean = false,
        chatBarVisible: Boolean = true,
        trailingDrawerClearanceDp: Float = 0f,
    ): WorldHudBottomLayoutGeometry {
        val isCompactPhone = viewportWidthDp < HUD_COMPACT_PHONE_MAX_WIDTH.value
        val compactActionRows = viewportWidthDp < HUD_NARROW_ACTION_STACK_MAX_WIDTH.value
        val slots = resolve(placement)
        val edgePadding = 12f
        val endEdgePadding = maxOf(edgePadding, trailingDrawerClearanceDp)
        val hudBottomClearance = if (chatBarVisible) 70f else 16f
        val bottomY = viewportHeightDp - hudBottomClearance

        val chatBarBounds = if (chatBarVisible) {
            val chatWidth = (viewportWidthDp - 16f).coerceIn(0f, 680f)
            val chatLeft = (viewportWidthDp - chatWidth) * 0.5f
            HudRect(
                left = chatLeft,
                top = viewportHeightDp - 58f,
                right = chatLeft + chatWidth,
                bottom = viewportHeightDp - 6f,
            )
        } else {
            null
        }

        val joystickDiameter = computeJoystickDiameter(
            viewportWidthDp = viewportWidthDp.dp,
            viewportHeightDp = viewportHeightDp.dp,
        )
        val (padWidthDp, padHeightDp) = computeMovementPadFallbackSizeDp(
            isNarrowToolbar = compactActionRows,
            useDpad = useDpad,
            autoHideWhenIdle = slots.autoHideWhenIdle,
            movementPadRevealed = movementPadRevealed,
            joystickDiameterDp = joystickDiameter,
        )
        val padWidth = padWidthDp.value
        val padHeight = padHeightDp.value

        // Opposing action cluster width & height
        val showSitChip = !isGroundSitting && !isFlying
        val actionWidth = computeActionClusterFallbackWidthDp(
            compactActionRows = compactActionRows,
            isSeated = isSeated,
            isGroundSitting = isGroundSitting,
            isFlying = isFlying,
            hasWornHud = hasWornHud,
            hudAdjustActive = hudAdjustActive,
        ).value
        val actionHeight = if (compactActionRows) {
            // Narrow phone (< 430dp): max 2 chips per row (<= 166dp wide) and worn-HUD scale/pan collapsed behind Adjust HUD
            var rows = 1 // [Cam, Fly]
            if (showSitChip || hasWornHud) rows++ // [Sit, HUD]
            if (!isSeated) rows++ // [Jump/Up, Crouch/Down]
            if (hasWornHud) {
                rows++ // [Adjust HUD]
                if (hudAdjustActive) {
                    rows += 2 // compact 2x2 scale/pan/reset rows
                }
            }
            rows * 48f + (rows - 1).coerceAtLeast(0) * 6f
        } else {
            // Wide viewport (>= 430dp): single row of Cam/Sit/Fly/HUD
            var rows = 1
            if (!isSeated) rows++
            if (hasWornHud) rows++
            rows * 48f + (rows - 1).coerceAtLeast(0) * 6f
        }

        val movementPadBounds = if (slots.movementPadHorizontalAlignment == Alignment.Start) {
            HudRect(
                left = edgePadding,
                top = bottomY - padHeight,
                right = edgePadding + padWidth,
                bottom = bottomY,
            )
        } else {
            HudRect(
                left = viewportWidthDp - endEdgePadding - padWidth,
                top = bottomY - padHeight,
                right = viewportWidthDp - endEdgePadding,
                bottom = bottomY,
            )
        }

        val actionClusterBounds = if (slots.camFlyHorizontalAlignment == Alignment.End) {
            HudRect(
                left = viewportWidthDp - endEdgePadding - actionWidth,
                top = bottomY - actionHeight,
                right = viewportWidthDp - endEdgePadding,
                bottom = bottomY,
            )
        } else {
            HudRect(
                left = edgePadding,
                top = bottomY - actionHeight,
                right = edgePadding + actionWidth,
                bottom = bottomY,
            )
        }

        val standBottomPadding = computeBottomCenterBandBottomPadding(
            hudBottomClearance = hudBottomClearance.dp,
            measuredMovementPadHeight = padHeight.dp,
            measuredActionClusterHeight = actionHeight.dp,
            isCompactPhone = isCompactPhone,
            bottomClustersVisible = true,
            viewportWidthDp = viewportWidthDp.dp,
            measuredMovementPadWidth = padWidth.dp,
            measuredActionClusterWidth = actionWidth.dp,
            clusterEdgePadding = edgePadding.dp,
            trailingOcclusionWidthDp = trailingDrawerClearanceDp.dp,
        ).value

        val standButtonBounds = if (isSeated) {
            val standWidth = 128f
            val standHeight = 48f
            val innerBandWidth = (viewportWidthDp - edgePadding - endEdgePadding).coerceIn(0f, 480f)
            val outerBandWidth = edgePadding + innerBandWidth + endEdgePadding
            val outerBandLeft = (viewportWidthDp - outerBandWidth) * 0.5f
            val standLeft = outerBandLeft + edgePadding + (innerBandWidth - standWidth) * 0.5f
            val standBottom = viewportHeightDp - standBottomPadding
            HudRect(
                left = standLeft,
                top = standBottom - standHeight,
                right = standLeft + standWidth,
                bottom = standBottom,
            )
        } else {
            null
        }

        return WorldHudBottomLayoutGeometry(
            movementPadBounds = movementPadBounds,
            actionClusterBounds = actionClusterBounds,
            standButtonBounds = standButtonBounds,
            chatBarBounds = chatBarBounds,
            standButtonBottomPaddingDp = standBottomPadding,
            compactActionRows = compactActionRows,
            joystickDiameterDp = joystickDiameter.value,
        )
    }

    /**
     * Computes default mobile HUD chrome coverage ratio for a portrait phone viewport
     * (used by unit tests to verify the >= 85% unobstructed 3D viewport guardrail).
     */
    fun defaultChromeCoverageFraction(
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        joystickDiameterDp: Float = if (viewportWidthDp < 600f) 112f else 136f,
    ): Float {
        if (viewportWidthDp <= 0f || viewportHeightDp <= 0f) return 1f
        val viewportArea = viewportWidthDp * viewportHeightDp
        // Top-start 3 pills (Voice, Quick, Tools) + Top-end 48dp Zen button
        val topStartBarArea = 210f * 48f
        val topEndZenArea = 48f * 48f
        // Bottom-start circular joystick + 48dp style toggle
        val joystickRadius = joystickDiameterDp * 0.5f
        val joystickArea = (PI * joystickRadius * joystickRadius).toFloat()
        val styleToggleArea = 48f * 48f
        // Bottom-end compact Cam + Fly pills
        val camFlyArea = 132f * 48f
        // Bottom-center persistent chat bar
        val chatBarWidth = (viewportWidthDp - 16f).coerceAtLeast(0f).coerceAtMost(680f)
        val chatBarArea = chatBarWidth * 48f
        val totalChromeArea = topStartBarArea + topEndZenArea + joystickArea + styleToggleArea + camFlyArea + chatBarArea
        return (totalChromeArea / viewportArea).coerceIn(0f, 1f)
    }
}

/**
 * Three-detent vertical sizing model for the unified non-modal docked viewport host on [WorldScreen].
 */
internal enum class DockedViewportDetent {
    /** Collapsed to header-only peek bar so almost the entire 3D viewport is unobstructed. */
    PEEK,

    /** Compact docked height (~36% of viewport height) for live tweaking while orbiting the 3D scene. */
    COMPACT,

    /** Expanded docked height (~56% of viewport height) for deeper editing without covering the upper viewport. */
    EXPANDED,
}

/**
 * Pure, JVM-testable detent math for the interactive vertical drag handle on the unified
 * docked viewport host.
 */
internal object DockedViewportDetentMath {
    const val COMPACT_HEIGHT_FRACTION: Float = 0.36f
    const val EXPANDED_HEIGHT_FRACTION: Float = 0.56f
    const val DEFAULT_PEEK_HEIGHT_DP: Float = 112f
    const val MIN_COMPACT_HEIGHT_DP: Float = 180f
    const val MIN_EXPANDED_HEIGHT_DP: Float = 240f
    const val FLING_VELOCITY_THRESHOLD_PX_PER_SEC: Float = 600f

    fun heightForDetent(
        detent: DockedViewportDetent,
        viewportHeight: Dp,
        peekHeight: Dp = DEFAULT_PEEK_HEIGHT_DP.dp,
    ): Dp {
        val safePeek = peekHeight.coerceAtLeast(72.dp)
        val expanded = if (viewportHeight > 0.dp) {
            (viewportHeight * EXPANDED_HEIGHT_FRACTION).coerceAtLeast(MIN_EXPANDED_HEIGHT_DP.dp)
        } else {
            420.dp
        }
        val compact = if (viewportHeight > 0.dp) {
            (viewportHeight * COMPACT_HEIGHT_FRACTION)
                .coerceAtLeast(MIN_COMPACT_HEIGHT_DP.dp)
                .coerceAtMost(expanded)
        } else {
            280.dp
        }
        return when (detent) {
            DockedViewportDetent.PEEK -> safePeek.coerceAtMost(compact)
            DockedViewportDetent.COMPACT -> compact
            DockedViewportDetent.EXPANDED -> expanded
        }
    }

    /**
     * Snaps a vertical drag/fling to the target [DockedViewportDetent].
     *
     * Negative [velocityPxPerSec] means dragging upward (expanding the panel);
     * positive [velocityPxPerSec] means dragging downward (collapsing the panel).
     */
    fun resolveSnapDetent(
        currentHeight: Dp,
        velocityPxPerSec: Float,
        viewportHeight: Dp,
        peekHeight: Dp = DEFAULT_PEEK_HEIGHT_DP.dp,
    ): DockedViewportDetent {
        val peekH = heightForDetent(DockedViewportDetent.PEEK, viewportHeight, peekHeight).value
        val compactH = heightForDetent(DockedViewportDetent.COMPACT, viewportHeight, peekHeight).value
        val expandedH = heightForDetent(DockedViewportDetent.EXPANDED, viewportHeight, peekHeight).value
        val h = currentHeight.value

        if (velocityPxPerSec <= -FLING_VELOCITY_THRESHOLD_PX_PER_SEC) {
            return if (h < (peekH + compactH) * 0.5f) {
                DockedViewportDetent.COMPACT
            } else {
                DockedViewportDetent.EXPANDED
            }
        }
        if (velocityPxPerSec >= FLING_VELOCITY_THRESHOLD_PX_PER_SEC) {
            return if (h > (compactH + expandedH) * 0.5f) {
                DockedViewportDetent.COMPACT
            } else {
                DockedViewportDetent.PEEK
            }
        }

        val peekMid = (peekH + compactH) * 0.5f
        val compactMid = (compactH + expandedH) * 0.5f
        return when {
            h < peekMid -> DockedViewportDetent.PEEK
            h < compactMid -> DockedViewportDetent.COMPACT
            else -> DockedViewportDetent.EXPANDED
        }
    }

    fun nextCycleDetent(current: DockedViewportDetent): DockedViewportDetent = when (current) {
        DockedViewportDetent.EXPANDED -> DockedViewportDetent.COMPACT
        DockedViewportDetent.COMPACT -> DockedViewportDetent.PEEK
        DockedViewportDetent.PEEK -> DockedViewportDetent.EXPANDED
    }

    fun togglePeek(
        current: DockedViewportDetent,
        lastNonPeekDetent: DockedViewportDetent,
    ): DockedViewportDetent = if (current == DockedViewportDetent.PEEK) {
        if (lastNonPeekDetent == DockedViewportDetent.PEEK) {
            DockedViewportDetent.EXPANDED
        } else {
            lastNonPeekDetent
        }
    } else {
        DockedViewportDetent.PEEK
    }
}

/**
 * Responsive placement mode for `world_docked_tool_host` across phone and tablet breakpoints.
 */
internal enum class DockedToolHostPlacement {
    /** Compact phone (`< 600.dp`): bottom-center docked sheet with 3 vertical detents. */
    BOTTOM_SHEET,

    /** Tablet / wide viewport (`>= 600.dp`): `340.dp` trailing side drawer leaving the 3D center unobstructed. */
    TRAILING_SIDE_DRAWER,
}

/**
 * Resolved responsive geometry and HUD clearance for `world_docked_tool_host`.
 */
internal data class DockedToolHostLayout(
    val placement: DockedToolHostPlacement,
    val widthDp: Dp,
    val maxHeightDp: Dp,
    val topClearanceDp: Dp,
    val trailingReservedWidthDp: Dp,
    val isShortViewport: Boolean,
)

/**
 * Computes responsive placement, size, and trailing clearance for `world_docked_tool_host`:
 * - Compact phones (`< HUD_COMPACT_PHONE_MAX_WIDTH` / `600.dp`): bottom-center sheet capped at
 *   [HUD_DOCKED_BOTTOM_SHEET_MAX_WIDTH] (`560.dp`) and `56%` expanded viewport height.
 * - Tablets and wide viewports (`>= 600.dp`): `340.dp` trailing side drawer docked cleanly below
 *   the top-end HUD control bar, preserving full vertical scrollable height on short landscape
 *   viewports (`< 480.dp`) and exposing [DockedToolHostLayout.trailingReservedWidthDp] so other
 *   HUD slots clear the panel without overlap.
 */
internal fun computeDockedToolHostLayout(
    viewportWidthDp: Dp,
    viewportHeightDp: Dp,
    hudTopClearance: Dp,
    extraTopPadding: Dp = 0.dp,
    extraHorizontalPadding: Dp = 0.dp,
    extraBottomPadding: Dp = 0.dp,
    expandedFullWidth: Boolean = false,
    drawerWidth: Dp = HUD_DOCKED_SIDE_DRAWER_WIDTH,
    bottomSheetMaxWidth: Dp = HUD_DOCKED_BOTTOM_SHEET_MAX_WIDTH,
    edgeMargin: Dp = HUD_DOCKED_SIDE_DRAWER_MARGIN,
    gutter: Dp = HUD_SLOT_HORIZONTAL_GUTTER,
): DockedToolHostLayout {
    val isShortViewport = viewportHeightDp > 0.dp && viewportHeightDp < HUD_SHORT_VIEWPORT_MAX_HEIGHT
    if (viewportWidthDp < HUD_COMPACT_PHONE_MAX_WIDTH) {
        val availableWidth = (viewportWidthDp - edgeMargin * 2).coerceAtLeast(0.dp)
        val width = if (expandedFullWidth) {
            availableWidth
        } else {
            minOf(bottomSheetMaxWidth, availableWidth)
        }
        val expandedMaxHeight = if (expandedFullWidth && viewportHeightDp > 0.dp) {
            (viewportHeightDp - hudTopClearance - edgeMargin - extraBottomPadding)
                .coerceAtLeast(DockedViewportDetentMath.MIN_EXPANDED_HEIGHT_DP.dp)
                .coerceAtMost((viewportHeightDp - edgeMargin).coerceAtLeast(DockedViewportDetentMath.MIN_COMPACT_HEIGHT_DP.dp))
        } else {
            DockedViewportDetentMath.heightForDetent(DockedViewportDetent.EXPANDED, viewportHeightDp)
        }
        return DockedToolHostLayout(
            placement = DockedToolHostPlacement.BOTTOM_SHEET,
            widthDp = width,
            maxHeightDp = expandedMaxHeight,
            topClearanceDp = edgeMargin,
            trailingReservedWidthDp = 0.dp,
            isShortViewport = isShortViewport,
        )
    }

    // Trailing side drawer sits under Slot 2 (Top-End), which is a single 48dp control row
    // (HUD_MIN_TOP_BAR_HEIGHT = 58.dp + 8.dp gutter), so a tall Top-Start stats stack never crushes
    // the drawer on short landscape viewports (< 480.dp).
    val topEndClearance = computeHudTopClearance(0.dp) + extraTopPadding
    val topClearance = if (isShortViewport) {
        topEndClearance
    } else {
        maxOf(topEndClearance, minOf(hudTopClearance, topEndClearance))
    }
    val bottomMargin = edgeMargin + extraBottomPadding
    val horizontalEdge = edgeMargin + extraHorizontalPadding
    val width = if (expandedFullWidth) {
        (viewportWidthDp - horizontalEdge * 2).coerceAtLeast(drawerWidth)
    } else {
        drawerWidth.coerceAtMost((viewportWidthDp - horizontalEdge * 2).coerceAtLeast(0.dp))
    }
    val maxHeight = if (viewportHeightDp > 0.dp) {
        val rawAvailable = viewportHeightDp - topClearance - bottomMargin
        rawAvailable.coerceAtLeast(
            minOf(DockedViewportDetentMath.MIN_COMPACT_HEIGHT_DP.dp, (viewportHeightDp - edgeMargin).coerceAtLeast(120.dp)),
        )
    } else {
        560.dp
    }
    val trailingReserved = width + horizontalEdge + gutter
    return DockedToolHostLayout(
        placement = DockedToolHostPlacement.TRAILING_SIDE_DRAWER,
        widthDp = width,
        maxHeightDp = maxHeight,
        topClearanceDp = topClearance,
        trailingReservedWidthDp = trailingReserved,
        isShortViewport = isShortViewport,
    )
}

/**
 * Computes a viewport-proportional max-height cap for [WorldActionSheet] so long object/avatar
 * action lists scroll internally without obscuring the upper 3D scene.
 */
internal fun computeWorldActionSheetMaxHeight(windowHeight: Dp): Dp = if (windowHeight > 0.dp) {
    (windowHeight * DockedViewportDetentMath.EXPANDED_HEIGHT_FRACTION)
        .coerceAtLeast(DockedViewportDetentMath.MIN_EXPANDED_HEIGHT_DP.dp)
} else {
    420.dp
}
