package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ThemedButtonStateSemanticsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun themedIconButtonExposesToggleableStateAndPreserves48DpTouchTarget() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var enabled by remember { mutableStateOf(false) }
                ThemedIconButton(
                    onClick = { enabled = !enabled },
                    checked = enabled,
                    playInteractionSound = false,
                    modifier = Modifier.testTag("test_icon_toggle"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Translate,
                        contentDescription = "Toggle outgoing reply translation",
                    )
                }
            }
        }

        val toggle = composeRule.onNodeWithTag("test_icon_toggle")
        val _ = toggle.assertWidthIsAtLeast(48.dp)
        val _ = toggle.assertHeightIsAtLeast(48.dp)
        val _ = toggle.assertIsOff()

        val _ = toggle.performClick()
        composeRule.waitForIdle()
        val _ = toggle.assertIsOn()
    }

    @Test
    fun themedIconButtonExposesStateDescriptionForNonBooleanFilterTrigger() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var activeFilter by remember { mutableStateOf<String?>(null) }
                ThemedIconButton(
                    onClick = { activeFilter = if (activeFilter == null) "Officers" else null },
                    stateDescription = activeFilter?.let { "Filtered by $it" } ?: "All roles",
                    activeContainer = activeFilter != null,
                    playInteractionSound = false,
                    modifier = Modifier.testTag("test_role_filter"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = "Filter members by role",
                    )
                }
            }
        }

        val filterButton = composeRule.onNodeWithTag("test_role_filter")
        val _ = filterButton.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "All roles"),
        )

        val _ = filterButton.performClick()
        composeRule.waitForIdle()
        val _ = filterButton.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Filtered by Officers"),
        )
    }

    @Test
    fun themedButtonExposesToggleSelectionRoleAndDisclosureStateSemantics() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var beaconActive by remember { mutableStateOf(false) }
                var selectedLang by remember { mutableStateOf("en") }
                var filtersExpanded by remember { mutableStateOf(false) }

                Column {
                    ThemedButton(
                        onClick = { beaconActive = !beaconActive },
                        variant = if (beaconActive) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
                        checked = beaconActive,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("test_beacon_btn"),
                    ) {
                        Text("Beacon")
                    }

                    Column(modifier = Modifier.selectableGroup().testTag("test_lang_group")) {
                        listOf("en", "es").forEach { code ->
                            val isSelected = selectedLang == code
                            ThemedButton(
                                onClick = { selectedLang = code },
                                variant = if (isSelected) ThemedButtonVariant.TONAL else ThemedButtonVariant.TEXT,
                                selected = isSelected,
                                semanticsRole = Role.RadioButton,
                                playInteractionSound = false,
                                modifier = Modifier.testTag("test_lang_$code"),
                            ) {
                                Text(code.uppercase())
                            }
                        }
                    }

                    ThemedButton(
                        onClick = { filtersExpanded = !filtersExpanded },
                        variant = if (filtersExpanded) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
                        stateDescription = if (filtersExpanded) "Expanded" else "Collapsed",
                        playInteractionSound = false,
                        modifier = Modifier.testTag("test_filters_btn"),
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = null)
                        Text("Filters")
                    }
                }
            }
        }

        val beacon = composeRule.onNodeWithTag("test_beacon_btn")
        val _ = beacon.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off),
        )
        val _ = beacon.performClick()
        composeRule.waitForIdle()
        val _ = beacon.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On),
        )

        val langGroup = composeRule.onNodeWithTag("test_lang_group")
        val _ = langGroup.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        val langEn = composeRule.onNodeWithTag("test_lang_en")
        val langEs = composeRule.onNodeWithTag("test_lang_es")
        val _ = langEn.assertIsSelected()
        val _ = langEn.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        val _ = langEs.assertIsNotSelected()
        val _ = langEs.performClick()
        composeRule.waitForIdle()
        val _ = langEn.assertIsNotSelected()
        val _ = langEs.assertIsSelected()

        val filters = composeRule.onNodeWithTag("test_filters_btn")
        val _ = filters.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"),
        )
        val _ = filters.performClick()
        composeRule.waitForIdle()
        val _ = filters.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"),
        )
    }

    @Test
    fun themedDropdownMenuItemExposesSelectedAndStateDescriptionSemantics() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var sortOrder by remember { mutableStateOf("distance") }
                Column {
                    ThemedDropdownMenuItem(
                        text = { Text("Distance") },
                        selected = sortOrder == "distance",
                        onClick = { sortOrder = "distance" },
                        playInteractionSound = false,
                        modifier = Modifier.testTag("test_dropdown_distance"),
                    )
                    ThemedDropdownMenuItem(
                        text = { Text("Name") },
                        selected = sortOrder == "name",
                        stateDescription = if (sortOrder == "name") "Active sort" else "Inactive sort",
                        onClick = { sortOrder = "name" },
                        playInteractionSound = false,
                        modifier = Modifier.testTag("test_dropdown_name"),
                    )
                    ThemedDropdownMenuItem(
                        text = { Text("Action") },
                        onClick = {},
                        playInteractionSound = false,
                        modifier = Modifier.testTag("test_dropdown_stateless"),
                    )
                }
            }
        }

        val distance = composeRule.onNodeWithTag("test_dropdown_distance")
        val name = composeRule.onNodeWithTag("test_dropdown_name")
        val stateless = composeRule.onNodeWithTag("test_dropdown_stateless")

        val _ = distance.assertHeightIsAtLeast(48.dp)
        val _ = distance.assertIsSelected()
        val _ = name.assertHeightIsAtLeast(48.dp)
        val _ = name.assertIsNotSelected()
        val _ = name.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Inactive sort"),
        )
        val _ = stateless.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val _ = stateless.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))

        val _ = name.performClick()
        composeRule.waitForIdle()

        val _ = distance.assertIsNotSelected()
        val _ = name.assertIsSelected()
        val _ = name.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Active sort"),
        )
    }

    @Test
    fun expandableSemanticsModifierAndThemedExpandableRowExposeLocalizedStateRoleAndOnClickLabel() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var rowExpanded by remember { mutableStateOf(false) }
                var surfaceExpanded by remember { mutableStateOf(false) }
                Column {
                    ThemedExpandableRow(
                        expanded = rowExpanded,
                        onClick = { rowExpanded = !rowExpanded },
                        role = Role.Button,
                        onClickLabel = if (rowExpanded) "Collapse pick" else "Expand pick",
                        contentDescription = "Coral Bay",
                        modifier = Modifier.testTag("test_expandable_row"),
                    ) {
                        Text("Coral Bay")
                    }

                    ThemedClickableSurface(
                        onClick = { surfaceExpanded = !surfaceExpanded },
                        playInteractionSound = false,
                        modifier = Modifier
                            .linkpointExpandableSemantics(
                                expanded = surfaceExpanded,
                                role = Role.DropdownList,
                                onClickLabel = if (surfaceExpanded) "Collapse landmarks" else "Expand landmarks",
                            )
                            .testTag("test_expandable_surface"),
                    ) {
                        Text("Safe Landmarks")
                    }
                }
            }
        }

        val row = composeRule.onNodeWithTag("test_expandable_row")
        val _ = row.assertHeightIsAtLeast(48.dp)
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        val _ = row.assert(
            SemanticsMatcher("OnClick label is Expand pick") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == "Expand pick"
            },
        )
        val _ = row.performClick()
        composeRule.waitForIdle()
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val _ = row.assert(
            SemanticsMatcher("OnClick label is Collapse pick") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == "Collapse pick"
            },
        )

        val surface = composeRule.onNodeWithTag("test_expandable_surface")
        val _ = surface.assertHeightIsAtLeast(48.dp)
        val _ = surface.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
        val _ = surface.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        val _ = surface.assert(
            SemanticsMatcher("OnClick label is Expand landmarks") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == "Expand landmarks"
            },
        )
        val _ = surface.performClick()
        composeRule.waitForIdle()
        val _ = surface.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val _ = surface.assert(
            SemanticsMatcher("OnClick label is Collapse landmarks") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == "Collapse landmarks"
            },
        )
    }
}
