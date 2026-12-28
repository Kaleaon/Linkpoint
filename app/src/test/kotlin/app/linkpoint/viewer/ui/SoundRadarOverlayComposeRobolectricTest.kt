package app.linkpoint.viewer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.SoundRadarBlip
import app.linkpoint.viewer.audio.SoundRadarBlipKind
import app.linkpoint.viewer.audio.SoundRadarMode
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SoundRadarOverlayComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun radarOverlayPassesTouchesThroughToUnderlyingViewportAndRespectsClearances() {
        var viewportClicks = 0
        val blipsFlow = MutableStateFlow(
            listOf(
                SoundRadarBlip(
                    id = "voice:1",
                    kind = SoundRadarBlipKind.VOICE,
                    azimuthRad = (PI / 2.0).toFloat(),
                    elevationRad = (PI / 3.0).toFloat(),
                    distanceMeters = 8f,
                    intensity = 0.8f,
                    label = "Alice",
                ),
                SoundRadarBlip(
                    id = "sound:2",
                    kind = SoundRadarBlipKind.OBJECT_SOUND,
                    azimuthRad = 0f,
                    elevationRad = -(PI / 3.0).toFloat(),
                    distanceMeters = 5f,
                    intensity = 0.6f,
                    label = "Fountain",
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(400.dp, 800.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("underlying_viewport")
                            .clickable { viewportClicks++ },
                    )
                    SoundRadarOverlay(
                        blipsFlow = blipsFlow,
                        visible = true,
                        hudTopClearance = 80.dp,
                        hudBottomClearance = 120.dp,
                        extraHudPadH = 12.dp,
                        extraHudPadTop = 10.dp,
                        extraHudPadBottom = 10.dp,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag(SOUND_RADAR_OVERLAY_TEST_TAG).assertIsDisplayed()
        val canvasNode = composeRule.onNodeWithTag(SOUND_RADAR_CANVAS_TEST_TAG).assertIsDisplayed()
        val canvasBounds = canvasNode.getUnclippedBoundsInRoot()

        assertTrue("Ring stays below top HUD clearance", canvasBounds.top >= 90.dp)
        assertTrue("Ring stays above bottom HUD clearance", canvasBounds.bottom <= 670.dp)
        assertTrue("Ring width is positive", canvasBounds.width >= 112.dp)
        assertTrue("Ring height matches width", canvasBounds.height == canvasBounds.width)

        // Clicking directly over the radar overlay must pass straight through to the 3D viewport
        val _ = composeRule.onNodeWithTag("underlying_viewport").performClick()
        assertEquals(1, viewportClicks)
    }

    @Test
    fun radarOverlayHidesCompletelyWhenVisibleIsFalse() {
        val blipsFlow = MutableStateFlow(emptyList<SoundRadarBlip>())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SoundRadarOverlay(
                    blipsFlow = blipsFlow,
                    visible = false,
                    hudTopClearance = 72.dp,
                    hudBottomClearance = 96.dp,
                )
            }
        }

        composeRule.onNodeWithTag(SOUND_RADAR_OVERLAY_TEST_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(SOUND_RADAR_CANVAS_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun azimuthToCanvasDegreesMapsFrontToTopAndRightToThreeOClock() {
        assertEquals(-90f, soundRadarAzimuthToCanvasDeg(0f), 1e-3f)
        assertEquals(0f, soundRadarAzimuthToCanvasDeg((PI / 2.0).toFloat()), 1e-3f)
        assertEquals(-180f, soundRadarAzimuthToCanvasDeg((-PI / 2.0).toFloat()), 1e-3f)
        assertEquals(90f, soundRadarAzimuthToCanvasDeg(PI.toFloat()), 1e-3f)
    }

    @Test
    fun modeSelectorRendersAccessibleChipsAndUpdatesSelectedMode() {
        var selected = SoundRadarMode.AUTO_WHEN_MUTED
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SoundRadarModeSelector(
                    selectedMode = selected,
                    onSelectMode = { selected = it },
                    tagPrefix = "test_radar_mode",
                    showSummary = true,
                )
            }
        }

        val offChip = composeRule.onNodeWithTag("test_radar_mode_off")
        val autoChip = composeRule.onNodeWithTag("test_radar_mode_auto")
        val alwaysChip = composeRule.onNodeWithTag("test_radar_mode_always")

        val _ = offChip.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = autoChip.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = alwaysChip.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val _ = alwaysChip.performClick()
        assertEquals(SoundRadarMode.ALWAYS_ON, selected)

        val _ = offChip.performClick()
        assertEquals(SoundRadarMode.OFF, selected)
    }
}
