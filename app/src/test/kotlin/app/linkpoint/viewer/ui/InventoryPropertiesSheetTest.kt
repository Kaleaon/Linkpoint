package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class InventoryPropertiesSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val creatorId = UUID.fromString("30000000-0000-4000-8000-000000000001")
    private val assetId = UUID.fromString("40000000-0000-4000-8000-000000000001")

    private fun sampleItem(
        parentId: UUID = objectsId,
        baseMask: Long = InventoryPermissions.PERM_ALL,
        ownerMask: Long = InventoryPermissions.PERM_ALL,
        saleType: Int = InventorySaleType.COPY,
        salePrice: Int = 50,
    ): InventoryItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000099"),
        parentId = parentId,
        name = "Test Jacket",
        assetType = 5,
        invType = 5,
        description = "Starter jacket description",
        assetId = assetId,
        creatorId = creatorId,
        ownerId = creatorId,
        baseMask = baseMask,
        ownerMask = ownerMask,
        nextOwnerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        saleType = saleType,
        salePrice = salePrice,
    )

    private fun sampleInventoryState(): InventoryState = InventoryState(
        rootId = rootId,
        libraryRootId = libRootId,
        folders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
        ),
        loaded = linkedSetOf(rootId, objectsId, libRootId),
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
}
