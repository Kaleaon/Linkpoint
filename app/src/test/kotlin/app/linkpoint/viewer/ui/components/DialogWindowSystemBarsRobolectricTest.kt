package app.linkpoint.viewer.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.theme.CustomTheme
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteDef
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.EventReminderPickerDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Behavioral Robolectric Compose tests verifying that every shared modal primitive
 * ([ThemedDialog], [ThemedModalDialog], [AccessibleModalOverlayHost], [ThemedBottomSheet],
 * [ThemedAlertDialog], and [EventReminderPickerDialog]) synchronizes `isAppearanceLightStatusBars`
 * and `isAppearanceLightNavigationBars` on its dialog window with `LocalLinkpoint.current.isLight`,
 * including when OS dark mode is active, when switching palettes live, and under custom light themes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class DialogWindowSystemBarsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val lightPalette: PaletteDef = Palettes.ALL.first { it.light }
    private val darkPalette: PaletteDef = Palettes.ALL.first { !it.light }

    private fun assertLatestModalWindowBars(expectedLight: Boolean, label: String) {
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("$label must present an Android Dialog window", dialog)
        val window = dialog!!.window
        assertNotNull("$label Dialog must have a Window", window)
        val controller = WindowCompat.getInsetsController(window!!, window.decorView)
        assertEquals(
            "$label isAppearanceLightStatusBars mismatch",
            expectedLight,
            controller.isAppearanceLightStatusBars,
        )
        assertEquals(
            "$label isAppearanceLightNavigationBars mismatch",
            expectedLight,
            controller.isAppearanceLightNavigationBars,
        )
    }

    @Test
    fun themedDialogSyncsSystemBarsAcrossLightAndDarkPalettesAndLiveSwitch() {
        var activePalette by mutableStateOf(lightPalette)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                ThemedDialog(
                    title = "Script Editor",
                    onDismissRequest = {},
                    properties = DialogProperties(
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                    ),
                    playTransitionSound = false,
                ) {
                    Text("Script body")
                }
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedDialog (light)")

        composeRule.runOnUiThread { activePalette = darkPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = false, label = "ThemedDialog (switched to dark)")

        composeRule.runOnUiThread { activePalette = lightPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedDialog (switched back to light)")
    }

    @Test
    fun themedModalDialogSyncsSystemBarsInLightAndDarkPalettes() {
        var activePalette by mutableStateOf(lightPalette)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                ThemedModalDialog(
                    onDismissRequest = {},
                    playTransitionSound = false,
                ) {
                    Text("Modal content")
                }
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedModalDialog (light)")

        composeRule.runOnUiThread { activePalette = darkPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = false, label = "ThemedModalDialog (dark)")
    }

    @Test
    fun accessibleModalOverlayHostSyncsSystemBarsInLightAndDarkPalettes() {
        var activePalette by mutableStateOf(lightPalette)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                AccessibleModalOverlayHost(
                    paneTitle = "Places Drawer",
                    onDismiss = {},
                    playTransitionSound = false,
                ) { _, _ ->
                    Text("Overlay content")
                }
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "AccessibleModalOverlayHost (light)")

        composeRule.runOnUiThread { activePalette = darkPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = false, label = "AccessibleModalOverlayHost (dark)")
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun themedBottomSheetSyncsSystemBarsInLightAndDarkPalettes() {
        var activePalette by mutableStateOf(lightPalette)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                ThemedBottomSheet(
                    title = "Appearance",
                    onDismissRequest = {},
                    playTransitionSound = false,
                ) {
                    Text("Sheet body")
                }
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedBottomSheet (light)")

        composeRule.runOnUiThread { activePalette = darkPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = false, label = "ThemedBottomSheet (dark)")
    }

    @Test
    fun themedAlertDialogSyncsSystemBarsInLightAndDarkPalettes() {
        var activePalette by mutableStateOf(lightPalette)

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                ThemedAlertDialog(
                    onDismissRequest = {},
                    title = { Text("Confirm") },
                    text = { Text("Proceed with action?") },
                    confirmButton = {
                        ThemedButton(onClick = {}) {
                            Text("OK")
                        }
                    },
                    playTransitionSound = false,
                )
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedAlertDialog (light)")

        composeRule.runOnUiThread { activePalette = darkPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = false, label = "ThemedAlertDialog (dark)")
    }

    @Test
    fun eventReminderPickerDialogSyncsSystemBarsInLightAndDarkPalettes() {
        var activePalette by mutableStateOf(lightPalette)
        val draft = CalendarEventDraft(
            id = "evt-1",
            title = "Live Music Night",
            description = "Community concert",
            startTimeUtcMs = 1_800_000_000_000L,
            endTimeUtcMs = 1_800_003_600_000L,
            regionName = "Sandbox",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Sandbox/128/128/25",
            webSlurl = "https://maps.secondlife.com/secondlife/Sandbox/128/128/25",
        )

        composeRule.setContent {
            LinkpointTheme(palette = activePalette) {
                EventReminderPickerDialog(
                    draft = draft,
                    existingReminder = null,
                    onSelectLeadTime = {},
                    onCancelReminder = {},
                    onDismiss = {},
                    hasNotificationPermission = true,
                )
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "EventReminderPickerDialog (light)")

        composeRule.runOnUiThread { activePalette = darkPalette }
        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = false, label = "EventReminderPickerDialog (dark)")
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(sdk = [35], qualifiers = "night", application = TestLinkpointApp::class)
    fun themedBottomSheetFollowsLightPaletteEvenWhenOsDarkModeIsActive() {
        composeRule.setContent {
            LinkpointTheme(palette = lightPalette) {
                ThemedBottomSheet(
                    title = "Theme Studio",
                    onDismissRequest = {},
                    playTransitionSound = false,
                ) {
                    Text("Light sheet under OS dark mode")
                }
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedBottomSheet (light palette + OS night)")
    }

    @Test
    @Config(sdk = [35], qualifiers = "night", application = TestLinkpointApp::class)
    fun customLightThemeOverDarkBasePaletteSyncsLightBarsOnModalDialog() {
        val customLightTheme = CustomTheme(
            active = true,
            name = "Daylight Custom",
            colors = mapOf(
                "bg" to "#FAFAFA",
                "surf" to "#FFFFFF",
                "ink" to "#111111",
            ),
        )

        composeRule.setContent {
            LinkpointTheme(
                palette = darkPalette,
                customTheme = customLightTheme,
            ) {
                ThemedDialog(
                    title = "Custom Theme Preview",
                    onDismissRequest = {},
                    playTransitionSound = false,
                ) {
                    Text("Custom light theme dialog")
                }
            }
        }

        composeRule.waitForIdle()
        assertLatestModalWindowBars(expectedLight = true, label = "ThemedDialog (custom light theme + OS night)")
    }
}
