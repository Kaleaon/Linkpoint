package app.linkpoint.viewer.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.EstateCovenantInfo
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelPurchaseSubmissionResult
import app.linkpoint.core.model.ParcelPurchaseValidationResult
import app.linkpoint.core.model.ParcelPurchaseValidator
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.CommerceConfirmationDialogDefaults
import app.linkpoint.viewer.ui.components.CommerceLedgerBreakdownCard
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCommerceConfirmationDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedDropdownSelector
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.audioToggleable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID

/** Pure, host-JVM-testable state helpers for [BuyLandModal] and parcel commerce flows. */
object BuyLandModalDefaults {
    const val COVENANT_REPLY_TIMEOUT_MS = 8_000L

    private val ZERO_UUID = UUID(0L, 0L)

    /** Filter [groups] to only those where the resident holds `GP_LAND_DEED` powers. */
    fun eligibleLandGroups(groups: List<GroupInfo>): List<GroupInfo> = groups.filter { it.id != ZERO_UUID && it.canBuyLandForGroup }

    /** Return a validated `https://` URL string, or null when empty or non-HTTPS. */
    fun validatedHttpsUrl(rawUrl: String): String? = LoginClient.sanitizeOptionalHttpsUrl(rawUrl).takeIf { it.isNotEmpty() }

    /** Format an integer L$ amount or parcel area with locale grouping separators (e.g., `12,500`). */
    fun formatWholeNumber(
        value: Int,
        locale: Locale = Locale.getDefault(),
    ): String = LocaleFormatters.formatInteger(value, locale)

    /** Format parcel pass hours cleanly (e.g., `1h`, `1.5h`, `24h`). */
    fun formatPassDuration(
        passHours: Float,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (passHours <= 0f) return "—"
        return if (passHours % 1f == 0f) {
            "${passHours.toInt()}h"
        } else {
            LocaleFormatters.formatDecimal(passHours, decimals = 1, template = "%sh", locale = locale)
        }
    }

    /** Localized reason when a purchase validation fails, or `null` when [reason] is [ParcelPurchaseValidationResult.Valid]. */
    fun validationSummary(
        reason: ParcelPurchaseValidationResult,
        locale: Locale = Locale.getDefault(),
    ): UiText? = when (reason) {
        is ParcelPurchaseValidationResult.Valid -> null

        ParcelPurchaseValidationResult.NoParcelSelected ->
            UiText.StringResource(R.string.commerce_buy_land_validation_no_parcel)

        ParcelPurchaseValidationResult.NotForSale ->
            UiText.StringResource(R.string.commerce_buy_land_validation_not_for_sale)

        ParcelPurchaseValidationResult.InvalidPrice ->
            UiText.StringResource(R.string.commerce_buy_land_validation_invalid_price)

        is ParcelPurchaseValidationResult.RestrictedToAnotherBuyer ->
            UiText.StringResource(R.string.commerce_buy_land_validation_restricted_buyer)

        ParcelPurchaseValidationResult.BalanceUnavailable ->
            UiText.StringResource(R.string.commerce_buy_land_validation_balance_unavailable)

        is ParcelPurchaseValidationResult.InsufficientBalance ->
            UiText.StringResource(
                R.string.commerce_buy_land_validation_insufficient_balance,
                LocaleFormatters.formatLinden(reason.shortfall, locale = locale),
            )

        ParcelPurchaseValidationResult.CovenantNotLoaded ->
            UiText.StringResource(R.string.commerce_buy_land_validation_covenant_not_loaded)

        ParcelPurchaseValidationResult.CovenantNotAccepted ->
            UiText.StringResource(R.string.commerce_buy_land_validation_covenant_not_accepted)

        ParcelPurchaseValidationResult.NoEligibleGroupSelected ->
            UiText.StringResource(R.string.commerce_buy_land_validation_no_eligible_group)

        is ParcelPurchaseValidationResult.MissingGroupLandDeedPower ->
            UiText.StringResource(
                R.string.commerce_buy_land_validation_missing_group_power,
                reason.groupName,
            )

        ParcelPurchaseValidationResult.PassNotEnabled ->
            UiText.StringResource(R.string.commerce_buy_land_validation_pass_not_enabled)
    }

    /** Localized [validationSummary] for production UI. */
    fun validationSummary(
        context: Context,
        reason: ParcelPurchaseValidationResult,
        locale: Locale = Locale.getDefault(),
    ): String = validationSummary(reason, locale)?.asString(context).orEmpty()
}

/** Open a validated `https://` URL in the system browser; returns false if rejected or unable to launch. */
internal fun launchValidatedHttpsUrl(context: Context, rawUrl: String): Boolean {
    val safeUrl = BuyLandModalDefaults.validatedHttpsUrl(rawUrl) ?: return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, safeUrl.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

/** Load state for an estate covenant notecard shared by [BuyLandModal] and [EstateToolsSection]. */
sealed class CovenantLoadState {
    data object Loading : CovenantLoadState()
    data object NoCovenant : CovenantLoadState()
    data class Loaded(val text: String) : CovenantLoadState()
    data class Failed(val message: String) : CovenantLoadState()
}

/**
 * Shared estate covenant notecard loader used by both [BuyLandModal] and [EstateToolsSection].
 * Requests [ViewerSession.requestEstateCovenant] when [covenant] is null (with timeout fallback),
 * short-circuits to [CovenantLoadState.NoCovenant] when the estate has no covenant UUID, and
 * fetches readable text via [ViewerSession.fetchNotecardTextByAssetId] otherwise.
 */
@Composable
fun rememberEstateCovenantState(
    session: ViewerSession,
    covenant: EstateCovenantInfo?,
    retryNonce: Int,
    enabled: Boolean = true,
    onCovenantIdChanged: (() -> Unit)? = null,
): CovenantLoadState {
    val context = LocalContext.current
    var state by remember { mutableStateOf<CovenantLoadState>(CovenantLoadState.Loading) }
    val covenantId = covenant?.covenantId

    LaunchedEffect(covenantId, retryNonce, enabled) {
        onCovenantIdChanged?.invoke()
        if (!enabled) {
            if (covenantId == null) {
                state = CovenantLoadState.Failed(
                    context.getString(R.string.shell_reconnecting_action_unavailable),
                )
            }
            return@LaunchedEffect
        }
        val cid = covenantId
        if (cid == null) {
            state = CovenantLoadState.Loading
            try {
                session.requestEstateCovenant()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = CovenantLoadState.Failed(
                    e.toUserFacingError(
                        context = context,
                        fallbackResId = R.string.commerce_buy_land_covenant_request_failed,
                    ),
                )
                return@LaunchedEffect
            }
            delay(BuyLandModalDefaults.COVENANT_REPLY_TIMEOUT_MS)
            state = CovenantLoadState.Failed(
                context.getString(R.string.commerce_buy_land_covenant_timeout),
            )
            return@LaunchedEffect
        }
        if (!ParcelPurchaseValidator.requiresCovenantAcceptance(cid)) {
            state = CovenantLoadState.NoCovenant
            return@LaunchedEffect
        }
        state = CovenantLoadState.Loading
        state = try {
            val text = session.fetchNotecardTextByAssetId(cid)
            CovenantLoadState.Loaded(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CovenantLoadState.Failed(
                e.toUserFacingError(
                    context = context,
                    fallbackResId = R.string.commerce_buy_land_covenant_request_failed,
                ),
            )
        }
    }
    return state
}

/**
 * Shared estate covenant renderer displaying loading, empty-covenant, retryable error, or
 * scrollable covenant text states.
 */
@Composable
fun EstateCovenantViewer(
    state: CovenantLoadState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryEnabled: Boolean = true,
    loadingTestTag: String = "estate_covenant_loading",
    noneTestTag: String = "estate_covenant_none",
    errorTestTag: String = "estate_covenant_error",
    textBoxTestTag: String = "estate_covenant_text_box",
    retryButtonModifier: Modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 48.dp)
        .testTag("estate_covenant_retry_btn"),
    maxHeight: Dp = 160.dp,
) {
    val cs = MaterialTheme.colorScheme
    Box(modifier = modifier.fillMaxWidth()) {
        when (state) {
            CovenantLoadState.Loading -> {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .testTag(loadingTestTag),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LinkpointLoadingState(
                            layout = LinkpointLoadingLayout.Inline,
                            label = stringResource(R.string.commerce_buy_land_covenant_loading),
                        )
                    }
                }
            }

            CovenantLoadState.NoCovenant -> {
                Text(
                    text = stringResource(R.string.commerce_buy_land_covenant_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag(noneTestTag),
                )
            }

            is CovenantLoadState.Failed -> {
                ThemedInlineStatusBanner(
                    message = stringResource(R.string.commerce_buy_land_covenant_error, state.message),
                    modifier = Modifier.testTag(errorTestTag),
                    bottomAction = {
                        ThemedButton(
                            onClick = onRetry,
                            enabled = retryEnabled,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = retryButtonModifier,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.commerce_buy_land_covenant_retry))
                        }
                    },
                )
            }

            is CovenantLoadState.Loaded -> {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 84.dp, max = maxHeight)
                        .testTag(textBoxTestTag),
                ) {
                    Text(
                        text = state.text.ifBlank {
                            stringResource(R.string.commerce_buy_land_covenant_empty)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}

/**
 * Guarded Land Purchase modal built on [ThemedToolPanel], mirroring the Official Second Life Viewer
 * (`llfloaterbuyland.cpp`) and approved Stitch mockup (`c21df3692fc84d96af370945e9d9ec49`).
 */
@Composable
fun BuyLandModal(
    host: ViewerHost,
    parcel: ParcelInfo,
    onDismiss: () -> Unit,
    onStatus: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current

    val balance by session.balance.collectAsState()
    val covenant by session.estateCovenant.collectAsState()
    val allGroups by session.groups.collectAsState()
    val activeGroupId by session.activeGroupId.collectAsState()
    val customGrids by host.customGrids.collectAsState()

    val activeGrid = remember(host.prefs.gridKey, customGrids) {
        Grid.byKey(host.prefs.gridKey, customGrids)
    }
    val buyCurrencyUrl = remember(activeGrid.buyCurrencyUrl) {
        BuyLandModalDefaults.validatedHttpsUrl(activeGrid.buyCurrencyUrl)
    }
    val eligibleGroups = remember(allGroups) {
        BuyLandModalDefaults.eligibleLandGroups(allGroups)
    }

    var buyForGroup by remember { mutableStateOf(false) }
    var selectedGroupId by remember(eligibleGroups, activeGroupId) {
        mutableStateOf(
            eligibleGroups.firstOrNull { it.id == activeGroupId }?.id
                ?: eligibleGroups.firstOrNull()?.id,
        )
    }
    var groupMenuOpen by remember { mutableStateOf(false) }
    var covenantAccepted by remember { mutableStateOf(false) }
    var covenantRetryNonce by remember { mutableIntStateOf(0) }
    var submissionError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        try {
            session.refreshBalance()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Balance remains null/stale until next refresh
        }
    }

    val covenantId = covenant?.covenantId
    val covenantState = rememberEstateCovenantState(
        session = session,
        covenant = covenant,
        retryNonce = covenantRetryNonce,
        onCovenantIdChanged = { covenantAccepted = false },
    )

    val selectedGroup = remember(eligibleGroups, selectedGroupId) {
        eligibleGroups.firstOrNull { it.id == selectedGroupId }
    }
    val requiresCovenant = covenant != null && ParcelPurchaseValidator.requiresCovenantAcceptance(covenantId)
    val covenantReady = covenant != null && (!requiresCovenant || covenantState is CovenantLoadState.Loaded)
    val validation = ParcelPurchaseValidator.validatePurchase(
        parcel = parcel,
        selfId = session.selfId,
        currentBalance = balance,
        buyForGroup = buyForGroup,
        selectedGroup = selectedGroup,
        covenantId = covenantId,
        covenantLoaded = covenantReady,
        covenantAccepted = covenantAccepted,
    )
    val canConfirm = covenant != null && validation is ParcelPurchaseValidationResult.Valid

    val parcelTitle = parcel.name.ifBlank { "Parcel" }
    val formattedArea = BuyLandModalDefaults.formatWholeNumber(parcel.areaSqm)
    val formattedPrice = BuyLandModalDefaults.formatWholeNumber(parcel.salePrice)
    val formattedBalance = balance?.let { LocaleFormatters.formatLinden(it) } ?: LocaleFormatters.isolateLtr("L$ —")
    val projectedBalance = balance?.let { it - parcel.salePrice }
    val formattedProjectedBalance = projectedBalance?.let {
        CommerceConfirmationDialogDefaults.formatSignedLinden(it) { amount ->
            BuyLandModalDefaults.formatWholeNumber(amount)
        }
    } ?: LocaleFormatters.isolateLtr("L$ —")

    ThemedCommerceConfirmationDialog(
        title = stringResource(R.string.commerce_buy_land_title),
        subtitle = stringResource(
            R.string.commerce_buy_land_subtitle,
            LocaleFormatters.isolateBidi(parcelTitle),
            LocaleFormatters.isolateLtr(formattedArea),
        ),
        onDismissRequest = onDismiss,
        modifier = modifier.testTag("buy_land_modal"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Segmented ownership toggle: Buy for Myself / Buy for Group
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = cs.surfaceContainerLow,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp)
                            .selectableGroup(),
                    ) {
                        OwnershipTogglePill(
                            label = stringResource(R.string.commerce_buy_land_for_myself),
                            selected = !buyForGroup,
                            onClick = {
                                buyForGroup = false
                                submissionError = null
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("buy_land_mode_myself"),
                        )
                        OwnershipTogglePill(
                            label = stringResource(R.string.commerce_buy_land_for_group),
                            selected = buyForGroup,
                            onClick = {
                                buyForGroup = true
                                submissionError = null
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("buy_land_mode_group"),
                        )
                    }
                }

                if (buyForGroup) {
                    if (eligibleGroups.isEmpty()) {
                        Text(
                            text = stringResource(R.string.commerce_buy_land_no_eligible_groups),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier
                                .linkpointPoliteStatus()
                                .testTag("buy_land_no_eligible_groups"),
                        )
                    } else {
                        val chosenLabel = selectedGroup?.name
                            ?: stringResource(R.string.commerce_buy_land_select_group)
                        ThemedDropdownSelector(
                            label = stringResource(R.string.world_build_studio_perms_group),
                            selectedValue = chosenLabel,
                            expanded = groupMenuOpen,
                            onExpandedChange = { groupMenuOpen = it },
                            modifier = Modifier.testTag("buy_land_group_selector"),
                        ) {
                            for (group in eligibleGroups) {
                                ThemedDropdownMenuItem(
                                    text = { Text(group.name) },
                                    onClick = {
                                        selectedGroupId = group.id
                                        groupMenuOpen = false
                                        submissionError = null
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 2. Parcel Price, Current Balance, and Projected Balance ledger card
            val hasShortfall = balance != null && parcel.salePrice > 0 && balance!! < parcel.salePrice
            val isBalanceUnavailable = balance == null && parcel.salePrice > 0
            CommerceLedgerBreakdownCard(
                amountLabel = stringResource(R.string.commerce_buy_land_sale_price),
                amountValue = LocaleFormatters.formatLinden(parcel.salePrice),
                amountTestTag = "buy_land_sale_price",
                amountIsError = hasShortfall,
                currentBalanceLabel = stringResource(R.string.commerce_linden_payment_modal_current_balance),
                currentBalanceValue = formattedBalance,
                currentBalanceTestTag = "buy_land_current_balance",
                currentBalanceIsError = balance != null && balance!! < parcel.salePrice,
                projectedBalanceLabel = stringResource(R.string.commerce_ledger_projected_balance),
                projectedBalanceValue = formattedProjectedBalance,
                projectedBalanceTestTag = "buy_land_projected_balance",
                projectedBalanceIsError = projectedBalance != null && projectedBalance < 0,
                currentBalanceTrailingAction = if (buyCurrencyUrl != null) {
                    {
                        ThemedButton(
                            onClick = {
                                val _ = launchValidatedHttpsUrl(context, buyCurrencyUrl)
                            },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("buy_land_buy_l_btn"),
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
                } else {
                    null
                },
                warningCallout = if (hasShortfall || isBalanceUnavailable) {
                    {
                        when {
                            hasShortfall -> {
                                val shortfall = BuyLandModalDefaults.formatWholeNumber(parcel.salePrice - balance!!)
                                Text(
                                    text = stringResource(
                                        R.string.commerce_buy_land_shortfall,
                                        LocaleFormatters.isolateLtr(shortfall),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                    modifier = Modifier
                                        .linkpointPoliteStatus()
                                        .testTag("buy_land_shortfall_error"),
                                )
                            }

                            isBalanceUnavailable -> {
                                Text(
                                    text = stringResource(R.string.commerce_buy_land_balance_unavailable),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                    modifier = Modifier
                                        .linkpointPoliteStatus()
                                        .testTag("buy_land_balance_unavailable"),
                                )
                            }
                        }
                    }
                } else {
                    null
                },
            )

            // 3. Estate Covenant section
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.commerce_buy_land_estate_covenant),
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurface,
                    )
                    val estateName = covenant?.estateName?.takeIf { it.isNotBlank() }
                    if (estateName != null) {
                        Text(
                            text = estateName,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                EstateCovenantViewer(
                    state = covenantState,
                    onRetry = {
                        submissionError = null
                        covenantRetryNonce++
                    },
                    noneTestTag = "buy_land_covenant_none",
                    errorTestTag = "buy_land_covenant_error",
                    textBoxTestTag = "buy_land_covenant_text_box",
                    retryButtonModifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("buy_land_covenant_retry_btn"),
                )

                if (covenantState is CovenantLoadState.Loaded) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .audioToggleable(
                                value = covenantAccepted,
                                role = Role.Checkbox,
                                onValueChange = {
                                    covenantAccepted = it
                                    submissionError = null
                                },
                            )
                            .padding(horizontal = 4.dp)
                            .testTag("buy_land_covenant_checkbox"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SkinCheckboxIndicator(
                            checked = covenantAccepted,
                            enabled = true,
                        )
                        Text(
                            text = stringResource(R.string.commerce_buy_land_covenant_accept),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                        )
                    }
                }
            }

            submissionError?.let { errorMessage ->
                ThemedInlineStatusBanner(
                    message = errorMessage,
                    modifier = Modifier.testTag("buy_land_submission_error"),
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

            // 4. Bottom action bar: Cancel + Confirm Purchase
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 10.dp,
                verticalSpacing = 8.dp,
            ) {
                ThemedButton(
                    onClick = onDismiss,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("buy_land_cancel_btn"),
                ) {
                    Text(stringResource(R.string.settings_cache_settings_cancel))
                }
                ThemedButton(
                    onClick = {
                        val result = session.buyCurrentParcel(
                            buyForGroup = buyForGroup,
                            groupId = selectedGroup?.id,
                            covenantLoaded = covenantReady,
                            covenantAccepted = covenantAccepted,
                        )
                        when (result) {
                            is ParcelPurchaseSubmissionResult.Sent -> {
                                submissionError = null
                                onStatus(
                                    context.getString(
                                        R.string.commerce_buy_land_sent,
                                        LocaleFormatters.isolateLtr(BuyLandModalDefaults.formatWholeNumber(result.notice.amount)),
                                    ),
                                )
                                onDismiss()
                            }

                            is ParcelPurchaseSubmissionResult.Rejected -> {
                                val message = context.getString(
                                    R.string.commerce_buy_land_rejected,
                                    BuyLandModalDefaults.validationSummary(context, result.reason),
                                )
                                submissionError = message
                                onStatus(message)
                            }

                            ParcelPurchaseSubmissionResult.Disconnected -> {
                                val message = context.getString(
                                    R.string.commerce_buy_land_rejected,
                                    context.getString(R.string.commerce_buy_land_disconnected),
                                )
                                submissionError = message
                                onStatus(message)
                            }
                        }
                    },
                    enabled = canConfirm,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("buy_land_confirm_btn"),
                ) {
                    Text(
                        text = stringResource(
                            R.string.commerce_buy_land_confirm_price,
                            LocaleFormatters.isolateLtr(formattedPrice),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun OwnershipTogglePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(if (selected) cs.primaryContainer else cs.surfaceContainerLow)
            .audioSelectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
