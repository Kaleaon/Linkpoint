package app.linkpoint.viewer.ui

import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.viewer.input.InputAxesState
import app.linkpoint.viewer.input.InputConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlanetInputControllerTest {

    @Test
    fun oneShotJumpLatchConsumesOnSingleTickWithoutThreads() {
        val controller = PlanetInputController()
        controller.triggerJump()

        assertTrue(controller.inputRef.get().jump)
        val firstTick = controller.consumeForTick()
        assertTrue("first tick should observe latched jump", firstTick.jump)

        val secondTick = controller.consumeForTick()
        assertFalse("second tick must not retrigger jump", secondTick.jump)
        assertFalse(controller.inputRef.get().jump)
    }

    @Test
    fun mergesTouchHoldPadsWithHardwareWorldInputAxes() {
        val controller = PlanetInputController()
        val config = InputConfig(turnSpeedRadPerSec = 2.0f)

        // Touch forward + hardware strafe left (moveStrafe = +1f => MoveInput.strafe = -1.0).
        controller.setForward(true)
        controller.setTurnLeft(true)
        controller.updateHardwareInput(
            axes = InputAxesState(
                moveForward = 0.5f,
                moveStrafe = 1.0f,
                moveUp = -1.0f,
                turnYaw = -0.5f,
                lookYaw = 0.5f,
                lookPitch = 0.5f,
            ),
            config = config,
        )

        val merged = controller.consumeForTick()
        assertEquals(1.0, merged.forward, 1e-6)
        assertEquals(-1.0, merged.strafe, 1e-6)
        // touchYawRate (+1.8) + turnYaw (-0.5 * 2.0 = -1.0) - lookYaw (0.5 * 2.2 = 1.1) = -0.3
        assertEquals(
            PLANET_TOUCH_TURN_RATE_RAD_PER_SEC - 1.0 - 0.5 * PLANET_LOOK_YAW_RATE_RAD_PER_SEC,
            merged.yawRate,
            1e-6,
        )
        assertEquals(0.5 * PLANET_LOOK_PITCH_RATE_RAD_PER_SEC, merged.pitchRate, 1e-6)
        assertFalse(merged.jump)
        assertTrue(merged.descend)
    }

    @Test
    fun opposingTouchPadsCancelAndResumeCleanly() {
        val controller = PlanetInputController()
        controller.setTurnLeft(true)
        assertEquals(PLANET_TOUCH_TURN_RATE_RAD_PER_SEC, controller.consumeForTick().yawRate, 1e-6)

        controller.setTurnRight(true)
        assertEquals(0.0, controller.consumeForTick().yawRate, 1e-6)

        controller.setTurnRight(false)
        assertEquals(PLANET_TOUCH_TURN_RATE_RAD_PER_SEC, controller.consumeForTick().yawRate, 1e-6)
    }

    @Test
    fun flyModeSupportsAscendDescendAndClearsOnDisable() {
        val controller = PlanetInputController()
        controller.setFly(true)
        controller.setDescend(true)

        val descending = controller.consumeForTick()
        assertTrue(descending.fly)
        assertTrue(descending.descend)
        assertFalse(descending.jump)

        controller.setDescend(false)
        controller.setAscend(true)
        val ascending = controller.consumeForTick()
        assertTrue(ascending.fly)
        assertTrue(ascending.jump)
        assertFalse(ascending.descend)

        // Disabling fly clears held ascend/descend so walking doesn't inherit stale fly holds.
        controller.setFly(false)
        val walking = controller.consumeForTick()
        assertFalse(walking.fly)
        assertFalse(walking.jump)
        assertFalse(walking.descend)
    }

    @Test
    fun hardwarePrimaryFireDrivesJumpAndFlightAscendUntilReleased() {
        val controller = PlanetInputController()

        controller.updateHardwareInput(
            axes = InputAxesState(primaryFire = true),
            config = InputConfig.DEFAULT,
        )
        assertTrue("PRIMARY_FIRE must set MoveInput.jump when grounded", controller.consumeForTick().jump)

        controller.setFly(true)
        val ascendingFirst = controller.consumeForTick()
        assertTrue("Holding PRIMARY_FIRE while flying must keep jump/ascend active", ascendingFirst.fly && ascendingFirst.jump)
        val ascendingSecond = controller.consumeForTick()
        assertTrue("Holding PRIMARY_FIRE across frames must keep ascend active", ascendingSecond.fly && ascendingSecond.jump)

        controller.updateHardwareInput(
            axes = InputAxesState(primaryFire = false),
            config = InputConfig.DEFAULT,
        )
        val released = controller.consumeForTick()
        assertTrue(released.fly)
        assertFalse("Releasing PRIMARY_FIRE must clear MoveInput.jump", released.jump)
    }

    @Test
    fun resetForPauseClearsInputRefAndHeldControls() {
        val controller = PlanetInputController()
        controller.setFly(true)
        controller.setForward(true)
        controller.setTurnLeft(true)
        controller.setLookUp(true)
        controller.setDescend(true)
        controller.triggerJump()
        controller.updateHardwareInput(
            axes = InputAxesState(moveForward = 1f, moveStrafe = -1f, moveUp = 1f, turnYaw = 1f),
            config = InputConfig.DEFAULT,
        )

        controller.resetForPause()

        assertEquals(MoveInput.NONE, controller.inputRef.get())
        val afterPause = controller.consumeForTick()
        assertEquals(0.0, afterPause.forward, 1e-9)
        assertEquals(0.0, afterPause.strafe, 1e-9)
        assertEquals(0.0, afterPause.yawRate, 1e-9)
        assertEquals(0.0, afterPause.pitchRate, 1e-9)
        assertFalse(afterPause.jump)
        assertFalse(afterPause.descend)
        assertTrue("fly toggle remains tracked for resume", afterPause.fly)
    }

    @Test
    fun planetScreenSourceHasNoUnmanagedJumpThreadAndClearsOnPause() {
        val direct = File("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt")
        val file = if (direct.exists()) direct else File("app/src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt")
        assertTrue("PlanetScreen.kt must exist", file.isFile)
        val source = file.readText()

        assertFalse("PlanetScreen must not spawn unmanaged Thread", "Thread {" in source)
        assertFalse("PlanetScreen must not call Thread.sleep", "Thread.sleep" in source)
        assertTrue("PlanetScreen must observe Lifecycle.Event.ON_PAUSE", "Lifecycle.Event.ON_PAUSE" in source)
        assertTrue("PlanetScreen must wire host.worldInput", "host.worldInput" in source)
        assertTrue("PlanetScreen must use ThemedHoldActionButton", "ThemedHoldActionButton(" in source)
        assertTrue("PlanetScreen must expose descend control tag", "\"planet_descend\"" in source)
    }
}
