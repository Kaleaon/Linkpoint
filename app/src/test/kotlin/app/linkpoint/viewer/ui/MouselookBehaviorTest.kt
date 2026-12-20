package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.data.JoystickHorizontalMode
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

    @Test
    fun effectiveJoystickHorizontalModeForcesStrafeInMouselookWithoutMutatingPreference() {
        val persistedDefault = JoystickHorizontalMode.fromKey(null)
        assertEquals(JoystickHorizontalMode.TURN, persistedDefault)

        assertEquals(
            JoystickHorizontalMode.STRAFE,
            effectiveJoystickHorizontalMode(CameraMode.MOUSELOOK, persistedDefault),
        )
        assertEquals(
            JoystickHorizontalMode.STRAFE,
            effectiveJoystickHorizontalMode(CameraMode.MOUSELOOK, JoystickHorizontalMode.STRAFE),
        )

        for (mode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.FREE_PAN)) {
            assertEquals(
                JoystickHorizontalMode.TURN,
                effectiveJoystickHorizontalMode(mode, persistedDefault),
            )
            assertEquals(
                JoystickHorizontalMode.STRAFE,
                effectiveJoystickHorizontalMode(mode, JoystickHorizontalMode.STRAFE),
            )
        }
    }

    @Test
    fun touchJoystickAnalogDragInMouselookStrafesWithRunDetentAndZeroYaw() {
        val maxRadiusPx = 100f
        val effectiveMode = effectiveJoystickHorizontalMode(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN)
        assertEquals(JoystickHorizontalMode.STRAFE, effectiveMode)

        // Drag left past run threshold -> strafe +1, turn 0, runDetent true.
        val (leftStick, _) = VirtualJoystickMath.resolve(
            dxPx = -95f,
            dyPx = 0f,
            maxRadiusPx = maxRadiusPx,
            horizontalMode = effectiveMode,
        )
        assertEquals(1, leftStick.strafeDir)
        assertEquals(0f, leftStick.turnRate, 1e-5f)
        assertTrue(leftStick.runDetent)

        val leftResolved = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = leftStick,
            uiTurn = 0,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(1, leftResolved.strafe)
        assertEquals(0f, leftResolved.activeTurnRate, 1e-5f)
        assertEquals(0, leftResolved.turn)
        assertEquals(0, leftResolved.stepTurn)

        // Drag right past run threshold -> strafe -1, turn 0, runDetent true.
        val (rightStick, _) = VirtualJoystickMath.resolve(
            dxPx = 95f,
            dyPx = 0f,
            maxRadiusPx = maxRadiusPx,
            horizontalMode = effectiveMode,
        )
        assertEquals(-1, rightStick.strafeDir)
        assertEquals(0f, rightStick.turnRate, 1e-5f)
        assertTrue(rightStick.runDetent)

        val rightResolved = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = rightStick,
            uiTurn = 0,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(-1, rightResolved.strafe)
        assertEquals(0f, rightResolved.activeTurnRate, 1e-5f)
        assertEquals(0, rightResolved.turn)
        assertEquals(0, rightResolved.stepTurn)
    }

    @Test
    fun touchJoystickDiscreteStepsRemapToStrafeOnlyInMouselookForTurnPreference() {
        assertEquals(
            WorldAction.STRAFE_LEFT,
            resolveTouchJoystickDiscreteStep(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN, JoystickDirection.LEFT),
        )
        assertEquals(
            WorldAction.STRAFE_RIGHT,
            resolveTouchJoystickDiscreteStep(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN, JoystickDirection.RIGHT),
        )
        assertEquals(
            WorldAction.MOVE_FORWARD,
            resolveTouchJoystickDiscreteStep(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN, JoystickDirection.FORWARD),
        )
        assertEquals(
            WorldAction.MOVE_BACKWARD,
            resolveTouchJoystickDiscreteStep(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN, JoystickDirection.BACKWARD),
        )

        for (mode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.FREE_PAN)) {
            assertEquals(
                WorldAction.TURN_LEFT,
                resolveTouchJoystickDiscreteStep(mode, JoystickHorizontalMode.TURN, JoystickDirection.LEFT),
            )
            assertEquals(
                WorldAction.TURN_RIGHT,
                resolveTouchJoystickDiscreteStep(mode, JoystickHorizontalMode.TURN, JoystickDirection.RIGHT),
            )
            assertEquals(
                WorldAction.STRAFE_LEFT,
                resolveTouchJoystickDiscreteStep(mode, JoystickHorizontalMode.STRAFE, JoystickDirection.LEFT),
            )
            assertEquals(
                WorldAction.STRAFE_RIGHT,
                resolveTouchJoystickDiscreteStep(mode, JoystickHorizontalMode.STRAFE, JoystickDirection.RIGHT),
            )
        }
    }

    @Test
    fun dpadHoldsAndTapsStrafeInMouselookAndTurnOutsideMouselook() {
        // Held D-Pad Left / Right in Mouselook -> strafe +1 / -1, turn 0, activeTurnRate 0.
        val holdLeftMl = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = 1,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(1, holdLeftMl.strafe)
        assertEquals(0, holdLeftMl.turn)
        assertEquals(0f, holdLeftMl.activeTurnRate, 1e-5f)

        val holdRightMl = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = -1,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(-1, holdRightMl.strafe)
        assertEquals(0, holdRightMl.turn)
        assertEquals(0f, holdRightMl.activeTurnRate, 1e-5f)

        // D-Pad taps in Mouselook dispatch strafe pulses.
        assertEquals(WorldAction.STRAFE_LEFT, resolveDpadHorizontalTapAction(CameraMode.MOUSELOOK, isLeft = true))
        assertEquals(WorldAction.STRAFE_RIGHT, resolveDpadHorizontalTapAction(CameraMode.MOUSELOOK, isLeft = false))

        // In-flight stepTurn pulse when entering Mouselook remaps to strafe with zero yaw.
        val stepTurnInMl = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = 0,
            stepStrafe = 0,
            stepTurn = 1,
        )
        assertEquals(1, stepTurnInMl.strafe)
        assertEquals(0, stepTurnInMl.turn)
        assertEquals(0, stepTurnInMl.stepTurn)
        assertEquals(0f, stepTurnInMl.activeTurnRate, 1e-5f)

        // Outside Mouselook, D-Pad holds and taps turn the avatar as before.
        for (mode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.FREE_PAN)) {
            val holdLeft = resolveTouchHorizontalMovementForCameraMode(
                mode = mode,
                stick = TouchJoystickState.NEUTRAL,
                uiTurn = 1,
                stepStrafe = 0,
                stepTurn = 0,
            )
            assertEquals(0, holdLeft.strafe)
            assertEquals(1, holdLeft.turn)
            assertEquals(1f, holdLeft.activeTurnRate, 1e-5f)
            assertEquals(WorldAction.TURN_LEFT, resolveDpadHorizontalTapAction(mode, isLeft = true))
            assertEquals(WorldAction.TURN_RIGHT, resolveDpadHorizontalTapAction(mode, isLeft = false))
        }
    }

    @Test
    fun theaterModeDpadHoldsStrafeOutsideMouselookWhileStandardHudStaysTurnOnly() {
        for (mode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.FREE_PAN)) {
            // Standard HUD (theaterCockpitActive = false) stays Turn-only outside Mouselook even if STRAFE is preferred.
            val standardDpadStrafeActive = resolveDpadStrafeActive(
                theaterCockpitActive = false,
                mode = mode,
                preferredHorizontalMode = JoystickHorizontalMode.STRAFE,
            )
            assertFalse(standardDpadStrafeActive)
            val standardHoldLeft = resolveTouchHorizontalMovementForCameraMode(
                mode = mode,
                stick = TouchJoystickState.NEUTRAL,
                uiTurn = 1,
                stepStrafe = 0,
                stepTurn = 0,
                dpadStrafeActive = standardDpadStrafeActive,
            )
            assertEquals(0, standardHoldLeft.strafe)
            assertEquals(1, standardHoldLeft.turn)
            assertEquals(1f, standardHoldLeft.activeTurnRate, 1e-5f)

            // Theater Mode D-pad in STRAFE mode strafes with zero yaw rotation outside Mouselook.
            val theaterStrafeActive = resolveDpadStrafeActive(
                theaterCockpitActive = true,
                mode = mode,
                preferredHorizontalMode = JoystickHorizontalMode.STRAFE,
            )
            assertTrue(theaterStrafeActive)
            val holdLeftStrafe = resolveTouchHorizontalMovementForCameraMode(
                mode = mode,
                stick = TouchJoystickState.NEUTRAL,
                uiTurn = 1,
                stepStrafe = 0,
                stepTurn = 0,
                dpadStrafeActive = theaterStrafeActive,
            )
            assertEquals(1, holdLeftStrafe.strafe)
            assertEquals(0, holdLeftStrafe.turn)
            assertEquals(0f, holdLeftStrafe.activeTurnRate, 1e-5f)

            val holdRightStrafe = resolveTouchHorizontalMovementForCameraMode(
                mode = mode,
                stick = TouchJoystickState.NEUTRAL,
                uiTurn = -1,
                stepStrafe = 0,
                stepTurn = 0,
                dpadStrafeActive = theaterStrafeActive,
            )
            assertEquals(-1, holdRightStrafe.strafe)
            assertEquals(0, holdRightStrafe.turn)
            assertEquals(0f, holdRightStrafe.activeTurnRate, 1e-5f)

            // Mid-hold toggle back to TURN remaps immediately to turning with zero strafe.
            val theaterTurnActive = resolveDpadStrafeActive(
                theaterCockpitActive = true,
                mode = mode,
                preferredHorizontalMode = JoystickHorizontalMode.TURN,
            )
            assertFalse(theaterTurnActive)
            val midHoldTurn = resolveTouchHorizontalMovementForCameraMode(
                mode = mode,
                stick = TouchJoystickState.NEUTRAL,
                uiTurn = 1,
                stepStrafe = 0,
                stepTurn = 0,
                dpadStrafeActive = theaterTurnActive,
            )
            assertEquals(0, midHoldTurn.strafe)
            assertEquals(1, midHoldTurn.turn)
            assertEquals(1f, midHoldTurn.activeTurnRate, 1e-5f)

            // Virtual joystick strafe still takes precedence over D-pad strafe when both are active.
            val activeStrafeStick = TouchJoystickState(
                active = true,
                strafeDir = -1,
            )
            val stickPrecedence = resolveTouchHorizontalMovementForCameraMode(
                mode = mode,
                stick = activeStrafeStick,
                uiTurn = 1,
                stepStrafe = 0,
                stepTurn = 0,
                dpadStrafeActive = theaterStrafeActive,
            )
            assertEquals(-1, stickPrecedence.strafe)
            assertEquals(0, stickPrecedence.turn)
            assertEquals(0f, stickPrecedence.activeTurnRate, 1e-5f)
        }
    }

    @Test
    fun midPressCameraModeTransitionsImmediatelyRemapWithoutStuckStates() {
        // 1) Touch joystick held left in ORBIT (TURN mode) -> emits turnRate = +1f.
        val (orbitStick, _) = VirtualJoystickMath.resolve(
            dxPx = -95f,
            dyPx = 0f,
            maxRadiusPx = 100f,
            horizontalMode = effectiveJoystickHorizontalMode(CameraMode.ORBIT, JoystickHorizontalMode.TURN),
        )
        assertEquals(0, orbitStick.strafeDir)
        assertTrue(orbitStick.turnRate > 0.9f)
        assertFalse(orbitStick.runDetent)

        val tickOrbit = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.ORBIT,
            stick = orbitStick,
            uiTurn = 0,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(0, tickOrbit.strafe)
        assertEquals(1, tickOrbit.turn)
        assertEquals(orbitStick.turnRate, tickOrbit.activeTurnRate, 1e-5f)

        // Immediately on entering MOUSELOOK (even before joystick re-emits), movement tick remaps turnRate -> strafe.
        val tickEnterMouselookBeforeReemit = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = orbitStick,
            uiTurn = 0,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(1, tickEnterMouselookBeforeReemit.strafe)
        assertEquals(0, tickEnterMouselookBeforeReemit.turn)
        assertEquals(0f, tickEnterMouselookBeforeReemit.activeTurnRate, 1e-5f)

        // After joystick re-resolves for MOUSELOOK effective mode, strafeDir and runDetent are active.
        val (mlStick, _) = VirtualJoystickMath.resolve(
            dxPx = -95f,
            dyPx = 0f,
            maxRadiusPx = 100f,
            horizontalMode = effectiveJoystickHorizontalMode(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN),
        )
        assertEquals(1, mlStick.strafeDir)
        assertEquals(0f, mlStick.turnRate, 1e-5f)
        assertTrue(mlStick.runDetent)

        // Exiting MOUSELOOK back to ORBIT while still holding D-Pad Left immediately restores turn and clears strafe.
        val dpadEnterMl = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.MOUSELOOK,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = 1,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(1, dpadEnterMl.strafe)
        assertEquals(0, dpadEnterMl.turn)

        val dpadExitMl = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.ORBIT,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = 1,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(0, dpadExitMl.strafe)
        assertEquals(1, dpadExitMl.turn)
        assertEquals(1f, dpadExitMl.activeTurnRate, 1e-5f)

        // Releasing clears all outputs with zero stuck state.
        val released = resolveTouchHorizontalMovementForCameraMode(
            mode = CameraMode.ORBIT,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = 0,
            stepStrafe = 0,
            stepTurn = 0,
        )
        assertEquals(0, released.strafe)
        assertEquals(0, released.turn)
        assertEquals(0f, released.activeTurnRate, 1e-5f)
    }

    @Test
    fun joystickTalkBackSemanticsReportStrafeInMouselookAndTurnOutside() {
        val labels = VirtualJoystickActionLabels(
            moveForward = "Move forward",
            moveBackward = "Move backward",
            turnLeft = "Turn left",
            turnRight = "Turn right",
            strafeLeft = "Strafe left",
            strafeRight = "Strafe right",
            switchToDpad = "Switch to D-Pad",
        )

        val mouselookConfig = SemanticsConfiguration()
        VirtualJoystickAccessibility.buildJoystickSemantics(
            contentDescription = "Joystick strafe",
            stateDescription = "Neutral",
            horizontalMode = effectiveJoystickHorizontalMode(CameraMode.MOUSELOOK, JoystickHorizontalMode.TURN),
            labels = labels,
            onStepDirection = {},
        ).invoke(mouselookConfig)
        val mouselookActions = mouselookConfig[SemanticsActions.CustomActions].map { it.label }
        assertTrue("Strafe left" in mouselookActions)
        assertTrue("Strafe right" in mouselookActions)
        assertFalse("Turn left" in mouselookActions)
        assertFalse("Turn right" in mouselookActions)

        val orbitConfig = SemanticsConfiguration()
        VirtualJoystickAccessibility.buildJoystickSemantics(
            contentDescription = "Joystick turn",
            stateDescription = "Neutral",
            horizontalMode = effectiveJoystickHorizontalMode(CameraMode.ORBIT, JoystickHorizontalMode.TURN),
            labels = labels,
            onStepDirection = {},
        ).invoke(orbitConfig)
        val orbitActions = orbitConfig[SemanticsActions.CustomActions].map { it.label }
        assertTrue("Turn left" in orbitActions)
        assertTrue("Turn right" in orbitActions)
        assertFalse("Strafe left" in orbitActions)
        assertFalse("Strafe right" in orbitActions)
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app/$relPath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }
}
