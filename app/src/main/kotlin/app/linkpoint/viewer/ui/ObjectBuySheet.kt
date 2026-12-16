package app.linkpoint.viewer.ui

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.BuyObjectResult
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.scene.PickHit
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.LindenSpendGuardrailEvaluator
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** Pure logic helpers for [ObjectBuySheet] affordability, permissions, and delivery copy. */
object ObjectBuySheetLogic {
    const val LOAD_TIMEOUT_MS = 10_000L
    const val SALE_TYPE_CONTENTS = 3

    private const val PERM_TRANSFER = 0x00002000L
    private const val PERM_MODIFY = 0x00004000L
    private const val PERM_COPY = 0x00008000L

    fun formatLinden(
        amount: Int,
        locale: Locale = Locale.getDefault(),
    ): String = LocaleFormatters.formatInteger(amount, locale)

    fun remainingBalance(balance: Int?, price: Int): Int? = balance?.let { it - price }

    fun isUnaffordable(balance: Int?, price: Int): Boolean = price > 0 && balance != null && balance < price

    fun shouldOfferBuyLinden(
        unaffordable: Boolean,
        insufficientBalanceError: Boolean,
        buyCurrencyUrl: String?,
    ): Boolean = !buyCurrencyUrl.isNullOrBlank() && (unaffordable || insufficientBalanceError)

    fun requiresVerifiedBalance(price: Int): Boolean = price > 0

    fun requiresVerifiedContents(saleType: Int): Boolean = saleType == SALE_TYPE_CONTENTS

    fun canConfirmPurchase(
        price: Int,
        saleType: Int,
        balance: Int?,
        contentsLoaded: Boolean,
        submitting: Boolean,
        guardrailBlocked: Boolean = false,
        requiresGuardrailAck: Boolean = false,
        guardrailAcknowledged: Boolean = false,
    ): Boolean {
        if (submitting) return false
        if (isUnaffordable(balance, price)) return false
        if (requiresVerifiedBalance(price) && balance == null) return false
        if (requiresVerifiedContents(saleType) && !contentsLoaded) return false
        if (guardrailBlocked) return false
        if (requiresGuardrailAck && !guardrailAcknowledged) return false
        return true
    }

    fun confirmBlockedReason(
        price: Int,
        saleType: Int,
        balance: Int?,
        contentsLoaded: Boolean,
        balanceError: String?,
        contentsError: String?,
    ): String? {
        if (isUnaffordable(balance, price)) return null
        if (requiresVerifiedBalance(price) && balance == null) {
            return if (balanceError != null) {
                "Unable to verify L$ balance before purchase."
            } else {
                "Waiting for L$ balance before purchase."
            }
        }
        if (requiresVerifiedContents(saleType) && !contentsLoaded) {
            return if (contentsError != null) {
                "Waiting for object contents before purchase."
            } else {
                "Waiting for object contents before purchase."
            }
        }
        return null
    }

    fun contentsSectionHeader(contentsCount: Int?, contentsError: String?): String = when {
        contentsCount != null -> if (contentsCount == 1) "Contents (1 item)" else "Contents ($contentsCount items)"
        contentsError != null -> "Contents (unavailable)"
        else -> "Contents (loading…)"
    }

    fun formatNextOwnerPerms(mask: Long): String {
        val parts = buildList {
            if ((mask and PERM_COPY) != 0L) add("Copy")
            if ((mask and PERM_MODIFY) != 0L) add("Modify")
            if ((mask and PERM_TRANSFER) != 0L) add("Transfer")
        }
        return if (parts.isEmpty()) "No transfer" else parts.joinToString(" · ")
    }

    fun deliverySummary(saleType: Int, objectName: String): String = when (saleType) {
        1 -> "Transfers original object in-world"
        3 -> "Delivers live to \"${objectName.ifBlank { "Purchased Contents" }}\" folder"
        else -> "Delivers live to Received Items folder"
    }
}

private fun taskItemIcon(assetType: Int): ImageVector = when (assetType) {
    0 -> Icons.Filled.Image
    1 -> Icons.Filled.Audiotrack
    3 -> Icons.Filled.Place
    5, 13 -> Icons.Filled.Checkroom
    6, 49 -> Icons.Filled.ViewInAr
    7 -> Icons.Filled.Description
    10 -> Icons.Filled.Code
    else -> Icons.Filled.Tune
}

/**
 * Dedicated Material 3 purchase preview modal shared by [WorldActionSheet] and [ObjectDetailsDialog].
 * Requests task inventory and live L$ balance on open, displays contained items with next-owner
 * permissions, blocks unaffordable purchases, and dispatches `ObjectBuy` via `buyObjectAsync`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObjectBuySheet(
    host: ViewerHost,
    hit: PickHit,
    props: ObjectInspectInfo,
    displayName: String,
    onDismiss: () -> Unit,
    onPurchased: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val context = LocalContext.current
    val resources = context.resources
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val scope = rememberCoroutineScope()
    val balance by session.balance.collectAsState()
    val taskInventories by session.taskInventories.collectAsState()
    val customGrids by host.customGrids.collectAsState()
    val ledgerNotices by host.lindenLedger.ledgerEntries.collectAsState()
    val spendGuardrails by host.lindenLedger.spendGuardrails.collectAsState()
    val activeGrid = remember(host.prefs.gridKey, customGrids) {
        Grid.byKey(host.prefs.gridKey, customGrids)
    }
    val buyCurrencyUrl = remember(activeGrid.buyCurrencyUrl) {
        BuyLandModalDefaults.validatedHttpsUrl(activeGrid.buyCurrencyUrl)
    }
    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    val contents = targetId?.let { taskInventories[it] }

    var submitting by remember(obj.localId) { mutableStateOf(false) }
    var feedbackError by remember(obj.localId) { mutableStateOf<String?>(null) }
    var insufficientBalanceError by remember(obj.localId) { mutableStateOf(false) }
    var loadAttempt by remember(obj.localId, targetId) { mutableIntStateOf(0) }
    var contentsError by remember(obj.localId, targetId) { mutableStateOf<String?>(null) }
    var balanceError by remember(obj.localId, targetId) { mutableStateOf<String?>(null) }
    var guardrailAcknowledged by remember(obj.localId, targetId, props.salePrice) { mutableStateOf(false) }

    LaunchedEffect(contents != null) {
        if (contents != null) contentsError = null
    }
    LaunchedEffect(balance != null) {
        if (balance != null) balanceError = null
    }

    LaunchedEffect(obj.localId, targetId, loadAttempt) {
        contentsError = null
        if (targetId == null) {
            contentsError = "Could not load object contents. Missing object identifier."
            return@LaunchedEffect
        }
        try {
            session.requestTaskInventory(obj.localId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            contentsError = e.message?.takeIf { it.isNotBlank() }
                ?: "Could not request object contents from simulator."
            return@LaunchedEffect
        }
        val loaded = withTimeoutOrNull(ObjectBuySheetLogic.LOAD_TIMEOUT_MS) {
            session.taskInventories.first { it.containsKey(targetId) }
        }
        if (loaded == null) {
            contentsError = "Could not load object contents. The simulator did not respond within 10 seconds."
        }
    }

    LaunchedEffect(obj.localId, loadAttempt) {
        balanceError = null
        try {
            session.refreshBalance()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (session.balance.value == null) {
                balanceError = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not refresh L$ balance from simulator."
            }
            return@LaunchedEffect
        }
        val loaded = withTimeoutOrNull(ObjectBuySheetLogic.LOAD_TIMEOUT_MS) {
            session.balance.first { it != null }
        }
        if (loaded == null) {
            balanceError = "Could not verify L$ balance. The simulator did not respond within 10 seconds."
        }
    }

    val price = props.salePrice.coerceAtLeast(0)
    val objectTitle = props.name.ifBlank { displayName }
    val guardrailEvaluation = remember(price, targetId, objectTitle, ledgerNotices, spendGuardrails) {
        LindenSpendGuardrailEvaluator.evaluate(
            amount = price,
            targetId = targetId,
            targetName = objectTitle,
            ledger = ledgerNotices,
            config = spendGuardrails,
        )
    }
    val remaining = ObjectBuySheetLogic.remainingBalance(balance, price)
    val unaffordable = ObjectBuySheetLogic.isUnaffordable(balance, price)
    val offerBuyLinden = ObjectBuySheetLogic.shouldOfferBuyLinden(
        unaffordable = unaffordable,
        insufficientBalanceError = insufficientBalanceError,
        buyCurrencyUrl = buyCurrencyUrl,
    )
    LaunchedEffect(balance, price) {
        if (!ObjectBuySheetLogic.isUnaffordable(balance, price)) {
            insufficientBalanceError = false
        }
    }
    val canConfirm = ObjectBuySheetLogic.canConfirmPurchase(
        price = price,
        saleType = props.saleType,
        balance = balance,
        contentsLoaded = contents != null,
        submitting = submitting,
        guardrailBlocked = guardrailEvaluation.isHardBlocked,
        requiresGuardrailAck = guardrailEvaluation.requiresExplicitConfirmation,
        guardrailAcknowledged = guardrailAcknowledged,
    )
    val blockedReason = ObjectBuySheetLogic.confirmBlockedReason(
        price = price,
        saleType = props.saleType,
        balance = balance,
        contentsLoaded = contents != null,
        balanceError = balanceError,
        contentsError = contentsError,
    )
    val priceFormatted = "L$${ObjectBuySheetLogic.formatLinden(price)}"
    val balanceFormatted = balance?.let { "L$${ObjectBuySheetLogic.formatLinden(it)}" } ?: "—"
    val remainingFormatted = remaining?.let {
        if (it < 0) "-L$${ObjectBuySheetLogic.formatLinden(-it)}" else "L$${ObjectBuySheetLogic.formatLinden(it)}"
    } ?: "—"

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = props.name.ifBlank { displayName },
        modifier = modifier.testTag("object_buy_sheet"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top Modal Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                ) {
                    Text(
                        text = props.name.ifBlank { displayName },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.linkpointHeading(),
                    )
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.commerce_object_buy_sale_type, props.saleTypeLabel),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = priceFormatted,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (unaffordable) cs.error else cs.primary,
                        )
                    }
                }
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("object_buy_close"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.commerce_object_buy_close_preview),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }

            // Compact Balance Strip
            HorizontalDivider(color = cs.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLow)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .linkpointPoliteStatus()
                    .testTag("object_buy_balance_strip"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.commerce_object_buy_your_balance_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = balanceFormatted,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.commerce_object_buy_remaining_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = remainingFormatted,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (unaffordable) cs.error else cs.primary,
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLow)
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("object_buy_daily_spend_summary"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                    style = MaterialTheme.typography.labelSmall,
                    color = if (guardrailEvaluation.exceedsDailyCap) cs.error else cs.onSurfaceVariant,
                )
            }
            HorizontalDivider(color = cs.outlineVariant)

            // Middle Section: Contents preview
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                val countLabel = when {
                    contents != null -> pluralStringResource(R.plurals.commerce_object_buy_contents_count, contents.size, contents.size)
                    contentsError != null -> stringResource(R.string.commerce_object_buy_contents_unavailable)
                    else -> stringResource(R.string.commerce_object_buy_contents_loading)
                }
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                HorizontalDivider(color = cs.outlineVariant)
                when {
                    contents == null && contentsError != null -> {
                        Surface(
                            color = cs.errorContainer.copy(alpha = 0.25f),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, cs.error.copy(alpha = 0.4f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                                .linkpointPoliteStatus()
                                .testTag("object_buy_contents_error"),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = cs.error,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = contentsError!!,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onErrorContainer,
                                    )
                                }
                                ThemedButton(
                                    onClick = { loadAttempt++ },
                                    border = BorderStroke(1.dp, cs.primary),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("object_buy_contents_retry"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_retry),
                                        color = cs.primary,
                                    )
                                }
                            }
                        }
                    }

                    contents == null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                        ) {
                            LinkpointLoadingState(
                                layout = LinkpointLoadingLayout.Inline,
                                size = 18.dp,
                                label = stringResource(R.string.commerce_object_buy_loading_contents),
                            )
                        }
                    }

                    contents.isEmpty() -> {
                        Text(
                            text = if (props.saleType == 3) {
                                stringResource(R.string.commerce_object_buy_no_contained_items)
                            } else {
                                stringResource(R.string.commerce_object_buy_no_extra_items)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 14.dp),
                        )
                    }

                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            contents.forEachIndexed { index, item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 56.dp)
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = cs.surfaceContainerHigh,
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = taskItemIcon(item.assetType),
                                                contentDescription = item.typeLabel,
                                                tint = cs.secondary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${item.typeLabel} · ${ObjectBuySheetLogic.formatNextOwnerPerms(item.nextOwnerMask)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (index < contents.lastIndex) {
                                    HorizontalDivider(color = cs.outlineVariant)
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = cs.outlineVariant)

                // Delivery Info Line
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Inventory2,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    val deliveryFolderName = props.name.ifBlank { displayName }
                        .ifBlank { stringResource(R.string.commerce_object_buy_purchased_contents_folder) }
                    Text(
                        text = when (props.saleType) {
                            1 -> stringResource(R.string.commerce_object_buy_delivery_original)
                            3 -> stringResource(R.string.commerce_object_buy_delivery_contents, deliveryFolderName)
                            else -> stringResource(R.string.commerce_object_buy_delivery_received_items)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }

                if (balance == null && balanceError != null) {
                    Surface(
                        color = cs.errorContainer.copy(alpha = 0.25f),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .linkpointPoliteStatus()
                            .testTag("object_buy_balance_error"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = cs.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = balanceError!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onErrorContainer,
                                )
                            }
                            ThemedButton(
                                onClick = { loadAttempt++ },
                                border = BorderStroke(1.dp, cs.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("object_buy_balance_retry"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(
                                    text = stringResource(R.string.action_retry),
                                    color = cs.primary,
                                )
                            }
                        }
                    }
                }

                if (unaffordable) {
                    Surface(
                        color = cs.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(layout.borderWidth, cs.error.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .linkpointPoliteStatus()
                            .testTag("object_buy_insufficient_balance"),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.commerce_object_buy_insufficient_balance,
                                    priceFormatted,
                                    balanceFormatted,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onErrorContainer,
                            )
                            if (offerBuyLinden && buyCurrencyUrl != null) {
                                ThemedButton(
                                    onClick = { launchValidatedHttpsUrl(context, buyCurrencyUrl) },
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("object_buy_buy_l_button"),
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
                    }
                }

                if (guardrailEvaluation.hasAnyAlert && !unaffordable) {
                    SpendGuardrailBanner(
                        evaluation = guardrailEvaluation,
                        paymentAmount = price,
                        acknowledged = guardrailAcknowledged,
                        onAcknowledgedChange = { guardrailAcknowledged = it },
                        bannerTestTag = "object_buy_guardrail_banner",
                        ackToggleTestTag = "object_buy_guardrail_ack_toggle",
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }

                feedbackError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .linkpointPoliteStatus(),
                    )
                    if (!unaffordable && offerBuyLinden && buyCurrencyUrl != null) {
                        ThemedButton(
                            onClick = { launchValidatedHttpsUrl(context, buyCurrencyUrl) },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("object_buy_buy_l_button"),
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
            }

            // Bottom Footer Bar
            blockedReason?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp)
                        .linkpointPoliteStatus()
                        .testTag("object_buy_confirm_guard_reason"),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = onDismiss,
                    enabled = !submitting,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("object_buy_cancel"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.commerce_object_buy_cancel))
                }
                ThemedButton(
                    onClick = {
                        if (!canConfirm) return@ThemedButton
                        submitting = true
                        feedbackError = null
                        insufficientBalanceError = false
                        scope.launch {
                            try {
                                when (
                                    val result = session.buyObjectAsync(
                                        localId = obj.localId,
                                        saleType = props.saleType,
                                        salePrice = price,
                                        objectName = props.name.ifBlank { displayName },
                                        objectId = targetId,
                                    )
                                ) {
                                    is BuyObjectResult.Sent -> {
                                        onPurchased(
                                            resources.getString(
                                                R.string.commerce_object_buy_purchased,
                                                props.name.ifBlank { displayName },
                                                priceFormatted,
                                            ),
                                        )
                                        onDismiss()
                                    }

                                    is BuyObjectResult.InsufficientBalance -> {
                                        insufficientBalanceError = true
                                        feedbackError = resources.getString(
                                            R.string.commerce_object_buy_insufficient_balance_short,
                                            result.balance,
                                            result.price,
                                        )
                                    }

                                    is BuyObjectResult.InvalidSale -> {
                                        feedbackError = result.reason
                                    }

                                    BuyObjectResult.Disconnected -> {
                                        feedbackError = resources.getString(R.string.commerce_object_buy_disconnected)
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                feedbackError = e.message ?: resources.getString(R.string.commerce_object_buy_failed)
                            } finally {
                                submitting = false
                            }
                        }
                    },
                    enabled = canConfirm,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primaryContainer,
                        contentColor = cs.onPrimaryContainer,
                    ),
                    modifier = Modifier
                        .weight(1.5f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("object_buy_confirm"),
                ) {
                    Text(
                        if (submitting) {
                            stringResource(R.string.commerce_object_buy_processing)
                        } else {
                            stringResource(R.string.commerce_object_buy_confirm, priceFormatted)
                        },
                    )
                }
            }
        }
    }
}
