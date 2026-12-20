package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.VisualParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class EditorDirtyGuardsTest {

    private fun readAppSource(relativePath: String): String {
        val direct = File(relativePath)
        val file = if (direct.exists()) direct else File("app/$relativePath")
        assertTrue("Expected source file to exist: ${file.path}", file.exists())
        return file.readText()
    }

    private fun sampleItem(
        description: String = "Original description",
        nextOwnerMask: Long = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        groupMask: Long = 0L,
        everyoneMask: Long = 0L,
        saleType: Int = InventorySaleType.NOT_FOR_SALE,
        salePrice: Int = 0,
    ): InventoryItem = InventoryItem(
        id = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444"),
        parentId = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444"),
        name = "Test Item",
        assetId = UUID.fromString("cccccccc-1111-2222-3333-444444444444"),
        assetType = 7,
        invType = 7,
        description = description,
        nextOwnerMask = nextOwnerMask,
        groupMask = groupMask,
        everyoneMask = everyoneMask,
        saleType = saleType,
        salePrice = salePrice,
    )

    @Test
    fun notecardEditorLogicDetectsDirtyAndComputesDismissAction() {
        val folderId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val createMode = NotecardEditMode.Create(folderId)
        val editMode = NotecardEditMode.Edit(sampleItem(), initialText = "Hello world")

        // Create mode: clean when title is default (ignoring whitespace) and body is empty.
        assertFalse(NotecardEditorLogic.hasUnsavedEdits(createMode, "New Notecard", ""))
        assertFalse(NotecardEditorLogic.hasUnsavedEdits(createMode, "  New Notecard  ", ""))
        assertTrue(NotecardEditorLogic.hasUnsavedEdits(createMode, "Custom Title", ""))
        assertTrue(NotecardEditorLogic.hasUnsavedEdits(createMode, "New Notecard", "Draft line"))
        assertTrue(NotecardEditorLogic.hasUnsavedEdits(createMode, "New Notecard", "", attachmentsChanged = true))

        // Edit mode: clean when body matches initialText and attachments are unchanged, dirty otherwise.
        assertFalse(NotecardEditorLogic.hasUnsavedEdits(editMode, "Test Item", "Hello world"))
        assertTrue(NotecardEditorLogic.hasUnsavedEdits(editMode, "Test Item", "Hello world!"))
        assertTrue(NotecardEditorLogic.hasUnsavedEdits(editMode, "Test Item", "Hello world", attachmentsChanged = true))

        // Save gate: adding or removing attachments enables Save in Edit mode.
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Test Item",
                body = "Hello world",
                initialBody = "Hello world",
                saving = false,
                attachmentsChanged = false,
            ),
        )
        assertTrue(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Test Item",
                body = "Hello world",
                initialBody = "Hello world",
                saving = false,
                attachmentsChanged = true,
            ),
        )
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Test Item",
                body = "Hello world",
                initialBody = "Hello world",
                saving = true,
                attachmentsChanged = true,
            ),
        )
        // Size ceiling and connection guards.
        assertTrue(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Test Item",
                body = "Hello world!",
                initialBody = "Hello world",
                saving = false,
                byteCount = 65_536,
                isConnected = true,
            ),
        )
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Test Item",
                body = "Hello world!",
                initialBody = "Hello world",
                saving = false,
                byteCount = 65_537,
                isConnected = true,
            ),
        )
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Test Item",
                body = "Hello world!",
                initialBody = "Hello world",
                saving = false,
                byteCount = 12,
                isConnected = false,
            ),
        )

        // Dismiss action: saving always blocks; dirty prompts; clean dismisses immediately.
        assertEquals(
            NotecardEditorDismissAction.BLOCK,
            NotecardEditorLogic.dismissAction(saving = true, hasUnsavedEdits = false),
        )
        assertEquals(
            NotecardEditorDismissAction.BLOCK,
            NotecardEditorLogic.dismissAction(saving = true, hasUnsavedEdits = true),
        )
        assertEquals(
            NotecardEditorDismissAction.CONFIRM_DISCARD,
            NotecardEditorLogic.dismissAction(saving = false, hasUnsavedEdits = true),
        )
        assertEquals(
            NotecardEditorDismissAction.DISMISS,
            NotecardEditorLogic.dismissAction(saving = false, hasUnsavedEdits = false),
        )
    }

    @Test
    fun inventoryPropertiesEditorLogicDetectsAllSixFieldsAndSalePriceEdgeCases() {
        val base = sampleItem(
            saleType = InventorySaleType.COPY,
            salePrice = 25,
        )

        // Unmodified item is clean.
        assertFalse(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = base.description,
                nextOwnerMask = base.nextOwnerMask,
                groupMask = base.groupMask,
                everyoneMask = base.everyoneMask,
                saleType = base.saleType,
                salePriceText = "25",
            ),
        )

        // Each of the 6 fields individually triggers dirty.
        assertTrue(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = "Updated",
                nextOwnerMask = base.nextOwnerMask,
                groupMask = base.groupMask,
                everyoneMask = base.everyoneMask,
                saleType = base.saleType,
                salePriceText = "25",
            ),
        )
        assertTrue(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = base.description,
                nextOwnerMask = InventoryPermissions.PERM_COPY,
                groupMask = base.groupMask,
                everyoneMask = base.everyoneMask,
                saleType = base.saleType,
                salePriceText = "25",
            ),
        )
        assertTrue(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = base.description,
                nextOwnerMask = base.nextOwnerMask,
                groupMask = InventoryPermissions.PERM_COPY,
                everyoneMask = base.everyoneMask,
                saleType = base.saleType,
                salePriceText = "25",
            ),
        )
        assertTrue(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = base.description,
                nextOwnerMask = base.nextOwnerMask,
                groupMask = base.groupMask,
                everyoneMask = InventoryPermissions.PERM_COPY,
                saleType = base.saleType,
                salePriceText = "25",
            ),
        )
        assertTrue(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = base.description,
                nextOwnerMask = base.nextOwnerMask,
                groupMask = base.groupMask,
                everyoneMask = base.everyoneMask,
                saleType = InventorySaleType.ORIGINAL,
                salePriceText = "25",
            ),
        )
        assertTrue(
            InventoryPropertiesEditorLogic.isDirty(
                item = base,
                description = base.description,
                nextOwnerMask = base.nextOwnerMask,
                groupMask = base.groupMask,
                everyoneMask = base.everyoneMask,
                saleType = base.saleType,
                salePriceText = "30",
            ),
        )

        // NOT_FOR_SALE items ignore leftover non-zero salePrice on initial open.
        val notForSaleWithStalePrice = sampleItem(
            saleType = InventorySaleType.NOT_FOR_SALE,
            salePrice = 10,
        )
        assertFalse(
            InventoryPropertiesEditorLogic.isDirty(
                item = notForSaleWithStalePrice,
                description = notForSaleWithStalePrice.description,
                nextOwnerMask = notForSaleWithStalePrice.nextOwnerMask,
                groupMask = notForSaleWithStalePrice.groupMask,
                everyoneMask = notForSaleWithStalePrice.everyoneMask,
                saleType = InventorySaleType.NOT_FOR_SALE,
                salePriceText = "10",
            ),
        )

        // Dismiss action: saving blocks, dirty confirms, clean dismisses.
        assertEquals(
            InventoryPropertiesDismissAction.BLOCK,
            InventoryPropertiesEditorLogic.dismissAction(saving = true, isDirty = true),
        )
        assertEquals(
            InventoryPropertiesDismissAction.CONFIRM_DISCARD,
            InventoryPropertiesEditorLogic.dismissAction(saving = false, isDirty = true),
        )
        assertEquals(
            InventoryPropertiesDismissAction.DISMISS,
            InventoryPropertiesEditorLogic.dismissAction(saving = false, isDirty = false),
        )
    }

    @Test
    fun hoistedBodyShapeDraftStoreSharesDraftAcrossViewsAndSyncsDirtyFlag() {
        val dirtyFlags = mutableListOf<Boolean>()
        val controller = AppearanceDraftController(setSessionEditingDirty = { dirty -> dirtyFlags += dirty })
        val avatarA = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val avatarB = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val serverParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 140.toByte() }

        // Hydrate for avatar A (clean).
        controller.bindSelfId(
            avatarA,
            AvatarAppearanceState(avatarId = avatarA, visualParams = serverParams, revision = 1L),
        )
        assertFalse(controller.state.value.hasAnyDirty)
        assertTrue(dirtyFlags.isEmpty())

        // Edit SHAPE wearable in AppearanceEditorTab -> dirty flag becomes true.
        val shapeWearable = LLWearable.createDefault(WearableType.SHAPE, "My Shape")
        controller.onWearableLoaded(WearableType.SHAPE, shapeWearable)
        val baselineHeightByte = controller.state.value.params[VisualParams.IDX_HEIGHT]
        val editedParams = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.9f)
        val editedWearable = shapeWearable.withSliderNormalized(heightSpec, 0.9f)
        controller.onWearableEdited(WearableType.SHAPE, editedWearable, editedParams)
        assertTrue(controller.state.value.hasAnyDirty)
        assertTrue(controller.state.value.isSlotDirty(WearableType.SHAPE))
        assertTrue(dirtyFlags.last())

        // Opening BodyShapeStudioSheet for the same avatar preserves unsaved edits!
        controller.onAppearanceUpdate(
            avatarA,
            AvatarAppearanceState(avatarId = avatarA, visualParams = serverParams, revision = 2L),
        )
        assertEquals(editedParams[VisualParams.IDX_HEIGHT], controller.state.value.params[VisualParams.IDX_HEIGHT])
        assertTrue(controller.state.value.hasAnyDirty)
        assertTrue(dirtyFlags.last())

        // Slot snapshot + Revert + Undo restores SHAPE prior state and dirty flag.
        val preRevertState = controller.state.value
        val preRevertWearable = preRevertState.activeWearableFor(WearableType.SHAPE)
        val preRevertParams = preRevertState.params.copyOf()
        val wasShapeDirty = preRevertState.hasDirtyLayerInSlot(WearableType.SHAPE)
        val _ = controller.onRevert()
        assertFalse(controller.state.value.hasAnyDirty)
        assertEquals(baselineHeightByte, controller.state.value.params[VisualParams.IDX_HEIGHT])
        assertFalse(dirtyFlags.last())

        val restoredAfterRevert = controller.restoreSlotSnapshot(
            slot = WearableType.SHAPE,
            previousWearable = preRevertWearable,
            previousParams = preRevertParams,
            wasSlotDirty = wasShapeDirty,
        )
        assertTrue(restoredAfterRevert.hasAnyDirty)
        assertTrue(restoredAfterRevert.isSlotDirty(WearableType.SHAPE))
        assertEquals(editedParams[VisualParams.IDX_HEIGHT], restoredAfterRevert.params[VisualParams.IDX_HEIGHT])
        assertTrue(dirtyFlags.last())

        // Discard slot + Undo via restoreSlotSnapshot restores wearable, params, and dirty flag.
        val prevWearable = controller.state.value.activeWearableFor(WearableType.SHAPE)
        val prevParams = controller.state.value.params.copyOf()
        val wasDirty = controller.state.value.isSlotDirty(WearableType.SHAPE)
        val _ = controller.onWearableDiscarded(WearableType.SHAPE)
        assertFalse(controller.state.value.hasAnyDirty)
        assertFalse(dirtyFlags.last())

        val _ = controller.restoreSlotSnapshot(
            slot = WearableType.SHAPE,
            previousWearable = prevWearable,
            previousParams = prevParams,
            wasSlotDirty = wasDirty,
        )
        assertTrue(controller.state.value.hasAnyDirty)
        assertTrue(controller.state.value.isSlotDirty(WearableType.SHAPE))
        assertEquals(editedParams[VisualParams.IDX_HEIGHT], controller.state.value.params[VisualParams.IDX_HEIGHT])
        assertTrue(dirtyFlags.last())

        // Confirm discard on BodyShapeStudioSheet close resets preview params and clears dirty flag.
        val _ = controller.onDiscardAll()
        assertFalse(controller.state.value.hasAnyDirty)
        assertFalse(dirtyFlags.last())

        // Switching avatar or disconnecting resets draft and clears dirty flag.
        val _ = controller.onSliderChanged(heightSpec, 0.2f)
        assertTrue(dirtyFlags.last())
        controller.bindSelfId(
            avatarB,
            AvatarAppearanceState(avatarId = avatarB, visualParams = serverParams, revision = 1L),
        )
        assertFalse(controller.state.value.hasAnyDirty)
        assertFalse(dirtyFlags.last())

        val _ = controller.onSliderChanged(heightSpec, 0.8f)
        assertTrue(dirtyFlags.last())
        controller.reset(selfId = null, appearance = null)
        assertFalse(controller.state.value.hasAnyDirty)
        assertFalse(dirtyFlags.last())
    }

    @Test
    fun uiContractsWireConfirmDialogsUndoSnackbarsAndHoistedShapeState() {
        val notecardSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InventoryShoppingToolsUi.kt")
        val dialogsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InventoryDialogs.kt")
        val studioSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BodyShapeStudio.kt")
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val hostSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        // Requirement 1: NotecardEditorDialog dirty guard & interactive embedded attachments section
        assertTrue(notecardSrc.contains("NotecardEditorLogic.hasUnsavedEdits"))
        assertTrue(notecardSrc.contains("ConfirmDestructiveDialog("))
        assertTrue(notecardSrc.contains("\"notecard_discard_confirm\""))
        assertTrue(notecardSrc.contains("NotecardParser.serializeEmbeddedItems"))
        assertTrue(notecardSrc.contains("\"notecard_editor_attachments_section\""))

        // Requirement 2: InventoryPropertiesSheet dirty guard + swipe confirmValueChange
        assertTrue(dialogsSrc.contains("InventoryPropertiesEditorLogic.isDirty"))
        assertTrue(dialogsSrc.contains("confirmValueChange ="))
        assertTrue(dialogsSrc.contains("ConfirmDestructiveDialog("))
        assertTrue(dialogsSrc.contains("\"inventory_properties_discard_confirm\""))

        // Requirement 3: BodyShapeStudio revert undo + sheet close confirmation
        val revertFn = studioSrc.substringAfter("fun handleRevert()").substringBefore("fun handleResetNeutral()")
        assertTrue("handleRevert must show undo snackbar", revertFn.contains("showUndoSnackbar("))
        val sheetFn = studioSrc.substringAfter("fun BodyShapeStudioSheet(")
        assertTrue(
            "BodyShapeStudioSheet must scope close guard to SHAPE and revert only shape edits",
            listOf("host.appearanceDraft.state.value.hasDirtyLayerInSlot(WearableType.SHAPE)", "host.appearanceDraft.onRevert()")
                .all { sheetFn.contains(it) },
        )
        assertTrue("BodyShapeStudioSheet must show ConfirmDestructiveDialog", sheetFn.contains("ConfirmDestructiveDialog("))
        assertTrue("BodyShapeStudioSheet must revert scene preview on discard", sheetFn.contains("applyShapePreviewToScene("))

        // Requirement 4: Hoisted shape state in ViewerHost + AppearanceEditorTab discard undo + no DisposableEffect bug
        assertTrue(hostSrc.contains("val appearanceDraft = AppearanceDraftController("))
        assertTrue(hostSrc.contains("setSessionEditingDirty = session::setAppearanceEditingDirty"))
        assertTrue(
            listOf(outfitsSrc, studioSrc)
                .all { it.contains("host.appearanceDraft.state.collectAsState()") },
        )
        assertFalse(
            "AppearanceEditorTab must not rely on DisposableEffect to clear appearanceEditingDirty",
            outfitsSrc.contains("setAppearanceEditingDirty"),
        )
        val discardFn = outfitsSrc.substringAfter("fun discardCurrentSlot()").substringBefore("val groupedSliders")
        assertTrue("discardCurrentSlot must delegate to discardAppearanceEditorSlot", discardFn.contains("discardAppearanceEditorSlot("))
        val discardHelper = outfitsSrc.substringAfter("private fun discardAppearanceEditorSlot(")
        assertTrue(
            "discardAppearanceEditorSlot must show undo snackbar and restore via restoreSlotSnapshot",
            listOf("showUndoSnackbar(", "restoreSlotSnapshot(").all { discardHelper.contains(it) },
        )
    }
}
