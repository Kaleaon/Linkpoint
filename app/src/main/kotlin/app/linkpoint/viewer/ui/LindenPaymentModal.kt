package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ObjectPayPrice
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PaymentSubmissionResult
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.core.model.PaymentValidator
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.LindenSpendGuardrailEvaluator
import app.linkpoint.viewer.security.BiometricAuthResult
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.security.GateDecision
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointFieldError
import java.util.Locale
import java.util.UUID

/** Target of an in-viewer L$ transfer opened via [ViewerHost.openPaymentModal]. */
sealed class PaymentTarget {
    abstract val targetId: UUID
    abstract val initialName: String
    abstract val isResident: Boolean

    data class Resident(
        val id: UUID,
        val name: String,
    ) : PaymentTarget() {
        override val targetId: UUID get() = id
        override val initialName: String get() = name
        override val isResident: Boolean get() = true
    }

    data class InWorldObject(
        val id: UUID,
        val name: String,
        val localId: Long? = null,
        val ownerId: UUID? = null,
    ) : PaymentTarget() {
        override val targetId: UUID get() = id
        override val initialName: String get() = name
        override val isResident: Boolean get() = false
    }

    data class AssetUploadFee(
        val assetName: String,
        val assetTypeLabel: String,
        val quotedFeeLinden: Int,
        val targetFolderName: String? = null,
        val onConfirmUpload: () -> Unit,
        val onCancelUpload: () -> Unit = {},
    ) : PaymentTarget() {
        override val targetId: UUID get() = ASSET_UPLOAD_TARGET_ID
        override val initialName: String get() = assetName
        override val isResident: Boolean get() = false
    }

    companion object {
        val ASSET_UPLOAD_TARGET_ID: UUID = UUID(0L, 0L)
    }
}

/** Explicit two-step flow so `MoneyTransferRequest` is never sent on a single tap. */
enum class PaymentModalStep {
    ENTRY,
    CONFIRM,
}

data class PaymentDraftEvaluation(
    val effectiveAmount: Int?,
    val usingCustomInput: Boolean,
    val validation: PaymentValidationResult,
)

/**
 * Pure presentation & guardrail rules for [LindenPaymentModal], mirroring Official Viewer
 * `llfloaterpay.cpp` / `llpayinfo.h` (`PAY_HIDE = -1`, `PAY_DEFAULT = -2`, `[1, 5, 10, 20]`).
 */
object LindenPaymentModalDefaults {
    fun visiblePresetAmounts(isResident: Boolean, payPrice: ObjectPayPrice?): List<Int> = if (isResident) {
        ObjectPayPrice.DEFAULT_BUTTONS
    } else {
        payPrice?.visiblePresetButtons ?: emptyList()
    }

    fun isCustomInputVisible(isResident: Boolean, payPrice: ObjectPayPrice?): Boolean = if (isResident) {
        true
    } else {
        payPrice?.allowCustomAmount == true
    }

    fun initialCustomInput(isResident: Boolean, payPrice: ObjectPayPrice?): String = if (isResident) {
        ""
    } else {
        payPrice?.suggestedCustomAmount?.toString().orEmpty()
    }

    fun sanitizeDigitsInput(raw: String, maxDigits: Int = 9): String = raw.filter(Char::isDigit).take(maxDigits)

    fun evaluateDraft(
        selectedPreset: Int?,
        customInput: String,
        currentBalance: Int?,
        isResident: Boolean,
        targetId: UUID,
        selfId: UUID?,
        payPrice: ObjectPayPrice?,
    ): PaymentDraftEvaluation {
        val trimmedCustom = customInput.trim()
        val usingCustom = selectedPreset == null || trimmedCustom.isNotEmpty()
        val parsedAmount = if (!usingCustom) {
            selectedPreset
        } else {
            PaymentValidator.parsePositiveAmount(trimmedCustom)
        }
        val rawEmpty = usingCustom && trimmedCustom.isEmpty()
        val validation = PaymentValidator.validate(
            amount = parsedAmount,
            rawInputEmpty = rawEmpty,
            currentBalance = currentBalance,
            isResident = isResident,
            targetId = targetId,
            selfId = selfId,
            payPrice = payPrice,
            usingCustomInput = usingCustom,
        )
        return PaymentDraftEvaluation(
            effectiveAmount = parsedAmount,
            usingCustomInput = usingCustom,
            validation = validation,
        )
    }

    fun evaluateAssetUploadFee(
        quotedFeeLinden: Int,
        currentBalance: Int?,
    ): PaymentValidationResult {
        if (quotedFeeLinden < 0) return PaymentValidationResult.InvalidAmount
        if (quotedFeeLinden == 0) return PaymentValidationResult.Valid(0)
        if (currentBalance == null) return PaymentValidationResult.BalanceUnavailable
        if (quotedFeeLinden > currentBalance) {
            return PaymentValidationResult.InsufficientBalance(
                available = currentBalance,
                requested = quotedFeeLinden,
            )
        }
        return PaymentValidationResult.Valid(quotedFeeLinden)
    }

    fun validationMessage(validation: PaymentValidationResult): String? = when (validation) {
        is PaymentValidationResult.Valid -> null

        PaymentValidationResult.EmptyAmount -> null

        PaymentValidationResult.InvalidAmount -> "Enter a whole-number amount of at least L$ 1."

        PaymentValidationResult.BalanceUnavailable -> "Waiting for your L$ balance from the grid. Tap Refresh to retry."

        is PaymentValidationResult.InsufficientBalance ->
            "Insufficient balance: L$ ${validation.requested} exceeds your available L$ ${validation.available}."

        PaymentValidationResult.SelfTransferNotAllowed -> "You cannot send L$ to yourself."

        PaymentValidationResult.CustomAmountHidden -> "This vendor only accepts its preset L$ buttons."

        PaymentValidationResult.ObjectNotPayable -> "This object has disabled all L$ payment options."
    }

    fun canAdvanceToConfirmation(step: PaymentModalStep, validation: PaymentValidationResult): Boolean = step == PaymentModalStep.ENTRY && validation is PaymentValidationResult.Valid

    fun canTransmitMoneyTransfer(
        step: PaymentModalStep,
        validation: PaymentValidationResult,
        guardrailBlocked: Boolean = false,
        requiresGuardrailAck: Boolean = false,
        guardrailAcknowledged: Boolean = false,
    ): Boolean = step == PaymentModalStep.CONFIRM &&
        validation is PaymentValidationResult.Valid &&
        !guardrailBlocked &&
        (!requiresGuardrailAck || guardrailAcknowledged)

    fun shouldOfferBuyLinden(
        validation: PaymentValidationResult?,
        buyCurrencyUrl: String?,
    ): Boolean = !buyCurrencyUrl.isNullOrBlank() && validation is PaymentValidationResult.InsufficientBalance
}

/**
 * Confirmed L$ payment modal for both residents (`TRANS_GIFT = 5001`) and scripted in-world
 * vendors (`TRANS_PAY_OBJECT = 5008`). Enforces `PayPriceReply` button/custom visibility,
 * positive integer & balance validation, and a mandatory confirmation review showing recipient
 * name, object owner name, and exact L$ amount before transmitting `MoneyTransferRequest`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LindenPaymentModal(
    host: ViewerHost,
    target: PaymentTarget,
    onDismiss: () -> Unit,
) {
    val session = host.session
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current

    val balance by session.balance.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val objectOwners by session.objectOwners.collectAsState()
    val groupOwnedObjects by session.groupOwnedObjects.collectAsState()
    val groups by session.groups.collectAsState()
    val customGrids by host.customGrids.collectAsState()
    val biometricPaymentEnabled by host.biometricPaymentConfirmEnabled.collectAsState()
    val biometricPaymentThreshold by host.biometricPaymentThresholdLinden.collectAsState()
    val ledgerNotices by host.lindenLedger.ledgerEntries.collectAsState()
    val spendGuardrails by host.lindenLedger.spendGuardrails.collectAsState()

    val activeGrid = remember(host.prefs.gridKey, customGrids) {
        Grid.byKey(host.prefs.gridKey, customGrids)
    }
    val buyCurrencyUrl = remember(activeGrid.buyCurrencyUrl) {
        BuyLandModalDefaults.validatedHttpsUrl(activeGrid.buyCurrencyUrl)
    }

    var step by remember(target) {
        mutableStateOf(
            if (target is PaymentTarget.AssetUploadFee) PaymentModalStep.CONFIRM else PaymentModalStep.ENTRY,
        )
    }
    var payPrice by remember(target) { mutableStateOf<ObjectPayPrice?>(null) }
    var loadingPayPrice by remember(target) { mutableStateOf(target is PaymentTarget.InWorldObject) }
    var payPriceLoadFailed by remember(target) { mutableStateOf(false) }
    var retryToken by remember(target) { mutableIntStateOf(0) }
    var uploadConfirmed by remember(target) { mutableStateOf(false) }

    var selectedPreset by remember(target) { mutableStateOf<Int?>(null) }
    var customInput by remember(target) { mutableStateOf("") }
    var paymentNote by remember(target) { mutableStateOf("") }
    var submitError by remember(target) { mutableStateOf<String?>(null) }
    var submitRejectedReason by remember(target) { mutableStateOf<PaymentValidationResult?>(null) }
    var authenticatingBiometric by remember(target) { mutableStateOf(false) }
    var guardrailAcknowledged by remember(target) { mutableStateOf(false) }

    LaunchedEffect(balance) {
        submitRejectedReason = null
    }

    val handleDismiss: () -> Unit = {
        if (!uploadConfirmed && target is PaymentTarget.AssetUploadFee) {
            target.onCancelUpload()
        }
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose {
            host.worldInput.textInputFocused = false
        }
    }

    LaunchedEffect(target, retryToken) {
        if (session.balance.value == null) {
            session.refreshBalance()
        }
        when (target) {
            is PaymentTarget.Resident -> {
                session.ensureNamesRequested(listOf(target.id))
                loadingPayPrice = false
                payPriceLoadFailed = false
            }

            is PaymentTarget.InWorldObject -> {
                loadingPayPrice = true
                payPriceLoadFailed = false
                val reply = runCatching {
                    session.requestObjectPayPrice(target.id, target.ownerId)
                }.getOrNull()
                payPrice = reply
                loadingPayPrice = false
                if (reply != null) {
                    customInput = LindenPaymentModalDefaults.initialCustomInput(false, reply)
                    selectedPreset = null
                } else {
                    payPriceLoadFailed = true
                }
            }

            is PaymentTarget.AssetUploadFee -> {
                loadingPayPrice = false
                payPriceLoadFailed = false
            }
        }
    }

    val recipientName = remember(target, knownNames) {
        if (target is PaymentTarget.AssetUploadFee) {
            target.assetName.ifBlank { "—" }
        } else {
            knownNames[target.targetId]?.takeIf { it.isNotBlank() }
                ?: target.initialName.ifBlank { "—" }
        }
    }

    val ownerDisplayName = remember(target, knownNames, objectOwners, groupOwnedObjects, groups) {
        if (target is PaymentTarget.InWorldObject) {
            session.knownObjectOwnerName(target.id, target.ownerId) ?: "—"
        } else {
            null
        }
    }

    val evaluation = remember(selectedPreset, customInput, balance, target, payPrice) {
        when (target) {
            is PaymentTarget.AssetUploadFee -> {
                val validation = LindenPaymentModalDefaults.evaluateAssetUploadFee(
                    quotedFeeLinden = target.quotedFeeLinden,
                    currentBalance = balance,
                )
                PaymentDraftEvaluation(
                    effectiveAmount = target.quotedFeeLinden,
                    usingCustomInput = false,
                    validation = validation,
                )
            }

            else -> LindenPaymentModalDefaults.evaluateDraft(
                selectedPreset = selectedPreset,
                customInput = customInput,
                currentBalance = balance,
                isResident = target.isResident,
                targetId = target.targetId,
                selfId = session.selfId,
                payPrice = payPrice,
            )
        }
    }

    val presets = remember(target.isResident, payPrice) {
        LindenPaymentModalDefaults.visiblePresetAmounts(target.isResident, payPrice)
    }
    val customVisible = remember(target.isResident, payPrice) {
        LindenPaymentModalDefaults.isCustomInputVisible(target.isResident, payPrice)
    }
    val validationText = LindenPaymentModalDefaults.validationMessage(evaluation.validation)
    val guardrailEvaluation = remember(
        evaluation.effectiveAmount,
        target,
        recipientName,
        ledgerNotices,
        spendGuardrails,
    ) {
        LindenSpendGuardrailEvaluator.evaluate(
            amount = evaluation.effectiveAmount ?: 0,
            targetId = target.targetId,
            targetName = recipientName,
            ledger = ledgerNotices,
            config = spendGuardrails,
            checkDuplicate = target !is PaymentTarget.AssetUploadFee,
        )
    }
    LaunchedEffect(evaluation.effectiveAmount, target, step) {
        guardrailAcknowledged = false
    }

    ThemedDialog(
        title = when {
            target is PaymentTarget.AssetUploadFee -> stringResource(R.string.commerce_linden_payment_modal_confirm_upload_fee)
            step == PaymentModalStep.CONFIRM -> "Confirm L$ Payment"
            else -> "Pay L$"
        },
        subtitle = when (target) {
            is PaymentTarget.AssetUploadFee -> "${target.assetTypeLabel} Upload"
            is PaymentTarget.Resident -> "Resident Transfer"
            is PaymentTarget.InWorldObject -> "In-World Object Payment"
        },
        onDismissRequest = handleDismiss,
        accentColor = if (target.isResident) cs.secondary else cs.primary,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
        modifier = Modifier.testTag("linden_payment_modal"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Recipient, Object Owner, and Live Session Balance Card
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (target) {
                                    is PaymentTarget.AssetUploadFee -> stringResource(R.string.commerce_linden_payment_modal_asset)
                                    is PaymentTarget.Resident -> stringResource(R.string.commerce_linden_payment_modal_recipient)
                                    is PaymentTarget.InWorldObject -> stringResource(R.string.commerce_linden_payment_modal_object)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = recipientName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("payment_recipient_name"),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = stringResource(R.string.commerce_linden_payment_modal_your_balance),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                                Text(
                                    text = balance?.let { "L$ $it" } ?: "L$ —",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = cs.primary,
                                    modifier = Modifier.testTag("payment_current_balance"),
                                )
                            }
                            ThemedIconButton(
                                onClick = { session.refreshBalance() },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("payment_modal_refresh_balance"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Refresh L$ balance",
                                    tint = cs.primary,
                                )
                            }
                        }
                    }

                    if (target is PaymentTarget.InWorldObject) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.commerce_linden_payment_modal_owner),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = ownerDisplayName ?: "—",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.testTag("payment_owner_name"),
                            )
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                    Text(
                        text = if (spendGuardrails.dailyCapLinden > 0) {
                            stringResource(
                                R.string.commerce_spend_today_with_cap,
                                guardrailEvaluation.todayOutflowLinden,
                                spendGuardrails.dailyCapLinden,
                            )
                        } else {
                            stringResource(
                                R.string.commerce_spend_today_summary,
                                guardrailEvaluation.todayOutflowLinden,
                            )
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (guardrailEvaluation.exceedsDailyCap) cs.error else cs.onSurfaceVariant,
                        modifier = Modifier.testTag("payment_daily_spend_summary"),
                    )
                }
            }

            when {
                target is PaymentTarget.InWorldObject && loadingPayPrice -> {
                    LinkpointLoadingState(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("payment_pay_price_loading"),
                        layout = LinkpointLoadingLayout.Block,
                        label = stringResource(R.string.loading_pay_price),
                    )
                }

                target is PaymentTarget.InWorldObject && payPriceLoadFailed && payPrice == null -> {
                    Text(
                        text = stringResource(R.string.pay_price_load_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedButton(
                            onClick = handleDismiss,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            variant = ThemedButtonVariant.TEXT,
                        ) { Text(stringResource(R.string.commerce_inventory_shopping_too_close)) }
                        Spacer(Modifier.width(8.dp))
                        ThemedButton(
                            onClick = { retryToken++ },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("payment_retry_pay_price"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) { Text(stringResource(R.string.action_retry)) }
                    }
                }

                target is PaymentTarget.InWorldObject && payPrice?.isPayable == false -> {
                    Text(
                        text = stringResource(R.string.commerce_linden_payment_modal_this_object_has_hidden_all),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("payment_not_payable_message"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        ThemedButton(
                            onClick = handleDismiss,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            variant = ThemedButtonVariant.TEXT,
                        ) { Text(stringResource(R.string.commerce_inventory_shopping_too_close)) }
                    }
                }

                step == PaymentModalStep.ENTRY -> {
                    if (presets.isNotEmpty()) {
                        ThemedSectionTitle(if (target.isResident) "Quick Amounts" else "Vendor Amounts")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                        ) {
                            for (amt in presets) {
                                val isSelected = selectedPreset == amt && customInput.isEmpty()
                                ThemedHudChip(
                                    label = "L$ $amt",
                                    icon = Icons.Filled.AttachMoney,
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        selectedPreset = amt
                                        customInput = ""
                                        submitError = null
                                        submitRejectedReason = null
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("payment_preset_$amt"),
                                )
                            }
                        }
                    }

                    val customAmountError = if (customVisible && customInput.isNotEmpty() && evaluation.validation !is PaymentValidationResult.Valid) {
                        validationText
                    } else {
                        null
                    }
                    if (customVisible) {
                        ThemedTextField(
                            value = customInput,
                            onValueChange = { raw ->
                                customInput = LindenPaymentModalDefaults.sanitizeDigitsInput(raw)
                                if (customInput.isNotEmpty()) selectedPreset = null
                                submitError = null
                                submitRejectedReason = null
                            },
                            label = { Text(stringResource(R.string.commerce_linden_payment_modal_custom_l_amount)) },
                            placeholder = { Text(stringResource(R.string.commerce_linden_payment_modal_enter_positive_l_integer)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = customAmountError != null,
                            supportingText = customAmountError?.let { err ->
                                {
                                    Text(
                                        text = err,
                                        modifier = Modifier
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                            .testTag("payment_validation_error"),
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { host.worldInput.textInputFocused = it.isFocused }
                                .linkpointFieldError(customAmountError)
                                .testTag("payment_custom_amount_input"),
                        )
                    }

                    if (target.isResident) {
                        ThemedTextField(
                            value = paymentNote,
                            onValueChange = {
                                paymentNote = it.take(PaymentValidator.MAX_DESCRIPTION_BYTES)
                            },
                            label = { Text(stringResource(R.string.commerce_linden_payment_modal_payment_note_optional)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { host.worldInput.textInputFocused = it.isFocused }
                                .testTag("payment_description_input"),
                        )
                    }

                    val inlineIssue = submitError ?: validationText?.takeIf { customAmountError == null }
                    if (inlineIssue != null) {
                        Text(
                            text = inlineIssue,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("payment_validation_error"),
                        )
                    }
                    if (
                        LindenPaymentModalDefaults.shouldOfferBuyLinden(
                            validation = evaluation.validation,
                            buyCurrencyUrl = buyCurrencyUrl,
                        ) && buyCurrencyUrl != null
                    ) {
                        ThemedButton(
                            onClick = { launchValidatedHttpsUrl(context, buyCurrencyUrl) },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("payment_entry_buy_l_button"),
                        ) {
                            Text(stringResource(R.string.commerce_linden_payment_modal_buy_l))
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    val canReview = LindenPaymentModalDefaults.canAdvanceToConfirmation(step, evaluation.validation)
                    val validAmt = (evaluation.validation as? PaymentValidationResult.Valid)?.amount
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("payment_cancel_button"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Text(stringResource(R.string.commerce_grid_search_cancel))
                        }
                        Spacer(Modifier.width(8.dp))
                        ThemedButton(
                            enabled = canReview,
                            onClick = {
                                submitError = null
                                submitRejectedReason = null
                                step = PaymentModalStep.CONFIRM
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("payment_review_button"),
                        ) {
                            Text(if (validAmt != null) "Review L$ $validAmt" else "Review Payment")
                        }
                    }
                }

                step == PaymentModalStep.CONFIRM -> {
                    val confirmedAmount = evaluation.effectiveAmount ?: 0
                    val cleanNote = PaymentValidator.sanitizeDescription(paymentNote)
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.primaryContainer.copy(alpha = 0.4f),
                        border = BorderStroke(1.dp, cs.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("payment_confirmation_summary"),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (target is PaymentTarget.AssetUploadFee) {
                                    stringResource(R.string.commerce_linden_payment_modal_please_confirm_upload_fee)
                                } else {
                                    stringResource(R.string.commerce_linden_payment_modal_please_confirm_exact_payment_details)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.primary,
                                fontWeight = FontWeight.Bold,
                            )
                            when (target) {
                                is PaymentTarget.AssetUploadFee -> {
                                    ConfirmationDetailRow(
                                        label = stringResource(R.string.commerce_linden_payment_modal_asset),
                                        value = recipientName,
                                    )
                                    ConfirmationDetailRow(
                                        label = stringResource(R.string.commerce_linden_payment_modal_asset_type),
                                        value = target.assetTypeLabel,
                                    )
                                    target.targetFolderName?.takeIf { it.isNotBlank() }?.let { folder ->
                                        ConfirmationDetailRow(
                                            label = stringResource(R.string.commerce_linden_payment_modal_target_folder),
                                            value = folder,
                                        )
                                    }
                                    ConfirmationDetailRow(
                                        label = stringResource(R.string.commerce_linden_payment_modal_upload_fee),
                                        value = "L$ $confirmedAmount",
                                        emphasize = true,
                                    )
                                    ConfirmationDetailRow(
                                        label = stringResource(R.string.commerce_linden_payment_modal_balance_after),
                                        value = balance?.let { "L$ ${it - confirmedAmount}" } ?: "L$ —",
                                    )
                                }

                                else -> {
                                    ConfirmationDetailRow(
                                        label = if (target.isResident) {
                                            stringResource(R.string.commerce_linden_payment_modal_recipient)
                                        } else {
                                            stringResource(R.string.commerce_linden_payment_modal_object)
                                        },
                                        value = recipientName,
                                    )
                                    if (target is PaymentTarget.InWorldObject) {
                                        ConfirmationDetailRow(
                                            label = stringResource(R.string.commerce_linden_payment_modal_owner),
                                            value = ownerDisplayName ?: "—",
                                        )
                                    }
                                    ConfirmationDetailRow(
                                        label = "Exact Amount",
                                        value = "L$ $confirmedAmount",
                                        emphasize = true,
                                    )
                                    ConfirmationDetailRow(
                                        label = stringResource(R.string.commerce_linden_payment_modal_balance_after),
                                        value = balance?.let { "L$ ${it - confirmedAmount}" } ?: "L$ —",
                                    )
                                    if (target.isResident && cleanNote.isNotEmpty()) {
                                        ConfirmationDetailRow(
                                            label = "Note",
                                            value = cleanNote,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val confirmIssue = submitError ?: validationText
                    if (guardrailEvaluation.hasAnyAlert) {
                        SpendGuardrailBanner(
                            evaluation = guardrailEvaluation,
                            paymentAmount = confirmedAmount,
                            acknowledged = guardrailAcknowledged,
                            onAcknowledgedChange = { guardrailAcknowledged = it },
                            bannerTestTag = "payment_guardrail_banner",
                            ackToggleTestTag = "payment_guardrail_ack_toggle",
                        )
                    }
                    val paymentGateDecision = remember(
                        biometricPaymentEnabled,
                        confirmedAmount,
                        biometricPaymentThreshold,
                        target,
                    ) {
                        if (target is PaymentTarget.AssetUploadFee) {
                            GateDecision.AllowDirectly
                        } else {
                            BiometricGatePolicy.evaluatePaymentGate(
                                enabled = biometricPaymentEnabled,
                                amountLinden = confirmedAmount,
                                thresholdLinden = biometricPaymentThreshold,
                                capability = BiometricGate.capability(context),
                            )
                        }
                    }
                    if (paymentGateDecision is GateDecision.RequirePrompt) {
                        Text(
                            text = stringResource(
                                R.string.commerce_linden_payment_biometric_required_notice,
                                confirmedAmount,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("payment_biometric_required_notice"),
                        )
                    }
                    if (confirmIssue != null) {
                        Text(
                            text = confirmIssue,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("payment_confirm_error"),
                        )
                    }
                    val offerConfirmBuyLinden =
                        LindenPaymentModalDefaults.shouldOfferBuyLinden(
                            validation = evaluation.validation,
                            buyCurrencyUrl = buyCurrencyUrl,
                        ) || LindenPaymentModalDefaults.shouldOfferBuyLinden(
                            validation = submitRejectedReason,
                            buyCurrencyUrl = buyCurrencyUrl,
                        )
                    if (offerConfirmBuyLinden && buyCurrencyUrl != null) {
                        ThemedButton(
                            onClick = { launchValidatedHttpsUrl(context, buyCurrencyUrl) },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("payment_confirm_buy_l_button"),
                        ) {
                            Text(stringResource(R.string.commerce_linden_payment_modal_buy_l))
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    val canConfirmSend =
                        LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                            step = step,
                            validation = evaluation.validation,
                            guardrailBlocked = guardrailEvaluation.isHardBlocked,
                            requiresGuardrailAck = guardrailEvaluation.requiresExplicitConfirmation,
                            guardrailAcknowledged = guardrailAcknowledged,
                        ) && !authenticatingBiometric
                    val biometricPromptTitle = stringResource(
                        R.string.commerce_linden_payment_biometric_title,
                        confirmedAmount,
                    )
                    val biometricPromptSubtitle = stringResource(
                        R.string.commerce_linden_payment_biometric_subtitle,
                        confirmedAmount,
                        recipientName,
                    )
                    val biometricCancelledMsg = stringResource(
                        R.string.commerce_linden_payment_biometric_cancelled,
                    )
                    val transmitConfirmedPayment: () -> Unit = {
                        val result = session.submitConfirmedPayment(
                            targetId = target.targetId,
                            targetName = recipientName,
                            amount = confirmedAmount,
                            isResident = target.isResident,
                            ownerName = ownerDisplayName?.takeIf { it != "—" },
                            description = cleanNote,
                            usingCustomInput = evaluation.usingCustomInput,
                        )
                        when (result) {
                            is PaymentSubmissionResult.Sent -> {
                                submitRejectedReason = null
                                onDismiss()
                            }

                            is PaymentSubmissionResult.Rejected -> {
                                submitRejectedReason = result.reason
                                submitError = LindenPaymentModalDefaults.validationMessage(result.reason)
                                    ?: "Payment rejected locally."
                            }

                            PaymentSubmissionResult.Disconnected -> {
                                submitRejectedReason = null
                                submitError = "Disconnected from simulator. Payment was not sent."
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (target is PaymentTarget.AssetUploadFee) {
                            ThemedButton(
                                onClick = handleDismiss,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("payment_cancel_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.commerce_grid_search_cancel))
                            }
                        } else {
                            ThemedButton(
                                onClick = {
                                    submitError = null
                                    submitRejectedReason = null
                                    step = PaymentModalStep.ENTRY
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("payment_back_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.commerce_linden_payment_modal_back))
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        ThemedButton(
                            enabled = canConfirmSend,
                            onClick = {
                                if (target is PaymentTarget.AssetUploadFee) {
                                    uploadConfirmed = true
                                    onDismiss()
                                    target.onConfirmUpload()
                                } else {
                                    val gateDecision = BiometricGatePolicy.evaluatePaymentGate(
                                        enabled = biometricPaymentEnabled,
                                        amountLinden = confirmedAmount,
                                        thresholdLinden = biometricPaymentThreshold,
                                        capability = BiometricGate.capability(context),
                                    )
                                    when (gateDecision) {
                                        GateDecision.AllowDirectly,
                                        is GateDecision.FallbackUnavailable,
                                        -> transmitConfirmedPayment()

                                        GateDecision.RequirePrompt -> {
                                            submitError = null
                                            submitRejectedReason = null
                                            authenticatingBiometric = true
                                            BiometricGate.authenticate(
                                                context = context,
                                                title = biometricPromptTitle,
                                                subtitle = biometricPromptSubtitle,
                                            ) { authResult ->
                                                authenticatingBiometric = false
                                                when (authResult) {
                                                    BiometricAuthResult.Succeeded,
                                                    is BiometricAuthResult.NotAvailable,
                                                    -> transmitConfirmedPayment()

                                                    BiometricAuthResult.Cancelled -> {
                                                        submitError = biometricCancelledMsg
                                                    }

                                                    is BiometricAuthResult.Failed -> {
                                                        submitError = context.getString(
                                                            R.string.commerce_linden_payment_biometric_failed,
                                                            authResult.message,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("payment_confirm_send_button"),
                        ) {
                            Text(
                                if (target is PaymentTarget.AssetUploadFee) {
                                    stringResource(R.string.commerce_linden_payment_modal_confirm_upload_l, confirmedAmount)
                                } else {
                                    stringResource(R.string.commerce_linden_payment_modal_confirm_pay_l, confirmedAmount)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmationDetailRow(
    label: String,
    value: String,
    emphasize: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = if (emphasize) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            fontWeight = if (emphasize) FontWeight.Bold else FontWeight.Medium,
            color = if (emphasize) cs.primary else cs.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Session L$ balance & recent payment notices sheet opened by tapping the top-bar `L$` pill in
 * any of the 6 Layout Packs (`MoneyBalanceRequest` Low 313 + session `PaymentNotice` log).
 */
@Composable
fun BalanceAndPaymentsDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val balance by session.balance.collectAsState()
    val notices by session.paymentNotices.collectAsState()
    val customGrids by host.customGrids.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    val activeGrid = remember(host.prefs.gridKey, customGrids) {
        app.linkpoint.core.login.Grid.byKey(host.prefs.gridKey, customGrids)
    }
    val buyCurrencyUrl = remember(activeGrid.buyCurrencyUrl) {
        BuyLandModalDefaults.validatedHttpsUrl(activeGrid.buyCurrencyUrl)
    }
    val transactionHistoryUrl = remember(activeGrid.transactionHistoryUrl) {
        BuyLandModalDefaults.validatedHttpsUrl(activeGrid.transactionHistoryUrl)
    }

    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == app.linkpoint.core.model.ConnectionState.CONNECTED

    LaunchedEffect(isConnected) {
        if (isConnected) {
            val _ = runConnectedSessionAction(session) {
                session.refreshBalance()
            }
        }
    }

    ThemedDialog(
        title = "L$ Balance & Payments",
        subtitle = "Live Region Balance & Session Transfers",
        onDismissRequest = onDismiss,
        accentColor = cs.primary,
        scrollableBody = false,
        modifier = Modifier.testTag("balance_and_payments_dialog"),
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.commerce_linden_payment_modal_current_balance),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = balance?.let { "L$ $it" } ?: "L$ —",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = cs.primary,
                        modifier = Modifier.testTag("balance_dialog_amount"),
                    )
                }
                ThemedButton(
                    enabled = isConnected,
                    onClick = {
                        val _ = runConnectedSessionAction(session) {
                            session.refreshBalance()
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("balance_dialog_refresh_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.commerce_linden_payment_modal_refresh))
                }
            }
        }

        if (buyCurrencyUrl != null || transactionHistoryUrl != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (buyCurrencyUrl != null) {
                    ThemedButton(
                        onClick = { launchValidatedHttpsUrl(context, buyCurrencyUrl) },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("balance_dialog_buy_l_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.commerce_linden_payment_modal_buy_l),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (transactionHistoryUrl != null) {
                    ThemedButton(
                        onClick = { launchValidatedHttpsUrl(context, transactionHistoryUrl) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("balance_dialog_history_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.commerce_linden_payment_modal_transaction_history),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        ThemedSectionTitle("Session Payment Notices (${notices.size})")

        if (notices.isEmpty()) {
            Text(
                text = stringResource(R.string.payment_notices_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .testTag("balance_dialog_empty_notices"),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .testTag("balance_dialog_notices_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(notices, key = { it.id }) { notice ->
                    PaymentNoticeRow(notice = notice, okColor = lp.ok, errColor = cs.error, infoColor = lp.info)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.commerce_inventory_shopping_too_close))
            }
        }
    }
}

@Composable
internal fun PaymentNoticeRow(
    notice: PaymentNotice,
    okColor: androidx.compose.ui.graphics.Color,
    errColor: androidx.compose.ui.graphics.Color,
    infoColor: androidx.compose.ui.graphics.Color,
) {
    val cs = MaterialTheme.colorScheme
    val currentLocale = Locale.getDefault()
    val timeText = remember(notice.timestampMs, currentLocale) {
        LocaleFormatters.formatLocalizedTime(notice.timestampMs, locale = currentLocale)
    }
    val statusColor = when (notice.status) {
        PaymentStatus.CONFIRMED, PaymentStatus.RECEIVED -> okColor
        PaymentStatus.FAILED -> errColor
        PaymentStatus.SENT -> infoColor
    }
    val statusLabel = when (notice.status) {
        PaymentStatus.SENT -> "Sent"
        PaymentStatus.CONFIRMED -> "Confirmed"
        PaymentStatus.RECEIVED -> "Received"
        PaymentStatus.FAILED -> "Failed"
    }
    val signedAmount = when (notice.direction) {
        PaymentDirection.OUTGOING -> "-L$ ${notice.amount}"
        PaymentDirection.INCOMING -> "+L$ ${notice.amount}"
        PaymentDirection.SYSTEM -> if (notice.amount > 0) "L$ ${notice.amount}" else "L$ —"
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = notice.targetName.ifBlank { "—" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = signedAmount,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (notice.status == PaymentStatus.FAILED) errColor else cs.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (notice.status == PaymentStatus.FAILED) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = buildString {
                            append(statusLabel)
                            if (!notice.isResident && !notice.ownerName.isNullOrBlank()) {
                                append(" · Owner: ${notice.ownerName}")
                            }
                            notice.balanceAfter?.let { append(" · Bal: L$ $it") }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            val detail = notice.description.ifBlank { notice.simulatorMessage }
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
