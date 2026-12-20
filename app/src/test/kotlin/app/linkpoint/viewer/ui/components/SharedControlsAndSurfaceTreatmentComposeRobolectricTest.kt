package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SharedControlsAndSurfaceTreatmentComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun chromeSurfacesRenderAcrossFrostedGlossBevelAndPipBoyPacks() {
        val packs = listOf(
            LayoutPacks.ORBITAL,
            LayoutPacks.PSP_XMB,
            LayoutPacks.MAC_AQUA,
            LayoutPacks.SKEUOMORPH,
            LayoutPacks.PIP_BOY,
            LayoutPacks.POLISHED,
        )
        var activePack by mutableStateOf(packs.first())
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ThemedHudSurface(
                        modifier = Modifier.testTag("hud_surface"),
                    ) {
                        Text("HUD Surface")
                    }
                    ThemedToolPanel(
                        title = "Inspector",
                        modifier = Modifier.testTag("tool_panel"),
                    ) {
                        Text("Tool Body")
                    }
                    ThemedDockedSheetSurface(
                        paneTitleText = "Docked Sheet",
                        modifier = Modifier.testTag("docked_sheet"),
                    ) {
                        Text("Sheet Body")
                    }
                    if (showDialog) {
                        ThemedDialog(
                            onDismissRequest = { showDialog = false },
                            title = "Surface Dialog",
                            modifier = Modifier.testTag("themed_dialog"),
                            content = { Text("Dialog Body") },
                        )
                    }
                }
            }
        }

        for (pack in packs) {
            activePack = pack
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("hud_surface").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("tool_panel").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("docked_sheet").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("themed_dialog").assertIsDisplayed()
        }
    }

    @Test
    fun themedTabRowAndThemedTabConsumeLookTokensAndPreserveTouchTargets() {
        val packs = listOf(
            LayoutPacks.SWISS,
            LayoutPacks.CYBERPUNK,
            LayoutPacks.LCARS,
            LayoutPacks.M3_EXPRESSIVE,
        )
        var activePack by mutableStateOf(packs.first())
        var selectedIndex by mutableIntStateOf(0)
        var observedTabFocusShape: Shape? = null
        var expectedNavIndicatorShape: Shape? = null

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                expectedNavIndicatorShape = LocalLinkpointLook.current.navIndicatorShape
                ThemedTabRow(
                    selectedTabIndex = selectedIndex,
                    modifier = Modifier.testTag("themed_tab_row"),
                ) {
                    listOf("Access", "Region", "Covenant").forEachIndexed { idx, label ->
                        ThemedTab(
                            selected = selectedIndex == idx,
                            onClick = { selectedIndex = idx },
                            modifier = Modifier.testTag("tab_$idx"),
                            text = {
                                if (idx == 0) {
                                    observedTabFocusShape = LocalFocusRingShape.current
                                }
                                Text(label)
                            },
                        )
                    }
                }
            }
        }

        for (pack in packs) {
            activePack = pack
            selectedIndex = 0
            composeRule.waitForIdle()

            assertEquals(
                "${pack.key} ThemedTab must provide navIndicatorShape to LocalFocusRingShape",
                expectedNavIndicatorShape,
                observedTabFocusShape,
            )

            val tab0Bounds = composeRule.onNodeWithTag("tab_0").getUnclippedBoundsInRoot()
            assertTrue("${pack.key} tab height must be >= 48dp", tab0Bounds.height >= 48.dp)

            val tab1 = composeRule.onNodeWithTag("tab_1")
            val _ = if (pack == LayoutPacks.CYBERPUNK) {
                tab1.performSemanticsAction(SemanticsActions.OnClick)
            } else {
                tab1.performClick()
            }
            composeRule.waitForIdle()
            assertEquals("Clicking tab 1 must update selectedIndex on ${pack.key}", 1, selectedIndex)
        }
    }

    @Test
    fun toggleRowsScaleVerticalPaddingAcrossDensityTiersAndUsePackTileShape() {
        var activePack by mutableStateOf(LayoutPacks.CYBERPUNK) // COMPACT (6.dp)
        var switchChecked by mutableStateOf(false)
        var checkboxChecked by mutableStateOf(false)
        var radioSelected by mutableStateOf(false)
        var observedRowFocusShape: Shape? = null
        var expectedTileShape: Shape? = null

        val longSummary = "Line 1\nLine 2\nLine 3"

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                expectedTileShape = LocalLinkpointLook.current.tileShape
                Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                    ThemedSwitchRow(
                        title = "Enable Haptics",
                        summary = longSummary,
                        checked = switchChecked,
                        onCheckedChange = { switchChecked = it },
                        titleAccessory = { observedRowFocusShape = LocalFocusRingShape.current },
                        modifier = Modifier.testTag("switch_row"),
                    )
                    ThemedCheckboxRow(
                        title = "Remember Grid",
                        summary = longSummary,
                        checked = checkboxChecked,
                        onCheckedChange = { checkboxChecked = it },
                        modifier = Modifier.testTag("checkbox_row"),
                    )
                    ThemedRadioRow(
                        title = "Filament Vulkan",
                        summary = longSummary,
                        selected = radioSelected,
                        onClick = { radioSelected = true },
                        modifier = Modifier.testTag("radio_row"),
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals("COMPACT row focus shape must match tileShape", expectedTileShape, observedRowFocusShape)
        val compactSwitchH = composeRule.onNodeWithTag("switch_row").getUnclippedBoundsInRoot().height
        val compactCheckH = composeRule.onNodeWithTag("checkbox_row").getUnclippedBoundsInRoot().height
        val compactRadioH = composeRule.onNodeWithTag("radio_row").getUnclippedBoundsInRoot().height
        assertTrue("COMPACT switch row >= 48dp", compactSwitchH >= 48.dp)
        assertTrue("COMPACT checkbox row >= 48dp", compactCheckH >= 48.dp)
        assertTrue("COMPACT radio row >= 48dp", compactRadioH >= 48.dp)

        // STANDARD (10.dp)
        activePack = LayoutPacks.TERMINAL
        composeRule.waitForIdle()
        assertEquals("STANDARD row focus shape must match tileShape", expectedTileShape, observedRowFocusShape)
        val standardSwitchH = composeRule.onNodeWithTag("switch_row").getUnclippedBoundsInRoot().height
        val standardCheckH = composeRule.onNodeWithTag("checkbox_row").getUnclippedBoundsInRoot().height
        val standardRadioH = composeRule.onNodeWithTag("radio_row").getUnclippedBoundsInRoot().height
        assertTrue("STANDARD switch row ($standardSwitchH) > COMPACT ($compactSwitchH)", standardSwitchH > compactSwitchH)
        assertTrue("STANDARD checkbox row ($standardCheckH) > COMPACT ($compactCheckH)", standardCheckH > compactCheckH)
        assertTrue("STANDARD radio row ($standardRadioH) > COMPACT ($compactRadioH)", standardRadioH > compactRadioH)

        // COMFORTABLE (14.dp)
        activePack = LayoutPacks.M3_EXPRESSIVE
        composeRule.waitForIdle()
        assertEquals("COMFORTABLE row focus shape must match tileShape", expectedTileShape, observedRowFocusShape)
        val comfortableSwitchH = composeRule.onNodeWithTag("switch_row").getUnclippedBoundsInRoot().height
        val comfortableCheckH = composeRule.onNodeWithTag("checkbox_row").getUnclippedBoundsInRoot().height
        val comfortableRadioH = composeRule.onNodeWithTag("radio_row").getUnclippedBoundsInRoot().height
        assertTrue("COMFORTABLE switch row ($comfortableSwitchH) > STANDARD ($standardSwitchH)", comfortableSwitchH > standardSwitchH)
        assertTrue("COMFORTABLE checkbox row ($comfortableCheckH) > STANDARD ($standardCheckH)", comfortableCheckH > standardCheckH)
        assertTrue("COMFORTABLE radio row ($comfortableRadioH) > STANDARD ($standardRadioH)", comfortableRadioH > standardRadioH)
    }

    @Test
    fun themedCheckboxTogglesAndPreserves48DpTouchTargetAcrossPacks() {
        val packs = listOf(
            LayoutPacks.SWISS,
            LayoutPacks.CYBERPUNK,
            LayoutPacks.SKEUOMORPH,
            LayoutPacks.LCARS,
        )
        var activePack by mutableStateOf(packs.first())
        var checked by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                ThemedCheckbox(
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = Modifier.testTag("standalone_checkbox"),
                )
            }
        }

        for (pack in packs) {
            activePack = pack
            checked = false
            composeRule.waitForIdle()

            val node = composeRule.onNodeWithTag("standalone_checkbox")
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("${pack.key} checkbox height >= 48dp", bounds.height >= 48.dp)
            assertTrue("${pack.key} checkbox width >= 48dp", bounds.width >= 48.dp)

            val _ = if (pack == LayoutPacks.CYBERPUNK) {
                node.performSemanticsAction(SemanticsActions.OnClick)
            } else {
                node.performClick()
            }
            composeRule.waitForIdle()
            assertTrue("${pack.key} checkbox should toggle to checked", checked)
        }
    }

    @Test
    fun themedSurfaceRendersAllRolesAndPreservesContrastAcrossAllPacks() {
        val samplePacks = listOf(
            LayoutPacks.STARGATE,
            LayoutPacks.CYBERPUNK,
            LayoutPacks.WIN95,
            LayoutPacks.FRUTIGER_AERO,
            LayoutPacks.LIQUID_GLASS,
            LayoutPacks.LCARS,
        )
        var activePack by mutableStateOf(samplePacks.first())

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    for (role in ThemedSurfaceRole.entries) {
                        ThemedSurface(
                            role = role,
                            modifier = Modifier.testTag("themed_surface_${role.name.lowercase()}"),
                        ) {
                            Text("Role ${role.name}")
                        }
                    }
                }
            }
        }

        for (pack in samplePacks) {
            activePack = pack
            composeRule.waitForIdle()
            for (role in ThemedSurfaceRole.entries) {
                val _ = composeRule.onNodeWithTag("themed_surface_${role.name.lowercase()}").assertIsDisplayed()
            }
        }

        // Verify pure-Kotlin style resolution & WCAG AA text contrast across all 21 layout packs.
        val palette = Palettes.ALL.first()
        for (pack in LayoutPacks.ALL) {
            val cs = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val look = LookResolver.resolve(pack, cs, extra)
            for (role in ThemedSurfaceRole.entries) {
                val style = resolveThemedSurfaceStyle(look, cs, role = role)
                val bg = when {
                    style.containerColor == Color.Transparent -> cs.surface
                    style.containerColor.alpha < 1f -> style.containerColor.compositeOver(cs.surface)
                    else -> style.containerColor
                }
                val ratio = ColorContrast.contrastRatio(style.contentColor, bg)
                assertTrue(
                    "${pack.key}/${role.name} content contrast ($ratio) must meet WCAG AA",
                    ratio >= ColorContrast.WCAG_AA_TEXT,
                )
            }
            val snackStyle = resolveLinkpointSnackbarStyle(look, cs)
            assertEquals("${pack.key} snackbar shape must match look.panelShape", look.panelShape, snackStyle.shape)
            assertTrue(
                "${pack.key} snackbar text contrast must meet WCAG AA",
                ColorContrast.contrastRatio(snackStyle.contentColor, snackStyle.containerColor) >= ColorContrast.WCAG_AA_TEXT,
            )
            assertTrue(
                "${pack.key} snackbar action contrast must meet WCAG AA",
                ColorContrast.contrastRatio(snackStyle.actionContentColor, snackStyle.containerColor) >= ColorContrast.WCAG_AA_TEXT,
            )
        }
    }

    @Test
    fun linkpointSnackbarHostRendersPackChromeAndEnforces48DpTouchTargets() {
        val packs = listOf(
            LayoutPacks.STARGATE,
            LayoutPacks.CYBERPUNK,
            LayoutPacks.WIN95,
            LayoutPacks.LIQUID_GLASS,
        )
        var activePack by mutableStateOf(packs.first())
        val hostState = SnackbarHostState()

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                LaunchedEffect(Unit) {
                    val _ = hostState.showSnackbar(
                        message = "Landmark saved",
                        actionLabel = "Undo",
                        withDismissAction = true,
                        duration = SnackbarDuration.Indefinite,
                    )
                }
                LinkpointSnackbarHost(hostState = hostState)
            }
        }

        for (pack in packs) {
            activePack = pack
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("linkpoint_snackbar_surface").assertIsDisplayed()
            val actionBounds = composeRule.onNodeWithTag("undo_snackbar_action").getUnclippedBoundsInRoot()
            val dismissBounds = composeRule.onNodeWithTag("undo_snackbar_dismiss").getUnclippedBoundsInRoot()
            assertTrue("${pack.key} snackbar action height >= 48dp", actionBounds.height >= 48.dp)
            assertTrue("${pack.key} snackbar action width >= 48dp", actionBounds.width >= 48.dp)
            assertTrue("${pack.key} snackbar dismiss height >= 48dp", dismissBounds.height >= 48.dp)
            assertTrue("${pack.key} snackbar dismiss width >= 48dp", dismissBounds.width >= 48.dp)
        }
    }
}
