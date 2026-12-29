package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.OutfitThumbnailProvenance
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class OutfitLookbookSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lookbookSheetRendersHeaderFiltersAndMeetsTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var closed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitLookbookSheet(
                    host = app.host,
                    onClose = { closed = true },
                    embeddedInSheet = true,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("outfit_lookbook_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("outfit_lookbook_save_as").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_search_toggle").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_collapse_toggle").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_filter_all").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("outfit_lookbook_filter_pinned").assertHeightIsAtLeast(48.dp)

        // Toggling search opens the search field
        val _ = composeRule.onNodeWithTag("outfit_lookbook_search_toggle").performClick()
        val _ = composeRule.onNodeWithTag("outfit_lookbook_search_field").assertIsDisplayed()

        // Closing invokes onClose
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        assertTrue(closed)
    }

    @Test
    fun saveOutfitDialogShowsFallbackAndDisablesToggleWhenNoSnapshot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var savedName: String? = null
        var savedThumb: Boolean? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SaveOutfitDialog(
                    host = app.host,
                    candidateThumbnail = null,
                    onDismiss = {},
                    onSave = { name, saveThumb ->
                        savedName = name
                        savedThumb = saveThumb
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_fallback").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("save_outfit_name_input").performTextInput("Casual Denim")
        val _ = composeRule.onNodeWithTag("save_outfit_confirm").performClick()

        assertEquals("Casual Denim", savedName)
        assertEquals(false, savedThumb)
    }

    @Test
    fun saveOutfitDialogEnablesToggleAndSavesThumbnailWhenCandidatePresent() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val candidate = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        var savedName: String? = null
        var savedThumb: Boolean? = null

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SaveOutfitDialog(
                        host = app.host,
                        candidateThumbnail = candidate,
                        onDismiss = {},
                        onSave = { name, saveThumb ->
                            savedName = name
                            savedThumb = saveThumb
                        },
                    )
                }
            }

            val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_preview").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("save_outfit_thumbnail_toggle").assertIsEnabled()
            composeRule.onNodeWithTag("save_outfit_name_input").performTextInput("Cyber Streetwear")
            val _ = composeRule.onNodeWithTag("save_outfit_confirm").performClick()

            assertEquals("Cyber Streetwear", savedName)
            assertEquals(true, savedThumb)
        } finally {
            candidate.recycle()
        }
    }

    @Test
    fun saveOutfitDialogHostDismissesAndReportsStatusOnConfirm() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissed = false
        var reportedStatus: OutfitStatusMessage? = null

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SaveOutfitDialogHost(
                    visible = true,
                    host = app.host,
                    candidateThumbnail = null,
                    scope = scope,
                    onDismiss = { dismissed = true },
                    onStatus = { reportedStatus = it },
                )
            }
        }

        composeRule.onNodeWithTag("save_outfit_name_input").performTextInput("Evening Coat")
        val _ = composeRule.onNodeWithTag("save_outfit_confirm").performClick()
        composeRule.waitForIdle()

        assertTrue(dismissed)
        assertTrue(reportedStatus?.isError == true)
        assertTrue(reportedStatus?.text?.isNotBlank() == true)
    }

    @Test
    fun extractSavedOutfitFolderIdOnlyReturnsIdForSuccessAndPartialFailure() {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        assertEquals(id1, extractSavedOutfitFolderId(SaveOutfitResult.Success(id1, "Look 1", 5)))
        assertEquals(id2, extractSavedOutfitFolderId(SaveOutfitResult.PartialFailure(id2, "Look 2", 4, 1)))
        assertNull(extractSavedOutfitFolderId(SaveOutfitResult.Failed(app.linkpoint.core.model.SessionNoticeReason.CofLoadFailedBeforeSave)))
        assertNull(extractSavedOutfitFolderId(SaveOutfitResult.NotConnected))
        assertFalse(SaveOutfitResult.Failed(app.linkpoint.core.model.SessionNoticeReason.CofLoadFailedBeforeSave).isSuccess)
    }

    @Test
    fun lookbookOutfitExpandRowExposesLocalizedExpandableStateSemantics() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000a01")
        val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000a02")
        val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000a03")
        val inventoryField = app.host.session.javaClass.getDeclaredField("_inventory")
        inventoryField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val inventoryFlow = inventoryField.get(app.host.session) as MutableStateFlow<InventoryState>
        val previous = inventoryFlow.value
        try {
            inventoryFlow.value = InventoryState(
                rootId = rootId,
                folders = mapOf(
                    rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                    myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                    outfitId to InventoryFolder(outfitId, myOutfitsId, "Casual Denim", 47, 1),
                ),
                items = mapOf(outfitId to emptyList()),
                loaded = setOf(rootId, myOutfitsId, outfitId),
            )

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    OutfitLookbookSheet(
                        host = app.host,
                        onClose = {},
                        embeddedInSheet = true,
                    )
                }
            }
            composeRule.waitForIdle()

            val expandedState = app.getString(R.string.a11y_state_expanded)
            val collapsedState = app.getString(R.string.a11y_state_collapsed)
            val rowNode = composeRule.onNodeWithTag("lookbook_outfit_expand_$outfitId")

            assertEquals(
                collapsedState,
                rowNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
            )
            val _ = rowNode.performClick()
            composeRule.waitForIdle()
            assertEquals(
                expandedState,
                rowNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
            )
            val _ = rowNode.performClick()
            composeRule.waitForIdle()
            assertEquals(
                collapsedState,
                rowNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
            )
        } finally {
            inventoryFlow.value = previous
        }
    }

    @Test
    fun thumbnailBoxPreservesLocalOverrideAndRefreshesWhenRemoteAssetChanges() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000b01")
        val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000b00")
        val remoteAssetA = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val remoteAssetB = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val localBmp = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        val fetchCount = AtomicInteger(0)
        val remoteTextureB = solidRgbaTexture(width = 16, height = 12, r = 0, g = 0, b = 255)
        var folderState by mutableStateOf(
            InventoryFolder(
                id = outfitId,
                parentId = myOutfitsId,
                name = "Override Outfit",
                typeDefault = 47,
                version = 1,
                thumbnailId = remoteAssetA,
            ),
        )
        var revision by mutableStateOf(0L)

        try {
            assertTrue(
                app.host.saveOutfitThumbnail(
                    folderId = outfitId,
                    bitmap = localBmp,
                    overriddenRemoteAssetId = remoteAssetA,
                ),
            )
            revision = app.host.outfitThumbnailRevision.value

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    OutfitLookbookThumbnailBox(
                        host = app.host,
                        folder = folderState,
                        isActive = false,
                        isPinned = false,
                        thumbnailRevision = revision,
                        itemCount = 3,
                        onTogglePin = {},
                        pinButtonTestTag = "pin_$outfitId",
                        activeBadgeTestTag = "active_$outfitId",
                        fetchRemoteTexture = { id ->
                            fetchCount.incrementAndGet()
                            if (id == remoteAssetB) remoteTextureB else null
                        },
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("outfit_thumb_image_$outfitId")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, fetchCount.get())
            assertEquals(
                OutfitThumbnailProvenance.LocalOverride(remoteAssetA),
                app.host.outfitLookbookStore.loadThumbnailProvenance(app.host.activeAccountKey(), outfitId),
            )

            // Updating folder.thumbnailId to a new remote UUID fetches and replaces cache as Synced.
            composeRule.runOnUiThread {
                folderState = folderState.copy(thumbnailId = remoteAssetB)
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                app.host.outfitLookbookStore.loadThumbnailProvenance(
                    app.host.activeAccountKey(),
                    outfitId,
                ) == OutfitThumbnailProvenance.Synced(remoteAssetB)
            }
            assertEquals(1, fetchCount.get())
            val _ = composeRule.onNodeWithTag("outfit_thumb_image_$outfitId").assertIsDisplayed()
        } finally {
            val _ = app.host.deleteOutfitThumbnail(outfitId)
            localBmp.recycle()
        }
    }

    @Test
    fun thumbnailBoxEvictsClearedSyncedCacheButKeepsLocalPreviewWhenRemoteIsNull() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val syncedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000b02")
        val localOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000b03")
        val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000b00")
        val remoteAssetA = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val bmp = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        var syncedFolder by mutableStateOf(
            InventoryFolder(
                id = syncedOutfitId,
                parentId = myOutfitsId,
                name = "Synced Outfit",
                typeDefault = 47,
                version = 1,
                thumbnailId = null,
            ),
        )
        val localFolder = InventoryFolder(
            id = localOutfitId,
            parentId = myOutfitsId,
            name = "Local Preview Outfit",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )

        try {
            assertTrue(app.host.saveSyncedOutfitThumbnail(syncedOutfitId, remoteAssetA, bmp))
            assertTrue(
                app.host.saveOutfitThumbnail(
                    folderId = localOutfitId,
                    bitmap = bmp,
                    overriddenRemoteAssetId = remoteAssetA,
                ),
            )

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    androidx.compose.foundation.layout.Column {
                        OutfitLookbookThumbnailBox(
                            host = app.host,
                            folder = syncedFolder,
                            isActive = false,
                            isPinned = false,
                            thumbnailRevision = 1L,
                            itemCount = 2,
                            onTogglePin = {},
                            pinButtonTestTag = "pin_$syncedOutfitId",
                            activeBadgeTestTag = "active_$syncedOutfitId",
                            fetchRemoteTexture = { null },
                        )
                        OutfitLookbookThumbnailBox(
                            host = app.host,
                            folder = localFolder,
                            isActive = false,
                            isPinned = false,
                            thumbnailRevision = 1L,
                            itemCount = 2,
                            onTogglePin = {},
                            pinButtonTestTag = "pin_$localOutfitId",
                            activeBadgeTestTag = "active_$localOutfitId",
                            fetchRemoteTexture = { null },
                        )
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000) {
                !app.host.outfitLookbookStore.hasThumbnail(app.host.activeAccountKey(), syncedOutfitId) &&
                    composeRule.onAllNodesWithTag("outfit_thumb_image_$localOutfitId")
                        .fetchSemanticsNodes().isNotEmpty()
            }
            val _ = composeRule.onNodeWithTag("outfit_thumb_fallback_$syncedOutfitId").assertIsDisplayed()
            assertFalse(app.host.outfitLookbookStore.hasThumbnail(app.host.activeAccountKey(), syncedOutfitId))
            val _ = composeRule.onNodeWithTag("outfit_thumb_image_$localOutfitId").assertIsDisplayed()
            assertTrue(app.host.outfitLookbookStore.hasThumbnail(app.host.activeAccountKey(), localOutfitId))
        } finally {
            val _ = app.host.deleteOutfitThumbnail(syncedOutfitId)
            val _ = app.host.deleteOutfitThumbnail(localOutfitId)
            bmp.recycle()
        }
    }

    @Test
    fun thumbnailBoxResolvesLegacyTextureLinkWhenTargetFolderLoadsLater() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000c01")
        val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000c02")
        val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000c03")
        val texturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000c04")
        val legacyTextureAssetId = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val targetTextureItem = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000c10"),
            parentId = texturesFolderId,
            name = "Legacy Snapshot",
            description = "",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            flags = 0,
            assetId = legacyTextureAssetId,
        )
        val linkInOutfit = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000c11"),
            parentId = outfitId,
            name = "Legacy Snapshot Link",
            description = "",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            flags = 0,
            assetId = targetTextureItem.id,
        )
        val outfitFolder = InventoryFolder(
            id = outfitId,
            parentId = myOutfitsId,
            name = "Legacy Link Outfit",
            typeDefault = 47,
            version = 1,
            thumbnailId = null,
        )
        val inventoryField = app.host.session.javaClass.getDeclaredField("_inventory")
        inventoryField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val inventoryFlow = inventoryField.get(app.host.session) as MutableStateFlow<InventoryState>
        val previous = inventoryFlow.value
        val fetchedIds = mutableListOf<UUID>()
        val legacyTexture = solidRgbaTexture(width = 16, height = 12, r = 255, g = 128, b = 0)

        try {
            // Initially only the outfit folder is loaded; target Textures folder is NOT loaded yet.
            inventoryFlow.value = InventoryState(
                rootId = rootId,
                folders = mapOf(
                    rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                    myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                    texturesFolderId to InventoryFolder(texturesFolderId, rootId, "Textures", 0, 1),
                    outfitId to outfitFolder,
                ),
                items = mapOf(outfitId to listOf(linkInOutfit)),
                loaded = setOf(rootId, myOutfitsId, outfitId),
            )

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    OutfitLookbookThumbnailBox(
                        host = app.host,
                        folder = outfitFolder,
                        isActive = false,
                        isPinned = false,
                        thumbnailRevision = 0L,
                        itemCount = 1,
                        onTogglePin = {},
                        pinButtonTestTag = "pin_$outfitId",
                        activeBadgeTestTag = "active_$outfitId",
                        fetchRemoteTexture = { id ->
                            fetchedIds.add(id)
                            if (id == legacyTextureAssetId) legacyTexture else null
                        },
                    )
                }
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_thumb_fallback_$outfitId").assertIsDisplayed()
            assertTrue(fetchedIds.isEmpty())

            // Now the target Textures folder finishes loading asynchronously.
            inventoryFlow.value = inventoryFlow.value.copy(
                items = inventoryFlow.value.items + (texturesFolderId to listOf(targetTextureItem)),
                loaded = inventoryFlow.value.loaded + texturesFolderId,
            )

            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("outfit_thumb_image_$outfitId")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf(legacyTextureAssetId), fetchedIds)
            val _ = composeRule.onNodeWithTag("outfit_thumb_image_$outfitId").assertIsDisplayed()
        } finally {
            inventoryFlow.value = previous
            val _ = app.host.deleteOutfitThumbnail(outfitId)
        }
    }

    private fun solidRgbaTexture(
        width: Int,
        height: Int,
        r: Int,
        g: Int,
        b: Int,
    ): TextureData {
        val rgba = ByteArray(width * height * 4)
        var i = 0
        while (i < rgba.size) {
            rgba[i] = r.toByte()
            rgba[i + 1] = g.toByte()
            rgba[i + 2] = b.toByte()
            rgba[i + 3] = 0xFF.toByte()
            i += 4
        }
        return TextureData(
            width = width,
            height = height,
            hasAlpha = false,
            levels = listOf(rgba),
        )
    }
}
