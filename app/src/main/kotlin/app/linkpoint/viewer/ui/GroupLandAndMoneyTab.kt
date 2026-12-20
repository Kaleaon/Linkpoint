package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.GroupAccountingState
import app.linkpoint.core.model.GroupAccountingSubView
import app.linkpoint.core.model.GroupContributionResult
import app.linkpoint.core.model.GroupParcelInfo
import app.linkpoint.core.model.GroupParcelsState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointFieldError
import java.util.UUID

/** Standalone scrollable wrapper for testing or embedding the Group Land & L$ tab. */
@Composable
internal fun GroupLandAndMoneyTab(
    groupId: UUID,
    personalContribution: Int,
    totalContributed: Int?,
    parcelsState: GroupParcelsState,
    accountingState: GroupAccountingState,
    canViewAccounting: Boolean,
    activeSubView: GroupAccountingSubView,
    onSelectSubView: (GroupAccountingSubView) -> Unit,
    onSelectInterval: (Int) -> Unit,
    onApplyContribution: (Int) -> GroupContributionResult,
    onTeleportToParcel: (GroupParcelInfo) -> Unit,
    onRefreshParcels: () -> Unit,
    onRefreshAccounting: () -> Unit,
    modifier: Modifier = Modifier,
    teleportError: String? = null,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("group_land_and_money_tab"),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        groupLandAndMoneyTabContent(
            groupId = groupId,
            personalContribution = personalContribution,
            totalContributed = totalContributed,
            parcelsState = parcelsState,
            accountingState = accountingState,
            canViewAccounting = canViewAccounting,
            activeSubView = activeSubView,
            onSelectSubView = onSelectSubView,
            onSelectInterval = onSelectInterval,
            onApplyContribution = onApplyContribution,
            onTeleportToParcel = onTeleportToParcel,
            onRefreshParcels = onRefreshParcels,
            onRefreshAccounting = onRefreshAccounting,
            teleportError = teleportError,
        )
    }
}

/**
 * Populates the `Land & L$` tab inside [GroupsScreen]'s `LazyColumn`.
 * Follows the approved Group Detail — Land & L$ mockup with three cards:
 * 1. Land & Tier Contribution
 * 2. Group Parcels (with Teleport actions)
 * 3. Group L$ Accounting (gated behind `GroupPowers.GP_ACCOUNTING_ACCOUNTABLE`)
 */
internal fun LazyListScope.groupLandAndMoneyTabContent(
    groupId: UUID,
    personalContribution: Int,
    totalContributed: Int?,
    parcelsState: GroupParcelsState,
    accountingState: GroupAccountingState,
    canViewAccounting: Boolean,
    activeSubView: GroupAccountingSubView,
    onSelectSubView: (GroupAccountingSubView) -> Unit,
    onSelectInterval: (Int) -> Unit,
    onApplyContribution: (Int) -> GroupContributionResult,
    onTeleportToParcel: (GroupParcelInfo) -> Unit,
    onRefreshParcels: () -> Unit,
    onRefreshAccounting: () -> Unit,
    teleportError: String? = null,
) {
    item(key = "grp_land_tier_card_$groupId") {
        GroupLandTierContributionCard(
            groupId = groupId,
            personalContribution = personalContribution,
            totalLandInUse = if (parcelsState.hasReceivedReply) parcelsState.totalLandInUse else null,
            totalContributed = totalContributed,
            onApplyContribution = onApplyContribution,
        )
    }

    item(key = "grp_land_parcels_card_$groupId") {
        GroupParcelsCard(
            parcelsState = parcelsState,
            teleportError = teleportError,
            onTeleportToParcel = onTeleportToParcel,
            onRefreshParcels = onRefreshParcels,
        )
    }

    item(key = "grp_land_accounting_card_$groupId") {
        GroupAccountingCard(
            accountingState = accountingState,
            canViewAccounting = canViewAccounting,
            activeSubView = activeSubView,
            onSelectSubView = onSelectSubView,
            onSelectInterval = onSelectInterval,
            onRefreshAccounting = onRefreshAccounting,
        )
    }
}

@Composable
private fun GroupLandTierContributionCard(
    groupId: UUID,
    personalContribution: Int,
    totalLandInUse: Int?,
    totalContributed: Int?,
    onApplyContribution: (Int) -> GroupContributionResult,
) {
    val cs = MaterialTheme.colorScheme
    var contributionInput by remember(groupId, personalContribution) {
        mutableStateOf(personalContribution.toString())
    }
    var validationError by remember(groupId) { mutableStateOf<String?>(null) }
    var submissionError by remember(groupId) { mutableStateOf<String?>(null) }
    var statusMessage by remember(groupId) { mutableStateOf<String?>(null) }
    val invalidMsg = stringResource(R.string.group_land_contribution_invalid)
    val offlineMsg = stringResource(R.string.group_land_contribution_offline)
    val savedMsg = stringResource(R.string.group_land_contribution_saved)

    val availableLand = if (totalLandInUse != null && totalContributed != null) {
        totalContributed - totalLandInUse
    } else {
        null
    }

    ThemedToolPanel(
        title = stringResource(R.string.group_land_tier_panel_title),
        modifier = Modifier.testTag("group_land_tier_panel"),
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LandTierMetricColumn(
                    label = stringResource(R.string.group_land_metric_in_use),
                    value = formatAreaOrDash(totalLandInUse),
                    valueColor = cs.onSurface,
                    modifier = Modifier.weight(1f).testTag("group_land_metric_in_use"),
                )
                LandTierMetricColumn(
                    label = stringResource(R.string.group_land_metric_contributed),
                    value = formatAreaOrDash(totalContributed),
                    valueColor = cs.onSurface,
                    modifier = Modifier.weight(1f).testTag("group_land_metric_contributed"),
                )
                LandTierMetricColumn(
                    label = stringResource(R.string.group_land_metric_available),
                    value = formatAreaOrDash(availableLand),
                    valueColor = if (availableLand != null && availableLand < 0) cs.error else cs.primary,
                    modifier = Modifier.weight(1f).testTag("group_land_metric_available"),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            ThemedTextField(
                value = contributionInput,
                onValueChange = { updated ->
                    contributionInput = updated
                    validationError = null
                    submissionError = null
                    statusMessage = null
                },
                label = { Text(stringResource(R.string.group_land_your_contribution_label)) },
                singleLine = true,
                isError = validationError != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .weight(1f)
                    .linkpointFieldError(validationError)
                    .testTag("group_land_contribution_input"),
            )
            ThemedButton(
                onClick = {
                    val parsed = contributionInput.trim().toIntOrNull()
                    if (parsed == null || parsed < 0) {
                        validationError = invalidMsg
                        submissionError = null
                        statusMessage = null
                    } else {
                        when (onApplyContribution(parsed)) {
                            GroupContributionResult.Submitted -> {
                                validationError = null
                                submissionError = null
                                statusMessage = savedMsg
                            }

                            GroupContributionResult.InvalidAmount -> {
                                validationError = invalidMsg
                                submissionError = null
                                statusMessage = null
                            }

                            GroupContributionResult.NotConnected -> {
                                validationError = null
                                submissionError = offlineMsg
                                statusMessage = null
                            }
                        }
                    }
                },
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("group_land_contribution_apply"),
            ) {
                Text(stringResource(R.string.group_land_apply_button))
            }
        }

        val errorText = validationError ?: submissionError
        if (errorText != null) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Assertive }
                    .testTag("group_land_contribution_error"),
            )
        } else if (statusMessage != null) {
            Text(
                text = statusMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = cs.primary,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("group_land_contribution_status"),
            )
        }
    }
}

@Composable
private fun LandTierMetricColumn(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GroupParcelsCard(
    parcelsState: GroupParcelsState,
    teleportError: String?,
    onTeleportToParcel: (GroupParcelInfo) -> Unit,
    onRefreshParcels: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val title = if (parcelsState.hasReceivedReply) {
        stringResource(R.string.group_land_parcels_panel_title_count, parcelsState.parcels.size)
    } else {
        stringResource(R.string.group_land_parcels_panel_title)
    }

    ThemedToolPanel(
        title = title,
        modifier = Modifier.testTag("group_land_parcels_panel"),
    ) {
        if (teleportError != null) {
            Text(
                text = teleportError,
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Assertive }
                    .testTag("group_land_teleport_error"),
            )
        }

        when {
            parcelsState.loading && !parcelsState.hasReceivedReply -> {
                LinkpointStateBlock(
                    message = stringResource(R.string.group_land_parcels_loading),
                    kind = StateBlockKind.LOADING,
                    scrollable = false,
                    modifier = Modifier.testTag("group_land_parcels_loading"),
                )
            }

            parcelsState.error != null && parcelsState.parcels.isEmpty() -> {
                LinkpointStateBlock(
                    message = parcelsState.error!!,
                    kind = StateBlockKind.ERROR,
                    actionLabel = stringResource(R.string.group_land_refresh_button),
                    onAction = onRefreshParcels,
                    scrollable = false,
                    modifier = Modifier.testTag("group_land_parcels_error"),
                )
            }

            parcelsState.parcels.isEmpty() -> {
                LinkpointStateBlock(
                    message = stringResource(R.string.group_land_parcels_empty),
                    kind = StateBlockKind.EMPTY,
                    actionLabel = stringResource(R.string.group_land_refresh_button),
                    onAction = onRefreshParcels,
                    scrollable = false,
                    modifier = Modifier.testTag("group_land_parcels_empty"),
                )
            }

            else -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    parcelsState.parcels.forEachIndexed { index, parcel ->
                        if (index > 0) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag("group_land_parcel_row_$index"),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = parcel.name.ifBlank { "—" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val simLabel = parcel.simName.ifBlank { "—" }
                                val areaLabel = formatAreaOrDash(parcel.actualArea.takeIf { it > 0 })
                                Text(
                                    text = "$simLabel · $areaLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ThemedButton(
                                onClick = { onTeleportToParcel(parcel) },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("group_land_parcel_teleport_$index"),
                            ) {
                                Text(stringResource(R.string.group_land_teleport_button))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupAccountingCard(
    accountingState: GroupAccountingState,
    canViewAccounting: Boolean,
    activeSubView: GroupAccountingSubView,
    onSelectSubView: (GroupAccountingSubView) -> Unit,
    onSelectInterval: (Int) -> Unit,
    onRefreshAccounting: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedToolPanel(
        title = stringResource(R.string.group_land_accounting_panel_title),
        modifier = Modifier.testTag("group_land_accounting_panel"),
    ) {
        if (!canViewAccounting) {
            LinkpointStateBlock(
                title = stringResource(R.string.group_land_accounting_no_permission_title),
                message = stringResource(R.string.group_land_accounting_no_permission_body),
                kind = StateBlockKind.EMPTY,
                icon = Icons.Filled.Lock,
                scrollable = false,
                modifier = Modifier.testTag("group_land_accounting_permission_notice"),
            )
            return@ThemedToolPanel
        }

        val accountingSubViews = listOf(
            SubViewEntry("planning", stringResource(R.string.commerce_group_accounting_tab_planning)),
            SubViewEntry("details", stringResource(R.string.commerce_group_accounting_tab_details)),
            SubViewEntry("sales", stringResource(R.string.commerce_group_accounting_tab_sales)),
        )
        ThemedSegmentedSubViewBar(
            entries = accountingSubViews,
            selectedId = activeSubView.name.lowercase(),
            onSelect = { id ->
                GroupAccountingSubView.entries
                    .firstOrNull { it.name.equals(id, ignoreCase = true) }
                    ?.let(onSelectSubView)
            },
            hideOnLcars = false,
            scrollable = false,
            labelProvider = { entry ->
                when (entry.id) {
                    "planning" -> stringResource(R.string.group_land_accounting_tab_planning)
                    "details" -> stringResource(R.string.group_land_accounting_tab_details)
                    else -> stringResource(R.string.group_land_accounting_tab_sales)
                }
            },
            testTagProvider = { entry -> "group_accounting_subtab_${entry.id}" },
        )

        val currentInterval = accountingState.currentInterval.coerceAtLeast(0)
        val matchingSummary = accountingState.summary?.takeIf { it.currentInterval == currentInterval }
        val matchingDetails = accountingState.details?.takeIf { it.currentInterval == currentInterval }
        val matchingTransactions = accountingState.transactions?.takeIf { it.currentInterval == currentInterval }
        val periodStartDate = when (activeSubView) {
            GroupAccountingSubView.PLANNING -> matchingSummary?.startDate
            GroupAccountingSubView.DETAILS -> matchingDetails?.startDate
            GroupAccountingSubView.SALES -> matchingTransactions?.startDate
        }?.takeIf { it.isNotBlank() }

        val periodLabel = periodStartDate ?: if (currentInterval == 0) {
            stringResource(R.string.group_land_accounting_period_current)
        } else {
            stringResource(R.string.group_land_accounting_period_weeks_ago, currentInterval)
        }

        Surface(
            shape = MaterialTheme.shapes.small,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedIconButton(
                    onClick = { onSelectInterval(currentInterval + 1) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("group_accounting_prev_period"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.group_land_accounting_prev_period_cd),
                    )
                }
                Text(
                    text = periodLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("group_accounting_period_label"),
                )
                ThemedIconButton(
                    onClick = { if (currentInterval > 0) onSelectInterval(currentInterval - 1) },
                    enabled = currentInterval > 0,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("group_accounting_next_period"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.group_land_accounting_next_period_cd),
                    )
                }
            }
        }

        when (activeSubView) {
            GroupAccountingSubView.PLANNING -> GroupAccountingPlanningView(
                accountingState = accountingState,
                onRefresh = onRefreshAccounting,
            )

            GroupAccountingSubView.DETAILS -> GroupAccountingDetailsView(
                accountingState = accountingState,
                onRefresh = onRefreshAccounting,
            )

            GroupAccountingSubView.SALES -> GroupAccountingSalesView(
                accountingState = accountingState,
                onRefresh = onRefreshAccounting,
            )
        }
    }
}

@Composable
private fun GroupAccountingPlanningView(
    accountingState: GroupAccountingState,
    onRefresh: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val currentInterval = accountingState.currentInterval.coerceAtLeast(0)
    val summary = accountingState.summary?.takeIf { it.currentInterval == currentInterval }
    val summaryError = accountingState.summaryError
    if (accountingState.loadingSummary && summary == null) {
        LinkpointStateBlock(
            message = stringResource(R.string.group_land_accounting_loading),
            kind = StateBlockKind.LOADING,
            scrollable = false,
            modifier = Modifier.testTag("group_accounting_planning_loading"),
        )
        return
    }
    if (summaryError != null && summary == null) {
        LinkpointStateBlock(
            message = summaryError,
            kind = StateBlockKind.ERROR,
            actionLabel = stringResource(R.string.group_land_refresh_button),
            onAction = onRefresh,
            scrollable = false,
            modifier = Modifier.testTag("group_accounting_planning_error"),
        )
        return
    }
    if (summary == null) {
        LinkpointStateBlock(
            message = stringResource(R.string.group_land_accounting_planning_empty),
            kind = StateBlockKind.EMPTY,
            actionLabel = stringResource(R.string.group_land_refresh_button),
            onAction = onRefresh,
            scrollable = false,
            modifier = Modifier.testTag("group_accounting_planning_empty"),
        )
        return
    }

    val balanceText = LocaleFormatters.formatLinden(summary.balance)
    val feesText = LocaleFormatters.formatLinden(summary.landAndDirectoryFeesCurrent)
    val creditsText = LocaleFormatters.formatLinden(summary.totalCredits)
    val debitsText = LocaleFormatters.formatLinden(summary.totalDebits)
    val stipendText = summary.projectedStipendPerMember?.let {
        stringResource(R.string.group_land_accounting_stipend_per_member, LocaleFormatters.formatLinden(it))
    } ?: "—"

    Column(modifier = Modifier.fillMaxWidth().testTag("group_accounting_planning_table")) {
        AccountingKeyValueRow(
            label = stringResource(R.string.group_land_accounting_current_balance),
            value = balanceText,
            valueColor = cs.onSurface,
            testTag = "group_accounting_balance",
        )
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        AccountingKeyValueRow(
            label = stringResource(R.string.group_land_accounting_land_dir_fees),
            value = feesText,
            valueColor = cs.onSurface,
            testTag = "group_accounting_fees",
        )
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        AccountingKeyValueRow(
            label = stringResource(R.string.group_land_accounting_total_credits),
            value = creditsText,
            valueColor = cs.primary,
            testTag = "group_accounting_credits",
        )
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        AccountingKeyValueRow(
            label = stringResource(R.string.group_land_accounting_total_debits),
            value = debitsText,
            valueColor = cs.onSurface,
            testTag = "group_accounting_debits",
        )
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        AccountingKeyValueRow(
            label = stringResource(R.string.group_land_accounting_projected_stipend),
            value = stipendText,
            valueColor = cs.onSurface,
            testTag = "group_accounting_stipend",
        )
    }
}

@Composable
private fun GroupAccountingDetailsView(
    accountingState: GroupAccountingState,
    onRefresh: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val currentInterval = accountingState.currentInterval.coerceAtLeast(0)
    val details = accountingState.details?.takeIf { it.currentInterval == currentInterval }
    val detailsError = accountingState.detailsError
    when {
        accountingState.loadingDetails && details == null -> {
            LinkpointStateBlock(
                message = stringResource(R.string.group_land_accounting_loading),
                kind = StateBlockKind.LOADING,
                scrollable = false,
                modifier = Modifier.testTag("group_accounting_details_loading"),
            )
        }

        detailsError != null && details == null -> {
            LinkpointStateBlock(
                message = detailsError,
                kind = StateBlockKind.ERROR,
                actionLabel = stringResource(R.string.group_land_refresh_button),
                onAction = onRefresh,
                scrollable = false,
                modifier = Modifier.testTag("group_accounting_details_error"),
            )
        }

        details == null || details.items.isEmpty() -> {
            LinkpointStateBlock(
                message = stringResource(R.string.group_land_accounting_details_empty),
                kind = StateBlockKind.EMPTY,
                actionLabel = stringResource(R.string.group_land_refresh_button),
                onAction = onRefresh,
                scrollable = false,
                modifier = Modifier.testTag("group_accounting_details_empty"),
            )
        }

        else -> {
            Column(modifier = Modifier.fillMaxWidth().testTag("group_accounting_details_list")) {
                details.items.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    }
                    AccountingKeyValueRow(
                        label = entry.description.ifBlank { "—" },
                        value = LocaleFormatters.formatLinden(entry.amount),
                        valueColor = if (entry.amount > 0) cs.primary else cs.onSurface,
                        testTag = "group_accounting_detail_row_$index",
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupAccountingSalesView(
    accountingState: GroupAccountingState,
    onRefresh: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val currentInterval = accountingState.currentInterval.coerceAtLeast(0)
    val transactions = accountingState.transactions?.takeIf { it.currentInterval == currentInterval }
    val transactionsError = accountingState.transactionsError
    when {
        accountingState.loadingTransactions && transactions == null -> {
            LinkpointStateBlock(
                message = stringResource(R.string.group_land_accounting_loading),
                kind = StateBlockKind.LOADING,
                scrollable = false,
                modifier = Modifier.testTag("group_accounting_sales_loading"),
            )
        }

        transactionsError != null && transactions == null -> {
            LinkpointStateBlock(
                message = transactionsError,
                kind = StateBlockKind.ERROR,
                actionLabel = stringResource(R.string.group_land_refresh_button),
                onAction = onRefresh,
                scrollable = false,
                modifier = Modifier.testTag("group_accounting_sales_error"),
            )
        }

        transactions == null || transactions.items.isEmpty() -> {
            LinkpointStateBlock(
                message = stringResource(R.string.group_land_accounting_sales_empty),
                kind = StateBlockKind.EMPTY,
                actionLabel = stringResource(R.string.group_land_refresh_button),
                onAction = onRefresh,
                scrollable = false,
                modifier = Modifier.testTag("group_accounting_sales_empty"),
            )
        }

        else -> {
            Column(modifier = Modifier.fillMaxWidth().testTag("group_accounting_sales_list")) {
                transactions.items.forEachIndexed { index, tx ->
                    if (index > 0) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .padding(vertical = 8.dp)
                            .testTag("group_accounting_sale_row_$index"),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = tx.item.ifBlank { "—" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${tx.user.ifBlank { "—" }} · ${tx.time.ifBlank { "—" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = LocaleFormatters.formatLinden(tx.amount),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (tx.amount > 0) cs.primary else cs.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountingKeyValueRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    testTag: String,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(vertical = 8.dp)
            .semantics(mergeDescendants = true) {}
            .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun formatAreaOrDash(squareMeters: Int?): String = if (squareMeters == null) {
    "—"
} else {
    stringResource(R.string.group_land_area_sqm, LocaleFormatters.formatInteger(squareMeters))
}
