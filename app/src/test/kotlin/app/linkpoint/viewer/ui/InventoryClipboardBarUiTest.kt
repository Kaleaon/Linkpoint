package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp", application = TestLinkpointApp::class)
class InventoryClipboardBarUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val writableFolderId = UUID.fromString("00000000-0000-4000-8000-000000000010")
    private val emptyFolderId = UUID.fromString("00000000-0000-4000-8000-000000000011")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000099")

    private val copyableNotecard = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
        parentId = writableFolderId,
        name = "Event Checklist",
        assetType = InventoryActionLogic.ASSET_NOTECARD,
        invType = 7,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY,
    )
    private val noCopyWearable = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000002"),
        parentId = writableFolderId,
        name = "Limited Jacket",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 5,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
    )
    private val linkToNotecard = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000003"),
        parentId = writableFolderId,
        name = "Checklist Shortcut",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 7,
        description = "",
        assetId = copyableNotecard.id,
        ownerMask = InventoryItem.PERM_COPY,
    )
    private val libraryItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000004"),
        parentId = libraryRootId,
        name = "Starter Lamp",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_COPY,
    )
    private val copyableObject = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000005"),
        parentId = writableFolderId,
        name = "Wooden Chair",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY,
    )

    private fun sampleState(): InventoryState = InventoryState(
        rootId = rootId,
        folders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            writableFolderId to InventoryFolder(writableFolderId, rootId, "Projects", -1, 1),
            emptyFolderId to InventoryFolder(emptyFolderId, rootId, "Empty Destination", -1, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
        ),
        items = linkedMapOf(
            writableFolderId to listOf(copyableNotecard, noCopyWearable, linkToNotecard, copyableObject),
            emptyFolderId to emptyList(),
            trashId to emptyList(),
            cofId to emptyList(),
            libraryRootId to listOf(libraryItem),
        ),
        loaded = setOf(rootId, writableFolderId, emptyFolderId, trashId, cofId, libraryRootId),
        libraryRootId = libraryRootId,
    )

    @Suppress("UNCHECKED_CAST")
    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
        (field.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionConnectionState(session: ViewerSession, state: ConnectionState) {
        val field = ViewerSession::class.java.getDeclaredField("_state").apply { isAccessible = true }
        (field.get(session) as MutableStateFlow<ConnectionState>).value = state
    }

    @Test
    fun copyableClipboardShowsBarInsideWritableAndEmptyFoldersAndClearsManually() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        setSessionConnectionState(host.session, ConnectionState.CONNECTED)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        host.inventoryClipboard.value = listOf(
            InventoryClipboardItem.from(
                copyableNotecard,
                gridCacheKey = host.activeGridCacheKey.value,
                agentId = host.session.selfId,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Open empty writable folder
        composeRule.onNodeWithText("Empty Destination").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_clipboard_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_bar_label")
            .assertIsDisplayed()
            .assertTextContains("Event Checklist", substring = true)
        composeRule.onNodeWithTag("inventory_clipboard_paste")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_clipboard_paste_link")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_clipboard_clear")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_clipboard_readonly_hint").assertDoesNotExist()

        // Tap Clear -> empties clipboard and dismisses bar immediately
        composeRule.onNodeWithTag("inventory_clipboard_clear").performClick()
        composeRule.waitForIdle()

        assertTrue(host.inventoryClipboard.value.isEmpty())
        composeRule.onNodeWithTag("inventory_clipboard_bar").assertDoesNotExist()
    }

    @Test
    fun noCopyItemAndLinkHidePasteAndShowLinkOnlyNotice() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        setSessionConnectionState(host.session, ConnectionState.CONNECTED)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        host.inventoryClipboard.value = emptyList()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Open Projects folder and open action sheet on no-copy wearable
        composeRule.onNodeWithText("Projects").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Limited Jacket").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_copy_clipboard")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Notice states Paste as Link (not Paste)
        val expectedNotice = app.getString(R.string.inventory_clipboard_copied_link_only, noCopyWearable.name)
        composeRule.onNodeWithText(expectedNotice).assertIsDisplayed()

        // Clipboard bar shows Paste as Link and Clear, without Paste
        composeRule.onNodeWithTag("inventory_clipboard_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_bar_label")
            .assertTextContains("Limited Jacket", substring = true)
        composeRule.onNodeWithTag("inventory_clipboard_paste").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link")
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithTag("inventory_clipboard_clear")
            .assertIsDisplayed()
            .assertIsEnabled()

        // Link item on clipboard also hides Paste and keeps Paste as Link
        host.inventoryClipboard.value = listOf(
            InventoryClipboardItem.from(
                linkToNotecard,
                gridCacheKey = host.activeGridCacheKey.value,
                agentId = host.session.selfId,
            ),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_clipboard_bar_label")
            .assertTextContains("Checklist Shortcut", substring = true)
        composeRule.onNodeWithTag("inventory_clipboard_paste").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun restrictedFoldersHidePasteActionsKeepClearAndShowReadOnlyHint() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        setSessionConnectionState(host.session, ConnectionState.CONNECTED)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        host.inventoryClipboard.value = listOf(
            InventoryClipboardItem.from(
                copyableNotecard,
                gridCacheKey = host.activeGridCacheKey.value,
                agentId = host.session.selfId,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Trash
        composeRule.onNodeWithText("Trash").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_clipboard_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_readonly_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_paste").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_clear").assertIsDisplayed().assertIsEnabled()

        // Current Outfit (via WORN tab)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "worn")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_clipboard_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_readonly_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_paste").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_clear").assertIsDisplayed().assertIsEnabled()

        // Library
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_clipboard_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_readonly_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_clipboard_paste").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_clipboard_clear").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun disconnectedStateDisablesPasteButtonsButKeepsClearEnabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        setSessionConnectionState(host.session, ConnectionState.DISCONNECTED)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        host.inventoryClipboard.value = listOf(
            InventoryClipboardItem.from(
                copyableNotecard,
                gridCacheKey = host.activeGridCacheKey.value,
                agentId = host.session.selfId,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_clipboard_paste").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_clipboard_clear").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun clipboardBarTriggersPastePasteAsLinkAndClearCallbacks() {
        var pasteCount = 0
        var pasteLinkCount = 0
        var clearCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryClipboardBar(
                    clipboard = listOf(InventoryClipboardItem.from(copyableNotecard)),
                    targetFolderName = "Projects",
                    canReceivePaste = true,
                    canPaste = true,
                    canPasteAsLink = true,
                    pasteEnabled = true,
                    clearEnabled = true,
                    onPaste = { pasteCount++ },
                    onPasteAsLink = { pasteLinkCount++ },
                    onClear = { clearCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_clipboard_paste").performClick()
        composeRule.onNodeWithTag("inventory_clipboard_paste_link").performClick()
        composeRule.onNodeWithTag("inventory_clipboard_clear").performClick()

        assertEquals(1, pasteCount)
        assertEquals(1, pasteLinkCount)
        assertEquals(1, clearCount)
    }

    @Test
    fun actionSheetDisambiguatesCopyToFolderAndCopyToClipboardWithSubtitles() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        setSessionConnectionState(host.session, ConnectionState.CONNECTED)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Navigate into Projects and open action sheet on a personal copyable object
        composeRule.onNodeWithText("Projects").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Wooden Chair").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_copy_item")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_info_copy_to_folder), substring = true)
            .assertTextContains(app.getString(R.string.inventory_action_copy_to_folder_subtitle), substring = true)
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("inventory_sheet_copy_clipboard")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_action_copy), substring = true)
            .assertTextContains(app.getString(R.string.inventory_action_copy_clipboard_subtitle), substring = true)
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("inventory_action_sheet_close").performClick()
        composeRule.waitForIdle()

        // Tapping a no-copy wearable verifies link-only clipboard subtitle
        composeRule.onNodeWithText("Limited Jacket").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_copy_clipboard")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_action_copy), substring = true)
            .assertTextContains(app.getString(R.string.inventory_action_copy_clipboard_link_only_subtitle), substring = true)
            .assertHeightIsAtLeast(48.dp)

        // Close sheet and switch to Library to verify Copy to My Inventory… vs Copy subtitles
        composeRule.onNodeWithTag("inventory_action_sheet_close").performClick()
        composeRule.waitForIdle()

        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Starter Lamp").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_copy_item")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_action_copy_to_my_inventory), substring = true)
            .assertTextContains(app.getString(R.string.inventory_action_copy_to_my_inventory_subtitle), substring = true)
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("inventory_sheet_copy_clipboard")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_action_copy), substring = true)
            .assertTextContains(app.getString(R.string.inventory_action_copy_clipboard_subtitle), substring = true)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun formatInventoryClipboardCopiedNoticeMatchesItemPermissions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val copyableEntry = InventoryClipboardItem.from(copyableNotecard)
        val noCopyEntry = InventoryClipboardItem.from(noCopyWearable)
        val linkEntry = InventoryClipboardItem.from(linkToNotecard)

        assertEquals(
            app.getString(R.string.inventory_clipboard_copied, copyableEntry.name),
            formatInventoryClipboardCopiedNotice(app, listOf(copyableEntry)),
        )
        assertEquals(
            app.getString(R.string.inventory_clipboard_copied_link_only, noCopyEntry.name),
            formatInventoryClipboardCopiedNotice(app, listOf(noCopyEntry)),
        )
        assertEquals(
            app.getString(R.string.inventory_clipboard_copied_link_only, linkEntry.name),
            formatInventoryClipboardCopiedNotice(app, listOf(linkEntry)),
        )
        assertEquals(
            app.resources.getQuantityString(R.plurals.inventory_clipboard_copied_many, 2, 2),
            formatInventoryClipboardCopiedNotice(app, listOf(copyableEntry, noCopyEntry)),
        )
        assertEquals(
            app.resources.getQuantityString(R.plurals.inventory_clipboard_copied_link_only_many, 2, 2),
            formatInventoryClipboardCopiedNotice(app, listOf(noCopyEntry, linkEntry)),
        )
    }
}
