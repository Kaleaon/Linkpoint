package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.shared.GizmoMode
import app.linkpoint.viewer.world.shared.ProjectedGizmoState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose UI tests verifying:
 * - [WorldMinimapOverlay] keeps [MinimapResidentCalloutPill] bounded inside the minimap height budget
 *   so selecting a resident pip cannot overflow into bottom-right HUD controls.
 * - [WorldRadialPieMenuContent] keeps its dismiss scrim full-bleed while clamping the radial ring
 *   and "More Actions" pill inside [WindowInsets.safeDrawing].
 * - [StylusHoverReticleOverlay] clamps its hover label chip inside [WindowInsets.safeDrawing].
 * - [ViewportGizmoOverlay] keeps its 3D canvas full-bleed while offsetting its scrollable mode bar
 *   inside [WindowInsets.safeDrawing] below `topHudClearance` across narrow widths and RTL layouts.
 * - [WorldZenToggleButton] preserves 48dp minimum touch targets and toggles cleanly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class HudOverlayBoundsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun minimapResidentCalloutStaysWithinMinimapHeightBudgetWithoutGrowingOverlay() {
        val residentId = UUID.fromString("00000000-0000-0000-0000-000000000042")
        val nearby = listOf(
            NearbyAvatar(
                id = residentId,
                name = "Aria Resident",
                x = 132,
                y = 130,
                z = 26,
                distance = 4.5,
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
                    rlvaCanShowLocation = true,
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                    compact = true,
                    canvasSizeOverride = 88.dp,
                )
            }
        }

        val beforeBounds = composeRule.onNodeWithTag("world_minimap_overlay").getUnclippedBoundsInRoot()

        val actions = composeRule.onNodeWithTag("minimap_canvas")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val inspect = actions.first { it.label == "Inspect Aria Resident" }
        composeRule.runOnUiThread {
            val _ = inspect.action()
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("minimap_resident_callout").assertIsDisplayed()
        val afterBounds = composeRule.onNodeWithTag("world_minimap_overlay").getUnclippedBoundsInRoot()
        val calloutBounds = composeRule.onNodeWithTag("minimap_resident_callout").getUnclippedBoundsInRoot()

        assertEquals(
            "Selecting a resident pip must not grow the minimap overlay height beyond its budget",
            beforeBounds.height.value,
            afterBounds.height.value,
            1.0f,
        )
        assertTrue(
            "Callout top (${calloutBounds.top}) must remain inside minimap top (${afterBounds.top})",
            calloutBounds.top >= afterBounds.top - 1.dp,
        )
        assertTrue(
            "Callout bottom (${calloutBounds.bottom}) must remain inside minimap bottom (${afterBounds.bottom})",
            calloutBounds.bottom <= afterBounds.bottom + 1.dp,
        )
    }

    @Test
    fun radialPieMenuKeepsScrimFullBleedWhileClampingRingAndMorePillToSafeDrawing() {
        val viewportW = 400.dp
        val viewportH = 800.dp
        val safeLeft = 40.dp
        val safeTop = 64.dp
        val safeRight = 24.dp
        val safeBottom = 48.dp
        val slices = resolveRadialPieSlices(
            isAvatar = false,
            hasTargetId = true,
            isSelfAvatar = false,
            hasOwnerProfileId = true,
            canPerformWorldInventoryActions = true,
            isMuted = false,
            touchBlockedByRlva = false,
            sitBlockedByRlva = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { it.light }) {
                Box(modifier = Modifier.size(viewportW, viewportH)) {
                    WorldRadialPieMenuContent(
                        targetName = "Corner Chair",
                        anchorXPx = 0f,
                        anchorYPx = 0f,
                        slices = slices,
                        onSelectAction = {},
                        onMoreActions = {},
                        onDismiss = {},
                        safeDrawingInsets = WindowInsets(
                            left = safeLeft,
                            top = safeTop,
                            right = safeRight,
                            bottom = safeBottom,
                        ),
                    )
                }
            }
        }

        val scrimBounds = composeRule.onNodeWithTag("world_radial_scrim").getUnclippedBoundsInRoot()
        assertEquals(0f, scrimBounds.left.value, 1.0f)
        assertEquals(0f, scrimBounds.top.value, 1.0f)
        assertEquals(viewportW.value, scrimBounds.right.value, 1.0f)
        assertEquals(viewportH.value, scrimBounds.bottom.value, 1.0f)

        val ringBounds = composeRule.onNodeWithTag("world_radial_ring").getUnclippedBoundsInRoot()
        assertTrue("Radial ring left (${ringBounds.left}) must clear safeLeft ($safeLeft)", ringBounds.left >= safeLeft - 1.dp)
        assertTrue("Radial ring top (${ringBounds.top}) must clear safeTop ($safeTop)", ringBounds.top >= safeTop - 1.dp)
        assertTrue("Radial ring right (${ringBounds.right}) must clear safeRight", ringBounds.right <= viewportW - safeRight + 1.dp)
        assertTrue("Radial ring bottom (${ringBounds.bottom}) must clear safeBottom", ringBounds.bottom <= viewportH - safeBottom + 1.dp)

        val moreBounds = composeRule.onNodeWithTag("world_radial_more_actions").getUnclippedBoundsInRoot()
        assertTrue("More pill left (${moreBounds.left}) must clear safeLeft ($safeLeft)", moreBounds.left >= safeLeft - 1.dp)
        assertTrue("More pill top (${moreBounds.top}) must clear safeTop ($safeTop)", moreBounds.top >= safeTop - 1.dp)
        assertTrue("More pill right (${moreBounds.right}) must clear safeRight", moreBounds.right <= viewportW - safeRight + 1.dp)
        assertTrue("More pill bottom (${moreBounds.bottom}) must clear safeBottom", moreBounds.bottom <= viewportH - safeBottom + 1.dp)
    }

    @Test
    fun stylusHoverChipClampsInsideSafeDrawingInsets() {
        val viewportW = 400.dp
        val viewportH = 800.dp
        val safeLeft = 44.dp
        val safeTop = 56.dp
        val safeRight = 24.dp
        val safeBottom = 48.dp

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { it.light }) {
                Box(modifier = Modifier.size(viewportW, viewportH)) {
                    StylusHoverReticleOverlay(
                        hoverState = StylusHoverState(
                            xPx = 2f,
                            yPx = 2f,
                            targetLabel = "Sculpted Bench",
                            isHudTarget = false,
                        ),
                        visible = true,
                        safeDrawingInsets = WindowInsets(
                            left = safeLeft,
                            top = safeTop,
                            right = safeRight,
                            bottom = safeBottom,
                        ),
                    )
                }
            }
        }

        val chipBounds = composeRule.onNodeWithTag("stylus_hover_label").getUnclippedBoundsInRoot()
        assertTrue("Stylus label left (${chipBounds.left}) must clear safeLeft ($safeLeft)", chipBounds.left >= safeLeft - 1.dp)
        assertTrue("Stylus label top (${chipBounds.top}) must clear safeTop ($safeTop)", chipBounds.top >= safeTop - 1.dp)
        assertTrue("Stylus label right (${chipBounds.right}) must clear safeRight", chipBounds.right <= viewportW - safeRight + 1.dp)
        assertTrue("Stylus label bottom (${chipBounds.bottom}) must clear safeBottom", chipBounds.bottom <= viewportH - safeBottom + 1.dp)
    }

    @Test
    fun stylusHoverLongChipClampsInsideNarrowBottomRightSafeDrawingInsets() {
        val viewportW = 240.dp
        val viewportH = 320.dp
        val safeLeft = 48.dp
        val safeTop = 40.dp
        val safeRight = 48.dp
        val safeBottom = 64.dp

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { it.light }) {
                Box(modifier = Modifier.size(viewportW, viewportH)) {
                    StylusHoverReticleOverlay(
                        hoverState = StylusHoverState(
                            xPx = 10_000f,
                            yPx = 10_000f,
                            targetLabel = "Extremely Long Mesh Prim Name That Exceeds Narrow Safe Width",
                            isHudTarget = true,
                        ),
                        visible = true,
                        safeDrawingInsets = WindowInsets(
                            left = safeLeft,
                            top = safeTop,
                            right = safeRight,
                            bottom = safeBottom,
                        ),
                    )
                }
            }
        }

        val chipBounds = composeRule.onNodeWithTag("stylus_hover_label").getUnclippedBoundsInRoot()
        assertTrue("Stylus label left (${chipBounds.left}) must clear safeLeft ($safeLeft)", chipBounds.left >= safeLeft - 1.dp)
        assertTrue("Stylus label top (${chipBounds.top}) must clear safeTop ($safeTop)", chipBounds.top >= safeTop - 1.dp)
        assertTrue("Stylus label right (${chipBounds.right}) must clear safeRight", chipBounds.right <= viewportW - safeRight + 1.dp)
        assertTrue("Stylus label bottom (${chipBounds.bottom}) must clear safeBottom", chipBounds.bottom <= viewportH - safeBottom + 1.dp)
    }

    @Test
    fun zenToggleButtonPreserves48DpTouchTargetAndToggles() {
        var toggled = 0
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { it.light }) {
                WorldZenToggleButton(
                    zenMode = false,
                    onToggleZen = { toggled++ },
                    modifier = Modifier,
                )
            }
        }

        val zenBtn = composeRule.onNode(
            androidx.compose.ui.test.hasContentDescription("Enter Zen 3D mode"),
        )
        val _ = zenBtn.assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggled)
    }

    @Test
    fun gizmoModeBarRespectsSafeDrawingInsetsAndTopHudClearanceWhileKeepingCanvasFullBleed() {
        val viewportW = 400.dp
        val viewportH = 800.dp
        val safeLeft = 40.dp
        val safeTop = 56.dp
        val safeRight = 24.dp
        val safeBottom = 48.dp
        val topHudClearance = 84.dp
        val stateFlow = MutableStateFlow(
            ProjectedGizmoState(
                active = true,
                isPoserMode = false,
                mode = GizmoMode.TRANSLATE,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { it.light }) {
                Box(modifier = Modifier.size(viewportW, viewportH)) {
                    ViewportGizmoOverlay(
                        stateFlow = stateFlow,
                        visible = true,
                        onModeChange = {},
                        onCoordFrameToggle = {},
                        onSnapToggle = {},
                        safeDrawingInsets = WindowInsets(
                            left = safeLeft,
                            top = safeTop,
                            right = safeRight,
                            bottom = safeBottom,
                        ),
                        topHudClearance = topHudClearance,
                    )
                }
            }
        }

        val canvasBounds = composeRule.onNodeWithTag("viewport_gizmo_canvas").getUnclippedBoundsInRoot()
        assertEquals(0f, canvasBounds.left.value, 1.0f)
        assertEquals(0f, canvasBounds.top.value, 1.0f)
        assertEquals(viewportW.value, canvasBounds.right.value, 1.0f)
        assertEquals(viewportH.value, canvasBounds.bottom.value, 1.0f)

        val modeBarBounds = composeRule.onNodeWithTag("viewport_gizmo_mode_bar").getUnclippedBoundsInRoot()
        val expectedTop = safeTop + topHudClearance
        assertEquals(
            "Gizmo mode bar top (${modeBarBounds.top}) must sit below safeTop ($safeTop) + topHudClearance ($topHudClearance)",
            expectedTop.value,
            modeBarBounds.top.value,
            1.0f,
        )
        assertTrue(
            "Gizmo mode bar left (${modeBarBounds.left}) must clear safeLeft ($safeLeft) + 12.dp",
            modeBarBounds.left >= safeLeft + 12.dp - 1.dp,
        )
        assertTrue(
            "Gizmo mode bar right (${modeBarBounds.right}) must clear safeRight ($safeRight) + 12.dp",
            modeBarBounds.right <= viewportW - safeRight - 12.dp + 1.dp,
        )
    }

    @Test
    fun gizmoModeBarScrollsAllFiveChipsReachablyAt360DpComfortableDensity() {
        val viewportW = 360.dp
        val viewportH = 800.dp
        val safeLeft = 16.dp
        val safeTop = 44.dp
        val safeRight = 16.dp
        val safeBottom = 24.dp
        val topHudClearance = 76.dp
        val comfortableLayout = LayoutPacks.ALL.first { it.densityProfile == DensityProfile.COMFORTABLE }
        val stateFlow = MutableStateFlow(
            ProjectedGizmoState(
                active = true,
                isPoserMode = false,
                mode = GizmoMode.TRANSLATE,
            ),
        )
        val selectedModes = mutableListOf<GizmoMode>()
        var coordToggled = 0
        var snapToggled = 0

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first { it.light },
                layout = comfortableLayout,
            ) {
                Box(modifier = Modifier.size(viewportW, viewportH)) {
                    ViewportGizmoOverlay(
                        stateFlow = stateFlow,
                        visible = true,
                        onModeChange = { selectedModes += it },
                        onCoordFrameToggle = { coordToggled++ },
                        onSnapToggle = { snapToggled++ },
                        safeDrawingInsets = WindowInsets(
                            left = safeLeft,
                            top = safeTop,
                            right = safeRight,
                            bottom = safeBottom,
                        ),
                        topHudClearance = topHudClearance,
                    )
                }
            }
        }

        val modeBarBounds = composeRule.onNodeWithTag("viewport_gizmo_mode_bar").getUnclippedBoundsInRoot()
        assertEquals(
            (safeTop + topHudClearance).value,
            modeBarBounds.top.value,
            1.0f,
        )
        assertTrue(
            "Gizmo mode bar left (${modeBarBounds.left}) must stay inside safeLeft + 12.dp",
            modeBarBounds.left >= safeLeft + 12.dp - 1.dp,
        )
        assertTrue(
            "Gizmo mode bar right (${modeBarBounds.right}) must stay inside viewportW - safeRight - 12.dp",
            modeBarBounds.right <= viewportW - safeRight - 12.dp + 1.dp,
        )

        val chipTags = listOf(
            "gizmo_mode_translate",
            "gizmo_mode_rotate",
            "gizmo_mode_scale",
            "gizmo_frame_toggle",
            "gizmo_snap_toggle",
        )
        for (tag in chipTags) {
            val _ = composeRule.onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
        }

        assertEquals(
            listOf(GizmoMode.TRANSLATE, GizmoMode.ROTATE, GizmoMode.SCALE),
            selectedModes,
        )
        assertEquals(1, coordToggled)
        assertEquals(1, snapToggled)
    }

    @Test
    fun gizmoModeBarRespectsAsymmetricSafeDrawingInsetsInRtlLayout() {
        val viewportW = 360.dp
        val viewportH = 800.dp
        val safeLeft = 48.dp
        val safeTop = 40.dp
        val safeRight = 16.dp
        val safeBottom = 24.dp
        val topHudClearance = 72.dp
        val comfortableLayout = LayoutPacks.ALL.first { it.densityProfile == DensityProfile.COMFORTABLE }
        val stateFlow = MutableStateFlow(
            ProjectedGizmoState(
                active = true,
                isPoserMode = false,
                mode = GizmoMode.TRANSLATE,
            ),
        )
        var snapToggled = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                LinkpointTheme(
                    palette = Palettes.ALL.first { it.light },
                    layout = comfortableLayout,
                ) {
                    Box(modifier = Modifier.size(viewportW, viewportH)) {
                        ViewportGizmoOverlay(
                            stateFlow = stateFlow,
                            visible = true,
                            onModeChange = {},
                            onCoordFrameToggle = {},
                            onSnapToggle = { snapToggled++ },
                            safeDrawingInsets = WindowInsets(
                                left = safeLeft,
                                top = safeTop,
                                right = safeRight,
                                bottom = safeBottom,
                            ),
                            topHudClearance = topHudClearance,
                        )
                    }
                }
            }
        }

        val modeBarBounds = composeRule.onNodeWithTag("viewport_gizmo_mode_bar").getUnclippedBoundsInRoot()
        assertEquals(
            (safeTop + topHudClearance).value,
            modeBarBounds.top.value,
            1.0f,
        )
        assertTrue(
            "RTL gizmo mode bar left (${modeBarBounds.left}) must clear safeLeft ($safeLeft) + 12.dp",
            modeBarBounds.left >= safeLeft + 12.dp - 1.dp,
        )
        assertTrue(
            "RTL gizmo mode bar right (${modeBarBounds.right}) must clear safeRight ($safeRight) + 12.dp",
            modeBarBounds.right <= viewportW - safeRight - 12.dp + 1.dp,
        )

        val _ = composeRule.onNodeWithTag("gizmo_snap_toggle")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, snapToggled)
    }
}
