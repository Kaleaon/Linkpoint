package app.linkpoint.viewer.ui

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2400dp", application = TestLinkpointApp::class)
class InventoryFindOriginalUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val savedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000049")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val libOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private val originalJacket = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000010"),
        parentId = clothingId,
        name = "Denim Jacket",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 5,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000010"),
    )
    private val originalSword = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000011"),
        parentId = objectsId,
        name = "Silver Blade",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000011"),
    )
    private val libraryBoots = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000012"),
        parentId = libOutfitsId,
        name = "Library Boots",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 5,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000012"),
        ownerId = libOwnerId,
    )
    private val jacketLinkInRoot = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
        parentId = rootId,
        name = "Denim Jacket Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 0,
        description = "",
        assetId = originalJacket.id,
    )
    private val libraryLinkInRoot = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
        parentId = rootId,
        name = "Library Boots Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 0,
        description = "",
        assetId = libraryBoots.id,
    )
    private val folderLinkInRoot = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
        parentId = rootId,
        name = "Clothing Shortcut",
        assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
        invType = 0,
        description = "",
        assetId = clothingId,
    )
    private val brokenLinkInRoot = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000004"),
        parentId = rootId,
        name = "Purged Item Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 0,
        description = "",
        assetId = UUID.fromString("99999999-0000-4000-8000-000000000099"),
    )
    private val savedOutfitJacketLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000005"),
        parentId = savedOutfitId,
        name = "Denim Jacket",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 0,
        description = "",
        assetId = originalJacket.id,
    )
    private val cofSwordLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000006"),
        parentId = cofId,
        name = "Silver Blade",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 0,
        description = "",
        assetId = originalSword.id,
    )

    private fun buildInventoryState(): InventoryState {
        val folders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            savedOutfitId to InventoryFolder(savedOutfitId, myOutfitsId, "Weekend Casual", 47, 1),
            libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
            libOutfitsId to InventoryFolder(libOutfitsId, libRootId, "Starter Outfits", 5, 1),
        )
        val items = linkedMapOf(
            rootId to listOf(jacketLinkInRoot, libraryLinkInRoot, folderLinkInRoot, brokenLinkInRoot),
            clothingId to listOf(originalJacket),
            objectsId to listOf(originalSword),
            cofId to listOf(cofSwordLink),
            savedOutfitId to listOf(savedOutfitJacketLink),
            libOutfitsId to listOf(libraryBoots),
        )
        return InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = folders,
            items = items,
            loaded = folders.keys.toSet(),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
        (field.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionWornWearables(session: ViewerSession, wearables: Map<WearableType, List<WornWearable>>) {
        val storeField = ViewerSession::class.java.getDeclaredField("wornWearablesStore").apply { isAccessible = true }
        val store = storeField.get(session)
        val field = store.javaClass.getDeclaredField("_wornWearables").apply { isAccessible = true }
        (field.get(store) as MutableStateFlow<Map<WearableType, List<WornWearable>>>).value = wearables
    }

    private fun itemActionsDescription(name: String): String = AccessibleControlsDefaults.formatEntityActionLabel("Item actions", name)

    @Test
    fun findOriginalOnValidItemLinkJumpsToOriginalFolderAndHighlightsRow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        setSessionInventory(host.session, buildInventoryState())

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snack) {
                    InventoryScreen(host = host)
                    SnackbarHost(hostState = snack)
                }
            }
        }
        composeRule.waitForIdle()

        // Open action sheet on Denim Jacket Link via its actions button.
        composeRule.onNodeWithContentDescription(itemActionsDescription("Denim Jacket Link")).performClick()
        composeRule.waitForIdle()

        // Find Original row is visible with stable testTag.
        composeRule.onNodeWithTag("inventory_sheet_find_original").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_find_original").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Navigated to Clothing folder where Denim Jacket is displayed and highlighted.
        composeRule.onNodeWithText("Denim Jacket").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_highlighted_row").assertIsDisplayed()
    }

    @Test
    fun findOriginalOnLibraryLinkSwitchesToLibraryTabAndHighlightsRow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        setSessionInventory(host.session, buildInventoryState())

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snack) {
                    InventoryScreen(host = host)
                    SnackbarHost(hostState = snack)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(itemActionsDescription("Library Boots Link")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_find_original")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("library", host.subViews.activeSubViews.value[ScreenSubViewRegistry.SCREEN_INVENTORY])
        composeRule.onNodeWithText("Library Boots").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_highlighted_row").assertIsDisplayed()
    }

    @Test
    fun findOriginalOnFolderLinkHighlightsOriginalFolderRow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        setSessionInventory(host.session, buildInventoryState())

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snack) {
                    InventoryScreen(host = host)
                    SnackbarHost(hostState = snack)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(itemActionsDescription("Clothing Shortcut")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_find_original")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNode(hasTestTag("inventory_highlighted_row") and hasText("Clothing")).assertIsDisplayed()
    }

    @Test
    fun findOriginalOnBrokenLinkShowsFeedbackAndKeepsCurrentFolder() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        setSessionInventory(host.session, buildInventoryState())

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snack) {
                    InventoryScreen(host = host)
                    SnackbarHost(hostState = snack)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(itemActionsDescription("Purged Item Link")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_find_original")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Current folder stays on root (Purged Item Link still visible) and broken-link notice is displayed.
        composeRule.onNodeWithText("Purged Item Link").assertIsDisplayed()
        composeRule.onNodeWithText("Original item could not be found — the link may be broken or purged.").assertIsDisplayed()
    }

    @Test
    fun outfitsTabTriggersPendingInventoryRevealAndInventoryScreenConsumesIt() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.pendingInventoryReveal.value = null
        host.pendingTabNavigation.value = null
        // Saved outfits live on the Saved sub-view and worn/COF rows on the Worn
        // sub-view since the Worn/Saved split; select explicitly instead of
        // inheriting whatever sub-view a previous test left on the shared host.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "saved")
        setSessionInventory(host.session, buildInventoryState())
        setSessionWornWearables(
            host.session,
            mapOf(
                WearableType.JACKET to listOf(
                    WornWearable(
                        wearableType = WearableType.JACKET,
                        itemId = originalJacket.id,
                        assetId = requireNotNull(originalJacket.assetId),
                        name = originalJacket.name,
                    ),
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitsAppearanceScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // 1. Expand saved outfit and tap Find Original on saved outfit item.
        composeRule.onNodeWithTag("outfit_expand_$savedOutfitId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("outfit_item_find_original_${savedOutfitJacketLink.id}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("INVENTORY", host.pendingTabNavigation.value?.second)
        assertEquals(savedOutfitJacketLink.id, host.pendingInventoryReveal.value?.itemId)

        // Worn wearable and Current Outfit Folder rows are on the Worn sub-view.
        composeRule.runOnUiThread {
            host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")
        }
        composeRule.waitForIdle()

        // 2. Tap Find Original on worn wearable.
        composeRule.onNodeWithTag("worn_find_original_jacket_${originalJacket.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(originalJacket.id, host.pendingInventoryReveal.value?.itemId)

        // 3. Open WornAttachmentActionSheet from Current Outfit Folder and tap Find Original.
        composeRule.onNodeWithTag("cof_attachment_row_${cofSwordLink.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cof_find_original_${cofSwordLink.id}")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertNotNull(host.pendingInventoryReveal.value)
        assertEquals(cofSwordLink.id, host.pendingInventoryReveal.value?.itemId)
    }

    @Test
    fun inventoryScreenConsumesPendingInventoryRevealOnceAndHighlightsOriginal() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        setSessionInventory(host.session, buildInventoryState())
        host.requestInventoryReveal(savedOutfitJacketLink.id, fallbackName = "Denim Jacket")

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snack) {
                    InventoryScreen(host = host)
                    SnackbarHost(hostState = snack)
                }
            }
        }
        composeRule.waitForIdle()

        // Pending request is consumed and cleared so future tab switches do not replay it.
        assertNull(host.pendingInventoryReveal.value)
        composeRule.onNodeWithText("Denim Jacket").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_highlighted_row").assertIsDisplayed()
    }

    @Test
    fun findOriginalAnimatesScrollToOffScreenOriginalWithPrecedingFolders() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = false
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        val base = buildInventoryState()
        val precedingFolders = (1..6).map { index ->
            val suffix = index.toString().padStart(2, '0')
            val id = UUID.fromString("00000000-0000-4000-8000-0000000005$suffix")
            InventoryFolder(id, clothingId, "Subfolder $suffix", -1, 1)
        }
        val fillerItems = (1..60).map { index ->
            val suffix = index.toString().padStart(2, '0')
            InventoryItem(
                id = UUID.fromString("10000000-0000-4000-8000-0000000005$suffix"),
                parentId = clothingId,
                name = "Filler Item $suffix",
                assetType = InventoryActionLogic.ASSET_CLOTHING,
                invType = 5,
                description = "",
                assetId = UUID.fromString("20000000-0000-4000-8000-0000000005$suffix"),
            )
        }
        val offScreenOriginal = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000999"),
            parentId = clothingId,
            name = "Zz Offscreen Jacket",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 5,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000999"),
        )
        val offScreenLinkInRoot = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000999"),
            parentId = rootId,
            name = "Offscreen Jacket Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = offScreenOriginal.id,
        )

        val folders = base.folders + precedingFolders.associateBy { it.id }
        val items = base.items + mapOf(
            rootId to (base.items[rootId].orEmpty() + offScreenLinkInRoot),
            clothingId to (fillerItems + offScreenOriginal),
        )
        setSessionInventory(
            host.session,
            base.copy(
                folders = folders,
                items = items,
                loaded = folders.keys.toSet(),
            ),
        )

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snack) {
                    InventoryScreen(host = host)
                    SnackbarHost(hostState = snack)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(itemActionsDescription("Offscreen Jacket Link")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_find_original")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Animated scroll reveals the off-screen target row below preceding subfolders and highlights it.
        composeRule.onNodeWithText("Zz Offscreen Jacket").assertIsDisplayed()
        composeRule.onNode(hasTestTag("inventory_highlighted_row") and hasText("Zz Offscreen Jacket")).assertIsDisplayed()
        // The first preceding subfolder was scrolled out of the viewport, confirming scrolling actually ran.
        composeRule.onNodeWithText("Subfolder 01").assertDoesNotExist()
    }
}
