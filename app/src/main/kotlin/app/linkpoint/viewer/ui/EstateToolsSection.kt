package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ParcelBuyAvailability
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelPurchaseSubmissionResult
import app.linkpoint.core.model.ParcelPurchaseValidationResult
import app.linkpoint.core.model.ParcelPurchaseValidator
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

private val covenantDateTimeFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)

/**
 * Land Ownership (Buy / Reclaim / Deed to Group / Buy Pass) & Estate Administration (Covenant, Broadcast,
 * Top Scripts/Colliders, Region Restart) controls displayed inside ParcelAdminScreen.
 */
@Composable
fun EstateToolsSection(
    host: ViewerHost,
    parcel: ParcelInfo,
    onStatus: (String) -> Unit,
) {
    val context = LocalContext.current
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val covenant by host.session.estateCovenant.collectAsState()
    val groups by host.session.groups.collectAsState()
    val activeGroupId by host.session.activeGroupId.collectAsState()
    val balance by host.session.balance.collectAsState()
    var broadcastMsg by remember { mutableStateOf("") }
    var selectedDeedGroup by remember(groups, activeGroupId) {
        mutableStateOf(
            activeGroupId ?: parcel.groupId?.takeIf { it != UUID(0L, 0L) } ?: groups.firstOrNull()?.id,
        )
    }
    var groupMenuOpen by remember { mutableStateOf(false) }
    var showBuyLandModal by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(isConnected) {
        if (isConnected) {
            val _ = runConnectedSessionAction(host.session) {
                host.session.requestEstateCovenant()
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "estate_reconnecting_banner")
        }
        ThemedSectionTitle("Parcel Ownership & Deed")
        val buyAvailability = ParcelPurchaseValidator.checkAvailability(parcel, host.session.selfId)
        val formattedArea = BuyLandModalDefaults.formatWholeNumber(parcel.areaSqm)
        val formattedPrice = BuyLandModalDefaults.formatWholeNumber(parcel.salePrice)
        val statusLabel = when (buyAvailability) {
            ParcelBuyAvailability.Available ->
                stringResource(R.string.settings_estate_tools_for_sale_status, formattedPrice, formattedArea)

            ParcelBuyAvailability.NotForSale ->
                stringResource(R.string.settings_estate_tools_not_for_sale_status, formattedArea)

            is ParcelBuyAvailability.RestrictedToAnotherBuyer -> {
                val buyerLabel = host.session.knownName(buyAvailability.authorizedBuyerId)
                    ?: buyAvailability.authorizedBuyerId.toString()
                stringResource(
                    R.string.settings_estate_tools_restricted_buyer_status,
                    formattedPrice,
                    formattedArea,
                    buyerLabel,
                )
            }
        }
        Text(
            text = statusLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("parcel_buy_status_text"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemedButton(
                onClick = { showBuyLandModal = true },
                enabled = isConnected && buyAvailability is ParcelBuyAvailability.Available,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("parcel_buy_btn"),
            ) {
                Icon(Icons.Filled.ShoppingCart, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_estate_tools_buy_land))
            }
            ThemedButton(
                onClick = { confirmAction = "RECLAIM" },
                enabled = isConnected,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("parcel_reclaim_btn"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.settings_estate_tools_reclaim))
            }
        }

        val passEnabled = (parcel.parcelFlags and ParcelFlags.USE_PASS_LIST) != 0L && parcel.passPrice > 0
        if (passEnabled) {
            val passPriceText = BuyLandModalDefaults.formatWholeNumber(parcel.passPrice)
            val passDurationText = BuyLandModalDefaults.formatPassDuration(parcel.passHours)
            ThemedButton(
                onClick = {
                    val _ = runConnectedSessionAction(host.session) {
                        host.session.refreshBalance()
                    }
                    confirmAction = "BUY_PASS"
                },
                enabled = isConnected,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("parcel_buy_pass_btn"),
            ) {
                Icon(Icons.Filled.ConfirmationNumber, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_estate_tools_buy_pass, passPriceText, passDurationText))
            }
        }

        if (groups.isNotEmpty()) {
            Box {
                val chosenName = groups.firstOrNull { it.id == selectedDeedGroup }?.name ?: "Choose Group"
                ThemedButton(
                    onClick = { groupMenuOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                    variant = ThemedButtonVariant.OUTLINED,
                ) { Text(stringResource(R.string.settings_estate_tools_deed_group, chosenName)) }
                DropdownMenu(expanded = groupMenuOpen, onDismissRequest = { groupMenuOpen = false }) {
                    for (g in groups) {
                        DropdownMenuItem(
                            text = { Text(g.name) },
                            onClick = {
                                selectedDeedGroup = g.id
                                groupMenuOpen = false
                            },
                        )
                    }
                }
            }
            ThemedButton(
                onClick = { confirmAction = "DEED" },
                enabled = isConnected && selectedDeedGroup != null,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("parcel_deed_btn"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Gavel, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_estate_tools_deed_parcel_to_group))
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ThemedSectionTitle("Region Estate & Covenant")
        val cov = covenant
        if (cov != null) {
            Text(stringResource(R.string.settings_estate_tools_estate, cov.estateName.ifBlank { "Unnamed Estate" }), style = MaterialTheme.typography.bodyMedium)
            val ownerLabel = host.session.knownName(cov.estateOwnerId) ?: cov.estateOwnerId.toString()
            Text(stringResource(R.string.settings_estate_tools_estate_owner, ownerLabel), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (cov.timestamp > 0L) {
                val dateStr =
                    Instant.ofEpochSecond(cov.timestamp)
                        .atZone(ZoneId.systemDefault())
                        .format(covenantDateTimeFmt.withLocale(Locale.getDefault()))
                Text(stringResource(R.string.settings_estate_tools_covenant_updated, dateStr), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(R.string.settings_estate_tools_covenant_notecard_uuid, cov.covenantId), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(stringResource(R.string.settings_estate_tools_fetching_estate_covenant), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ThemedButton(
            onClick = {
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.requestEstateCovenant()
                    }
                ) {
                    onStatus("Requested estate covenant.")
                }
            },
            enabled = isConnected,
            modifier = Modifier.fillMaxWidth().testTag("estate_refresh_covenant_btn"),
            variant = ThemedButtonVariant.OUTLINED,
        ) { Text(stringResource(R.string.settings_estate_tools_refresh_estate_covenant)) }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ThemedSectionTitle("Estate Manager Actions")
        ThemedTextField(
            value = broadcastMsg,
            onValueChange = { broadcastMsg = it.take(254) },
            label = { Text(stringResource(R.string.settings_estate_tools_broadcast_region_notice_message)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("estate_broadcast_input"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemedButton(
                onClick = {
                    val sender = host.session.selfId?.let { host.session.knownName(it) } ?: "Estate Manager"
                    val trimmedMsg = broadcastMsg.trim()
                    if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                            host.session.sendEstateOwnerMessage("simulatormessage", listOf(sender, trimmedMsg))
                        }
                    ) {
                        onStatus("Sent estate region broadcast.")
                        broadcastMsg = ""
                    }
                },
                enabled = isConnected && broadcastMsg.isNotBlank(),
                modifier = Modifier.weight(1f).testTag("estate_broadcast_btn"),
            ) {
                Icon(Icons.Filled.Campaign, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_estate_tools_broadcast))
            }
            ThemedButton(
                onClick = {
                    if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                            host.session.sendEstateOwnerMessage("gettopscripts")
                        }
                    ) {
                        onStatus("Requested Top Scripts report.")
                    }
                },
                enabled = isConnected,
                modifier = Modifier.weight(1f).testTag("estate_top_scripts_btn"),
                variant = ThemedButtonVariant.OUTLINED,
            ) { Text(stringResource(R.string.settings_estate_tools_top_scripts)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemedButton(
                onClick = { confirmAction = "RESTART" },
                enabled = isConnected,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("estate_restart_btn"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_estate_tools_restart_2m))
            }
            ThemedButton(
                onClick = {
                    if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                            host.session.sendEstateOwnerMessage("restart", listOf("-1"))
                        }
                    ) {
                        onStatus("Requested region restart cancellation.")
                    }
                },
                enabled = isConnected,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("estate_cancel_restart_btn"),
                variant = ThemedButtonVariant.OUTLINED,
            ) { Text(stringResource(R.string.settings_estate_tools_cancel_restart)) }
        }
    }

    if (showBuyLandModal) {
        BuyLandModal(
            host = host,
            parcel = parcel,
            onDismiss = { showBuyLandModal = false },
            onStatus = onStatus,
        )
    }

    confirmAction?.let { act ->
        val passValidation = if (act == "BUY_PASS") {
            ParcelPurchaseValidator.validatePassPurchase(parcel, balance)
        } else {
            null
        }
        val passPriceText = BuyLandModalDefaults.formatWholeNumber(parcel.passPrice)
        val passDurationText = BuyLandModalDefaults.formatPassDuration(parcel.passHours)
        val formattedBalance = balance?.let { "L$ ${BuyLandModalDefaults.formatWholeNumber(it)}" } ?: "L$ —"
        val (title, body) = when (act) {
            "BUY_PASS" -> stringResource(R.string.settings_estate_tools_buy_pass_title) to
                stringResource(
                    R.string.settings_estate_tools_buy_pass_body,
                    parcel.name.ifBlank { "Parcel" },
                    passPriceText,
                    passDurationText,
                    formattedBalance,
                )

            "RECLAIM" -> "Reclaim Parcel?" to "Reclaim parcel \"${parcel.name.ifBlank { "Parcel" }}\" as Estate Owner?"

            "DEED" -> "Deed Parcel to Group?" to "Transfer ownership of \"${parcel.name.ifBlank { "Parcel" }}\" to the selected group?"

            else -> "Restart Region?" to "Schedule a simulator restart in 120 seconds for all residents in this region?"
        }
        val confirmEnabled = isConnected && (act != "BUY_PASS" || passValidation is ParcelPurchaseValidationResult.Valid)
        ThemedDialog(
            title = title,
            onDismissRequest = { confirmAction = null },
            confirmButton = {
                ThemedButton(
                    enabled = confirmEnabled,
                    onClick = {
                        when (act) {
                            "BUY_PASS" -> {
                                when (val res = host.session.buyParcelPass()) {
                                    is ParcelPurchaseSubmissionResult.Sent -> onStatus(
                                        context.getString(
                                            R.string.settings_estate_tools_buy_pass_sent,
                                            BuyLandModalDefaults.formatWholeNumber(res.notice.amount),
                                        ),
                                    )

                                    is ParcelPurchaseSubmissionResult.Rejected -> onStatus(
                                        context.getString(
                                            R.string.commerce_buy_land_rejected,
                                            BuyLandModalDefaults.validationSummary(res.reason),
                                        ),
                                    )

                                    ParcelPurchaseSubmissionResult.Disconnected -> onStatus(
                                        context.getString(
                                            R.string.commerce_buy_land_rejected,
                                            "Not connected to a simulator.",
                                        ),
                                    )
                                }
                            }

                            "RECLAIM" -> {
                                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                        host.session.reclaimCurrentParcel()
                                    }
                                ) {
                                    onStatus("Sent parcel reclaim request.")
                                }
                            }

                            "DEED" -> {
                                selectedDeedGroup?.let { gid ->
                                    if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                            host.session.deedCurrentParcelToGroup(gid)
                                        }
                                    ) {
                                        onStatus("Deeded parcel to group.")
                                    }
                                }
                            }

                            "RESTART" -> {
                                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                        host.session.sendEstateOwnerMessage("restart", listOf("120"))
                                    }
                                ) {
                                    onStatus("Scheduled 120s region restart.")
                                }
                            }
                        }
                        confirmAction = null
                    },
                ) { Text(stringResource(R.string.settings_estate_tools_confirm)) }
            },
            dismissButton = {
                ThemedButton(onClick = { confirmAction = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
        ) {
            Text(body)
            if (act == "BUY_PASS" && passValidation != null && passValidation !is ParcelPurchaseValidationResult.Valid) {
                Text(
                    text = BuyLandModalDefaults.validationSummary(passValidation),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
