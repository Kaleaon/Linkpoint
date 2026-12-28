package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2400dp", application = TestLinkpointApp::class)
class WornAttachmentActionSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000801")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000802")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000803")
    private val objectsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000804")

    private val hairItemId = UUID.fromString("10000000-0000-4000-8000-000000000811")
    private val hairCofLinkId = UUID.fromString("10000000-0000-4000-8000-000000000812")
    private val ringItemId = UUID.fromString("10000000-0000-4000-8000-000000000813")
    private val ringCofLinkId = UUID.fromString("10000000-0000-4000-8000-000000000814")

    private val hairOriginal = InventoryItem(
        id = hairItemId,
        parentId = objectsFolderId,
        name = "Valerie Mesh Hair",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000811"),
    )
    private val hairCofLink = InventoryItem(
        id = hairCofLinkId,
        parentId = cofId,
        name = "Valerie Mesh Hair",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 6,
        description = "",
        assetId = hairItemId,
    )
    private val ringOriginal = InventoryItem(
        id = ringItemId,
        parentId = objectsFolderId,
        name = "Silver Signet Ring",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000813"),
    )
    private val ringCofLink = InventoryItem(
        id = ringCofLinkId,
        parentId = cofId,
        name = "Silver Signet Ring",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 6,
        description = "",
        assetId = ringItemId,
    )

    private fun buildInventory(): InventoryState {
        val root = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
        val cof = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val myOutfits = InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1)
        val objects = InventoryFolder(objectsFolderId, rootId, "Objects", 6, 1)
        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to root,
                cofId to cof,
                myOutfitsId to myOutfits,
                objectsFolderId to objects,
            ),
            items = mapOf(
                objectsFolderId to listOf(hairOriginal, ringOriginal),
                cofId to listOf(hairCofLink, ringCofLink),
            ),
            loaded = setOf(rootId, cofId, myOutfitsId, objectsFolderId),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun setStateFlow(session: ViewerSession, fieldName: String, value: Any?) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<Any?>).value = value
    }

    @Suppress("UNCHECKED_CAST")
    private fun setWornAttachmentIds(session: ViewerSession, ids: Set<UUID>) {
        val reconcilerField = ViewerSession::class.java.getDeclaredField("attachmentStateReconciler")
        reconcilerField.isAccessible = true
        val reconciler = reconcilerField.get(session)
        val idsField = reconciler.javaClass.getDeclaredField("_wornAttachmentIds")
        idsField.isAccessible = true
        (idsField.get(reconciler) as MutableStateFlow<Set<UUID>>).value = ids
    }

    @Test
    fun requestBuildStudioEditQueuesRequestAndNavigatesToWorld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.pendingBuildStudioEdit.value = null
        host.pendingTabNavigation.value = null

        host.requestBuildStudioEdit(localId = 4242L)

        val pending = host.pendingBuildStudioEdit.value
        assertNotNull(pending)
        assertEquals(4242L, pending?.localId)
        assertEquals(BuildStudioTab.OBJECT, pending?.initialTab)
        assertEquals("WORLD", host.pendingTabNavigation.value?.second)

        // Consuming with a mismatched ID leaves it intact.
        host.consumeBuildStudioEdit(requestId = (pending?.requestId ?: 0L) + 1L)
        assertNotNull(host.pendingBuildStudioEdit.value)

        // Consuming with the matching ID clears it once.
        host.consumeBuildStudioEdit(requestId = requireNotNull(pending).requestId)
        assertNull(host.pendingBuildStudioEdit.value)
    }

    @Test
    fun resolveLiveWornAttachmentLocalIdAndRevealRulesHandleTemporaryAttachments() {
        val scene = SceneStore()
        val liveLocalId = 777L
        scene.putForTest(
            SimObject(
                localId = liveLocalId,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 2, // Skull
                attachItemId = hairItemId,
            ),
        )

        val tempEntry = MergedWornAttachment(
            key = "scene_$liveLocalId",
            name = "Demo Hair",
            inventoryItem = null,
            detachItemId = hairItemId,
            localId = liveLocalId,
            attachmentPoint = 2, // Skull
            testTagId = "local_$liveLocalId",
            isTemporary = true,
        )
        assertEquals(liveLocalId, resolveLiveWornAttachmentLocalId(tempEntry, scene))
        assertNull(resolveWornAttachmentRevealItemId(tempEntry))

        val missingSceneEntry = MergedWornAttachment(
            key = "worn_$ringCofLinkId",
            name = "Silver Signet Ring",
            inventoryItem = ringCofLink,
            detachItemId = ringItemId,
            localId = 99999L,
            attachmentPoint = 6, // Right Hand
            testTagId = ringCofLinkId.toString(),
            isTemporary = false,
        )
        assertNull(resolveLiveWornAttachmentLocalId(missingSceneEntry, scene))
        assertEquals(ringCofLinkId, resolveWornAttachmentRevealItemId(missingSceneEntry))
    }

    @Test
    fun outfitsRowOpensWornAttachmentActionSheetAndRoutesEditAndAttachTo() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.pendingBuildStudioEdit.value = null
        host.pendingTabNavigation.value = null
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_isOutfitMutationBusy", false)
        setStateFlow(host.session, "_inventory", buildInventory())
        setWornAttachmentIds(host.session, setOf(hairItemId, ringItemId))

        val hairLocalId = 5501L
        host.session.scene.clear()
        host.session.scene.putForTest(
            SimObject(
                localId = hairLocalId,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 2, // Skull
                attachItemId = hairItemId,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitsAppearanceScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Tap the worn attachment row to open WornAttachmentActionSheet.
        val _ = composeRule.onNodeWithTag("cof_attachment_row_$hairCofLinkId")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("worn_attachment_action_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_touch")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_edit")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_attach_to")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("cof_find_original_$hairCofLinkId")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_take_off")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()

        // Tapping Edit in Build Studio queues the World Build Studio request on Object tab.
        val _ = composeRule.onNodeWithTag("worn_attachment_action_edit")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(hairLocalId, host.pendingBuildStudioEdit.value?.localId)
        assertEquals(BuildStudioTab.OBJECT, host.pendingBuildStudioEdit.value?.initialTab)
        assertEquals("WORLD", host.pendingTabNavigation.value?.second)

        // Re-open via overflow button and tap Attach To to open AttachmentPointPickerDialog.
        val _ = composeRule.onNodeWithTag("cof_attachment_more_$hairCofLinkId")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_attach_to")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("attach_picker_mode_add").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("attach_picker_mode_replace").assertIsDisplayed()
    }

    @Test
    fun wornAttachmentActionSheetDisablesActionsWhenDisconnectedBusyOrMissingScene() {
        val entry = MergedWornAttachment(
            key = "worn_$ringCofLinkId",
            name = "Silver Signet Ring",
            inventoryItem = ringCofLink,
            detachItemId = ringItemId,
            localId = null,
            attachmentPoint = 6, // Right Hand
            testTagId = ringCofLinkId.toString(),
            isTemporary = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornAttachmentActionSheet(
                    entry = entry,
                    slotLabel = "Right Hand",
                    fallbackSlotLabel = "Attachment",
                    liveLocalId = null,
                    isConnected = true,
                    isOutfitMutationBusy = false,
                    onDismiss = {},
                    onTouch = {},
                    onEditInBuildStudio = {},
                    onAttachTo = {},
                    onFindOriginal = {},
                    onTakeOff = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Missing scene object disables Touch & Edit with clear status note, while Attach To & Take Off stay enabled.
        val _ = composeRule.onNodeWithTag("worn_attachment_action_touch").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_edit").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_attach_to").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_take_off").assertIsEnabled()
    }

    @Test
    fun wornAttachmentActionSheetHidesInventoryActionsForTemporaryAttachments() {
        val tempEntry = MergedWornAttachment(
            key = "scene_8801",
            name = "Experience Demo Visor",
            inventoryItem = null,
            detachItemId = null,
            localId = 8801L,
            attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
            testTagId = "local_8801",
            isTemporary = true,
        )
        var touchedLocalId: Long? = null
        var editedLocalId: Long? = null
        var tookOff = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornAttachmentActionSheet(
                    entry = tempEntry,
                    slotLabel = "HUD Top Right",
                    fallbackSlotLabel = "Attachment",
                    liveLocalId = 8801L,
                    isConnected = true,
                    isOutfitMutationBusy = false,
                    onDismiss = {},
                    onTouch = { touchedLocalId = it },
                    onEditInBuildStudio = { editedLocalId = it },
                    onAttachTo = {},
                    onFindOriginal = {},
                    onTakeOff = { tookOff = true },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("worn_attachment_action_touch")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(8801L, touchedLocalId)
        val _ = composeRule.onNodeWithTag("worn_attachment_action_edit")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(8801L, editedLocalId)
        val _ = composeRule.onNodeWithTag("worn_attachment_action_take_off")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(tookOff)

        // Attach To and Find Original are hidden for temporary attachments without inventory items.
        composeRule.onNodeWithTag("worn_attachment_action_attach_to").assertDoesNotExist()
        composeRule.onNodeWithTag("cof_find_original_local_8801").assertDoesNotExist()
    }

    @Test
    fun wornAttachmentActionSheetDisablesMutationActionsWhenDisconnectedOrBusy() {
        val entry = MergedWornAttachment(
            key = "worn_$hairCofLinkId",
            name = "Valerie Mesh Hair",
            inventoryItem = hairCofLink,
            detachItemId = hairItemId,
            localId = 5501L,
            attachmentPoint = 2, // Skull
            testTagId = hairCofLinkId.toString(),
            isTemporary = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornAttachmentActionSheet(
                    entry = entry,
                    slotLabel = "Skull",
                    fallbackSlotLabel = "Attachment",
                    liveLocalId = 5501L,
                    isConnected = true,
                    isOutfitMutationBusy = true,
                    onDismiss = {},
                    onTouch = {},
                    onEditInBuildStudio = {},
                    onAttachTo = {},
                    onFindOriginal = {},
                    onTakeOff = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("worn_attachment_action_touch").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_edit").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_attach_to").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("worn_attachment_action_take_off").assertIsNotEnabled()
    }

    @Test
    fun inventoryActionBottomSheetShowsTouchAndEditAboveDetachForWornAttachment() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.pendingBuildStudioEdit.value = null
        host.pendingTabNavigation.value = null
        val inv = buildInventory()
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_isOutfitMutationBusy", false)
        setStateFlow(host.session, "_inventory", inv)
        setWornAttachmentIds(host.session, setOf(hairItemId))

        val hairLocalId = 6601L
        host.session.scene.clear()
        host.session.scene.putForTest(
            SimObject(
                localId = hairLocalId,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 2, // Skull
                attachItemId = hairItemId,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    host = host,
                    inv = inv,
                    target = InventoryTarget.Item(hairOriginal),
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
                )
            }
        }
        composeRule.waitForIdle()

        val touchNode = composeRule.onNodeWithTag("inventory_sheet_touch_item")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val editNode = composeRule.onNodeWithTag("inventory_sheet_edit_item")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val detachNode = composeRule.onNodeWithTag("inventory_sheet_detach_item")
            .assertIsDisplayed()

        // Verify Touch and Edit appear above Detach.
        val touchTop = touchNode.getUnclippedBoundsInRoot().top
        val editTop = editNode.getUnclippedBoundsInRoot().top
        val detachTop = detachNode.getUnclippedBoundsInRoot().top
        assertTrue("Touch should appear above Edit", touchTop < editTop)
        assertTrue("Edit should appear above Detach", editTop < detachTop)

        // Tap Edit in Build Studio and verify ViewerHost routing.
        val _ = editNode.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(hairLocalId, host.pendingBuildStudioEdit.value?.localId)
        assertEquals(BuildStudioTab.OBJECT, host.pendingBuildStudioEdit.value?.initialTab)
        assertEquals("WORLD", host.pendingTabNavigation.value?.second)
    }

    @Test
    fun inventoryActionBottomSheetDisablesTouchAndEditWhenLiveSceneObjectMissing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        val inv = buildInventory()
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_isOutfitMutationBusy", false)
        setStateFlow(host.session, "_inventory", inv)
        setWornAttachmentIds(host.session, setOf(ringItemId))
        host.session.scene.clear()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    host = host,
                    inv = inv,
                    target = InventoryTarget.Item(ringOriginal),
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
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_sheet_touch_item").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("inventory_sheet_edit_item").assertIsNotEnabled()
        val _ = composeRule.onNodeWithText("Silver Signet Ring").assertIsDisplayed()
    }
}
