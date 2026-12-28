package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.FollowCamParams
import app.linkpoint.core.scene.Vec3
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PhototoolsCameraModeComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mouselookChipClearsSnapAndGyroOffsetsAndAlignsSteeringHeading() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val avatarYaw = host.session.bodyYawRadians
        val rig = CameraRig()
        rig.snapToPreset(CameraSnapPreset.SHOULDER, avatarYaw = avatarYaw)
        rig.beginGyroViewfinder()
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.4f, deltaPitchRad = 0.1f)
        assertEquals(CameraSnapPreset.SHOULDER.yawOffsetRad, rig.lockedYawOffset, 1e-5f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(CameraRig.wrapAngle(avatarYaw), rig.yaw, 1e-4f)

        val step = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = avatarYaw,
            lastDispatchedAvatarYaw = avatarYaw,
            hasMovementInput = true,
            explicitTurn = 0,
            stateChanged = true,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertEquals(rig.yaw, step.avatarYaw, 1e-4f)

        // Re-tapping active Mouselook chip stays in Mouselook (idempotent).
        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").assertIsSelected()
    }

    @Test
    fun followChipSuspendsActiveScriptedFollowCam() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val avatarPos = Vec3(128f, 128f, 25f)
        val eyeHeight = 1.62f
        val rig = CameraRig()
        rig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = UUID.randomUUID(),
                active = true,
                explicitPosition = Vec3(145f, 128f, 28f),
                explicitPositionSeq = 1L,
                explicitFocus = Vec3(128f, 128f, 26f),
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
            ),
        )
        rig.stepFollowCam(0.016f, avatarPos, eyeHeight, avatarHeadingRad = 0f)
        assertEquals(145f, rig.resolveMono(avatarPos, eyeHeight).eye.x, 1e-2f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("phototools_cam_orbit").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(CameraMode.ORBIT, rig.mode)
        val _ = composeRule.onNodeWithTag("phototools_cam_orbit").assertIsSelected()
        assertTrue(
            "Tapping Follow chip must suspend scripted FollowCam",
            rig.resolveMono(avatarPos, eyeHeight).eye.x < avatarPos.x,
        )
    }

    @Test
    fun modeChipsStaySynchronizedUnderRlvaRestrictionsAndExternalModeChanges() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val rig = CameraRig()
        rig.applyDistanceLimits(minMeters = 3f, maxMeters = null, allowCameraUnlock = false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_cam_orbit").assertIsSelected()

        // Tapping blocked decoupled or mouselook chips keeps ORBIT selected.
        val _ = composeRule.onNodeWithTag("phototools_cam_focus").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CameraMode.ORBIT, rig.mode)
        val _ = composeRule.onNodeWithTag("phototools_cam_orbit").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_cam_focus").assertIsNotSelected()

        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CameraMode.ORBIT, rig.mode)
        val _ = composeRule.onNodeWithTag("phototools_cam_orbit").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").assertIsNotSelected()

        // External RLVa change forcing mouselook updates chip highlight reactively via modeFlow.
        composeRule.runOnIdle {
            rig.applyDistanceLimits(minMeters = null, maxMeters = 0f, allowCameraUnlock = true)
        }
        composeRule.waitForIdle()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_cam_orbit").assertIsNotSelected()

        // Lift RLVa restrictions and verify external selectMode updates Phototools chips reactively.
        composeRule.runOnIdle {
            rig.applyDistanceLimits(minMeters = null, maxMeters = null, allowCameraUnlock = true)
            rig.selectMode(CameraMode.FREE_PAN)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_cam_free_pan").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_cam_mouselook").assertIsNotSelected()
    }
}
