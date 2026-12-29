package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.linkpoint.core.mcp.McpAppFunctionsSchema
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class McpAppFunctionsControlCenterComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appFunctionsCardDisplaysSyncedCountAndRespondsToToggleAndPermissions() {
        val app = RuntimeEnvironment.getApplication() as TestLinkpointApp
        val host = app.host
        val total = McpAppFunctionsSchema.allFunctionIds().size

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                McpControlCenterScreen(host = host)
            }
        }

        // Scroll LazyColumn to the On-Device AppFunctions card
        composeRule.onNode(hasTestTag("mcp_app_functions_card"))
            .assertExists()
        composeRule.onNodeWithTag("mcp_app_functions_synced_count")
            .assertTextContains("$total / $total", substring = true)

        // Disable one safe tool -> synced count decreases by 1
        host.setMcpToolPermission("get_recent_chat", McpToolPermission.OFF)
        composeRule.waitForIdle()
        assertEquals(total - 1, host.appFunctionsSyncState.value.enabledFunctionCount)
        composeRule.onNodeWithTag("mcp_app_functions_synced_count")
            .assertTextContains("${total - 1} / $total", substring = true)

        // Toggle master switch OFF -> synced count drops to 0
        composeRule.onNodeWithTag("mcp_app_functions_switch").performClick()
        composeRule.waitForIdle()
        assertFalse(host.mcpAppFunctionsEnabled.value)
        assertEquals(0, host.appFunctionsSyncState.value.enabledFunctionCount)
        composeRule.onNodeWithTag("mcp_app_functions_synced_count")
            .assertTextContains("0 / $total", substring = true)

        // Toggle master switch ON -> synced count restores to total - 1
        composeRule.onNodeWithTag("mcp_app_functions_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(host.mcpAppFunctionsEnabled.value)
        assertEquals(total - 1, host.appFunctionsSyncState.value.enabledFunctionCount)
        composeRule.onNodeWithTag("mcp_app_functions_synced_count")
            .assertTextContains("${total - 1} / $total", substring = true)

        // Engage Emergency Kill Switch -> synced count drops to 0
        host.triggerMcpKillSwitch("Test")
        composeRule.waitForIdle()
        assertEquals(0, host.appFunctionsSyncState.value.enabledFunctionCount)
        composeRule.onNodeWithTag("mcp_app_functions_synced_count")
            .assertTextContains("0 / $total", substring = true)

        // Re-arm Kill Switch -> synced count restores
        host.resetMcpKillSwitch()
        composeRule.waitForIdle()
        assertTrue(host.appFunctionsSyncState.value.enabledFunctionCount > 0)
        composeRule.onNodeWithTag("mcp_app_functions_card").assertIsDisplayed()
    }
}
