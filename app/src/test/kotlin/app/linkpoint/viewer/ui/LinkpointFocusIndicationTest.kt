package app.linkpoint.viewer.ui

import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointFocusIndication
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.computeInsetFocusOutline
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.OverflowMenuAction
import app.linkpoint.viewer.ui.components.SkinSlider
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedCheckboxRow
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedHoldActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedOverflowActionMenu
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.linkpointFocusable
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LinkpointFocusIndicationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun linkpointThemeInstallsFocusIndicationInsideMaterialThemeAndDefaultShape() {
        var capturedIndication: Indication? = null
        var capturedShape: Shape? = null
        var expectedTileShape: Shape? = null
        var activeLayoutKey by mutableStateOf("swiss")

        composeRule.setContent {
            val layout = LayoutPacks.byKey(activeLayoutKey)
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                capturedIndication = LocalIndication.current
                capturedShape = LocalFocusRingShape.current
                expectedTileShape = LocalLinkpointLook.current.tileShape
            }
        }

        assertTrue(
            "LinkpointTheme must install LinkpointFocusIndication into LocalIndication inside MaterialTheme",
            capturedIndication is LinkpointFocusIndication,
        )
        assertEquals(expectedTileShape, capturedShape)

        composeRule.runOnUiThread {
            activeLayoutKey = "m3_expressive"
        }
        composeRule.waitForIdle()

        assertTrue(capturedIndication is LinkpointFocusIndication)
        assertEquals(expectedTileShape, capturedShape)
    }

    @Test
    fun computeInsetFocusOutlineKeepsOuterStrokeInsideClippedBounds() {
        val density = Density(density = 2f)
        val insetPx = 4f // half of (2dp + 2*1dp) at 2x density = 4px
        val size = Size(width = 200f, height = 96f)

        // RectangleShape
        val rectResult = computeInsetFocusOutline(RectangleShape, size, LayoutDirection.Ltr, density, insetPx)
        assertNotNull(rectResult)
        val (rectOutline, rectTranslate) = rectResult!!
        assertFalse(rectTranslate)
        assertTrue(rectOutline is Outline.Rectangle)
        val rect = (rectOutline as Outline.Rectangle).rect
        assertEquals(insetPx, rect.left, 0.01f)
        assertEquals(insetPx, rect.top, 0.01f)
        assertEquals(size.width - insetPx, rect.right, 0.01f)
        assertEquals(size.height - insetPx, rect.bottom, 0.01f)

        // RoundedCornerShape with concentric corner reduction
        val roundedResult = computeInsetFocusOutline(
            RoundedCornerShape(16.dp),
            size,
            LayoutDirection.Ltr,
            density,
            insetPx,
        )
        assertNotNull(roundedResult)
        val (roundedOutline, roundedTranslate) = roundedResult!!
        assertFalse(roundedTranslate)
        assertTrue(roundedOutline is Outline.Rounded)
        val rr = (roundedOutline as Outline.Rounded).roundRect
        assertEquals(insetPx, rr.left, 0.01f)
        assertEquals(insetPx, rr.top, 0.01f)
        assertEquals(size.width - insetPx, rr.right, 0.01f)
        assertEquals(size.height - insetPx, rr.bottom, 0.01f)
        // 16.dp * 2f = 32f -> concentric radius = 32f - 4f = 28f
        assertEquals(28f, rr.topLeftCornerRadius.x, 0.01f)

        // CircleShape
        val circleResult = computeInsetFocusOutline(CircleShape, Size(96f, 96f), LayoutDirection.Ltr, density, insetPx)
        assertNotNull(circleResult)
        val circleRr = (circleResult!!.first as Outline.Rounded).roundRect
        assertEquals(44f, circleRr.topLeftCornerRadius.x, 0.01f)

        // Generic shape (ChamferedCornerShape) uses translated shrunk outline
        val chamferResult = computeInsetFocusOutline(
            ChamferedCornerShape(8.dp),
            size,
            LayoutDirection.Ltr,
            density,
            insetPx,
        )
        assertNotNull(chamferResult)
        assertTrue(chamferResult!!.second)
        assertTrue(chamferResult.first is Outline.Generic)

        // Tiny bounds return null for safe fallback
        val tinyResult = computeInsetFocusOutline(RectangleShape, Size(6f, 6f), LayoutDirection.Ltr, density, insetPx)
        assertNull(tinyResult)
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
    @Test
    fun coreThemedControlsFocusAndRespondToTouchClicks() {
        val buttonFocus = FocusRequester()
        val chipFocus = FocusRequester()
        val switchFocus = FocusRequester()
        val cardFocus = FocusRequester()
        val hudChipFocus = FocusRequester()
        val switchRowFocus = FocusRequester()
        val checkboxRowFocus = FocusRequester()
        val radioRowFocus = FocusRequester()
        val segTabFocus = FocusRequester()

        var buttonClicks = 0
        var chipSelected by mutableStateOf(false)
        var switchChecked by mutableStateOf(false)
        var cardClicks = 0
        var hudChipClicks = 0
        var switchRowChecked by mutableStateOf(false)
        var checkboxRowChecked by mutableStateOf(false)
        var radioSelected by mutableStateOf(false)
        var selectedSubView by mutableStateOf("cache")
        var cardChildFocusShape: Shape? = null
        var expectedTileShape: Shape? = null

        val subViews = listOf(
            SubViewEntry(id = "graphics", label = "Graphics"),
            SubViewEntry(id = "cache", label = "Cache"),
            SubViewEntry(id = "appearance", label = "Appearance"),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("liquid_glass")) {
                expectedTileShape = LocalLinkpointLook.current.tileShape
                Column {
                    ThemedButton(
                        onClick = { buttonClicks++ },
                        variant = ThemedButtonVariant.PRIMARY,
                        modifier = Modifier
                            .focusRequester(buttonFocus)
                            .testTag("test_button"),
                    ) {
                        Text("Apply")
                    }

                    ThemedChip(
                        onClick = { chipSelected = !chipSelected },
                        selected = chipSelected,
                        label = { Text("Vulkan") },
                        modifier = Modifier
                            .focusRequester(chipFocus)
                            .testTag("test_chip"),
                    )

                    ThemedSwitch(
                        checked = switchChecked,
                        onCheckedChange = { switchChecked = it },
                        modifier = Modifier
                            .focusRequester(switchFocus)
                            .testTag("test_switch"),
                    )

                    ThemedCard(
                        onClick = { cardClicks++ },
                        modifier = Modifier
                            .focusRequester(cardFocus)
                            .testTag("test_card"),
                    ) {
                        cardChildFocusShape = LocalFocusRingShape.current
                        Text("Clickable Card")
                    }

                    ThemedHudChip(
                        label = "Camera",
                        onClick = { hudChipClicks++ },
                        modifier = Modifier
                            .focusRequester(hudChipFocus)
                            .testTag("test_hud_chip"),
                    )

                    ThemedSwitchRow(
                        title = "Automatic Disk-Space Purging",
                        checked = switchRowChecked,
                        onCheckedChange = { switchRowChecked = it },
                        modifier = Modifier
                            .focusRequester(switchRowFocus)
                            .testTag("test_switch_row"),
                    )

                    ThemedCheckboxRow(
                        title = "Enable Logging",
                        checked = checkboxRowChecked,
                        onCheckedChange = { checkboxRowChecked = it },
                        modifier = Modifier
                            .focusRequester(checkboxRowFocus)
                            .testTag("test_checkbox_row"),
                    )

                    Column(Modifier.selectableGroup()) {
                        ThemedRadioRow(
                            title = "Filament (PBR)",
                            selected = radioSelected,
                            onClick = { radioSelected = true },
                            modifier = Modifier
                                .focusRequester(radioRowFocus)
                                .testTag("test_radio_row"),
                        )
                    }

                    ThemedSegmentedSubViewBar(
                        entries = subViews,
                        selectedId = selectedSubView,
                        onSelect = { selectedSubView = it },
                        testTagProvider = { "seg_${it.id}" },
                        modifier = Modifier.focusRequester(segTabFocus),
                    )
                }
            }
        }

        // Clickable ThemedCard resets LocalFocusRingShape for its children
        assertEquals(expectedTileShape, cardChildFocusShape)

        // Focus + click verification for each core control
        composeRule.runOnUiThread { val _ = buttonFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_button").assertIsFocused().performClick()
        assertEquals(1, buttonClicks)

        composeRule.runOnUiThread { val _ = chipFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_chip").assertIsFocused().performClick()
        assertTrue(chipSelected)

        composeRule.runOnUiThread { val _ = switchFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_switch").assertIsFocused().performClick()
        assertTrue(switchChecked)

        composeRule.runOnUiThread { val _ = cardFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_card").assertIsFocused().performClick()
        assertEquals(1, cardClicks)

        composeRule.runOnUiThread { val _ = hudChipFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_hud_chip").assertIsFocused().performClick()
        assertEquals(1, hudChipClicks)

        composeRule.runOnUiThread { val _ = switchRowFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_switch_row").assertIsFocused().performClick()
        assertTrue(switchRowChecked)

        composeRule.runOnUiThread { val _ = checkboxRowFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_checkbox_row").assertIsFocused().performClick()
        assertTrue(checkboxRowChecked)

        composeRule.runOnUiThread { val _ = radioRowFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_radio_row").assertIsFocused().performClick()
        assertTrue(radioSelected)

        // Segmented sub-view bar tab click + focus
        val _ = composeRule.onNodeWithTag("seg_graphics").performClick()
        composeRule.waitForIdle()
        assertEquals("graphics", selectedSubView)
    }

    @Test
    fun representativeLayoutPackShellNavItemsAcceptFocusAndSelection() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var selectedDest by mutableStateOf(NavDestination.CHAT)

        val cases = listOf(
            "swiss" to true, // Rail shell (CanonicalPackShells)
            "pipboy" to false, // Top-tab shell (DesignPackShells)
            "m3_expressive" to false, // Bottom NavigationBar shell (DesignPackShells)
            "win95" to false, // Classic bottom-bar shell (ClassicAppShells)
        )

        var activeCaseIdx by mutableIntStateOf(0)

        composeRule.setContent {
            val (layoutKey, isWide) = cases[activeCaseIdx]
            val snack = remember { SnackbarHostState() }
            val state = ShellChromeState(
                title = "Settings",
                subtitle = "Connected",
                balance = "L$ 0",
                isWide = isWide,
                snack = snack,
                host = app.host,
                onOpenBalance = {},
                onOpenMyProfile = {},
                onOpenAppearance = {},
                onLogout = {},
                selectedDestination = selectedDest,
                onSelectDestination = { selectedDest = it },
            )
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey(layoutKey)) {
                when (layoutKey) {
                    "swiss" -> SwissGridShell(state) { Text("Swiss body") }
                    "pipboy" -> PipBoyConsoleShell(state) { Text("PipBoy body") }
                    "m3_expressive" -> M3ExpressiveShell(state) { Text("M3 body") }
                    else -> Win95ClassicShell(state) { Text("Win95 body") }
                }
            }
        }

        cases.forEachIndexed { idx, _ ->
            composeRule.runOnUiThread {
                selectedDest = NavDestination.CHAT
                activeCaseIdx = idx
            }
            composeRule.waitForIdle()

            val worldTab = composeRule.onNodeWithTag("nav_tab_${NavDestination.WORLD.testTagKey}")
            val _ = worldTab.performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.waitForIdle()
            val _ = worldTab.assertIsFocused()
            val _ = worldTab.performClick()
            composeRule.waitForIdle()
            assertEquals(NavDestination.WORLD, selectedDest)
        }
    }

    @Test
    fun focusIndicationDelegatesTouchRipplesAlongsideFocusRing() {
        var rippleNodesCreated = 0
        var lastInteractionSource: InteractionSource? = null
        val spyRipple = object : IndicationNodeFactory {
            override fun create(interactionSource: InteractionSource): DelegatableNode {
                rippleNodesCreated++
                lastInteractionSource = interactionSource
                return object : Modifier.Node() {}
            }

            override fun equals(other: Any?): Boolean = other === this
            override fun hashCode(): Int = System.identityHashCode(this)
        }

        val focusIndication = LinkpointFocusIndication(rippleFactory = spyRipple)
        val interactionSource = MutableInteractionSource()
        var clicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("swiss")) {
                CompositionLocalProvider(LocalIndication provides focusIndication) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clickable(
                                interactionSource = interactionSource,
                                indication = LocalIndication.current,
                                onClick = { clicks++ },
                            )
                            .testTag("ripple_and_focus_box"),
                    )
                }
            }
        }

        assertEquals(1, rippleNodesCreated)
        assertEquals(interactionSource, lastInteractionSource)

        val focusInteraction = FocusInteraction.Focus()
        val pressInteraction = PressInteraction.Press(Offset(10f, 10f))
        assertTrue(interactionSource.tryEmit(focusInteraction))
        assertTrue(interactionSource.tryEmit(pressInteraction))
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("ripple_and_focus_box").performClick()
        assertEquals(1, clicks)

        assertTrue(interactionSource.tryEmit(PressInteraction.Release(pressInteraction)))
        assertTrue(interactionSource.tryEmit(FocusInteraction.Unfocus(focusInteraction)))
        composeRule.waitForIdle()
    }

    @Test
    fun holdActionButtonAndSkinSliderDeduplicateFocusWithoutLayoutShift() {
        val holdFocus = FocusRequester()
        val sliderFocus = FocusRequester()
        val focusableSurfaceFocus = FocusRequester()
        var sliderVal by mutableFloatStateOf(0.5f)
        var scrimClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("liquid_glass")) {
                Column {
                    ThemedHoldActionButton(
                        active = false,
                        onHoldStart = {},
                        onHoldEnd = {},
                        onAccessibleActivate = {},
                        contentDescription = "Hold to talk",
                        stateDescription = "Idle",
                        modifier = Modifier
                            .focusRequester(holdFocus)
                            .testTag("hold_action_btn"),
                    ) {
                        Text("PTT")
                    }

                    SkinSlider(
                        value = sliderVal,
                        onValueChange = { sliderVal = it },
                        modifier = Modifier
                            .focusRequester(sliderFocus)
                            .testTag("skin_slider"),
                    )

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .focusRequester(focusableSurfaceFocus)
                            .linkpointFocusable()
                            .testTag("non_clickable_focusable"),
                    )

                    val scrimInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(
                                interactionSource = scrimInteraction,
                                indication = null,
                                onClick = { scrimClicks++ },
                            )
                            .testTag("indication_null_scrim"),
                    )
                }
            }
        }

        val holdNode = composeRule.onNodeWithTag("hold_action_btn")
        val unfocusedBounds = holdNode.getUnclippedBoundsInRoot()

        composeRule.runOnUiThread { val _ = holdFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = holdNode.assertIsFocused()
        val focusedBounds = holdNode.getUnclippedBoundsInRoot()
        // No layout shift from old bespoke .border().padding(2.dp)
        assertEquals(unfocusedBounds, focusedBounds)

        composeRule.runOnUiThread { val _ = sliderFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("skin_slider").assertIsFocused()

        composeRule.runOnUiThread { val _ = focusableSurfaceFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("non_clickable_focusable").assertIsFocused()

        val _ = composeRule.onNodeWithTag("indication_null_scrim").performClick()
        assertEquals(1, scrimClicks)
    }

    @Test
    fun themedM3FocusWrappersEmitFocusInteractionsApplyExpectedShapeAndMeet48DpMinimum() {
        val iconFocus = FocusRequester()
        val tonalFocus = FocusRequester()
        val customTonalFocus = FocusRequester()
        val menuItemFocus = FocusRequester()
        val surfaceFocus = FocusRequester()

        val iconSource = MutableInteractionSource()
        val tonalSource = MutableInteractionSource()
        val customTonalSource = MutableInteractionSource()
        val menuItemSource = MutableInteractionSource()
        val surfaceSource = MutableInteractionSource()

        val customTonalShape = RoundedCornerShape(10.dp)
        val surfaceShape = RoundedCornerShape(16.dp)

        var iconFocusCount = 0
        var iconUnfocusCount = 0
        var tonalFocusCount = 0
        var customTonalFocusCount = 0
        var menuItemFocusCount = 0
        var surfaceFocusCount = 0

        var iconClicks = 0
        var tonalClicks = 0
        var customTonalClicks = 0
        var menuItemClicks = 0
        var surfaceClicks = 0

        var iconCapturedShape: Shape? = null
        var tonalCapturedShape: Shape? = null
        var customTonalCapturedShape: Shape? = null
        var menuItemCapturedShape: Shape? = null
        var surfaceChildCapturedShape: Shape? = null
        var expectedTileShape: Shape? = null
        var expectedButtonShape: Shape? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("liquid_glass")) {
                expectedTileShape = LocalLinkpointLook.current.tileShape
                expectedButtonShape = LocalLinkpointLook.current.buttonShape

                LaunchedEffect(iconSource) {
                    iconSource.interactions.collect { interaction ->
                        when (interaction) {
                            is FocusInteraction.Focus -> iconFocusCount++
                            is FocusInteraction.Unfocus -> iconUnfocusCount++
                        }
                    }
                }
                LaunchedEffect(tonalSource) {
                    tonalSource.interactions.collect { interaction ->
                        if (interaction is FocusInteraction.Focus) tonalFocusCount++
                    }
                }
                LaunchedEffect(customTonalSource) {
                    customTonalSource.interactions.collect { interaction ->
                        if (interaction is FocusInteraction.Focus) customTonalFocusCount++
                    }
                }
                LaunchedEffect(menuItemSource) {
                    menuItemSource.interactions.collect { interaction ->
                        if (interaction is FocusInteraction.Focus) menuItemFocusCount++
                    }
                }
                LaunchedEffect(surfaceSource) {
                    surfaceSource.interactions.collect { interaction ->
                        if (interaction is FocusInteraction.Focus) surfaceFocusCount++
                    }
                }

                Column {
                    ThemedIconButton(
                        onClick = { iconClicks++ },
                        interactionSource = iconSource,
                        modifier = Modifier
                            .focusRequester(iconFocus)
                            .testTag("wrapper_icon_btn"),
                    ) {
                        iconCapturedShape = LocalFocusRingShape.current
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }

                    ThemedFilledTonalIconButton(
                        onClick = { tonalClicks++ },
                        interactionSource = tonalSource,
                        modifier = Modifier
                            .focusRequester(tonalFocus)
                            .testTag("wrapper_tonal_icon_btn"),
                    ) {
                        tonalCapturedShape = LocalFocusRingShape.current
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }

                    ThemedFilledTonalIconButton(
                        onClick = { customTonalClicks++ },
                        shape = customTonalShape,
                        interactionSource = customTonalSource,
                        modifier = Modifier
                            .focusRequester(customTonalFocus)
                            .testTag("wrapper_custom_tonal_icon_btn"),
                    ) {
                        customTonalCapturedShape = LocalFocusRingShape.current
                        Icon(Icons.Filled.MoreVert, contentDescription = "More")
                    }

                    ThemedDropdownMenuItem(
                        text = {
                            menuItemCapturedShape = LocalFocusRingShape.current
                            Text("Teleport")
                        },
                        onClick = { menuItemClicks++ },
                        interactionSource = menuItemSource,
                        modifier = Modifier
                            .focusRequester(menuItemFocus)
                            .testTag("wrapper_menu_item"),
                    )

                    ThemedClickableSurface(
                        onClick = { surfaceClicks++ },
                        shape = surfaceShape,
                        interactionSource = surfaceSource,
                        modifier = Modifier
                            .focusRequester(surfaceFocus)
                            .testTag("wrapper_clickable_surface"),
                    ) {
                        surfaceChildCapturedShape = LocalFocusRingShape.current
                        Text("Recent location")
                    }
                }
            }
        }

        // Verify expected LocalFocusRingShape per control geometry
        assertEquals(expectedButtonShape, iconCapturedShape)
        assertEquals(expectedButtonShape, tonalCapturedShape)
        assertEquals(customTonalShape, customTonalCapturedShape)
        assertEquals(expectedTileShape, menuItemCapturedShape)
        assertEquals(expectedTileShape, surfaceChildCapturedShape)

        // Verify >= 48.dp touch target bounds across all four wrappers
        for (tag in listOf(
            "wrapper_icon_btn",
            "wrapper_tonal_icon_btn",
            "wrapper_custom_tonal_icon_btn",
            "wrapper_menu_item",
            "wrapper_clickable_surface",
        )) {
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag width (${bounds.width}) must be >= 48.dp", bounds.width >= 48.dp)
            assertTrue("$tag height (${bounds.height}) must be >= 48.dp", bounds.height >= 48.dp)
        }

        // Verify FocusInteraction.Focus emission and click handling on each wrapper
        composeRule.runOnUiThread { val _ = iconFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("wrapper_icon_btn").assertIsFocused().performClick()
        assertEquals(1, iconFocusCount)
        assertEquals(1, iconClicks)

        composeRule.runOnUiThread { val _ = tonalFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("wrapper_tonal_icon_btn").assertIsFocused().performClick()
        assertEquals(1, iconUnfocusCount)
        assertEquals(1, tonalFocusCount)
        assertEquals(1, tonalClicks)

        composeRule.runOnUiThread { val _ = customTonalFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("wrapper_custom_tonal_icon_btn").assertIsFocused().performClick()
        assertEquals(1, customTonalFocusCount)
        assertEquals(1, customTonalClicks)

        composeRule.runOnUiThread { val _ = menuItemFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("wrapper_menu_item").assertIsFocused().performClick()
        assertEquals(1, menuItemFocusCount)
        assertEquals(1, menuItemClicks)

        composeRule.runOnUiThread { val _ = surfaceFocus.requestFocus() }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("wrapper_clickable_surface").assertIsFocused().performClick()
        assertEquals(1, surfaceFocusCount)
        assertEquals(1, surfaceClicks)
    }

    @Test
    fun iconButtonWrappersUseRectangleShapeOnSharpZeroDpPacks() {
        var activeLayoutKey by mutableStateOf("metro")
        var iconCapturedShape: Shape? = null
        var tonalCapturedShape: Shape? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey(activeLayoutKey)) {
                Column {
                    ThemedIconButton(
                        onClick = {},
                        modifier = Modifier.testTag("sharp_icon_btn"),
                    ) {
                        iconCapturedShape = LocalFocusRingShape.current
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                    ThemedFilledTonalIconButton(
                        onClick = {},
                        modifier = Modifier.testTag("sharp_tonal_icon_btn"),
                    ) {
                        tonalCapturedShape = LocalFocusRingShape.current
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }
                }
            }
        }

        for (sharpKey in listOf("metro", "swiss", "brutalist", "rule_rail", "win95", "winamp")) {
            composeRule.runOnUiThread {
                activeLayoutKey = sharpKey
            }
            composeRule.waitForIdle()
            assertEquals("ThemedIconButton on $sharpKey must use RectangleShape", RectangleShape, iconCapturedShape)
            assertEquals("ThemedFilledTonalIconButton on $sharpKey must use RectangleShape", RectangleShape, tonalCapturedShape)
        }
    }

    @Test
    fun overflowMenuAndEntityIconButtonAcceptFocusAndMeet48DpMinimum() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var overflowActionClicks = 0
        var entityClicks = 0
        var bellClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("swiss")) {
                Column {
                    ThemedOverflowActionMenu(
                        actions = listOf(
                            OverflowMenuAction(
                                label = "Inspect",
                                testTag = "overflow_item_inspect",
                                onClick = { overflowActionClicks++ },
                            ),
                        ),
                        contentDescription = "More actions",
                        triggerTestTag = "overflow_trigger",
                        menuTestTag = "overflow_menu",
                        playInteractionSound = false,
                    )

                    ThemedEntityIconButton(
                        icon = Icons.Filled.Settings,
                        actionLabel = "Configure",
                        entityName = "Parcel",
                        onClick = { entityClicks++ },
                        playInteractionSound = false,
                        modifier = Modifier.testTag("entity_icon_btn"),
                    )

                    NotificationBellButton(
                        host = app.host,
                        onClick = { bellClicks++ },
                        tonalFloating = true,
                        testTagName = "bell_floating_btn",
                    )
                }
            }
        }

        for (tag in listOf("overflow_trigger", "entity_icon_btn", "bell_floating_btn")) {
            val node = composeRule.onNodeWithTag(tag)
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("$tag width (${bounds.width}) must be >= 48.dp", bounds.width >= 48.dp)
            assertTrue("$tag height (${bounds.height}) must be >= 48.dp", bounds.height >= 48.dp)
            val _ = node.performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.waitForIdle()
            val _ = node.assertIsFocused()
        }

        val _ = composeRule.onNodeWithTag("entity_icon_btn").performClick()
        assertEquals(1, entityClicks)

        val _ = composeRule.onNodeWithTag("bell_floating_btn").performClick()
        assertEquals(1, bellClicks)

        val _ = composeRule.onNodeWithTag("overflow_trigger").performClick()
        composeRule.waitForIdle()
        val inspectItem = composeRule.onNodeWithTag("overflow_item_inspect")
        val itemBounds = inspectItem.getUnclippedBoundsInRoot()
        assertTrue("overflow_item_inspect height (${itemBounds.height}) must be >= 48.dp", itemBounds.height >= 48.dp)
        val _ = inspectItem.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = inspectItem.assertIsFocused().performClick()
        assertEquals(1, overflowActionClicks)
    }
}
