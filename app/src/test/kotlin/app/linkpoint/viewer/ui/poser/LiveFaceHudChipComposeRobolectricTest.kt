package app.linkpoint.viewer.ui.poser

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w480dp-h1400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveFaceHudChipComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liveFaceHudChipMeetsTouchTargetAndReflectsActiveCameraIndicator() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val state = mutableStateOf(LiveFacePuppeteerState())
        var toggles = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                LiveFaceHudChip(
                    state = state.value,
                    onToggle = {
                        toggles++
                        val nextActive = !state.value.isStreaming
                        state.value = state.value.copy(
                            userRequested = nextActive,
                            cameraActive = nextActive,
                            pauseReason = LiveFacePauseReason.NONE,
                        )
                    },
                )
            }
        }

        val chip = composeRule.onNodeWithTag("world_live_face_chip")
        val _ = chip.assertIsDisplayed()
        val _ = chip.assertHeightIsAtLeast(48.dp)
        val _ = chip.assertContentDescriptionEquals(context.getString(R.string.world_hud_live_face_inactive_cd))

        val _ = chip.performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggles)
        val _ = chip.assertContentDescriptionEquals(context.getString(R.string.world_hud_live_face_active_cd))

        val _ = chip.performClick()
        composeRule.waitForIdle()
        assertEquals(2, toggles)
        val _ = chip.assertContentDescriptionEquals(context.getString(R.string.world_hud_live_face_inactive_cd))
    }
}
