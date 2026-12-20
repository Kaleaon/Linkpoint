package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** Behavioral tests for the session inventory clipboard policy. */
class InventoryClipboardTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val customId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val nestedId = UUID.fromString("00000000-0000-4000-8000-0000000000bb")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-00000000000e")
    private val trashedSubId = UUID.fromString("00000000-0000-4000-8000-0000000000cc")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-0000000000dd")
    private val libraryId = UUID.fromString("00000000-0000-4000-8000-0000000000ee")

    private fun item(
        id: String,
        parentId: UUID,
        assetType: Int = 7,
        invType: Int = 7,
        assetId: UUID? = null,
        ownerMask: Long = InventoryPermissions.PERM_CMT,
        name: String = "Item $id",
    ): InventoryItem = InventoryItem(
        id = UUID.fromString(id),
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = "desc $id",
        assetId = assetId,
        ownerMask = ownerMask,
    )

    private val notecard = item("10000000-0000-4000-8000-000000000001", nestedId)
    private val noCopy = item(
        "10000000-0000-4000-8000-000000000002",
        nestedId,
        ownerMask = InventoryPermissions.PERM_MODIFY or InventoryPermissions.PERM_TRANSFER,
    )
    private val linkToNotecard = item(
        "10000000-0000-4000-8000-000000000003",
        customId,
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 7,
        assetId = notecard.id,
    )
    private val trashed = item("10000000-0000-4000-8000-000000000004", trashedSubId)
    private val wornLink = item(
        "10000000-0000-4000-8000-000000000005",
        cofId,
        assetType = InventoryActionLogic.ASSET_LINK,
        assetId = notecard.id,
    )

    private fun state(): InventoryState {
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(customId, rootId, "Builds", -1, 1),
            InventoryFolder(nestedId, customId, "Notes", -1, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(trashedSubId, trashId, "Old", -1, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            InventoryFolder(libraryId, null, "Library", 8, 1),
        ).associateBy { it.id }
        val items = mapOf(
            nestedId to listOf(notecard, noCopy),
            customId to listOf(linkToNotecard),
            trashedSubId to listOf(trashed),
            cofId to listOf(wornLink),
        )
        return InventoryState(
            rootId = rootId,
            folders = folders,
            items = items,
            loaded = folders.keys,
            libraryRootId = libraryId,
        )
    }

    @Test
    fun copyCapturesItemOutsideTrashAndCurrentOutfitOnly() {
        val state = state()
        assertTrue(InventoryClipboardPolicy.canCopyToClipboard(state, notecard))
        assertTrue(InventoryClipboardPolicy.canCopyToClipboard(state, linkToNotecard))
        assertTrue(InventoryClipboardPolicy.canCopyToClipboard(state, noCopy))
        assertFalse(InventoryClipboardPolicy.canCopyToClipboard(state, trashed))
        assertFalse(InventoryClipboardPolicy.canCopyToClipboard(state, wornLink))
    }

    @Test
    fun pasteCopyRequiresOwnerCopyAndNonLink() {
        val state = state()
        assertTrue(
            InventoryClipboardPolicy.canPaste(
                state,
                customId,
                InventoryClipboardItem.from(notecard),
            ),
        )
        assertFalse(
            InventoryClipboardPolicy.canPaste(
                state,
                customId,
                InventoryClipboardItem.from(noCopy),
            ),
        )
        assertFalse(
            InventoryClipboardPolicy.canPaste(
                state,
                customId,
                InventoryClipboardItem.from(linkToNotecard),
            ),
        )
        assertFalse(InventoryClipboardPolicy.canPaste(state, customId, null))
    }

    @Test
    fun pasteTargetsExcludeTrashCurrentOutfitLibraryAndUnknown() {
        val state = state()
        val clipboard = InventoryClipboardItem.from(notecard)
        assertTrue(InventoryClipboardPolicy.canPaste(state, rootId, clipboard))
        assertTrue(InventoryClipboardPolicy.canPaste(state, nestedId, clipboard))
        assertFalse(InventoryClipboardPolicy.canPaste(state, trashId, clipboard))
        assertFalse(InventoryClipboardPolicy.canPaste(state, trashedSubId, clipboard))
        assertFalse(InventoryClipboardPolicy.canPaste(state, cofId, clipboard))
        assertFalse(InventoryClipboardPolicy.canPaste(state, libraryId, clipboard))
        assertFalse(InventoryClipboardPolicy.canPaste(state, UUID.randomUUID(), clipboard))
        assertFalse(InventoryClipboardPolicy.canPasteAsLink(state, trashId, clipboard))
    }

    @Test
    fun pasteAsLinkDirectItemTargetsItself() {
        val payload = InventoryClipboardPolicy.resolvePasteLinkTarget(
            state(),
            InventoryClipboardItem.from(notecard),
        )
        assertEquals(notecard.id, payload?.targetId)
        assertEquals(InventoryActionLogic.ASSET_LINK, payload?.assetType)
        assertEquals(notecard.invType, payload?.invType)
        assertEquals(notecard.name, payload?.name)
    }

    @Test
    fun pasteAsLinkUnwrapsLoadedLinkToOriginal() {
        val payload = InventoryClipboardPolicy.resolvePasteLinkTarget(
            state(),
            InventoryClipboardItem.from(linkToNotecard),
        )
        assertEquals(notecard.id, payload?.targetId)
        assertEquals(notecard.invType, payload?.invType)
        assertEquals(linkToNotecard.name, payload?.name)
    }

    @Test
    fun pasteAsLinkUnloadedLinkUsesAssetIdAndRejectsDegenerateTargets() {
        val state = state()
        val unloaded = InventoryClipboardItem(
            itemId = UUID.fromString("10000000-0000-4000-8000-000000000099"),
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            name = "Unloaded link",
            description = "",
            canOwnerCopy = true,
            assetId = notecard.id,
        )
        assertEquals(
            notecard.id,
            InventoryClipboardPolicy.resolvePasteLinkTarget(state, unloaded)?.targetId,
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                state,
                unloaded.copy(assetId = unloaded.itemId),
            ),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                state,
                unloaded.copy(assetId = UUID(0L, 0L)),
            ),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                state,
                unloaded.copy(assetId = null),
            ),
        )
        assertNull(InventoryClipboardPolicy.resolvePasteLinkTarget(state, null))
    }

    @Test
    fun pasteAsLinkRejectsFolderLinkAndZeroUuid() {
        val state = state()
        val folderLink = InventoryClipboardItem(
            itemId = UUID.fromString("10000000-0000-4000-8000-000000000098"),
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            name = "Folder link",
            description = "",
            canOwnerCopy = true,
            assetId = customId,
        )
        assertNull(InventoryClipboardPolicy.resolvePasteLinkTarget(state, folderLink))
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                state,
                InventoryClipboardItem.from(notecard).copy(itemId = UUID(0L, 0L)),
            ),
        )
    }

    @Test
    fun clipboardClearsWhenCopiedItemOrAncestorFolderDeleted() {
        val state = state()
        val clipboard = InventoryClipboardItem.from(notecard)
        assertTrue(InventoryClipboardPolicy.shouldClearOnItemDeleted(clipboard, notecard.id))
        assertFalse(InventoryClipboardPolicy.shouldClearOnItemDeleted(clipboard, noCopy.id))
        assertFalse(InventoryClipboardPolicy.shouldClearOnItemDeleted(null, notecard.id))
        assertTrue(
            InventoryClipboardPolicy.shouldClearOnFolderDeleted(state, clipboard, nestedId),
        )
        assertTrue(
            InventoryClipboardPolicy.shouldClearOnFolderDeleted(state, clipboard, customId),
        )
        assertFalse(
            InventoryClipboardPolicy.shouldClearOnFolderDeleted(state, clipboard, trashId),
        )
        assertFalse(InventoryClipboardPolicy.shouldClearOnFolderDeleted(state, null, customId))
    }

    @Test
    fun captureSelectionSkipsTrashAndCurrentOutfitAndDedupesInOrder() {
        val state = state()
        val captured = InventoryClipboardPolicy.captureSelection(
            state,
            listOf(linkToNotecard, trashed, notecard, wornLink, notecard, noCopy),
        )
        assertEquals(
            listOf(linkToNotecard.id, notecard.id, noCopy.id),
            captured.map { it.itemId },
        )
        assertTrue(
            InventoryClipboardPolicy.captureSelection(state, listOf(trashed, wornLink))
                .isEmpty(),
        )
        assertTrue(InventoryClipboardPolicy.captureSelection(state, emptyList()).isEmpty())
    }

    @Test
    fun pasteCopyEntriesKeepOnlyOwnerCopyableNonLinks() {
        val state = state()
        val clipboard = InventoryClipboardPolicy.captureSelection(
            state,
            listOf(notecard, noCopy, linkToNotecard),
        )
        assertTrue(InventoryClipboardPolicy.canPasteAny(state, customId, clipboard))
        assertEquals(
            listOf(notecard.id),
            InventoryClipboardPolicy.pasteCopyEntries(state, customId, clipboard)
                .map { it.itemId },
        )
        assertFalse(InventoryClipboardPolicy.canPasteAny(state, trashId, clipboard))
        assertTrue(
            InventoryClipboardPolicy.pasteCopyEntries(state, cofId, clipboard).isEmpty(),
        )
        assertFalse(
            InventoryClipboardPolicy.canPasteAny(
                state,
                customId,
                listOf(InventoryClipboardItem.from(noCopy)),
            ),
        )
        assertFalse(InventoryClipboardPolicy.canPasteAny(state, customId, emptyList()))
    }

    @Test
    fun pasteLinkPayloadsDedupeItemAndItsLinkAndSkipUnresolvable() {
        val state = state()
        val folderLink = InventoryClipboardItem(
            itemId = UUID.fromString("10000000-0000-4000-8000-000000000098"),
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            name = "Folder link",
            description = "",
            canOwnerCopy = true,
            assetId = customId,
        )
        val clipboard = listOf(
            InventoryClipboardItem.from(notecard),
            InventoryClipboardItem.from(linkToNotecard),
            folderLink,
            InventoryClipboardItem.from(noCopy),
        )
        assertTrue(InventoryClipboardPolicy.canPasteAsLinkAny(state, customId, clipboard))
        assertEquals(
            listOf(notecard.id, noCopy.id),
            InventoryClipboardPolicy.pasteLinkPayloads(state, customId, clipboard)
                .map { it.targetId },
        )
        assertFalse(InventoryClipboardPolicy.canPasteAsLinkAny(state, libraryId, clipboard))
        assertTrue(
            InventoryClipboardPolicy.pasteLinkPayloads(state, trashId, clipboard).isEmpty(),
        )
        assertFalse(
            InventoryClipboardPolicy.canPasteAsLinkAny(state, customId, listOf(folderLink)),
        )
    }

    @Test
    fun pruneDropsOnlyDeletedEntriesAndKeepsSurvivors() {
        val state = state()
        val clipboard = InventoryClipboardPolicy.captureSelection(
            state,
            listOf(notecard, noCopy, linkToNotecard),
        )
        assertEquals(
            listOf(noCopy.id, linkToNotecard.id),
            InventoryClipboardPolicy.pruneOnItemsDeleted(clipboard, listOf(notecard.id))
                .map { it.itemId },
        )
        assertEquals(
            clipboard,
            InventoryClipboardPolicy.pruneOnItemsDeleted(clipboard, emptyList()),
        )
        // notecard + noCopy live under nestedId; the link lives in customId.
        assertEquals(
            listOf(linkToNotecard.id),
            InventoryClipboardPolicy.pruneOnFolderDeleted(state, clipboard, nestedId)
                .map { it.itemId },
        )
        assertEquals(
            clipboard,
            InventoryClipboardPolicy.pruneOnFolderDeleted(state, clipboard, trashId),
        )
    }

    @Test
    fun pasteLinkPayloadsPreserveMetadataForUnloadedLinkTarget() {
        val state = state()
        val unloadedTargetId = UUID.fromString("10000000-0000-4000-8000-000000000901")
        val linkToUnloaded = InventoryClipboardItem(
            itemId = UUID.fromString("10000000-0000-4000-8000-000000000902"),
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            name = "Winter Jacket",
            description = "BoM layer 3",
            canOwnerCopy = false,
            assetId = unloadedTargetId,
        )

        val payloads = InventoryClipboardPolicy.pasteLinkPayloads(state, customId, listOf(linkToUnloaded))
        assertEquals(1, payloads.size)
        val payload = payloads.single()
        assertEquals(unloadedTargetId, payload.targetId)
        assertEquals(InventoryActionLogic.ASSET_LINK, payload.assetType)
        assertEquals(18, payload.invType)
        assertEquals("Winter Jacket", payload.name)
        assertEquals("BoM layer 3", payload.description)
    }

    @Test
    fun executePasteLinkBatchPassesFullPayloadsAndIsolatesPerItemErrors() = runBlocking {
        val first = InventoryPasteLinkPayload(
            targetId = UUID.fromString("10000000-0000-4000-8000-000000000911"),
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            name = "First Note",
            description = "desc 1",
        )
        val failing = InventoryPasteLinkPayload(
            targetId = UUID.fromString("10000000-0000-4000-8000-000000000912"),
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            name = "Broken Wearable",
            description = "desc 2",
        )
        val third = InventoryPasteLinkPayload(
            targetId = UUID.fromString("10000000-0000-4000-8000-000000000913"),
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            name = "Third Attachment",
            description = "desc 3",
        )

        val received = mutableListOf<InventoryPasteLinkPayload>()
        val partialResult = InventoryClipboardPolicy.executePasteLinkBatch(
            listOf(first, failing, third),
        ) { payload ->
            received += payload
            if (payload.targetId == failing.targetId) {
                throw IOException("Server rejected stale target")
            }
            UUID.randomUUID()
        }

        assertEquals(listOf(first, failing, third), received)
        assertEquals(listOf(first, third), partialResult.succeededPayloads)
        assertEquals(1, partialResult.failedCount)
        assertEquals(failing, partialResult.failedPayloads.single().first)
        assertTrue(partialResult.hasFailures)
        assertFalse(partialResult.allFailed)

        val allFailedResult = InventoryClipboardPolicy.executePasteLinkBatch(
            listOf(first, failing),
        ) { _ ->
            throw IllegalStateException("offline")
        }
        assertEquals(0, allFailedResult.succeededCount)
        assertEquals(2, allFailedResult.failedCount)
        assertTrue(allFailedResult.allFailed)

        val attemptedBeforeCancel = mutableListOf<UUID>()
        try {
            val _ = InventoryClipboardPolicy.executePasteLinkBatch(
                listOf(first, failing, third),
            ) { payload ->
                attemptedBeforeCancel += payload.targetId
                if (payload.targetId == failing.targetId) {
                    throw CancellationException("cancelled")
                }
                UUID.randomUUID()
            }
            fail("CancellationException must propagate out of executePasteLinkBatch")
        } catch (_: CancellationException) {
            // Expected
        }
        assertEquals(listOf(first.targetId, failing.targetId), attemptedBeforeCancel)
    }

    @Test
    fun formatPasteLinkNoticeFormatsSingleManyPartialAndAllFailed() {
        val p1 = InventoryPasteLinkPayload(
            targetId = notecard.id,
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            name = "Welcome Guide",
            description = "desc 1",
        )
        val p2 = InventoryPasteLinkPayload(
            targetId = noCopy.id,
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            name = "Rare Item",
            description = "desc 2",
        )

        assertEquals(
            UiText.StringResource(
                R.string.inventory_clipboard_pasted_link,
                "Welcome Guide",
                "Builds",
            ),
            InventoryClipboardPolicy.formatPasteLinkNotice(
                InventoryPasteLinkBatchResult(succeededPayloads = listOf(p1), failedPayloads = emptyList()),
                "Builds",
            ),
        )

        assertEquals(
            UiText.PluralResource(
                R.plurals.inventory_clipboard_pasted_link_many,
                2,
                2,
                UiText.StringResource(R.string.inventory_picker_root_my_inventory),
            ),
            InventoryClipboardPolicy.formatPasteLinkNotice(
                InventoryPasteLinkBatchResult(succeededPayloads = listOf(p1, p2), failedPayloads = emptyList()),
                "   ",
            ),
        )

        assertEquals(
            UiText.PluralResource(
                R.plurals.inventory_clipboard_pasted_link_partial,
                1,
                1,
                1,
                "Builds",
            ),
            InventoryClipboardPolicy.formatPasteLinkNotice(
                InventoryPasteLinkBatchResult(
                    succeededPayloads = listOf(p1),
                    failedPayloads = listOf(p2 to IOException("boom")),
                ),
                "Builds",
            ),
        )

        assertNull(
            InventoryClipboardPolicy.formatPasteLinkNotice(
                InventoryPasteLinkBatchResult(
                    succeededPayloads = emptyList(),
                    failedPayloads = listOf(p1 to IOException("boom")),
                ),
                "Builds",
            ),
        )
    }

    @Test
    fun pasteCopyAndLinkFilterOutDeletedTrashedAndCurrentOutfitEntries() {
        val base = state()
        val secondCopyable = item("10000000-0000-4000-8000-000000000006", nestedId, name = "Script")
        val initialState = base.copy(
            items = base.items + (nestedId to (base.items[nestedId].orEmpty() + secondCopyable)),
        )
        val clipboard = InventoryClipboardPolicy.captureSelection(
            initialState,
            listOf(notecard, secondCopyable, linkToNotecard, noCopy),
        )

        // Simulate notecard moved to Trash, secondCopyable deleted, and noCopy moved to Current Outfit.
        val trashedNotecard = notecard.copy(parentId = trashedSubId)
        val cofNoCopy = noCopy.copy(parentId = cofId)
        val mutatedState = initialState.copy(
            items = initialState.items +
                (nestedId to emptyList()) +
                (trashedSubId to (initialState.items[trashedSubId].orEmpty() + trashedNotecard)) +
                (cofId to (initialState.items[cofId].orEmpty() + cofNoCopy)),
        )

        assertFalse(
            InventoryClipboardPolicy.canPaste(
                mutatedState,
                customId,
                InventoryClipboardItem.from(notecard),
            ),
        )
        assertFalse(
            InventoryClipboardPolicy.canPaste(
                mutatedState,
                customId,
                InventoryClipboardItem.from(secondCopyable),
            ),
        )
        assertTrue(InventoryClipboardPolicy.pasteCopyEntries(mutatedState, customId, clipboard).isEmpty())
        assertFalse(InventoryClipboardPolicy.canPasteAny(mutatedState, customId, clipboard))

        // Direct deleted/trashed/COF items and links targeting a trashed item are rejected.
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                mutatedState,
                InventoryClipboardItem.from(secondCopyable),
            ),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                mutatedState,
                InventoryClipboardItem.from(notecard),
            ),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                mutatedState,
                InventoryClipboardItem.from(noCopy),
            ),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                mutatedState,
                InventoryClipboardItem.from(linkToNotecard),
            ),
        )
        assertTrue(InventoryClipboardPolicy.pasteLinkPayloads(mutatedState, customId, clipboard).isEmpty())
        assertFalse(InventoryClipboardPolicy.canPasteAsLinkAny(mutatedState, customId, clipboard))

        // A loaded link moved into Trash or Current Outfit is rejected even when its target is still valid.
        val trashedLink = linkToNotecard.copy(parentId = trashedSubId)
        val linkTrashedState = base.copy(
            items = base.items +
                (customId to emptyList()) +
                (trashedSubId to (base.items[trashedSubId].orEmpty() + trashedLink)),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                linkTrashedState,
                InventoryClipboardItem.from(linkToNotecard),
            ),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                base,
                InventoryClipboardItem.from(wornLink),
            ),
        )
    }

    @Test
    fun mixedClipboardComputesDistinctEligibleCountsForCopyAndLink() {
        val state = state()
        val clipboard = InventoryClipboardPolicy.captureSelection(
            state,
            listOf(notecard, noCopy, linkToNotecard),
        )
        assertEquals(3, clipboard.size)
        val copyEntries = InventoryClipboardPolicy.pasteCopyEntries(state, customId, clipboard)
        val linkPayloads = InventoryClipboardPolicy.pasteLinkPayloads(state, customId, clipboard)
        // Only notecard is owner-copyable non-link -> 1 copy entry.
        assertEquals(listOf(notecard.id), copyEntries.map { it.itemId })
        assertEquals(notecard.name, copyEntries.single().name)
        // notecard + linkToNotecard dedupe to notecard, plus noCopy -> 2 link payloads.
        assertEquals(listOf(notecard.id, noCopy.id), linkPayloads.map { it.targetId })
    }

    @Test
    fun pruneOnLostAndFoundPurgedRemovesDirectAndNestedEntriesOnly() {
        val lostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000010")
        val lostSubId = UUID.fromString("00000000-0000-4000-8000-000000000011")
        val lostDirect = item("10000000-0000-4000-8000-000000000010", lostAndFoundId, name = "Lost Object")
        val lostNested = item("10000000-0000-4000-8000-000000000011", lostSubId, name = "Nested Lost")
        val base = state()
        val prePurgeState = base.copy(
            folders = base.folders + mapOf(
                lostAndFoundId to InventoryFolder(lostAndFoundId, rootId, "Lost And Found", 16, 1),
                lostSubId to InventoryFolder(lostSubId, lostAndFoundId, "Returned Coalesced", -1, 1),
            ),
            items = base.items + mapOf(
                lostAndFoundId to listOf(lostDirect),
                lostSubId to listOf(lostNested),
            ),
            loaded = base.loaded + setOf(lostAndFoundId, lostSubId),
        )
        val clipboard = InventoryClipboardPolicy.captureSelection(
            prePurgeState,
            listOf(lostDirect, notecard, lostNested),
        )

        val pruned = InventoryClipboardPolicy.pruneOnFolderDeleted(
            prePurgeState,
            clipboard,
            lostAndFoundId,
        )
        assertEquals(listOf(notecard.id), pruned.map { it.itemId })
    }

    @Test
    fun executeBatchPasteIsolatesPerItemErrorsAndPrunesMissingItems() = runBlocking {
        val base = state()
        val missingItem = item("10000000-0000-4000-8000-000000000020", nestedId, name = "Deleted On Server")
        val transientItem = item("10000000-0000-4000-8000-000000000021", nestedId, name = "Transient Fail")
        val liveState = base.copy(
            items = base.items + (nestedId to (base.items[nestedId].orEmpty() + transientItem)),
        )
        val clipboard = listOf(
            InventoryClipboardItem.from(missingItem),
            InventoryClipboardItem.from(notecard),
            InventoryClipboardItem.from(transientItem),
            InventoryClipboardItem.from(linkToNotecard).copy(assetId = missingItem.id),
        )

        val attempted = mutableListOf<UUID>()
        val result = InventoryClipboardPolicy.executeBatchPaste(
            items = listOf(clipboard[0], clipboard[1], clipboard[2]),
            itemIdOf = { it.itemId },
            clipboard = { clipboard },
            inventoryState = { liveState },
        ) { entry ->
            attempted.add(entry.itemId)
            when (entry.itemId) {
                missingItem.id -> throw IllegalArgumentException("Item not found: ${entry.itemId}")
                transientItem.id -> throw IOException("Temporary network error")
            }
        }

        // All entries were attempted despite the first one failing.
        assertEquals(listOf(missingItem.id, notecard.id, transientItem.id), attempted)
        assertEquals(listOf(notecard.id), result.succeeded.map { it.itemId })
        assertEquals(listOf(missingItem.id, transientItem.id), result.failures.map { it.first.itemId })
        // Missing item and link pointing to missing item are pruned; valid and transiently failed items stay.
        assertEquals(
            listOf(notecard.id, transientItem.id),
            result.prunedClipboard.map { it.itemId },
        )
    }

    @Test(expected = CancellationException::class)
    fun executeBatchPasteRethrowsCancellationException() = runBlocking {
        val state = state()
        val entry = InventoryClipboardItem.from(notecard)
        val _ = InventoryClipboardPolicy.executeBatchPaste(
            items = listOf(entry),
            itemIdOf = { it.itemId },
            clipboard = { listOf(entry) },
            inventoryState = { state },
        ) {
            throw CancellationException("Cancelled")
        }
    }

    @Test
    fun sameGridAndAccountAllowsPasteAndUnloadedLinkResolution() {
        val state = state()
        val gridA = "agni"
        val agentA = UUID.fromString("20000000-0000-4000-8000-000000000001")
        val clipboard = InventoryClipboardPolicy.captureSelection(
            state,
            listOf(notecard, linkToNotecard),
            gridCacheKey = gridA,
            agentId = agentA,
        )
        assertEquals(listOf(gridA, gridA), clipboard.map { it.gridCacheKey })
        assertEquals(listOf(agentA, agentA), clipboard.map { it.agentId })

        assertTrue(
            InventoryClipboardPolicy.canPasteAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentA,
            ),
        )
        assertEquals(
            listOf(notecard.id),
            InventoryClipboardPolicy.pasteCopyEntries(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentA,
            ).map { it.itemId },
        )
        assertTrue(
            InventoryClipboardPolicy.canPasteAsLinkAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentA,
            ),
        )
        assertEquals(
            listOf(notecard.id),
            InventoryClipboardPolicy.pasteLinkPayloads(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentA,
            ).map { it.targetId },
        )

        val unloadedLink = InventoryClipboardItem(
            itemId = UUID.fromString("10000000-0000-4000-8000-000000000099"),
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            name = "Unloaded same-session link",
            description = "",
            canOwnerCopy = true,
            assetId = notecard.id,
            gridCacheKey = gridA,
            agentId = agentA,
        )
        assertEquals(
            notecard.id,
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                state,
                unloadedLink,
                activeGridCacheKey = gridA,
                activeAgentId = agentA,
            )?.targetId,
        )
    }

    @Test
    fun crossGridClipboardEntriesAreRejectedForPasteAndPasteAsLink() {
        val state = state()
        val gridA = "agni"
        val gridB = "osgrid"
        val agentA = UUID.fromString("20000000-0000-4000-8000-000000000001")
        val clipboard = InventoryClipboardPolicy.captureSelection(
            state,
            listOf(notecard, linkToNotecard),
            gridCacheKey = gridA,
            agentId = agentA,
        )

        assertFalse(
            InventoryClipboardPolicy.canPasteAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridB,
                activeAgentId = agentA,
            ),
        )
        assertTrue(
            InventoryClipboardPolicy.pasteCopyEntries(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridB,
                activeAgentId = agentA,
            ).isEmpty(),
        )
        assertFalse(
            InventoryClipboardPolicy.canPasteAsLinkAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridB,
                activeAgentId = agentA,
            ),
        )
        assertTrue(
            InventoryClipboardPolicy.pasteLinkPayloads(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridB,
                activeAgentId = agentA,
            ).isEmpty(),
        )
        assertNull(
            InventoryClipboardPolicy.resolvePasteLinkTarget(
                state,
                clipboard.first(),
                activeGridCacheKey = gridB,
                activeAgentId = agentA,
            ),
        )
    }

    @Test
    fun crossAccountAndDisconnectedClipboardEntriesAreRejected() {
        val state = state()
        val gridA = "agni"
        val agentA = UUID.fromString("20000000-0000-4000-8000-000000000001")
        val agentB = UUID.fromString("20000000-0000-4000-8000-000000000002")
        val clipboard = listOf(
            InventoryClipboardItem.from(notecard, gridCacheKey = gridA, agentId = agentA),
        )

        assertFalse(
            InventoryClipboardPolicy.canPasteAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentB,
            ),
        )
        assertTrue(
            InventoryClipboardPolicy.pasteCopyEntries(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentB,
            ).isEmpty(),
        )
        assertFalse(
            InventoryClipboardPolicy.canPasteAsLinkAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentB,
            ),
        )
        assertTrue(
            InventoryClipboardPolicy.pasteLinkPayloads(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = agentB,
            ).isEmpty(),
        )
        // Disconnected / no active agent must reject scoped entries.
        assertFalse(
            InventoryClipboardPolicy.canPasteAny(
                state,
                customId,
                clipboard,
                activeGridCacheKey = gridA,
                activeAgentId = null,
            ),
        )
        // Unscoped entries must fail closed against an active grid/account session.
        val unscoped = listOf(InventoryClipboardItem.from(notecard))
        assertFalse(
            InventoryClipboardPolicy.canPasteAny(
                state,
                customId,
                unscoped,
                activeGridCacheKey = gridA,
                activeAgentId = agentA,
            ),
        )
    }
}
