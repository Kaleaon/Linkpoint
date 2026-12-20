package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.scene.AttachmentComplexity
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class OutfitGuardAndErrorRoutingRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000701")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-00000000070e")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000702")
    private val objectsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000703")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000704")

    private val shirtItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000001"),
        parentId = clothingFolderId,
        name = "Mesh Henley",
        description = "",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        flags = WearableType.SHIRT.code,
        assetId = UUID.fromString("71000000-0000-4000-8000-000000000001"),
    )

    private val shapeItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000002"),
        parentId = clothingFolderId,
        name = "Base Shape",
        description = "",
        assetType = InventoryActionLogic.ASSET_BODY_PART,
        invType = 18,
        flags = WearableType.SHAPE.code,
        assetId = UUID.fromString("71000000-0000-4000-8000-000000000002"),
    )

    private val visorItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000003"),
        parentId = objectsFolderId,
        name = "Cyber Visor",
        description = "",
        assetType = InventoryActionLogic.ASSET_MESH,
        invType = 22,
        assetId = UUID.fromString("71000000-0000-4000-8000-000000000003"),
    )

    private val linkedOutfitItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000004"),
        parentId = rootId,
        name = "Night Look Link",
        description = "",
        assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
        invType = 8,
        assetId = outfitFolderId,
    )

    private val brokenShirtLink = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000005"),
        parentId = clothingFolderId,
        name = "Broken Shirt Link",
        description = "",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        flags = WearableType.SHIRT.code,
        assetId = UUID.fromString("79000000-0000-4000-8000-000000000099"),
    )

    private fun sampleInventory(): InventoryState = InventoryState(
        rootId = rootId,
        folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            clothingFolderId to InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
            objectsFolderId to InventoryFolder(objectsFolderId, rootId, "Objects", 6, 1),
            outfitFolderId to InventoryFolder(outfitFolderId, rootId, "Night Look", 47, 1),
        ),
        items = mapOf(
            rootId to listOf(linkedOutfitItem),
            clothingFolderId to listOf(shirtItem, shapeItem, brokenShirtLink),
            objectsFolderId to listOf(visorItem),
            outfitFolderId to listOf(shirtItem),
        ),
        loaded = setOf(rootId, trashId, clothingFolderId, objectsFolderId, outfitFolderId),
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> setStateFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    @Suppress("UNCHECKED_CAST")
    private fun setWornWearables(session: ViewerSession, value: Map<WearableType, List<WornWearable>>) {
        val storeField = ViewerSession::class.java.getDeclaredField("wornWearablesStore")
        storeField.isAccessible = true
        val store = storeField.get(session)
        val flowField = store.javaClass.getDeclaredField("_wornWearables")
        flowField.isAccessible = true
        val flow = flowField.get(store) as MutableStateFlow<Map<WearableType, List<WornWearable>>>
        flow.value = value
    }

    private fun resetSession(session: ViewerSession) {
        setStateFlow(session, "_state", ConnectionState.DISCONNECTED)
        setStateFlow(session, "_isOutfitMutationBusy", false)
        setStateFlow<UUID?>(session, "_activeOutfitOperationFolderId", null)
        setWornWearables(session, emptyMap())
    }

    @Test
    fun inventoryActionBottomSheetGatesAttachmentRowsOnConnectionAndBusyState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventory()
        setStateFlow(host.session, "_inventory", inv)
        setStateFlow(host.session, "_state", ConnectionState.DISCONNECTED)
        setStateFlow(host.session, "_isOutfitMutationBusy", false)
        setStateFlow<UUID?>(host.session, "_activeOutfitOperationFolderId", null)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        InventoryActionBottomSheet(
                            target = InventoryTarget.Item(visorItem),
                            inv = inv,
                            host = host,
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
            }
            composeRule.waitForIdle()

            // Offline -> disabled
            val _ = composeRule.onNodeWithTag("inventory_sheet_add_attachment").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_attachment").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_attach_slot").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_detach_item").assertIsNotEnabled()

            // Connected & idle -> enabled
            composeRule.runOnUiThread {
                setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_add_attachment").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_attachment").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_attach_slot").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_detach_item").assertIsEnabled()

            // Busy -> disabled
            composeRule.runOnUiThread {
                setStateFlow(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_add_attachment").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_attachment").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_attach_slot").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_detach_item").assertIsNotEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun inventoryActionBottomSheetGatesWearableAndTakeOffRowsAndKeepsMandatoryBodyPartDisabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventory()
        setStateFlow(host.session, "_inventory", inv)
        setWornWearables(
            host.session,
            mapOf(
                WearableType.SHIRT to listOf(WornWearable(WearableType.SHIRT, shirtItem.id, shirtItem.assetId!!, shirtItem.name)),
                WearableType.SHAPE to listOf(WornWearable(WearableType.SHAPE, shapeItem.id, shapeItem.assetId!!, shapeItem.name)),
            ),
        )
        setStateFlow(host.session, "_state", ConnectionState.DISCONNECTED)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        InventoryActionBottomSheet(
                            target = InventoryTarget.Item(shirtItem),
                            inv = inv,
                            host = host,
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
            }
            composeRule.waitForIdle()

            // Offline -> disabled
            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_item").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_add_layer").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_takeoff_item").assertIsNotEnabled()

            // Connected & idle -> enabled for optional clothing
            composeRule.runOnUiThread {
                setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_item").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_add_layer").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_takeoff_item").assertIsEnabled()

            // Active folder outfit swap -> disabled
            composeRule.runOnUiThread {
                setStateFlow<UUID?>(host.session, "_activeOutfitOperationFolderId", outfitFolderId)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_item").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_add_layer").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_takeoff_item").assertIsNotEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun mandatoryBodyPartTakeOffRemainsDisabledWhenConnectedAndIdle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventory()
        setStateFlow(host.session, "_inventory", inv)
        setWornWearables(
            host.session,
            mapOf(
                WearableType.SHAPE to listOf(WornWearable(WearableType.SHAPE, shapeItem.id, shapeItem.assetId!!, shapeItem.name)),
            ),
        )
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        InventoryActionBottomSheet(
                            target = InventoryTarget.Item(shapeItem),
                            inv = inv,
                            host = host,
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
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_item").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_takeoff_item").assertIsNotEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun inventoryActionBottomSheetRoutesFailedWearAndAddLayerToOnOutfitError() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventory()
        setStateFlow(host.session, "_inventory", inv)
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)

        val notices = mutableListOf<String>()
        val errors = mutableListOf<String>()

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        InventoryActionBottomSheet(
                            target = InventoryTarget.Item(brokenShirtLink),
                            inv = inv,
                            host = host,
                            onDismiss = {},
                            onPrimaryLandmarkTeleport = {},
                            onPrimaryReadNotecard = {},
                            onPreviewTexture = {},
                            onEditNotecard = {},
                            onNewNotecard = {},
                            onWearFolderOutfit = { _, _ -> },
                            onOpenAttachmentPicker = {},
                            onOutfitNotice = notices::add,
                            onOutfitError = errors::add,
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
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_item")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_add_layer")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            assertTrue("Failed wear/add-layer must not route to onOutfitNotice", notices.isEmpty())
            assertEquals("Both failed wear and add-layer must route to onOutfitError", 2, errors.size)
            assertTrue("Error messages must be non-blank", errors.all { it.isNotBlank() })
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun avatarHealthSheetDisablesDetachWhenOfflineOrBusyAndShowsErrorStatusOnFailedDetach() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val missingAttachItemId = UUID.fromString("72000000-0000-4000-8000-000000000099")
        val report = AvatarComplexityReport(
            avatarId = UUID.randomUUID(),
            localId = 1L,
            score = 45_000,
            attachmentCount = 1,
            triangleEstimate = 15_000,
            isJellyDoll = false,
            attachments = listOf(
                AttachmentComplexity(
                    localId = 201L,
                    attachItemId = missingAttachItemId,
                    displayName = "Test Visor",
                    attachmentPoint = 2,
                    score = 15_000,
                    triangleEstimate = 5_000,
                    isMesh = true,
                ),
            ),
        )
        host.updateSelfAvatarComplexity(report)
        setStateFlow(host.session, "_state", ConnectionState.DISCONNECTED)
        setStateFlow(host.session, "_isOutfitMutationBusy", false)
        setStateFlow<UUID?>(host.session, "_activeOutfitOperationFolderId", null)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        AvatarHealthSheet(
                            host = host,
                            onResetSkeleton = {},
                            onClose = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val detachBtn = composeRule.onNodeWithTag("avatar_health_complexity_detach_201")
            val _ = detachBtn.performScrollTo()
            val _ = detachBtn.assertIsNotEnabled()

            // Connected & idle -> enabled
            composeRule.runOnUiThread {
                setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()
            val _ = detachBtn.assertIsEnabled()

            // Session outfit mutation busy -> disabled
            composeRule.runOnUiThread {
                setStateFlow(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()
            val _ = detachBtn.assertIsNotEnabled()

            // Clear session busy, set active folder swap -> still disabled
            composeRule.runOnUiThread {
                setStateFlow(host.session, "_isOutfitMutationBusy", false)
                setStateFlow<UUID?>(host.session, "_activeOutfitOperationFolderId", outfitFolderId)
            }
            composeRule.waitForIdle()
            val _ = detachBtn.assertIsNotEnabled()

            // Idle & connected again -> enabled; clicking triggers detach failure status
            composeRule.runOnUiThread {
                setStateFlow<UUID?>(host.session, "_activeOutfitOperationFolderId", null)
            }
            composeRule.waitForIdle()
            val _ = detachBtn.assertIsEnabled()
            val _ = detachBtn.performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("avatar_health_status").performScrollTo().assertIsDisplayed()
        } finally {
            host.updateSelfAvatarComplexity(null)
            resetSession(host.session)
        }
    }
}
