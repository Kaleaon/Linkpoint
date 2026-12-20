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
            OutfitStatusMessage("Could not wear Formal", isError = true),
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
            "Could not load inventory folder.",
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
            "Shape sync failed.",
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
            "Rebake unavailable.",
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
            "AppearanceSyncStatusBanner must provide a Retry button on bake failure",
            dialogSrc.contains("outfits_rebake_retry_button"),
        )
        assertTrue(
            "BomWearablesStatusCard must not leave chips with an empty onClick handler",
            !dialogSrc.contains("onClick = {}"),
        )
        val onRebakeStart = screenSrc.indexOf("val onRebakeAction:")
        assertTrue("OutfitsAppearanceScreen must define onRebakeAction", onRebakeStart >= 0)
        val onRebakeEnd = screenSrc.indexOf("LazyColumn(", onRebakeStart)
        assertTrue("LazyColumn must follow onRebakeAction", onRebakeEnd > onRebakeStart)
        val onRebakeBlock = screenSrc.substring(onRebakeStart, onRebakeEnd)
        assertEquals(
            "onRebakeAction must invoke host.session.rebakeAvatarTextures() only inside executeRebakeAction",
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
            "Could not save wearable",
            unconfirmed.errorMessage,
        )

        // 3. Metadata hydration failure -> error banner, NOT saved.
        val metadataError = executeWearableInPlaceSave(isConnected = true) {
            throw IllegalStateException("Could not load inventory metadata for worn shirt. Use Save As Copy instead.")
        }
        assertFalse(metadataError.saved)
        assertEquals(
            "Could not save wearable",
            metadataError.errorMessage,
        )

        // 4. AppearanceSyncState.Failed (pre-upload, persisted = false) -> error banner, NOT saved.
        val uploadFailedState = executeWearableInPlaceSave(
            isConnected = true,
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Failed(
                    app.linkpoint.core.model.AppearanceSyncFailureReason.GridBakeRequestFailed("Bake timed out"),
                )
            },
        ) {
            // Failed without persisting.
        }
        assertFalse(uploadFailedState.saved)
        assertEquals("Could not save wearable", uploadFailedState.errorMessage)

        // 4b. AppearanceSyncState.Failed(persisted = true) -> saved = true alongside rebake error banner.
        val rebakeFailed = executeWearableInPlaceSave(
            isConnected = true,
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Failed(
                    failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.WearableUploadedBakeFailed,
                    persisted = true,
                )
            },
        ) {
            // Upload succeeded, only grid rebake failed.
        }
        assertTrue(rebakeFailed.saved)
        assertEquals(
            "Could not save wearable",
            rebakeFailed.errorMessage,
        )

        // 5. Confirmed save with non-Failed sync state -> saved = true, no error.
        var cleared = false
        val ok = executeWearableInPlaceSave(
            isConnected = true,
            clearSyncStatus = { cleared = true },
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Succeeded(
                    app.linkpoint.core.model.AppearanceSyncSuccessReason.SavedWearable(
                        app.linkpoint.core.model.WearableType.SHIRT,
                        "Saved shirt",
                    ),
                )
            },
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

    @Test
    fun wearableCopySaveGuardsDisconnectedClearsSyncAndReconcilesOnBakeFailure() = runBlocking {
        val copiedWorn = app.linkpoint.core.model.WornWearable(
            wearableType = app.linkpoint.core.model.WearableType.SHIRT,
            itemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111101"),
            assetId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111102"),
            name = "My Shirt (Copy)",
        )

        // 1. Disconnected -> returns disconnected error without clearing sync status or running action.
        var clearedWhileOffline = false
        val offline = executeWearableCopySave(
            isConnected = false,
            disconnectedError = "Disconnected",
            clearSyncStatus = { clearedWhileOffline = true },
        ) {
            error("Should not run when disconnected")
        }
        assertFalse(clearedWhileOffline)
        assertNull(offline.newWorn)
        assertEquals("Disconnected", offline.errorMessage)

        // 2. Clears stale sync status before invoking action so old failures cannot leak.
        var syncState: app.linkpoint.core.model.AppearanceSyncState =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                app.linkpoint.core.model.AppearanceSyncFailureReason.SaveWearableFailed(isCopy = true, detail = "Stale failure"),
            )
        val events = mutableListOf<String>()
        val ok = executeWearableCopySave(
            isConnected = true,
            clearSyncStatus = {
                events += "clear"
                syncState = app.linkpoint.core.model.AppearanceSyncState.Idle
            },
            currentSyncState = { syncState },
        ) {
            events += "action"
            syncState = app.linkpoint.core.model.AppearanceSyncState.Succeeded(
                app.linkpoint.core.model.AppearanceSyncSuccessReason.SavedWearableCopyBaked("Saved copy"),
            )
            copiedWorn
        }
        assertEquals(listOf("clear", "action"), events)
        assertEquals(copiedWorn, ok.newWorn)
        assertNull(ok.errorMessage)

        // 3. Bake failure after copy was worn -> preserves newWorn alongside bake errorMessage.
        val bakeFailed = executeWearableCopySave(
            isConnected = true,
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Failed(
                    app.linkpoint.core.model.AppearanceSyncFailureReason.GridBakeRequestFailed("Bake timed out"),
                )
            },
        ) {
            copiedWorn
        }
        assertEquals(copiedWorn, bakeFailed.newWorn)
        assertEquals("Could not save wearable copy", bakeFailed.errorMessage)

        // 4. Failure without context falls back to default error string while preserving newWorn.
        val blankBakeFailed = executeWearableCopySave(
            isConnected = true,
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Failed(
                    app.linkpoint.core.model.AppearanceSyncFailureReason.GridBakeRequestFailed(),
                )
            },
        ) {
            copiedWorn
        }
        assertEquals(copiedWorn, blankBakeFailed.newWorn)
        assertEquals("Could not save wearable copy", blankBakeFailed.errorMessage)

        // 5. Upload exception -> newWorn is null and generic fallback error is surfaced without leaking raw message.
        val uploadFailed = executeWearableCopySave(isConnected = true) {
            throw IOException("Asset upload failed")
        }
        assertNull(uploadFailed.newWorn)
        assertEquals("Could not save wearable copy", uploadFailed.errorMessage)

        // 6. CancellationException propagates.
        try {
            val _ = executeWearableCopySave(isConnected = true) {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun shapeSyncSeparatesPersistenceFromRebakeFailureAndRethrowsCancellation() = runBlocking {
        // 1. Disconnected -> not persisted, not baked.
        var clearedOffline = false
        val offline = executeShapeSync(
            isConnected = false,
            disconnectedError = "Disconnected",
            clearSyncStatus = { clearedOffline = true },
        ) {
            error("Should not run when disconnected")
        }
        assertFalse(clearedOffline)
        assertFalse(offline.persisted)
        assertFalse(offline.baked)
        assertEquals("Disconnected", offline.errorMessage)

        // 2. Post-upload rebake failure (persisted = true) -> persisted = true, baked = false, errorMessage set.
        var clearedOnRebakeFail = false
        val rebakeFailed = executeShapeSync(
            isConnected = true,
            clearSyncStatus = { clearedOnRebakeFail = true },
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Failed(
                    failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.ShapeUploadedBakeFailed,
                    persisted = true,
                )
            },
        ) {
            false
        }
        assertTrue(clearedOnRebakeFail)
        assertTrue(rebakeFailed.persisted)
        assertFalse(rebakeFailed.baked)
        assertEquals(
            "Shape sync failed.",
            rebakeFailed.errorMessage,
        )

        // 3. Pre-upload failure (persisted = false) -> persisted = false, baked = false.
        val uploadFailed = executeShapeSync(
            isConnected = true,
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Failed(
                    failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveShapeFailed(
                        isNewShape = false,
                        detail = "Asset upload failed",
                    ),
                    persisted = false,
                )
            },
        ) {
            false
        }
        assertFalse(uploadFailed.persisted)
        assertFalse(uploadFailed.baked)
        assertEquals("Shape sync failed.", uploadFailed.errorMessage)

        // 4. Full success -> persisted = true, baked = true, no error.
        val ok = executeShapeSync(
            isConnected = true,
            currentSyncState = {
                app.linkpoint.core.model.AppearanceSyncState.Succeeded(
                    app.linkpoint.core.model.AppearanceSyncSuccessReason.SavedAndSyncedShape,
                )
            },
        ) {
            true
        }
        assertTrue(ok.persisted)
        assertTrue(ok.baked)
        assertNull(ok.errorMessage)

        // 5. CancellationException propagates.
        try {
            val _ = executeShapeSync(isConnected = true) {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun retryActionRoutesNonShapeInPlaceFailureToInPlaceUpload() {
        val skinItemId = UUID.fromString("11111111-1111-4111-8111-111111111101")
        val failedNotPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveWearableFailed(
                    isCopy = false,
                    detail = "Asset upload failed",
                ),
                retryable = true,
                persisted = false,
            )

        assertEquals(
            AppearanceEditorRetryAction.RetryWearableInPlace,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SKIN,
                wornItemId = skinItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = FailedWearableSaveIntent.InPlace(
                    slot = app.linkpoint.core.model.WearableType.SKIN,
                    itemId = skinItemId,
                ),
                canModify = true,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )

        // Even with no recorded intent, a modifiable non-shape wearable with persisted = false retries in-place.
        assertEquals(
            AppearanceEditorRetryAction.RetryWearableInPlace,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHIRT,
                wornItemId = skinItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = null,
                canModify = true,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )
    }

    @Test
    fun retryActionRoutesNonShapeCopyFailureToCopySaveWithChosenName() {
        val shirtItemId = UUID.fromString("22222222-2222-4222-8222-222222222201")
        val otherItemId = UUID.fromString("22222222-2222-4222-8222-222222222202")
        val failedNotPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveWearableFailed(
                    isCopy = true,
                    detail = "Copy upload failed",
                ),
                retryable = true,
                persisted = false,
            )
        val copyIntent =
            FailedWearableSaveIntent.Copy(
                slot = app.linkpoint.core.model.WearableType.SHIRT,
                itemId = shirtItemId,
                chosenName = "My Shirt (Edited)",
            )

        // Matching slot + itemId retries the copy save with the exact chosenName, even on read-only wearables.
        assertEquals(
            AppearanceEditorRetryAction.RetryWearableCopy("My Shirt (Edited)"),
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHIRT,
                wornItemId = shirtItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = copyIntent,
                canModify = false,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )

        // Mismatched itemId ignores the stale copy intent and falls back to in-place for modifiable or copy dialog for read-only.
        assertEquals(
            AppearanceEditorRetryAction.RetryWearableInPlace,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHIRT,
                wornItemId = otherItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = copyIntent,
                canModify = true,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )
        assertEquals(
            AppearanceEditorRetryAction.OpenSaveCopyDialog,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHIRT,
                wornItemId = otherItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = copyIntent,
                canModify = false,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )
    }

    @Test
    fun retryActionOpensCopyDialogForReadOnlyNonShapeWithoutCopyIntent() {
        val hairItemId = UUID.fromString("33333333-3333-4333-8333-333333333301")
        val failedNotPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveWearableFailed(
                    isCopy = false,
                    detail = "Wearable is read-only",
                ),
                retryable = true,
                persisted = false,
            )

        assertEquals(
            AppearanceEditorRetryAction.OpenSaveCopyDialog,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.HAIR,
                wornItemId = hairItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = null,
                canModify = false,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )
    }

    @Test
    fun retryActionRebakesForAllSlotsWhenPersistedIsTrue() {
        val itemId = UUID.fromString("44444444-4444-4444-8444-444444444401")
        val failedPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.WearableUploadedBakeFailed,
                retryable = true,
                persisted = true,
            )

        for (slot in listOf(
            app.linkpoint.core.model.WearableType.SHAPE,
            app.linkpoint.core.model.WearableType.SKIN,
            app.linkpoint.core.model.WearableType.SHIRT,
        )) {
            assertEquals(
                "persisted = true must route $slot to Rebake",
                AppearanceEditorRetryAction.Rebake,
                resolveAppearanceEditorRetryAction(
                    selectedSlot = slot,
                    wornItemId = itemId,
                    syncState = failedPersisted,
                    lastFailedWearableSave = FailedWearableSaveIntent.Copy(slot, itemId, "Saved Copy"),
                    canModify = true,
                    hasActiveWearable = true,
                    savingWearable = false,
                    isSyncActive = false,
                ),
            )
        }
    }

    @Test
    fun retryActionPreservesShapeRetryAndIgnoresBlockedNonShapeRetry() {
        val itemId = UUID.fromString("55555555-5555-4555-8555-555555555501")
        val failedNotPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveShapeFailed(
                    isNewShape = false,
                    detail = "Upload failed",
                ),
                retryable = true,
                persisted = false,
            )

        // Shape slot still routes to RetryShapeInPlace when persisted = false.
        assertEquals(
            AppearanceEditorRetryAction.RetryShapeInPlace,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHAPE,
                wornItemId = itemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = null,
                canModify = true,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
            ),
        )

        // Blocked non-shape retries return Ignore so onRetry does not call rebakeAction or clear the banner.
        assertEquals(
            AppearanceEditorRetryAction.Ignore,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SKIN,
                wornItemId = itemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = FailedWearableSaveIntent.InPlace(
                    app.linkpoint.core.model.WearableType.SKIN,
                    itemId,
                ),
                canModify = true,
                hasActiveWearable = true,
                savingWearable = true,
                isSyncActive = false,
            ),
        )
        assertEquals(
            AppearanceEditorRetryAction.Ignore,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SKIN,
                wornItemId = itemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = FailedWearableSaveIntent.InPlace(
                    app.linkpoint.core.model.WearableType.SKIN,
                    itemId,
                ),
                canModify = true,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = true,
            ),
        )
        assertEquals(
            AppearanceEditorRetryAction.Ignore,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SKIN,
                wornItemId = itemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = FailedWearableSaveIntent.InPlace(
                    app.linkpoint.core.model.WearableType.SKIN,
                    itemId,
                ),
                canModify = true,
                hasActiveWearable = false,
                savingWearable = false,
                isSyncActive = false,
            ),
        )
    }

    @Test
    fun retryActionRoutesShapeSaveAsNewFailureToRetryShapeSaveAsNewWithCustomName() {
        val shapeItemId = UUID.fromString("66666666-6666-4666-8666-666666666601")
        val failedNotPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveShapeFailed(
                    isNewShape = true,
                    detail = "Upload failed",
                ),
                retryable = true,
                persisted = false,
            )
        val failedPersisted =
            app.linkpoint.core.model.AppearanceSyncState.Failed(
                failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.ShapeUploadedBakeFailed,
                retryable = true,
                persisted = true,
            )
        val saveAsNewRequest = ShapeSyncRetryRequest(
            saveAsNew = true,
            newShapeName = "My Custom Shape",
        )

        assertEquals(
            AppearanceEditorRetryAction.RetryShapeSaveAsNew("My Custom Shape"),
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHAPE,
                wornItemId = shapeItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = null,
                canModify = false,
                hasActiveWearable = false,
                savingWearable = false,
                isSyncActive = false,
                shapeSyncRetryRequest = saveAsNewRequest,
            ),
        )

        // Post-persistence failure still routes to Rebake even if a retry request were present.
        assertEquals(
            AppearanceEditorRetryAction.Rebake,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHAPE,
                wornItemId = shapeItemId,
                syncState = failedPersisted,
                lastFailedWearableSave = null,
                canModify = false,
                hasActiveWearable = false,
                savingWearable = false,
                isSyncActive = false,
                shapeSyncRetryRequest = saveAsNewRequest,
            ),
        )

        // In-place shape retry request or null defaults to RetryShapeInPlace.
        assertEquals(
            AppearanceEditorRetryAction.RetryShapeInPlace,
            resolveAppearanceEditorRetryAction(
                selectedSlot = app.linkpoint.core.model.WearableType.SHAPE,
                wornItemId = shapeItemId,
                syncState = failedNotPersisted,
                lastFailedWearableSave = null,
                canModify = true,
                hasActiveWearable = true,
                savingWearable = false,
                isSyncActive = false,
                shapeSyncRetryRequest = ShapeSyncRetryRequest(saveAsNew = false, newShapeName = null),
            ),
        )
    }
}
