package app.linkpoint.viewer.ui

import app.linkpoint.viewer.data.JoystickHorizontalMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VirtualTouchJoystickContractTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun runRingRadiusMatchesExactPhysicalRunDetentBoundary() {
        val maxRadiusPx = 100f
        val ringRadius = VirtualJoystickMath.runRingRadiusPx(maxRadiusPx)
        assertEquals(maxRadiusPx * VirtualJoystickMath.DEFAULT_RUN_THRESHOLD, ringRadius, 1e-5f)

        // Just inside the drawn run ring -> walking, not running.
        val (justInside, _) = VirtualJoystickMath.resolve(
            dxPx = 0f,
            dyPx = -(ringRadius - 0.5f),
            maxRadiusPx = maxRadiusPx,
            horizontalMode = JoystickHorizontalMode.TURN,
        )
        assertEquals(1, justInside.forwardDir)
        assertFalse("Knob inside drawn run ring must not trigger runDetent", justInside.runDetent)

        // Right on the drawn run ring -> triggers runDetent.
        val (onRing, _) = VirtualJoystickMath.resolve(
            dxPx = 0f,
            dyPx = -ringRadius,
            maxRadiusPx = maxRadiusPx,
            horizontalMode = JoystickHorizontalMode.TURN,
        )
        assertEquals(1, onRing.forwardDir)
        assertTrue("Knob reaching drawn run ring must trigger runDetent", onRing.runDetent)
    }

    @Test
    fun joystickHoldsDynamicInputsViaRememberUpdatedStateAndResetsInFinally() {
        val joystick = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/VirtualTouchJoystick.kt")

        assertTrue("Must hold horizontalMode via rememberUpdatedState", joystick.contains("rememberUpdatedState(horizontalMode)"))
        assertTrue("Must hold maxRadiusPx via rememberUpdatedState", joystick.contains("rememberUpdatedState(maxRadiusPx)"))
        assertTrue("Must hold onStateChanged via rememberUpdatedState", joystick.contains("rememberUpdatedState(onStateChanged)"))
        assertTrue("Must use pointerInput(Unit) so mode/density changes do not cancel mid-drag", joystick.contains(".pointerInput(Unit)"))
        assertTrue("Must reset state inside finally block on gesture cancellation", joystick.contains("} finally {") && joystick.contains("currentOnStateChanged(TouchJoystickState.NEUTRAL)"))
        assertTrue("Must align runRingRadius to maxRadiusPx via runRingRadiusPx", joystick.contains("VirtualJoystickMath.runRingRadiusPx(maxRadiusPx)"))
    }

    @Test
    fun movementStyleToggleSitsInNonOverlappingTopStartSlotAboveMovementPad() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val padSection = world.substringAfter("Accessible >= 48dp Movement Pad").substringBefore("bottomSlots.camFlyAlignment")

        assertTrue(
            "Movement pad container must be a Column aligned via WorldHudSlotLayout bottomSlots",
            padSection.contains("Column(") &&
                padSection.contains("horizontalAlignment = bottomSlots.movementPadHorizontalAlignment") &&
                padSection.contains(".align(bottomSlots.movementPadAlignment)"),
        )
        assertTrue("Movement pad spacing must use LocalLinkpointLayout token", padSection.contains("LocalLinkpointLayout.current") && padSection.contains("layout.spacingUnit"))
        assertFalse("world_movement_style_toggle must not overlay joystick at Alignment.TopEnd", padSection.contains("Alignment.TopEnd"))

        val toggleIdx = padSection.indexOf("world_movement_style_toggle")
        val joystickIdx = padSection.indexOf("VirtualTouchJoystick(")
        assertTrue("world_movement_style_toggle must be placed above VirtualTouchJoystick in the Column", toggleIdx >= 0 && joystickIdx > toggleIdx)
        assertTrue("world_movement_style_toggle must preserve 48dp minimum touch target", padSection.contains("defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)"))
    }
}
