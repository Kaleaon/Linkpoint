package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp", application = TestLinkpointApp::class)
class GridConsoleComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: TestLinkpointApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.host.errorRecoveryManager.clearTelemetry()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GRID_CONSOLE, "all")
    }

    @Test
    fun severityChipsToggleIndependentlyRestoreAllAndRespectErrorsSubView() {
        val host = app.host
        val _ = host.errorRecoveryManager.logTelemetry("NET", "CONNECTED", "Circuit ready")
        val _ = host.errorRecoveryManager.logTelemetry("NET", "RETRY_UDP", "Retrying packet")
        val _ = host.errorRecoveryManager.logTelemetry("ERROR", "CAPS_FAIL", "Seed cap failed")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    GridConsoleScreen(host = host)
                }
            }
        }

        // All four interactive severity chips meet >= 48dp touch targets and start ON.
        val _ = composeRule.onNodeWithTag("grid_console_entries_counter")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()
            .assertTextContains("ALL: 3")
        val _ = composeRule.onNodeWithTag("grid_console_info_counter")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()
            .assertTextContains("INFO: 1")
        val _ = composeRule.onNodeWithTag("grid_console_warn_counter")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()
            .assertTextContains("WARN: 1")
        val _ = composeRule.onNodeWithTag("grid_console_errors_counter")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()
            .assertTextContains("ERRORS: 1")

        // Toggle INFO off -> INFO row disappears, WARN and ERROR remain visible.
        val _ = composeRule.onNodeWithTag("grid_console_info_counter").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_info_counter").assertIsOff()
        val _ = composeRule.onNodeWithTag("grid_console_entries_counter").assertIsOff()
        composeRule.onNodeWithText("Circuit ready", substring = true).assertDoesNotExist()
        val _ = composeRule.onNodeWithText("Retrying packet", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Seed cap failed", substring = true).assertIsDisplayed()

        // Tap ALL -> restores all three severities.
        val _ = composeRule.onNodeWithTag("grid_console_entries_counter").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_entries_counter").assertIsOn()
        val _ = composeRule.onNodeWithTag("grid_console_info_counter").assertIsOn()
        val _ = composeRule.onNodeWithText("Circuit ready", substring = true).assertIsDisplayed()

        // Switch shell sub-view to errors -> narrows to ERROR entries only.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_GRID_CONSOLE, "errors")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("grid_console_errors_counter").assertIsOn()
        val _ = composeRule.onNodeWithTag("grid_console_info_counter").assertIsOff()
        val _ = composeRule.onNodeWithTag("grid_console_warn_counter").assertIsOff()
        composeRule.onNodeWithText("Circuit ready", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Retrying packet", substring = true).assertDoesNotExist()
        val _ = composeRule.onNodeWithText("Seed cap failed", substring = true).assertIsDisplayed()
    }

    @Test
    fun pauseFreezesSnapshotTracksBufferedCountResumesAndClearResetsPause() {
        val host = app.host
        val _ = host.errorRecoveryManager.logTelemetry("NET", "CONNECTED", "Initial log entry")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    GridConsoleScreen(host = host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("grid_console_pause_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()
            .assertTextContains("PAUSE")

        // Freeze viewport.
        val _ = composeRule.onNodeWithTag("grid_console_pause_button").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_pause_button")
            .assertIsOn()
            .assertTextContains("RESUME")

        // New telemetry arrives while paused -> hidden from frozen list, counted on RESUME.
        val _ = host.errorRecoveryManager.logTelemetry("NET", "PING_1", "Buffered entry one")
        val _ = host.errorRecoveryManager.logTelemetry("NET", "PING_2", "Buffered entry two")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("Initial log entry", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Buffered entry one", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Buffered entry two", substring = true).assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("grid_console_pause_button").assertTextContains("RESUME (+2 new)")

        // Tap RESUME -> merges latest telemetry and resets button to PAUSE.
        val _ = composeRule.onNodeWithTag("grid_console_pause_button").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_pause_button")
            .assertIsOff()
            .assertTextContains("PAUSE")
        val _ = composeRule.onNodeWithText("Buffered entry two", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Buffered entry one", substring = true).assertIsDisplayed()

        // Pause again and tap CLEAR -> clears logs and resets pause state.
        val _ = composeRule.onNodeWithTag("grid_console_pause_button").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_pause_button").assertIsOn()
        val _ = composeRule.onNodeWithTag("grid_console_clear_button").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_pause_button")
            .assertIsOff()
            .assertTextContains("PAUSE")
        val _ = composeRule.onNodeWithTag("grid_console_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("grid_console_clear_filter_button").assertDoesNotExist()
    }

    @Test
    fun emptyStateOffersOneTapClearFilterForSeveritiesOffAndQueryMismatch() {
        val host = app.host
        val _ = host.errorRecoveryManager.logTelemetry("NET", "CONNECTED", "Live session started")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    GridConsoleScreen(host = host)
                }
            }
        }

        // Turn off all three severities -> ALL_SEVERITIES_OFF empty state + CLEAR FILTER button.
        val _ = composeRule.onNodeWithTag("grid_console_info_counter").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_warn_counter").performClick()
        val _ = composeRule.onNodeWithTag("grid_console_errors_counter").performClick()

        val _ = composeRule.onNodeWithTag("grid_console_empty")
            .assertIsDisplayed()
            .assertTextContains("All severity filters are off", substring = true)
        val _ = composeRule.onNodeWithTag("grid_console_clear_filter_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Buffered log immediately reappears and all severities are restored.
        val _ = composeRule.onNodeWithText("Live session started", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("grid_console_entries_counter").assertIsOn()

        // Enter a non-matching search query -> QUERY_NO_MATCH empty state + CLEAR FILTER button.
        composeRule.onNodeWithTag("grid_console_filter_input").performTextInput("missing-token")
        val _ = composeRule.onNodeWithTag("grid_console_empty")
            .assertIsDisplayed()
            .assertTextContains("missing-token", substring = true)
        val _ = composeRule.onNodeWithTag("grid_console_clear_filter_button")
            .assertIsDisplayed()
            .performClick()

        val _ = composeRule.onNodeWithText("Live session started", substring = true).assertIsDisplayed()
    }
}
