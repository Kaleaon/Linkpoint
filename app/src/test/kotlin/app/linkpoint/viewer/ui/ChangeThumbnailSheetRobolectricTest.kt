package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.AssetUploadResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.UploadQuoteExpiredException
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.OutfitThumbnailProvenance
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
class ChangeThumbnailSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000001001")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000001002")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000001003")
    private val texturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000001004")
    private val trashFolderId = UUID.fromString("00000000-0000-4000-8000-000000001005")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000001006")
    private val syncedThumbId = UUID.fromString("11111111-2222-4333-8444-555555555555")
    private val legacyThumbId = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa")
    private val uploadedAssetId = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff")

    @Test
    fun resolveOutfitRemoteTextureIdPrioritizesSyncedThumbnailOverLegacyLink() {
        val legacyTexItem = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000001010"),
            parentId = texturesFolderId,
            name = "Legacy Outfit Snapshot",
            description = "",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            flags = 0,
            assetId = legacyThumbId,
        )
        val legacyLink = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000001011"),
            parentId = outfitFolderId,
            name = "Legacy Outfit Snapshot",
            description = "",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            flags = 0,
            assetId = legacyTexItem.id,
        )
        val outfitWithSynced = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Cyber Streetwear",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )
        val outfitLegacyOnly = outfitWithSynced.copy(thumbnailId = null)
        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                texturesFolderId to InventoryFolder(texturesFolderId, rootId, "Textures", 0, 1),
                outfitFolderId to outfitWithSynced,
            ),
            items = mapOf(
                texturesFolderId to listOf(legacyTexItem),
                outfitFolderId to listOf(legacyLink),
            ),
        )

        assertEquals(syncedThumbId, resolveOutfitRemoteTextureId(outfitWithSynced, inv))
        assertEquals(legacyThumbId, resolveOutfitRemoteTextureId(outfitLegacyOnly, inv))
        assertNull(
            resolveOutfitRemoteTextureId(
                outfitLegacyOnly,
                inv.copy(items = emptyMap()),
            ),
        )
    }

    @Test
    fun changeThumbnailSheetDisplaysApprovedActionsAndTouchTargetsWhenAisSupported() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Cyber Streetwear",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = {},
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_title").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("change_thumbnail_preview").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("change_thumbnail_sync_caption").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Synced across Second Life viewers").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("change_thumbnail_pick_inventory")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("change_thumbnail_save_local")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun changeThumbnailSheetShowsUnavailableCaptionAndAllowsLocalSaveWhenAisUnsupported() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "OpenSim Look",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )
        var capturedStatus: String? = null
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = {},
                    onStatusMessage = { msg, _ -> capturedStatus = msg },
                    aisSupportedOverride = false,
                    onCaptureViewportBitmap = {
                        Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.BLUE)
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("AISv3 thumbnail sync unavailable on this grid · Local preview only")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("change_thumbnail_pick_inventory").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("change_thumbnail_save_local")
            .performScrollTo()
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) { capturedStatus != null }
        assertTrue(capturedStatus?.contains("thumbnail", ignoreCase = true) == true)
    }

    @Test
    fun captureAndUploadShowsFeeQuoteDialogAndNeverChargesWhenCancelled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Neon Armor",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )
        val quoteRequests = AtomicInteger(0)
        val confirmCalls = AtomicInteger(0)
        val updateCalls = AtomicInteger(0)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = {},
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                    onCaptureViewportBitmap = {
                        Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.GREEN)
                        }
                    },
                    onRequestUploadQuote = { name ->
                        val _ = quoteRequests.incrementAndGet()
                        AssetUploadQuote(
                            assetType = "texture",
                            inventoryType = "texture",
                            assetTypeCode = 0,
                            invTypeCode = 0,
                            folderId = texturesFolderId,
                            name = name,
                            description = "Thumbnail",
                            nextOwnerMask = 0x7FFFFFFF,
                            uploaderUrl = "https://sim.example.test/upload/1",
                            uploadPrice = 10,
                        )
                    },
                    onConfirmUpload = { quote, _ ->
                        val _ = confirmCalls.incrementAndGet()
                        AssetUploadResult(
                            assetId = uploadedAssetId,
                            inventoryItemId = UUID.randomUUID(),
                            folderId = quote.folderId,
                            uploadPrice = quote.uploadPrice,
                        )
                    },
                    onUpdateThumbnail = {
                        val _ = updateCalls.incrementAndGet()
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Step 1: tap Capture & Upload Snapshot -> pick Capture Viewport
        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("change_thumbnail_source_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("change_thumbnail_source_viewport").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("change_thumbnail_fee_confirm_dialog")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Guardrail: Fee confirmation dialog MUST appear and confirmUpload MUST NOT be called yet
        val _ = composeRule.onNodeWithTag("change_thumbnail_fee_confirm_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Confirm Thumbnail Upload").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Upload for L$10").assertIsDisplayed()
        assertEquals(1, quoteRequests.get())
        assertEquals(0, confirmCalls.get())
        assertEquals(0, updateCalls.get())

        // Canceling must never charge
        val _ = composeRule.onNodeWithTag("change_thumbnail_fee_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(0, confirmCalls.get())
        assertEquals(0, updateCalls.get())
    }

    @Test
    fun captureAndUploadChargesAndSyncsOnlyAfterExplicitConfirmation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Neon Armor",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )
        val confirmCalls = AtomicInteger(0)
        var syncedId: UUID? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = {},
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                    onCaptureViewportBitmap = {
                        Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.RED)
                        }
                    },
                    onRequestUploadQuote = { name ->
                        AssetUploadQuote(
                            assetType = "texture",
                            inventoryType = "texture",
                            assetTypeCode = 0,
                            invTypeCode = 0,
                            folderId = texturesFolderId,
                            name = name,
                            description = "Thumbnail",
                            nextOwnerMask = 0x7FFFFFFF,
                            uploaderUrl = "https://sim.example.test/upload/2",
                            uploadPrice = 10,
                        )
                    },
                    onConfirmUpload = { quote, j2cBytes ->
                        val _ = confirmCalls.incrementAndGet()
                        assertTrue(j2cBytes.isNotEmpty())
                        AssetUploadResult(
                            assetId = uploadedAssetId,
                            inventoryItemId = UUID.randomUUID(),
                            folderId = quote.folderId,
                            uploadPrice = quote.uploadPrice,
                        )
                    },
                    onUpdateThumbnail = { newId ->
                        syncedId = newId
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("change_thumbnail_source_viewport").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("change_thumbnail_fee_confirm")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("change_thumbnail_fee_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { syncedId != null }

        assertEquals(1, confirmCalls.get())
        assertEquals(uploadedAssetId, syncedId)
    }

    @Test
    fun inventoryActionBottomSheetShowsChangeThumbnailForMutableTarget() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val mutableItem = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000001020"),
            parentId = texturesFolderId,
            name = "Custom Crate",
            description = "",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
            thumbnailId = syncedThumbId,
        )
        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                texturesFolderId to InventoryFolder(texturesFolderId, rootId, "Objects", 6, 1),
                trashFolderId to InventoryFolder(trashFolderId, rootId, "Trash", 14, 1),
                libraryRootId to InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
            ),
            items = mapOf(
                texturesFolderId to listOf(mutableItem),
            ),
        )
        var clickedTarget: InventoryTarget? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(mutableItem),
                    inv = inv,
                    host = app.host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onNewNotecard = {},
                    onWearFolderOutfit = { _, _ -> },
                    onOpenAttachmentPicker = {},
                    onOutfitNotice = {},
                    onOutfitError = {},
                    onUnpackBox = {},
                    onRezItem = {},
                    onAddAnimationToAo = {},
                    onCreateSubfolder = {},
                    onRename = {},
                    onMove = {},
                    onCopy = {},
                    onShare = {},
                    onProperties = {},
                    onCreateLink = {},
                    onRestoreFromTrash = {},
                    onMoveToTrash = {},
                    onDeletePermanentlyRequest = {},
                    onEmptyTrashRequest = {},
                    onChangeThumbnail = { clickedTarget = it },
                    aisThumbnailSupportedOverride = true,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_sheet_header_thumbnail").assertIsDisplayed()
        val changeThumbRow = composeRule.onNodeWithTag("inventory_sheet_change_thumbnail")
        val _ = changeThumbRow.performScrollTo()
        val _ = changeThumbRow.assertIsDisplayed()
        val _ = changeThumbRow.assertHeightIsAtLeast(48.dp)
        val _ = changeThumbRow.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(InventoryTarget.Item(mutableItem), clickedTarget)
    }

    @Test
    fun inventoryActionBottomSheetHidesChangeThumbnailForTrashTarget() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val trashItem = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000001021"),
            parentId = trashFolderId,
            name = "Discarded Crate",
            description = "",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )
        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                trashFolderId to InventoryFolder(trashFolderId, rootId, "Trash", 14, 1),
                libraryRootId to InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
            ),
            items = mapOf(
                trashFolderId to listOf(trashItem),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(trashItem),
                    inv = inv,
                    host = app.host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onNewNotecard = {},
                    onWearFolderOutfit = { _, _ -> },
                    onOpenAttachmentPicker = {},
                    onOutfitNotice = {},
                    onOutfitError = {},
                    onUnpackBox = {},
                    onRezItem = {},
                    onAddAnimationToAo = {},
                    onCreateSubfolder = {},
                    onRename = {},
                    onMove = {},
                    onCopy = {},
                    onShare = {},
                    onProperties = {},
                    onCreateLink = {},
                    onRestoreFromTrash = {},
                    onMoveToTrash = {},
                    onDeletePermanentlyRequest = {},
                    onEmptyTrashRequest = {},
                    onChangeThumbnail = {},
                    aisThumbnailSupportedOverride = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_change_thumbnail").assertDoesNotExist()
    }

    @Test
    fun encodeThumbnailBitmapToJ2cDownscalesOversizedBitmapWithin256PxTarget() {
        val oversized = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(32, 160, 224))
        }
        try {
            val j2cBytes = encodeThumbnailBitmapToJ2c(oversized)
            assertTrue("Encoded J2C payload must be non-empty", j2cBytes.isNotEmpty())
            assertFalse("Caller bitmap must not be recycled by encoder", oversized.isRecycled)

            val decoded = J2kDecoder.decode(j2cBytes)
            assertTrue("Decoded J2C width ${decoded.width} must be <= 256", decoded.width <= 256)
            assertTrue("Decoded J2C height ${decoded.height} must be <= 256", decoded.height <= 256)
        } finally {
            if (!oversized.isRecycled) {
                oversized.recycle()
            }
        }
    }

    @Test
    fun clearThumbnailButtonDisabledWhenNoThumbnailIsSet() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val folderWithoutThumb = InventoryFolder(
            id = UUID.fromString("00000000-0000-4000-8000-000000002001"),
            parentId = rootId,
            name = "Empty Folder",
            typeDefault = -1,
            version = 1,
            thumbnailId = Messages.NULL_UUID,
        )
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.GeneralFolder(folderWithoutThumb),
                    onDismiss = {},
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    @Test
    fun clearThumbnailButtonEnabledForLocalOnlyOutfitPreview() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val localOnlyOutfitId = UUID.fromString("00000000-0000-4000-8000-000000002002")
        val localBitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        try {
            assertTrue(app.host.saveOutfitThumbnail(localOnlyOutfitId, localBitmap))
            val outfit = InventoryFolder(
                id = localOnlyOutfitId,
                parentId = myOutfitsId,
                name = "Local Preview Outfit",
                typeDefault = 47,
                version = 1,
                thumbnailId = null,
            )
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    ChangeThumbnailSheet(
                        host = app.host,
                        target = ChangeThumbnailTarget.OutfitFolder(outfit),
                        onDismiss = {},
                        onStatusMessage = { _, _ -> },
                        aisSupportedOverride = false,
                    )
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
                        .performScrollTo()
                        .assertIsEnabled()
                    true
                }.getOrDefault(false)
            }
            val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
                .performScrollTo()
                .assertIsEnabled()
        } finally {
            val _ = app.host.deleteOutfitThumbnail(localOnlyOutfitId)
            if (!localBitmap.isRecycled) {
                localBitmap.recycle()
            }
        }
    }

    @Test
    fun clearThumbnailRequiresConfirmationAndCancelDoesNotDelete() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Cyber Streetwear",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )
        val updateCalls = AtomicInteger(0)
        val dismissed = AtomicBoolean(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = { dismissed.set(true) },
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                    onUpdateThumbnail = {
                        val _ = updateCalls.incrementAndGet()
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
            .performScrollTo()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_clear_confirm").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("change_thumbnail_clear_cancel").assertIsDisplayed()
        assertEquals(0, updateCalls.get())
        assertFalse(dismissed.get())

        val _ = composeRule.onNodeWithTag("change_thumbnail_clear_cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("change_thumbnail_clear_confirm").assertDoesNotExist()
        assertEquals(0, updateCalls.get())
        assertFalse(dismissed.get())
    }

    @Test
    fun clearThumbnailDeletesOnlyAfterConfirmation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Cyber Streetwear",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )
        val updateCalls = AtomicInteger(0)
        var lastUpdatedId: UUID? = syncedThumbId
        val dismissed = AtomicBoolean(false)
        var statusText: String? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = { dismissed.set(true) },
                    onStatusMessage = { msg, _ -> statusText = msg },
                    aisSupportedOverride = true,
                    onUpdateThumbnail = { newId ->
                        val _ = updateCalls.incrementAndGet()
                        lastUpdatedId = newId
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("change_thumbnail_clear_confirm").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { dismissed.get() }
        assertEquals(1, updateCalls.get())
        assertNull(lastUpdatedId)
        assertEquals(
            app.getString(R.string.thumbnail_status_cleared, outfit.name),
            statusText,
        )
    }

    @Test
    fun mapThumbnailErrorMessageCoversCauseChainWithoutLeakingRawDetails() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        val wrappedExpired = RuntimeException(
            "outer wrapper",
            UploadQuoteExpiredException("HTTP 404 uploader https://sim.example/cap/1234 expired"),
        )
        val expiredMsg = mapThumbnailErrorMessage(app, wrappedExpired)
        assertEquals(app.getString(R.string.thumbnail_error_quote_expired), expiredMsg)
        assertFalse(expiredMsg.contains("404"))
        assertFalse(expiredMsg.contains("sim.example"))

        val ioMsg = mapThumbnailErrorMessage(app, IOException("HTTP 502 Bad Gateway: LLSD parse error"))
        assertEquals(app.getString(R.string.thumbnail_error_network), ioMsg)
        assertFalse(ioMsg.contains("502"))
        assertFalse(ioMsg.contains("LLSD"))

        val stateMsg = mapThumbnailErrorMessage(app, IllegalStateException("AISv3 missing for $syncedThumbId"))
        assertEquals(app.getString(R.string.thumbnail_error_unavailable), stateMsg)
        assertFalse(stateMsg.contains(syncedThumbId.toString()))

        val argMsg = mapThumbnailErrorMessage(app, IllegalArgumentException("Folder $outfitFolderId missing"))
        assertEquals(app.getString(R.string.thumbnail_error_invalid_target), argMsg)
        assertFalse(argMsg.contains(outfitFolderId.toString()))

        val unknownMsg = mapThumbnailErrorMessage(app, RuntimeException("Raw internal failure 500"))
        assertEquals(app.getString(R.string.thumbnail_error_unknown), unknownMsg)
        assertFalse(unknownMsg.contains("500"))
    }

    @Test
    fun clearFailureDisplaysFriendlyLocalizedErrorWithoutRawUuidOrHttpCode() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Cyber Streetwear",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )
        val rawDetail = "HTTP 500 for folder $outfitFolderId: malformed LLSD payload"

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = {},
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                    onUpdateThumbnail = { throw IllegalArgumentException(rawDetail) },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_clear")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("change_thumbnail_clear_confirm").performClick()

        val expectedStatus = app.getString(
            R.string.thumbnail_status_update_failed,
            outfit.name,
            app.getString(R.string.thumbnail_error_invalid_target),
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("change_thumbnail_inline_status")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithText(expectedStatus).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("HTTP 500", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText(outfitFolderId.toString(), substring = true)).assertDoesNotExist()
    }

    @Test
    fun captureAndUploadExplainsMissingUploadCapabilityInline() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfit = InventoryFolder(
            id = outfitFolderId,
            parentId = myOutfitsId,
            name = "Cyber Streetwear",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChangeThumbnailSheet(
                    host = app.host,
                    target = ChangeThumbnailTarget.OutfitFolder(outfit),
                    onDismiss = {},
                    onStatusMessage = { _, _ -> },
                    aisSupportedOverride = true,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("change_thumbnail_capture_upload")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithText(
            app.getString(R.string.thumbnail_status_upload_cap_unavailable),
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun saveLocalPreviewOnlyRecordsLocalOverrideForActiveRemoteThumbnailWithoutAisCall() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val localOverrideOutfitId = UUID.fromString("00000000-0000-4000-8000-000000002099")
        val outfit = InventoryFolder(
            id = localOverrideOutfitId,
            parentId = myOutfitsId,
            name = "Local Override Outfit",
            typeDefault = 47,
            version = 1,
            thumbnailId = syncedThumbId,
        )
        val captured = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        val remoteUpdateCalls = AtomicInteger(0)
        val dismissed = AtomicBoolean(false)

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    ChangeThumbnailSheet(
                        host = app.host,
                        target = ChangeThumbnailTarget.OutfitFolder(outfit),
                        onDismiss = { dismissed.set(true) },
                        onStatusMessage = { _, _ -> },
                        aisSupportedOverride = true,
                        onCaptureViewportBitmap = { captured },
                        onUpdateThumbnail = {
                            remoteUpdateCalls.incrementAndGet()
                            true
                        },
                    )
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("change_thumbnail_save_local")
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)

            composeRule.waitUntil(timeoutMillis = 5_000) { dismissed.get() }
            assertEquals(0, remoteUpdateCalls.get())
            assertTrue(app.host.outfitLookbookStore.hasThumbnail(app.host.activeAccountKey(), localOverrideOutfitId))
            assertEquals(
                OutfitThumbnailProvenance.LocalOverride(overriddenRemoteAssetId = syncedThumbId),
                app.host.outfitLookbookStore.loadThumbnailProvenance(
                    app.host.activeAccountKey(),
                    localOverrideOutfitId,
                ),
            )
        } finally {
            val _ = app.host.deleteOutfitThumbnail(localOverrideOutfitId)
            if (!captured.isRecycled) {
                captured.recycle()
            }
        }
    }
}
