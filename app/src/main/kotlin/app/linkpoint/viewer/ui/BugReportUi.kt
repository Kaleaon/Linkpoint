package app.linkpoint.viewer.ui

import android.content.ClipData
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.diagnostics.GitHubBugReportBuilder
import app.linkpoint.core.diagnostics.MeshAssetDiagnosticReport
import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.diagnostics.SceneMeshScanSummary
import app.linkpoint.core.model.SimStatsFreshness
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.diagnostics.BugReportExporter
import app.linkpoint.viewer.diagnostics.BugReportSaveResult
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedStatusBadge
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.SnapshotCapture
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val reportTimeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private fun formatReportTime(ms: Long): String = runCatching {
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(reportTimeFmt)
}.getOrDefault("$ms")

/**
 * Automatically displayed on LoginScreen (and at startup) whenever an unacknowledged fatal JVM crash
 * or Android 11+ native/ANR crash was captured from the previous launch. Styled natively across all
 * 8 Linkpoint Layout Packs and 41 Ktheme palettes with a prominent one-tap "Send bug report" button
 * that opens a pre-filled GitHub issue on `Kaleaon/Linkpoint-Android`.
 */
@Composable
fun CrashDetectedDialog(
    host: ViewerHost,
    reportOverride: BugReport? = null,
) {
    val crash by host.bugReporter.pendingCrashPrompt.collectAsState()
    val endpoint by host.bugReporter.uploadEndpoint.collectAsState()
    val uploadingReports by host.bugReporter.uploadingReports.collectAsState()
    val report = reportOverride ?: crash ?: return
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val scope = rememberCoroutineScope()
    var notes by remember(report.id) { mutableStateOf(report.userNotes) }
    var showTrace by remember(report.id) { mutableStateOf(false) }
    var saveNotice by remember(report.id) { mutableStateOf<String?>(null) }
    var pendingSafExport by remember(report.id) { mutableStateOf<BugReportSaveResult.NeedsDocumentPicker?>(null) }
    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BugReportExporter.MARKDOWN_MIME_TYPE),
    ) { uri ->
        val pending = pendingSafExport
        pendingSafExport = null
        if (uri != null && pending != null) {
            when (val res = BugReportExporter.writeToDocumentUri(ctx, uri, pending.content, pending.suggestedFileName)) {
                is BugReportSaveResult.Saved -> {
                    saveNotice = "Saved to ${res.locationLabel}"
                    host.bugReporter.markReviewed(report.id)
                }

                is BugReportSaveResult.Failed -> saveNotice = "Could not save report: ${res.reason}"

                is BugReportSaveResult.NeedsDocumentPicker -> Unit
            }
        }
    }
    val githubPreview = remember(report, notes) {
        GitHubBugReportBuilder.build(report = report, additionalNotes = notes)
    }

    Dialog(onDismissRequest = { host.bugReporter.dismissCrashPrompt(report.id) }) {
        ThemedToolPanel(
            title = "Previous Crash Detected",
            subtitle = "${report.severity.label} · ${formatReportTime(report.timestampMs)}",
            accentColor = cs.error,
            onClose = { host.bugReporter.dismissCrashPrompt(report.id) },
            scrollableBody = true,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .semantics { paneTitle = "Previous crash detected" }
                .testTag("crash_detected_dialog"),
        ) {
            Text(
                text = report.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = cs.onSurface,
            )
            Text(
                text = stringResource(R.string.shell_bug_report_linkpoint_crashed_during_your_previous),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            ThemedTextField(
                value = notes,
                onValueChange = { notes = it.take(1000) },
                label = { Text(stringResource(R.string.shell_bug_report_what_were_you_doing_optional)) },
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("crash_dialog_notes_input"),
            )
            ThemedButton(
                onClick = { showTrace = !showTrace },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("crash_dialog_toggle_trace"),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(if (showTrace) "Hide Sanitized Stack Trace" else "Inspect Sanitized Stack Trace")
            }
            if (showTrace) {
                Surface(
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = report.stackTrace.ifBlank { report.message },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        ),
                        color = cs.onSurface,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            val crashHasScene = report.sceneReportMarkdown.isNotBlank()
            val crashHasSnap = !report.snapshotFileName.isNullOrBlank() || !report.snapshotThumbnailDataUri.isNullOrBlank()
            if (crashHasScene || crashHasSnap) {
                val crashAttachments = buildList {
                    if (crashHasScene) add("Full 3D Scene (${report.sceneDrawnCount}/${report.sceneObjectCount} objs)")
                    if (crashHasSnap) add("Snapshot (${report.snapshotWidthPx}x${report.snapshotHeightPx})")
                }.joinToString(" · ")
                Text(
                    text = stringResource(R.string.shell_bug_report_included_diagnostics, crashAttachments),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    modifier = Modifier.testTag("crash_dialog_attachments_info"),
                )
            }
            if (githubPreview.isTruncated) {
                Text(
                    text = stringResource(R.string.shell_bug_report_long_stack_trace_will_be),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.tertiary,
                    modifier = Modifier.testTag("crash_dialog_truncation_notice"),
                )
            }
            ThemedButton(
                onClick = {
                    host.bugReporter.sendBugReportToGitHub(
                        ctx = ctx,
                        report = report,
                        additionalNotes = notes,
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = cs.onError,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Send bug report to GitHub" }
                    .testTag("crash_dialog_send_github"),
            ) {
                Icon(Icons.Filled.BugReport, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.shell_bug_report_send_bug_report), fontWeight = FontWeight.SemiBold)
            }
            if (AutoBugReporter.isValidEndpoint(endpoint)) {
                ThemedButton(
                    enabled = !uploadingReports,
                    onClick = {
                        if (notes.isNotBlank()) host.bugReporter.updateUserNotes(report.id, notes)
                        scope.launch {
                            val res = host.bugReporter.uploadReportByIdNow(report.id)
                            saveNotice = res.message
                            if (res.uploaded) {
                                host.bugReporter.dismissCrashPrompt(report.id)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.secondary,
                        contentColor = cs.onSecondary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = "Send crash report to reporting endpoint" }
                        .testTag("crash_dialog_upload"),
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (uploadingReports) "Sending to Endpoint..." else "Send to Reporting Endpoint",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            ThemedButton(
                onClick = {
                    val res = host.bugReporter.saveReportToDownloads(
                        ctx = ctx,
                        report = report,
                        additionalNotes = notes,
                        markAsReviewed = false,
                    )
                    when (res) {
                        is BugReportSaveResult.Saved -> {
                            saveNotice = "Saved to ${res.locationLabel}"
                        }

                        is BugReportSaveResult.NeedsDocumentPicker -> {
                            pendingSafExport = res
                            createDocLauncher.launch(res.suggestedFileName)
                        }

                        is BugReportSaveResult.Failed -> {
                            saveNotice = "Save failed: ${res.reason}"
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Save crash report to Downloads folder" }
                    .testTag("crash_dialog_save_downloads"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Download, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.shell_bug_report_save_to_downloads))
            }
            saveNotice?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = extra.ok,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }
            ThemedButton(
                onClick = {
                    if (notes.isNotBlank()) host.bugReporter.updateUserNotes(report.id, notes)
                    val latest = host.bugReporter.reports.value.firstOrNull { it.id == report.id } ?: report
                    host.bugReporter.shareReport(ctx, latest)
                    host.bugReporter.dismissCrashPrompt(report.id)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("crash_dialog_share"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Share, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.shell_bug_report_share))
            }
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
            ) {
                ThemedButton(
                    onClick = {
                        if (notes.isNotBlank()) host.bugReporter.updateUserNotes(report.id, notes)
                        val latest = host.bugReporter.reports.value.firstOrNull { it.id == report.id } ?: report
                        host.bugReporter.copyReportToClipboard(ctx, latest)
                        host.bugReporter.dismissCrashPrompt(report.id)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("crash_dialog_copy"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.shell_bug_report_copy_markdown))
                }
                ThemedButton(
                    onClick = { host.bugReporter.dismissCrashPrompt(report.id) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = "Dismiss crash report prompt" }
                        .testTag("crash_dialog_dismiss"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.shell_bug_report_not_now))
                }
            }
        }
    }
}

/**
 * Post-crash alert banner shown directly on the Login Screen when a crash was captured from a
 * previous run, giving the resident a one-tap "Send Bug Report" button to report the issue to
 * GitHub or re-open the crash details popup.
 */
@Composable
fun PostCrashLoginBanner(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val pendingCrash by host.bugReporter.pendingCrashPrompt.collectAsState()
    val allReports by host.bugReporter.reports.collectAsState()
    val endpoint by host.bugReporter.uploadEndpoint.collectAsState()
    val uploadingReports by host.bugReporter.uploadingReports.collectAsState()
    val crashReport = pendingCrash ?: remember(allReports) {
        allReports.firstOrNull {
            (it.severity == BugReportSeverity.FATAL_CRASH || it.severity == BugReportSeverity.NATIVE_OR_ANR) &&
                it.status == BugReportStatus.PENDING
        }
    } ?: return

    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val scope = rememberCoroutineScope()
    var saveNotice by remember(crashReport.id) { mutableStateOf<String?>(null) }
    var pendingSafExport by remember(crashReport.id) { mutableStateOf<BugReportSaveResult.NeedsDocumentPicker?>(null) }
    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BugReportExporter.MARKDOWN_MIME_TYPE),
    ) { uri ->
        val pending = pendingSafExport
        pendingSafExport = null
        if (uri != null && pending != null) {
            when (val res = BugReportExporter.writeToDocumentUri(ctx, uri, pending.content, pending.suggestedFileName)) {
                is BugReportSaveResult.Saved -> saveNotice = "Saved to ${res.locationLabel}"
                is BugReportSaveResult.Failed -> saveNotice = "Could not save report: ${res.reason}"
                is BugReportSaveResult.NeedsDocumentPicker -> Unit
            }
        }
    }

    ThemedToolPanel(
        title = "Crash Detected — Send Bug Report",
        subtitle = "${crashReport.severity.label} · ${formatReportTime(crashReport.timestampMs)}",
        accentColor = cs.error,
        onClose = { host.bugReporter.dismissCrashPrompt(crashReport.id) },
        modifier = modifier.testTag("login_post_crash_banner"),
    ) {
        Text(
            text = crashReport.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = cs.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .linkpointAssertiveAlert(
                    announcement = "Crash detected from previous session: ${crashReport.title}",
                )
                .testTag("login_post_crash_alert"),
        )
        Text(
            text = stringResource(R.string.shell_bug_report_a_sanitized_crash_report_is),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        ThemedFlowActionRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            ThemedButton(
                onClick = { host.bugReporter.sendBugReportToGitHub(ctx, crashReport) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = cs.onError,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Send bug report to GitHub" }
                    .testTag("login_banner_send_bug_report_button"),
            ) {
                Icon(Icons.Filled.BugReport, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.shell_bug_report_send_bug_report))
            }
            ThemedButton(
                onClick = {
                    when (val res = host.bugReporter.saveReportToDownloads(ctx, crashReport, markAsReviewed = false)) {
                        is BugReportSaveResult.Saved -> saveNotice = "Saved to ${res.locationLabel}"

                        is BugReportSaveResult.NeedsDocumentPicker -> {
                            pendingSafExport = res
                            createDocLauncher.launch(res.suggestedFileName)
                        }

                        is BugReportSaveResult.Failed -> saveNotice = "Save failed: ${res.reason}"
                    }
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Save crash report to Downloads folder" }
                    .testTag("login_banner_save_downloads_button"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Download, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.shell_bug_report_save))
            }
            ThemedButton(
                onClick = { host.bugReporter.reopenCrashPrompt(crashReport.id) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("login_review_crash_button"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.shell_bug_report_details))
            }
        }
        if (AutoBugReporter.isValidEndpoint(endpoint)) {
            ThemedButton(
                enabled = !uploadingReports,
                onClick = {
                    scope.launch {
                        val res = host.bugReporter.uploadReportByIdNow(crashReport.id)
                        saveNotice = res.message
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.secondary,
                    contentColor = cs.onSecondary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Send crash report to reporting endpoint" }
                    .testTag("login_banner_send_endpoint_button"),
            ) {
                Icon(Icons.Filled.CloudUpload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (uploadingReports) "Sending to Endpoint..." else "Send to Reporting Endpoint",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        saveNotice?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.labelSmall,
                color = extra.ok,
                modifier = Modifier.linkpointPoliteStatus(),
            )
        }
    }
}

/**
 * Matches a diagnostic report's [gridName] against a `SCREEN_DIAGNOSTICS` sub-view profile
 * (`agni` for Main Grid or `aditi` for Beta Grid).
 */
internal fun matchesDiagnosticsGridProfile(
    gridName: String,
    profileId: String?,
): Boolean {
    val normalizedProfile = profileId?.trim()?.lowercase()
    if (normalizedProfile.isNullOrEmpty()) return true
    val normalizedGrid = gridName.trim().lowercase()
    val isAditi = normalizedGrid.contains("aditi") || normalizedGrid.contains("beta")
    return when (normalizedProfile) {
        "aditi" -> isAditi
        "agni" -> !isAditi
        else -> true
    }
}

/**
 * Full Diagnostics, Mobile `.filamat` Shader Status, and Automatic Bug Reporting console.
 * Adapts to all 6 Linkpoint Layout Packs via [ThemedToolPanel] and [ThemedSectionTitle].
 */
@Composable
fun DiagnosticsAndBugReportsContent(
    host: ViewerHost,
    gridProfileFilter: String? = null,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val scope = rememberCoroutineScope()
    val session = host.session
    val connState by session.state.collectAsState()
    val region by session.region.collectAsState()
    val caps by session.capabilities.collectAsState()
    val simTelemetry by session.simTelemetry.collectAsState()
    // C.17: age must advance even when no new sample arrives, so live flips to stale.
    var telemetryNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            telemetryNowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1_000L)
        }
    }
    val clipboard = LocalClipboard.current
    val reports by host.bugReporter.reports.collectAsState()
    val autoCapture by host.bugReporter.autoCaptureEnabled.collectAsState()
    val autoUpload by host.bugReporter.autoUploadEnabled.collectAsState()
    val autoSaveDownloads by host.bugReporter.autoSaveToDownloadsEnabled.collectAsState()
    val uploadingReports by host.bugReporter.uploadingReports.collectAsState()
    val lastUploadSummary by host.bugReporter.lastUploadSummary.collectAsState()
    val lastDownloadsExport by host.bugReporter.lastDownloadsExport.collectAsState()
    val savedEndpoint by host.bugReporter.uploadEndpoint.collectAsState()
    val cachedViewportSnap by host.lastCapturedSnapshot.collectAsState()
    val materialRecords by MobileMaterialCompiler.records.collectAsState()

    var endpointDraft by remember(savedEndpoint) { mutableStateOf(savedEndpoint) }
    var manualTitle by remember { mutableStateOf("") }
    var manualNotes by remember { mutableStateOf("") }
    var includeFull3dScene by remember { mutableStateOf(true) }
    var includeSnapshotAttachment by remember { mutableStateOf(true) }
    var pickedSnapshot by remember { mutableStateOf<CapturedSnapshot?>(null) }
    var submittingManualReport by remember { mutableStateOf(false) }
    var severityFilter by remember { mutableStateOf<BugReportSeverity?>(null) }
    var expandedReportId by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var cacheBytes by remember { mutableLongStateOf(MobileMaterialCompiler.cacheSizeBytes(ctx)) }
    var showClearShaderCacheConfirm by remember { mutableStateOf(false) }
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    var pendingSafExport by remember { mutableStateOf<BugReportSaveResult.NeedsDocumentPicker?>(null) }
    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BugReportExporter.MARKDOWN_MIME_TYPE),
    ) { uri ->
        val pending = pendingSafExport
        pendingSafExport = null
        if (uri != null && pending != null) {
            statusNotice = when (val res = BugReportExporter.writeToDocumentUri(ctx, uri, pending.content, pending.suggestedFileName)) {
                is BugReportSaveResult.Saved -> "Saved bug report to ${res.locationLabel}"
                is BugReportSaveResult.Failed -> "Failed saving bug report: ${res.reason}"
                is BugReportSaveResult.NeedsDocumentPicker -> null
            }
        }
    }
    val pickSnapshotLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = SnapshotCapture.loadSnapshotFromUri(ctx, uri)
                if (loaded != null) {
                    pickedSnapshot = loaded
                    includeSnapshotAttachment = true
                    statusNotice = "Attached snapshot (${loaded.width}x${loaded.height}) to bug report."
                } else {
                    statusNotice = "Could not load selected image."
                }
            }
        }
    }

    fun handleDownloadsResult(result: BugReportSaveResult) {
        when (result) {
            is BugReportSaveResult.Saved -> statusNotice = "Saved to ${result.locationLabel}"

            is BugReportSaveResult.NeedsDocumentPicker -> {
                pendingSafExport = result
                createDocLauncher.launch(result.suggestedFileName)
            }

            is BugReportSaveResult.Failed -> statusNotice = "Downloads export failed: ${result.reason}"
        }
    }

    val activeSnapshot = pickedSnapshot ?: if (includeSnapshotAttachment) cachedViewportSnap else null

    val profileReports = remember(reports, gridProfileFilter) {
        reports.filter { matchesDiagnosticsGridProfile(it.gridName, gridProfileFilter) }
    }
    val pendingCount = remember(profileReports) { profileReports.count { it.status == BugReportStatus.PENDING } }
    val sentCount = remember(profileReports) { profileReports.count { it.status == BugReportStatus.SENT } }
    val failedCount = remember(profileReports) { profileReports.count { it.status == BugReportStatus.FAILED } }

    val filteredReports = remember(profileReports, severityFilter) {
        if (severityFilter == null) profileReports else profileReports.filter { it.severity == severityFilter }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 780.dp)
                .testTag("diagnostics_bug_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "live_sim_telemetry") {
                val fpsText = simTelemetry.simFps?.let { LocaleFormatters.formatDecimal(it, decimals = 1) } ?: "—"
                val dilationText = simTelemetry.timeDilation?.let { LocaleFormatters.formatDecimal(it, decimals = 2) } ?: "—"
                val liveRtt = simTelemetry.pingRttMs ?: session.currentCircuit?.lastPingRttMs?.takeIf { it >= 0L }
                val pingText = liveRtt?.let { "$it ms" } ?: "—"
                val liveLoss = if (simTelemetry.hasLiveSample) {
                    simTelemetry.packetLossRatio
                } else {
                    session.currentCircuit?.packetLossRatio ?: 0f
                }
                val lossText = LocaleFormatters.formatDecimal((liveLoss * 100f).coerceIn(0f, 100f), decimals = 1, template = "%s%%")
                // C.17: absent/stale figures never default healthy and never take ok colour;
                // threshold colouring is suspended unless the sample is live.
                val freshness = simTelemetry.freshness(telemetryNowMs)
                val isLive = freshness == SimStatsFreshness.LIVE
                val fpsHealthy = isLive && (simTelemetry.simFps?.let { it >= 35f } ?: false)
                val dilationHealthy = isLive && (simTelemetry.timeDilation?.let { it >= 0.85f } ?: false)
                val pingHealthy = isLive && (liveRtt?.let { it <= 250L } ?: false)
                val lossHealthy = isLive && liveLoss <= 0.02f
                val mutedAccent = cs.onSurfaceVariant
                val freshnessSubtitle = when (freshness) {
                    SimStatsFreshness.LIVE ->
                        "SIMSTATS·LIVE · ${simTelemetry.ageLabel(telemetryNowMs)} · source: SimStats from ${region?.name ?: "unknown"}"
                    SimStatsFreshness.STALE ->
                        "SIMSTATS·STALE (last-known) · last update ${simTelemetry.lastUpdateLabel() ?: "unknown"} · ${simTelemetry.ageLabel(telemetryNowMs)} · source: SimStats from ${region?.name ?: "unknown"}"
                    SimStatsFreshness.NO_SAMPLE ->
                        "SIMSTATS·NO SAMPLE · source: unknown"
                }
                val telemetryCopiedMsg = stringResource(R.string.diagnostics_telemetry_copied)

                ThemedToolPanel(
                    title = stringResource(R.string.diagnostics_live_telemetry_title),
                    subtitle = freshnessSubtitle,
                    accentColor = cs.primary,
                    modifier = Modifier.testTag("diagnostics_live_telemetry_panel"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TelemetryMetricTile(
                            label = stringResource(R.string.diagnostics_sim_fps_label),
                            value = fpsText,
                            accent = if (!isLive) mutedAccent else if (fpsHealthy) extra.ok else extra.warn,
                            modifier = Modifier.weight(1f).testTag("diagnostics_metric_fps"),
                        )
                        TelemetryMetricTile(
                            label = stringResource(R.string.diagnostics_time_dilation_label),
                            value = dilationText,
                            accent = if (!isLive) mutedAccent else if (dilationHealthy) extra.ok else extra.warn,
                            modifier = Modifier.weight(1f).testTag("diagnostics_metric_dilation"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TelemetryMetricTile(
                            label = stringResource(R.string.diagnostics_ping_rtt_label),
                            value = pingText,
                            accent = if (!isLive) mutedAccent else if (pingHealthy) cs.primary else extra.warn,
                            modifier = Modifier.weight(1f).testTag("diagnostics_metric_ping"),
                        )
                        TelemetryMetricTile(
                            label = stringResource(R.string.diagnostics_packet_loss_label),
                            value = lossText,
                            accent = if (!isLive) mutedAccent else if (lossHealthy) extra.ok else cs.error,
                            modifier = Modifier.weight(1f).testTag("diagnostics_metric_loss"),
                        )
                    }
                    ThemedButton(
                        onClick = {
                            val snapshot = simTelemetry.copy(
                                pingRttMs = liveRtt,
                                packetLossRatio = liveLoss,
                            ).formatSnapshotWithFreshness(region?.name, System.currentTimeMillis())
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText("Linkpoint Telemetry", snapshot).toClipEntry(),
                                )
                                statusNotice = telemetryCopiedMsg
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("diagnostics_copy_telemetry_btn"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.diagnostics_copy_telemetry))
                    }
                }
            }

            item(key = "session_diagnostics") {
                val context = LocalContext.current
                val appVersion = remember(context) { app.linkpoint.viewer.AppVersion.read(context) }
                val profileLabel = when (gridProfileFilter?.lowercase()) {
                    "aditi" -> "Aditi (Beta Grid)"
                    "agni" -> "Agni (Main Grid)"
                    else -> null
                }
                ThemedToolPanel(
                    title = if (profileLabel != null) "Session Diagnostics · $profileLabel" else "Session Diagnostics",
                    subtitle = "${connState.name} · ${region?.name ?: "No region"}",
                    modifier = Modifier.testTag(
                        if (gridProfileFilter != null) {
                            "diagnostics_profile_${gridProfileFilter.lowercase()}"
                        } else {
                            "diagnostics_session_panel"
                        },
                    ),
                ) {
                    if (profileLabel != null) {
                        Text(
                            text = "Environment Profile: $profileLabel · ${profileReports.size} matching report${if (profileReports.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                        )
                    }
                    Text(stringResource(R.string.shell_bug_report_viewer, app.linkpoint.core.ViewerIdentity.CHANNEL, appVersion.versionName, appVersion.versionCode), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.shell_bug_report_circuit, session.currentCircuit?.remote ?: "—"), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.shell_bug_report_region_handle, region?.name ?: "—", region?.handle ?: "—"), style = MaterialTheme.typography.bodySmall)
                    Text(
                        stringResource(R.string.shell_bug_report_capabilities, caps.size, if (caps.isEmpty()) "none loaded" else caps.keys.sorted().take(10).joinToString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            item(key = "mobile_filamat_status") {
                ThemedToolPanel(
                    title = "Mobile Filament Shaders (.filamat)",
                    subtitle = "filamat-android ${MobileMaterialCompiler.FILAMENT_VERSION} · Cache ${cacheBytes / 1024} KB",
                    accentColor = cs.secondary,
                ) {
                    Text(
                        stringResource(R.string.shell_bug_report_custom_mat_shaders_compile_natively),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    if (materialRecords.isEmpty()) {
                        Text(
                            stringResource(R.string.shell_bug_report_enter_the_3d_world_tab),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (rec in materialRecords) {
                                val hasError = rec.error != null
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics(
                                            mergeDescendants = true,
                                            properties = AccessibleControlsDefaults.buildStatusSemantics(
                                                label = rec.name,
                                                state = if (hasError) "Error: ${rec.error}" else "Compiled OK",
                                            ),
                                        ),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ThemedStatusBadge(
                                        label = if (hasError) "Error" else "OK",
                                        icon = if (hasError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                                        tone = if (hasError) StatusBadgeTone.ERROR else StatusBadgeTone.POSITIVE,
                                        stateDescriptionText = if (hasError) "Shader error" else "Compiled OK",
                                    )
                                    Text(
                                        text = rec.name,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                        color = if (hasError) cs.error else cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${rec.source} · ${rec.sizeBytes / 1024} KB · ${rec.compileMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasError) cs.error else cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    ThemedButton(
                        onClick = { showClearShaderCacheConfirm = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("filamat_clear_cache_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.shell_bug_report_clear_mobile_filamat_shader_cache))
                    }
                }
            }

            item(key = "mesh_asset_integrity_scanner") {
                MeshAssetIntegrityScannerPanel(
                    host = host,
                    onStatusNotice = { statusNotice = it },
                )
            }

            item(key = "bug_reporting_settings") {
                ThemedToolPanel(
                    title = "Automatic Bug Reporting",
                    subtitle = "${profileReports.size} captured · $pendingCount pending · $sentCount sent · $failedCount failed",
                    accentColor = cs.primary,
                ) {
                    ThemedSwitchRow(
                        title = "Automatic Crash, ANR & Error Capture",
                        summary = "Captures uncaught exceptions, Android 11+ native/ANR exits, coroutine failures, and shader errors automatically.",
                        checked = autoCapture,
                        onCheckedChange = { host.bugReporter.setAutoCaptureEnabled(it) },
                        modifier = Modifier.testTag("bug_auto_capture_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = "Auto-Save Reports to Downloads",
                        summary = "Automatically saves sanitized Markdown copies to Downloads/Linkpoint when crashes or errors are captured (Android 10+).",
                        checked = autoSaveDownloads,
                        onCheckedChange = { host.bugReporter.setAutoSaveToDownloadsEnabled(it) },
                        modifier = Modifier.testTag("bug_auto_save_downloads_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = "Auto-Upload to Logging / Reporting Endpoint",
                        summary = "Automatically POSTs sanitized Schema v1 JSON bug reports in the background at launch, after capture, on login, and when connectivity returns.",
                        checked = autoUpload,
                        onCheckedChange = { host.bugReporter.setAutoUploadEnabled(it) },
                        modifier = Modifier.testTag("bug_auto_upload_switch"),
                    )
                    Text(
                        text = if (host.bugReporter.hasConfiguredAppKey) {
                            "Ingest key: configured via build config."
                        } else {
                            "Ingest key: not configured in this build — reports stay queued safely on device."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                    val isInvalidEndpoint =
                        endpointDraft.isNotBlank() && !AutoBugReporter.isValidEndpoint(endpointDraft)
                    val endpointError =
                        if (isInvalidEndpoint) {
                            stringResource(R.string.shell_bug_report_endpoint_must_be_a_valid)
                        } else {
                            null
                        }
                    ThemedTextField(
                        value = endpointDraft,
                        onValueChange = { endpointDraft = it },
                        label = { Text(stringResource(R.string.shell_bug_report_bug_collector_https_endpoint)) },
                        placeholder = { Text(AutoBugReporter.DEFAULT_ENDPOINT) },
                        singleLine = true,
                        isError = isInvalidEndpoint,
                        errorMessage = endpointError,
                        supportingText = {
                            if (endpointError != null) {
                                Text(
                                    text = endpointError,
                                    modifier = Modifier.linkpointPoliteStatus(),
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bug_endpoint_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedButton(
                            onClick = {
                                if (endpointDraft.isBlank() || AutoBugReporter.isValidEndpoint(endpointDraft)) {
                                    host.bugReporter.setUploadEndpoint(endpointDraft)
                                    statusNotice = if (endpointDraft.isBlank()) "Upload endpoint cleared." else "Saved bug reporting endpoint."
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("bug_save_endpoint"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.shell_bug_report_save_endpoint))
                        }
                        ThemedButton(
                            onClick = {
                                host.bugReporter.captureEvent(
                                    severity = BugReportSeverity.NON_FATAL_ERROR,
                                    title = "Diagnostic test bug report",
                                    message = "Triggered manually from Diagnostics to verify automatic bug capture and sanitization.",
                                    details = "test_token=secret12345 user=pilot@example.com host=10.24.0.8",
                                )
                                statusNotice = "Captured sanitized test bug report."
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("bug_test_capture"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.BugReport, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.shell_bug_report_test_capture))
                        }
                    }
                    if (AutoBugReporter.isValidEndpoint(savedEndpoint)) {
                        ThemedButton(
                            enabled = !uploadingReports && (pendingCount + failedCount) > 0,
                            onClick = {
                                host.bugReporter.uploadPendingReportsAsync()
                                statusNotice = "Sending ${pendingCount + failedCount} pending report(s) to reporting endpoint..."
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Send pending bug reports to configured logging endpoint now" }
                                .testTag("bug_upload_pending_now"),
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (uploadingReports) {
                                    "Sending Reports..."
                                } else {
                                    "Send Pending Reports Now (${pendingCount + failedCount})"
                                },
                            )
                        }
                    }
                    lastUploadSummary?.let { summaryText ->
                        Text(
                            text = stringResource(R.string.shell_bug_report_reporting, summaryText),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                    lastDownloadsExport?.let { exportText ->
                        Text(
                            text = stringResource(R.string.shell_bug_report_downloads, exportText),
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.ok,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                    statusNotice?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.ok,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                }
            }

            item(key = "manual_bug_report") {
                val activePreviewBitmap = remember(activeSnapshot, includeSnapshotAttachment) {
                    if (!includeSnapshotAttachment || activeSnapshot == null) {
                        null
                    } else {
                        BitmapFactory.decodeByteArray(activeSnapshot.jpegBytes, 0, activeSnapshot.jpegBytes.size)?.asImageBitmap()
                    }
                }
                ThemedToolPanel(
                    title = "Report a Bug",
                    subtitle = "Sends sanitized diagnostics (plus optional 3D scene and snapshot) to reporting endpoint, GitHub, or Downloads",
                ) {
                    ThemedTextField(
                        value = manualTitle,
                        onValueChange = { manualTitle = it.take(120) },
                        label = { Text(stringResource(R.string.shell_bug_report_short_summary)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("manual_bug_title"),
                    )
                    ThemedTextField(
                        value = manualNotes,
                        onValueChange = { manualNotes = it.take(1500) },
                        label = { Text(stringResource(R.string.shell_bug_report_steps_to_reproduce_what_happened)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("manual_bug_notes"),
                    )
                    ThemedSwitchRow(
                        title = "Attach Full 3D Scene Report",
                        summary = "Includes all region objects, attachments, faces, active render filters, shaders & mesh anomalies.",
                        checked = includeFull3dScene,
                        onCheckedChange = { includeFull3dScene = it },
                        modifier = Modifier.testTag("manual_bug_include_scene_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = "Attach Viewport / Photo Snapshot",
                        summary = if (activeSnapshot != null) {
                            "${activeSnapshot.sourceLabel} (${activeSnapshot.width}x${activeSnapshot.height} JPEG)"
                        } else {
                            "Pick an image below or capture from 3D World / Phototools."
                        },
                        checked = includeSnapshotAttachment,
                        onCheckedChange = { includeSnapshotAttachment = it },
                        modifier = Modifier.testTag("manual_bug_include_snapshot_switch"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedButton(
                            onClick = {
                                pickSnapshotLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Pick snapshot image from device gallery" }
                                .testTag("manual_bug_pick_snapshot"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (pickedSnapshot != null) "Replace Snapshot" else "Pick Snapshot")
                        }
                        if (pickedSnapshot != null) {
                            ThemedButton(
                                onClick = { pickedSnapshot = null },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = "Clear selected snapshot image" }
                                    .testTag("manual_bug_clear_snapshot"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(Icons.Filled.Clear, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.shell_bug_report_clear))
                            }
                        }
                    }
                    if (includeSnapshotAttachment && activePreviewBitmap != null && activeSnapshot != null) {
                        Surface(
                            color = cs.surfaceContainerLowest,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_bug_snapshot_preview"),
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Image(
                                    bitmap = activePreviewBitmap,
                                    contentDescription = "Preview of ${activeSnapshot.sourceLabel}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 180.dp)
                                        .clip(MaterialTheme.shapes.small),
                                )
                                Text(
                                    text = "${activeSnapshot.sourceLabel} · ${activeSnapshot.width}x${activeSnapshot.height}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (AutoBugReporter.isValidEndpoint(savedEndpoint)) {
                        ThemedButton(
                            enabled = !submittingManualReport && !uploadingReports &&
                                (manualTitle.isNotBlank() || manualNotes.isNotBlank() || includeFull3dScene || (includeSnapshotAttachment && activeSnapshot != null)),
                            onClick = {
                                if (submittingManualReport) return@ThemedButton
                                submittingManualReport = true
                                val titleSnap = manualTitle.trim()
                                val notesSnap = manualNotes.trim()
                                val pickedSnap = if (includeSnapshotAttachment) activeSnapshot else null
                                scope.launch {
                                    try {
                                        val bundle = host.captureFullSceneForBugReport(
                                            includeScene = includeFull3dScene,
                                            includeSnapshot = includeSnapshotAttachment,
                                            resolveMissingNames = true,
                                            snapshotOverride = pickedSnap,
                                        )
                                        val cleanTitle = titleSnap.ifBlank {
                                            if (includeFull3dScene) {
                                                "Manual Bug Report (${bundle.sceneObjectCount} scene objs)"
                                            } else {
                                                "Manual Bug Report (${notesSnap.take(48).ifBlank { "General" }})"
                                            }
                                        }
                                        val created = host.bugReporter.captureEvent(
                                            severity = BugReportSeverity.USER_FEEDBACK,
                                            title = cleanTitle,
                                            message = notesSnap.ifBlank { cleanTitle },
                                            userNotes = notesSnap,
                                            sceneReportMarkdown = bundle.sceneReportMarkdown,
                                            sceneObjectCount = bundle.sceneObjectCount,
                                            sceneDrawnCount = bundle.sceneDrawnCount,
                                            snapshotJpegBytes = bundle.snapshot?.jpegBytes,
                                            snapshotWidthPx = bundle.snapshot?.width ?: 0,
                                            snapshotHeightPx = bundle.snapshot?.height ?: 0,
                                            snapshotMimeType = bundle.snapshot?.mimeType,
                                            snapshotThumbnailDataUri = bundle.snapshot?.thumbnailDataUri,
                                        )
                                        statusNotice = if (created != null) {
                                            host.bugReporter.uploadReportByIdNow(created.id).message
                                        } else {
                                            "Could not create bug report."
                                        }
                                        manualTitle = ""
                                        manualNotes = ""
                                        pickedSnapshot = null
                                    } finally {
                                        submittingManualReport = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Send bug report to reporting endpoint" }
                                .testTag("manual_bug_send_endpoint"),
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (submittingManualReport) "Capturing & Sending..." else "Send to Reporting Endpoint")
                        }
                    }
                    ThemedButton(
                        enabled = !submittingManualReport,
                        onClick = {
                            if (submittingManualReport) return@ThemedButton
                            submittingManualReport = true
                            val titleSnap = manualTitle
                            val notesSnap = manualNotes
                            val pickedSnap = if (includeSnapshotAttachment) activeSnapshot else null
                            scope.launch {
                                try {
                                    val bundle = host.captureFullSceneForBugReport(
                                        includeScene = includeFull3dScene,
                                        includeSnapshot = includeSnapshotAttachment,
                                        resolveMissingNames = true,
                                        snapshotOverride = pickedSnap,
                                    )
                                    val payload = host.bugReporter.createAndSendManualBugReportToGitHub(
                                        ctx = ctx,
                                        summary = titleSnap,
                                        notes = notesSnap,
                                        sceneReportMarkdown = bundle.sceneReportMarkdown,
                                        sceneObjectCount = bundle.sceneObjectCount,
                                        sceneDrawnCount = bundle.sceneDrawnCount,
                                        snapshotJpegBytes = bundle.snapshot?.jpegBytes,
                                        snapshotWidthPx = bundle.snapshot?.width ?: 0,
                                        snapshotHeightPx = bundle.snapshot?.height ?: 0,
                                        snapshotMimeType = bundle.snapshot?.mimeType,
                                        snapshotThumbnailDataUri = bundle.snapshot?.thumbnailDataUri,
                                    )
                                    manualTitle = ""
                                    manualNotes = ""
                                    pickedSnapshot = null
                                    statusNotice = if (payload.isTruncated) {
                                        "Opened GitHub issue on Kaleaon/Linkpoint-Android (full 3D scene copied to clipboard)."
                                    } else {
                                        "Opened pre-filled GitHub issue on Kaleaon/Linkpoint-Android."
                                    }
                                } finally {
                                    submittingManualReport = false
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Send bug report to GitHub" }
                            .testTag("manual_bug_send_github"),
                    ) {
                        Icon(Icons.Filled.BugReport, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.shell_bug_report_send_bug_report))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedButton(
                            enabled = !submittingManualReport,
                            onClick = {
                                if (submittingManualReport) return@ThemedButton
                                submittingManualReport = true
                                val titleSnap = manualTitle
                                val notesSnap = manualNotes
                                val pickedSnap = if (includeSnapshotAttachment) activeSnapshot else null
                                scope.launch {
                                    try {
                                        val bundle = host.captureFullSceneForBugReport(
                                            includeScene = includeFull3dScene,
                                            includeSnapshot = includeSnapshotAttachment,
                                            resolveMissingNames = true,
                                            snapshotOverride = pickedSnap,
                                        )
                                        val (_, result) = host.bugReporter.createAndSaveManualReportToDownloads(
                                            ctx = ctx,
                                            summary = titleSnap,
                                            notes = notesSnap,
                                            sceneReportMarkdown = bundle.sceneReportMarkdown,
                                            sceneObjectCount = bundle.sceneObjectCount,
                                            sceneDrawnCount = bundle.sceneDrawnCount,
                                            snapshotJpegBytes = bundle.snapshot?.jpegBytes,
                                            snapshotWidthPx = bundle.snapshot?.width ?: 0,
                                            snapshotHeightPx = bundle.snapshot?.height ?: 0,
                                            snapshotMimeType = bundle.snapshot?.mimeType,
                                            snapshotThumbnailDataUri = bundle.snapshot?.thumbnailDataUri,
                                        )
                                        manualTitle = ""
                                        manualNotes = ""
                                        pickedSnapshot = null
                                        handleDownloadsResult(result)
                                    } finally {
                                        submittingManualReport = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Save manual bug report to Downloads folder" }
                                .testTag("manual_bug_save_downloads"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.shell_bug_report_save_to_downloads))
                        }
                        ThemedButton(
                            enabled = !submittingManualReport &&
                                (manualTitle.isNotBlank() || manualNotes.isNotBlank() || includeFull3dScene || (includeSnapshotAttachment && activeSnapshot != null)),
                            onClick = {
                                if (submittingManualReport) return@ThemedButton
                                submittingManualReport = true
                                val titleSnap = manualTitle.trim()
                                val notesSnap = manualNotes.trim()
                                val pickedSnap = if (includeSnapshotAttachment) activeSnapshot else null
                                scope.launch {
                                    try {
                                        val bundle = host.captureFullSceneForBugReport(
                                            includeScene = includeFull3dScene,
                                            includeSnapshot = includeSnapshotAttachment,
                                            resolveMissingNames = true,
                                            snapshotOverride = pickedSnap,
                                        )
                                        val cleanTitle = titleSnap.ifBlank {
                                            if (includeFull3dScene) {
                                                "Scene Snapshot (${bundle.sceneObjectCount} objs)"
                                            } else {
                                                "Bug Report (${notesSnap.take(40).ifBlank { "Saved" }})"
                                            }
                                        }
                                        host.bugReporter.captureEvent(
                                            severity = BugReportSeverity.USER_FEEDBACK,
                                            title = cleanTitle,
                                            message = notesSnap.ifBlank { cleanTitle },
                                            userNotes = notesSnap,
                                            sceneReportMarkdown = bundle.sceneReportMarkdown,
                                            sceneObjectCount = bundle.sceneObjectCount,
                                            sceneDrawnCount = bundle.sceneDrawnCount,
                                            snapshotJpegBytes = bundle.snapshot?.jpegBytes,
                                            snapshotWidthPx = bundle.snapshot?.width ?: 0,
                                            snapshotHeightPx = bundle.snapshot?.height ?: 0,
                                            snapshotMimeType = bundle.snapshot?.mimeType,
                                            snapshotThumbnailDataUri = bundle.snapshot?.thumbnailDataUri,
                                        )
                                        manualTitle = ""
                                        manualNotes = ""
                                        pickedSnapshot = null
                                        statusNotice = if (includeFull3dScene) {
                                            "Bug report saved with full diagnostics (${bundle.sceneObjectCount} scene objs${if (bundle.snapshot != null) " + snapshot" else ""})."
                                        } else {
                                            "Bug report saved locally${if (bundle.snapshot != null) " with snapshot" else ""}."
                                        }
                                    } finally {
                                        submittingManualReport = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("manual_bug_submit"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.shell_bug_report_save_snapshot))
                        }
                    }
                }
            }

            item(key = "reports_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ThemedSectionTitle("Captured Reports (${filteredReports.size})", Modifier.weight(1f))
                    if (reports.isNotEmpty()) {
                        ThemedButton(
                            onClick = {
                                handleDownloadsResult(host.bugReporter.saveAllReportsToDownloads(ctx))
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Save all captured bug reports to Downloads folder" }
                                .testTag("bug_export_all_downloads"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.shell_bug_report_save_all))
                        }
                        ThemedButton(
                            onClick = {
                                scope.launch {
                                    val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        host.bugReporter.snapshotReports()
                                    }
                                    val clearedCount = snapshot.reports.size
                                    host.bugReporter.clearAll()
                                    val msg = ctx.resources.getQuantityString(
                                        R.plurals.shell_bug_report_cleared_undo,
                                        clearedCount,
                                        clearedCount,
                                    )
                                    val undoLabel = ctx.getString(R.string.shell_undo_action)
                                    showUndoSnackbar(snack, msg, undoLabel) {
                                        host.bugReporter.restoreReports(snapshot)
                                    }
                                }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("bug_clear_all"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Text(stringResource(R.string.shell_bug_report_clear_all), color = cs.error)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThemedHudChip(
                        label = "All (${reports.size})",
                        selected = severityFilter == null,
                        role = Role.RadioButton,
                        onClick = { severityFilter = null },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("bug_filter_all"),
                    )
                    for (sev in BugReportSeverity.entries) {
                        val count = reports.count { it.severity == sev }
                        if (count > 0) {
                            ThemedHudChip(
                                label = "${sev.label} ($count)",
                                selected = severityFilter == sev,
                                role = Role.RadioButton,
                                onClick = { severityFilter = if (severityFilter == sev) null else sev },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("bug_filter_${sev.name.lowercase()}"),
                            )
                        }
                    }
                }
            }

            if (filteredReports.isEmpty()) {
                item(key = "reports_empty") {
                    Text(
                        stringResource(R.string.shell_bug_report_no_bug_reports_captured_yet),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                items(filteredReports, key = { it.id }) { report ->
                    BugReportCard(
                        report = report,
                        expanded = expandedReportId == report.id,
                        canUpload = AutoBugReporter.isValidEndpoint(savedEndpoint),
                        uploadingReports = uploadingReports,
                        snapshotBytesProvider = { host.bugReporter.readSnapshotBytes(report) },
                        onToggleExpand = {
                            expandedReportId = if (expandedReportId == report.id) null else report.id
                        },
                        onSendGitHub = {
                            val payload = host.bugReporter.sendBugReportToGitHub(ctx, report)
                            statusNotice = if (payload.isTruncated) {
                                "Opened GitHub issue for ${report.fingerprint} (full report copied to clipboard)."
                            } else {
                                "Opened GitHub issue for ${report.fingerprint} (full Markdown copied)."
                            }
                        },
                        onSaveToDownloads = {
                            handleDownloadsResult(host.bugReporter.saveReportToDownloads(ctx, report))
                        },
                        onShare = { host.bugReporter.shareReport(ctx, report) },
                        onCopy = {
                            host.bugReporter.copyReportToClipboard(ctx, report)
                            statusNotice = "Copied report ${report.fingerprint} to clipboard."
                        },
                        onUpload = {
                            scope.launch {
                                val res = host.bugReporter.uploadReportByIdNow(report.id)
                                statusNotice = res.message
                            }
                        },
                        onDelete = { host.bugReporter.deleteReport(report.id) },
                    )
                }
            }
        }
        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = fallbackSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (showClearShaderCacheConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.shell_bug_report_confirm_clear_shader_cache_title),
            message = stringResource(R.string.shell_bug_report_confirm_clear_shader_cache_message),
            confirmLabel = stringResource(R.string.shell_bug_report_confirm_clear_shader_cache_action),
            onConfirm = {
                showClearShaderCacheConfirm = false
                val removed = MobileMaterialCompiler.clearCache(ctx)
                cacheBytes = MobileMaterialCompiler.cacheSizeBytes(ctx)
                statusNotice =
                    "Cleared $removed cached mobile .filamat file(s). They will recompile on next 3D view load."
            },
            onDismiss = { showClearShaderCacheConfirm = false },
            confirmTestTag = "filamat_clear_cache_confirm",
        )
    }
}

@Composable
private fun BugReportCard(
    report: BugReport,
    expanded: Boolean,
    canUpload: Boolean,
    uploadingReports: Boolean,
    snapshotBytesProvider: () -> ByteArray?,
    onToggleExpand: () -> Unit,
    onSendGitHub: () -> Unit,
    onSaveToDownloads: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onUpload: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val accent = when (report.severity) {
        BugReportSeverity.FATAL_CRASH, BugReportSeverity.NATIVE_OR_ANR -> cs.error
        BugReportSeverity.RENDERER_ERROR, BugReportSeverity.NETWORK_ERROR -> extra.warn
        BugReportSeverity.NON_FATAL_ERROR -> cs.tertiary
        BugReportSeverity.USER_FEEDBACK -> cs.primary
    }
    val hasScene = report.sceneReportMarkdown.isNotBlank()
    val hasSnapshot = !report.snapshotFileName.isNullOrBlank() || !report.snapshotThumbnailDataUri.isNullOrBlank()
    var inspectedDetail by remember(report.id) { mutableStateOf<Pair<String, String>?>(null) }

    inspectedDetail?.let { (detailTitle, detailBody) ->
        Dialog(onDismissRequest = { inspectedDetail = null }) {
            ThemedToolPanel(
                title = detailTitle,
                subtitle = report.title,
                accentColor = accent,
                onClose = { inspectedDetail = null },
                scrollableBody = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
            ) {
                Text(
                    text = detailBody,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = cs.onSurface,
                )
            }
        }
    }

    ThemedToolPanel(
        title = report.title,
        subtitle = "${report.severity.label} · ${report.status.label} · x${report.occurrenceCount} · ${formatReportTime(report.timestampMs)}",
        accentColor = accent,
        modifier = Modifier.fillMaxWidth().testTag("bug_report_card_${report.fingerprint}"),
    ) {
        Text(
            text = report.message,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurface,
            maxLines = if (expanded) 20 else 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (hasScene || hasSnapshot) {
            val badgeLine = buildList {
                if (hasScene) add("3D Scene (${report.sceneDrawnCount}/${report.sceneObjectCount} objs)")
                if (hasSnapshot) add("Snapshot (${report.snapshotWidthPx}x${report.snapshotHeightPx})")
            }.joinToString(" · ")
            Text(
                text = stringResource(R.string.shell_bug_report_includes, badgeLine),
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary,
                modifier = Modifier.testTag("bug_card_attachments_${report.fingerprint}"),
            )
        }
        if (!report.lastUploadError.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.shell_bug_report_last_upload_error, report.lastUploadError.orEmpty()),
                style = MaterialTheme.typography.labelSmall,
                color = cs.error,
                modifier = Modifier.linkpointPoliteStatus(),
            )
        }
        if (expanded) {
            Text(
                text = "Device: ${report.deviceModel} · Android ${report.androidVersion} · ${report.abi}\n" +
                    "Region: ${report.regionName} · Theme: ${report.layoutPack}/${report.palette} · Materials: ${report.materialStatuses.size}",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            if (report.userNotes.isNotBlank()) {
                Text(stringResource(R.string.shell_bug_report_notes, report.userNotes), style = MaterialTheme.typography.bodySmall)
            }
            if (hasSnapshot) {
                val decodedBitmap = remember(report.id, report.snapshotFileName, report.snapshotThumbnailDataUri, expanded) {
                    val fileBytes = snapshotBytesProvider()
                    val bytes = fileBytes ?: report.snapshotThumbnailDataUri
                        ?.substringAfter("base64,", "")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { b64 -> runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() }
                    bytes?.let { raw -> runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap() }.getOrNull() }
                }
                if (decodedBitmap != null) {
                    Surface(
                        color = cs.surfaceContainerLowest,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bug_card_snapshot_preview_${report.fingerprint}"),
                    ) {
                        Image(
                            bitmap = decodedBitmap,
                            contentDescription = "Snapshot attached to ${report.title}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp)
                                .padding(6.dp)
                                .clip(MaterialTheme.shapes.small),
                        )
                    }
                }
            }
            if (report.stackTrace.isNotBlank()) {
                Surface(
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = report.stackTrace.take(4000),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        ),
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                ThemedButton(
                    onClick = { inspectedDetail = "Stack Trace" to report.stackTrace },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_bug_report_inspect_full_stack_trace))
                }
            }
            if (hasScene) {
                Text(
                    text = stringResource(R.string.shell_bug_report_full_3d_scene_report_scene, report.sceneObjectCount, report.sceneDrawnCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                )
                Surface(
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bug_card_scene_preview_${report.fingerprint}"),
                ) {
                    Text(
                        text = report.sceneReportMarkdown.take(12_000),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        ),
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                ThemedButton(
                    onClick = { inspectedDetail = "3D Scene Report" to report.sceneReportMarkdown },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_bug_report_inspect_full_3d_scene_report))
                }
            }
            if (report.breadcrumbs.isNotEmpty()) {
                val breadcrumbsHeader = stringResource(R.string.shell_bug_report_recent_breadcrumbs)
                Text(
                    text = breadcrumbsHeader + "\n" + report.breadcrumbs.takeLast(8).joinToString("\n") {
                        "• [${it.category}] ${it.message}"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurfaceVariant,
                )
            }
        }
        ThemedButton(
            onClick = onSendGitHub,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = "Send bug report ${report.title} to GitHub" }
                .testTag("bug_card_send_github_${report.fingerprint}"),
        ) {
            Icon(Icons.Filled.BugReport, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.shell_bug_report_send_bug_report))
        }
        if (canUpload) {
            ThemedButton(
                enabled = !uploadingReports,
                onClick = onUpload,
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.secondary,
                    contentColor = cs.onSecondary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Send bug report ${report.title} to reporting endpoint" }
                    .testTag("bug_card_send_endpoint_${report.fingerprint}"),
            ) {
                Icon(Icons.Filled.CloudUpload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (uploadingReports) "Sending to Endpoint..." else "Send to Reporting Endpoint")
            }
        }
        ThemedFlowActionRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalSpacing = 4.dp,
            verticalSpacing = 4.dp,
        ) {
            ThemedEntityActionButton(
                actionLabel = if (expanded) "Hide Details" else "Details",
                entityName = report.title,
                onClick = onToggleExpand,
                style = EntityActionButtonStyle.TEXT,
            )
            ThemedEntityIconButton(
                icon = Icons.Filled.Download,
                actionLabel = "Save report to Downloads",
                entityName = report.title,
                onClick = onSaveToDownloads,
                modifier = Modifier.testTag("bug_card_save_downloads_${report.fingerprint}"),
            )
            ThemedEntityIconButton(
                icon = Icons.Filled.ContentCopy,
                actionLabel = "Copy report",
                entityName = report.title,
                onClick = onCopy,
            )
            ThemedEntityIconButton(
                icon = Icons.Filled.Share,
                actionLabel = "Share report",
                entityName = report.title,
                onClick = onShare,
            )
            ThemedEntityIconButton(
                icon = Icons.Filled.Delete,
                actionLabel = "Delete report",
                entityName = report.title,
                onClick = onDelete,
                tint = cs.error,
            )
        }
    }
}

private enum class MeshScanFilter(val label: String) {
    ALL("All"),
    FLAGGED("Flagged"),
    REVERSED_NORMALS("Reversed Normals"),
    INVERTED_UVS("Inverted UVs"),
    NEGATIVE_SCALE("Negative Scale"),
}

@Composable
fun MeshAssetIntegrityScannerPanel(
    host: ViewerHost,
    onStatusNotice: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val scope = rememberCoroutineScope()
    val savedEndpoint by host.bugReporter.uploadEndpoint.collectAsState()
    val uploadingReports by host.bugReporter.uploadingReports.collectAsState()
    var includePrimsAndAvatar by remember { mutableStateOf(true) }
    var scanSummary by remember { mutableStateOf<SceneMeshScanSummary?>(null) }
    var filter by remember { mutableStateOf(MeshScanFilter.ALL) }
    var expandedAssetId by remember { mutableStateOf<String?>(null) }

    val summary = scanSummary
    val subtitle = if (summary == null) {
        "Audit loaded LLMesh, Sculpt, Prim & Avatar geometry for reversed normals, inverted UVs & negative scale"
    } else {
        "${summary.totalAssetsScanned} scanned · ${summary.flaggedCount} flagged · " +
            "Normals: ${summary.reversedNormalsCount} · UVs: ${summary.invertedUvsCount} · Scale: ${summary.negativeScalingCount}"
    }

    ThemedToolPanel(
        title = "3D Asset Metadata & Mesh Integrity Scanner",
        subtitle = subtitle,
        accentColor = if (summary != null && summary.flaggedCount > 0) cs.error else cs.tertiary,
        modifier = Modifier.fillMaxWidth().testTag("mesh_diag_scanner_panel"),
    ) {
        Text(
            text = stringResource(R.string.shell_bug_report_scans_loaded_3d_meshes_sculpt),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                onClick = {
                    val result = host.scanLoaded3DMeshes(includePrimsAndAvatar = includePrimsAndAvatar)
                    scanSummary = result
                    onStatusNotice(
                        "Scanned ${result.totalAssetsScanned} 3D asset(s): ${result.flaggedCount} flagged, ${result.healthyCount} healthy.",
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("mesh_diag_scan_button"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (summary == null) "Scan Loaded 3D Meshes" else "Re-Scan 3D Assets")
            }
            ThemedHudChip(
                label = if (includePrimsAndAvatar) "Prims + Rig: ON" else "Meshes Only",
                checked = includePrimsAndAvatar,
                onClick = {
                    includePrimsAndAvatar = !includePrimsAndAvatar
                    if (scanSummary != null) {
                        scanSummary = host.scanLoaded3DMeshes(includePrimsAndAvatar = includePrimsAndAvatar)
                    }
                },
                modifier = Modifier.testTag("mesh_diag_include_prims_chip"),
            )
        }

        if (summary != null) {
            Surface(
                color = cs.surfaceContainerLowest,
                border = BorderStroke(1.dp, cs.outlineVariant),
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().testTag("mesh_diag_summary_box"),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.shell_bug_report_total_scanned_healthy_flagged, summary.totalAssetsScanned, summary.healthyCount, summary.flaggedCount),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = if (summary.flaggedCount > 0) cs.error else extra.ok,
                    )
                    Text(
                        text = "• Reversed Normals / Winding: ${summary.reversedNormalsCount}\n" +
                            "• Inverted UV Coordinates: ${summary.invertedUvsCount}\n" +
                            "• Negative Scaling / Bind-Shape Determinant: ${summary.negativeScalingCount}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurface,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (f in MeshScanFilter.entries) {
                    val count = when (f) {
                        MeshScanFilter.ALL -> summary.reports.size
                        MeshScanFilter.FLAGGED -> summary.flaggedCount
                        MeshScanFilter.REVERSED_NORMALS -> summary.reversedNormalsCount
                        MeshScanFilter.INVERTED_UVS -> summary.invertedUvsCount
                        MeshScanFilter.NEGATIVE_SCALE -> summary.negativeScalingCount
                    }
                    ThemedHudChip(
                        label = "${f.label} ($count)",
                        selected = filter == f,
                        role = Role.RadioButton,
                        onClick = { filter = f },
                        modifier = Modifier.testTag("mesh_diag_filter_${f.name.lowercase()}"),
                    )
                }
            }

            val visibleReports = remember(summary, filter) {
                when (filter) {
                    MeshScanFilter.ALL -> summary.reports
                    MeshScanFilter.FLAGGED -> summary.reports.filter { !it.isHealthy }
                    MeshScanFilter.REVERSED_NORMALS -> summary.reports.filter { it.hasReversedNormals }
                    MeshScanFilter.INVERTED_UVS -> summary.reports.filter { it.hasInvertedUvs }
                    MeshScanFilter.NEGATIVE_SCALE -> summary.reports.filter { it.hasNegativeScaling }
                }
            }

            if (visibleReports.isEmpty()) {
                Text(
                    text = stringResource(R.string.shell_bug_report_no_3d_assets_matched_the, filter.label),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in visibleReports.take(25)) {
                        MeshAssetReportRow(
                            report = item,
                            expanded = expandedAssetId == item.assetId,
                            onToggleExpand = {
                                expandedAssetId = if (expandedAssetId == item.assetId) null else item.assetId
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        val md = MeshAssetDiagnostics.formatMarkdownReport(summary)
                        val created = host.bugReporter.captureEvent(
                            severity = BugReportSeverity.RENDERER_ERROR,
                            title = "3D Mesh Integrity Scan (${summary.flaggedCount} flagged / ${summary.totalAssetsScanned} scanned)",
                            message = "Reversed Normals: ${summary.reversedNormalsCount}, Inverted UVs: ${summary.invertedUvsCount}, Negative Scale: ${summary.negativeScalingCount}",
                            details = md,
                        )
                        if (created != null) {
                            host.bugReporter.copyReportToClipboard(ctx, created)
                            onStatusNotice("Copied 3D mesh diagnostic report (${created.fingerprint}) to clipboard.")
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mesh_diag_copy_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.shell_bug_report_copy_report))
                }
                ThemedButton(
                    onClick = {
                        val md = MeshAssetDiagnostics.formatMarkdownReport(summary)
                        val created = host.bugReporter.captureEvent(
                            severity = BugReportSeverity.RENDERER_ERROR,
                            title = "3D Mesh Integrity Scan: ${summary.flaggedCount} flagged (normals=${summary.reversedNormalsCount}, uvs=${summary.invertedUvsCount}, scale=${summary.negativeScalingCount})",
                            message = "Automated 3D asset metadata audit found ${summary.flaggedCount} flagged asset(s) out of ${summary.totalAssetsScanned} scanned.",
                            details = md,
                        )
                        if (created != null) {
                            host.bugReporter.sendBugReportToGitHub(ctx, created)
                            onStatusNotice("Opened pre-filled GitHub issue with 3D mesh metadata scan.")
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mesh_diag_send_github_button"),
                ) {
                    Icon(Icons.Filled.BugReport, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.shell_bug_report_send_bug_report_2))
                }
            }
            if (AutoBugReporter.isValidEndpoint(savedEndpoint)) {
                ThemedButton(
                    enabled = !uploadingReports,
                    onClick = {
                        val md = MeshAssetDiagnostics.formatMarkdownReport(summary)
                        val created = host.bugReporter.captureEvent(
                            severity = BugReportSeverity.RENDERER_ERROR,
                            title = "3D Mesh Integrity Scan: ${summary.flaggedCount} flagged (normals=${summary.reversedNormalsCount}, uvs=${summary.invertedUvsCount}, scale=${summary.negativeScalingCount})",
                            message = "Automated 3D asset metadata audit found ${summary.flaggedCount} flagged asset(s) out of ${summary.totalAssetsScanned} scanned.",
                            details = md,
                        )
                        if (created != null) {
                            scope.launch {
                                val res = host.bugReporter.uploadReportByIdNow(created.id)
                                onStatusNotice(res.message)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.secondary,
                        contentColor = cs.onSecondary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = "Send 3D mesh diagnostic report to reporting endpoint" }
                        .testTag("mesh_diag_send_endpoint_button"),
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (uploadingReports) "Sending to Endpoint..." else "Send to Reporting Endpoint")
                }
            }
        }
    }
}

@Composable
private fun MeshAssetReportRow(
    report: MeshAssetDiagnosticReport,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val borderColor = if (report.isHealthy) cs.outlineVariant else cs.error

    Surface(
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, borderColor),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mesh_diag_asset_${report.assetId}"),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(
                            mergeDescendants = true,
                            properties = AccessibleControlsDefaults.buildStatusSemantics(
                                label = report.name,
                                state = if (report.isHealthy) "Healthy" else "Flagged",
                            ),
                        ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemedStatusBadge(
                            label = if (report.isHealthy) "Healthy" else "Flagged",
                            icon = if (report.isHealthy) Icons.Filled.Check else Icons.Filled.Warning,
                            tone = if (report.isHealthy) StatusBadgeTone.POSITIVE else StatusBadgeTone.ERROR,
                            stateDescriptionText = if (report.isHealthy) "Healthy" else "Flagged",
                        )
                        Text(
                            text = report.name,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (report.isHealthy) cs.onSurface else cs.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Text(
                        text = stringResource(R.string.shell_bug_report_lod_face_s_v_t, report.sourceKind.label, report.lod, report.faceReports.size, report.totalVertices, report.totalTriangles),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                    )
                }
                ThemedEntityActionButton(
                    actionLabel = if (expanded) "Hide" else "Metadata",
                    entityName = report.name,
                    onClick = onToggleExpand,
                    style = EntityActionButtonStyle.TEXT,
                )
            }
            Text(
                text = report.summaryMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (report.isHealthy) extra.ok else cs.error,
            )
            if (expanded) {
                HorizontalDivider(color = cs.outlineVariant)
                Text(
                    text = "Asset ID: ${report.assetId}\n" +
                        "Scale: (${String.format(java.util.Locale.ROOT, "%.3f", report.objectScale.x)}, " +
                        "${String.format(java.util.Locale.ROOT, "%.3f", report.objectScale.y)}, " +
                        "${String.format(java.util.Locale.ROOT, "%.3f", report.objectScale.z)})" +
                        (
                            report.bindShapeDeterminant?.let {
                                " · Bind-Shape Det: ${String.format(java.util.Locale.ROOT, "%.3f", it)}"
                            } ?: ""
                            ) +
                        (
                            if (report.negativeInverseBindJoints.isNotEmpty()) {
                                "\nNegative Inv-Bind Joints: ${report.negativeInverseBindJoints.joinToString()}"
                            } else {
                                ""
                            }
                            ) +
                        (
                            if (report.negativeTextureRepeatFaces.isNotEmpty()) {
                                "\nInverted TextureEntry Repeat Faces: ${report.negativeTextureRepeatFaces.joinToString()}"
                            } else {
                                ""
                            }
                            ),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurface,
                )
                for (f in report.faceReports) {
                    val faceFlagged = f.hasReversedNormals || f.hasInvertedUvs
                    Text(
                        text = (if (faceFlagged) "[Flagged] " else "[OK] ") +
                            "Face ${f.faceIndex}: ${f.vertexCount}v/${f.triangleCount}t (degen=${f.degenerateTriangleCount}) · " +
                            "revNormals=${String.format(java.util.Locale.ROOT, "%.1f%%", f.reversedNormalRatio * 100f)} " +
                            "(mismatch=${f.windingMismatchTriangleCount}, inward=${f.inwardCentroidTriangleCount}) · " +
                            "invUVs=${String.format(java.util.Locale.ROOT, "%.1f%%", f.invertedUvRatio * 100f)} (${f.invertedUvTriangleCount} tris) · " +
                            "UV=[${String.format(java.util.Locale.ROOT, "%.2f", f.uvMin[0])},${String.format(java.util.Locale.ROOT, "%.2f", f.uvMin[1])}].." +
                            "[${String.format(java.util.Locale.ROOT, "%.2f", f.uvMax[0])},${String.format(java.util.Locale.ROOT, "%.2f", f.uvMax[1])}]",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        ),
                        color = if (faceFlagged) cs.error else cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryMetricTile(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
