package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraRail
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.CameraBookmarkCodec
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PhototoolsCameraPresetUiComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun customNameInputSavesClearsTracksFocusAndCapsLength() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        for (existing in host.cameraBookmarks.value) {
            host.removeCameraBookmark(existing.name)
        }
        val rig = CameraRig().apply {
            yaw = 0.8f
            pitch = 0.2f
            distance = 3.5f
            fovDegrees = 50f
            rollDegrees = 5f
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                )
            }
        }

        composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("phototools_camera_preset_name_input")
        input.performScrollTo().assertIsDisplayed()
        input.performClick()
        composeRule.waitForIdle()
        assertTrue(
            "Focusing camera preset name field must set worldInput.textInputFocused",
            host.worldInput.textInputFocused,
        )

        input.performTextInput("  Golden  Hour  ")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("phototools_save_bookmark").performScrollTo().performClick()
        composeRule.waitForIdle()

        val saved = host.cameraBookmarks.value
        assertEquals(1, saved.size)
        assertEquals("Golden Hour", saved.single().name)
        assertEquals(50f, saved.single().fovDegrees, 0.001f)
        assertEquals(5f, saved.single().rollDegrees, 0.001f)

        // Field is cleared after saving; test MAX_NAME_LENGTH enforcement.
        input.performScrollTo().performTextInput("X".repeat(CameraBookmarkCodec.MAX_NAME_LENGTH + 15))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phototools_save_bookmark").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(2, host.cameraBookmarks.value.size)
        assertEquals(
            CameraBookmarkCodec.MAX_NAME_LENGTH,
            host.cameraBookmarks.value.last().name.length,
        )
    }

    @Test
    fun overwriteButtonUpdatesPoseWhilePreservingIdAndNameAndBlankSaveAvoidsCollision() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        for (existing in host.cameraBookmarks.value) {
            host.removeCameraBookmark(existing.name)
        }
        val rig = CameraRig().apply {
            yaw = 0.5f
            pitch = 0.1f
            distance = 4.0f
            fovDegrees = 60f
            rollDegrees = 0f
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                )
            }
        }

        composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()

        // Save two auto-named shots with blank input
        composeRule.onNodeWithTag("phototools_save_bookmark").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phototools_save_bookmark").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(2, host.cameraBookmarks.value.size)
        val shot1 = host.cameraBookmarks.value[0]
        val shot2 = host.cameraBookmarks.value[1]
        assertEquals("Shot #1 (60°, 0°)", shot1.name)
        assertEquals("Shot #2 (60°, 0°)", shot2.name)

        // Delete Shot #1, then save with whitespace-only input -> must not overwrite Shot #2
        composeRule.onNodeWithTag("phototools_delete_bookmark_${shot1.id}").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(shot2.name), host.cameraBookmarks.value.map { it.name })

        composeRule.onNodeWithTag("phototools_camera_preset_name_input")
            .performScrollTo()
            .performTextInput("   ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phototools_save_bookmark").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(2, host.cameraBookmarks.value.size)
        assertTrue(host.cameraBookmarks.value.any { it.id == shot2.id && it.name == shot2.name })

        // Update rig pose and tap overwrite on shot2
        rig.yaw = 2.1f
        rig.pitch = -0.25f
        rig.distance = 1.8f
        rig.fovDegrees = 35f
        rig.rollDegrees = -10f

        composeRule.onNodeWithTag("phototools_saved_bookmark_${shot2.id}")
            .performScrollTo()
            .assertTextContains(shot2.name)
        composeRule.onNodeWithTag("phototools_overwrite_bookmark_${shot2.id}")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val updated = host.cameraBookmarks.value.single { it.name == shot2.name }
        assertEquals(shot2.id, updated.id)
        assertEquals(2.1f, updated.yaw, 0.001f)
        assertEquals(-0.25f, updated.pitch, 0.001f)
        assertEquals(1.8f, updated.distance, 0.001f)
        assertEquals(35f, updated.fovDegrees, 0.001f)
        assertEquals(-10f, updated.rollDegrees, 0.001f)
    }

    @Test
    fun cameraRailBuilderCreatesSavesPreviewsAndRecordsRail() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        for (existing in host.cameraBookmarks.value) {
            host.removeCameraBookmark(existing.name)
        }
        for (existing in host.cameraRails.value) {
            host.removeCameraRail(existing.id)
        }
        val bm1 = CameraBookmark(id = "bm_start", name = "Start", yaw = 0f, pitch = 0.1f, distance = 4f)
        val bm2 = CameraBookmark(id = "bm_end", name = "End", yaw = 1.2f, pitch = 0.25f, distance = 2.5f)
        host.addCameraBookmark(bm1)
        host.addCameraBookmark(bm2)

        val rig = CameraRig()
        var previewedRail: CameraRail? = null
        var recordedRail: CameraRail? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                    onPreviewCameraRail = { previewedRail = it },
                    onRecordCameraRail = { recordedRail = it },
                )
            }
        }

        composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()

        // Select two keyframes from saved bookmarks
        composeRule.onNodeWithTag("phototools_rail_keyframe_bm_start").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phototools_rail_keyframe_bm_end").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Preview the rail -> switches to active playback with Stop button
        composeRule.onNodeWithTag("phototools_rail_preview").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, previewedRail?.keyframes?.size)
        composeRule.onNodeWithTag("phototools_rail_stop").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("phototools_rail_stop").performClick()
        composeRule.waitForIdle()

        // Record the rail
        composeRule.onNodeWithTag("phototools_rail_record").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, recordedRail?.keyframes?.size)
        assertTrue(recordedRail?.recordOnPlay == true)

        // Save the rail
        composeRule.onNodeWithTag("phototools_rail_save").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, host.cameraRails.value.size)
        assertEquals(2, host.cameraRails.value.single().keyframes.size)
    }
}
