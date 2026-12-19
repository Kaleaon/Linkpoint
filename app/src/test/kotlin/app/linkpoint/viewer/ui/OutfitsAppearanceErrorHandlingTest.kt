package app.linkpoint.viewer.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Behavioral and source-contract tests ensuring inventory service IOExceptions (such as Issue #88's
 * `IOException("Inventory service returned an item without an ID.")`) are caught at the UI
 * coroutine boundary and surfaced as user-facing status messages instead of crashing the main thread.
 */
class OutfitsAppearanceErrorHandlingTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun wearOutfitActionCatchesInventoryIoExceptionWithoutCrashing() = runBlocking {
        val status = executeOutfitWearAction(folderName = "Formal", replace = true) {
            throw IOException("Inventory service returned an item without an ID.")
        }
        assertEquals(
            OutfitStatusMessage("Inventory service returned an item without an ID.", isError = true),
            status,
        )
    }

    @Test
    fun addOutfitActionCatchesBlankExceptionWithFallbackMessage() = runBlocking {
        val status = executeOutfitWearAction(folderName = "Jacket", replace = false) {
            throw IOException("")
        }
        assertEquals(
            OutfitStatusMessage("Could not add Jacket", isError = true),
            status,
        )
    }

    @Test
    fun wearOutfitActionReportsSuccessAndRlvaBlock() = runBlocking {
        assertEquals(
            OutfitStatusMessage("Wearing Casual", isError = false),
            executeOutfitWearAction(folderName = "Casual", replace = true) { true },
        )
        assertEquals(
            OutfitStatusMessage("Added Hat", isError = false),
            executeOutfitWearAction(folderName = "Hat", replace = false) { true },
        )
        assertEquals(
            OutfitStatusMessage("Blocked by RLVa", isError = true),
            executeOutfitWearAction(folderName = "Casual", replace = true) { false },
        )
        assertEquals(
            OutfitStatusMessage("Wearing Evening", isError = false),
            executeOutfitWearAction(folderName = "Evening", replace = true) {
                app.linkpoint.core.model.OutfitActionResult.Success()
            },
        )
        assertEquals(
            OutfitStatusMessage("Restricted by collar", isError = true),
            executeOutfitWearAction(folderName = "Evening", replace = true) {
                app.linkpoint.core.model.OutfitActionResult.BlockedByRlva("Restricted by collar")
            },
        )
        assertEquals(
            OutfitStatusMessage("Simulator timed out", isError = true),
            executeOutfitWearAction(folderName = "Evening", replace = false) {
                app.linkpoint.core.model.OutfitActionResult.Failed("Simulator timed out")
            },
        )
        assertEquals(
            OutfitStatusMessage("Could not wear Evening", isError = true),
            executeOutfitWearAction(folderName = "Evening", replace = true) { "unexpected" },
        )
    }

    @Test
    fun wearOutfitActionRethrowsCancellationException() = runBlocking {
        try {
            executeOutfitWearAction(folderName = "Casual", replace = true) {
                throw CancellationException("scope cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected structured-concurrency behavior.
        }
    }

    @Test
    fun folderFetchActionCatchesIoExceptionAndRethrowsCancellation() = runBlocking {
        assertNull(executeInventoryFolderFetch { /* success */ })
        assertEquals(
            "Inventory service answered HTTP 503",
            executeInventoryFolderFetch {
                throw IOException("Inventory service answered HTTP 503")
            },
        )
        assertEquals(
            "Could not load My Outfits folder.",
            executeInventoryFolderFetch("Could not load My Outfits folder.") {
                throw IllegalStateException("   ")
            },
        )
        try {
            executeInventoryFolderFetch {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun outfitsScreenRoutesWearOutfitThroughSafeErrorBoundary() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        assertTrue(
            "Wear button must route wearOutfitFolder through executeOutfitWearAction",
            src.contains("executeOutfitWearAction(folder.name, replace = true)"),
        )
        assertTrue(
            "Add button must route wearOutfitFolder through executeOutfitWearAction",
            src.contains("executeOutfitWearAction(folder.name, replace = false)"),
        )
        assertTrue(
            "OutfitsAppearanceScreen must rethrow CancellationException in error handlers",
            src.contains("catch (e: CancellationException)"),
        )
        assertTrue(
            "OutfitsAppearanceScreen must batch COF and My Outfits via fetchInventoryFolders",
            src.contains("fetchOutfitScreenFolders(") && src.contains("host.session::fetchInventoryFolders"),
        )
        assertTrue(
            "OutfitsAppearanceScreen LaunchedEffect must key on cofId and myOutfitsId inv.loaded membership",
            src.contains("cofId != null && cofId in inv.loaded") &&
                src.contains("myOutfitsId != null && myOutfitsId in inv.loaded"),
        )
        assertFalse(
            "OutfitsAppearanceScreen must not gate in-place saving on nonexistent UpdateWearableAgentInventory",
            src.contains("UpdateWearableAgentInventory"),
        )
        assertFalse(
            "OutfitsAppearanceScreen must not gate in-place saving on nonexistent UpdateAgentInventory",
            src.contains("UpdateAgentInventory"),
        )
        assertTrue(
            "OutfitsAppearanceScreen must delegate in-place save gating to canSaveWearableInPlace",
            src.contains("host.session.canSaveWearableInPlace(selectedSlot, wornItemId)"),
        )
        assertTrue(
            "OutfitsAppearanceScreen must render inline layer chips with stable test tags using ThemedChip",
            src.contains("testTag(\"appearance_layer_chips\")") &&
                src.contains("testTag(\"appearance_layer_\${selectedSlot.name.lowercase()}_\$index\")") &&
                src.contains("ThemedChip("),
        )
        assertTrue(
            "OutfitsAppearanceScreen must also enforce loaded wearable permissions.isModifiable",
            src.contains("activeWearable?.permissions?.isModifiable != false"),
        )
    }

    @Test
    fun appearanceEditorInPlaceSaveFollowsFetchedWearablePermissions() {
        val loadedModifiable = WearableLoadState.Loaded(
            app.linkpoint.core.scene.LLWearable.createDefault(
                app.linkpoint.core.model.WearableType.SHAPE,
                "Modifiable Shape",
            ),
        )
        val loadedNoModify = WearableLoadState.Loaded(
            app.linkpoint.core.scene.LLWearable(
                version = 22,
                name = "Locked Shape",
                typeCode = app.linkpoint.core.model.WearableType.SHAPE.code,
                permissions = app.linkpoint.core.scene.WearablePermissions(
                    baseMask = app.linkpoint.core.scene.WearablePermissions.PERM_COPY,
                    ownerMask = app.linkpoint.core.scene.WearablePermissions.PERM_COPY,
                ),
            ),
        )

        // Before fetchWornWearable completes (unloaded -> fail closed): disabled.
        assertFalse(
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = WearableLoadState.Loading,
                isSlotDirty = true,
                canModify = false,
                hasRequiredCap = false,
                saving = false,
                syncActive = false,
            ),
        )

        // After fetchWornWearable completes for a modifiable wearable: enabled.
        assertTrue(
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = loadedModifiable,
                isSlotDirty = true,
                canModify = loadedModifiable.wearable.permissions.isModifiable,
                hasRequiredCap = true,
                saving = false,
                syncActive = false,
            ),
        )

        // After fetchWornWearable completes for a no-modify wearable: stays disabled.
        assertFalse(
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = loadedNoModify,
                isSlotDirty = true,
                canModify = loadedNoModify.wearable.permissions.isModifiable,
                hasRequiredCap = false,
                saving = false,
                syncActive = false,
            ),
        )
    }

    @Test
    fun outfitsScreenBatchesUnloadedCofAndMyOutfitsIntoSingleCall() = runBlocking {
        val cofId = UUID(0, 101)
        val myOutfitsId = UUID(0, 102)
        val calls = mutableListOf<List<UUID>>()

        // Initial load with both unloaded -> 1 batched call with [cofId, myOutfitsId].
        assertNull(
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = emptySet(),
                fetchFolders = { calls += it },
            ),
        )
        assertEquals(listOf(listOf(cofId, myOutfitsId)), calls)

        // Initial load when cofId is already loaded -> only myOutfitsId is requested.
        calls.clear()
        assertNull(
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = setOf(cofId),
                fetchFolders = { calls += it },
            ),
        )
        assertEquals(listOf(listOf(myOutfitsId)), calls)

        // Initial load when both are already loaded -> 0 calls.
        calls.clear()
        assertNull(
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = setOf(cofId, myOutfitsId),
                fetchFolders = { calls += it },
            ),
        )
        assertTrue(calls.isEmpty())

        // Refresh (loadedFolders = null) -> 1 batched call with both folders.
        assertNull(
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = null,
                fetchFolders = { calls += it },
            ),
        )
        assertEquals(listOf(listOf(cofId, myOutfitsId)), calls)
    }

    @Test
    fun outfitsScreenBatchFetchHandlesErrorsAndRethrowsCancellation() = runBlocking {
        val cofId = UUID(0, 201)
        val myOutfitsId = UUID(0, 202)
        assertEquals(
            "Could not refresh outfit folders.",
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = null,
                fallbackError = "Could not refresh outfit folders.",
                fetchFolders = { throw IOException("  ") },
            ),
        )
        try {
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = null,
                fetchFolders = { throw CancellationException("cancelled") },
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun shapeSyncActionGuardsDisconnectedCatchesExceptionsAndRethrowsCancellation() = runBlocking {
        assertEquals(
            "Disconnected",
            executeShapeSyncAction(isConnected = false, disconnectedError = "Disconnected") {
                error("Should not execute when disconnected")
            },
        )
        assertNull(
            executeShapeSyncAction(isConnected = true) { true },
        )
        assertEquals(
            "Upload timed out",
            executeShapeSyncAction(isConnected = true) {
                throw IOException("Upload timed out")
            },
        )
        try {
            executeShapeSyncAction(isConnected = true) {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected structured-concurrency behavior.
        }
    }

    @Test
    fun rebakeActionGuardsDisconnectedAndCatchesExceptions() {
        assertEquals(
            "Offline",
            executeRebakeAction(isConnected = false, disconnectedError = "Offline") {
                error("Should not run when offline")
            },
        )
        assertNull(executeRebakeAction(isConnected = true) { /* ok */ })
        assertEquals(
            "Sim unavailable",
            executeRebakeAction(isConnected = true) {
                throw IllegalStateException("Sim unavailable")
            },
        )
    }

    @Test
    fun bodyShapeAndBomCardEnforceLiveStatusAndInteractiveWearableChips() {
        val screenSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val dialogSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitBomDialogs.kt")

        assertTrue(
            "BodyShapeSlidersTab must observe appearanceSyncState",
            screenSrc.contains("host.session.appearanceSyncState.collectAsState()"),
        )
        assertTrue(
            "BodyShapeSlidersTab must route shape sync through executeShapeSyncAction",
            screenSrc.contains("executeShapeSyncAction("),
        )
        assertTrue(
            "BodyShapeSlidersTab must offer Save as New Shape",
            screenSrc.contains("shape_save_as_new"),
        )
        assertTrue(
            "BomWearablesStatusCard must observe appearanceSyncState",
            dialogSrc.contains("host.session.appearanceSyncState.collectAsState()"),
        )
        assertTrue(
            "BomWearablesStatusCard must provide a Retry button on bake failure",
            dialogSrc.contains("outfits_rebake_retry_button"),
        )
        assertTrue(
            "BomWearablesStatusCard must open a wearable quick action ThemedBottomSheet",
            dialogSrc.contains("ThemedBottomSheet(") && dialogSrc.contains("wearable_quick_action_sheet"),
        )
        assertTrue(
            "BomWearablesStatusCard must not leave worn wearable chips with an empty onClick handler",
            !dialogSrc.contains("onClick = {}"),
        )
        val onRebakeStart = screenSrc.indexOf("onRebake = {")
        assertTrue("OutfitsAppearanceScreen must wire onRebake", onRebakeStart >= 0)
        val onRebakeEnd = screenSrc.indexOf("onTakeOffWearable =", onRebakeStart)
        assertTrue("onTakeOffWearable must follow onRebake", onRebakeEnd > onRebakeStart)
        val onRebakeBlock = screenSrc.substring(onRebakeStart, onRebakeEnd)
        assertEquals(
            "onRebake must invoke host.session.rebakeAvatarTextures() only inside executeRebakeAction",
            1,
            Regex("""rebakeAvatarTextures\(\)""").findAll(onRebakeBlock).count(),
        )
    }

    @Test
    fun wearableInPlaceSaveSurfacesErrorsInsteadOfSavedAndReportsSuccessOnlyWhenConfirmed() = runBlocking {
        // 1. Disconnected -> error, not saved.
        val offline = executeWearableInPlaceSave(
            isConnected = false,
            disconnectedError = "Disconnected",
        ) {
            error("Should not run when disconnected")
        }
        assertFalse(offline.saved)
        assertEquals("Disconnected", offline.errorMessage)

        // 2. Unconfirmed simulator update exception -> error banner, NOT saved.
        val unconfirmed = executeWearableInPlaceSave(isConnected = true) {
            throw IOException("Simulator did not confirm inventory update for \"My Shirt\". Try again or use Save As Copy.")
        }
        assertFalse(unconfirmed.saved)
        assertEquals(
            "Simulator did not confirm inventory update for \"My Shirt\". Try again or use Save As Copy.",
            unconfirmed.errorMessage,
        )

        // 3. Metadata hydration failure -> error banner, NOT saved.
        val metadataError = executeWearableInPlaceSave(isConnected = true) {
            throw IllegalStateException("Could not load inventory metadata for worn shirt. Use Save As Copy instead.")
        }
        assertFalse(metadataError.saved)
        assertEquals(
            "Could not load inventory metadata for worn shirt. Use Save As Copy instead.",
            metadataError.errorMessage,
        )

        // 4. AppearanceSyncState.Failed after upload -> error banner, NOT saved.
        val bakeFailed = executeWearableInPlaceSave(
            isConnected = true,
            currentSyncState = { app.linkpoint.core.model.AppearanceSyncState.Failed("Bake timed out") },
        ) {
            // Upload succeeded but rebake failed.
        }
        assertFalse(bakeFailed.saved)
        assertEquals("Bake timed out", bakeFailed.errorMessage)

        // 5. Confirmed save with non-Failed sync state -> saved = true, no error.
        var cleared = false
        val ok = executeWearableInPlaceSave(
            isConnected = true,
            clearSyncStatus = { cleared = true },
            currentSyncState = { app.linkpoint.core.model.AppearanceSyncState.Succeeded("Saved shirt") },
        ) {
            // Confirmed.
        }
        assertTrue(cleared)
        assertTrue(ok.saved)
        assertNull(ok.errorMessage)

        // 6. CancellationException propagates.
        try {
            val _ = executeWearableInPlaceSave(isConnected = true) {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected.
        }

        // 7. Contract: OutfitsAppearanceScreen routes Save through executeWearableInPlaceSave and BodyShapeStudio handles !syncedOk.
        val screenSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val studioSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BodyShapeStudio.kt")
        assertTrue(
            "OutfitsAppearanceScreen must route in-place wearable save through executeWearableInPlaceSave",
            screenSrc.contains("executeWearableInPlaceSave("),
        )
        assertTrue(
            "BodyShapeStudio must surface failure when saveAndSyncShape returns false",
            studioSrc.contains("else if (!syncedOk)"),
        )
    }
}
