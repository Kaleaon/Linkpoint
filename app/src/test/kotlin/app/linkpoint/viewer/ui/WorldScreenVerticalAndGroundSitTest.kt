package app.linkpoint.viewer.ui

import android.view.KeyEvent
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.input.WorldInputController
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WorldScreenVerticalAndGroundSitTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relPath"),
            File("app/src/main/kotlin/$relPath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun holdDurationGuardSuppressesPulseAtOrAbove220ms() {
        assertTrue("Short tap (0ms) should trigger step pulse", shouldTriggerTapStepPulse(1_000L, 1_000L))
        assertTrue("Short tap (120ms) should trigger step pulse", shouldTriggerTapStepPulse(1_000L, 1_120L))
        assertTrue("Tap just under threshold (219ms) should trigger step pulse", shouldTriggerTapStepPulse(1_000L, 1_219L))
        assertFalse("Press at 220ms threshold must suppress trailing pulse", shouldTriggerTapStepPulse(1_000L, 1_220L))
        assertFalse("Sustained hold (500ms) must suppress trailing pulse", shouldTriggerTapStepPulse(1_000L, 1_500L))
        assertTrue("Missing press start timestamp falls back to tap pulse", shouldTriggerTapStepPulse(0L, 1_500L))
    }

    @Test
    fun sitOnGroundActionDefaultBindingDispatchAndSerialization() = runBlocking {
        val cfg = InputConfig.DEFAULT
        val chord = KeyChord(KeyEvent.KEYCODE_S, shift = true, alt = true)
        assertTrue(cfg.keyBindings[WorldAction.SIT_ON_GROUND]?.contains(chord) == true)
        assertEquals("Ground Sit", ControllerMappingLabels.shortActionLabel(WorldAction.SIT_ON_GROUND))

        val roundTrip = InputConfig.parse(cfg.serialize())
        assertTrue(roundTrip.keyBindings[WorldAction.SIT_ON_GROUND]?.contains(chord) == true)

        val controller = WorldInputController(cfg)
        controller.worldActive = true
        val received = ArrayList<WorldAction>()
        val job = launch {
            controller.actions.collect { received += it }
        }
        // Yield briefly so collector is subscribed before dispatching key event.
        kotlinx.coroutines.yield()
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true, alt = true))
        kotlinx.coroutines.yield()
        job.cancel()
        assertEquals(listOf(WorldAction.SIT_ON_GROUND), received)
    }

    @Test
    fun worldScreenVerticalControlsAndGroundSitContracts() {
        val src = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")

        // Requirement 1: touchUp must not gate upPressed / downPressed on fly/currentFly.
        assertFalse("touchUp must not gate upPressed on fly", src.contains("fly && upPressed && !downPressed"))
        assertFalse("touchUp must not gate downPressed on fly", src.contains("fly && downPressed && !upPressed"))
        assertFalse("touchUp must not gate upPressed on currentFly", src.contains("currentFly && upPressed && !downPressed"))
        assertFalse("touchUp must not gate downPressed on currentFly", src.contains("currentFly && downPressed && !upPressed"))
        assertTrue("touchUp must map upPressed directly", src.contains("upPressed && !downPressed -> 1"))
        assertTrue("touchUp must map downPressed directly", src.contains("downPressed && !upPressed -> -1"))

        // Requirement 2 & 3: Vertical buttons visible when standing or when seated with vertical
        // script controls captured, with context-aware labels, stable test tags, and 220ms hold-duration guard.
        assertTrue(
            "Vertical buttons must render inside if (shouldShowVerticalButtons(isSeated, scriptControls))",
            src.contains("if (shouldShowVerticalButtons(isSeated, scriptControls)) {"),
        )
        assertTrue(
            "Vertical label mode must resolve through shouldUseFlightVerticalLabels",
            src.contains("val useFlightLabels = shouldUseFlightVerticalLabels(isFlying, isSeated, scriptControls)"),
        )
        assertTrue(
            "Up/Jump context label must switch on useFlightLabels",
            src.contains("if (useFlightLabels) R.string.world_world_up else R.string.world_world_jump"),
        )
        assertTrue(
            "Down/Crouch context label must switch on useFlightLabels",
            src.contains("if (useFlightLabels) R.string.world_world_down else R.string.world_world_crouch"),
        )
        assertTrue("world_fly_up test tag must remain stable", src.contains("testTag = \"world_fly_up\""))
        assertTrue("world_fly_down test tag must remain stable", src.contains("testTag = \"world_fly_down\""))
        assertTrue("VerticalMovementButton must apply shouldTriggerTapStepPulse", src.contains("VerticalMovementButton("))

        // Requirement 7: Sit chip when !isGroundSitting && !isFlying, SIT_ON_GROUND handler guarded on !isGroundSitting, and seated sit actions unblocked.
        assertTrue(
            "WorldScreen must collect host.session.isGroundSitting",
            src.contains("val isGroundSitting by host.session.isGroundSitting.collectAsState()"),
        )
        assertTrue("Sit chip must be gated on !isGroundSitting && !isFlying", src.contains("if (!isGroundSitting && !isFlying) {"))
        assertTrue("Narrow Sit chip must be gated on !isGroundSitting && !isFlying", src.contains("val showSitChip = !isGroundSitting && !isFlying"))
        assertTrue("Sit chip must expose world_sit_ground_chip tag", src.contains(".testTag(\"world_sit_ground_chip\")"))
        assertTrue("WorldScreen must handle WorldAction.SIT_ON_GROUND", src.contains("WorldAction.SIT_ON_GROUND ->"))
        assertTrue(
            "SIT_ON_GROUND must guard on !host.session.isGroundSitting.value instead of !host.session.isSeated.value",
            src.contains("!host.session.isGroundSitting.value && host.session.sitOnGround()"),
        )
        assertTrue("WorldScreen must invoke host.session.sitOnGround()", src.contains("host.session.sitOnGround()"))

        val sheetSrc = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        val sheetStandIdx = sheetSrc.indexOf("testTag(\"world_action_stand\")")
        val sheetSitIdx = sheetSrc.indexOf("testTag(\"world_action_sit\")")
        assertTrue("WorldActionSheet must expose both world_action_stand and world_action_sit", sheetStandIdx > 0 && sheetSitIdx > sheetStandIdx)
        assertFalse(
            "WorldActionSheet must not hide world_action_sit behind else if when seated",
            sheetSrc.substring(sheetStandIdx, sheetSitIdx).contains("else if (targetId != null)"),
        )
        val dialogStandIdx = sheetSrc.indexOf("testTag(\"object_dialog_stand\")")
        val dialogSitIdx = sheetSrc.indexOf("testTag(\"object_dialog_sit\")")
        assertTrue("ObjectDetailsDialog must expose both object_dialog_stand and object_dialog_sit", dialogStandIdx > 0 && dialogSitIdx > dialogStandIdx)
        assertFalse(
            "ObjectDetailsDialog must not hide object_dialog_sit behind else if when seated",
            sheetSrc.substring(dialogStandIdx, dialogSitIdx).contains("else if (targetId != null)"),
        )
    }

    @Test
    fun flyChipGatingSyncsWithConnectionStateAndRlvaFlyLock() {
        // Connected and allowed -> enabled, not locked
        assertTrue(isFlyChipEnabled(isConnected = true, isFlying = false, rlvaCanFly = true))
        assertFalse(isFlyChipRlvaLocked(isFlying = false, rlvaCanFly = true))

        // Connected, grounded, and @fly=n -> disabled and RLVa-locked
        assertFalse(isFlyChipEnabled(isConnected = true, isFlying = false, rlvaCanFly = false))
        assertTrue(isFlyChipRlvaLocked(isFlying = false, rlvaCanFly = false))

        // Connected, already flying, and @fly=n applied mid-flight -> stays enabled so user can land
        assertTrue(isFlyChipEnabled(isConnected = true, isFlying = true, rlvaCanFly = false))
        assertFalse(isFlyChipRlvaLocked(isFlying = true, rlvaCanFly = false))

        // Disconnected -> always disabled regardless of flight or RLVa state
        assertFalse(isFlyChipEnabled(isConnected = false, isFlying = false, rlvaCanFly = true))
        assertFalse(isFlyChipEnabled(isConnected = false, isFlying = true, rlvaCanFly = true))
        assertFalse(isFlyChipEnabled(isConnected = false, isFlying = true, rlvaCanFly = false))
    }

    @Test
    fun standUpButtonGatingSyncsWithConnectionStateAndRlvaUnsitLock() {
        assertTrue(isStandUpButtonEnabled(isConnected = true, rlvaCanUnsit = true))
        assertFalse(isStandUpButtonEnabled(isConnected = true, rlvaCanUnsit = false))
        assertFalse(isStandUpButtonEnabled(isConnected = false, rlvaCanUnsit = true))
        assertFalse(isStandUpButtonEnabled(isConnected = false, rlvaCanUnsit = false))
    }

    @Test
    fun sitChipGatingSyncsWithConnectionStateAndRlvaLocks() {
        // Connected and allowed (standing or seated on an object) -> enabled, not locked
        assertTrue(isSitChipEnabled(isConnected = true, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true))
        assertFalse(isSitChipRlvaLocked(isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true))
        assertTrue(isSitChipEnabled(isConnected = true, isSeated = true, rlvaCanSitGround = true, rlvaCanUnsit = true))
        assertFalse(isSitChipRlvaLocked(isSeated = true, rlvaCanSitGround = true, rlvaCanUnsit = true))

        // Connected, standing, and @unsit=n -> stays enabled and unlocked (ground sit does not require unsitting)
        assertTrue(isSitChipEnabled(isConnected = true, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = false))
        assertFalse(isSitChipRlvaLocked(isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = false))

        // Connected, seated, and @unsit=n -> disabled and RLVa-locked
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = true, rlvaCanSitGround = true, rlvaCanUnsit = false))
        assertTrue(isSitChipRlvaLocked(isSeated = true, rlvaCanSitGround = true, rlvaCanUnsit = false))

        // Connected and @sit=n/@sitground=n -> disabled and RLVa-locked regardless of seated/unsit state
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = false, rlvaCanSitGround = false, rlvaCanUnsit = true))
        assertTrue(isSitChipRlvaLocked(isSeated = false, rlvaCanSitGround = false, rlvaCanUnsit = true))
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = true, rlvaCanSitGround = false, rlvaCanUnsit = true))
        assertTrue(isSitChipRlvaLocked(isSeated = true, rlvaCanSitGround = false, rlvaCanUnsit = true))
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = true, rlvaCanSitGround = false, rlvaCanUnsit = false))
        assertTrue(isSitChipRlvaLocked(isSeated = true, rlvaCanSitGround = false, rlvaCanUnsit = false))

        // Disconnected -> always disabled regardless of seated or RLVa state
        assertFalse(isSitChipEnabled(isConnected = false, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true))
        assertFalse(isSitChipEnabled(isConnected = false, isSeated = true, rlvaCanSitGround = true, rlvaCanUnsit = true))
        assertFalse(isSitChipEnabled(isConnected = false, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = false))
        assertFalse(isSitChipEnabled(isConnected = false, isSeated = true, rlvaCanSitGround = true, rlvaCanUnsit = false))
        assertFalse(isSitChipEnabled(isConnected = false, isSeated = false, rlvaCanSitGround = false, rlvaCanUnsit = true))

        // Airborne (flying, falling, or jumping) -> disabled, without RLVa lock state when RLVa allows ground sit
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true, isFlying = true))
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true, isFalling = true))
        assertFalse(isSitChipEnabled(isConnected = true, isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true, isJumping = true))
        assertFalse(isSitChipRlvaLocked(isSeated = false, rlvaCanSitGround = true, rlvaCanUnsit = true))
        assertTrue(isSitChipRlvaLocked(isSeated = false, rlvaCanSitGround = false, rlvaCanUnsit = true))
    }
}
