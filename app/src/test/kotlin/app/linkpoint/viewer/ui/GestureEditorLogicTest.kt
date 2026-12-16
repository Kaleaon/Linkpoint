package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GestureEditorLogicTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val gesturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000021")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000099")
    private val libraryGesturesId = UUID.fromString("00000000-0000-4000-8000-000000000098")

    @Test
    fun resolveReadOnlyReasonBlocksLibraryAndNoModifyItems() {
        val modItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = gesturesFolderId,
            name = "Wave",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        assertNull(GestureEditorLogic.resolveReadOnlyReason(modItem, isLibraryItem = false))
        assertNotNull(GestureEditorLogic.resolveReadOnlyReason(modItem, isLibraryItem = true))

        val noModItem = modItem.copy(ownerMask = InventoryPermissions.PERM_COPY)
        val reason = GestureEditorLogic.resolveReadOnlyReason(noModItem, isLibraryItem = false)
        assertNotNull(reason)
        assertTrue(reason!!.contains("Modify", ignoreCase = true))
    }

    @Test
    fun resolveTargetGestureFolderPrefersNonLibraryGesturesSystemFolder() {
        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                libraryRootId to InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
                libraryGesturesId to InventoryFolder(libraryGesturesId, libraryRootId, "Gestures", 21, 1),
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                gesturesFolderId to InventoryFolder(gesturesFolderId, rootId, "Gestures", 21, 1),
            ),
        )
        assertEquals(gesturesFolderId, GestureEditorLogic.resolveTargetGestureFolderId(inv))
    }

    @Test
    fun buildAssetPreservesKeyAndMaskAndEnforcesLimits() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = gesturesFolderId,
            name = "Existing",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val initial = GestureAsset(version = 2, key = 114, mask = 2, trigger = "/old", replaceWith = "", steps = emptyList())
        val mode = GestureEditMode.Edit(item = item, initialAsset = initial, initiallyActive = true)
        val steps = (0 until 70).map { GestureStep.Chat("msg $it") } +
            listOf(GestureStep.Wait(waitSeconds = 100f, waitForAnimations = false, waitForTime = true))

        val built = GestureEditorLogic.buildAsset(
            mode = mode,
            trigger = "/new\ntrigger",
            replaceWith = "line1\r\nline2",
            steps = steps,
        )
        assertEquals(114, built.key)
        assertEquals(2, built.mask)
        assertEquals("/new trigger", built.trigger)
        assertEquals("line1 line2", built.replaceWith)
        assertEquals(GestureEditorLogic.MAX_STEPS, built.steps.size)
    }

    @Test
    fun stepMutationsSupportAddUpdateReorderRemoveAndCapAt64() {
        var steps = emptyList<GestureStep>()
        val s1 = GestureStep.Chat("one")
        val s2 = GestureStep.Wait(2f, waitForAnimations = false, waitForTime = true)
        val s3 = GestureStep.Chat("three")

        steps = GestureEditorLogic.addStep(steps, s1)
        steps = GestureEditorLogic.addStep(steps, s2)
        steps = GestureEditorLogic.addStep(steps, s3)
        assertEquals(listOf(s1, s2, s3), steps)

        steps = GestureEditorLogic.moveStep(steps, 0, 2)
        assertEquals(listOf(s2, s3, s1), steps)

        val s2Updated = GestureStep.Wait(50f, waitForAnimations = true, waitForTime = true)
        steps = GestureEditorLogic.updateStep(steps, 0, s2Updated)
        assertEquals(GestureStep.Wait(30f, waitForAnimations = true, waitForTime = true), steps[0])

        steps = GestureEditorLogic.removeStep(steps, 1)
        assertEquals(2, steps.size)

        repeat(70) { idx ->
            steps = GestureEditorLogic.addStep(steps, GestureStep.Chat("extra $idx"))
        }
        assertEquals(GestureEditorLogic.MAX_STEPS, steps.size)
    }

    @Test
    fun dismissActionBlocksWhileSavingAndConfirmsWhenDirty() {
        assertEquals(
            GestureEditorDismissAction.BLOCK,
            GestureEditorLogic.dismissAction(saving = true, hasUnsavedEdits = false),
        )
        assertEquals(
            GestureEditorDismissAction.CONFIRM_DISCARD,
            GestureEditorLogic.dismissAction(saving = false, hasUnsavedEdits = true),
        )
        assertEquals(
            GestureEditorDismissAction.DISMISS,
            GestureEditorLogic.dismissAction(saving = false, hasUnsavedEdits = false),
        )
    }

    @Test
    fun filterPickerItemsFiltersByAssetTypeAndQuery() {
        val anim = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Happy Wave",
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            description = "Wave hand",
            assetId = UUID.randomUUID(),
        )
        val sound = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Bell Chime",
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            description = "Friendly chime",
            assetId = UUID.randomUUID(),
        )
        val noAssetAnim = anim.copy(id = UUID.randomUUID(), name = "Broken Anim", assetId = null)

        val animResults = GestureEditorLogic.filterPickerItems(
            items = listOf(anim, sound, noAssetAnim),
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            query = "wave",
        )
        assertEquals(listOf(anim), animResults)

        val soundResults = GestureEditorLogic.filterPickerItems(
            items = listOf(anim, sound, noAssetAnim),
            assetType = InventoryActionLogic.ASSET_SOUND,
            query = "",
        )
        assertEquals(listOf(sound), soundResults)
    }

    @Test
    fun readOnlyModeNeverAllowsSavingOrReportsUnsavedEdits() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libraryGesturesId,
            name = "Library Wave",
            assetType = 21,
            invType = 20,
            description = "Built-in",
            assetId = UUID.randomUUID(),
        )
        val mode = GestureEditMode.Edit(
            item = item,
            initialAsset = GestureAsset(trigger = "/wave"),
            initiallyActive = false,
            readOnly = true,
            readOnlyReason = "Library gestures are read-only.",
        )
        assertFalse(
            GestureEditorLogic.hasUnsavedEdits(
                mode = mode,
                name = item.name,
                description = "changed",
                trigger = "/changed",
                replaceWith = "",
                steps = listOf(GestureStep.Chat("hi")),
                active = true,
            ),
        )
        assertFalse(
            GestureEditorLogic.canSave(
                mode = mode,
                name = item.name,
                hasUnsavedEdits = true,
                saving = false,
                steps = emptyList(),
            ),
        )
    }
}
