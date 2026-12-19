package app.linkpoint.viewer.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose UI tests for opt-in precision controls on [ThemedLabeledSlider]
 * and [ThemedUndoRedoHeaderActions]: 48dp touch targets, TalkBack semantics, stepper clamping,
 * numeric entry validation, double-tap reset, and compact-mode preservation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PrecisionSliderComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun precisionSliderEnforces48dpTargetsSemanticsClampingAndDoubleTapReset() {
        var current by mutableFloatStateOf(119f)
        var finishedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Head Pitch",
                    value = current,
                    onValueChange = { current = it },
                    onValueChangeFinished = { finishedCount++ },
                    valueRange = -120f..120f,
                    unit = SliderValueUnit.DEGREES,
                    precisionStep = 1f,
                    defaultValue = 0f,
                    allowDirectInput = true,
                    testTagPrefix = "test_pitch",
                )
            }
        }

        val dec = composeRule.onNodeWithTag("test_pitch_step_dec")
        val inc = composeRule.onNodeWithTag("test_pitch_step_inc")
        val pill = composeRule.onNodeWithTag("test_pitch_value_pill")

        // 48dp touch targets
        val _ = dec.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsEnabled()
        val _ = inc.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsEnabled()
        val _ = pill.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        // TalkBack semantics on steppers and value pill
        val _ = dec.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Decrease Head Pitch")),
        )
        val _ = inc.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Increase Head Pitch")),
        )
        val _ = pill.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "119°"),
        )
        val _ = pill.assert(
            SemanticsMatcher("Has Reset custom action") { node ->
                node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
                    .any { it.label.contains("Reset") }
            },
        )

        // Increment to max (120°) -> + button disables at upper bound
        val _ = inc.performClick()
        composeRule.waitForIdle()
        assertEquals(120f, current, 0.001f)
        assertEquals(1, finishedCount)
        val _ = inc.assertIsNotEnabled()

        // Decrement by 1° -> 119°
        val _ = dec.performClick()
        composeRule.waitForIdle()
        assertEquals(119f, current, 0.001f)
        assertEquals(2, finishedCount)
        val _ = inc.assertIsEnabled()

        // Double-tap value pill resets to defaultValue (0°)
        val _ = pill.performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertEquals(0f, current, 0.001f)
        assertEquals(3, finishedCount)
    }

    @Test
    fun numericEntryDialogValidatesRangeAndAppliesPercentValue() {
        var current by mutableFloatStateOf(0.50f)
        var finishedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Torso Muscle",
                    value = current,
                    onValueChange = { current = it },
                    onValueChangeFinished = { finishedCount++ },
                    valueRange = 0f..1f,
                    unit = SliderValueUnit.PERCENT,
                    precisionStep = 0.01f,
                    defaultValue = 0.50f,
                    allowDirectInput = true,
                    testTagPrefix = "test_muscle",
                )
            }
        }

        // Open numeric entry dialog by tapping value pill (advance past double-tap timeout)
        val _ = composeRule.onNodeWithTag("test_muscle_value_pill").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("test_muscle_numeric_input")
        val confirm = composeRule.onNodeWithTag("test_muscle_numeric_confirm")
        val _ = input.assertIsDisplayed()

        // Enter out-of-range value -> shows validation error, does not mutate slider
        input.performTextClearance()
        input.performTextInput("150")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(0.50f, current, 0.001f)
        assertEquals(0, finishedCount)
        val _ = composeRule.onNodeWithText("Value must be between 0 and 100").assertIsDisplayed()

        // Enter valid percent "62" -> sets slider to 0.62f and closes dialog
        input.performTextClearance()
        input.performTextInput("62")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(0.62f, current, 0.001f)
        assertEquals(1, finishedCount)
    }

    @Test
    fun defaultSliderWithoutPrecisionOptionsPreservesCompactLayout() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Draw Distance",
                    value = 128f,
                    onValueChange = {},
                    valueRange = 32f..512f,
                    unit = SliderValueUnit.METERS,
                    testTagPrefix = "compact_slider",
                )
            }
        }

        composeRule.onNodeWithTag("compact_slider_step_dec").assertDoesNotExist()
        composeRule.onNodeWithTag("compact_slider_step_inc").assertDoesNotExist()
        composeRule.onNodeWithTag("compact_slider_value_pill").assertDoesNotExist()
    }

    @Test
    fun undoRedoHeaderActionsExpose48dpTouchTargetsAndEnabledStates() {
        var undoClicks = 0
        var redoClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedUndoRedoHeaderActions(
                    canUndo = true,
                    canRedo = false,
                    onUndo = { undoClicks++ },
                    onRedo = { redoClicks++ },
                    undoTestTag = "hdr_undo",
                    redoTestTag = "hdr_redo",
                )
            }
        }

        val undoBtn = composeRule.onNodeWithTag("hdr_undo")
        val redoBtn = composeRule.onNodeWithTag("hdr_redo")
        val _ = undoBtn.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsEnabled()
        val _ = redoBtn.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsNotEnabled()
        val _ = undoBtn.performClick()
        composeRule.waitForIdle()
        assertTrue(undoClicks == 1)
        assertEquals(0, redoClicks)
    }
}
