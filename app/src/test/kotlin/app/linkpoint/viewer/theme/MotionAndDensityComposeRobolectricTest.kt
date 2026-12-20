package app.linkpoint.viewer.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkinSlider
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedExposedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedTextField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class MotionAndDensityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun linkpointThemeProvidesLocalLinkpointMotionAndHonorsReduceMotionAndPowerSuspension() {
        var activePack by mutableStateOf(LayoutPacks.M3_EXPRESSIVE)
        var reduceMotion by mutableStateOf(false)
        var effectsState by mutableStateOf<UiEffectsState?>(null)
        var observedMotion: ResolvedMotionTokens? = null
        var observedDensity: ResolvedDensityTokens? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides reduceMotion) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = activePack,
                    uiEffectsState = effectsState,
                ) {
                    observedMotion = LocalLinkpointMotion.current
                    observedDensity = LocalLinkpointLook.current.densityTokens
                }
            }
        }

        composeRule.waitForIdle()
        // Material 3 (Comfortable, Standard)
        assertEquals(MotionProfile.STANDARD, observedMotion?.effectiveProfile)
        assertFalse(observedMotion?.isExpressiveActive ?: true)
        assertFalse(observedMotion?.isMotionCollapsed ?: true)
        assertEquals(DensityProfile.COMFORTABLE, observedDensity?.densityProfile)

        // Switch to Cyberpunk (Compact, Expressive)
        activePack = LayoutPacks.CYBERPUNK
        composeRule.waitForIdle()
        assertEquals(MotionProfile.EXPRESSIVE, observedMotion?.effectiveProfile)
        assertTrue(observedMotion?.isExpressiveActive ?: false)
        assertTrue(observedMotion?.isSpringSettle ?: false)
        assertEquals(DensityProfile.COMPACT, observedDensity?.densityProfile)

        // Enable in-app Reduce Motion: collapses motion to 0ms while keeping Compact density intact
        reduceMotion = true
        composeRule.waitForIdle()
        assertTrue(observedMotion?.isMotionCollapsed ?: false)
        assertEquals(0, observedMotion?.settleDurationMs)
        assertEquals(DensityProfile.COMPACT, observedDensity?.densityProfile)

        // Disable Reduce Motion, enable Battery Saver power suspension: also collapses motion to 0ms
        reduceMotion = false
        effectsState = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            appBatterySaver = true,
            motionProfile = MotionProfile.EXPRESSIVE,
        )
        composeRule.waitForIdle()
        assertTrue(observedMotion?.isMotionCollapsed ?: false)
        assertEquals(0, observedMotion?.settleDurationMs)
        assertEquals(DensityProfile.COMPACT, observedDensity?.densityProfile)
    }

    @Test
    fun themedControlsScalePaddingMonotonicallyPreserveOverridesAndKeep48DpFloor() {
        var activePack by mutableStateOf(LayoutPacks.CYBERPUNK) // COMPACT
        var largeType by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
                largeTypeEnabled = largeType,
            ) {
                Column {
                    ThemedButton(
                        onClick = {},
                        modifier = Modifier.testTag("default_btn"),
                    ) {
                        Spacer(Modifier.width(40.dp))
                        Text("Teleport")
                    }
                    ThemedButton(
                        onClick = {},
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("override_btn"),
                    ) {
                        Spacer(Modifier.width(60.dp))
                        Text("Teleport")
                    }
                    ThemedDropdownMenuItem(
                        text = { Text("Home") },
                        onClick = {},
                        modifier = Modifier.testTag("menu_item"),
                    )
                    ThemedClickableSurface(
                        onClick = {},
                        modifier = Modifier.testTag("clickable_surface"),
                    ) {
                        Text("Row")
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val compactBtnBounds = composeRule.onNodeWithTag("default_btn").getUnclippedBoundsInRoot()
        val compactOverrideBounds = composeRule.onNodeWithTag("override_btn").getUnclippedBoundsInRoot()
        val compactMenuBounds = composeRule.onNodeWithTag("menu_item").getUnclippedBoundsInRoot()
        val compactSurfaceBounds = composeRule.onNodeWithTag("clickable_surface").getUnclippedBoundsInRoot()

        assertTrue("Compact button height >= 48dp", compactBtnBounds.height >= 48.dp)
        assertTrue("Compact menu item height >= 48dp", compactMenuBounds.height >= 48.dp)
        assertTrue("Compact clickable surface height >= 48dp", compactSurfaceBounds.height >= 48.dp)
        assertTrue("Compact clickable surface width >= 48dp", compactSurfaceBounds.width >= 48.dp)

        // Switch to STANDARD pack
        activePack = LayoutPacks.TERMINAL
        composeRule.waitForIdle()
        val standardBtnBounds = composeRule.onNodeWithTag("default_btn").getUnclippedBoundsInRoot()
        val standardOverrideBounds = composeRule.onNodeWithTag("override_btn").getUnclippedBoundsInRoot()
        assertTrue(
            "Standard default button width (${standardBtnBounds.width}) should exceed compact (${compactBtnBounds.width})",
            standardBtnBounds.width > compactBtnBounds.width,
        )
        assertEquals(
            "Explicit contentPadding override should stay stable across density changes",
            compactOverrideBounds.width,
            standardOverrideBounds.width,
        )

        // Switch to COMFORTABLE pack + Large Type
        activePack = LayoutPacks.M3_EXPRESSIVE
        largeType = true
        composeRule.waitForIdle()
        val comfortableBtnBounds = composeRule.onNodeWithTag("default_btn").getUnclippedBoundsInRoot()
        val comfortableMenuBounds = composeRule.onNodeWithTag("menu_item").getUnclippedBoundsInRoot()
        assertTrue(
            "Comfortable default button width (${comfortableBtnBounds.width}) should exceed standard (${standardBtnBounds.width})",
            comfortableBtnBounds.width > standardBtnBounds.width,
        )
        assertTrue("Comfortable Large Type button height >= 48dp", comfortableBtnBounds.height >= 48.dp)
        assertTrue("Comfortable Large Type menu item height >= 48dp", comfortableMenuBounds.height >= 48.dp)
    }

    @Test
    fun safeListItemSegmentedBarAndChipsScaleMonotonicallyAcrossDensityTiers() {
        var activePack by mutableStateOf(
            LayoutPacks.DEFAULT.copy(key = "density_test_compact", densityProfile = DensityProfile.COMPACT),
        )
        val entries = listOf(
            SubViewEntry(id = "a", label = "All Nearby Residents Directory Overview", shortLabel = "All"),
            SubViewEntry(id = "b", label = "Active Regional Visitors Directory", shortLabel = "Near"),
        )

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                Column(modifier = Modifier.width(360.dp)) {
                    SafeListItem(
                        leadingContent = { Box(Modifier.size(20.dp).testTag("list_leading")) },
                        headlineContent = { Text("Headline", modifier = Modifier.testTag("list_headline")) },
                        modifier = Modifier.testTag("safe_list_default"),
                    )
                    SafeListItem(
                        leadingContent = { Box(Modifier.size(20.dp).testTag("list_override_leading")) },
                        headlineContent = { Text("Override", modifier = Modifier.testTag("list_override_headline")) },
                        horizontalPadding = 8.dp,
                        itemSpacing = 4.dp,
                        modifier = Modifier.testTag("safe_list_override"),
                    )
                    ThemedSegmentedSubViewBar(
                        entries = entries,
                        selectedId = "a",
                        onSelect = {},
                        scrollable = true,
                        badgeCountProvider = { 99 },
                    )
                    ThemedChip(
                        onClick = {},
                        selected = true,
                        label = { Text("Filter") },
                        modifier = Modifier.testTag("themed_filter_chip"),
                    )
                    ThemedChip(
                        onClick = {},
                        label = { Text("Assist") },
                        modifier = Modifier.testTag("themed_assist_chip"),
                    )
                    ThemedHudChip(
                        label = "HUD",
                        onClick = {},
                        selected = true,
                        modifier = Modifier.testTag("themed_hud_chip"),
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val compactListLead = composeRule.onNodeWithTag("list_leading").getUnclippedBoundsInRoot()
        val compactListHead = composeRule.onNodeWithTag("list_headline").getUnclippedBoundsInRoot()
        val compactOverrideLead = composeRule.onNodeWithTag("list_override_leading").getUnclippedBoundsInRoot()
        val compactSegA = composeRule.onNodeWithTag("subview_tab_a").getUnclippedBoundsInRoot()
        val compactSegB = composeRule.onNodeWithTag("subview_tab_b").getUnclippedBoundsInRoot()
        val compactFilterChip = composeRule.onNodeWithTag("themed_filter_chip").getUnclippedBoundsInRoot()
        val compactAssistChip = composeRule.onNodeWithTag("themed_assist_chip").getUnclippedBoundsInRoot()
        val compactHudChip = composeRule.onNodeWithTag("themed_hud_chip").getUnclippedBoundsInRoot()

        assertTrue("Compact SafeListItem height >= 48dp", composeRule.onNodeWithTag("safe_list_default").getUnclippedBoundsInRoot().height >= 48.dp)
        assertTrue("Compact segmented tab height >= 48dp", compactSegA.height >= 48.dp)
        assertTrue("Compact HudChip height >= 48dp", compactHudChip.height >= 48.dp)

        // Switch to STANDARD
        activePack = LayoutPacks.DEFAULT.copy(key = "density_test_standard", densityProfile = DensityProfile.STANDARD)
        composeRule.waitForIdle()
        val standardListLead = composeRule.onNodeWithTag("list_leading").getUnclippedBoundsInRoot()
        val standardListHead = composeRule.onNodeWithTag("list_headline").getUnclippedBoundsInRoot()
        val standardOverrideLead = composeRule.onNodeWithTag("list_override_leading").getUnclippedBoundsInRoot()
        val standardSegA = composeRule.onNodeWithTag("subview_tab_a").getUnclippedBoundsInRoot()
        val standardSegB = composeRule.onNodeWithTag("subview_tab_b").getUnclippedBoundsInRoot()
        val standardFilterChip = composeRule.onNodeWithTag("themed_filter_chip").getUnclippedBoundsInRoot()
        val standardAssistChip = composeRule.onNodeWithTag("themed_assist_chip").getUnclippedBoundsInRoot()
        val standardHudChip = composeRule.onNodeWithTag("themed_hud_chip").getUnclippedBoundsInRoot()

        assertTrue("Standard SafeListItem horizontal padding > compact", standardListLead.left > compactListLead.left)
        assertTrue(
            "Standard SafeListItem item spacing > compact",
            (standardListHead.left - standardListLead.right) > (compactListHead.left - compactListLead.right),
        )
        assertEquals("SafeListItem caller override horizontalPadding preserved", compactOverrideLead.left, standardOverrideLead.left)
        assertTrue(
            "Standard segmented tab width (${standardSegA.width}) > compact (${compactSegA.width})",
            standardSegA.width > compactSegA.width,
        )
        assertTrue(
            "Standard segmented tab spacing (${standardSegB.left - standardSegA.right}) > compact (${compactSegB.left - compactSegA.right})",
            (standardSegB.left - standardSegA.right) > (compactSegB.left - compactSegA.right),
        )
        assertTrue(
            "Standard segmented outer padding (${standardSegA.left}) > compact (${compactSegA.left})",
            standardSegA.left > compactSegA.left,
        )
        assertTrue("Standard FilterChip width > compact", standardFilterChip.width > compactFilterChip.width)
        assertTrue("Standard AssistChip width > compact", standardAssistChip.width > compactAssistChip.width)
        assertTrue("Standard HudChip width > compact", standardHudChip.width > compactHudChip.width)

        // Switch to COMFORTABLE
        activePack = LayoutPacks.DEFAULT.copy(key = "density_test_comfortable", densityProfile = DensityProfile.COMFORTABLE)
        composeRule.waitForIdle()
        val comfortableListLead = composeRule.onNodeWithTag("list_leading").getUnclippedBoundsInRoot()
        val comfortableListHead = composeRule.onNodeWithTag("list_headline").getUnclippedBoundsInRoot()
        val comfortableSegA = composeRule.onNodeWithTag("subview_tab_a").getUnclippedBoundsInRoot()
        val comfortableSegB = composeRule.onNodeWithTag("subview_tab_b").getUnclippedBoundsInRoot()
        val comfortableFilterChip = composeRule.onNodeWithTag("themed_filter_chip").getUnclippedBoundsInRoot()
        val comfortableAssistChip = composeRule.onNodeWithTag("themed_assist_chip").getUnclippedBoundsInRoot()
        val comfortableHudChip = composeRule.onNodeWithTag("themed_hud_chip").getUnclippedBoundsInRoot()

        assertTrue("Comfortable SafeListItem horizontal padding > standard", comfortableListLead.left > standardListLead.left)
        assertTrue(
            "Comfortable SafeListItem item spacing > standard",
            (comfortableListHead.left - comfortableListLead.right) > (standardListHead.left - standardListLead.right),
        )
        assertTrue("Comfortable segmented tab width > standard", comfortableSegA.width > standardSegA.width)
        assertTrue(
            "Comfortable segmented tab spacing > standard",
            (comfortableSegB.left - comfortableSegA.right) > (standardSegB.left - standardSegA.right),
        )
        assertTrue("Comfortable segmented outer padding > standard", comfortableSegA.left > standardSegA.left)
        assertTrue("Comfortable FilterChip width > standard", comfortableFilterChip.width > standardFilterChip.width)
        assertTrue("Comfortable AssistChip width > standard", comfortableAssistChip.width > standardAssistChip.width)
        assertTrue("Comfortable HudChip width > standard", comfortableHudChip.width > standardHudChip.width)
    }

    @Test
    fun themedIconButtonPairsActiveSecondaryContainerWithOnSecondaryContainerAndRespectsOverrides() {
        var expectedOnSecondary = Color.Unspecified
        var observedActiveDefaultColor = Color.Unspecified
        var observedToggleActiveColor = Color.Unspecified
        var observedCustomColor = Color.Unspecified
        val customTint = Color(0xFF12AB34)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.M3_EXPRESSIVE,
            ) {
                expectedOnSecondary = MaterialTheme.colorScheme.onSecondaryContainer
                Column {
                    ThemedIconButton(
                        onClick = {},
                        activeContainer = true,
                        modifier = Modifier.testTag("icon_btn_active_default"),
                    ) {
                        observedActiveDefaultColor = LocalContentColor.current
                        Text("A")
                    }
                    ThemedIconButton(
                        onClick = {},
                        checked = true,
                        modifier = Modifier.testTag("icon_btn_toggle_active"),
                    ) {
                        observedToggleActiveColor = LocalContentColor.current
                        Text("B")
                    }
                    ThemedIconButton(
                        onClick = {},
                        activeContainer = true,
                        colors = IconButtonDefaults.iconButtonColors(contentColor = customTint),
                        modifier = Modifier.testTag("icon_btn_active_custom"),
                    ) {
                        observedCustomColor = LocalContentColor.current
                        Text("C")
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(
            "Active ThemedIconButton must pair secondaryContainer with onSecondaryContainer",
            expectedOnSecondary,
            observedActiveDefaultColor,
        )
        assertEquals(
            "Checked ThemedIconButton must pair secondaryContainer with onSecondaryContainer",
            expectedOnSecondary,
            observedToggleActiveColor,
        )
        assertEquals(
            "Explicit custom contentColor on active ThemedIconButton must be preserved",
            customTint,
            observedCustomColor,
        )
    }

    @Test
    fun disabledSharedPrimitivesDimContentAndRenderAcrossRetroSkins() {
        var enabledSurfaceContentColor = Color.Unspecified
        var disabledSurfaceContentColor = Color.Unspecified
        var activePack by mutableStateOf(LayoutPacks.M3_EXPRESSIVE)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                Column {
                    ThemedClickableSurface(
                        onClick = {},
                        enabled = true,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.testTag("surface_enabled"),
                    ) {
                        enabledSurfaceContentColor = LocalContentColor.current
                        Text("Enabled")
                    }
                    ThemedClickableSurface(
                        onClick = {},
                        enabled = false,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.testTag("surface_disabled"),
                    ) {
                        disabledSurfaceContentColor = LocalContentColor.current
                        Text("Disabled")
                    }
                    ThemedButton(
                        onClick = {},
                        enabled = false,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.testTag("outlined_disabled"),
                    ) {
                        Text("Outlined")
                    }
                    ThemedChip(
                        onClick = {},
                        selected = true,
                        enabled = false,
                        label = { Text("Disabled Filter") },
                        modifier = Modifier.testTag("chip_disabled_selected"),
                    )
                    ThemedHudChip(
                        label = "Disabled Active HUD",
                        onClick = {},
                        selected = true,
                        enabled = false,
                        modifier = Modifier.testTag("hud_chip_disabled_active"),
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertTrue(
            "Disabled ThemedClickableSurface content alpha (${disabledSurfaceContentColor.alpha}) must be < enabled (${enabledSurfaceContentColor.alpha})",
            disabledSurfaceContentColor.alpha < enabledSurfaceContentColor.alpha,
        )

        // Verify retro skins with custom surface modifiers compose cleanly in disabled-active state
        for (retroPack in listOf(LayoutPacks.WIN95, LayoutPacks.LIQUID_GLASS, LayoutPacks.FRUTIGER_AERO, LayoutPacks.MAC_AQUA)) {
            activePack = retroPack
            composeRule.waitForIdle()
            assertTrue(
                "${retroPack.key} disabled-active HudChip height >= 48dp",
                composeRule.onNodeWithTag("hud_chip_disabled_active").getUnclippedBoundsInRoot().height >= 48.dp,
            )
        }
    }

    @Test
    fun chamferedCornerShapeScalesProportionallyAcrossDensitiesAndClampsAtQuarterSize() {
        val shape = ChamferedCornerShape(8.dp)
        val size = Size(200f, 200f)

        fun chamferCutPxAt(densityValue: Float, boxSize: Size = size): Float {
            val outline = shape.createOutline(boxSize, LayoutDirection.Ltr, Density(densityValue))
            assertTrue("ChamferedCornerShape must return Outline.Generic", outline is Outline.Generic)
            val androidPath = (outline as Outline.Generic).path.asAndroidPath()
            // Sample the top edge y=0f via approximate(0.1f) -> [fraction, x, y, ...]
            val pts = androidPath.approximate(0.1f)
            // First point is moveTo(cutPx, 0f)
            return pts[1]
        }

        val mdpiCut = chamferCutPxAt(1.0f)
        val xhdpiCut = chamferCutPxAt(2.0f)
        val xxxhdpiCut = chamferCutPxAt(4.0f)

        assertEquals("mdpi (1.0x) 8.dp chamfer must be 8px", 8f, mdpiCut, 0.05f)
        assertEquals("xhdpi (2.0x) 8.dp chamfer must be 16px", 16f, xhdpiCut, 0.05f)
        assertEquals("xxxhdpi (4.0x) 8.dp chamfer must be 32px", 32f, xxxhdpiCut, 0.05f)

        // Small box clamps cutPx to 25% of min(width, height) = 10px
        val clampedCut = chamferCutPxAt(4.0f, Size(40f, 80f))
        assertEquals("Small box chamfer must clamp to 25% of min dimension", 10f, clampedCut, 0.05f)
    }

    @Test
    fun linkpointThemeHonorsReducedMotionProfilePackDirectly() {
        val reducedPack = LayoutPacks.DEFAULT.copy(
            key = "reduced_motion_pack_test",
            motionProfile = MotionProfile.REDUCED,
        )
        var observedMotion: ResolvedMotionTokens? = null

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = reducedPack,
            ) {
                observedMotion = LocalLinkpointMotion.current
            }
        }

        composeRule.waitForIdle()
        assertEquals(MotionProfile.REDUCED, observedMotion?.requestedProfile)
        assertEquals(MotionProfile.REDUCED, observedMotion?.effectiveProfile)
        assertTrue(observedMotion?.isMotionCollapsed ?: false)
        assertEquals(0, observedMotion?.settleDurationMs)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun sharedControlChromeRendersCleanlyAcrossBevelShapedLcarsCrtAndGlassPacks() {
        var activePack by mutableStateOf(LayoutPacks.LCARS)
        var glassEnabled by mutableStateOf(true)
        var sliderValue by mutableStateOf(0.5f)

        composeRule.setContent {
            CompositionLocalProvider(LocalGlassEffectsEnabled provides glassEnabled) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = activePack,
                ) {
                    Column {
                        ThemedCard(modifier = Modifier.testTag("parity_card")) {
                            Text("Card Content")
                        }
                        ThemedIconButton(
                            onClick = {},
                            checked = true,
                            modifier = Modifier.testTag("parity_icon_btn"),
                        ) {
                            Text("X")
                        }
                        SkinSlider(
                            value = sliderValue,
                            onValueChange = { sliderValue = it },
                            enabled = true,
                            modifier = Modifier.testTag("parity_slider_enabled"),
                        )
                        SkinSlider(
                            value = sliderValue,
                            onValueChange = { sliderValue = it },
                            enabled = false,
                            modifier = Modifier.testTag("parity_slider_disabled"),
                        )
                        Box {
                            ThemedDropdownMenu(
                                expanded = true,
                                onDismissRequest = {},
                                modifier = Modifier.testTag("parity_dropdown"),
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text("Item 1") },
                                    onClick = {},
                                    modifier = Modifier.testTag("parity_dropdown_item"),
                                )
                            }
                        }
                        ExposedDropdownMenuBox(
                            expanded = false,
                            onExpandedChange = {},
                        ) {
                            ThemedTextField(
                                value = "Grid",
                                onValueChange = {},
                                readOnly = true,
                            )
                            ThemedExposedDropdownMenu(
                                expanded = false,
                                onDismissRequest = {},
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text("SL") },
                                    onClick = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        val parityPacks = listOf(
            LayoutPacks.LCARS,
            LayoutPacks.PIP_BOY,
            LayoutPacks.WIN95,
            LayoutPacks.WINAMP,
            LayoutPacks.STARGATE,
            LayoutPacks.CYBERPUNK,
            LayoutPacks.RULE_RAIL,
            LayoutPacks.PRESS,
            LayoutPacks.FRUTIGER_AERO,
            LayoutPacks.LIQUID_GLASS,
        )
        for (pack in parityPacks) {
            for (glass in listOf(true, false)) {
                activePack = pack
                glassEnabled = glass
                composeRule.waitForIdle()

                val _ = composeRule.onNodeWithTag("parity_card").assertIsDisplayed()
                val iconBounds = composeRule.onNodeWithTag("parity_icon_btn").getUnclippedBoundsInRoot()
                assertTrue("${pack.key} icon button width >= 48dp", iconBounds.width >= 48.dp)
                assertTrue("${pack.key} icon button height >= 48dp", iconBounds.height >= 48.dp)
                val _ = composeRule.onNodeWithTag("parity_slider_enabled").assertIsDisplayed()
                val _ = composeRule.onNodeWithTag("parity_slider_disabled").assertIsDisplayed()
                val _ = composeRule.onNodeWithTag("parity_dropdown").assertIsDisplayed()
                val itemBounds = composeRule.onNodeWithTag("parity_dropdown_item").getUnclippedBoundsInRoot()
                assertTrue("${pack.key} dropdown item height >= 48dp", itemBounds.height >= 48.dp)
            }
        }
    }

    @Test
    fun densityTokensScaleLayoutSpacingMonotonicallyWhilePreservingTouchTargetFloor() {
        val compact = LookResolver.densityTokensFor(DensityProfile.COMPACT)
        val standard = LookResolver.densityTokensFor(DensityProfile.STANDARD)
        val comfortable = LookResolver.densityTokensFor(DensityProfile.COMFORTABLE)

        assertTrue(
            "screenPadding must scale strictly: ${compact.screenPadding} < ${standard.screenPadding} < ${comfortable.screenPadding}",
            compact.screenPadding < standard.screenPadding && standard.screenPadding < comfortable.screenPadding,
        )
        assertTrue(
            "cardPadding must scale strictly: ${compact.cardPadding} < ${standard.cardPadding} < ${comfortable.cardPadding}",
            compact.cardPadding < standard.cardPadding && standard.cardPadding < comfortable.cardPadding,
        )
        assertTrue(
            "sectionSpacing must scale strictly: ${compact.sectionSpacing} < ${standard.sectionSpacing} < ${comfortable.sectionSpacing}",
            compact.sectionSpacing < standard.sectionSpacing && standard.sectionSpacing < comfortable.sectionSpacing,
        )

        for (tokens in listOf(compact, standard, comfortable)) {
            assertEquals(PaddingValues(tokens.screenPadding), tokens.screenContentPadding)
            assertEquals(PaddingValues(tokens.cardPadding), tokens.cardContentPadding)
            assertEquals(48.dp, tokens.minTouchTarget)
        }
    }

    @Test
    fun sharedContainersApplyDensityAwareDefaultsHonorOverridesAndKeep48DpFloor() {
        var activePack by mutableStateOf(
            LayoutPacks.DEFAULT.copy(key = "container_density_compact", densityProfile = DensityProfile.COMPACT),
        )

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                Column(modifier = Modifier.width(360.dp)) {
                    ResponsiveScreenContainer(
                        fillMaxHeight = false,
                        modifier = Modifier.testTag("rsc_default"),
                    ) {
                        Box(Modifier.size(20.dp).testTag("rsc_default_child"))
                    }
                    ResponsiveScreenContainer(
                        fillMaxHeight = false,
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.testTag("rsc_override"),
                    ) {
                        Box(Modifier.size(20.dp).testTag("rsc_override_child"))
                    }
                    ResponsiveLazyColumn(
                        modifier = Modifier.fillMaxWidth().height(120.dp).testTag("rlc_default"),
                    ) {
                        item(key = "a") {
                            Box(Modifier.fillMaxWidth().height(20.dp).testTag("rlc_default_item_0"))
                        }
                        item(key = "b") {
                            Box(Modifier.fillMaxWidth().height(20.dp).testTag("rlc_default_item_1"))
                        }
                    }
                    ResponsiveLazyColumn(
                        modifier = Modifier.fillMaxWidth().height(80.dp).testTag("rlc_override"),
                        contentPadding = PaddingValues(0.dp),
                        verticalArrangement = Arrangement.Top,
                    ) {
                        item(key = "a") {
                            Box(Modifier.fillMaxWidth().height(20.dp).testTag("rlc_override_item_0"))
                        }
                        item(key = "b") {
                            Box(Modifier.fillMaxWidth().height(20.dp).testTag("rlc_override_item_1"))
                        }
                    }
                    ThemedCard(modifier = Modifier.fillMaxWidth().testTag("card_default")) {
                        Box(Modifier.size(20.dp).testTag("card_default_child"))
                    }
                    ThemedCard(
                        modifier = Modifier.fillMaxWidth().testTag("card_override"),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Box(Modifier.size(20.dp).testTag("card_override_child"))
                    }
                    ThemedCard(
                        onClick = {},
                        modifier = Modifier.fillMaxWidth().testTag("card_clickable"),
                    ) {
                        Text("Action")
                    }
                }
            }
        }

        data class ContainerMetrics(
            val rscInset: Float,
            val rscOverrideInset: Float,
            val rlcInset: Float,
            val rlcGap: Float,
            val rlcOverrideInset: Float,
            val rlcOverrideGap: Float,
            val cardTopInset: Float,
            val cardOverrideTopInset: Float,
            val clickableCardHeight: Float,
        )

        fun capture(): ContainerMetrics {
            composeRule.waitForIdle()
            val rscRoot = composeRule.onNodeWithTag("rsc_default").getUnclippedBoundsInRoot()
            val rscChild = composeRule.onNodeWithTag("rsc_default_child").getUnclippedBoundsInRoot()
            val rscOvRoot = composeRule.onNodeWithTag("rsc_override").getUnclippedBoundsInRoot()
            val rscOvChild = composeRule.onNodeWithTag("rsc_override_child").getUnclippedBoundsInRoot()
            val rlcRoot = composeRule.onNodeWithTag("rlc_default").getUnclippedBoundsInRoot()
            val rlc0 = composeRule.onNodeWithTag("rlc_default_item_0").getUnclippedBoundsInRoot()
            val rlc1 = composeRule.onNodeWithTag("rlc_default_item_1").getUnclippedBoundsInRoot()
            val rlcOvRoot = composeRule.onNodeWithTag("rlc_override").getUnclippedBoundsInRoot()
            val rlcOv0 = composeRule.onNodeWithTag("rlc_override_item_0").getUnclippedBoundsInRoot()
            val rlcOv1 = composeRule.onNodeWithTag("rlc_override_item_1").getUnclippedBoundsInRoot()
            val cardRoot = composeRule.onNodeWithTag("card_default").getUnclippedBoundsInRoot()
            val cardChild = composeRule.onNodeWithTag("card_default_child").getUnclippedBoundsInRoot()
            val cardOvRoot = composeRule.onNodeWithTag("card_override").getUnclippedBoundsInRoot()
            val cardOvChild = composeRule.onNodeWithTag("card_override_child").getUnclippedBoundsInRoot()
            val clickableCard = composeRule.onNodeWithTag("card_clickable").getUnclippedBoundsInRoot()
            return ContainerMetrics(
                rscInset = (rscChild.left - rscRoot.left).value,
                rscOverrideInset = (rscOvChild.left - rscOvRoot.left).value,
                rlcInset = (rlc0.left - rlcRoot.left).value,
                rlcGap = (rlc1.top - rlc0.bottom).value,
                rlcOverrideInset = (rlcOv0.left - rlcOvRoot.left).value,
                rlcOverrideGap = (rlcOv1.top - rlcOv0.bottom).value,
                cardTopInset = (cardChild.top - cardRoot.top).value,
                cardOverrideTopInset = (cardOvChild.top - cardOvRoot.top).value,
                clickableCardHeight = clickableCard.height.value,
            )
        }

        val compact = capture()
        assertTrue("Compact clickable ThemedCard height >= 48dp", compact.clickableCardHeight >= 48f)

        activePack = LayoutPacks.DEFAULT.copy(key = "container_density_standard", densityProfile = DensityProfile.STANDARD)
        val standard = capture()

        activePack = LayoutPacks.DEFAULT.copy(key = "container_density_comfortable", densityProfile = DensityProfile.COMFORTABLE)
        val comfortable = capture()

        assertTrue("ResponsiveScreenContainer default padding scales: ${compact.rscInset} < ${standard.rscInset} < ${comfortable.rscInset}", compact.rscInset < standard.rscInset && standard.rscInset < comfortable.rscInset)
        assertEquals("ResponsiveScreenContainer explicit 0.dp override stays 0", 0f, compact.rscOverrideInset, 0.5f)
        assertEquals("ResponsiveScreenContainer explicit 0.dp override stays stable", compact.rscOverrideInset, comfortable.rscOverrideInset, 0.5f)

        assertTrue("ResponsiveLazyColumn default padding scales: ${compact.rlcInset} < ${standard.rlcInset} < ${comfortable.rlcInset}", compact.rlcInset < standard.rlcInset && standard.rlcInset < comfortable.rlcInset)
        assertTrue("ResponsiveLazyColumn default listSpacing scales: ${compact.rlcGap} < ${standard.rlcGap} < ${comfortable.rlcGap}", compact.rlcGap < standard.rlcGap && standard.rlcGap < comfortable.rlcGap)
        assertEquals("ResponsiveLazyColumn explicit 0.dp padding override stays 0", 0f, compact.rlcOverrideInset, 0.5f)
        assertEquals("ResponsiveLazyColumn explicit Arrangement.Top override stays 0", 0f, compact.rlcOverrideGap, 0.5f)
        assertEquals("ResponsiveLazyColumn explicit override stays stable", compact.rlcOverrideGap, comfortable.rlcOverrideGap, 0.5f)

        assertTrue("ThemedCard default cardPadding scales: ${compact.cardTopInset} < ${standard.cardTopInset} < ${comfortable.cardTopInset}", compact.cardTopInset < standard.cardTopInset && standard.cardTopInset < comfortable.cardTopInset)
        assertEquals("ThemedCard explicit 0.dp padding override stays 0", 0f, compact.cardOverrideTopInset, 0.5f)
        assertEquals("ThemedCard explicit 0.dp padding override stays stable", compact.cardOverrideTopInset, comfortable.cardOverrideTopInset, 0.5f)
    }
}
