package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheSummary
import app.linkpoint.core.login.SlurlParser
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.net.TelemetryEntry
import app.linkpoint.core.sim.LocalGridAccountInfo
import app.linkpoint.core.sim.LocalScenePrim
import app.linkpoint.viewer.CacheOperationState
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.LindenSpendGuardrailEvaluator
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.diagnostics.BugReportExporter
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure helper computing clamped `[0f, 1f]` prim usage ratio for [ParcelAdminScreen].
 */
internal fun computePrimUsageFraction(totalPrims: Int?, maxPrims: Int?): Float {
    if (totalPrims == null || maxPrims == null || maxPrims <= 0) return 0f
    return (totalPrims.toFloat() / maxPrims.toFloat()).coerceIn(0f, 1f)
}

internal fun filterTransactionNotices(
    notices: List<PaymentNotice>,
    subViewId: String,
): List<PaymentNotice> = when (subViewId) {
    "payments" -> notices.filter {
        it.direction == PaymentDirection.OUTGOING || it.direction == PaymentDirection.INCOMING
    }

    else -> notices
}

internal data class SessionTotals(
    val inflow: Int,
    val outflow: Int,
)

internal enum class TransactionsTimeWindow {
    SESSION,
    TODAY,
    DAYS_7,
    DAYS_30,
    ALL,
}

internal data class TopRecipientTotal(
    val name: String,
    val totalOutflow: Int,
    val count: Int,
)

internal object TransactionsLogic {
    const val LINDEX_BUY_URL = "https://secondlife.com/my/lindex/buy.php"

    private val csvFileDateFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    fun filterNotices(
        notices: List<PaymentNotice>,
        subView: String,
        query: String,
        timeWindow: TransactionsTimeWindow = TransactionsTimeWindow.ALL,
        sessionNoticeIds: Set<Long>? = null,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<PaymentNotice> {
        val q = query.trim()
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val cutoff7d = today.minusDays(6)
        val cutoff30d = today.minusDays(29)
        return notices.filter { notice ->
            val matchesWindow = when (timeWindow) {
                TransactionsTimeWindow.ALL -> true

                TransactionsTimeWindow.SESSION -> sessionNoticeIds == null || notice.id in sessionNoticeIds

                TransactionsTimeWindow.TODAY -> {
                    Instant.ofEpochMilli(notice.timestampMs).atZone(zoneId).toLocalDate() == today
                }

                TransactionsTimeWindow.DAYS_7 -> {
                    !Instant.ofEpochMilli(notice.timestampMs).atZone(zoneId).toLocalDate().isBefore(cutoff7d)
                }

                TransactionsTimeWindow.DAYS_30 -> {
                    !Instant.ofEpochMilli(notice.timestampMs).atZone(zoneId).toLocalDate().isBefore(cutoff30d)
                }
            }
            if (!matchesWindow) return@filter false
            val matchesTab = when (subView.lowercase(Locale.ROOT)) {
                "payments" -> notice.direction == PaymentDirection.OUTGOING
                "receipts" -> notice.direction == PaymentDirection.INCOMING
                else -> true
            }
            if (!matchesTab) return@filter false
            if (q.isEmpty()) {
                true
            } else {
                notice.targetName.contains(q, ignoreCase = true) ||
                    notice.description.contains(q, ignoreCase = true) ||
                    notice.simulatorMessage.contains(q, ignoreCase = true) ||
                    notice.id.toString().contains(q, ignoreCase = true) ||
                    (notice.ownerName?.contains(q, ignoreCase = true) == true)
            }
        }
    }

    fun computeTotals(notices: List<PaymentNotice>): SessionTotals {
        var inflow = 0
        var outflow = 0
        for (notice in notices) {
            if (notice.status == PaymentStatus.FAILED) continue
            when (notice.direction) {
                PaymentDirection.INCOMING -> inflow += notice.amount.coerceAtLeast(0)
                PaymentDirection.OUTGOING -> outflow += notice.amount.coerceAtLeast(0)
                PaymentDirection.SYSTEM -> Unit
            }
        }
        return SessionTotals(inflow = inflow, outflow = outflow)
    }

    fun computeTodayOutflow(
        notices: List<PaymentNotice>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Int = LindenSpendGuardrailEvaluator.computeTodayOutflow(notices, nowMs = nowMs, zoneId = zoneId)

    fun computeRollingDaysOutflow(
        notices: List<PaymentNotice>,
        days: Long,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Int {
        if (days <= 0L) return 0
        val cutoff = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().minusDays(days - 1L)
        var total = 0L
        for (notice in notices) {
            if (notice.direction != PaymentDirection.OUTGOING) continue
            if (notice.status == PaymentStatus.FAILED) continue
            val noticeDate = Instant.ofEpochMilli(notice.timestampMs).atZone(zoneId).toLocalDate()
            if (!noticeDate.isBefore(cutoff)) {
                total += notice.amount.coerceAtLeast(0).toLong()
            }
        }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun computeTopRecipients(
        notices: List<PaymentNotice>,
        limit: Int = 5,
    ): List<TopRecipientTotal> {
        if (limit <= 0) return emptyList()
        val totals = LinkedHashMap<String, Pair<Int, Int>>()
        val displayNames = HashMap<String, String>()
        for (notice in notices) {
            if (notice.direction != PaymentDirection.OUTGOING) continue
            if (notice.status == PaymentStatus.FAILED) continue
            val amt = notice.amount.coerceAtLeast(0)
            if (amt <= 0) continue
            val display = notice.targetName.trim().ifBlank { "—" }
            val key = display.lowercase(Locale.ROOT)
            displayNames.putIfAbsent(key, display)
            val prev = totals[key]
            totals[key] = if (prev == null) amt to 1 else (prev.first + amt) to (prev.second + 1)
        }
        return totals.entries
            .map { (key, agg) ->
                TopRecipientTotal(
                    name = displayNames[key] ?: key,
                    totalOutflow = agg.first,
                    count = agg.second,
                )
            }
            .sortedWith(compareByDescending<TopRecipientTotal> { it.totalOutflow }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(limit)
    }

    fun defaultCsvFilename(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val dateStr = Instant.ofEpochMilli(nowMs).atZone(zoneId).format(csvFileDateFmt)
        return "linkpoint-linden-ledger-$dateStr.csv"
    }

    fun formatReceiptText(
        notice: PaymentNotice,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val timeText = LocaleFormatters.formatLocalizedDateTime(
            timestampMs = notice.timestampMs,
            timeStyle = FormatStyle.MEDIUM,
            zoneId = zoneId,
            locale = locale,
        )
        val signedAmount = when (notice.direction) {
            PaymentDirection.OUTGOING -> "-L$ ${notice.amount}"
            PaymentDirection.INCOMING -> "+L$ ${notice.amount}"
            PaymentDirection.SYSTEM -> if (notice.amount > 0) "L$ ${notice.amount}" else "L$ —"
        }
        return buildString {
            appendLine("Transaction ID: ${notice.id}")
            appendLine("Counterparty: ${notice.targetName.ifBlank { "—" }}")
            appendLine("Amount: $signedAmount")
            appendLine("Status: ${notice.status.name}")
            appendLine("Timestamp: $timeText")
            notice.balanceAfter?.let { appendLine("Balance After: L$ $it") }
            val detail = notice.description.ifBlank { notice.simulatorMessage }
            if (detail.isNotBlank()) {
                appendLine("Details: $detail")
            }
        }.trimEnd()
    }
}

/**
 * Dedicated resident-facing L$ Transactions screen showing live L$ balance, `Send L$` / `Buy L$`
 * actions, `All`/`Payments`/`Receipts` sub-view filtering, session inflow/outflow summary,
 * search filtering, and itemized transaction receipt inspection.
 */
@Composable
fun TransactionsScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val balance by session.balance.collectAsState()
    val notices by host.lindenLedger.ledgerEntries.collectAsState()
    val sessionNoticeIds by host.lindenLedger.currentSessionNoticeIds.collectAsState()
    val spendGuardrails by host.lindenLedger.spendGuardrails.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_TRANSACTIONS] ?: "all"
    var activeWindow by remember { mutableStateOf(TransactionsTimeWindow.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var showRecipientPicker by remember { mutableStateOf(false) }
    var showGuardrailsDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var selectedReceipt by remember { mutableStateOf<PaymentNotice?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val filtered = remember(notices, activeSubView, activeWindow, sessionNoticeIds, searchQuery) {
        TransactionsLogic.filterNotices(
            notices = notices,
            subView = activeSubView,
            query = searchQuery,
            timeWindow = activeWindow,
            sessionNoticeIds = sessionNoticeIds,
        )
    }
    val totals = remember(filtered) { TransactionsLogic.computeTotals(filtered) }
    val todayOutflow = remember(notices) { TransactionsLogic.computeTodayOutflow(notices) }
    val sevenDayOutflow = remember(notices) { TransactionsLogic.computeRollingDaysOutflow(notices, days = 7L) }
    val topRecipients = remember(filtered) { TransactionsLogic.computeTopRecipients(filtered, limit = 3) }

    val lindexErrorText = stringResource(R.string.transactions_buy_lindex_error)
    val receiptCopiedText = stringResource(R.string.transactions_receipt_copied)
    val clearDoneText = stringResource(R.string.transactions_clear_history_done)
    val guardrailsSavedText = stringResource(R.string.transactions_guardrails_saved)

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val snapshot = filtered
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                SafDocumentWriter.writeStream(
                    context = ctx,
                    uri = uri,
                    openErrorMessage = ctx.getString(R.string.transactions_export_csv_open_error),
                ) { output ->
                    host.lindenLedger.exportCsv(snapshot, output)
                }
            }
            statusBanner = result.fold(
                onSuccess = { count ->
                    ctx.resources.getQuantityString(R.plurals.transactions_export_csv_success, count, count)
                },
                onFailure = { err ->
                    val reason = err.message?.takeIf { it.isNotBlank() }
                        ?: ctx.getString(R.string.transactions_export_csv_unknown_error)
                    ctx.getString(R.string.transactions_export_csv_failed, reason)
                },
            )
        }
    }

    LaunchedEffect(isConnected) {
        if (isConnected) {
            val _ = runConnectedSessionAction(session) {
                session.refreshBalance()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("transactions_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.dest_transactions_title),
            subtitle = stringResource(R.string.dest_transactions_subtitle),
            accentColor = cs.primary,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "transactions_reconnecting_banner")
            }
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth().testTag("transactions_subview_tabs"),
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                val tabs = listOf(
                    "all" to R.string.transactions_tab_all,
                    "payments" to R.string.transactions_tab_payments,
                    "receipts" to R.string.transactions_tab_receipts,
                )
                tabs.forEach { (id, labelRes) ->
                    ThemedChip(
                        selected = activeSubView == id,
                        onClick = { host.subViews.select(ScreenSubViewRegistry.SCREEN_TRANSACTIONS, id) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("transactions_tab_$id"),
                    )
                }
            }
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth().testTag("transactions_time_window_chips"),
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                val windows = listOf(
                    Triple(TransactionsTimeWindow.SESSION, R.string.transactions_window_session, "session"),
                    Triple(TransactionsTimeWindow.TODAY, R.string.transactions_window_today, "today"),
                    Triple(TransactionsTimeWindow.DAYS_7, R.string.transactions_window_7d, "7d"),
                    Triple(TransactionsTimeWindow.DAYS_30, R.string.transactions_window_30d, "30d"),
                    Triple(TransactionsTimeWindow.ALL, R.string.transactions_window_all, "all"),
                )
                windows.forEach { (window, labelRes, tagSuffix) ->
                    ThemedChip(
                        selected = activeWindow == window,
                        onClick = { activeWindow = window },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("transactions_window_$tagSuffix"),
                    )
                }
            }
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                                text = balance?.let { LocaleFormatters.formatLinden(it) } ?: "L$ —",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = cs.primary,
                                modifier = Modifier.testTag("transactions_balance_amount"),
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
                                .testTag("transactions_refresh_button"),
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedButton(
                            onClick = { showRecipientPicker = true },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("transactions_send_linden_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.transactions_send_linden))
                        }
                        ThemedButton(
                            onClick = {
                                val opened = runCatching {
                                    val intent = Intent(
                                        Intent.ACTION_VIEW,
                                        TransactionsLogic.LINDEX_BUY_URL.toUri(),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    ctx.startActivity(intent)
                                }.isSuccess
                                if (!opened) {
                                    statusBanner = lindexErrorText
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("transactions_buy_linden_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ShoppingCart,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.transactions_buy_linden))
                        }
                    }
                }
            }

            val compactCardPadding = PaddingValues(
                start = if (look.cardAccentBarWidth > 0.dp) 8.dp else 12.dp,
                end = 12.dp,
                top = 8.dp,
                bottom = 8.dp,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedCard(
                    accentBarColor = lp.ok,
                    contentPadding = compactCardPadding,
                    modifier = Modifier.weight(1f).testTag("transactions_session_inflow_card"),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.transactions_session_inflow),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = LocaleFormatters.formatLinden(totals.inflow, template = "+L$ %s"),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = lp.ok,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ThemedCard(
                    contentPadding = compactCardPadding,
                    modifier = Modifier.weight(1f).testTag("transactions_session_outflow_card"),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.transactions_session_outflow),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = LocaleFormatters.formatLinden(totals.outflow, template = "-L$ %s"),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedCard(
                    contentPadding = compactCardPadding,
                    modifier = Modifier.weight(1f).testTag("transactions_today_outflow_card"),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.transactions_today_outflow),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = LocaleFormatters.formatLinden(todayOutflow, template = "-L$ %s"),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ThemedCard(
                    contentPadding = compactCardPadding,
                    modifier = Modifier.weight(1f).testTag("transactions_7d_outflow_card"),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.transactions_7d_outflow),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = LocaleFormatters.formatLinden(sevenDayOutflow, template = "-L$ %s"),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (spendGuardrails.dailyCapLinden > 0) {
                val cap = spendGuardrails.dailyCapLinden
                val ratio = (todayOutflow.toFloat() / cap.toFloat()).coerceIn(0f, 1f)
                val overBy = (todayOutflow - cap).coerceAtLeast(0)
                ThemedCard(
                    accentBarColor = if (overBy > 0) cs.error else cs.primary,
                    contentPadding = compactCardPadding,
                    modifier = Modifier.fillMaxWidth().testTag("transactions_daily_budget_card"),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.transactions_daily_budget_title),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.transactions_daily_budget_progress, todayOutflow, cap),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = if (overBy > 0) cs.error else cs.onSurface,
                            )
                        }
                        ThemedLinearTrack(
                            progress = ratio,
                            fillColor = if (overBy > 0) cs.error else cs.primary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (overBy > 0) {
                            Text(
                                text = stringResource(R.string.transactions_daily_budget_over, overBy),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.error,
                            )
                        }
                    }
                }
            }

            if (topRecipients.isNotEmpty()) {
                ThemedCard(
                    contentPadding = compactCardPadding,
                    modifier = Modifier.fillMaxWidth().testTag("transactions_top_recipients_card"),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.transactions_top_recipients_title),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                        topRecipients.forEach { recipient ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${recipient.name} (${LocaleFormatters.formatInteger(recipient.count)})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = LocaleFormatters.formatLinden(recipient.totalOutflow, template = "-L$ %s"),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = cs.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth().testTag("transactions_ledger_actions"),
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                ThemedButton(
                    onClick = { showGuardrailsDialog = true },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("transactions_guardrails_button"),
                ) {
                    Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.transactions_guardrails_button))
                }
                ThemedButton(
                    enabled = filtered.isNotEmpty(),
                    onClick = { exportCsvLauncher.launch(TransactionsLogic.defaultCsvFilename()) },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("transactions_export_csv_button"),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.transactions_export_csv))
                }
                ThemedButton(
                    enabled = notices.isNotEmpty(),
                    onClick = { showClearConfirm = true },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("transactions_clear_history_button"),
                ) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.transactions_clear_history))
                }
            }

            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                label = { Text(stringResource(R.string.transactions_search_placeholder)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("transactions_search_input"),
            )

            statusBanner?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            if (filtered.isEmpty()) {
                LinkpointStateBlock(
                    kind = StateBlockKind.EMPTY,
                    title = stringResource(R.string.dest_transactions_title),
                    message = stringResource(
                        if (notices.isEmpty()) {
                            R.string.payment_notices_empty
                        } else {
                            R.string.transactions_no_matches
                        },
                    ),
                    icon = Icons.Filled.AccountBalanceWallet,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("transactions_empty_notices"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("transactions_notices_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.id }) { notice ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable(role = Role.Button) { selectedReceipt = notice }
                                .testTag("transactions_notice_row_${notice.id}"),
                        ) {
                            PaymentNoticeRow(
                                notice = notice,
                                okColor = lp.ok,
                                errColor = cs.error,
                                infoColor = lp.info,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRecipientPicker) {
        ResidentPickerDialog(
            target = null,
            requiresNoCopyConfirm = false,
            host = host,
            dialogTitleOverride = stringResource(R.string.transactions_select_recipient),
            onDismiss = { showRecipientPicker = false },
            onConfirmShare = { recipientId, recipientName ->
                showRecipientPicker = false
                host.openPaymentModal(PaymentTarget.Resident(recipientId, recipientName))
            },
        )
    }

    if (showGuardrailsDialog) {
        SpendGuardrailsConfigDialog(
            host = host,
            initialConfig = spendGuardrails,
            onDismiss = { showGuardrailsDialog = false },
            onSave = { updated ->
                host.updateLindenSpendGuardrails(updated)
                statusBanner = guardrailsSavedText
                showGuardrailsDialog = false
            },
        )
    }

    if (showClearConfirm) {
        ThemedAlertDialog(
            onDismissRequest = { showClearConfirm = false },
            shape = MaterialTheme.shapes.large,
            icon = { Icon(Icons.Filled.DeleteSweep, contentDescription = null, tint = cs.error) },
            title = { Text(stringResource(R.string.transactions_clear_history_title)) },
            text = { Text(stringResource(R.string.transactions_clear_history_message)) },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        showClearConfirm = false
                        scope.launch {
                            host.clearLindenLedger()
                            statusBanner = clearDoneText
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("transactions_clear_history_confirm_button"),
                ) {
                    Text(stringResource(R.string.transactions_clear_history_confirm))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { showClearConfirm = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.commerce_grid_search_cancel))
                }
            },
        )
    }

    selectedReceipt?.let { receipt ->
        val locale = Locale.getDefault()
        val formattedReceipt = remember(receipt, locale) {
            TransactionsLogic.formatReceiptText(receipt, locale = locale)
        }
        ThemedAlertDialog(
            onDismissRequest = { selectedReceipt = null },
            shape = MaterialTheme.shapes.large,
            icon = { Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = null, tint = cs.primary) },
            title = { Text(stringResource(R.string.transactions_receipt_title)) },
            text = {
                ThemedCard(
                    shape = look.tileShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = formattedReceipt,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurface,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipData.newPlainText("L$ Transaction Receipt", formattedReceipt).toClipEntry(),
                            )
                            statusBanner = receiptCopiedText
                            selectedReceipt = null
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("transactions_copy_receipt_button"),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.transactions_receipt_copy))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { selectedReceipt = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.uri_dialog_close))
                }
            },
        )
    }
}

/**
 * Unified resident-facing Teleport screen combining SLURL/coordinate input, recent teleport
 * history (`host.recentTeleportLocations`), teleport back/forward, and inventory landmarks.
 */
@Composable
fun TeleportScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val recentLocations by host.recentTeleportLocations.collectAsState()
    val teleportHistory by host.session.teleportHistory.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_TELEPORT] ?: "landmark"
    val scope = rememberCoroutineScope()
    var slurlInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(isConnected) {
        if (isConnected && statusText == disconnectedMsg) {
            statusText = null
        }
    }

    val landmarks = remember(inv.items) {
        inv.items.values
            .asSequence()
            .flatten()
            .filter { it.assetType == InventoryActionLogic.ASSET_LANDMARK && it.assetId != null }
            .sortedBy { it.name.lowercase() }
            .toList()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("teleport_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.dest_teleport_title),
            subtitle = stringResource(R.string.dest_teleport_subtitle),
            accentColor = cs.primary,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "teleport_reconnecting_banner")
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "slurl_input") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedTextField(
                            value = slurlInput,
                            onValueChange = {
                                slurlInput = it
                                statusText = null
                            },
                            label = { Text(stringResource(R.string.dest_teleport_slurl_label)) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .worldTextInputFocus(host.worldInput)
                                .testTag("teleport_slurl_input"),
                        )
                        ThemedButton(
                            enabled = isConnected && slurlInput.isNotBlank(),
                            onClick = {
                                val raw = slurlInput.trim()
                                val parsed = SlurlParser.parseUrl(raw)
                                if (parsed != null) {
                                    scope.launch {
                                        if (runConnectedSessionAction(
                                                host.session,
                                                disconnectedMsg,
                                                { statusText = it },
                                            ) {
                                                host.session.teleport(
                                                    parsed.region,
                                                    parsed.x.toFloat(),
                                                    parsed.y.toFloat(),
                                                    parsed.z.toFloat(),
                                                )
                                            }
                                        ) {
                                            statusText = parsed.toDisplayLabel()
                                        }
                                    }
                                } else {
                                    val parts = raw.split('/').map { it.trim() }.filter { it.isNotEmpty() }
                                    val region = parts.firstOrNull().orEmpty()
                                    if (region.isNotEmpty()) {
                                        val x = parts.getOrNull(1)?.toFloatOrNull() ?: 128f
                                        val y = parts.getOrNull(2)?.toFloatOrNull() ?: 128f
                                        val z = parts.getOrNull(3)?.toFloatOrNull() ?: 25f
                                        scope.launch {
                                            if (runConnectedSessionAction(
                                                    host.session,
                                                    disconnectedMsg,
                                                    { statusText = it },
                                                ) {
                                                    host.session.teleport(region, x, y, z)
                                                }
                                            ) {
                                                statusText = "$region (${x.roundToInt()}, ${y.roundToInt()}, ${z.roundToInt()})"
                                            }
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("teleport_go_button"),
                        ) {
                            Icon(Icons.Filled.Explore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.dest_teleport_go))
                        }
                    }
                    statusText?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .linkpointPoliteStatus(),
                        )
                    }
                }

                if (teleportHistory.canGoBack || teleportHistory.canGoForward) {
                    item(key = "tp_back_forward") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedButton(
                                onClick = {
                                    val _ = runConnectedSessionAction(
                                        host.session,
                                        disconnectedMsg,
                                        { statusText = it },
                                    ) {
                                        host.session.teleportBack()
                                    }
                                },
                                enabled = isConnected && teleportHistory.canGoBack,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.shell_root_tp_back))
                            }
                            ThemedButton(
                                onClick = {
                                    val _ = runConnectedSessionAction(
                                        host.session,
                                        disconnectedMsg,
                                        { statusText = it },
                                    ) {
                                        host.session.teleportForward()
                                    }
                                },
                                enabled = isConnected && teleportHistory.canGoForward,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.shell_root_tp_forward))
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }

                if (activeSubView == "history") {
                    item(key = "recent_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("teleport_history_section"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedSectionTitle(stringResource(R.string.dest_teleport_recent_heading, recentLocations.size))
                            if (recentLocations.isNotEmpty()) {
                                ThemedButton(
                                    onClick = { host.clearRecentTeleportLocations() },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("teleport_clear_recent_button"),
                                    variant = ThemedButtonVariant.TEXT,
                                ) {
                                    Text(stringResource(R.string.dest_teleport_clear_history))
                                }
                            }
                        }
                    }

                    if (recentLocations.isEmpty()) {
                        item(key = "recent_empty") {
                            Text(
                                text = stringResource(R.string.dest_teleport_recent_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(recentLocations, key = { "recent_${it.regionName}_${it.x}_${it.y}_${it.z}_${it.timestampMs}" }) { entry ->
                            SafeListItem(
                                leadingContent = {
                                    Icon(Icons.Filled.History, contentDescription = null, tint = cs.primary)
                                },
                                headlineContent = {
                                    Text(entry.regionName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(
                                        "${entry.x.roundToInt()}, ${entry.y.roundToInt()}, ${entry.z.roundToInt()}",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(enabled = isConnected, role = Role.Button) {
                                        host.teleportToHistoryLocation(entry)
                                        statusText = entry.regionName
                                    }
                                    .testTag("teleport_recent_item"),
                            )
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                } else {
                    item(key = "landmarks_header") {
                        ThemedSectionTitle(
                            title = stringResource(R.string.dest_teleport_landmarks_heading, landmarks.size),
                            modifier = Modifier.testTag("teleport_landmarks_section"),
                        )
                    }

                    if (landmarks.isEmpty()) {
                        item(key = "landmarks_empty") {
                            Text(
                                text = stringResource(R.string.dest_teleport_landmarks_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(landmarks, key = { "lm_${it.id}" }) { lm ->
                            SafeListItem(
                                leadingContent = {
                                    Icon(Icons.Filled.Place, contentDescription = null, tint = cs.secondary)
                                },
                                headlineContent = {
                                    Text(lm.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    if (lm.description.isNotBlank()) {
                                        Text(lm.description, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(enabled = isConnected, role = Role.Button) {
                                        lm.assetId?.let { assetId ->
                                            if (runConnectedSessionAction(
                                                    host.session,
                                                    disconnectedMsg,
                                                    { statusText = it },
                                                ) {
                                                    host.session.teleportToLandmark(assetId, lm.name)
                                                }
                                            ) {
                                                statusText = lm.name
                                            }
                                        }
                                    }
                                    .testTag("teleport_landmark_item"),
                            )
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated developer screen for hosting the local single-region sandbox backed by
 * [app.linkpoint.viewer.LocalGridRuntime] and [app.linkpoint.viewer.LocalGridService],
 * organized into the five canonical `OFFLINE_GRID` sub-views (`STATUS`, `ACCOUNT`, `OAR`, `ASSETS`, `CACHE`).
 */
@Composable
fun OfflineGridScreen(
    modifier: Modifier = Modifier,
    host: ViewerHost? = null,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val subViewSelections = host?.subViews?.activeSubViews?.collectAsState()?.value.orEmpty()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_OFFLINE_GRID] ?: "status"
    val localStatus by LocalGridRuntime.status.collectAsState()
    val activeGridCacheKey = host?.activeGridCacheKey?.collectAsState()?.value ?: "—"
    val activeGridLabel = host?.activeGridDisplayLabel?.collectAsState()?.value ?: activeGridCacheKey
    val cacheOverview = host?.cacheOverview?.collectAsState()?.value
    val cacheOperationState = host?.cacheOperationState?.collectAsState()?.value ?: CacheOperationState.Idle
    val isCacheBusy = cacheOperationState is CacheOperationState.Running
    val customGrids = host?.customGrids?.collectAsState()?.value.orEmpty()
    val statusLabel = when (val st = localStatus) {
        is LocalGridStatus.Hosting -> "Running (${st.loginUrl})"
        is LocalGridStatus.Starting -> "Starting"
        is LocalGridStatus.Failed -> "Failed (${st.message})"
        is LocalGridStatus.Stopped -> "Stopped"
    }

    var localAccounts by remember { mutableStateOf<List<LocalGridAccountInfo>>(emptyList()) }
    var firstNameInput by remember { mutableStateOf("") }
    var lastNameInput by remember { mutableStateOf("Resident") }
    var passwordInput by remember { mutableStateOf("") }
    var resetTarget by remember { mutableStateOf<LocalGridAccountInfo?>(null) }
    var resetPasswordInput by remember { mutableStateOf("") }
    var accountNotice by remember { mutableStateOf<String?>(null) }

    var oarWorking by remember { mutableStateOf(false) }
    var oarNotice by remember { mutableStateOf<String?>(null) }

    var scenePrims by remember { mutableStateOf<List<LocalScenePrim>>(emptyList()) }
    var assetQuery by remember { mutableStateOf("") }
    var pendingClearBucket by remember { mutableStateOf<CacheBucket?>(null) }
    var confirmClearCurrentGrid by remember { mutableStateOf(false) }
    var pendingClearGrid by remember { mutableStateOf<GridCacheSummary?>(null) }

    val importOarLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        oarWorking = true
        oarNotice = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        LocalGridRuntime.importOar(input)
                    } ?: error("Unable to open selected OAR archive")
                }
            }
            oarWorking = false
            result.fold(
                onSuccess = { imported ->
                    scenePrims = LocalGridRuntime.sceneObjects()
                    oarNotice = "Imported ${imported.prims.size} prims (${imported.assetEntryCount} archive entries) from ${imported.regionName}."
                },
                onFailure = { err ->
                    oarNotice = "OAR import failed: ${err.message ?: "unknown error"}"
                },
            )
        }
    }

    val exportOarLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/gzip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        oarWorking = true
        oarNotice = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                SafDocumentWriter.writeStream(
                    context = ctx,
                    uri = uri,
                    openErrorMessage = "Unable to open destination OAR file",
                ) { output ->
                    LocalGridRuntime.exportOar(output)
                }
            }
            oarWorking = false
            result.fold(
                onSuccess = { exported ->
                    oarNotice = "Exported ${exported.primCount} prims (${AssetCacheManager.formatBytes(exported.bytesWritten)})."
                },
                onFailure = { err ->
                    oarNotice = "OAR export failed: ${err.message ?: "unknown error"}"
                },
            )
        }
    }

    LaunchedEffect(activeSubView, localStatus) {
        when (activeSubView) {
            "account" -> {
                localAccounts = withContext(Dispatchers.IO) {
                    LocalGridRuntime.listAccounts(ctx.filesDir)
                }
            }

            "assets" -> {
                scenePrims = LocalGridRuntime.sceneObjects()
            }

            "cache" -> {
                host?.refreshCacheOverview()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("offline_grid_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("offline_grid_tab_$activeSubView"),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (activeSubView) {
                "account" -> {
                    item(key = "offline_grid_account") {
                        ThemedToolPanel(
                            title = stringResource(R.string.dest_offline_grid_account_title),
                            subtitle = stringResource(R.string.dest_offline_grid_account_subtitle),
                            accentColor = cs.primary,
                        ) {
                            val hosting = localStatus as? LocalGridStatus.Hosting
                            Text(
                                text = if (hosting != null) {
                                    stringResource(R.string.dest_offline_grid_account_login_url, hosting.loginUrl)
                                } else {
                                    stringResource(R.string.dest_offline_grid_account_not_running)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hosting != null) cs.primary else cs.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedTextField(
                                    value = firstNameInput,
                                    onValueChange = { firstNameInput = it },
                                    label = { Text(stringResource(R.string.offline_grid_first_name)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).testTag("offline_grid_first_name_input"),
                                )
                                ThemedTextField(
                                    value = lastNameInput,
                                    onValueChange = { lastNameInput = it },
                                    label = { Text(stringResource(R.string.offline_grid_last_name)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).testTag("offline_grid_last_name_input"),
                                )
                            }
                            ThemedTextField(
                                value = passwordInput,
                                onValueChange = { passwordInput = it },
                                label = { Text(stringResource(R.string.offline_grid_password)) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("offline_grid_password_input"),
                            )
                            ThemedButton(
                                enabled = firstNameInput.isNotBlank() && lastNameInput.isNotBlank(),
                                onClick = {
                                    val first = firstNameInput.trim()
                                    val last = lastNameInput.trim()
                                    val pwd = passwordInput.ifBlank { null }
                                    scope.launch {
                                        val created = withContext(Dispatchers.IO) {
                                            runCatching {
                                                LocalGridRuntime.createAccount(ctx.filesDir, first, last, pwd)
                                            }
                                        }
                                        created.fold(
                                            onSuccess = { acc ->
                                                localAccounts = withContext(Dispatchers.IO) {
                                                    LocalGridRuntime.listAccounts(ctx.filesDir)
                                                }
                                                firstNameInput = ""
                                                passwordInput = ""
                                                accountNotice = "Saved local account ${acc.fullName}."
                                            },
                                            onFailure = { err ->
                                                accountNotice = "Could not create account: ${err.message ?: "invalid input"}"
                                            },
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("offline_grid_create_account_button"),
                            ) {
                                Icon(Icons.Filled.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.offline_grid_create_account_btn))
                            }
                            accountNotice?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.primary,
                                    modifier = Modifier.linkpointPoliteStatus(),
                                )
                            }
                            HorizontalDivider(color = cs.outlineVariant)
                            if (localAccounts.isEmpty()) {
                                LinkpointStateBlock(
                                    kind = StateBlockKind.EMPTY,
                                    title = stringResource(R.string.dest_offline_grid_account_title),
                                    message = stringResource(R.string.offline_grid_accounts_empty),
                                    icon = Icons.Filled.PersonAdd,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                localAccounts.forEach { acc ->
                                    SafeListItem(
                                        headlineContent = { Text(acc.fullName, fontWeight = FontWeight.SemiBold) },
                                        supportingContent = {
                                            Text(
                                                text = if (acc.hasCustomPassword) "Password protected · ${acc.id}" else acc.id.toString(),
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        trailingContent = {
                                            ThemedButton(
                                                onClick = {
                                                    resetTarget = acc
                                                    resetPasswordInput = ""
                                                },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                variant = ThemedButtonVariant.OUTLINED,
                                            ) {
                                                Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(R.string.offline_grid_reset_password_btn))
                                            }
                                        },
                                    )
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                            resetTarget?.let { target ->
                                ThemedCard(
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "${stringResource(R.string.offline_grid_reset_password_btn)}: ${target.fullName}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        ThemedTextField(
                                            value = resetPasswordInput,
                                            onValueChange = { resetPasswordInput = it },
                                            label = { Text(stringResource(R.string.offline_grid_new_password)) },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ThemedButton(
                                                enabled = resetPasswordInput.isNotBlank(),
                                                onClick = {
                                                    val newPwd = resetPasswordInput
                                                    scope.launch {
                                                        val updated = withContext(Dispatchers.IO) {
                                                            runCatching {
                                                                LocalGridRuntime.resetPassword(
                                                                    ctx.filesDir,
                                                                    target.firstName,
                                                                    target.lastName,
                                                                    newPwd,
                                                                )
                                                            }
                                                        }
                                                        updated.fold(
                                                            onSuccess = { acc ->
                                                                localAccounts = withContext(Dispatchers.IO) {
                                                                    LocalGridRuntime.listAccounts(ctx.filesDir)
                                                                }
                                                                accountNotice = "Updated password for ${acc.fullName}."
                                                                resetTarget = null
                                                                resetPasswordInput = ""
                                                            },
                                                            onFailure = { err ->
                                                                accountNotice = "Password reset failed: ${err.message ?: "error"}"
                                                            },
                                                        )
                                                    }
                                                },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            ) {
                                                Text(stringResource(R.string.offline_grid_reset_password_btn))
                                            }
                                            ThemedButton(
                                                onClick = { resetTarget = null },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.uri_dialog_close))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                "oar" -> {
                    item(key = "offline_grid_oar") {
                        ThemedToolPanel(
                            title = stringResource(R.string.dest_offline_grid_oar_title),
                            subtitle = stringResource(R.string.dest_offline_grid_oar_subtitle),
                            accentColor = cs.primary,
                        ) {
                            Text(
                                text = stringResource(R.string.dest_offline_grid_oar_runtime_status, statusLabel),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(R.string.dest_offline_grid_oar_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            if (oarWorking) {
                                SkeletonDetail(
                                    contentDescription = stringResource(R.string.offline_grid_oar_working),
                                    modifier = Modifier.fillMaxWidth().testTag("offline_grid_oar_loading"),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedButton(
                                    enabled = !oarWorking,
                                    onClick = {
                                        importOarLauncher.launch(arrayOf("application/gzip", "application/x-gzip", "application/octet-stream", "*/*"))
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("offline_grid_oar_import_button"),
                                ) {
                                    Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.offline_grid_oar_import_btn))
                                }
                                ThemedButton(
                                    enabled = !oarWorking,
                                    onClick = {
                                        exportOarLauncher.launch("linkpoint-local-region.oar")
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("offline_grid_oar_export_button"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Icon(Icons.Filled.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.offline_grid_oar_export_btn))
                                }
                            }
                            oarNotice?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.primary,
                                    modifier = Modifier.linkpointPoliteStatus(),
                                )
                            }
                        }
                    }
                }

                "assets" -> {
                    item(key = "offline_grid_assets") {
                        val liveSceneCount = host?.session?.scene?.snapshot()?.size ?: 0
                        val filteredPrims = remember(scenePrims, assetQuery) {
                            val q = assetQuery.trim()
                            if (q.isEmpty()) {
                                scenePrims
                            } else {
                                scenePrims.filter { p ->
                                    p.name.contains(q, ignoreCase = true) ||
                                        p.localId.toString().contains(q)
                                }
                            }
                        }
                        ThemedToolPanel(
                            title = stringResource(R.string.dest_offline_grid_assets_title),
                            subtitle = stringResource(R.string.dest_offline_grid_assets_subtitle),
                            accentColor = cs.primary,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.dest_offline_grid_assets_scene_count,
                                        maxOf(scenePrims.size, liveSceneCount),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                ThemedButton(
                                    onClick = { scenePrims = LocalGridRuntime.sceneObjects() },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.offline_grid_assets_refresh))
                                }
                            }
                            ThemedTextField(
                                value = assetQuery,
                                onValueChange = { assetQuery = it },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                label = { Text(stringResource(R.string.offline_grid_assets_search)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("offline_grid_assets_filter"),
                            )
                            if (filteredPrims.isEmpty()) {
                                LinkpointStateBlock(
                                    kind = StateBlockKind.EMPTY,
                                    title = stringResource(R.string.dest_offline_grid_assets_title),
                                    message = stringResource(R.string.offline_grid_assets_empty),
                                    icon = Icons.Filled.Inventory2,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                filteredPrims.forEach { prim ->
                                    SafeListItem(
                                        headlineContent = { Text(prim.name, fontWeight = FontWeight.Medium) },
                                        supportingContent = {
                                            Text(
                                                text = "ID ${prim.localId} · (${prim.x.roundToInt()}, ${prim.y.roundToInt()}, ${prim.z.roundToInt()}) · scale ${prim.sx}×${prim.sy}×${prim.sz}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            )
                                        },
                                    )
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }

                "cache" -> {
                    item(key = "offline_grid_cache") {
                        val useExternal = host?.hasExternalCacheDir == true && cacheOverview?.externalLocation == true
                        val storageLabel = stringResource(
                            if (useExternal) {
                                R.string.dest_offline_grid_cache_external
                            } else {
                                R.string.dest_offline_grid_cache_internal
                            },
                        )
                        ThemedToolPanel(
                            title = stringResource(R.string.dest_offline_grid_cache_title),
                            subtitle = stringResource(R.string.dest_offline_grid_cache_subtitle),
                            accentColor = cs.primary,
                        ) {
                            CacheOperationStatusBanner(state = cacheOperationState)
                            Text(
                                text = stringResource(R.string.dest_offline_grid_cache_location, storageLabel),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(R.string.dest_offline_grid_cache_key, activeGridCacheKey),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            val buckets = cacheOverview?.buckets.orEmpty()
                            if (buckets.isEmpty()) {
                                LinkpointStateBlock(
                                    kind = StateBlockKind.EMPTY,
                                    title = stringResource(R.string.dest_offline_grid_cache_title),
                                    message = stringResource(R.string.dest_offline_grid_cache_subtitle),
                                    icon = Icons.Filled.Storage,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                buckets.forEach { stat ->
                                    SafeListItem(
                                        headlineContent = { Text(stat.bucket.label, fontWeight = FontWeight.Medium) },
                                        supportingContent = {
                                            Text(
                                                text = "${AssetCacheManager.formatBytes(stat.bytesUsed)} / ${AssetCacheManager.formatBytes(stat.limitBytes)} · ${stat.entryCount} entries",
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        },
                                        trailingContent = {
                                            ThemedButton(
                                                enabled = host != null && !isCacheBusy && stat.bytesUsed > 0L,
                                                onClick = { pendingClearBucket = stat.bucket },
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("offline_grid_clear_bucket_${stat.bucket.dirName}"),
                                                variant = ThemedButtonVariant.OUTLINED,
                                            ) {
                                                Text(stringResource(R.string.offline_grid_cache_clear_bucket))
                                            }
                                        },
                                    )
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                                }
                                ThemedButton(
                                    enabled = host != null && !isCacheBusy,
                                    onClick = { confirmClearCurrentGrid = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("offline_grid_clear_all_caches_button"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.offline_grid_cache_clear_all))
                                }
                            }
                            val gridEntries = cacheOverview?.gridEntries.orEmpty()
                            if (gridEntries.isNotEmpty()) {
                                HorizontalDivider(color = cs.outlineVariant)
                                Text(
                                    text = stringResource(R.string.offline_grid_cached_grids_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                gridEntries.forEach { entry ->
                                    val gridLabel = remember(entry.gridKey, customGrids, host) {
                                        host?.resolveGridDisplayLabel(entry.gridKey) ?: entry.gridKey
                                    }
                                    val formattedSize = AssetCacheManager.formatBytes(entry.bytesUsed)
                                    SafeListItem(
                                        headlineContent = {
                                            Text(
                                                text = gridLabel,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        supportingContent = {
                                            Text(
                                                text = if (entry.isActive) {
                                                    stringResource(
                                                        R.string.offline_grid_cached_grids_active_summary,
                                                        formattedSize,
                                                    )
                                                } else {
                                                    formattedSize
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (entry.isActive) cs.primary else cs.onSurfaceVariant,
                                            )
                                        },
                                        trailingContent = {
                                            ThemedButton(
                                                enabled = host != null && !isCacheBusy,
                                                onClick = { pendingClearGrid = entry },
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("offline_grid_clear_grid_${entry.gridKey}"),
                                                variant = ThemedButtonVariant.OUTLINED,
                                            ) {
                                                Text(stringResource(R.string.offline_grid_cache_clear_bucket))
                                            }
                                        },
                                    )
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }

                else -> {
                    item(key = "offline_grid_panel") {
                        LocalRegionSettingsPanel(accentColor = cs.primary)
                    }
                }
            }
        }
    }

    pendingClearBucket?.let { bucket ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_cache_confirm_clear_bucket_title, bucket.label),
            message = stringResource(R.string.settings_cache_confirm_clear_bucket_message, bucket.label),
            confirmLabel = stringResource(R.string.settings_cache_settings_clear),
            onConfirm = {
                pendingClearBucket = null
                host?.clearCacheBucket(bucket)
            },
            onDismiss = { pendingClearBucket = null },
            confirmTestTag = "offline_grid_clear_bucket_confirm",
            dismissTestTag = "offline_grid_clear_bucket_dismiss",
        )
    }

    if (confirmClearCurrentGrid) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_cache_settings_clear_current_grid_title, activeGridLabel),
            message = stringResource(
                R.string.settings_cache_settings_clear_current_grid_body,
                activeGridLabel,
                AssetCacheManager.formatBytes(cacheOverview?.activeGridBytesUsed ?: 0L),
            ),
            confirmLabel = stringResource(R.string.settings_cache_settings_clear_grid_confirm),
            onConfirm = {
                confirmClearCurrentGrid = false
                host?.clearAllCaches()
            },
            onDismiss = { confirmClearCurrentGrid = false },
            confirmTestTag = "offline_grid_clear_all_confirm",
            dismissTestTag = "offline_grid_clear_all_dismiss",
        )
    }

    pendingClearGrid?.let { target ->
        val targetLabel = remember(target.gridKey, customGrids, host) {
            host?.resolveGridDisplayLabel(target.gridKey) ?: target.gridKey
        }
        val formattedSize = AssetCacheManager.formatBytes(target.bytesUsed)
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_cache_settings_clear_current_grid_title, targetLabel),
            message = if (target.isActive) {
                stringResource(
                    R.string.settings_cache_settings_clear_current_grid_body,
                    targetLabel,
                    formattedSize,
                )
            } else {
                stringResource(
                    R.string.settings_cache_cached_grids_clear_inactive_body,
                    targetLabel,
                    formattedSize,
                )
            },
            confirmLabel = stringResource(R.string.settings_cache_settings_clear_grid_confirm),
            onConfirm = {
                pendingClearGrid = null
                host?.clearGridCache(target.gridKey)
            },
            onDismiss = { pendingClearGrid = null },
            confirmTestTag = "offline_grid_clear_grid_confirm",
            dismissTestTag = "offline_grid_clear_grid_dismiss",
        )
    }
}

internal enum class GridConsoleSeverity {
    INFO,
    WARN,
    ERROR,
}

internal data class GridConsoleCounts(
    val entries: Int,
    val warnings: Int,
    val errors: Int,
)

internal object GridConsoleLogic {
    fun classifySeverity(entry: TelemetryEntry): GridConsoleSeverity {
        val codeUpper = entry.code.uppercase()
        val catUpper = entry.category.uppercase()
        val msgUpper = entry.message.uppercase()
        return when {
            codeUpper.contains("ERROR") ||
                codeUpper.contains("FATAL") ||
                codeUpper.contains("FAIL") ||
                codeUpper.contains("EXHAUSTED") ||
                codeUpper.contains("CRASH") ||
                catUpper.contains("ERROR") -> GridConsoleSeverity.ERROR

            codeUpper.contains("WARN") ||
                codeUpper.contains("RETRY") ||
                codeUpper.contains("TIMEOUT") ||
                codeUpper.contains("OFFLINE") ||
                msgUpper.contains("WARN") -> GridConsoleSeverity.WARN

            else -> GridConsoleSeverity.INFO
        }
    }

    fun summarize(logs: List<TelemetryEntry>): GridConsoleCounts {
        var warnings = 0
        var errors = 0
        for (entry in logs) {
            when (classifySeverity(entry)) {
                GridConsoleSeverity.WARN -> warnings++
                GridConsoleSeverity.ERROR -> errors++
                GridConsoleSeverity.INFO -> Unit
            }
        }
        return GridConsoleCounts(
            entries = logs.size,
            warnings = warnings,
            errors = errors,
        )
    }

    fun filterLogs(
        logs: List<TelemetryEntry>,
        activeSubView: String,
        query: String,
    ): List<TelemetryEntry> {
        val errorsOnly = activeSubView.equals("errors", ignoreCase = true)
        val q = query.trim()
        return logs.filter { log ->
            if (errorsOnly && classifySeverity(log) != GridConsoleSeverity.ERROR) {
                return@filter false
            }
            if (q.isEmpty()) {
                true
            } else {
                log.code.contains(q, ignoreCase = true) ||
                    log.category.contains(q, ignoreCase = true) ||
                    log.message.contains(q, ignoreCase = true) ||
                    (log.details?.entries?.any { (k, v) -> k.contains(q, ignoreCase = true) || v.contains(q, ignoreCase = true) } == true)
            }
        }
    }

    fun formatLogsForExport(logs: List<TelemetryEntry>): String = logs.joinToString("\n") { log ->
        val level = classifySeverity(log).name
        "[${log.timestamp}] [$level] [${log.code}] ${log.message}${log.details?.let { " $it" } ?: ""}"
    }

    fun exportLogsToDownloads(
        context: Context,
        content: String,
        fileName: String = "grid-console-${System.currentTimeMillis()}.log",
    ): String {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/${BugReportExporter.DOWNLOADS_SUBFOLDER}"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val insertedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore declined creating $fileName in Downloads.")
        try {
            resolver.openOutputStream(insertedUri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: throw IOException("Could not open Downloads output stream for $fileName.")
            val publishValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            return "$relativePath/$fileName"
        } catch (t: Throwable) {
            val _ = runCatching { resolver.delete(insertedUri, null, null) }
            throw t
        }
    }

    suspend fun runDownloadExport(
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        export: () -> String,
        formatSuccess: (String) -> String,
        formatFailure: (String) -> String,
    ): String {
        val result = withContext(ioDispatcher) {
            runCatching { export() }
        }
        result.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
        }
        return result.fold(
            onSuccess = { exportedPath -> formatSuccess(exportedPath) },
            onFailure = { error ->
                val reason = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Unknown error"
                formatFailure(reason)
            },
        )
    }
}

/**
 * Dedicated developer Grid Console screen displaying live telemetry logs from
 * `host.errorRecoveryManager.telemetryLogs` with `ALL`/`ERRORS` sub-view filtering,
 * severity counters (`ENTRIES`, `WARN`, `ERRORS`), and `COPY`, `DOWNLOAD`, and `CLEAR` actions.
 */
@Composable
fun GridConsoleScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val telemetryLogs by host.errorRecoveryManager.telemetryLogs.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_GRID_CONSOLE] ?: "all"
    var filterQuery by remember { mutableStateOf("") }
    var actionNotice by remember { mutableStateOf<String?>(null) }

    val counts = remember(telemetryLogs) { GridConsoleLogic.summarize(telemetryLogs) }
    val filtered = remember(telemetryLogs, activeSubView, filterQuery) {
        GridConsoleLogic.filterLogs(telemetryLogs, activeSubView, filterQuery)
    }

    val warnBadgeFg = ColorContrast.bestOnColor(
        container = lp.warn,
        preferred = cs.onPrimaryContainer,
        alternate = cs.scrim,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    val errorBadgeBg = if (counts.errors > 0) cs.error else cs.surfaceContainerHigh
    val errorBadgeFg = if (counts.errors > 0) {
        ColorContrast.bestOnColor(
            container = cs.error,
            preferred = cs.onError,
            alternate = cs.scrim,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
    } else {
        cs.onSurfaceVariant
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("grid_console_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.dest_grid_console_title),
            subtitle = pluralStringResource(R.plurals.dest_grid_console_subtitle, filtered.size, filtered.size),
            accentColor = cs.primary,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
        ) {
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) {
                Surface(
                    shape = look.badgeShape,
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.testTag("grid_console_entries_counter"),
                ) {
                    Text(
                        text = stringResource(R.string.dest_grid_console_entries_count, counts.entries),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Surface(
                    shape = look.badgeShape,
                    color = lp.warn,
                    modifier = Modifier.testTag("grid_console_warn_counter"),
                ) {
                    Text(
                        text = stringResource(R.string.dest_grid_console_warn_count, counts.warnings),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = warnBadgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Surface(
                    shape = look.badgeShape,
                    color = errorBadgeBg,
                    modifier = Modifier.testTag("grid_console_errors_counter"),
                ) {
                    Text(
                        text = stringResource(R.string.dest_grid_console_errors_count, counts.errors),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = errorBadgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            ThemedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                label = { Text(stringResource(R.string.dest_grid_console_filter_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("grid_console_filter_input"),
            )

            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                val copiedNoticeTemplate = pluralStringResource(R.plurals.dest_grid_console_copied_notice, filtered.size, filtered.size)
                val clearedNoticeText = stringResource(R.string.dest_grid_console_cleared_notice)
                ThemedButton(
                    enabled = filtered.isNotEmpty(),
                    onClick = {
                        val text = GridConsoleLogic.formatLogsForExport(filtered)
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipData.newPlainText("Grid Console Logs", text).toClipEntry(),
                            )
                            actionNotice = copiedNoticeTemplate
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_console_copy_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.dest_grid_console_copy))
                }
                ThemedButton(
                    enabled = filtered.isNotEmpty(),
                    onClick = {
                        val text = GridConsoleLogic.formatLogsForExport(filtered)
                        scope.launch {
                            actionNotice = GridConsoleLogic.runDownloadExport(
                                export = { GridConsoleLogic.exportLogsToDownloads(context, text) },
                                formatSuccess = { exportedPath ->
                                    context.getString(R.string.dest_grid_console_downloaded_notice, exportedPath)
                                },
                                formatFailure = { reason ->
                                    context.getString(R.string.dest_grid_console_download_failed_notice, reason)
                                },
                            )
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_console_download_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.dest_grid_console_download))
                }
                ThemedButton(
                    enabled = telemetryLogs.isNotEmpty(),
                    onClick = {
                        host.errorRecoveryManager.clearTelemetry()
                        actionNotice = clearedNoticeText
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_console_clear_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.dest_grid_console_clear))
                }
            }

            actionNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("grid_console_action_notice"),
                )
            }

            ThemedCard(
                containerColor = cs.background,
                contentColor = lp.ok,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(
                                if (activeSubView == "errors") {
                                    R.string.dest_grid_console_errors_empty
                                } else {
                                    R.string.dest_grid_console_empty
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("grid_console_empty"),
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp)
                            .testTag("grid_console_log_list"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filtered, key = { it.id }) { log ->
                            val severity = GridConsoleLogic.classifySeverity(log)
                            val rowColor = when (severity) {
                                GridConsoleSeverity.ERROR -> cs.error
                                GridConsoleSeverity.WARN -> lp.warn
                                GridConsoleSeverity.INFO -> lp.ok
                            }
                            Text(
                                text = "[${severity.name}] [${log.code}] ${log.message}${log.details?.let { " $it" } ?: ""}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = rowColor,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
