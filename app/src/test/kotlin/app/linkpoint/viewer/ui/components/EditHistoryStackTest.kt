package app.linkpoint.viewer.ui.components

import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.ViewerHostAvatarPoserController
import app.linkpoint.viewer.ui.AppearanceDraftController
import app.linkpoint.viewer.ui.nudgeAxisDecimal
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class EditHistoryStackTest {

    @Test
    fun pushUndoRedoAndTruncateRedoBranchOnNewEdit() {
        val stack = EditHistoryStack<Int>(maxCapacity = 5)
        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)
        assertNull(stack.undo())
        assertNull(stack.redo())

        stack.push(0)
        assertFalse("Single baseline entry cannot undo", stack.canUndo)
        assertFalse(stack.canRedo)

        stack.push(1)
        stack.push(2)
        stack.push(3)
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)
        assertEquals(3, stack.undoCount)

        assertEquals(2, stack.undo())
        assertEquals(3, stack.nextRedo)
        assertEquals(1, stack.undo())
        assertEquals(2, stack.nextRedo)
        assertTrue(stack.canUndo)
        assertTrue(stack.canRedo)
        assertEquals(1, stack.undoCount)
        assertEquals(2, stack.redoCount)

        // Redo restores forward branch.
        assertEquals(2, stack.redo())
        assertEquals(3, stack.nextRedo)
        assertEquals(1, stack.redoCount)

        // Pushing a new edit truncates the remaining redo branch (3).
        stack.push(99)
        assertFalse("New edit must truncate redo branch", stack.canRedo)
        assertNull(stack.nextRedo)
        assertEquals(0, stack.redoCount)
        assertEquals(99, stack.current)
        assertEquals(2, stack.undo())
        assertEquals(1, stack.undo())
        assertEquals(0, stack.undo())
        assertFalse(stack.canUndo)
    }

    @Test
    fun capacityEvictionRetainsAtLeastFiftyHistorySteps() {
        val stack = EditHistoryStack<Int>()
        assertEquals(50, stack.maxCapacity)
        for (i in 0..60) {
            stack.push(i)
        }
        assertEquals(50, stack.undoCount)
        var last = stack.current
        var stepsUndone = 0
        while (stack.canUndo) {
            last = stack.undo()
            stepsUndone++
        }
        assertEquals(50, stepsUndone)
        assertEquals("Oldest entries (0..9) should have been evicted", 10, last)

        var stepsRedone = 0
        while (stack.canRedo) {
            last = stack.redo()
            stepsRedone++
        }
        assertEquals(50, stepsRedone)
        assertEquals(60, last)

        stack.clear()
        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)
        assertNull(stack.current)
    }

    @Test
    fun recordTransitionSeedsDivergentBeforeSnapshotOnNonEmptyStack() {
        val stack = EditHistoryStack<String>(maxCapacity = 10)
        stack.recordTransition("A", "B")
        assertEquals("B", stack.current)
        assertEquals(1, stack.undoCount)

        // Consecutive non-divergent transition pushes only `after`.
        stack.recordTransition("B", "C")
        assertEquals("C", stack.current)
        assertEquals(2, stack.undoCount)

        // Out-of-history mutation changes state from "C" to "C_mirrored", then next edit goes to "D".
        stack.recordTransition("C_mirrored", "D")
        assertEquals("D", stack.current)
        assertEquals(4, stack.undoCount)

        // First undo restores divergent `before` ("C_mirrored").
        assertEquals("C_mirrored", stack.undo())
        // Second undo restores the prior snapshot ("C").
        assertEquals("C", stack.undo())
        assertEquals("B", stack.undo())
        assertEquals("A", stack.undo())
        assertFalse(stack.canUndo)

        // Redo walks forward through all states including both "C" and "C_mirrored".
        assertEquals("B", stack.redo())
        assertEquals("C", stack.redo())
        assertEquals("C_mirrored", stack.redo())
        assertEquals("D", stack.redo())
        assertFalse(stack.canRedo)
    }

    @Test
    fun recordTransitionDivergentTruncatesRedoBranchAndRespectsCapacity() {
        val stack = EditHistoryStack<String>(maxCapacity = 3)
        stack.recordTransition("A", "B")
        stack.recordTransition("B", "C")
        assertEquals("B", stack.undo())
        assertTrue(stack.canRedo)

        // Divergent transition truncates redo branch ("C") and seeds "B_alt" before "D".
        stack.recordTransition("B_alt", "D")
        assertFalse("Divergent transition must truncate redo branch", stack.canRedo)
        assertEquals("D", stack.current)
        assertEquals(3, stack.undoCount)

        // On a full stack (maxCapacity = 3, entries = [A, B, B_alt, D]), another divergent
        // transition pushes 2 snapshots and evicts oldest entries to keep undoCount <= maxCapacity.
        stack.recordTransition("D_alt", "E")
        assertEquals(3, stack.undoCount)
        assertEquals("D_alt", stack.undo())
        assertEquals("D", stack.undo())
        assertEquals("B_alt", stack.undo())
        assertFalse("Oldest entries must be evicted to preserve maxCapacity", stack.canUndo)
    }

    @Test
    fun poserControllerCoalescesSliderDragIntoOneHistoryStepAndSupportsUndoRedo() {
        val poseFlow = MutableStateFlow(AvatarPoseState.INACTIVE)
        val presetsFlow = MutableStateFlow<List<PosePreset>>(emptyList())
        val controller = ViewerHostAvatarPoserController(
            poseState = poseFlow,
            customPosePresets = presetsFlow,
            saveCustomPresetsJson = {},
        )

        assertFalse(controller.canUndo.value)
        assertFalse(controller.canRedo.value)

        // Simulate a 10-frame slider drag on mHead pitch without releasing yet.
        for (deg in 1..10) {
            controller.setAvatarPoseBone("mHead", BoneRotationDeg(pitchDeg = deg.toFloat()))
        }
        assertFalse("Intermediate drag frames must not push history before release", controller.canUndo.value)

        // Release slider -> commits exactly ONE history step.
        controller.commitAvatarPoseEdit()
        assertTrue(controller.canUndo.value)
        assertFalse(controller.canRedo.value)
        assertEquals(10f, poseFlow.value.rotations["mHead"]?.pitchDeg ?: 0f, 0.001f)

        // Apply a built-in pose preset -> second history step.
        val preset = AvatarPoser.BUILT_IN_PRESETS.first()
        controller.applyPosePreset(preset)
        assertEquals(preset.name, poseFlow.value.activePresetName)

        // Undo reverts the preset back to the 10-degree head pitch pose.
        assertTrue(controller.undoAvatarPose())
        assertEquals(10f, poseFlow.value.rotations["mHead"]?.pitchDeg ?: 0f, 0.001f)
        assertTrue(controller.canUndo.value)
        assertTrue(controller.canRedo.value)

        // Second undo restores the initial inactive pose (proving the 10 drag frames were 1 step).
        assertTrue(controller.undoAvatarPose())
        assertEquals(AvatarPoseState.INACTIVE, poseFlow.value)
        assertFalse(controller.canUndo.value)

        // Redo walks forward through both steps.
        assertTrue(controller.redoAvatarPose())
        assertEquals(10f, poseFlow.value.rotations["mHead"]?.pitchDeg ?: 0f, 0.001f)
        assertTrue(controller.redoAvatarPose())
        assertEquals(preset.name, poseFlow.value.activePresetName)
        assertFalse(controller.canRedo.value)

        // Reset bone and reset all each record undoable steps.
        controller.resetAvatarPose()
        assertEquals(AvatarPoseState.INACTIVE, poseFlow.value)
        assertTrue(controller.undoAvatarPose())
        assertEquals(preset.name, poseFlow.value.activePresetName)
    }

    @Test
    fun bodyShapeControllerCoalescesDragAndClearsHistoryOnlyOnGridSyncOrAvatarSwitch() {
        val avatarA = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val avatarB = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val torsoSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_TORSO_LENGTH }
        val initialParams = VisualParams.defaultParams()
        val appearanceA = AvatarAppearanceState(avatarId = avatarA, visualParams = initialParams, revision = 1L)
        val appearanceB = AvatarAppearanceState(avatarId = avatarB, visualParams = initialParams, revision = 1L)

        val controller = AppearanceDraftController(setSessionEditingDirty = {})
        controller.bindSelfId(avatarA, appearanceA)
        assertFalse(controller.canUndo.value)

        // Drag height slider across 8 intermediate frames -> still 0 committed steps until release,
        // while canUndo reflects the active uncommitted drag.
        for (i in 1..8) {
            val _ = controller.onSliderChanged(heightSpec, 0.5f + i * 0.05f)
        }
        assertTrue("Intermediate drag frames must not push history before release", controller.state.value.undoStack.isEmpty())
        assertTrue("Active drag should enable undo before release", controller.canUndo.value)
        controller.commitSliderEdit()
        assertEquals(1, controller.state.value.undoStack.size)
        assertTrue(controller.canUndo.value)
        val heightAfterDrag = controller.state.value.params[VisualParams.IDX_HEIGHT]

        // Stepper edit on torso length -> second history step.
        val _ = controller.onSliderChanged(torsoSpec, 0.62f)
        controller.commitSliderEdit()
        val torsoAfterEdit = controller.state.value.params[VisualParams.IDX_TORSO_LENGTH]

        // Undo reverts ONLY the torso edit while preserving the earlier height edit.
        val undone1 = controller.undo()
        assertEquals(heightAfterDrag, undone1!!.params[VisualParams.IDX_HEIGHT])
        assertEquals(initialParams[VisualParams.IDX_TORSO_LENGTH], undone1.params[VisualParams.IDX_TORSO_LENGTH])
        assertTrue(controller.canUndo.value)
        assertTrue(controller.canRedo.value)

        // Second undo restores initial baseline (confirming 8 drag frames = 1 step).
        val undone2 = controller.undo()
        assertEquals(initialParams[VisualParams.IDX_HEIGHT], undone2!!.params[VisualParams.IDX_HEIGHT])
        assertFalse(controller.canUndo.value)

        // Redo restores both edits.
        val _ = controller.redo()
        val redone2 = controller.redo()
        assertEquals(torsoAfterEdit, redone2!!.params[VisualParams.IDX_TORSO_LENGTH])

        // Reset Neutral is undoable.
        val _ = controller.onResetNeutral()
        assertEquals(initialParams[VisualParams.IDX_HEIGHT], controller.state.value.params[VisualParams.IDX_HEIGHT])
        val _ = controller.undo()
        assertEquals(heightAfterDrag, controller.state.value.params[VisualParams.IDX_HEIGHT])

        // Failed sync must NOT clear history.
        controller.onSyncStarted()
        controller.onSyncStateChanged(
            AppearanceSyncState.Failed(app.linkpoint.core.model.AppearanceSyncFailureReason.GridBakeRequestFailed("Timeout")),
        )
        assertTrue("Failed grid sync must preserve undo history", controller.canUndo.value)

        // Successful grid sync clears history.
        controller.onSyncStarted()
        controller.onSyncStateChanged(AppearanceSyncState.Succeeded())
        assertFalse("Succeeded grid sync must clear undo history", controller.canUndo.value)
        assertFalse(controller.canRedo.value)

        // Switching self-avatar clears history.
        val _ = controller.onSliderChanged(heightSpec, 0.8f)
        controller.commitSliderEdit()
        assertTrue(controller.canUndo.value)
        controller.bindSelfId(avatarB, appearanceB)
        assertFalse("Self-avatar switch must clear undo history", controller.canUndo.value)
        assertFalse(controller.canRedo.value)
    }

    @Test
    fun precisionSteppingAndAxisNudgeClampCleanly() {
        assertEquals(1f, stepPrecisionSliderValue(0f, 1f, -120f..120f), 1e-4f)
        assertEquals(120f, stepPrecisionSliderValue(120f, 1f, -120f..120f), 1e-4f)
        assertEquals(-120f, stepPrecisionSliderValue(-120f, -1f, -120f..120f), 1e-4f)
        assertEquals(0.03f, stepPrecisionSliderValue(0.02f, 0.01f, 0f..1f), 1e-5f)

        assertEquals("10.050", nudgeAxisDecimal("10.000", 0.05f, decimals = 3))
        assertEquals("0.010", nudgeAxisDecimal("0.010", -0.1f, decimals = 3, range = 0.01f..64f))
        assertEquals("64.000", nudgeAxisDecimal("63.950", 1.0f, decimals = 3, range = 0.01f..64f))
        assertEquals("15.0", nudgeAxisDecimal("0.0", 15f, decimals = 1))
    }
}
