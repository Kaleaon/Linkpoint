package app.linkpoint.viewer.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelPurchaseSubmissionResult
import app.linkpoint.core.model.ParcelPurchaseValidationResult
import app.linkpoint.core.model.ParcelPurchaseValidator
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedToolPanel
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

    /** Human-readable reason when a purchase validation fails. */
    fun validationSummary(
        reason: ParcelPurchaseValidationResult,
        locale: Locale = Locale.getDefault(),
    ): String = when (reason) {
        is ParcelPurchaseValidationResult.Valid -> ""

        ParcelPurchaseValidationResult.NoParcelSelected -> "No parcel is currently selected."

        ParcelPurchaseValidationResult.NotForSale -> "This parcel is not marked for sale."

        ParcelPurchaseValidationResult.InvalidPrice -> "Parcel sale price is invalid."

        is ParcelPurchaseValidationResult.RestrictedToAnotherBuyer -> "This parcel is reserved for another buyer."

        ParcelPurchaseValidationResult.BalanceUnavailable -> "Live L$ balance is currently unavailable."

        is ParcelPurchaseValidationResult.InsufficientBalance ->
            "Insufficient L$ balance (short by L$ ${formatWholeNumber(reason.shortfall, locale)})."

        ParcelPurchaseValidationResult.CovenantNotLoaded -> "Estate covenant has not finished loading."

        ParcelPurchaseValidationResult.CovenantNotAccepted -> "You must accept the estate covenant before purchasing."

        ParcelPurchaseValidationResult.NoEligibleGroupSelected -> "Select an eligible group with land-deed powers."

        is ParcelPurchaseValidationResult.MissingGroupLandDeedPower ->
            "You lack land-deed powers in ${reason.groupName}."

        ParcelPurchaseValidationResult.PassNotEnabled -> "Parcel access passes are not enabled."
    }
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

private sealed class CovenantLoadState {
    data object Loading : CovenantLoadState()
    data object NoCovenant : CovenantLoadState()
    data class Loaded(val text: String) : CovenantLoadState()
    data class Failed(val message: String) : CovenantLoadState()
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
    var covenantState by remember { mutableStateOf<CovenantLoadState>(CovenantLoadState.Loading) }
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
    LaunchedEffect(covenantId, covenantRetryNonce) {
        covenantAccepted = false
        val cid = covenantId
        if (cid == null) {
            covenantState = CovenantLoadState.Loading
            try {
                session.requestEstateCovenant()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                covenantState = CovenantLoadState.Failed(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.commerce_buy_land_covenant_request_failed),
                )
                return@LaunchedEffect
            }
            delay(BuyLandModalDefaults.COVENANT_REPLY_TIMEOUT_MS)
            covenantState = CovenantLoadState.Failed(
                context.getString(R.string.commerce_buy_land_covenant_timeout),
            )
            return@LaunchedEffect
        }
        if (!ParcelPurchaseValidator.requiresCovenantAcceptance(cid)) {
            covenantState = CovenantLoadState.NoCovenant
            return@LaunchedEffect
        }
        covenantState = CovenantLoadState.Loading
        covenantState = try {
            val text = session.fetchNotecardTextByAssetId(cid)
            CovenantLoadState.Loaded(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CovenantLoadState.Failed(
                e.message?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.commerce_buy_land_covenant_request_failed),
            )
        }
    }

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
    val formattedBalance = balance?.let { "L$ ${BuyLandModalDefaults.formatWholeNumber(it)}" } ?: "L$ —"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.commerce_buy_land_title),
            subtitle = stringResource(R.string.commerce_buy_land_subtitle, parcelTitle, formattedArea),
            accentColor = cs.primary,
            onClose = onDismiss,
            modifier = modifier
                .fillMaxWidth(0.92f)
                .padding(vertical = 16.dp)
                .testTag("buy_land_modal"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 1. Segmented ownership toggle: Buy for Myself / Buy for Group
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = CircleShape,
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
                                modifier = Modifier.testTag("buy_land_no_eligible_groups"),
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                val chosenLabel = selectedGroup?.name
                                    ?: stringResource(R.string.commerce_buy_land_select_group)
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.surfaceContainerLow,
                                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { groupMenuOpen = true }
                                        .testTag("buy_land_group_selector"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = chosenLabel,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.ArrowDropDown,
                                            contentDescription = null,
                                            tint = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                                DropdownMenu(
                                    expanded = groupMenuOpen,
                                    onDismissRequest = { groupMenuOpen = false },
                                ) {
                                    for (group in eligibleGroups) {
                                        DropdownMenuItem(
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
                }

                // 2. Parcel Price & Current Balance summary card
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = cs.surfaceContainerLow,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.commerce_buy_land_sale_price),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = "L$ $formattedPrice",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                                modifier = Modifier.testTag("buy_land_sale_price"),
                            )
                        }
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.commerce_linden_payment_modal_current_balance),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Text(
                                    text = formattedBalance,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = if (balance != null && balance!! < parcel.salePrice) cs.error else cs.onSurface,
                                    modifier = Modifier.testTag("buy_land_current_balance"),
                                )
                            }
                            if (buyCurrencyUrl != null) {
                                ThemedButton(
                                    onClick = { launchValidatedHttpsUrl(context, buyCurrencyUrl) },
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
                        }
                        when {
                            balance != null && parcel.salePrice > 0 && balance!! < parcel.salePrice -> {
                                val shortfall = BuyLandModalDefaults.formatWholeNumber(parcel.salePrice - balance!!)
                                Text(
                                    text = stringResource(R.string.commerce_buy_land_shortfall, shortfall),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                    modifier = Modifier.testTag("buy_land_shortfall_error"),
                                )
                            }

                            balance == null && parcel.salePrice > 0 -> {
                                Text(
                                    text = stringResource(R.string.commerce_buy_land_balance_unavailable),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                )
                            }
                        }
                    }
                }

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

                    when (val state = covenantState) {
                        CovenantLoadState.Loading -> {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.surfaceContainerLowest,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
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
                                modifier = Modifier.testTag("buy_land_covenant_none"),
                            )
                        }

                        is CovenantLoadState.Failed -> {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.errorContainer.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("buy_land_covenant_error"),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ErrorOutline,
                                            contentDescription = null,
                                            tint = cs.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.commerce_buy_land_covenant_error, state.message),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.error,
                                        )
                                    }
                                    ThemedButton(
                                        onClick = {
                                            submissionError = null
                                            covenantRetryNonce++
                                        },
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("buy_land_covenant_retry_btn"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.commerce_buy_land_covenant_retry))
                                    }
                                }
                            }
                        }

                        is CovenantLoadState.Loaded -> {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.surfaceContainerLowest,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 84.dp, max = 160.dp)
                                    .testTag("buy_land_covenant_text_box"),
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

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .toggleable(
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
                }

                submissionError?.let { errorMessage ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.errorContainer.copy(alpha = 0.35f),
                        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .linkpointPoliteStatus()
                            .testTag("buy_land_submission_error"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = cs.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.error,
                            )
                        }
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

                // 4. Bottom action bar: Cancel + Confirm Purchase
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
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
                                            BuyLandModalDefaults.formatWholeNumber(result.notice.amount),
                                        ),
                                    )
                                    onDismiss()
                                }

                                is ParcelPurchaseSubmissionResult.Rejected -> {
                                    val message = context.getString(
                                        R.string.commerce_buy_land_rejected,
                                        BuyLandModalDefaults.validationSummary(result.reason),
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
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("buy_land_confirm_btn"),
                    ) {
                        Text(
                            text = stringResource(R.string.commerce_buy_land_confirm_price, formattedPrice),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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
            .clip(CircleShape)
            .background(if (selected) cs.primaryContainer else cs.surfaceContainerLow)
            .selectable(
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
