package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SavedOutfitRefreshAndReloadRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000701")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000702")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000703")
    private val outfitAId = UUID.fromString("00000000-0000-4000-8000-000000000704")
    private val outfitBId = UUID.fromString("00000000-0000-4000-8000-000000000705")

    private val jacketTarget = InventoryItem(
        id = UUID.fromString("00000000-0000-4000-8000-000000000711"),
        parentId = rootId,
        name = "Cyber Trench Coat",
        description = "",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        flags = WearableType.JACKET.code,
        assetId = UUID.fromString("00000000-0000-4000-8000-000000000721"),
    )
    private val jacketLink = InventoryItem(
        id = UUID.fromString("00000000-0000-4000-8000-000000000731"),
        parentId = outfitAId,
        name = "Cyber Trench Coat",
        description = "",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        flags = WearableType.JACKET.code,
        assetId = jacketTarget.id,
    )
    private val bootsTarget = InventoryItem(
        id = UUID.fromString("00000000-0000-4000-8000-000000000712"),
        parentId = rootId,
        name = "Neon Combat Boots",
        description = "",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        assetId = UUID.fromString("00000000-0000-4000-8000-000000000722"),
    )
    private val bootsLink = InventoryItem(
        id = UUID.fromString("00000000-0000-4000-8000-000000000732"),
        parentId = outfitAId,
        name = "Neon Combat Boots",
        description = "",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 6,
        assetId = bootsTarget.id,
    )

    private fun sampleInventoryState(
        outfitAItems: List<InventoryItem> = listOf(jacketLink),
        loaded: Set<UUID> = setOf(rootId, cofId, myOutfitsId, outfitAId, outfitBId),
    ): InventoryState {
        val root = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
        val cof = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val myOutfits = InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1)
        val outfitA = InventoryFolder(outfitAId, myOutfitsId, "Cyber Streetwear", 47, 1)
        val outfitB = InventoryFolder(outfitBId, myOutfitsId, "Formal Evening", 47, 1)
        val cofFolderLink = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000799"),
            parentId = cofId,
            name = "Cyber Streetwear",
            description = "",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            assetId = outfitAId,
        )
        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to root,
                cofId to cof,
                myOutfitsId to myOutfits,
                outfitAId to outfitA,
                outfitBId to outfitB,
            ),
            items = mapOf(
                rootId to listOf(jacketTarget, bootsTarget),
                cofId to listOf(cofFolderLink),
                outfitAId to outfitAItems,
                outfitBId to emptyList(),
            ),
            loaded = loaded,
        )
    }

    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<InventoryState>
        flow.value = state
    }

    @Test
    fun fetchOutfitScreenFoldersIncludesExpandedOutfitsAndDeduplicates() = runBlocking {
        val calls = mutableListOf<List<UUID>>()

        // Manual refresh (loadedFolders = null) includes cofId, myOutfitsId, and all expandedOutfitIds without duplicates.
        assertNull(
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = null,
                expandedOutfitIds = listOf(outfitAId, outfitBId, cofId, outfitAId),
                fetchFolders = { calls += it },
            ),
        )
        assertEquals(listOf(listOf(cofId, myOutfitsId, outfitAId, outfitBId)), calls)

        // Incremental load skips already-loaded folders and fetches only unloaded expanded folders.
        calls.clear()
        assertNull(
            fetchOutfitScreenFolders(
                cofId = cofId,
                myOutfitsId = myOutfitsId,
                loadedFolders = setOf(cofId, myOutfitsId, outfitAId),
                expandedOutfitIds = listOf(outfitAId, outfitBId),
                fetchFolders = { calls += it },
            ),
        )
        assertEquals(listOf(listOf(outfitBId)), calls)
    }

    @Test
    fun selectExpandedOutfitFoldersToReloadDeduplicatesInFlightAndSkipsFailed() {
        val toReload = selectExpandedOutfitFoldersToReload(
            expandedOutfitIds = listOf(outfitAId, outfitBId, outfitAId),
            loadedFolders = setOf(cofId),
            loadingOutfitIds = setOf(outfitAId),
            failedOutfitIds = emptySet(),
        )
        assertEquals(listOf(outfitBId), toReload)

        // Previously failed folders are not retried in an infinite loop until cleared.
        val suppressed = selectExpandedOutfitFoldersToReload(
            expandedOutfitIds = listOf(outfitAId, outfitBId),
            loadedFolders = setOf(cofId),
            loadingOutfitIds = emptySet(),
            failedOutfitIds = setOf(outfitAId, outfitBId),
        )
        assertEquals(emptyList<UUID>(), suppressed)

        // Loaded folders are skipped.
        val loadedOnly = selectExpandedOutfitFoldersToReload(
            expandedOutfitIds = listOf(outfitAId, outfitBId),
            loadedFolders = setOf(outfitAId, outfitBId),
            loadingOutfitIds = emptySet(),
            failedOutfitIds = emptySet(),
        )
        assertEquals(emptyList<UUID>(), loadedOnly)
    }

    @Test
    fun outfitsScreenEvictedExpandedCardShowsLoadingInsteadOfEmptyAndRestoresOnReload() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val emptyMsg = app.getString(R.string.outfits_empty_contents)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "saved")
        setSessionInventory(host.session, sampleInventoryState())

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    OutfitsAppearanceScreen(host = host)
                }
            }
        }
        composeRule.waitForIdle()

        // Scroll to outfit A, expand it, and confirm its initial item is rendered.
        val _ = composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("outfit_expand_$outfitAId"))
        val _ = composeRule.onNodeWithTag("outfit_expand_$outfitAId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("outfit_contents_$outfitAId"))
        val _ = composeRule.onNodeWithTag("outfit_contents_$outfitAId").assertExists()
        val _ = composeRule.onNode(hasText("Cyber Trench Coat")).assertExists()

        // Evict outfitAId from inv.loaded (e.g., partial failure or external invalidation).
        composeRule.runOnUiThread {
            setSessionInventory(
                host.session,
                sampleInventoryState(
                    outfitAItems = emptyList(),
                    loaded = setOf(rootId, cofId, myOutfitsId, outfitBId),
                ),
            )
        }
        composeRule.waitForIdle()

        // Must show loading indicator, NEVER the empty outfit message.
        val _ = composeRule.onNodeWithTag("outfit_contents_loading_$outfitAId").assertExists()
        composeRule.onNode(hasText(emptyMsg)).assertDoesNotExist()

        // Repopulate outfitAId with updated items -> card immediately displays updated contents.
        composeRule.runOnUiThread {
            setSessionInventory(
                host.session,
                sampleInventoryState(
                    outfitAItems = listOf(jacketLink, bootsLink),
                    loaded = setOf(rootId, cofId, myOutfitsId, outfitAId, outfitBId),
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("outfit_contents_loading_$outfitAId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("outfit_contents_$outfitAId").assertExists()
        val _ = composeRule.onNode(hasText("Neon Combat Boots")).assertExists()
    }

    @Test
    fun outfitLookbookSheetEvictedExpandedCardShowsLoadingInsteadOfEmptyAndRestoresOnReload() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val emptyMsg = app.getString(R.string.outfits_empty_contents)
        setSessionInventory(host.session, sampleInventoryState())

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    OutfitLookbookSheet(
                        host = host,
                        onClose = {},
                        embeddedInSheet = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("lookbook_outfit_expand_$outfitAId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lookbook_outfit_contents_$outfitAId").assertIsDisplayed()

        // Evict outfitAId from inv.loaded.
        composeRule.runOnUiThread {
            setSessionInventory(
                host.session,
                sampleInventoryState(
                    outfitAItems = emptyList(),
                    loaded = setOf(rootId, cofId, myOutfitsId, outfitBId),
                ),
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("lookbook_outfit_contents_loading_$outfitAId").assertIsDisplayed()
        composeRule.onNode(hasText(emptyMsg)).assertDoesNotExist()

        // Repopulate outfitAId -> updated contents appear.
        composeRule.runOnUiThread {
            setSessionInventory(
                host.session,
                sampleInventoryState(
                    outfitAItems = listOf(jacketLink, bootsLink),
                    loaded = setOf(rootId, cofId, myOutfitsId, outfitAId, outfitBId),
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lookbook_outfit_contents_loading_$outfitAId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("lookbook_outfit_contents_$outfitAId").assertIsDisplayed()
        val _ = composeRule.onNode(hasText("Neon Combat Boots")).assertExists()
    }
}
