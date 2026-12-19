package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class MouselookBehaviorTest {

    @Test
    fun holdingAOrDInMouselookRemapsTurnToStrafeWithoutTurningCamera() {
        // Holding A (turnYaw = +1f) in Mouselook dispatches strafe = +1 and turn = 0.
        val leftRemap = remapHardwareMoveAxesForCameraMode(
            mode = CameraMode.MOUSELOOK,
            moveStrafe = 0f,
            turnYaw = 1f,
        )
        assertEquals(1f, leftRemap.strafeAxis, 1e-5f)
        assertEquals(0f, leftRemap.turnAxis, 1e-5f)
        assertEquals(0f, remapHardwareTurnRateForCameraMode(CameraMode.MOUSELOOK, 1f), 1e-5f)

        // Holding D (turnYaw = -1f) in Mouselook dispatches strafe = -1 and turn = 0.
        val rightRemap = remapHardwareMoveAxesForCameraMode(
            mode = CameraMode.MOUSELOOK,
            moveStrafe = 0f,
            turnYaw = -1f,
        )
        assertEquals(-1f, rightRemap.strafeAxis, 1e-5f)
        assertEquals(0f, rightRemap.turnAxis, 1e-5f)
        assertEquals(0f, remapHardwareTurnRateForCameraMode(CameraMode.MOUSELOOK, -1f), 1e-5f)

        // In ORBIT mode, A/D continue to turn rather than strafe.
        val orbitRemap = remapHardwareMoveAxesForCameraMode(
            mode = CameraMode.ORBIT,
            moveStrafe = 0f,
            turnYaw = 1f,
        )
        assertEquals(0f, orbitRemap.strafeAxis, 1e-5f)
        assertEquals(1f, orbitRemap.turnAxis, 1e-5f)
        assertEquals(1f, remapHardwareTurnRateForCameraMode(CameraMode.ORBIT, 1f), 1e-5f)

        // Right-stick / touch drag still rotates camera heading normally in Mouselook.
        val rig = CameraRig()
        rig.toggleMouselook(avatarYaw = 0f)
        rig.handleTouchDrag(deltaXPx = -80f, deltaYPx = 0f)
        val step = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = 0f,
            lastDispatchedAvatarYaw = 0f,
            hasMovementInput = true,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(step.shouldDispatch)
        assertEquals(rig.yaw, step.avatarYaw, 1e-4f)
        assertEquals(0, step.effectiveTurn)
        assertTrue(step.headingChangedFromCamera)
    }

    @Test
    fun tappingTurnActionsRemapsToStrafeOnlyInMouselook() {
        assertEquals(
            WorldAction.STRAFE_LEFT,
            remapHardwareMovementPulseForCameraMode(CameraMode.MOUSELOOK, WorldAction.TURN_LEFT),
        )
        assertEquals(
            WorldAction.STRAFE_RIGHT,
            remapHardwareMovementPulseForCameraMode(CameraMode.MOUSELOOK, WorldAction.TURN_RIGHT),
        )
        assertEquals(
            WorldAction.STRAFE_LEFT,
            remapHardwareMovementPulseForCameraMode(CameraMode.MOUSELOOK, WorldAction.STRAFE_LEFT),
        )
        assertEquals(
            WorldAction.MOVE_FORWARD,
            remapHardwareMovementPulseForCameraMode(CameraMode.MOUSELOOK, WorldAction.MOVE_FORWARD),
        )

        for (mode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.FREE_PAN)) {
            assertEquals(
                WorldAction.TURN_LEFT,
                remapHardwareMovementPulseForCameraMode(mode, WorldAction.TURN_LEFT),
            )
            assertEquals(
                WorldAction.TURN_RIGHT,
                remapHardwareMovementPulseForCameraMode(mode, WorldAction.TURN_RIGHT),
            )
            assertEquals(
                WorldAction.STRAFE_LEFT,
                remapHardwareMovementPulseForCameraMode(mode, WorldAction.STRAFE_LEFT),
            )
            assertEquals(
                WorldAction.MOVE_FORWARD,
                remapHardwareMovementPulseForCameraMode(mode, WorldAction.MOVE_FORWARD),
            )
        }

        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val movementPulsesBlock = worldScreen
            .substringAfter("host.worldInput.movementPulses.collect")
            .substringBefore("host.worldInput.actions.collect")
        assertTrue(
            "WorldScreen movementPulses collector must remap actions through remapHardwareMovementPulseForCameraMode",
            movementPulsesBlock.contains("remapHardwareMovementPulseForCameraMode(renderer.cameraRig.mode, action)"),
        )
    }

    @Test
    fun sharedCoordinatorEyeOffsetMatchesMonoAndStereoMouselookEyeZAcrossPostures() {
        val scene = SceneStore()
        val avatarId = UUID.randomUUID()
        val avatar = SimObject(
            localId = 42L,
            fullId = avatarId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            scale = Vec3(0.45f, 0.6f, 2.09f), // 1.1x rest height
        )
        scene.putForTest(avatar)
        scene.setAvatarHoverHeight(avatarId, 0.12f)

        val filamentCoordinator = SharedAvatarPoseCoordinator()
        val glesCoordinator = SharedAvatarPoseCoordinator()

        for (seated in listOf(false, true)) {
            val expectedMotion = if (seated) AvatarMotionPose.SIT else AvatarMotionPose.STAND
            val expectedOffset = AvatarRig.eyeOffsetZ(2.09f, hoverZ = 0.12f, motion = expectedMotion)
            val filamentOffset = filamentCoordinator.eyeOffsetZ(avatar, scene, isSeated = seated)
            val glesOffset = glesCoordinator.eyeOffsetZ(avatar, scene, isSeated = seated)
            assertEquals(expectedOffset, filamentOffset, 1e-5f)
            assertEquals(filamentOffset, glesOffset, 1e-5f)

            val rig = CameraRig().apply { toggleMouselook(avatarYaw = 0f) }
            val mono = rig.resolveMono(avatar.position, avatarEyeHeight = filamentOffset)
            val (left, right) = rig.resolveStereoEyes(avatar.position, avatarEyeHeight = glesOffset)
            assertEquals(avatar.position.z + expectedOffset, mono.eye.z, 1e-4f)
            assertEquals(mono.eye.z, left.eye.z, 1e-4f)
            assertEquals(mono.eye.z, right.eye.z, 1e-4f)
        }
    }

    @Test
    fun filamentAndGlesRenderersWireParametricEyeHeightWithoutGlesHack() {
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val quickPrefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")

        assertFalse(
            "GlesWorldRenderer must not add the legacy + 0.6f offset to targetZ",
            glesRenderer.contains("pos.z + 0.6f"),
        )
        assertTrue(
            "WorldRenderer must pass avatarEyeHeight to resolveMono",
            worldRenderer.contains("cameraRig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)"),
        )
        assertTrue(
            "WorldRenderer must pass avatarEyeHeight to resolveStereoEyes",
            worldRenderer.contains("avatarEyeHeight = lastAvatarEyeHeight"),
        )
        assertTrue(
            "GlesWorldRenderer must pass avatarEyeHeight to resolveMono",
            glesRenderer.contains("cameraRig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)"),
        )
        assertTrue(
            "GlesWorldRenderer must pass avatarEyeHeight to resolveStereoEyes",
            glesRenderer.contains("avatarEyeHeight = lastAvatarEyeHeight"),
        )
        assertTrue(
            "WorldRenderer must update sit frame before resolveMono",
            worldRenderer.indexOf("cameraRig.updateSitFrame(") in 0 until
                worldRenderer.indexOf("cameraRig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)"),
        )
        assertTrue(
            "GlesWorldRenderer must update sit frame before resolveMono",
            glesRenderer.indexOf("cameraRig.updateSitFrame(") in 0 until
                glesRenderer.indexOf("cameraRig.resolveMono(avatarPos, avatarEyeHeight = eyeHeight)"),
        )
        assertTrue(
            "WorldScreen TOGGLE_MOUSELOOK must pass host.session.bodyYawRadians",
            worldScreen.contains("renderer.cameraRig.toggleMouselook(host.session.bodyYawRadians)"),
        )
        assertTrue(
            "WorldScreen Cam bottom sheet must expose world_cam_mode_mouselook instead of duplicating presets in QuickPrefsDrawer",
            worldScreen.contains("world_cam_mode_mouselook") &&
                !quickPrefs.contains("applyQuickCameraPreset"),
        )
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app/$relPath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }
}
