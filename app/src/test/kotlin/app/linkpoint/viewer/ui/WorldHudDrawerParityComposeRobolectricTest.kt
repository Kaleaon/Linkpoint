package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedDockedSheetSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests verifying `world-hud-drawer` parity:
 * - `PlacesDrawer(embeddedInSheet = true)` renders non-modally with zero scrim and a working collapse toggle.
 * - `PlacesDrawer(embeddedInSheet = false)` preserves standalone modal scrim and close affordance.
 * - Responsive `world_docked_tool_host` docks as a bottom sheet on `< 600.dp` phones and as a
 *   `340.dp` trailing side drawer on `>= 600.dp` tablets and short landscape viewports without
 *   colliding with `world_stand_up_button`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class WorldHudDrawerParityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun embeddedPlacesDrawerRendersWithoutScrimAndSupportsCollapseToggle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var collapsed by mutableStateOf(false)
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ThemedDockedSheetSurface(
                        showDragHandle = false,
                        applyNavigationBarsPadding = false,
                        applyImePadding = false,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .widthIn(max = HUD_DOCKED_BOTTOM_SHEET_MAX_WIDTH)
                            .heightIn(
                                max = DockedViewportDetentMath.heightForDetent(
                                    detent = DockedViewportDetent.EXPANDED,
                                    viewportHeight = 915.dp,
                                ),
                            )
                            .testTag("world_docked_tool_host"),
                    ) {
                        PlacesDrawer(
                            host = app.host,
                            onDismiss = { dismissed = true },
                            embeddedInSheet = true,
                            collapsedOverride = collapsed,
                            onToggleCollapsedOverride = { collapsed = !collapsed },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("world_docked_tool_host").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("places_drawer_scrim").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_slurl_input").assertIsDisplayed()

        val expandedHeight = composeRule.onNodeWithTag("world_docked_tool_host").getUnclippedBoundsInRoot().height

        val collapseBtn = composeRule.onNodeWithTag("places_collapse_toggle")
        val _ = collapseBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = collapseBtn.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue("Tapping collapse toggle must set collapsed=true", collapsed)
        composeRule.onNodeWithTag("places_slurl_input").assertDoesNotExist()
        val collapsedHeight = composeRule.onNodeWithTag("world_docked_tool_host").getUnclippedBoundsInRoot().height
        assertTrue(
            "Collapsed peek height ($collapsedHeight) must be smaller than expanded height ($expandedHeight)",
            collapsedHeight < expandedHeight,
        )

        val _ = composeRule.onNodeWithContentDescription("Close Places").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue("Tapping close button must invoke onDismiss", dismissed)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun standalonePlacesDrawerPreservesModalScrimAndCloseAffordance() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    PlacesDrawer(
                        host = app.host,
                        onDismiss = { dismissed = true },
                        embeddedInSheet = false,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("places_drawer_scrim").assertExists()
        val _ = composeRule.onNodeWithTag("places_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("places_collapse_toggle").assertDoesNotExist()

        val _ = composeRule.onNodeWithContentDescription("Close Places").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue("Standalone modal PlacesDrawer close button must dismiss", dismissed)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp")
    fun tabletDockedHostDocksAt340DpTrailingEdgeWithoutCollidingWithStandButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var expandedFullWidth by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BoxWithConstraints(modifier = Modifier.size(1024.dp, 768.dp)) {
                    val layout = computeDockedToolHostLayout(
                        viewportWidthDp = maxWidth,
                        viewportHeightDp = maxHeight,
                        hudTopClearance = 66.dp,
                        expandedFullWidth = expandedFullWidth,
                    )
                    assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, layout.placement)

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 12.dp, end = layout.trailingReservedWidthDp, bottom = 12.dp)
                            .widthIn(max = 480.dp)
                            .fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ThemedButton(
                            onClick = {},
                            modifier = Modifier.testTag("world_stand_up_button"),
                        ) {
                            Text("Stand")
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(
                                top = layout.topClearanceDp,
                                end = HUD_DOCKED_SIDE_DRAWER_MARGIN,
                                bottom = HUD_DOCKED_SIDE_DRAWER_MARGIN,
                            )
                            .width(layout.widthDp)
                            .heightIn(max = layout.maxHeightDp),
                    ) {
                        ThemedDockedSheetSurface(
                            showDragHandle = false,
                            applyNavigationBarsPadding = false,
                            applyImePadding = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = layout.maxHeightDp)
                                .testTag("world_docked_tool_host"),
                        ) {
                            PlacesDrawer(
                                host = app.host,
                                onDismiss = {},
                                embeddedInSheet = true,
                                onDestinationsExpandedChanged = { expandedFullWidth = it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        val hostNode = composeRule.onNodeWithTag("world_docked_tool_host")
        val _ = hostNode.assertIsDisplayed().assertWidthIsEqualTo(340.dp)
        composeRule.onNodeWithTag("places_drawer_scrim").assertDoesNotExist()

        val hostBounds = hostNode.getUnclippedBoundsInRoot()
        val standBounds = composeRule.onNodeWithTag("world_stand_up_button").getUnclippedBoundsInRoot()
        assertTrue(
            "Stand button right (${standBounds.right}) must clear trailing drawer left (${hostBounds.left})",
            standBounds.right <= hostBounds.left,
        )
        assertTrue(
            "Trailing drawer top (${hostBounds.top}) must clear top-end HUD bar (66.dp)",
            hostBounds.top >= 65.dp,
        )
    }

    @Test
    @Config(qualifiers = "w720dp-h360dp")
    fun shortLandscapeViewportKeeps340DpTrailingDrawerHeaderUnclipped() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BoxWithConstraints(modifier = Modifier.size(720.dp, 360.dp)) {
                    val layout = computeDockedToolHostLayout(
                        viewportWidthDp = maxWidth,
                        viewportHeightDp = maxHeight,
                        hudTopClearance = 186.dp,
                    )
                    assertEquals(DockedToolHostPlacement.TRAILING_SIDE_DRAWER, layout.placement)
                    assertTrue(layout.isShortViewport)

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(
                                top = layout.topClearanceDp,
                                end = HUD_DOCKED_SIDE_DRAWER_MARGIN,
                                bottom = HUD_DOCKED_SIDE_DRAWER_MARGIN,
                            )
                            .width(layout.widthDp)
                            .heightIn(max = layout.maxHeightDp),
                    ) {
                        ThemedDockedSheetSurface(
                            showDragHandle = false,
                            applyNavigationBarsPadding = false,
                            applyImePadding = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = layout.maxHeightDp)
                                .testTag("world_docked_tool_host"),
                        ) {
                            QuickPrefsDrawer(
                                host = app.host,
                                onClose = {},
                                embeddedInSheet = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        val hostBounds = composeRule.onNodeWithTag("world_docked_tool_host").getUnclippedBoundsInRoot()
        assertEquals(340.dp, hostBounds.width)
        assertTrue("Short landscape host must fit within 360.dp height", hostBounds.bottom <= 360.dp)
        val _ = composeRule.onNodeWithTag("quick_prefs_collapse_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertFalse(
            "QuickPrefsDrawer header must not clip past host bottom",
            composeRule.onNodeWithTag("quick_prefs_collapse_toggle").getUnclippedBoundsInRoot().bottom > hostBounds.bottom,
        )
    }
}
