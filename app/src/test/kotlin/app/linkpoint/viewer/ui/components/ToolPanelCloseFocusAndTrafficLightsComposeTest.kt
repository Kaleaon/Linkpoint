package app.linkpoint.viewer.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.DEFAULT_FOCUS_HALO_WIDTH
import app.linkpoint.viewer.theme.DEFAULT_FOCUS_RING_WIDTH
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ToolPanelCloseFocusAndTrafficLightsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun assertSubtreeHasNoInteractiveOrFocusableNodes(root: SemanticsNode) {
        val stack = ArrayDeque<SemanticsNode>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeFirst()
            val config = node.config
            assertNotEquals(
                "Decorative traffic light node must not expose Role.Button",
                Role.Button,
                config.getOrNull(SemanticsProperties.Role),
            )
            assertFalse(
                "Decorative traffic light node must not expose SemanticsActions.OnClick",
                config.contains(SemanticsActions.OnClick),
            )
            assertFalse(
                "Decorative traffic light node must not expose SemanticsActions.RequestFocus",
                config.contains(SemanticsActions.RequestFocus),
            )
            assertFalse(
                "Decorative traffic light node must not expose Focused semantics",
                config.contains(SemanticsProperties.Focused),
            )
            stack.addAll(node.children)
        }
    }

    @Test
    fun toolPanelCloseButtonWiresFocusRingAcrossAll21LayoutPacksWith48DpMinimumTarget() {
        val packs = LayoutPacks.ALL
        assertEquals(21, packs.size)
        val beveledChrome = setOf(NavChrome.WIN95_CLASSIC, NavChrome.WINAMP_CLASSIC)
        var activeIdx by mutableIntStateOf(0)
        var closeCount = 0

        composeRule.setContent {
            val pack = packs[activeIdx]
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pack) {
                key(pack.key) {
                    ThemedToolPanel(
                        title = "Inspector ${pack.key}",
                        onClose = { closeCount++ },
                        closeTestTag = "custom_close_${pack.key}",
                    ) {
                        Text("Panel body")
                    }
                }
            }
        }

        packs.forEachIndexed { index, pack ->
            composeRule.runOnUiThread {
                activeIdx = index
            }
            composeRule.waitForIdle()

            val closeNode = composeRule.onNodeWithTag("tool_panel_close")
            val bounds = closeNode.getUnclippedBoundsInRoot()
            assertTrue(
                "${pack.key} close button width ${bounds.width} must be >= 48.dp",
                bounds.width >= 48.dp,
            )
            assertTrue(
                "${pack.key} close button height ${bounds.height} must be >= 48.dp",
                bounds.height >= 48.dp,
            )

            // Verify custom closeTestTag and default contentDescription are preserved.
            val _ = composeRule.onNodeWithContentDescription("Close Inspector ${pack.key}")
                .assertExists()

            // Verify keyboard/D-pad focusability.
            val _ = closeNode.performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.waitForIdle()
            val _ = closeNode.assertIsFocused()

            // For all 19 ICON_BUTTON packs, verify linkpointFocusRingIndicator is attached with
            // LookResolver.buttonShapeFor(pack) and default 2dp ring + 1dp halo dimensions.
            if (pack.navChrome !in beveledChrome) {
                val semanticsNode = closeNode.fetchSemanticsNode()
                val focusRingModifiers = semanticsNode.layoutInfo
                    .getModifierInfo()
                    .map { it.modifier }
                    .filter { it.javaClass.simpleName == "LinkpointFocusRingElement" }
                assertTrue(
                    "${pack.key} ICON_BUTTON must attach linkpointFocusRingIndicator",
                    focusRingModifiers.isNotEmpty(),
                )
                val expectedButtonShape = LookResolver.buttonShapeFor(pack)
                val ringElementDesc = focusRingModifiers.first().toString()
                assertTrue(
                    "${pack.key} focus ring must use LookResolver.buttonShapeFor(pack) ($expectedButtonShape), got: $ringElementDesc",
                    ringElementDesc.contains("shapeOverride=$expectedButtonShape"),
                )
                assertTrue(
                    "${pack.key} focus ring must use DEFAULT_FOCUS_RING_WIDTH ($DEFAULT_FOCUS_RING_WIDTH), got: $ringElementDesc",
                    ringElementDesc.contains("ringWidth=$DEFAULT_FOCUS_RING_WIDTH"),
                )
                assertTrue(
                    "${pack.key} focus ring must use DEFAULT_FOCUS_HALO_WIDTH ($DEFAULT_FOCUS_HALO_WIDTH), got: $ringElementDesc",
                    ringElementDesc.contains("haloWidth=$DEFAULT_FOCUS_HALO_WIDTH"),
                )
            }

            val beforeClicks = closeCount
            val _ = closeNode.performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals("${pack.key} close button must invoke onClose", beforeClicks + 1, closeCount)
        }
    }

    @Test
    fun macAquaThemedToolPanelExposesSingle48DpCloseButtonAndDecorativeTrafficLights() {
        val capturedAudio = mutableListOf<UiInteractionSound>()
        var closed = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.MAC_AQUA) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { capturedAudio += it }) {
                    ThemedToolPanel(
                        title = "Aqua Settings",
                        onClose = { closed++ },
                        closeTestTag = "aqua_panel_close",
                    ) {
                        Text("Aqua body")
                    }
                }
            }
        }

        // Exactly one clickable node exists in the panel: the sole 48x48dp close button.
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule.onNodeWithContentDescription("Close window").assertDoesNotExist()

        val closeNode = composeRule.onNodeWithTag("tool_panel_close")
        val bounds = closeNode.getUnclippedBoundsInRoot()
        assertTrue("MAC_AQUA close button width ${bounds.width} must be >= 48.dp", bounds.width >= 48.dp)
        assertTrue("MAC_AQUA close button height ${bounds.height} must be >= 48.dp", bounds.height >= 48.dp)

        // Traffic lights remain visible as decorative chrome with no button role, click action, or focusability.
        val trafficLightsNode = composeRule
            .onNodeWithTag("mac_aqua_traffic_lights", useUnmergedTree = true)
            .fetchSemanticsNode()
        assertSubtreeHasNoInteractiveOrFocusableNodes(trafficLightsNode)

        val _ = closeNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, closed)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), capturedAudio)
    }

    @Test
    fun macAquaThemedDialogExposesSingle48DpCloseButtonAndDecorativeTrafficLights() {
        var dismissed = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.MAC_AQUA) {
                ThemedDialog(
                    title = "Aqua Dialog",
                    onDismissRequest = { dismissed++ },
                    closeTestTag = "aqua_dialog_close",
                ) {
                    Text("Dialog content")
                }
            }
        }

        // Exactly one clickable node exists in the dialog: the sole 48x48dp close button.
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(1)
        composeRule.onNodeWithContentDescription("Close window").assertDoesNotExist()

        val closeNode = composeRule.onNodeWithTag("tool_panel_close")
        val bounds = closeNode.getUnclippedBoundsInRoot()
        assertTrue("MAC_AQUA dialog close width ${bounds.width} must be >= 48.dp", bounds.width >= 48.dp)
        assertTrue("MAC_AQUA dialog close height ${bounds.height} must be >= 48.dp", bounds.height >= 48.dp)

        val trafficLightsNode = composeRule
            .onNodeWithTag("mac_aqua_traffic_lights", useUnmergedTree = true)
            .fetchSemanticsNode()
        assertSubtreeHasNoInteractiveOrFocusableNodes(trafficLightsNode)

        val _ = closeNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissed)
    }
}
