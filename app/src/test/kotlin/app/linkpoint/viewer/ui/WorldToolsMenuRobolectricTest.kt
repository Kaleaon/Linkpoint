package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class WorldToolsMenuRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolveWorldToolsGridColumnsFallsBackToTwoColumnsWhenNarrowOrLargeFont() {
        assertEquals(2, resolveWorldToolsGridColumns(328.dp, 1.0f))
        assertEquals(2, resolveWorldToolsGridColumns(359.dp, 1.0f))
        assertEquals(3, resolveWorldToolsGridColumns(360.dp, 1.0f))
        assertEquals(3, resolveWorldToolsGridColumns(411.dp, 1.0f))
        assertEquals(3, resolveWorldToolsGridColumns(411.dp, 1.14f))
        assertEquals(2, resolveWorldToolsGridColumns(411.dp, 1.15f))
        assertEquals(2, resolveWorldToolsGridColumns(411.dp, 1.3f))
    }

    @Test
    fun worldToolsCategoriesMatchCanonicalTaxonomy() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScrollableToolsSheetContainer(width = 411.dp, fontScale = 1.0f) {
                    RenderDefaultToolsMenu(developerMode = true)
                }
            }
        }

        // Category 1: Camera & Photo
        for (tag in listOf(
            "world_phototools_chip",
            "world_snapshot_chip",
            "world_camera_presets_chip",
            "world_pip_chip",
        )) {
            assertInCategory("world_tools_category_camera_photo", tag)
        }
        assertNotInCategory("world_tools_category_camera_photo", "world_poser_chip")

        // Category 2: Avatar & Appearance
        for (tag in listOf(
            "world_poser_chip",
            "world_ao_chip",
            "world_outfits_chip",
            "world_body_shape_chip",
        )) {
            assertInCategory("world_tools_category_avatar_appearance", tag)
        }

        // Category 3: Navigation & World
        for (tag in listOf(
            "world_places_chip",
            "world_map_chip",
            "world_teleports_chip",
            "world_minimap_chip",
            "world_quick_touch_chip",
        )) {
            assertInCategory("world_tools_category_navigation_world", tag)
        }
        assertNotInCategory("world_tools_category_navigation_world", "world_quick_routines_chip")

        // Category 4: Diagnostics
        for (tag in listOf(
            "world_quick_routines_chip",
            "world_stats_toggle_chip",
            "world_cache_assets_chip",
            "world_avatar_health_chip",
            "world_animation_explorer_chip",
            "world_script_debug_tools_chip",
            "world_inspect_3d_button",
        )) {
            assertInCategory("world_tools_category_diagnostics", tag)
        }
    }

    @Test
    fun tappingFiveNewChipsClosesToolsSheetAndRoutesToTargetHandlers() {
        var activeTool = ActiveWorldTool.TOOLS_MENU
        var snapshotCount = 0
        var camControlsExpanded = false
        var worldMapCount = 0
        val openedMoreDestinations = mutableListOf<String>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScrollableToolsSheetContainer(width = 411.dp, fontScale = 1.0f) {
                    RenderDefaultToolsMenu(
                        onSelectTool = { tool -> activeTool = tool },
                        onCaptureSnapshot = {
                            activeTool = ActiveWorldTool.NONE
                            snapshotCount += 1
                        },
                        onOpenCameraPresets = {
                            activeTool = ActiveWorldTool.NONE
                            camControlsExpanded = true
                        },
                        onOpenWorldMap = {
                            activeTool = ActiveWorldTool.NONE
                            worldMapCount += 1
                        },
                        onOpenMoreDestination = { dest ->
                            activeTool = ActiveWorldTool.NONE
                            openedMoreDestinations += dest
                        },
                    )
                }
            }
        }

        val newChips = listOf(
            "world_snapshot_chip",
            "world_camera_presets_chip",
            "world_places_chip",
            "world_map_chip",
            "world_cache_assets_chip",
        )
        for (tag in newChips) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo().assertIsDisplayed()
            val _ = node.assertWidthIsAtLeast(48.dp)
            val _ = node.assertHeightIsAtLeast(56.dp)
        }

        // Snapshot
        activeTool = ActiveWorldTool.TOOLS_MENU
        val _ = composeRule.onNodeWithTag("world_snapshot_chip").performScrollTo().performClick()
        assertEquals(ActiveWorldTool.NONE, activeTool)
        assertEquals(1, snapshotCount)

        // Camera Presets
        activeTool = ActiveWorldTool.TOOLS_MENU
        val _ = composeRule.onNodeWithTag("world_camera_presets_chip").performScrollTo().performClick()
        assertEquals(ActiveWorldTool.NONE, activeTool)
        assertTrue(camControlsExpanded)

        // Places
        activeTool = ActiveWorldTool.TOOLS_MENU
        val _ = composeRule.onNodeWithTag("world_places_chip").performScrollTo().performClick()
        assertEquals(ActiveWorldTool.PLACES, activeTool)

        // World Map
        activeTool = ActiveWorldTool.TOOLS_MENU
        val _ = composeRule.onNodeWithTag("world_map_chip").performScrollTo().performClick()
        assertEquals(ActiveWorldTool.NONE, activeTool)
        assertEquals(1, worldMapCount)

        // Cache & Assets
        activeTool = ActiveWorldTool.TOOLS_MENU
        val _ = composeRule.onNodeWithTag("world_cache_assets_chip").performScrollTo().performClick()
        assertEquals(ActiveWorldTool.NONE, activeTool)
        assertEquals(listOf("CACHE"), openedMoreDestinations)
    }

    @Test
    fun medium411DpWidthUsesThreeColumnsAtDefaultFontScale() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScrollableToolsSheetContainer(width = 411.dp, fontScale = 1.0f) {
                    RenderDefaultToolsMenu(developerMode = true)
                }
            }
        }

        val photoBounds = composeRule.onNodeWithTag("world_phototools_chip").getUnclippedBoundsInRoot()
        val snapshotBounds = composeRule.onNodeWithTag("world_snapshot_chip").getUnclippedBoundsInRoot()
        val cameraPresetsBounds = composeRule.onNodeWithTag("world_camera_presets_chip").getUnclippedBoundsInRoot()
        val pipBounds = composeRule.onNodeWithTag("world_pip_chip").getUnclippedBoundsInRoot()

        assertTrue(
            "Photo, Snapshot, and Camera Presets should share row 1 at 411dp width",
            abs((photoBounds.top - snapshotBounds.top).value) < 2f &&
                abs((photoBounds.top - cameraPresetsBounds.top).value) < 2f,
        )
        assertTrue(
            "PiP should wrap onto row 2 beneath Photo at 411dp width",
            pipBounds.top > photoBounds.bottom,
        )

        val animationExplorerNode = composeRule.onNodeWithTag("world_animation_explorer_chip")
        val _ = animationExplorerNode.performScrollTo().assertIsDisplayed()
        val animationLayout = assertChipLabelWrappedWithoutTruncation(
            "world_animation_explorer_chip",
            animationExplorerNode,
        )
        assertEquals(
            "Animation Explorer should wrap onto 2 lines in 3-column layout without truncation",
            2,
            animationLayout.lineCount,
        )
    }

    @Test
    fun compact360DpWidthFallsBackToTwoColumnsWithoutSingleLineTruncation() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScrollableToolsSheetContainer(width = 360.dp, fontScale = 1.0f) {
                    RenderDefaultToolsMenu(developerMode = true)
                }
            }
        }

        assertTwoColumnCameraPhotoLayout()

        for (tag in listOf(
            "world_camera_presets_chip",
            "world_cache_assets_chip",
            "world_animation_explorer_chip",
            "world_script_debug_tools_chip",
        )) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo().assertIsDisplayed()
            val _ = assertChipLabelWrappedWithoutTruncation(tag, node)
        }
    }

    @Test
    fun compact360DpAt130PercentFontScaleUsesTwoColumnsWithoutTruncation() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScrollableToolsSheetContainer(width = 360.dp, fontScale = 1.3f) {
                    RenderDefaultToolsMenu(developerMode = true)
                }
            }
        }

        assertTwoColumnCameraPhotoLayout()

        for (tag in listOf(
            "world_camera_presets_chip",
            "world_cache_assets_chip",
            "world_animation_explorer_chip",
            "world_script_debug_tools_chip",
        )) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo().assertIsDisplayed()
            val _ = assertChipLabelWrappedWithoutTruncation(tag, node)
        }
    }

    @Test
    fun wide411DpAt130PercentFontScaleFallsBackToTwoColumnsWithoutTruncation() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScrollableToolsSheetContainer(width = 411.dp, fontScale = 1.3f) {
                    RenderDefaultToolsMenu(developerMode = true)
                }
            }
        }

        assertTwoColumnCameraPhotoLayout()

        for (tag in listOf(
            "world_camera_presets_chip",
            "world_cache_assets_chip",
            "world_animation_explorer_chip",
            "world_script_debug_tools_chip",
        )) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo().assertIsDisplayed()
            val _ = assertChipLabelWrappedWithoutTruncation(tag, node)
        }
    }

    private fun assertInCategory(categoryTag: String, chipTag: String) {
        val _ = composeRule
            .onNode(hasTestTag(chipTag) and hasAnyAncestor(hasTestTag(categoryTag)))
            .assertExists()
    }

    private fun assertNotInCategory(categoryTag: String, chipTag: String) {
        composeRule
            .onNode(hasTestTag(chipTag) and hasAnyAncestor(hasTestTag(categoryTag)))
            .assertDoesNotExist()
    }

    private fun assertTwoColumnCameraPhotoLayout() {
        val photoBounds = composeRule.onNodeWithTag("world_phototools_chip").getUnclippedBoundsInRoot()
        val snapshotBounds = composeRule.onNodeWithTag("world_snapshot_chip").getUnclippedBoundsInRoot()
        val cameraPresetsBounds = composeRule.onNodeWithTag("world_camera_presets_chip").getUnclippedBoundsInRoot()

        assertTrue(
            "Photo and Snapshot should share row 1 in 2-column layout",
            abs((photoBounds.top - snapshotBounds.top).value) < 2f,
        )
        assertTrue(
            "Camera Presets should wrap onto row 2 below Photo in 2-column layout",
            cameraPresetsBounds.top > photoBounds.bottom,
        )
        assertTrue(
            "Camera Presets should align with left column in 2-column layout",
            abs((cameraPresetsBounds.left - photoBounds.left).value) < 2f,
        )
    }

    private fun assertChipLabelWrappedWithoutTruncation(
        tag: String,
        node: SemanticsNodeInteraction,
    ): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        val invoked = action?.invoke(results) == true
        assertTrue("Expected GetTextLayoutResult action on $tag", invoked)
        assertTrue("Expected TextLayoutResult on $tag", results.isNotEmpty())
        val layout = results.first()
        assertTrue(
            "Expected $tag to render in 1..2 lines, was ${layout.lineCount}",
            layout.lineCount in 1..2,
        )
        assertFalse(
            "Expected $tag not to have visual overflow/truncation " +
                "(lines=${layout.lineCount}, didOverflowWidth=${layout.didOverflowWidth}, " +
                "didOverflowHeight=${layout.didOverflowHeight}, size=${layout.size}, " +
                "ellipsized=${layout.isLineEllipsized(layout.lineCount - 1)})",
            layout.hasVisualOverflow,
        )
        assertFalse(
            "Expected $tag last line not to be ellipsized",
            layout.isLineEllipsized(layout.lineCount - 1),
        )
        return layout
    }

    @Composable
    private fun ScrollableToolsSheetContainer(
        width: Dp,
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        val baseDensity = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
        ) {
            Box(modifier = Modifier.width(width)) {
                ThemedToolPanel(
                    title = "World Tools",
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        content()
                    }
                }
            }
        }
    }

    @Composable
    private fun RenderDefaultToolsMenu(
        developerMode: Boolean = false,
        onSelectTool: (ActiveWorldTool) -> Unit = {},
        onCaptureSnapshot: () -> Unit = {},
        onOpenCameraPresets: () -> Unit = {},
        onOpenWorldMap: () -> Unit = {},
        onOpenMoreDestination: (String) -> Unit = {},
    ) {
        WorldToolsMenuSheetContent(
            avatarPoseEnabled = false,
            aoEnabled = true,
            aoSlotShortLabel = "Stand",
            activeTool = ActiveWorldTool.TOOLS_MENU,
            miniMapVisible = false,
            quickTouch = false,
            statsVisible = false,
            pictureInPictureEnabled = false,
            developerMode = developerMode,
            diagnosticPickMode = false,
            rlvaEnabled = false,
            rlvaRestrictionsCount = 0,
            lovenseEnabled = false,
            lovensePanicStopped = false,
            mcpActiveOrKilled = false,
            recentTeleports = emptyList(),
            canTeleportNow = true,
            rlvaTeleportBlocked = false,
            isOffline = false,
            onSelectTool = onSelectTool,
            onCaptureSnapshot = onCaptureSnapshot,
            onOpenCameraPresets = onOpenCameraPresets,
            onOpenWorldMap = onOpenWorldMap,
            onToggleMiniMap = {},
            onToggleQuickTouch = {},
            onTogglePictureInPicture = {},
            onToggleStats = {},
            onToggleDiagnosticPick = {},
            onPanicStopLovense = {},
            onTriggerMcpKillSwitch = {},
            onOpenMoreDestination = onOpenMoreDestination,
            onOpenAreaSearch = {},
            onOpenDiagnosticsMore = {},
            onTeleportHistoryEntry = {},
            onOpenFullTeleportHistory = {},
            onClose = {},
            onHapticChipTap = {},
        )
    }
}
