package app.linkpoint.viewer.ui

import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ObjectPayPrice
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.viewer.R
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

class LindenPaymentModalTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun payPriceReplyControlsPresetButtonsAndCustomInputVisibility() {
        val objId = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")

        // Resident transfer: standard [1, 5, 10, 20] presets + custom input enabled
        assertEquals(listOf(1, 5, 10, 20), LindenPaymentModalDefaults.visiblePresetAmounts(isResident = true, payPrice = null))
        assertTrue(LindenPaymentModalDefaults.isCustomInputVisible(isResident = true, payPrice = null))
        assertEquals("", LindenPaymentModalDefaults.initialCustomInput(isResident = true, payPrice = null))

        // Before PayPriceReply arrives on an object, presets & custom input stay hidden while loading
        assertTrue(LindenPaymentModalDefaults.visiblePresetAmounts(isResident = false, payPrice = null).isEmpty())
        assertFalse(LindenPaymentModalDefaults.isCustomInputVisible(isResident = false, payPrice = null))

        // Scripted vendor: llSetPayPrice(PAY_HIDE, [75, PAY_HIDE, 150, PAY_DEFAULT])
        val vendorPrice = ObjectPayPrice(
            objectId = objId,
            defaultPayPrice = ObjectPayPrice.PAY_HIDE,
            rawButtons = listOf(75, ObjectPayPrice.PAY_HIDE, 150, ObjectPayPrice.PAY_DEFAULT),
        )
        assertEquals(listOf(75, 150, 20), LindenPaymentModalDefaults.visiblePresetAmounts(isResident = false, payPrice = vendorPrice))
        assertFalse(LindenPaymentModalDefaults.isCustomInputVisible(isResident = false, payPrice = vendorPrice))
        assertEquals("", LindenPaymentModalDefaults.initialCustomInput(isResident = false, payPrice = vendorPrice))

        // Scripted tip jar with suggested custom price 25: llSetPayPrice(25, [25, 50, 100, 250])
        val tipJar = ObjectPayPrice(
            objectId = objId,
            defaultPayPrice = 25,
            rawButtons = listOf(25, 50, 100, 250),
        )
        assertEquals(listOf(25, 50, 100, 250), LindenPaymentModalDefaults.visiblePresetAmounts(isResident = false, payPrice = tipJar))
        assertTrue(LindenPaymentModalDefaults.isCustomInputVisible(isResident = false, payPrice = tipJar))
        assertEquals("25", LindenPaymentModalDefaults.initialCustomInput(isResident = false, payPrice = tipJar))
    }

    @Test
    fun confirmationGateNeverAllowsSingleTapTransferAndValidatesBalance() {
        val self = UUID.randomUUID()
        val recipient = UUID.randomUUID()

        // Empty draft cannot advance or transmit
        val emptyEval = LindenPaymentModalDefaults.evaluateDraft(
            selectedPreset = null,
            customInput = "",
            currentBalance = 500,
            isResident = true,
            targetId = recipient,
            selfId = self,
            payPrice = null,
        )
        assertEquals(PaymentValidationResult.EmptyAmount, emptyEval.validation)
        assertFalse(LindenPaymentModalDefaults.canAdvanceToConfirmation(PaymentModalStep.ENTRY, emptyEval.validation))
        assertFalse(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.CONFIRM, emptyEval.validation))

        // Valid preset in ENTRY step can advance to CONFIRM, but CANNOT transmit MoneyTransferRequest directly!
        val validEval = LindenPaymentModalDefaults.evaluateDraft(
            selectedPreset = 50,
            customInput = "",
            currentBalance = 500,
            isResident = true,
            targetId = recipient,
            selfId = self,
            payPrice = null,
        )
        assertEquals(PaymentValidationResult.Valid(50), validEval.validation)
        assertFalse(validEval.usingCustomInput)
        assertTrue(LindenPaymentModalDefaults.canAdvanceToConfirmation(PaymentModalStep.ENTRY, validEval.validation))
        assertFalse(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.ENTRY, validEval.validation))
        assertTrue(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.CONFIRM, validEval.validation))

        // Zero amount rejected
        val zeroEval = LindenPaymentModalDefaults.evaluateDraft(
            selectedPreset = null,
            customInput = "0",
            currentBalance = 500,
            isResident = true,
            targetId = recipient,
            selfId = self,
            payPrice = null,
        )
        assertEquals(PaymentValidationResult.InvalidAmount, zeroEval.validation)
        assertEquals(R.string.commerce_linden_payment_error_invalid_amount, LindenPaymentModalDefaults.validationMessageRes(zeroEval.validation))
        assertNotNull(
            LindenPaymentModalDefaults.validationMessage(
                validation = zeroEval.validation,
                resolveString = { resId, _ -> "res:$resId" },
                locale = Locale.US,
            ),
        )
        assertFalse(LindenPaymentModalDefaults.canAdvanceToConfirmation(PaymentModalStep.ENTRY, zeroEval.validation))
        assertFalse(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.CONFIRM, zeroEval.validation))

        // Over-balance amount rejected in both ENTRY and CONFIRM
        val overBalanceEval = LindenPaymentModalDefaults.evaluateDraft(
            selectedPreset = null,
            customInput = "501",
            currentBalance = 500,
            isResident = true,
            targetId = recipient,
            selfId = self,
            payPrice = null,
        )
        assertEquals(PaymentValidationResult.InsufficientBalance(500, 501), overBalanceEval.validation)
        assertEquals(R.string.commerce_linden_payment_error_insufficient_balance, LindenPaymentModalDefaults.validationMessageRes(overBalanceEval.validation))
        val overBalanceMsg = LindenPaymentModalDefaults.validationMessage(
            validation = overBalanceEval.validation,
            resolveString = { _, args -> args.joinToString("|") },
            locale = Locale.US,
        )
        assertNotNull(overBalanceMsg)
        assertTrue("L$ 500" in overBalanceMsg!!)
        assertTrue("L$ 501" in overBalanceMsg)
        assertFalse(LindenPaymentModalDefaults.canAdvanceToConfirmation(PaymentModalStep.ENTRY, overBalanceEval.validation))
        assertFalse(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.CONFIRM, overBalanceEval.validation))

        // Sanitizes non-digit characters cleanly
        assertEquals("125", LindenPaymentModalDefaults.sanitizeDigitsInput("-12.5 L$"))
        assertNull(LindenPaymentModalDefaults.validationMessageRes(PaymentValidationResult.Valid(125)))
        assertNull(
            LindenPaymentModalDefaults.validationMessage(
                validation = PaymentValidationResult.Valid(125),
                resolveString = { resId, _ -> "res:$resId" },
                locale = Locale.US,
            ),
        )
    }

    @Test
    fun validationMessageResolvesStringResourcesAndFormatsLindenByLocale() {
        assertNull(LindenPaymentModalDefaults.validationMessageRes(PaymentValidationResult.Valid(10)))
        assertNull(LindenPaymentModalDefaults.validationMessageRes(PaymentValidationResult.EmptyAmount))

        val errorCases = listOf(
            PaymentValidationResult.InvalidAmount to R.string.commerce_linden_payment_error_invalid_amount,
            PaymentValidationResult.InsufficientBalance(available = 500, requested = 1500) to R.string.commerce_linden_payment_error_insufficient_balance,
            PaymentValidationResult.BalanceUnavailable to R.string.commerce_linden_payment_error_balance_unavailable,
            PaymentValidationResult.SelfTransferNotAllowed to R.string.commerce_linden_payment_error_self_transfer,
            PaymentValidationResult.CustomAmountHidden to R.string.commerce_linden_payment_error_custom_amount_hidden,
            PaymentValidationResult.ObjectNotPayable to R.string.commerce_linden_payment_error_object_not_payable,
        )
        assertEquals(errorCases.size, errorCases.map { it.second }.toSet().size)
        for ((validation, expectedRes) in errorCases) {
            assertEquals(expectedRes, LindenPaymentModalDefaults.validationMessageRes(validation))
        }

        val insufficient = PaymentValidationResult.InsufficientBalance(available = 500, requested = 1500)
        val usFormatted = LindenPaymentModalDefaults.validationMessage(
            validation = insufficient,
            resolveString = { resId, args -> "$resId:${args.joinToString("|")}" },
            locale = Locale.US,
        )
        assertEquals("${R.string.commerce_linden_payment_error_insufficient_balance}:L$ 1,500|L$ 500", usFormatted)

        val deFormatted = LindenPaymentModalDefaults.validationMessage(
            validation = insufficient,
            resolveString = { resId, args -> "$resId:${args.joinToString("|")}" },
            locale = Locale.GERMANY,
        )
        assertEquals("${R.string.commerce_linden_payment_error_insufficient_balance}:L$ 1.500|L$ 500", deFormatted)

        var capturedArabicArgs: List<Any> = emptyList()
        LindenPaymentModalDefaults.validationMessage(
            validation = insufficient,
            resolveString = { _, args ->
                capturedArabicArgs = args.toList()
                args.joinToString("|")
            },
            locale = Locale.forLanguageTag("ar"),
        )
        assertEquals(2, capturedArabicArgs.size)
        for (arg in capturedArabicArgs) {
            val formatted = arg.toString()
            assertTrue("Arabic L$ amount must start with LRI", formatted.startsWith("\u2066"))
            assertTrue("Arabic L$ amount must end with PDI", formatted.endsWith("\u2069"))
            assertTrue("Arabic L$ amount must preserve L$", "L$" in formatted)
        }
    }

    @Test
    fun shouldOfferBuyLindenRequiresInsufficientBalanceAndValidatedUrl() {
        val validUrl = "https://secondlife.com/my/lindex/buy.php"
        val shortfall = PaymentValidationResult.InsufficientBalance(available = 50, requested = 250)

        assertTrue(LindenPaymentModalDefaults.shouldOfferBuyLinden(shortfall, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(shortfall, null))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(shortfall, ""))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(shortfall, "   "))

        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.Valid(50), validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.EmptyAmount, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.InvalidAmount, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.BalanceUnavailable, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.SelfTransferNotAllowed, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.CustomAmountHidden, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(PaymentValidationResult.ObjectNotPayable, validUrl))
        assertFalse(LindenPaymentModalDefaults.shouldOfferBuyLinden(null, validUrl))
    }

    @Test
    fun entryPointsTopBarPillAndThemeGuardrailsAreWiredAcrossAllSixShells() {
        val modalSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt").readText()
        assertTrue("Modal must use branded LinkpointLoadingState", modalSrc.contains("LinkpointLoadingState"))
        assertTrue("Modal must use theme-adaptive ThemedDialog", modalSrc.contains("ThemedDialog"))
        assertFalse("Modal must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(modalSrc))
        assertTrue("Modal must resolve validated Buy L$ URL", modalSrc.contains("BuyLandModalDefaults.validatedHttpsUrl("))
        assertTrue("Modal must check shouldOfferBuyLinden", modalSrc.contains("LindenPaymentModalDefaults.shouldOfferBuyLinden("))
        assertTrue("Modal must expose entry Buy L$ shortfall button", modalSrc.contains("payment_entry_buy_l_button"))
        assertTrue("Modal must expose confirm Buy L$ shortfall button", modalSrc.contains("payment_confirm_buy_l_button"))
        assertTrue("Modal must launch validated Buy L$ URL", modalSrc.contains("launchValidatedHttpsUrl("))

        val worldSheetSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldActionSheet.kt").readText()
        assertFalse("WorldActionSheet must not send unconfirmed single-tap payObject", worldSheetSrc.contains("session.payObject("))
        assertTrue("WorldActionSheet must open confirmed LindenPaymentModal", worldSheetSrc.contains("host.openPaymentModal("))

        val infoSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertTrue("ProfileDialog must offer Pay L$ action", infoSrc.contains("host.openPaymentModal(PaymentTarget.Resident("))

        val peopleSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt").readText()
        assertEquals(
            "Both FriendsScreen and RadarScreen must wire Pay L$ modal actions",
            2,
            Regex("""host\.openPaymentModal\(PaymentTarget\.Resident\(""").findAll(peopleSrc).count(),
        )

        val areaSearchSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt").readText()
        assertTrue("AreaSearchPanel must offer Pay L$ action", areaSearchSrc.contains("host.openPaymentModal("))

        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue("Top bar balance pill must be tappable", rootSrc.contains("topbar_balance_pill"))
        assertTrue("Root must mount BalanceAndPaymentsDialog", rootSrc.contains("BalanceAndPaymentsDialog("))
        assertTrue("Root must mount LindenPaymentModal", rootSrc.contains("LindenPaymentModal("))
        assertTrue(
            "HeaderActionIcons(ShellChromeState) must forward state.onOpenBalance",
            rootSrc.contains("onOpenBalance = state.onOpenBalance"),
        )
        val rootShellsSrc = rootSrc.substringAfter("private fun PolishedGlassShell(")
        assertEquals(
            "All 8 Root Layout Pack shells (9 header call sites including LcarsSplitFrameShell wide + compact branches) must render ShellHeaderRow or HeaderActionIcons(state)",
            9,
            Regex("""(ShellHeaderRow\(\s*state\s*=\s*state|HeaderActionIcons\(\s*state\s*\))""").findAll(rootShellsSrc).count(),
        )
    }

    @Test
    fun paymentModalUsesExplicitDismissalAndAdaptiveCommerceBreakpoints() {
        val props = CommerceConfirmationDialogDefaults.dialogProperties(canDismiss = true)
        assertFalse(props.dismissOnClickOutside)
        assertTrue(props.dismissOnBackPress)
        assertFalse(props.usePlatformDefaultWidth)
        assertFalse(props.decorFitsSystemWindows)
        assertEquals(440.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(700.dp))
        assertEquals(460.dp, CommerceConfirmationDialogDefaults.adaptiveMaxWidth(900.dp))

        // While biometric authentication is in flight the modal locks dismissal:
        // Back/Escape cannot dismiss, and outside taps never dismiss either way.
        val locked = CommerceConfirmationDialogDefaults.dialogProperties(canDismiss = false)
        assertFalse(locked.dismissOnClickOutside)
        assertFalse(locked.dismissOnBackPress)
    }

    @Test
    fun biometricAttemptGuardDropsSupersededAndPostDismissalCallbacks() {
        val guard = BiometricPaymentAttemptGuard()
        val first = guard.begin()
        assertTrue(guard.isCurrent(first))

        // A newer prompt supersedes the earlier attempt.
        val second = guard.begin()
        assertFalse(guard.isCurrent(first))
        assertTrue(guard.isCurrent(second))

        // Dismissal/disposal invalidates the in-flight attempt for good:
        // a late biometric success must never transmit.
        guard.invalidate()
        assertFalse(guard.isCurrent(second))
        assertFalse(guard.isCurrent(guard.begin()))
    }
}
