package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.DofFocusMode
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w480dp-h1400dp")
class PhototoolsDofAutofocusComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dofDefaultsToAutoTracksLiveDistanceLocksInOneTapAndInitializesManualWithoutJump() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setBatterySaverEnabled(false)
        host.updateRenderBackendStatus(
            RenderBackendStatus(
                requestedBackend = RenderEngineBackend.FILAMENT,
                activeBackend = RenderEngineBackend.FILAMENT,
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
            ),
        )
        host.updateCinematicLook(CinematicLookSettings.DEFAULT)

        var liveDistance by mutableFloatStateOf(3.4f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = CameraRig(),
                    liveDofFocusDistanceMeters = liveDistance,
                )
            }
        }

        // Open Look tab and enable Depth of Field (Bokeh).
        val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_dof_switch").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Defaults to Auto mode: mode selector + live distance readout + Lock Focus + Aperture visible; manual slider hidden.
        assertEquals(DofFocusMode.AUTO, host.cinematicLook.value.dofFocusMode)
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_auto")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_locked").assertIsNotSelected().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_manual").assertIsNotSelected().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_dof_status_label")
            .performScrollTo()
            .assertTextEquals(app.getString(R.string.world_phototools_dof_target_distance))
        val _ = composeRule.onNodeWithTag("phototools_dof_distance_readout")
            .assertTextEquals(app.getString(R.string.world_phototools_dof_distance_meters, 3.4f))
        val _ = composeRule.onNodeWithTag("phototools_dof_lock_toggle")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("phototools_dof_focus").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("phototools_dof_aperture").performScrollTo().assertIsDisplayed()

        // One-tap Lock Focus freezes current live distance (3.4 m) and ignores subsequent camera motion.
        val _ = composeRule.onNodeWithTag("phototools_dof_lock_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(DofFocusMode.LOCKED, host.cinematicLook.value.dofFocusMode)
        assertEquals(3.4f, host.cinematicLook.value.dofFocusDistanceMeters, 1e-4f)
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_locked").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_dof_status_label")
            .assertTextEquals(app.getString(R.string.world_phototools_dof_locked_focus))

        liveDistance = 9.2f
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_dof_distance_readout")
            .assertTextEquals(app.getString(R.string.world_phototools_dof_distance_meters, 3.4f))
        composeRule.onNodeWithTag("phototools_dof_focus").assertDoesNotExist()

        // One-tap Unlock returns to Auto and resumes tracking live distance (9.2 m).
        val _ = composeRule.onNodeWithTag("phototools_dof_lock_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(DofFocusMode.AUTO, host.cinematicLook.value.dofFocusMode)
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_auto").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_dof_distance_readout")
            .assertTextEquals(app.getString(R.string.world_phototools_dof_distance_meters, 9.2f))

        // Switching to Manual reveals Focus Distance slider initialized to 9.2 m with no jump; Aperture stays visible.
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_manual").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(DofFocusMode.MANUAL, host.cinematicLook.value.dofFocusMode)
        assertEquals(9.2f, host.cinematicLook.value.dofFocusDistanceMeters, 1e-4f)
        val _ = composeRule.onNodeWithTag("phototools_dof_focus").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("phototools_dof_aperture").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun dofAutofocusControlsAreDisabledUnderBatterySaver() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setBatterySaverEnabled(true)
        host.updateCinematicLook(
            CinematicLookSettings(
                dofEnabled = true,
                dofFocusMode = DofFocusMode.AUTO,
                dofFocusDistanceMeters = 4.0f,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = CameraRig(),
                    liveDofFocusDistanceMeters = 5.5f,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("phototools_dof_mode_auto").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_locked").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("phototools_dof_mode_manual").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("phototools_dof_lock_toggle").performScrollTo().assertIsNotEnabled()
    }
}
