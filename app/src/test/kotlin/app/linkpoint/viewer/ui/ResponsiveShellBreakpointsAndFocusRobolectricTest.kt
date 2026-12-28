package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.layout.LpLayoutModel
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ResolvedLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w840dp-h900dp", application = TestLinkpointApp::class)
class ResponsiveShellBreakpointsAndFocusRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun testHost() = ApplicationProvider.getApplicationContext<TestLinkpointApp>().host

    @Composable
    private fun makeState(
        isWide: Boolean,
        selected: NavDestination,
        onSelect: (NavDestination) -> Unit,
    ): ShellChromeState = ShellChromeState(
        title = "Local Chat",
        subtitle = "Welcome Island · 128,128",
        balance = "L$1,250",
        isWide = isWide,
        snack = SnackbarHostState(),
        host = testHost(),
        onOpenBalance = {},
        onOpenMyProfile = {},
        onOpenAppearance = {},
        onLogout = {},
        selectedDestination = selected,
        onSelectDestination = onSelect,
        layout = LocalLinkpointLayout.current,
        look = LocalLinkpointLook.current,
    )

    @Test
    fun convertedRailShells_switchBetweenCompactBottomBarAt360dpAndWideRailAt840dp() {
        val cases = listOf(
            Triple(NavChrome.LCARS_SPLIT_FRAME, "shell_lcars_bar", "shell_lcars_rail"),
            Triple(NavChrome.LEFT_RAIL, "shell_rule_rail_bar", "shell_rule_rail_rail"),
            Triple(NavChrome.SWISS_GRID, "shell_swiss_bar", "shell_swiss_rail"),
            Triple(NavChrome.CYBERPUNK, "shell_cyberpunk_bar", "shell_cyberpunk_rail"),
        )

        var activeChrome by mutableStateOf(cases.first().first)
        var isWide by mutableStateOf(false)
        var selected by mutableStateOf(NavDestination.CHAT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == activeChrome }
            val viewportWidth = if (isWide) 840.dp else 360.dp
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                Box(Modifier.size(width = viewportWidth, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = activeChrome,
                        state = makeState(
                            isWide = isWide,
                            selected = selected,
                            onSelect = { selected = it },
                        ),
                    ) {
                        Text("Shell body")
                    }
                }
            }
        }

        for ((chrome, compactBarTag, wideRailTag) in cases) {
            composeRule.runOnUiThread {
                activeChrome = chrome
                isWide = false
                selected = NavDestination.CHAT
            }
            composeRule.waitForIdle()

            // Compact (360dp): side rail hidden, themed 6-item bottom bar shown
            composeRule.onNodeWithTag(wideRailTag).assertDoesNotExist()
            val _ = composeRule.onNodeWithTag(compactBarTag).assertExists()

            for (dest in NavDestination.COMPACT_ITEMS) {
                val nodes = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}")
                val _ = nodes.assertCountEquals(1)
                val bounds = composeRule.onNodeWithTag("nav_tab_${dest.testTagKey}").getUnclippedBoundsInRoot()
                assertTrue(
                    "$chrome compact tab ${dest.testTagKey} width ${bounds.width} must be >= 48.dp",
                    bounds.width >= 47.5.dp,
                )
                assertTrue(
                    "$chrome compact tab ${dest.testTagKey} height ${bounds.height} must be >= 48.dp",
                    bounds.height >= 47.5.dp,
                )
            }

            // Activating a compact tab updates selection
            val _ = composeRule
                .onNodeWithTag("nav_tab_${NavDestination.MAP.testTagKey}")
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals("$chrome compact tab activation should select MAP", NavDestination.MAP, selected)

            // Wide (840dp): 12-item side rail shown, compact bottom bar hidden
            composeRule.runOnUiThread {
                isWide = true
                selected = NavDestination.CHAT
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag(wideRailTag).assertExists()
            composeRule.onNodeWithTag(compactBarTag).assertDoesNotExist()

            for (dest in NavDestination.ALL_ITEMS) {
                val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
            }
        }
    }

    @Test
    fun metroPivotShell_usesWideVerticalPivotRailAndOmitsBottomAppBarAt840dp() {
        var isWide by mutableStateOf(false)
        var selected by mutableStateOf(NavDestination.CHAT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == NavChrome.TOP_PIVOT }
            val viewportWidth = if (isWide) 840.dp else 360.dp
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                Box(Modifier.size(width = viewportWidth, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = NavChrome.TOP_PIVOT,
                        state = makeState(
                            isWide = isWide,
                            selected = selected,
                            onSelect = { selected = it },
                        ),
                    ) {
                        Text("Metro body")
                    }
                }
            }
        }

        // Compact (360dp): bottom app bar present, vertical wide rail absent, 5 canonical compactPivotSections
        val _ = composeRule.onNodeWithTag("shell_metro_appbar").assertExists()
        composeRule.onNodeWithTag("shell_metro_rail").assertDoesNotExist()
        for (dest in NavDestination.COMPACT_PIVOT_ITEMS) {
            val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
        }

        // Wide (840dp): vertical 12-item pivot rail shown, compact app bar omitted
        composeRule.runOnUiThread { isWide = true }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("shell_metro_rail").assertExists()
        composeRule.onNodeWithTag("shell_metro_appbar").assertDoesNotExist()
        for (dest in NavDestination.ALL_ITEMS) {
            val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
        }

        val _ = composeRule.onNodeWithTag("nav_tab_${NavDestination.MAP.testTagKey}").performClick()
        composeRule.waitForIdle()
        assertEquals(NavDestination.MAP, selected)
    }

    @Test
    fun win95ClassicShell_compactTaskbarUsesStartAsSingleMoreTrigger() {
        var isWide by mutableStateOf(false)
        var selected by mutableStateOf(NavDestination.CHAT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == NavChrome.WIN95_CLASSIC }
            val viewportWidth = if (isWide) 840.dp else 360.dp
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                Box(Modifier.size(width = viewportWidth, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = NavChrome.WIN95_CLASSIC,
                        state = makeState(
                            isWide = isWide,
                            selected = selected,
                            onSelect = { selected = it },
                        ),
                    ) {
                        Text("Win95 body")
                    }
                }
            }
        }

        // Compact (360dp): Start button + 5 primary tabs (6 controls total); no duplicate nav_tab_more
        val _ = composeRule.onNodeWithTag("win95_start_button").assertExists()
        composeRule.onNodeWithTag("nav_tab_${NavDestination.MORE.testTagKey}").assertDoesNotExist()

        val startBounds = composeRule.onNodeWithTag("win95_start_button").getUnclippedBoundsInRoot()
        assertTrue("win95_start_button width ${startBounds.width} >= 48.dp", startBounds.width >= 47.5.dp)
        assertTrue("win95_start_button height ${startBounds.height} >= 48.dp", startBounds.height >= 47.5.dp)

        val expectedPrimary = NavDestination.COMPACT_ITEMS.filter { it != NavDestination.MORE }
        assertEquals(5, expectedPrimary.size)
        for (dest in expectedPrimary) {
            val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
            val bounds = composeRule.onNodeWithTag("nav_tab_${dest.testTagKey}").getUnclippedBoundsInRoot()
            assertTrue("Win95 tab ${dest.testTagKey} width ${bounds.width} >= 48.dp", bounds.width >= 47.5.dp)
            assertTrue("Win95 tab ${dest.testTagKey} height ${bounds.height} >= 48.dp", bounds.height >= 47.5.dp)
        }

        // Start button triggers NavDestination.MORE and accepts focus
        val _ = composeRule.onNodeWithTag("win95_start_button").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("win95_start_button").assertIsFocused()

        val _ = composeRule.onNodeWithTag("win95_start_button").performClick()
        composeRule.waitForIdle()
        assertEquals(NavDestination.MORE, selected)

        // Wide (840dp): 12-item wide rail without duplicate tags
        composeRule.runOnUiThread {
            isWide = true
            selected = NavDestination.CHAT
        }
        composeRule.waitForIdle()
        for (dest in NavDestination.ALL_ITEMS) {
            val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
        }
    }

    @Test
    fun all21NavChromeShells_haveUniqueTabTagsAndFocusablePrimaryTabsAt360dpAnd840dp() {
        assertEquals("Expected 21 NavChrome shells", 21, NavChrome.entries.size)

        var activeChrome by mutableStateOf(NavChrome.entries.first())
        var isWide by mutableStateOf(false)
        var selected by mutableStateOf(NavDestination.CHAT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == activeChrome }
            val viewportWidth = if (isWide) 840.dp else 360.dp
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                Box(Modifier.size(width = viewportWidth, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = activeChrome,
                        state = makeState(
                            isWide = isWide,
                            selected = selected,
                            onSelect = { selected = it },
                        ),
                    ) {
                        Text("Body")
                    }
                }
            }
        }

        for (chrome in NavChrome.entries) {
            for (wide in listOf(false, true)) {
                composeRule.runOnUiThread {
                    activeChrome = chrome
                    isWide = wide
                    selected = NavDestination.CHAT
                }
                composeRule.waitForIdle()

                // No duplicate nav_tab_* test tags anywhere in the shell
                for (dest in NavDestination.entries) {
                    val count = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").fetchSemanticsNodes().size
                    assertTrue(
                        "$chrome (isWide=$wide) has duplicate nav_tab_${dest.testTagKey} (count=$count)",
                        count <= 1,
                    )
                }

                // Wide layout always exposes all 12 ALL_ITEMS destinations
                if (wide) {
                    for (dest in NavDestination.ALL_ITEMS) {
                        val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
                    }
                } else if (chrome == NavChrome.TOP_PIVOT) {
                    // Metro compact pivot exposes the 5 canonical compactPivotSections + app bar overflow menu
                    for (dest in NavDestination.COMPACT_PIVOT_ITEMS) {
                        val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
                    }
                    val _ = composeRule.onNodeWithTag("metro_appbar_more_button").assertExists()
                } else {
                    // Compact layout exposes at least the 5 core primary destinations
                    for (dest in NavDestination.COMPACT_ITEMS.filter { it != NavDestination.MORE }) {
                        val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
                    }
                }

                // Primary tab accepts keyboard focus and activation
                val chatTab = composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}")
                val _ = chatTab.performSemanticsAction(SemanticsActions.RequestFocus)
                composeRule.waitForIdle()
                val _ = chatTab.assertIsFocused()

                val targetDest = if (!wide && chrome == NavChrome.TOP_PIVOT) NavDestination.RADAR else NavDestination.MAP
                val targetTab = composeRule.onNodeWithTag("nav_tab_${targetDest.testTagKey}")
                val _ = targetTab.performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                assertEquals(
                    "$chrome (isWide=$wide) activating ${targetDest.name} tab should select $targetDest",
                    targetDest,
                    selected,
                )
            }
        }
    }

    @Test
    fun all21NavChromeShells_receiveResolvedLayoutAndLookTokensFromTheme() {
        var activeChrome by mutableStateOf(NavChrome.entries.first())
        var observedState: ShellChromeState? = null
        val observedLooks = mutableMapOf<NavChrome, ResolvedLook>()

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == activeChrome }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                val state =
                    makeState(
                        isWide = false,
                        selected = NavDestination.CHAT,
                        onSelect = {},
                    )
                observedState = state
                observedLooks[activeChrome] = state.look
                Box(Modifier.size(width = 360.dp, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = activeChrome,
                        state = state,
                    ) {
                        Text("Tokens body")
                    }
                }
            }
        }

        for (chrome in NavChrome.entries) {
            composeRule.runOnUiThread {
                activeChrome = chrome
            }
            composeRule.waitForIdle()

            val expectedLayout = LayoutPacks.ALL.first { it.navChrome == chrome }
            val state = requireNotNull(observedState) { "Expected ShellChromeState for $chrome" }
            assertEquals("$chrome must receive active LayoutPack", expectedLayout, state.layout)
            assertTrue("$chrome spacingUnit must be positive", state.layout.spacingUnit > 0.dp)
            assertTrue("$chrome listSpacing must be non-negative", state.look.listSpacing >= 0.dp)
        }

        // Verify pack-distinct indicator shapes are preserved in ResolvedLook.
        assertEquals(
            "LCARS_SPLIT_FRAME must use asymmetric swept pill indicator",
            RoundedCornerShape(topStart = 0.dp, topEnd = 999.dp, bottomEnd = 999.dp, bottomStart = 0.dp),
            observedLooks[NavChrome.LCARS_SPLIT_FRAME]?.navIndicatorShape,
        )
        assertEquals(
            "M3_EXPRESSIVE must use symmetric pill indicator",
            RoundedCornerShape(999.dp),
            observedLooks[NavChrome.M3_EXPRESSIVE]?.navIndicatorShape,
        )
        assertEquals(
            "BRUTALIST must use sharp RectangleShape indicator",
            RectangleShape,
            observedLooks[NavChrome.BRUTALIST]?.navIndicatorShape,
        )
    }

    @Test
    fun metroPivotShell_compactRendersFiveCanonicalPivotSectionsAndReachesSecondaryDestinations() {
        var selected by mutableStateOf(NavDestination.WORLD)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("metro")) {
                Box(Modifier.size(width = 360.dp, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = NavChrome.TOP_PIVOT,
                        state = makeState(
                            isWide = false,
                            selected = selected,
                            onSelect = { selected = it },
                        ),
                    ) {
                        Text("Metro body")
                    }
                }
            }
        }

        // Exactly the 5 canonical compactPivotSections are rendered in the top pivot strip
        for (dest in NavDestination.COMPACT_PIVOT_ITEMS) {
            val _ = composeRule.onAllNodesWithTag("nav_tab_${dest.testTagKey}").assertCountEquals(1)
        }
        val secondaryDestinations = NavDestination.ALL_ITEMS.filterNot { it in NavDestination.COMPACT_PIVOT_ITEMS }
        for (dest in secondaryDestinations) {
            composeRule.onNodeWithTag("nav_tab_${dest.testTagKey}").assertDoesNotExist()
        }

        // App bar overflow button meets >= 48.dp touch target and opens remaining destinations
        val overflowBtn = composeRule.onNodeWithTag("metro_appbar_more_button")
        val overflowBounds = overflowBtn.getUnclippedBoundsInRoot()
        assertTrue("metro_appbar_more_button width ${overflowBounds.width} >= 48.dp", overflowBounds.width >= 47.5.dp)
        assertTrue("metro_appbar_more_button height ${overflowBounds.height} >= 48.dp", overflowBounds.height >= 47.5.dp)

        val _ = overflowBtn.performClick()
        composeRule.waitForIdle()
        for (dest in secondaryDestinations) {
            val _ = composeRule.onNodeWithTag("metro_appbar_dest_${dest.testTagKey}").assertExists()
        }

        val _ = composeRule.onNodeWithTag("metro_appbar_dest_${NavDestination.MAP.testTagKey}").performClick()
        composeRule.waitForIdle()
        assertEquals(NavDestination.MAP, selected)
    }

    @Test
    fun all21NavChromeShells_propagatePackGeometryAndRespectWideRailWidthBounds() {
        var activeChrome by mutableStateOf(NavChrome.LCARS_SPLIT_FRAME)
        var observedState: ShellChromeState? = null

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == activeChrome }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                val state =
                    makeState(
                        isWide = true,
                        selected = NavDestination.CHAT,
                        onSelect = {},
                    )
                observedState = state
                Box(Modifier.size(width = 840.dp, height = 800.dp)) {
                    LinkpointNavChromeShell(
                        navChrome = activeChrome,
                        state = state,
                    ) {
                        Text("Pack geometry body")
                    }
                }
            }
        }

        // LCARS wide rail must honor its 76dp standards contract from LpLayoutModel.
        val lcarsRailBounds = composeRule.onNodeWithTag("shell_lcars_rail").getUnclippedBoundsInRoot()
        assertTrue(
            "LCARS wide rail width ${lcarsRailBounds.width} should match 76.dp contract",
            lcarsRailBounds.width >= 74.dp && lcarsRailBounds.width <= 78.dp,
        )

        val railTags =
            mapOf(
                NavChrome.BOTTOM_DOCK to "shell_polished_rail",
                NavChrome.BOTTOM_TERMINAL to "shell_terminal_rail",
                NavChrome.LCARS_SPLIT_FRAME to "shell_lcars_rail",
                NavChrome.TOP_PIVOT to "shell_metro_rail",
                NavChrome.LEFT_RAIL to "shell_rule_rail_rail",
                NavChrome.BOTTOM_EDITORIAL to "shell_press_rail",
                NavChrome.ORBITAL_HUD to "shell_orbital_rail",
                NavChrome.COMPACT_DOCK to "shell_compact_rail",
                NavChrome.SWISS_GRID to "shell_swiss_rail",
                NavChrome.BRUTALIST to "shell_brutalist_rail",
                NavChrome.SKEUOMORPH to "shell_skeuomorph_rail",
                NavChrome.CYBERPUNK to "shell_cyberpunk_rail",
                NavChrome.PIP_BOY to "shell_pipboy_rail",
                NavChrome.STARGATE_COMMAND to "shell_stargate_rail",
                NavChrome.LIQUID_GLASS to "shell_liquid_glass_rail",
                NavChrome.M3_EXPRESSIVE to "shell_m3_expressive_rail",
                NavChrome.WINAMP_CLASSIC to "shell_winamp_rail",
                NavChrome.WIN95_CLASSIC to "shell_win95_rail",
                NavChrome.FRUTIGER_AERO to "shell_frutiger_aero_rail",
                NavChrome.PSP_XMB to "shell_psp_xmb_rail",
                NavChrome.MAC_AQUA to "shell_mac_aqua_rail",
            )
        assertEquals("Expected rail tags for all 21 NavChrome shells", 21, railTags.size)

        for (chrome in NavChrome.entries) {
            composeRule.runOnUiThread {
                activeChrome = chrome
            }
            composeRule.waitForIdle()

            val expectedLayout = LayoutPacks.ALL.first { it.navChrome == chrome }
            val state = requireNotNull(observedState) { "Expected ShellChromeState for $chrome" }
            assertEquals(
                "$chrome must resolve LpPackGeometry from LpLayoutModel",
                LpLayoutModel.geometryFor(expectedLayout.key),
                state.packGeometry,
            )

            // Every wide shell exposes the Chat tab with >= 48dp touch target.
            val chatBounds = composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}").getUnclippedBoundsInRoot()
            assertTrue(
                "$chrome wide Chat tab height ${chatBounds.height} must be >= 48.dp",
                chatBounds.height >= 47.5.dp,
            )

            // Every wide rail stays within [68dp, 148dp].
            val railTag = requireNotNull(railTags[chrome]) { "Missing rail tag for $chrome" }
            val railBounds = composeRule.onNodeWithTag(railTag).getUnclippedBoundsInRoot()
            assertTrue(
                "$chrome rail ($railTag) width ${railBounds.width} must be >= $SHELL_PACK_RAIL_MIN_WIDTH",
                railBounds.width >= SHELL_PACK_RAIL_MIN_WIDTH - 0.5.dp,
            )
            assertTrue(
                "$chrome rail ($railTag) width ${railBounds.width} must be <= $SHELL_ADAPTIVE_RAIL_MAX_WIDTH",
                railBounds.width <= SHELL_ADAPTIVE_RAIL_MAX_WIDTH + 0.5.dp,
            )
        }
    }

    @Test
    fun surfaceTreatedShells_renderCompactAndWideWithGlassEnabledAndDisabledFallback() {
        val cases = listOf(
            Triple(NavChrome.ORBITAL_HUD, "shell_orbital_dock", "shell_orbital_rail"),
            Triple(NavChrome.BOTTOM_DOCK, "shell_polished_dock", "shell_polished_rail"),
            Triple(NavChrome.PSP_XMB, "shell_psp_xmb_crossbar", "shell_psp_xmb_rail"),
            Triple(NavChrome.MAC_AQUA, "shell_mac_aqua_dock", "shell_mac_aqua_rail"),
            Triple(NavChrome.SKEUOMORPH, "shell_skeuomorph_dock", "shell_skeuomorph_rail"),
        )

        var activeChrome by mutableStateOf(cases.first().first)
        var isWide by mutableStateOf(false)
        var glassEnabled by mutableStateOf(true)
        var selected by mutableStateOf(NavDestination.CHAT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == activeChrome }
            val viewportWidth = if (isWide) 840.dp else 360.dp
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                CompositionLocalProvider(LocalGlassEffectsEnabled provides glassEnabled) {
                    Box(Modifier.size(width = viewportWidth, height = 800.dp)) {
                        LinkpointNavChromeShell(
                            navChrome = activeChrome,
                            state = makeState(
                                isWide = isWide,
                                selected = selected,
                                onSelect = { selected = it },
                            ),
                        ) {
                            Text("Surface-treated body")
                        }
                    }
                }
            }
        }

        for ((chrome, compactTag, wideTag) in cases) {
            for (effectsEnabled in listOf(true, false)) {
                composeRule.runOnUiThread {
                    activeChrome = chrome
                    glassEnabled = effectsEnabled
                    isWide = false
                    selected = NavDestination.CHAT
                }
                composeRule.waitForIdle()

                val _ = composeRule.onNodeWithTag(compactTag).assertExists()
                composeRule.onNodeWithTag(wideTag).assertDoesNotExist()
                val _ = composeRule.onNodeWithTag("nav_tab_${NavDestination.FRIENDS.testTagKey}").performClick()
                composeRule.waitForIdle()
                assertEquals("$chrome compact tab click (glass=$effectsEnabled)", NavDestination.FRIENDS, selected)

                composeRule.runOnUiThread {
                    isWide = true
                }
                composeRule.waitForIdle()

                val _ = composeRule.onNodeWithTag(wideTag).assertExists()
                val _ = composeRule.onNodeWithTag("nav_tab_${NavDestination.WORLD.testTagKey}").performClick()
                composeRule.waitForIdle()
                assertEquals("$chrome wide tab click (glass=$effectsEnabled)", NavDestination.WORLD, selected)
            }
        }
    }
}
