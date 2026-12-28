package app.linkpoint.viewer.ui

import app.linkpoint.viewer.UnpackProgressState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class ShoppingSheetsAndUnpackTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun objectBuySheetLogicComputesAffordabilityAndRemainingBalance() {
        assertEquals("1,420", ObjectBuySheetLogic.formatLinden(1420, Locale.US))
        assertEquals("250", ObjectBuySheetLogic.formatLinden(250, Locale.US))

        assertEquals(1170, ObjectBuySheetLogic.remainingBalance(1420, 250))
        assertFalse(ObjectBuySheetLogic.isUnaffordable(1420, 250))
        assertFalse(ObjectBuySheetLogic.isUnaffordable(250, 250))

        assertEquals(-50, ObjectBuySheetLogic.remainingBalance(200, 250))
        assertTrue(ObjectBuySheetLogic.isUnaffordable(200, 250))

        // Free items and unknown balance are not blocked locally.
        assertFalse(ObjectBuySheetLogic.isUnaffordable(0, 0))
        assertFalse(ObjectBuySheetLogic.isUnaffordable(null, 250))
        assertNull(ObjectBuySheetLogic.remainingBalance(null, 250))
    }

    @Test
    fun objectBuySheetLogicFormatsNextOwnerPermissionsAndDeliverySummary() {
        assertEquals("Copy · Modify", ObjectBuySheetLogic.formatNextOwnerPerms(0x0000C000L))
        assertEquals("Copy", ObjectBuySheetLogic.formatNextOwnerPerms(0x00008000L))
        assertEquals("Copy · Transfer", ObjectBuySheetLogic.formatNextOwnerPerms(0x0000A000L))
        assertEquals("Copy · Modify · Transfer", ObjectBuySheetLogic.formatNextOwnerPerms(0x0000E000L))
        assertEquals("No transfer", ObjectBuySheetLogic.formatNextOwnerPerms(0L))

        assertTrue(ObjectBuySheetLogic.deliverySummary(1, "Vase").contains("original", ignoreCase = true))
        assertTrue(ObjectBuySheetLogic.deliverySummary(2, "Jacket").contains("Received Items"))
        assertTrue(ObjectBuySheetLogic.deliverySummary(3, "Cyberpunk Vendor").contains("Cyberpunk Vendor"))
    }

    @Test
    fun unpackProgressStateUnconfirmedRetainsBoxLocalIdForManualCleanup() {
        val state = UnpackProgressState.Unconfirmed(
            itemName = "Starter Box",
            reason = UiText.DynamicString("Kept in-world"),
            boxLocalId = 12345L,
        )
        assertEquals("Starter Box", state.itemName)
        assertEquals(12345L, state.boxLocalId)
        assertFalse(state.hasNoCopyContents)

        val noCopyState = UnpackProgressState.Unconfirmed(
            itemName = "Rare Box",
            reason = UiText.DynamicString("Kept in-world"),
            boxLocalId = 67890L,
            hasNoCopyContents = true,
        )
        assertTrue(noCopyState.hasNoCopyContents)
    }

    @Test
    fun shoppingAndInventoryScreensEnforceThemeAndParityContracts() {
        val buySheetSrc = readAppSource("app/linkpoint/viewer/ui/ObjectBuySheet.kt")
        val worldActionSrc = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")
        val buildSrc = readAppSource("app/linkpoint/viewer/ui/BuildStudioSheet.kt")
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")
        val coordinatorSrc = readAppSource("app/linkpoint/viewer/BoxUnpackCoordinator.kt")

        val hexColorRegex = Regex("""Color\s*\(\s*0x[0-9A-Fa-f]+""")
        for ((name, src) in listOf(
            "ObjectBuySheet.kt" to buySheetSrc,
            "BuildStudioSheet.kt" to buildSrc,
        )) {
            assertFalse("$name must not hardcode hex colors", hexColorRegex.containsMatchIn(src))
            assertFalse("$name must not use CircularProgressIndicator", "CircularProgressIndicator" in src)
        }

        // ObjectBuySheet wired from both WorldActionSheet and ObjectDetailsDialog
        assertTrue(buySheetSrc.contains("requestTaskInventory"))
        assertTrue(buySheetSrc.contains("refreshBalance"))
        assertTrue(buySheetSrc.contains("linkpointPoliteStatus"))
        assertTrue(worldActionSrc.contains("ObjectBuySheet("))
        assertTrue(worldActionSrc.contains("object_dialog_buy"))
        assertTrue(worldActionSrc.contains("object_dialog_pay"))

        // InventoryScreen refresh bypasses loaded guard & Rez in World exists
        assertTrue(infoSrc.contains("inventory_refresh"))
        assertTrue(infoSrc.contains("forceRefreshNonce"))
        assertTrue(infoSrc.contains("inventory_sheet_rez_in_world"))
        assertTrue(infoSrc.contains("rezInventoryItem"))

        // BoxUnpackCoordinator verifies live inventoryDeliveries before returning rezzed box
        assertTrue(coordinatorSrc.contains("inventoryDeliveries"))
        assertTrue(coordinatorSrc.contains("UnpackProgressState.Unconfirmed"))

        // BuildStudioTab.CONTENTS provides Copy to Inventory, Copy & Wear, per-item Copy, and delete confirm
        assertTrue(buildSrc.contains("contents_copy_to_inventory"))
        assertTrue(buildSrc.contains("contents_copy_and_wear"))
        assertTrue(buildSrc.contains("contents_copy_item"))
        assertTrue(buildSrc.contains("contents_delete_confirm"))
        assertTrue(buildSrc.contains("host.unpackRezzedObject(selectedObject, boxName, alsoWear = true)"))
        assertTrue(hostSrc.contains("wearFolderOutfitItems"))
        assertTrue(coordinatorSrc.contains("wearFolderOutfitItems"))
        assertTrue(buildSrc.contains("linkpointPoliteStatus"))
    }

    @Test
    fun objectBuySheetLogicGatesConfirmBuyOnBalanceAndContents() {
        assertEquals(10_000L, ObjectBuySheetLogic.LOAD_TIMEOUT_MS)
        assertTrue(ObjectBuySheetLogic.requiresVerifiedBalance(450))
        assertFalse(ObjectBuySheetLogic.requiresVerifiedBalance(0))
        assertTrue(ObjectBuySheetLogic.requiresVerifiedContents(3))
        assertFalse(ObjectBuySheetLogic.requiresVerifiedContents(1))
        assertFalse(ObjectBuySheetLogic.requiresVerifiedContents(2))

        // Paid original/copy sale requires verified balance, not contents.
        assertFalse(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 2, balance = null, contentsLoaded = false, submitting = false))
        assertTrue(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 2, balance = 1000, contentsLoaded = false, submitting = false))
        assertFalse(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 2, balance = 100, contentsLoaded = true, submitting = false))

        // Contents-only sale (saleType == 3) requires loaded contents even when free.
        assertFalse(ObjectBuySheetLogic.canConfirmPurchase(price = 0, saleType = 3, balance = null, contentsLoaded = false, submitting = false))
        assertTrue(ObjectBuySheetLogic.canConfirmPurchase(price = 0, saleType = 3, balance = null, contentsLoaded = true, submitting = false))

        // Paid contents-only sale requires both verified balance and loaded contents.
        assertFalse(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 3, balance = 1250, contentsLoaded = false, submitting = false))
        assertFalse(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 3, balance = null, contentsLoaded = true, submitting = false))
        assertTrue(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 3, balance = 1250, contentsLoaded = true, submitting = false))
        assertFalse(ObjectBuySheetLogic.canConfirmPurchase(price = 450, saleType = 3, balance = 1250, contentsLoaded = true, submitting = true))

        // Free non-contents sale is allowed immediately.
        assertTrue(ObjectBuySheetLogic.canConfirmPurchase(price = 0, saleType = 2, balance = null, contentsLoaded = false, submitting = false))
    }

    @Test
    fun objectBuySheetLogicComputesContentsHeaderAndBlockedReasons() {
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_object_buy_contents_loading),
            ObjectBuySheetLogic.contentsSectionHeader(null, null),
        )
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_object_buy_contents_unavailable),
            ObjectBuySheetLogic.contentsSectionHeader(null, "Timed out"),
        )
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_object_buy_contents_header, 1, 1),
            ObjectBuySheetLogic.contentsSectionHeader(1, null),
        )
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_object_buy_contents_header, 3, 3),
            ObjectBuySheetLogic.contentsSectionHeader(3, "Stale error"),
        )

        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.commerce_object_buy_err_waiting_balance),
            ObjectBuySheetLogic.confirmBlockedReason(450, 2, null, false, null, null),
        )
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.commerce_object_buy_err_verify_balance),
            ObjectBuySheetLogic.confirmBlockedReason(450, 2, null, false, "Timeout", null),
        )
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.commerce_object_buy_err_waiting_contents),
            ObjectBuySheetLogic.confirmBlockedReason(450, 3, 1250, false, null, "Timed out"),
        )
        assertNull(ObjectBuySheetLogic.confirmBlockedReason(450, 3, 1250, true, null, null))
        assertNull(ObjectBuySheetLogic.confirmBlockedReason(450, 3, 100, false, null, null))
    }

    @Test
    fun objectBuySheetLogicOffersBuyLindenOnlyOnShortfallWithValidatedUrl() {
        val validUrl = "https://secondlife.com/my/lindex/buy.php"

        assertTrue(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = true,
                insufficientBalanceError = false,
                buyCurrencyUrl = validUrl,
            ),
        )
        assertTrue(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = false,
                insufficientBalanceError = true,
                buyCurrencyUrl = validUrl,
            ),
        )
        assertTrue(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = true,
                insufficientBalanceError = true,
                buyCurrencyUrl = validUrl,
            ),
        )
        assertFalse(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = false,
                insufficientBalanceError = false,
                buyCurrencyUrl = validUrl,
            ),
        )
        assertFalse(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = true,
                insufficientBalanceError = false,
                buyCurrencyUrl = null,
            ),
        )
        assertFalse(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = true,
                insufficientBalanceError = true,
                buyCurrencyUrl = "   ",
            ),
        )
        assertFalse(
            ObjectBuySheetLogic.shouldOfferBuyLinden(
                unaffordable = false,
                insufficientBalanceError = true,
                buyCurrencyUrl = null,
            ),
        )
    }

    @Test
    fun errorStatesAndHonestWearableCopyContractsHoldAcrossScreens() {
        val buySheetSrc = readAppSource("app/linkpoint/viewer/ui/ObjectBuySheet.kt")
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")
        val gridSplashSrc = readAppSource("app/linkpoint/viewer/ui/GridSplashPanel.kt")
        val notifSrc = readAppSource("app/linkpoint/viewer/ui/NotificationCenterUi.kt")

        // ObjectBuySheet: bounded timeout, retry UI, Confirm Buy gating, and Buy L$ shortfall recovery
        assertTrue(buySheetSrc.contains("withTimeoutOrNull(ObjectBuySheetLogic.LOAD_TIMEOUT_MS)"))
        assertTrue(buySheetSrc.contains("object_buy_contents_error"))
        assertTrue(buySheetSrc.contains("object_buy_contents_retry"))
        assertTrue(buySheetSrc.contains("ObjectBuySheetLogic.canConfirmPurchase("))
        assertTrue(buySheetSrc.contains("ObjectBuySheetLogic.shouldOfferBuyLinden("))
        assertTrue(buySheetSrc.contains("BuyLandModalDefaults.validatedHttpsUrl("))
        assertTrue(buySheetSrc.contains("launchValidatedHttpsUrl("))
        assertTrue(buySheetSrc.contains("object_buy_buy_l_button"))

        // InfoScreens: Edit Notecard gates editor on fetchNotecardText success, and Add Layer is gated on unknown or stackable slots
        assertFalse(infoSrc.contains("getOrDefault(\"\")"))
        assertTrue(infoSrc.contains("inventory_notecard_edit_load_modal"))
        assertTrue(infoSrc.contains("inventory_notecard_edit_retry"))
        assertTrue(infoSrc.contains("inventory_sheet_add_layer"))
        assertTrue(infoSrc.contains("wornWearableType ?: inv.resolveWearableType(target.item)"))
        assertTrue(infoSrc.contains("wornEntry?.wearableType ?: inv.resolveWearableType(item)"))
        assertTrue(infoSrc.contains("wt == null || wt.isStackable"))
        assertTrue(infoSrc.contains("wearItemResult(item, replace = false)"))

        // GridSplashPanel: preserves fetchGridLiveInfo errors and handles SlurlWebView browser launch failures
        assertFalse(gridSplashSrc.contains("fetchGridLiveInfo(grid) }.getOrNull()"))
        assertTrue(gridSplashSrc.contains("grid_info_error"))
        assertTrue(gridSplashSrc.contains("grid_info_retry"))
        assertTrue(gridSplashSrc.contains("slurl_webview_browser_error"))
        assertTrue(gridSplashSrc.contains("slurl_webview_copy_link"))

        // LoadUrlCautionModal: keeps dialog open on failure and offers Copy Link
        assertTrue(notifSrc.contains("load_url_launch_error"))
        assertTrue(notifSrc.contains("load_url_copy_link"))
        assertTrue(notifSrc.contains("ActivityNotFoundException"))
    }
}
