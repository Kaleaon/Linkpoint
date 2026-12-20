package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ResolvedLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests verifying that [ThemedDropdownMenu] and
 * [ThemedExposedDropdownMenu] resolve and apply active layout-pack shape, surface, border,
 * and shadow tokens across sharp, beveled, framed, and translucent layout packs while
 * preserving `testTag`, dismiss behavior, and keyboard focus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ThemedDropdownMenuComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val representativePackKeys = listOf(
        "metro", // sharp FLAT (elevatedChrome = false)
        "skeuomorph", // BEVEL (elevatedChrome = true)
        "brutalist", // sharp framed BOX (elevatedChrome = false)
        "cyberpunk", // chamfered framed CHAMFER (elevatedChrome = false)
        "liquid_glass", // translucent FROSTED (elevatedChrome = true)
    )

    @Composable
    private fun WithPackTheme(packKey: String, content: @Composable () -> Unit) {
        LinkpointTheme(
            palette = Palettes.byKey("neon_cyber"),
            layout = LayoutPacks.byKey(packKey),
            content = content,
        )
    }

    @Test
    fun resolveThemedDropdownContainerStyleMatchesPackTokensAcrossPackFamilies() {
        var activePack by mutableStateOf(representativePackKeys.first())
        val capturedLooks = mutableMapOf<String, ResolvedLook>()
        val capturedStyles = mutableMapOf<String, ThemedDropdownContainerStyle>()

        composeRule.setContent {
            WithPackTheme(activePack) {
                val look = LocalLinkpointLook.current
                capturedLooks[activePack] = look
                capturedStyles[activePack] = resolveThemedDropdownContainerStyle(look)
            }
        }

        for (packKey in representativePackKeys) {
            activePack = packKey
            composeRule.waitForIdle()
            val look = requireNotNull(capturedLooks[packKey]) { "Missing look for $packKey" }
            val style = requireNotNull(capturedStyles[packKey]) { "Missing style for $packKey" }

            assertEquals("shape mismatch for $packKey", look.panelShape, style.shape)
            assertEquals("containerColor mismatch for $packKey", look.panelSurface, style.containerColor)
            assertEquals("border mismatch for $packKey", look.panelBorder, style.border)
            assertEquals("tonalElevation must be 0.dp for $packKey", 0.dp, style.tonalElevation)
            val expectedShadow = if (look.elevatedChrome) {
                if (look.cardElevation > 0.dp) look.cardElevation else 4.dp
            } else {
                0.dp
            }
            assertEquals("shadowElevation mismatch for $packKey", expectedShadow, style.shadowElevation)
        }

        // Sharp flat pack: 0dp shadow, no border, sharp RectangleShape.
        val metroStyle = requireNotNull(capturedStyles["metro"])
        assertEquals(RectangleShape, metroStyle.shape)
        assertNull(metroStyle.border)
        assertEquals(0.dp, metroStyle.shadowElevation)

        // Sharp framed pack: 0dp shadow, contrast-verified border, sharp RectangleShape.
        val brutalistStyle = requireNotNull(capturedStyles["brutalist"])
        assertEquals(RectangleShape, brutalistStyle.shape)
        assertNotNull(brutalistStyle.border)
        assertEquals(0.dp, brutalistStyle.shadowElevation)

        // Beveled pack: elevated chrome with non-zero shadow and border.
        val skeuomorphStyle = requireNotNull(capturedStyles["skeuomorph"])
        assertNotNull(skeuomorphStyle.border)
        assertTrue("Beveled pack should have non-zero shadow", skeuomorphStyle.shadowElevation > 0.dp)

        // Translucent frosted pack: elevated chrome with alpha < 1f panel surface and border.
        val glassStyle = requireNotNull(capturedStyles["liquid_glass"])
        assertNotNull(glassStyle.border)
        assertTrue("Translucent pack should have translucent panelSurface", glassStyle.containerColor.alpha < 1f)
        assertTrue("Translucent pack should have non-zero shadow", glassStyle.shadowElevation > 0.dp)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun themedDropdownMenuPreservesTestTagSelectionAndEscapeDismissAcrossPacks() {
        var activePack by mutableStateOf(representativePackKeys.first())
        var expanded by mutableStateOf(false)
        var selectedItem by mutableStateOf<String?>(null)
        var dismissCount = 0

        composeRule.setContent {
            androidx.compose.runtime.key(activePack) {
                WithPackTheme(activePack) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                        Box {
                            ThemedButton(
                                onClick = { expanded = true },
                                modifier = Modifier.testTag("dropdown_trigger"),
                                playInteractionSound = false,
                            ) {
                                Text("Open Menu")
                            }
                            ThemedDropdownMenu(
                                expanded = expanded,
                                onDismissRequest = {
                                    dismissCount++
                                    expanded = false
                                },
                                modifier = Modifier.testTag("themed_dropdown_container"),
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text("Sort by Distance") },
                                    onClick = {
                                        selectedItem = "distance"
                                        expanded = false
                                    },
                                    modifier = Modifier.testTag("menu_item_distance"),
                                    playInteractionSound = false,
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text("Sort by Name") },
                                    onClick = {
                                        selectedItem = "name"
                                        expanded = false
                                    },
                                    modifier = Modifier.testTag("menu_item_name"),
                                    playInteractionSound = false,
                                )
                            }
                        }
                    }
                }
            }
        }

        for (packKey in representativePackKeys) {
            activePack = packKey
            selectedItem = null
            expanded = false
            composeRule.waitForIdle()

            // Open menu and verify container testTag and items render.
            // Note: Robolectric's ShadowPath does not support Path.op() hit-testing for
            // CutCornerShape (Outline.Generic) used by cyberpunk, so invoke OnClick semantics
            // action on chamfered packs while exercising pointer performClick() on all others.
            val triggerNode = composeRule.onNodeWithTag("dropdown_trigger")
            val _ = if (packKey == "cyberpunk") {
                triggerNode.performSemanticsAction(SemanticsActions.OnClick)
            } else {
                triggerNode.performClick()
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("themed_dropdown_container").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("menu_item_distance").assertIsDisplayed()

            // Click item and verify callback and dismissal.
            val itemNode = composeRule.onNodeWithTag("menu_item_distance")
            val _ = if (packKey == "cyberpunk") {
                itemNode.performSemanticsAction(SemanticsActions.OnClick)
            } else {
                itemNode.performClick()
            }
            composeRule.waitForIdle()
            assertEquals("Expected item click for $packKey", "distance", selectedItem)
            assertFalse("Expected menu closed after click for $packKey", expanded)
        }

        // Verify keyboard focus and Escape key dismissal on an open menu.
        val beforeDismiss = dismissCount
        val _ = composeRule.onNodeWithTag("dropdown_trigger").performClick()
        composeRule.waitForIdle()
        val focusedItem = composeRule.onNodeWithTag("menu_item_name")
        val _ = focusedItem.requestFocus()
        composeRule.waitForIdle()
        val _ = focusedItem.assertIsFocused()
        val _ = focusedItem.performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertFalse("Expected Escape key to dismiss ThemedDropdownMenu", expanded)
        assertTrue("Expected onDismissRequest to be invoked on Escape", dismissCount > beforeDismiss)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun themedExposedDropdownMenuRendersAndSelectsAcrossPacks() {
        var activePack by mutableStateOf(representativePackKeys.first())
        var expanded by mutableStateOf(false)
        var selectedGrid by mutableStateOf("Second Life")

        composeRule.setContent {
            androidx.compose.runtime.key(activePack) {
                WithPackTheme(activePack) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                        ExposedDropdownMenuBox(
                            expanded = expanded,
                            onExpandedChange = { expanded = it },
                        ) {
                            ThemedTextField(
                                value = selectedGrid,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Grid") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth()
                                    .testTag("exposed_grid_trigger"),
                            )
                            ThemedExposedDropdownMenu(
                                expanded = expanded,
                                onDismissRequest = { expanded = false },
                                modifier = Modifier.testTag("exposed_grid_menu"),
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text("Second Life") },
                                    onClick = {
                                        selectedGrid = "Second Life"
                                        expanded = false
                                    },
                                    modifier = Modifier.testTag("exposed_opt_sl"),
                                    playInteractionSound = false,
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text("OSGrid") },
                                    onClick = {
                                        selectedGrid = "OSGrid"
                                        expanded = false
                                    },
                                    modifier = Modifier.testTag("exposed_opt_osgrid"),
                                    playInteractionSound = false,
                                )
                            }
                        }
                    }
                }
            }
        }

        for (packKey in representativePackKeys) {
            activePack = packKey
            selectedGrid = "Second Life"
            expanded = true
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("exposed_grid_menu").assertIsDisplayed()
            val optionNode = composeRule.onNodeWithTag("exposed_opt_osgrid")
            val _ = if (packKey == "cyberpunk") {
                optionNode.performSemanticsAction(SemanticsActions.OnClick)
            } else {
                optionNode.performClick()
            }
            composeRule.waitForIdle()

            assertEquals("Expected OSGrid selection for $packKey", "OSGrid", selectedGrid)
            assertFalse("Expected exposed menu closed for $packKey", expanded)
        }
    }

    @Test
    fun sharedOverflowAndSelectorMenusRenderThroughThemedDropdownMenu() {
        var overflowClicked = 0
        var selectorExpanded by mutableStateOf(false)
        var selectedRole by mutableStateOf("Everyone")

        composeRule.setContent {
            WithPackTheme("brutalist") {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ThemedOverflowActionMenu(
                        actions = listOf(
                            OverflowMenuAction(
                                label = "Inspect",
                                onClick = { overflowClicked++ },
                                testTag = "overflow_inspect_action",
                            ),
                        ),
                        triggerTestTag = "overflow_trigger",
                        menuTestTag = "overflow_menu_container",
                        playInteractionSound = false,
                    )
                    ThemedDropdownSelector(
                        label = "Role",
                        selectedValue = selectedRole,
                        expanded = selectorExpanded,
                        onExpandedChange = { selectorExpanded = it },
                        modifier = Modifier.testTag("selector_trigger"),
                    ) {
                        ThemedDropdownMenuItem(
                            text = { Text("Officers") },
                            onClick = {
                                selectedRole = "Officers"
                                selectorExpanded = false
                            },
                            modifier = Modifier.testTag("selector_opt_officers"),
                            playInteractionSound = false,
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("overflow_trigger").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("overflow_menu_container").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("overflow_inspect_action").performClick()
        composeRule.waitForIdle()
        assertEquals(1, overflowClicked)

        val _ = composeRule.onNodeWithTag("selector_trigger").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Officers").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("selector_opt_officers").performClick()
        composeRule.waitForIdle()
        assertEquals("Officers", selectedRole)
        assertFalse(selectorExpanded)
    }
}
