package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InventoryPropertiesSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val currentOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val creatorId = UUID.fromString("30000000-0000-4000-8000-000000000001")
    private val assetId = UUID.fromString("40000000-0000-4000-8000-000000000001")

    private fun sampleItem(
        parentId: UUID = objectsId,
        assetType: Int = 5,
        invType: Int = 5,
        baseMask: Long = InventoryPermissions.PERM_ALL,
        ownerMask: Long = InventoryPermissions.PERM_ALL,
        nextOwnerMask: Long = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        saleType: Int = InventorySaleType.COPY,
        salePrice: Int = 50,
    ): InventoryItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000099"),
        parentId = parentId,
        name = "Test Jacket",
        assetType = assetType,
        invType = invType,
        description = "Starter jacket description",
        assetId = assetId,
        creatorId = creatorId,
        ownerId = creatorId,
        baseMask = baseMask,
        ownerMask = ownerMask,
        nextOwnerMask = nextOwnerMask,
        saleType = saleType,
        salePrice = salePrice,
    )

    private fun sampleInventoryState(): InventoryState = InventoryState(
        rootId = rootId,
        libraryRootId = libRootId,
        folders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            currentOutfitId to InventoryFolder(currentOutfitId, rootId, "Current Outfit", 46, 1),
            libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
        ),
        loaded = linkedSetOf(rootId, objectsId, trashId, currentOutfitId, libRootId),
    )

    @Test
    fun controlStateDisablesAllEditableControlsWhenReadOnlyOrSaving() {
        val fullPermItem = sampleItem(parentId = libRootId)

        val readOnlyState = InventoryPropertiesEditorLogic.controlState(
            item = fullPermItem,
            readOnly = true,
            saving = false,
        )
        assertFalse(readOnlyState.descriptionEnabled)
        assertFalse(readOnlyState.nextCopyEnabled)
        assertFalse(readOnlyState.nextModifyEnabled)
        assertFalse(readOnlyState.nextTransferEnabled)
        assertFalse(readOnlyState.groupCopyEnabled)
        assertFalse(readOnlyState.everyoneCopyEnabled)
        assertFalse(readOnlyState.salePriceEnabled)
        assertTrue(readOnlyState.enabledSaleTypes.isEmpty())

        val savingState = InventoryPropertiesEditorLogic.controlState(
            item = fullPermItem,
            readOnly = false,
            saving = true,
        )
        assertFalse(savingState.descriptionEnabled)
        assertFalse(savingState.nextCopyEnabled)
        assertFalse(savingState.nextModifyEnabled)
        assertFalse(savingState.nextTransferEnabled)
        assertFalse(savingState.groupCopyEnabled)
        assertFalse(savingState.everyoneCopyEnabled)
        assertFalse(savingState.salePriceEnabled)
        assertTrue(savingState.enabledSaleTypes.isEmpty())
    }

    @Test
    fun controlStatePreservesPermissionGatedEditabilityWhenNotReadOnly() {
        val fullPermItem = sampleItem(parentId = objectsId)
        val fullState = InventoryPropertiesEditorLogic.controlState(
            item = fullPermItem,
            readOnly = false,
            saving = false,
        )
        assertTrue(fullState.descriptionEnabled)
        assertTrue(fullState.nextCopyEnabled)
        assertTrue(fullState.nextModifyEnabled)
        assertTrue(fullState.nextTransferEnabled)
        assertTrue(fullState.groupCopyEnabled)
        assertTrue(fullState.everyoneCopyEnabled)
        assertTrue(fullState.salePriceEnabled)
        assertEquals(
            setOf(
                InventorySaleType.NOT_FOR_SALE,
                InventorySaleType.ORIGINAL,
                InventorySaleType.COPY,
                InventorySaleType.CONTENTS,
            ),
            fullState.enabledSaleTypes,
        )

        val copyOnlyItem = sampleItem(
            parentId = objectsId,
            baseMask = InventoryPermissions.PERM_COPY,
            ownerMask = InventoryPermissions.PERM_COPY,
        )
        val restrictedState = InventoryPropertiesEditorLogic.controlState(
            item = copyOnlyItem,
            readOnly = false,
            saving = false,
        )
        assertFalse(restrictedState.descriptionEnabled)
        assertTrue(restrictedState.nextCopyEnabled)
        assertFalse(restrictedState.nextModifyEnabled)
        assertFalse(restrictedState.nextTransferEnabled)
        assertTrue(restrictedState.groupCopyEnabled)
        assertTrue(restrictedState.everyoneCopyEnabled)
        assertTrue(restrictedState.salePriceEnabled)
        assertEquals(setOf(InventorySaleType.NOT_FOR_SALE), restrictedState.enabledSaleTypes)
    }

    @Test
    fun sheetDisablesEditableControlsShowsBannerAndKeepsCopyUuidEnabledWhenReadOnly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val copiedLabels = mutableListOf<String>()
        val libraryItem = sampleItem(parentId = libRootId)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryPropertiesSheet(
                    item = libraryItem,
                    inv = sampleInventoryState(),
                    host = app.host,
                    saving = false,
                    onDismiss = {},
                    onSave = {},
                    onCopiedUuid = { copiedLabels += it },
                    readOnly = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_properties_readonly_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_properties_description_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_next_copy").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_next_modify").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_next_transfer").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_group_copy").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_everyone_copy").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.NOT_FOR_SALE}").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.ORIGINAL}").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.COPY}").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.CONTENTS}").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_properties_sale_price_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_properties_save").assertDoesNotExist()

        composeRule.onNodeWithTag("inventory_properties_copy_creator_uuid").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_properties_copy_asset_uuid").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_properties_copy_item_uuid")
            .performScrollTo()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf("Item UUID"), copiedLabels)
    }

    @Test
    fun sheetKeepsPersonalModifiableItemEditableWhenReadOnlyIsFalse() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val personalItem = sampleItem(parentId = objectsId)
        var savedDescription: String? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryPropertiesSheet(
                    item = personalItem,
                    inv = sampleInventoryState(),
                    host = app.host,
                    saving = false,
                    onDismiss = {},
                    onSave = { savedDescription = it.description },
                    readOnly = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_properties_readonly_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_properties_description_input")
            .performScrollTo()
            .assertIsEnabled()
        composeRule.onNodeWithTag("inventory_properties_description_input").performTextClearance()
        composeRule.onNodeWithTag("inventory_properties_description_input").performTextInput("Updated description")
        composeRule.onNodeWithTag("inventory_prop_next_copy").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_next_modify").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_next_transfer").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_group_copy").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_everyone_copy").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.NOT_FOR_SALE}").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.ORIGINAL}").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.COPY}").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_prop_sale_${InventorySaleType.CONTENTS}").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_properties_sale_price_input").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_properties_save")
            .performScrollTo()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("Updated description", savedDescription)
    }

    @Test
    fun readOnlyReasonClassifiesLibraryLinkTrashCurrentOutfitAndEditableItems() {
        val inv = sampleInventoryState()

        assertEquals(
            InventoryPropertiesReadOnlyReason.LIBRARY,
            InventoryPropertiesEditorLogic.readOnlyReason(sampleItem(parentId = libRootId), inv),
        )
        assertEquals(
            InventoryPropertiesReadOnlyReason.LINK,
            InventoryPropertiesEditorLogic.readOnlyReason(sampleItem(parentId = objectsId, assetType = 24), inv),
        )
        assertEquals(
            InventoryPropertiesReadOnlyReason.LINK,
            InventoryPropertiesEditorLogic.readOnlyReason(sampleItem(parentId = objectsId, assetType = 25), inv),
        )
        assertEquals(
            InventoryPropertiesReadOnlyReason.TRASH,
            InventoryPropertiesEditorLogic.readOnlyReason(sampleItem(parentId = trashId), inv),
        )
        assertEquals(
            InventoryPropertiesReadOnlyReason.CURRENT_OUTFIT,
            InventoryPropertiesEditorLogic.readOnlyReason(sampleItem(parentId = currentOutfitId), inv),
        )
        assertNull(
            InventoryPropertiesEditorLogic.readOnlyReason(sampleItem(parentId = objectsId), inv),
        )
    }

    @Test
    fun toggleNextOwnerMaskEnforcesCopyOrTransferPreservesNonCmtBitsAndDoesNotExpandZeroAllowed() {
        val baseNonCmt = InventoryPermissions.PERM_MOVE

        // Turning off Copy when Transfer is off auto-enables Transfer
        val toggledCopyOff = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
            currentMask = baseNonCmt or InventoryPermissions.PERM_COPY,
            allowedMask = InventoryPermissions.PERM_ALL,
            bit = InventoryPermissions.PERM_COPY,
            enabled = false,
        )
        assertEquals(baseNonCmt or InventoryPermissions.PERM_TRANSFER, toggledCopyOff)

        // Turning off Transfer when Copy is off auto-enables Copy
        val toggledTransferOff = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
            currentMask = baseNonCmt or InventoryPermissions.PERM_TRANSFER,
            allowedMask = InventoryPermissions.PERM_ALL,
            bit = InventoryPermissions.PERM_TRANSFER,
            enabled = false,
        )
        assertEquals(baseNonCmt or InventoryPermissions.PERM_COPY, toggledTransferOff)

        // Copy-only item keeps Copy enabled when Copy is toggled off
        val copyOnlyKept = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
            currentMask = baseNonCmt or InventoryPermissions.PERM_COPY,
            allowedMask = InventoryPermissions.PERM_COPY,
            bit = InventoryPermissions.PERM_COPY,
            enabled = false,
        )
        assertEquals(baseNonCmt or InventoryPermissions.PERM_COPY, copyOnlyKept)

        // Zero allowedMask must NOT expand to PERM_ALL and must preserve non-CMT bits
        val zeroAllowed = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
            currentMask = baseNonCmt,
            allowedMask = 0L,
            bit = InventoryPermissions.PERM_COPY,
            enabled = true,
        )
        assertEquals(baseNonCmt, zeroAllowed)
    }

    @Test
    fun sheetShowsLinkReadOnlyBannerAndLinkedTargetUuidLabelForLinks() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val copiedLabels = mutableListOf<String>()
        val linkItem = sampleItem(parentId = objectsId, assetType = 24, invType = 18)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryPropertiesSheet(
                    item = linkItem,
                    inv = sampleInventoryState(),
                    host = app.host,
                    saving = false,
                    onDismiss = {},
                    onSave = {},
                    onCopiedUuid = { copiedLabels += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_properties_readonly_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.inventory_properties_readonly_link_notice))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_properties_description_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_properties_save").assertDoesNotExist()

        val linkedTargetLabel = app.getString(R.string.inventory_properties_linked_target_uuid)
        composeRule.onNodeWithText(linkedTargetLabel)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.inventory_properties_asset_uuid))
            .assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_properties_copy_asset_uuid")
            .performScrollTo()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(linkedTargetLabel), copiedLabels)
    }

    @Test
    fun sheetShowsTrashReadOnlyBannerAndDisablesEditingForTrashedItems() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val trashedItem = sampleItem(parentId = trashId)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryPropertiesSheet(
                    item = trashedItem,
                    inv = sampleInventoryState(),
                    host = app.host,
                    saving = false,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_properties_readonly_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.inventory_properties_readonly_trash_notice))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_properties_description_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_properties_save").assertDoesNotExist()
    }

    @Test
    fun sheetShowsCurrentOutfitReadOnlyBannerAndDisablesEditingForCurrentOutfitItems() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val cofItem = sampleItem(parentId = currentOutfitId)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryPropertiesSheet(
                    item = cofItem,
                    inv = sampleInventoryState(),
                    host = app.host,
                    saving = false,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_properties_readonly_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.inventory_properties_readonly_current_outfit_notice))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_properties_description_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_properties_save").assertDoesNotExist()
    }

    @Test
    fun sheetAutoTogglesComplementaryNextOwnerBitWhenClearingLastOfCopyOrTransfer() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val personalItem = sampleItem(
            parentId = objectsId,
            nextOwnerMask = InventoryPermissions.PERM_MOVE or InventoryPermissions.PERM_COPY,
        )
        var savedNextOwnerMask: Long? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryPropertiesSheet(
                    item = personalItem,
                    inv = sampleInventoryState(),
                    host = app.host,
                    saving = false,
                    onDismiss = {},
                    onSave = { savedNextOwnerMask = it.nextOwnerMask },
                    readOnly = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_prop_next_copy")
            .performScrollTo()
            .assertIsOn()
        composeRule.onNodeWithTag("inventory_prop_next_transfer")
            .performScrollTo()
            .assertIsOff()

        // Turning Copy off while Transfer is off auto-enables Transfer
        composeRule.onNodeWithTag("inventory_prop_next_copy")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_prop_next_copy").assertIsOff()
        composeRule.onNodeWithTag("inventory_prop_next_transfer").assertIsOn()

        // Turning Transfer off while Copy is off auto-enables Copy
        composeRule.onNodeWithTag("inventory_prop_next_transfer")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_prop_next_copy").assertIsOn()
        composeRule.onNodeWithTag("inventory_prop_next_transfer").assertIsOff()

        // Turn Copy off once more so Transfer is enabled and save
        composeRule.onNodeWithTag("inventory_prop_next_copy")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_properties_save")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(InventoryPermissions.PERM_MOVE or InventoryPermissions.PERM_TRANSFER, savedNextOwnerMask)
    }
}
