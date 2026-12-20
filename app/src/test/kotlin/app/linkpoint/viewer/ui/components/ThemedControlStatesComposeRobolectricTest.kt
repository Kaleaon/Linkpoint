package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ChipColors
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.LinkMatch
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ResolvedLook
import app.linkpoint.viewer.theme.SliderThumbStyle
import app.linkpoint.viewer.theme.SliderTrackStyle
import app.linkpoint.viewer.ui.ChangeThumbnailActionRow
import app.linkpoint.viewer.ui.ReplaceAffectedRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests verifying error, disabled, and selected states
 * for [ThemedTextField], [SkinSlider], [ThemedDropdownMenuItem], and [Modifier.themedEnabledState]
 * across dark, light, high-contrast, sharp, beveled, and translucent themes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class ThemedControlStatesComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun themedTextFieldPopulatesErrorAndDisabledColorsAcrossThemeFamilies() {
        val themePairs = listOf(
            "neon_cyber" to "cyberpunk",
            "paper_day" to "editorial",
            "high_contrast" to "brutalist",
            "ocean_glass" to "liquid_glass",
        )
        var activePair by mutableStateOf(themePairs.first())
        var capturedLook by mutableStateOf<ResolvedLook?>(null)
        var capturedTokens by mutableStateOf<ThemedControlStateTokens?>(null)
        var capturedColors by mutableStateOf<TextFieldColors?>(null)

        composeRule.setContent {
            val (paletteKey, packKey) = activePair
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.byKey(packKey),
            ) {
                val look = LocalLinkpointLook.current
                val cs = MaterialTheme.colorScheme
                capturedLook = look
                capturedTokens = ThemedControlStateTokens.resolve(look, cs)
                capturedColors = resolveThemedTextFieldColors(look, cs)

                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    ThemedTextField(
                        value = "Bad input",
                        onValueChange = {},
                        label = { Text("Parcel Name") },
                        placeholder = { Text("Enter name") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        errorMessage = "Name is required",
                        modifier = Modifier.fillMaxWidth().testTag("error_string_field"),
                    )
                    ThemedTextField(
                        value = TextFieldValue("Read only"),
                        onValueChange = {},
                        enabled = false,
                        label = { Text("Region UUID") },
                        modifier = Modifier.fillMaxWidth().testTag("disabled_tfv_field"),
                    )
                }
            }
        }

        for (pair in themePairs) {
            activePair = pair
            composeRule.waitForIdle()

            val look = requireNotNull(capturedLook)
            val tokens = requireNotNull(capturedTokens)
            val colors = requireNotNull(capturedColors)
            val ctx = "${pair.first}/${pair.second}"

            assertEquals("$ctx errorContainerColor", look.inputContainer, colors.errorContainerColor)
            assertNotEquals("$ctx errorContainerColor must not be transparent", Color.Transparent, colors.errorContainerColor)
            assertEquals("$ctx errorTextColor", tokens.errorTextColor, colors.errorTextColor)
            assertEquals("$ctx errorPlaceholderColor", tokens.errorPlaceholderColor, colors.errorPlaceholderColor)
            assertEquals("$ctx errorLeadingIconColor", tokens.errorLeadingIconColor, colors.errorLeadingIconColor)
            assertEquals("$ctx errorTrailingIconColor", tokens.errorTrailingIconColor, colors.errorTrailingIconColor)
            assertEquals("$ctx errorSupportingTextColor", tokens.errorSupportingTextColor, colors.errorSupportingTextColor)
            assertEquals("$ctx errorCursorColor", tokens.errorCursorColor, colors.errorCursorColor)

            assertEquals("$ctx disabledContainerColor", tokens.disabledContainerColor, colors.disabledContainerColor)
            assertNotEquals("$ctx disabledContainerColor must not be transparent", Color.Transparent, colors.disabledContainerColor)
            assertEquals("$ctx disabledBorderColor", tokens.disabledBorderColor, colors.disabledIndicatorColor)
            assertEquals("$ctx disabledTextColor", tokens.disabledTextColor, colors.disabledTextColor)
            assertEquals("$ctx disabledPlaceholderColor", tokens.disabledPlaceholderColor, colors.disabledPlaceholderColor)
            assertEquals("$ctx disabledLabelColor", tokens.disabledLabelColor, colors.disabledLabelColor)
            assertEquals("$ctx disabledLeadingIconColor", tokens.disabledLeadingIconColor, colors.disabledLeadingIconColor)
            assertEquals("$ctx disabledTrailingIconColor", tokens.disabledTrailingIconColor, colors.disabledTrailingIconColor)
            assertEquals("$ctx disabledSupportingTextColor", tokens.disabledSupportingTextColor, colors.disabledSupportingTextColor)

            val _ = composeRule.onNodeWithText("Name is required").assertIsDisplayed()
            val errorNode = composeRule.onNodeWithTag("error_string_field").fetchSemanticsNode()
            assertEquals("Name is required", errorNode.config.getOrNull(SemanticsProperties.Error))
            val _ = composeRule.onNodeWithTag("disabled_tfv_field").assertIsNotEnabled()
        }
    }

    @Test
    fun skinSliderRendersEnabledAndDisabledAcrossAllThumbAndTrackStyles() {
        val coveredThumbStyles = mutableSetOf<SliderThumbStyle>()
        val coveredTrackStyles = mutableSetOf<SliderTrackStyle>()
        var activePackKey by mutableStateOf(LayoutPacks.ALL.first().key)
        var disabledChangeCount = 0

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.byKey("neon_cyber"),
                layout = LayoutPacks.byKey(activePackKey),
            ) {
                val look = LocalLinkpointLook.current
                coveredThumbStyles += look.controlProfile.sliderThumbStyle
                coveredTrackStyles += look.sliderTrackStyle

                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    SkinSlider(
                        value = 0.65f,
                        onValueChange = {},
                        enabled = true,
                        modifier = Modifier.fillMaxWidth().testTag("skin_slider_enabled"),
                    )
                    SkinSlider(
                        value = 0.35f,
                        onValueChange = { disabledChangeCount++ },
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().testTag("skin_slider_disabled"),
                    )
                }
            }
        }

        for (pack in LayoutPacks.ALL) {
            activePackKey = pack.key
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("skin_slider_enabled").assertIsDisplayed().assertIsEnabled()
            val _ = composeRule.onNodeWithTag("skin_slider_disabled").assertIsDisplayed().assertIsNotEnabled()
        }

        assertEquals(
            "All 18 SliderThumbStyle branches must be exercised across LayoutPacks.ALL",
            SliderThumbStyle.entries.toSet(),
            coveredThumbStyles,
        )
        assertEquals(
            "All 7 SliderTrackStyle branches must be exercised across LayoutPacks.ALL",
            SliderTrackStyle.entries.toSet(),
            coveredTrackStyles,
        )
        assertEquals("Disabled SkinSlider must never emit value changes", 0, disabledChangeCount)
    }

    @Test
    fun themedDropdownMenuItemAppliesSelectedColorsAndHonorsCallerOverrides() {
        val representativePacks = listOf("metro", "skeuomorph", "brutalist", "cyberpunk", "liquid_glass")
        var activePack by mutableStateOf(representativePacks.first())
        var capturedTokens by mutableStateOf<ThemedControlStateTokens?>(null)
        var capturedSelectedColors by mutableStateOf<MenuItemColors?>(null)
        var capturedUnselectedColors by mutableStateOf<MenuItemColors?>(null)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.byKey("neon_cyber"),
                layout = LayoutPacks.byKey(activePack),
            ) {
                val look = LocalLinkpointLook.current
                val cs = MaterialTheme.colorScheme
                capturedTokens = ThemedControlStateTokens.resolve(look, cs)
                capturedSelectedColors = resolveThemedDropdownMenuItemColors(look, cs, selected = true)
                capturedUnselectedColors = resolveThemedDropdownMenuItemColors(look, cs, selected = false)

                Box(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    ThemedDropdownMenu(
                        expanded = true,
                        onDismissRequest = {},
                        modifier = Modifier.testTag("state_dropdown_menu"),
                    ) {
                        ThemedDropdownMenuItem(
                            text = { Text("Selected Option") },
                            onClick = {},
                            selected = true,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("dropdown_item_selected"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text("Unselected Option") },
                            onClick = {},
                            selected = false,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("dropdown_item_unselected"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text("Disabled Option") },
                            onClick = {},
                            enabled = false,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("dropdown_item_disabled"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text("Custom Colors Option") },
                            onClick = {},
                            selected = true,
                            colors = MenuDefaults.itemColors(textColor = cs.secondary),
                            playInteractionSound = false,
                            modifier = Modifier.testTag("dropdown_item_custom_colors"),
                        )
                    }
                }
            }
        }

        for (packKey in representativePacks) {
            activePack = packKey
            composeRule.waitForIdle()

            val tokens = requireNotNull(capturedTokens)
            val selectedColors = requireNotNull(capturedSelectedColors)
            val unselectedColors = requireNotNull(capturedUnselectedColors)

            assertEquals(tokens.dropdownSelectedContentColor, selectedColors.textColor)
            assertEquals(tokens.dropdownSelectedIconColor, selectedColors.leadingIconColor)
            assertEquals(tokens.dropdownSelectedIconColor, selectedColors.trailingIconColor)
            assertEquals(tokens.dropdownSelectedDisabledContentColor, selectedColors.disabledTextColor)
            assertEquals(tokens.dropdownUnselectedContentColor, unselectedColors.textColor)
            assertEquals(tokens.dropdownDisabledContentColor, unselectedColors.disabledTextColor)

            val _ = composeRule.onNodeWithTag("dropdown_item_selected").assertIsDisplayed().assertIsSelected()
            val _ = composeRule.onNodeWithTag("dropdown_item_unselected").assertIsDisplayed().assertIsNotSelected()
            val _ = composeRule.onNodeWithTag("dropdown_item_disabled").assertIsDisplayed().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("dropdown_item_custom_colors").assertIsDisplayed().assertIsSelected()
        }
    }

    @Test
    fun themedEnabledStateModifierDimsOnlyWhenDisabledAndPreservesClickableBehavior() {
        val baseModifier = Modifier.padding(4.dp)
        assertSame(
            "Enabled modifier should be a no-op returning the original Modifier instance",
            baseModifier,
            baseModifier.themedEnabledState(enabled = true),
        )
        assertNotEquals(
            "Disabled modifier should attach an alpha dimming element",
            baseModifier,
            baseModifier.themedEnabledState(enabled = false),
        )

        var rowEnabled by mutableStateOf(true)
        var clickCount = 0

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.ALL.first(),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .themedEnabledState(rowEnabled)
                        .clickable(enabled = rowEnabled, role = Role.Button) { clickCount++ }
                        .testTag("custom_clickable_row"),
                ) {
                    Text("Custom Action Row", modifier = Modifier.padding(12.dp))
                }
            }
        }

        val _ = composeRule.onNodeWithTag("custom_clickable_row").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, clickCount)

        rowEnabled = false
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("custom_clickable_row").assertIsNotEnabled()
        val node = composeRule.onNodeWithTag("custom_clickable_row").fetchSemanticsNode()
        assertTrue(
            "Disabled custom row must preserve Role.Button semantics",
            node.config.getOrNull(SemanticsProperties.Role) == Role.Button,
        )
    }

    @Test
    fun themedButtonWiresDisabledStateTokensAcrossAllVariantsAndHonorsOverrides() {
        val themePairs = listOf(
            "neon_cyber" to "cyberpunk",
            "paper_day" to "editorial",
            "high_contrast" to "brutalist",
            "ocean_glass" to "liquid_glass",
        )
        var activePair by mutableStateOf(themePairs.first())
        var capturedTokens by mutableStateOf<ThemedControlStateTokens?>(null)
        var capturedPrimary by mutableStateOf<ButtonColors?>(null)
        var capturedTonal by mutableStateOf<ButtonColors?>(null)
        var capturedOutlined by mutableStateOf<ButtonColors?>(null)
        var capturedText by mutableStateOf<ButtonColors?>(null)
        var capturedOutlinedDisabledBorder by mutableStateOf<BorderStroke?>(null)
        var capturedRetroOutlinedBorder by mutableStateOf<BorderStroke?>(BorderStroke(1.dp, Color.Red))
        var disabledClicks = 0
        var enabledClicks = 0

        composeRule.setContent {
            val (paletteKey, packKey) = activePair
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.byKey(packKey),
            ) {
                val look = LocalLinkpointLook.current
                val cs = MaterialTheme.colorScheme
                val tokens = ThemedControlStateTokens.resolve(look, cs)
                capturedTokens = tokens
                capturedPrimary = resolveThemedButtonColors(ThemedButtonVariant.PRIMARY, look, cs, tokens)
                capturedTonal = resolveThemedButtonColors(ThemedButtonVariant.TONAL, look, cs, tokens)
                capturedOutlined = resolveThemedButtonColors(ThemedButtonVariant.OUTLINED, look, cs, tokens)
                capturedText = resolveThemedButtonColors(ThemedButtonVariant.TEXT, look, cs, tokens)
                capturedOutlinedDisabledBorder = resolveThemedOutlinedButtonBorder(
                    enabled = false,
                    isRetroBevel = false,
                    look = look,
                    stateTokens = tokens,
                )
                capturedRetroOutlinedBorder = resolveThemedOutlinedButtonBorder(
                    enabled = false,
                    isRetroBevel = true,
                    look = look,
                    stateTokens = tokens,
                )

                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    ThemedButton(
                        onClick = { enabledClicks++ },
                        variant = ThemedButtonVariant.PRIMARY,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("btn_primary_enabled"),
                    ) { Text("Primary") }
                    ThemedButton(
                        onClick = { disabledClicks++ },
                        variant = ThemedButtonVariant.PRIMARY,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("btn_primary_disabled"),
                    ) { Text("Primary Disabled") }
                    ThemedButton(
                        onClick = { disabledClicks++ },
                        variant = ThemedButtonVariant.TONAL,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("btn_tonal_disabled"),
                    ) { Text("Tonal Disabled") }
                    ThemedButton(
                        onClick = { disabledClicks++ },
                        variant = ThemedButtonVariant.OUTLINED,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("btn_outlined_disabled"),
                    ) { Text("Outlined Disabled") }
                    ThemedButton(
                        onClick = { disabledClicks++ },
                        variant = ThemedButtonVariant.TEXT,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("btn_text_disabled"),
                    ) { Text("Text Disabled") }
                    ThemedButton(
                        onClick = { enabledClicks++ },
                        variant = ThemedButtonVariant.OUTLINED,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.secondary),
                        border = BorderStroke(2.dp, cs.secondary),
                        playInteractionSound = false,
                        modifier = Modifier.testTag("btn_custom_override"),
                    ) { Text("Custom Override") }
                }
            }
        }

        for (pair in themePairs) {
            activePair = pair
            composeRule.waitForIdle()

            val tokens = requireNotNull(capturedTokens)
            val primary = requireNotNull(capturedPrimary)
            val tonal = requireNotNull(capturedTonal)
            val outlined = requireNotNull(capturedOutlined)
            val text = requireNotNull(capturedText)
            val ctx = "${pair.first}/${pair.second}"

            assertEquals("$ctx primary disabledContainer", tokens.buttonPrimaryDisabledContainerColor, primary.disabledContainerColor)
            assertEquals("$ctx primary disabledContent", tokens.buttonPrimaryDisabledContentColor, primary.disabledContentColor)
            assertEquals("$ctx tonal disabledContainer", tokens.buttonTonalDisabledContainerColor, tonal.disabledContainerColor)
            assertEquals("$ctx tonal disabledContent", tokens.buttonTonalDisabledContentColor, tonal.disabledContentColor)
            assertEquals("$ctx outlined disabledContainer", tokens.buttonOutlinedDisabledContainerColor, outlined.disabledContainerColor)
            assertEquals("$ctx outlined disabledContent", tokens.buttonOutlinedDisabledContentColor, outlined.disabledContentColor)
            assertEquals("$ctx text disabledContainer", tokens.buttonTextDisabledContainerColor, text.disabledContainerColor)
            assertEquals("$ctx text disabledContent", tokens.buttonTextDisabledContentColor, text.disabledContentColor)

            val outlinedBorderColor = (capturedOutlinedDisabledBorder?.brush as? SolidColor)?.value
            assertEquals("$ctx outlined disabledBorder", tokens.buttonOutlinedDisabledBorderColor, outlinedBorderColor)
            assertNull("$ctx retro bevel outlined border must remain null", capturedRetroOutlinedBorder)

            val _ = composeRule.onNodeWithTag("btn_primary_disabled").assertIsDisplayed().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("btn_tonal_disabled").assertIsDisplayed().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("btn_outlined_disabled").assertIsDisplayed().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("btn_text_disabled").assertIsDisplayed().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("btn_custom_override").assertIsDisplayed().assertIsEnabled()
        }

        val _ = composeRule.onNodeWithTag("btn_primary_enabled").performClick()
        val _ = composeRule.onNodeWithTag("btn_custom_override").performClick()
        composeRule.waitForIdle()
        assertEquals(2, enabledClicks)
        assertEquals(0, disabledClicks)
    }

    @Test
    fun themedChipWiresDisabledStateTokensForFilterAndAssistChips() {
        val themePairs = listOf(
            "neon_cyber" to "cyberpunk",
            "paper_day" to "editorial",
            "high_contrast" to "brutalist",
            "ocean_glass" to "liquid_glass",
        )
        var activePair by mutableStateOf(themePairs.first())
        var capturedTokens by mutableStateOf<ThemedControlStateTokens?>(null)
        var capturedInactiveFilter by mutableStateOf<SelectableChipColors?>(null)
        var capturedSelectedFilter by mutableStateOf<SelectableChipColors?>(null)
        var expectedInactiveFilter by mutableStateOf<SelectableChipColors?>(null)
        var expectedSelectedFilter by mutableStateOf<SelectableChipColors?>(null)
        var capturedInactiveFilterBorder by mutableStateOf<BorderStroke?>(null)
        var capturedSelectedFilterBorder by mutableStateOf<BorderStroke?>(null)
        var capturedAssist by mutableStateOf<ChipColors?>(null)
        var capturedAssistBorder by mutableStateOf<BorderStroke?>(null)
        var disabledClicks = 0

        composeRule.setContent {
            val (paletteKey, packKey) = activePair
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.byKey(packKey),
            ) {
                val look = LocalLinkpointLook.current
                val cs = MaterialTheme.colorScheme
                val tokens = ThemedControlStateTokens.resolve(look, cs)
                capturedTokens = tokens
                capturedInactiveFilter = resolveThemedFilterChipColors(false, look, cs, tokens)
                capturedSelectedFilter = resolveThemedFilterChipColors(true, look, cs, tokens)
                expectedInactiveFilter = FilterChipDefaults.filterChipColors(
                    containerColor = look.chipInactiveContainer,
                    labelColor = look.chipInactiveContent,
                    iconColor = look.chipInactiveContent,
                    disabledContainerColor = tokens.chipDisabledContainerColor,
                    disabledLabelColor = tokens.chipDisabledContentColor,
                    disabledLeadingIconColor = tokens.chipDisabledContentColor,
                    disabledTrailingIconColor = tokens.chipDisabledContentColor,
                    selectedContainerColor = look.chipActiveContainer,
                    disabledSelectedContainerColor = tokens.chipDisabledSelectedContainerColor,
                    selectedLabelColor = look.chipActiveContent,
                    selectedLeadingIconColor = look.chipActiveContent,
                )
                expectedSelectedFilter = FilterChipDefaults.filterChipColors(
                    containerColor = look.chipInactiveContainer,
                    labelColor = look.chipInactiveContent,
                    iconColor = look.chipInactiveContent,
                    disabledContainerColor = tokens.chipDisabledContainerColor,
                    disabledLabelColor = tokens.chipDisabledSelectedContentColor,
                    disabledLeadingIconColor = tokens.chipDisabledSelectedContentColor,
                    disabledTrailingIconColor = tokens.chipDisabledSelectedContentColor,
                    selectedContainerColor = look.chipActiveContainer,
                    disabledSelectedContainerColor = tokens.chipDisabledSelectedContainerColor,
                    selectedLabelColor = look.chipActiveContent,
                    selectedLeadingIconColor = look.chipActiveContent,
                )
                capturedInactiveFilterBorder = resolveThemedFilterChipBorder(false, false, look, cs, tokens)
                capturedSelectedFilterBorder = resolveThemedFilterChipBorder(false, true, look, cs, tokens)
                capturedAssist = resolveThemedAssistChipColors(look, cs, tokens)
                capturedAssistBorder = resolveThemedAssistChipBorder(false, look, cs, tokens)

                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    ThemedChip(
                        onClick = { disabledClicks++ },
                        label = { Text("Disabled Inactive Filter") },
                        selected = false,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("chip_filter_inactive_disabled"),
                    )
                    ThemedChip(
                        onClick = { disabledClicks++ },
                        label = { Text("Disabled Selected Filter") },
                        selected = true,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("chip_filter_selected_disabled"),
                    )
                    ThemedChip(
                        onClick = { disabledClicks++ },
                        label = { Text("Disabled Assist") },
                        selected = null,
                        enabled = false,
                        playInteractionSound = false,
                        modifier = Modifier.testTag("chip_assist_disabled"),
                    )
                }
            }
        }

        for (pair in themePairs) {
            activePair = pair
            composeRule.waitForIdle()

            val tokens = requireNotNull(capturedTokens)
            val inactiveFilter = requireNotNull(capturedInactiveFilter)
            val selectedFilter = requireNotNull(capturedSelectedFilter)
            val assist = requireNotNull(capturedAssist)
            val ctx = "${pair.first}/${pair.second}"

            assertEquals("$ctx inactive filter colors", expectedInactiveFilter, inactiveFilter)
            assertEquals("$ctx selected filter colors", expectedSelectedFilter, selectedFilter)

            assertEquals("$ctx assist disabledContainer", tokens.chipDisabledContainerColor, assist.disabledContainerColor)
            assertEquals("$ctx assist disabledLabel", tokens.chipDisabledContentColor, assist.disabledLabelColor)
            assertEquals("$ctx assist disabledLeadingIcon", tokens.chipDisabledContentColor, assist.disabledLeadingIconContentColor)

            val inactiveBorderColor = (capturedInactiveFilterBorder?.brush as? SolidColor)?.value
            val selectedBorderColor = (capturedSelectedFilterBorder?.brush as? SolidColor)?.value
            val assistBorderColor = (capturedAssistBorder?.brush as? SolidColor)?.value
            assertEquals("$ctx inactive filter disabledBorder", tokens.chipDisabledBorderColor, inactiveBorderColor)
            assertEquals("$ctx selected filter disabledSelectedBorder", tokens.chipDisabledSelectedBorderColor, selectedBorderColor)
            assertEquals("$ctx assist disabledBorder", tokens.chipDisabledBorderColor, assistBorderColor)

            val _ = composeRule.onNodeWithTag("chip_filter_inactive_disabled").assertIsDisplayed().assertIsNotEnabled().assertIsNotSelected()
            val _ = composeRule.onNodeWithTag("chip_filter_selected_disabled").assertIsDisplayed().assertIsNotEnabled().assertIsSelected()
            val _ = composeRule.onNodeWithTag("chip_assist_disabled").assertIsDisplayed().assertIsNotEnabled()
        }

        assertEquals(0, disabledClicks)
    }

    @Test
    fun resolveThemedClickableSurfaceColorsUsesSharedDisabledAlphaToken() {
        val enabledBorder = BorderStroke(1.dp, Color(0xFF336699))
        val disabledColors = resolveThemedClickableSurfaceColors(
            enabled = false,
            color = Color(0xFF222222),
            contentColor = Color(0xFFEEEEEE),
            border = enabledBorder,
        )
        val expectedAlpha = Color.White.copy(alpha = ThemedControlStateTokens.DISABLED_ALPHA).alpha
        assertEquals(expectedAlpha, disabledColors.containerColor.alpha, 0.0001f)
        assertEquals(expectedAlpha, disabledColors.contentColor.alpha, 0.0001f)
        val disabledBorderColor = (disabledColors.border?.brush as? SolidColor)?.value
        assertEquals(expectedAlpha, disabledBorderColor?.alpha ?: 0f, 0.0001f)
    }

    @Test
    fun themedTabAppliesFocusRingAndDisabledState() {
        val focusRequester = FocusRequester()
        var tabIsFocused by mutableStateOf(false)
        var enabledClicks = 0
        var disabledClicks = 0

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.byKey("neon_cyber"),
                layout = LayoutPacks.byKey("cyberpunk"),
            ) {
                val interactionSource = remember { MutableInteractionSource() }
                tabIsFocused = interactionSource.collectIsFocusedAsState().value
                ThemedTabRow(selectedTabIndex = 0) {
                    ThemedTab(
                        selected = true,
                        onClick = { enabledClicks++ },
                        text = { Text("Active Tab") },
                        interactionSource = interactionSource,
                        modifier = Modifier
                            .focusRequester(focusRequester)
                            .testTag("themed_tab_enabled"),
                    )
                    ThemedTab(
                        selected = false,
                        onClick = { disabledClicks++ },
                        enabled = false,
                        text = { Text("Disabled Tab") },
                        modifier = Modifier.testTag("themed_tab_disabled"),
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("themed_tab_enabled")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("themed_tab_disabled")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)

        composeRule.runOnIdle { focusRequester.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("themed_tab_enabled").assertIsFocused()
        assertTrue("ThemedTab shared MutableInteractionSource must observe keyboard focus", tabIsFocused)

        val _ = composeRule.onNodeWithTag("themed_tab_enabled").performClick()
        composeRule.waitForIdle()
        assertEquals(1, enabledClicks)
        assertEquals(0, disabledClicks)
    }

    @Test
    fun toolPanelBeveledCloseButtonAppliesFocusRingAndDisabledState() {
        var enabledCloses = 0
        var disabledCloses = 0

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.byKey("win95_classic"),
                layout = LayoutPacks.byKey("win95"),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    ToolPanelCloseButton(
                        onClose = { enabledCloses++ },
                        contentDescription = "Close Enabled",
                        closeStyle = PanelCloseStyle.BEVELED_SQUARE,
                        tint = MaterialTheme.colorScheme.onSurface,
                        iconSize = 13.dp,
                        closeTestTag = "beveled_close_enabled",
                        playInteractionSound = false,
                        closeEnabled = true,
                    )
                    ToolPanelCloseButton(
                        onClose = { disabledCloses++ },
                        contentDescription = "Close Disabled",
                        closeStyle = PanelCloseStyle.BEVELED_SQUARE,
                        tint = MaterialTheme.colorScheme.onSurface,
                        iconSize = 13.dp,
                        closeTestTag = "beveled_close_disabled",
                        playInteractionSound = false,
                        closeEnabled = false,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithContentDescription("Close Enabled")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .requestFocus()
            .assertIsFocused()
            .performClick()
        val _ = composeRule.onNodeWithContentDescription("Close Disabled")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        val disabledNode = composeRule.onNodeWithContentDescription("Close Disabled").fetchSemanticsNode()
        assertEquals(Role.Button, disabledNode.config.getOrNull(SemanticsProperties.Role))

        composeRule.waitForIdle()
        assertEquals(1, enabledCloses)
        assertEquals(0, disabledCloses)
    }

    @Test
    fun replaceAffectedRowAndChangeThumbnailActionRowPreserveSemanticsAndDisabledBehavior() {
        val enabledId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val disabledId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val parentId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val enabledMatch = LinkMatch(
            linkItem = InventoryItem(
                id = enabledId,
                parentId = parentId,
                name = "Jacket Link",
                assetType = 24,
                invType = 0,
                description = "",
                assetId = null,
            ),
            parentFolderId = parentId,
            parentFolderName = "Everyday Outfit",
            folderBreadcrumb = "My Outfits / Everyday Outfit",
            isInCurrentOutfit = false,
            isInLibrary = false,
            isInMyOutfits = true,
            preservesWearableLayerOrder = false,
        )
        val disabledMatch = enabledMatch.copy(
            linkItem = enabledMatch.linkItem.copy(id = disabledId),
            parentFolderName = "Current Outfit",
            folderBreadcrumb = "Current Outfit",
            isInCurrentOutfit = true,
        )

        var replaceEnabledClicks = 0
        var replaceDisabledClicks = 0
        var thumbEnabledClicks = 0
        var thumbDisabledClicks = 0

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.byKey("neon_cyber"),
                layout = LayoutPacks.byKey("cyberpunk"),
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    ReplaceAffectedRow(
                        match = enabledMatch,
                        checked = true,
                        enabled = true,
                        onToggle = { replaceEnabledClicks++ },
                    )
                    ReplaceAffectedRow(
                        match = disabledMatch,
                        checked = false,
                        enabled = false,
                        onToggle = { replaceDisabledClicks++ },
                    )
                    ChangeThumbnailActionRow(
                        icon = Icons.Filled.PhotoLibrary,
                        title = "Choose from Inventory",
                        subtitle = "Pick an existing texture",
                        enabled = true,
                        onClick = { thumbEnabledClicks++ },
                        modifier = Modifier.testTag("thumb_row_enabled"),
                    )
                    ChangeThumbnailActionRow(
                        icon = Icons.Filled.PhotoLibrary,
                        title = "Upload Image",
                        subtitle = "Requires connection",
                        enabled = false,
                        onClick = { thumbDisabledClicks++ },
                        modifier = Modifier.testTag("thumb_row_disabled"),
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("link_manager_replace_row_$enabledId")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        val _ = composeRule.onNodeWithTag("link_manager_replace_row_$disabledId")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        val replaceDisabledNode = composeRule.onNodeWithTag("link_manager_replace_row_$disabledId").fetchSemanticsNode()
        assertEquals(Role.Checkbox, replaceDisabledNode.config.getOrNull(SemanticsProperties.Role))

        val _ = composeRule.onNodeWithTag("thumb_row_enabled")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        val _ = composeRule.onNodeWithTag("thumb_row_disabled")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        val thumbDisabledNode = composeRule.onNodeWithTag("thumb_row_disabled").fetchSemanticsNode()
        assertEquals(Role.Button, thumbDisabledNode.config.getOrNull(SemanticsProperties.Role))

        composeRule.waitForIdle()
        assertEquals(1, replaceEnabledClicks)
        assertEquals(0, replaceDisabledClicks)
        assertEquals(1, thumbEnabledClicks)
        assertEquals(0, thumbDisabledClicks)
    }
}
