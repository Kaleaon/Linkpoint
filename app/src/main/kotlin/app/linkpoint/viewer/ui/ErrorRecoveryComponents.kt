package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.launch

@Composable
fun ErrorRecoveryBanner(host: ViewerHost, modifier: Modifier = Modifier) {
    val isOnline by host.errorRecoveryManager.isOnline.collectAsState()
    val isRetrying by host.errorRecoveryManager.isRetrying.collectAsState()
    val sessionState by host.session.state.collectAsState()
    val autoReconnectState by host.autoReconnectState.collectAsState()
    val isReconnecting = sessionState == ConnectionState.RECONNECTING || autoReconnectState.isActive

    if (isOnline && !isRetrying && !isReconnecting) return

    val statusText = when {
        autoReconnectState is AutoReconnectState.WaitingForNetwork ->
            stringResource(R.string.error_recovery_waiting_network)

        autoReconnectState is AutoReconnectState.Scheduled -> {
            val st = autoReconnectState as AutoReconnectState.Scheduled
            stringResource(R.string.error_recovery_reconnecting_attempt, st.attempt, st.maxAttempts)
        }

        autoReconnectState is AutoReconnectState.Attempting -> {
            val st = autoReconnectState as AutoReconnectState.Attempting
            stringResource(R.string.error_recovery_reconnecting_attempt, st.attempt, st.maxAttempts)
        }

        !isOnline -> stringResource(R.string.error_recovery_reconnecting)

        else -> stringResource(R.string.error_recovery_retrying)
    }

    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val bannerBg = if (!isOnline) cs.errorContainer else extra.warn
    val bannerFg = if (!isOnline) cs.onErrorContainer else extra.onWarn

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("error_recovery_banner"),
        color = bannerBg,
        contentColor = bannerFg,
    ) {
        LinkpointLoadingState(
            modifier = Modifier.fillMaxWidth(),
            layout = LinkpointLoadingLayout.Inline,
            size = 16.dp,
            label = statusText,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            labelColor = bannerFg,
            labelStyle = MaterialTheme.typography.bodySmall.copy(
                color = bannerFg,
                fontWeight = FontWeight.Medium,
            ),
            boundedAnimation = true,
            action = if (isOnline) {
                {
                    ThemedButton(
                        onClick = { host.retryActiveRecovery() },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("error_recovery_retry_button"),
                        colors = ButtonDefaults.textButtonColors(contentColor = bannerFg),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Text(stringResource(R.string.action_retry), fontSize = 12.sp)
                    }
                }
            } else {
                null
            },
        )
    }
}

@Composable
fun ErrorRecoveryModal(host: ViewerHost, onNavigateFallback: (Tab) -> Unit) {
    val activeError by host.errorRecoveryManager.activeError.collectAsState()
    val telemetryLogs by host.errorRecoveryManager.telemetryLogs.collectAsState()
    val endpoint by host.bugReporter.uploadEndpoint.collectAsState()
    val uploadingReports by host.bugReporter.uploadingReports.collectAsState()
    var showTelemetry by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val err = activeError ?: return
    var reportNotice by remember(err.code, err.message) { mutableStateOf<String?>(null) }
    var sendingToEndpoint by remember(err.code, err.message) { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val extra = LocalLinkpoint.current
    val look = LocalLinkpointLook.current

    Dialog(onDismissRequest = { host.errorRecoveryManager.clearActiveError() }) {
        ThemedCard(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .padding(16.dp),
            shape = look.panelShape,
            containerColor = cs.surfaceContainerHigh,
            contentColor = cs.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.shell_error_recovery_connection_recovery),
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = cs.onSurface,
                        fontWeight = FontWeight.Bold,
                    ),
                )

                Text(
                    text = stringResource(R.string.shell_error_recovery_issue, err.code, err.category),
                    style = MaterialTheme.typography.labelMedium.copy(color = cs.error),
                )

                Surface(
                    color = cs.surfaceContainerLowest,
                    contentColor = cs.onSurface,
                    shape = look.cardShape,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = err.message,
                            style = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.shell_error_recovery_tried_of_3_times, err.attempts),
                            style = MaterialTheme.typography.labelSmall.copy(color = cs.onSurfaceVariant),
                        )
                    }
                }

                ThemedButton(
                    onClick = { showTelemetry = !showTelemetry },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(
                        text = if (showTelemetry) "Hide technical details" else "Show technical details",
                        color = cs.primary,
                        fontSize = 12.sp,
                    )
                }

                if (showTelemetry) {
                    Surface(
                        color = cs.background,
                        contentColor = extra.ok,
                        shape = look.cardShape,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (log in telemetryLogs.takeLast(50)) {
                                Text(
                                    text = "[${log.code}] ${log.message}${log.details?.let { " $it" } ?: ""}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = extra.ok,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                )
                            }
                        }
                    }
                }

                ThemedFlowActionRow(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 8.dp,
                ) {
                    ThemedButton(
                        onClick = { host.retryActiveRecovery() },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                    ) {
                        Text(stringResource(R.string.shell_error_recovery_retry))
                    }

                    ThemedButton(
                        onClick = {
                            host.errorRecoveryManager.clearActiveError()
                            if (host.session.state.value == ConnectionState.CONNECTED) {
                                val _ = runCatching { host.session.teleportHome() }
                            } else {
                                onNavigateFallback(Tab.CHAT)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = extra.ok,
                            contentColor = extra.onOk,
                        ),
                    ) {
                        Text(stringResource(R.string.shell_error_recovery_safe_home))
                    }
                }

                ThemedButton(
                    onClick = {
                        host.errorRecoveryManager.clearActiveError()
                        onNavigateFallback(Tab.CHAT)
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_error_recovery_view_chat), color = cs.onSurface)
                }

                val ctx = androidx.compose.ui.platform.LocalContext.current
                if (AutoBugReporter.isValidEndpoint(endpoint)) {
                    ThemedButton(
                        enabled = !sendingToEndpoint && !uploadingReports,
                        onClick = {
                            sendingToEndpoint = true
                            val captured = host.bugReporter.captureEvent(
                                severity = app.linkpoint.core.diagnostics.BugReportSeverity.NETWORK_ERROR,
                                title = "[${err.code}] ${err.category}",
                                message = err.message,
                                details = "attempts=${err.attempts}; details=${err.details ?: emptyMap<String, String>()}",
                            )
                            scope.launch {
                                try {
                                    reportNotice = if (captured != null) {
                                        host.bugReporter.uploadReportByIdNow(captured.id).message
                                    } else {
                                        "Could not capture diagnostic bug report."
                                    }
                                } finally {
                                    sendingToEndpoint = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.secondary,
                            contentColor = cs.onSecondary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Send recovery error bug report to reporting endpoint" }
                            .testTag("error_recovery_send_endpoint_button"),
                    ) {
                        Icon(Icons.Filled.CloudUpload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (sendingToEndpoint || uploadingReports) "Sending to Endpoint..." else "Send to Reporting Endpoint")
                    }
                }
                reportNotice?.let { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelSmall,
                        color = extra.ok,
                        modifier = Modifier.linkpointPoliteStatus(),
                    )
                }
                ThemedButton(
                    onClick = {
                        val captured = host.bugReporter.captureEvent(
                            severity = app.linkpoint.core.diagnostics.BugReportSeverity.NETWORK_ERROR,
                            title = "[${err.code}] ${err.category}",
                            message = err.message,
                            details = "attempts=${err.attempts}; details=${err.details ?: emptyMap<String, String>()}",
                        )
                        if (captured != null) {
                            host.bugReporter.shareReport(ctx, captured)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_error_recovery_share_bug_report), color = cs.primary)
                }

                ThemedButton(
                    onClick = {
                        host.errorRecoveryManager.clearActiveError()
                        host.logout()
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_error_recovery_return_to_login), color = cs.onSurface)
                }
            }
        }
    }
}
