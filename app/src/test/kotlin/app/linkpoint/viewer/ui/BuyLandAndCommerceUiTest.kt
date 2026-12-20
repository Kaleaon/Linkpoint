package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.ParcelPurchaseValidationResult
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.CommerceConfirmationDialogDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID

class BuyLandAndCommerceUiTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun eligibleLandGroupsFiltersStrictlyByLandDeedPower() {
        val officerGroup = GroupInfo(
            id = UUID.randomUUID(),
            name = "Coastal Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_DEED,
        )
        val memberGroup = GroupInfo(
            id = UUID.randomUUID(),
            name = "Bayview Yacht Club",
            acceptNotices = true,
            powers = 0L,
        )
        val nilGroup = GroupInfo(
            id = UUID(0L, 0L),
            name = "Invalid Nil",
            acceptNotices = false,
            powers = GroupPowers.GP_LAND_DEED,
        )

        val eligible = BuyLandModalDefaults.eligibleLandGroups(listOf(officerGroup, memberGroup, nilGroup))
        assertEquals(listOf(officerGroup), eligible)
    }

    @Test
    fun validatedHttpsUrlEnforcesHttpsSchemeAndRejectsEmptyOrInsecureUrls() {
        assertEquals(Grid.AGNI.buyCurrencyUrl, BuyLandModalDefaults.validatedHttpsUrl(Grid.AGNI.buyCurrencyUrl))
        assertEquals(Grid.ADITI.transactionHistoryUrl, BuyLandModalDefaults.validatedHttpsUrl(Grid.ADITI.transactionHistoryUrl))
        assertNull(BuyLandModalDefaults.validatedHttpsUrl(Grid.OSGRID.buyCurrencyUrl))
        assertNull(BuyLandModalDefaults.validatedHttpsUrl(Grid.LOCAL.transactionHistoryUrl))
        assertNull(BuyLandModalDefaults.validatedHttpsUrl("http://secondlife.com/my/lindex/buy.php"))
        assertNull(BuyLandModalDefaults.validatedHttpsUrl("javascript:alert(1)"))
        assertNull(BuyLandModalDefaults.validatedHttpsUrl("https://user:pass@secondlife.com/buy"))
    }

    @Test
    fun formattingAndValidationSummariesCoverEdgeCases() {
        assertEquals("12,500", BuyLandModalDefaults.formatWholeNumber(12_500, Locale.US))
        assertEquals("12.500", BuyLandModalDefaults.formatWholeNumber(12_500, Locale.GERMANY))
        assertEquals("1h", BuyLandModalDefaults.formatPassDuration(1f, Locale.US))
        assertEquals("1.5h", BuyLandModalDefaults.formatPassDuration(1.5f, Locale.US))
        assertEquals("1,5h", BuyLandModalDefaults.formatPassDuration(1.5f, Locale.GERMANY))
        assertEquals("—", BuyLandModalDefaults.formatPassDuration(0f, Locale.US))

        val shortfallMsg = BuyLandModalDefaults.validationSummary(
            ParcelPurchaseValidationResult.InsufficientBalance(available = 8_000, required = 12_500),
            locale = Locale.US,
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.commerce_buy_land_validation_insufficient_balance,
                app.linkpoint.viewer.ui.components.LocaleFormatters.formatLinden(4_500, locale = Locale.US),
            ),
            shortfallMsg,
        )
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.commerce_buy_land_validation_covenant_not_accepted),
            BuyLandModalDefaults.validationSummary(ParcelPurchaseValidationResult.CovenantNotAccepted),
        )
    }

    @Test
    fun buyLandModalEstateToolsAndBalanceDialogRespectThemeAndSecurityGuardrails() {
        val buyLandSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BuyLandModal.kt").readText()
        assertTrue("BuyLandModal must use ThemedToolPanel", buyLandSrc.contains("ThemedToolPanel"))
        assertTrue("BuyLandModal must use LinkpointLoadingState", buyLandSrc.contains("LinkpointLoadingState"))
        assertFalse("BuyLandModal must not use CircularProgressIndicator", buyLandSrc.contains("CircularProgressIndicator"))
        assertFalse("BuyLandModal must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(buyLandSrc))
        assertFalse("BuyLandModal must use toUri() instead of Uri.parse", buyLandSrc.contains("Uri.parse"))
        assertTrue("BuyLandModal must rethrow CancellationException", buyLandSrc.contains("CancellationException"))

        val estateSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/EstateToolsSection.kt").readText()
        assertTrue("EstateToolsSection must check ParcelPurchaseValidator.checkAvailability", estateSrc.contains("ParcelPurchaseValidator.checkAvailability"))
        assertTrue("EstateToolsSection must mount BuyLandModal", estateSrc.contains("BuyLandModal("))
        assertTrue("EstateToolsSection must wire parcel_buy_pass_btn", estateSrc.contains("parcel_buy_pass_btn"))
        assertTrue("EstateToolsSection must call buyParcelPass()", estateSrc.contains("buyParcelPass()"))
        assertFalse("EstateToolsSection must not call bare buyCurrentParcel()", estateSrc.contains("buyCurrentParcel()"))

        val balanceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt").readText()
        assertTrue("BalanceAndPaymentsDialog must wire Buy L$ button", balanceSrc.contains("balance_dialog_buy_l_button"))
        assertTrue("BalanceAndPaymentsDialog must wire Transaction History button", balanceSrc.contains("balance_dialog_history_button"))
        assertFalse("LindenPaymentModal must not use Uri.parse", balanceSrc.contains("Uri.parse"))
    }

    @Test
    fun buyLandModalDefinesCovenantTimeoutReachableRetryAndInlinePurchaseErrorBanner() {
        assertEquals(8_000L, BuyLandModalDefaults.COVENANT_REPLY_TIMEOUT_MS)

        val buyLandSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BuyLandModal.kt").readText()
        assertTrue(
            "BuyLandModal must await COVENANT_REPLY_TIMEOUT_MS via delay",
            buyLandSrc.contains("delay(BuyLandModalDefaults.COVENANT_REPLY_TIMEOUT_MS)"),
        )
        assertTrue(
            "BuyLandModal must expose 48dp minimum height on covenant retry button",
            buyLandSrc.contains("buy_land_covenant_retry_btn") &&
                Regex("""defaultMinSize\(minHeight\s*=\s*48\.dp\)\s*\.testTag\("buy_land_covenant_retry_btn"\)""").containsMatchIn(buyLandSrc),
        )
        assertFalse(
            "BuyLandModal must not discard runCatching results in Retry handler",
            buyLandSrc.contains("val _ = runCatching"),
        )
        assertTrue(
            "BuyLandModal must render inline submission error banner with polite status semantics",
            buyLandSrc.contains("buy_land_submission_error") && buyLandSrc.contains("linkpointPoliteStatus()"),
        )
        assertTrue(
            "BuyLandModal must use localized strings for covenant timeout, request failure, and disconnected purchase errors",
            buyLandSrc.contains("R.string.commerce_buy_land_covenant_timeout") &&
                buyLandSrc.contains("R.string.commerce_buy_land_covenant_request_failed") &&
                buyLandSrc.contains("R.string.commerce_buy_land_disconnected"),
        )
        assertFalse(
            "BuyLandModal must not hardcode Color(...) literals",
            Regex("""\bColor\s*\(""").containsMatchIn(buyLandSrc),
        )
        assertFalse(
            "BuyLandModal must not use raw Material 3 interactive button controls",
            Regex("""(?<![A-Za-z0-9_])(Button|OutlinedButton|TextButton|FilledTonalButton)\s*\(""").containsMatchIn(buyLandSrc),
        )
    }

    @Test
    fun dropdownSelectorSemanticsExposeButtonRoleGroupLabelAndExpandedState() {
        val collapsedCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildDropdownSelectorSemantics(
                label = "Group",
                selectedValue = "Coastal Builders Guild",
                expanded = false,
            ),
        )
        assertEquals(Role.Button, collapsedCfg[SemanticsProperties.Role])
        assertEquals(listOf("Group: Coastal Builders Guild"), collapsedCfg[SemanticsProperties.ContentDescription])
        assertEquals("Collapsed", collapsedCfg[SemanticsProperties.StateDescription])

        val expandedCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildDropdownSelectorSemantics(
                label = "Group",
                selectedValue = "Coastal Builders Guild",
                expanded = true,
            ),
        )
        assertEquals(Role.Button, expandedCfg[SemanticsProperties.Role])
        assertEquals(listOf("Group: Coastal Builders Guild"), expandedCfg[SemanticsProperties.ContentDescription])
        assertEquals("Expanded", expandedCfg[SemanticsProperties.StateDescription])

        val emptyValueCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildDropdownSelectorSemantics(
                label = "Group",
                selectedValue = "   ",
                expanded = false,
            ),
        )
        assertEquals(listOf("Group"), emptyValueCfg[SemanticsProperties.ContentDescription])
    }

    @Test
    fun commerceConfirmationDialogDefaultsEnforceDismissalBlockingAndAdaptiveWidths() {
        val dismissibleProps = CommerceConfirmationDialogDefaults.dialogProperties(canDismiss = true)
        assertFalse(dismissibleProps.usePlatformDefaultWidth)
        assertFalse(dismissibleProps.dismissOnClickOutside)
        assertTrue(dismissibleProps.dismissOnBackPress)
        assertFalse(dismissibleProps.decorFitsSystemWindows)

        val lockedProps = CommerceConfirmationDialogDefaults.dialogProperties(canDismiss = false)
        assertFalse(lockedProps.dismissOnClickOutside)
        assertFalse(lockedProps.dismissOnBackPress)

        // Phone (< 600.dp): viewport width minus 24.dp margin, clamped to >= 280.dp
        assertEquals(336.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(360.dp))
        assertEquals(388.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(412.dp))
        assertEquals(280.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(280.dp))

        // Tablet (600.dp..839.dp): capped at 440.dp
        assertEquals(440.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(600.dp))
        assertEquals(440.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(720.dp))
        assertEquals(440.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(839.dp))

        // Desktop (>= 840.dp): capped at 460.dp
        assertEquals(460.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(840.dp))
        assertEquals(460.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(1280.dp))

        // Signed L$ formatting for projected balances
        assertEquals(
            "L$ 2,500",
            CommerceConfirmationDialogDefaults.formatSignedLinden(2_500) { BuyLandModalDefaults.formatWholeNumber(it, Locale.US) },
        )
        assertEquals(
            "-L$ 4,500",
            CommerceConfirmationDialogDefaults.formatSignedLinden(-4_500) { BuyLandModalDefaults.formatWholeNumber(it, Locale.US) },
        )
    }
}
