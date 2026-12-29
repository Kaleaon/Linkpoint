package app.linkpoint.viewer.ui

import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dangerous
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpCatalog
import app.linkpoint.core.mcp.McpPermissionProfile
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpRelayProtocol
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.mcp.McpUrlValidation
import app.linkpoint.core.tools.McpTransport
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.viewer.McpBridgeService
import app.linkpoint.viewer.McpConnectionBlock
import app.linkpoint.viewer.McpRuntimeStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.security.SensitiveClipboard
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.AccessibleAutoDismissEffect
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedEntityFilterChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow

/**
 * Full **MCP Agent Control Center** (accessible pre-login & in-world):
 * - Start/Stop Linkpoint's Streamable HTTP (`2025-03-26`) & Internet WSS Relay MCP bridge
 * - Select access scope: Device Only (`127.0.0.1`), Private Wi-Fi/LAN, Public Tunnel (`https://`),
 *   or Encrypted Internet WSS Relay (`wss://`) for NAT/carrier bypass
 * - One-tap Permission Governance Presets (`Safe Default`, `Guided`, `Full App & Test Mode`)
 * - Emergency Kill Switch, per-tool `Off` / `Ask` / `Allow` governance matrix, and Live Audit Trail
 */
@Composable
fun McpControlCenterScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val context = LocalContext.current
    val status by host.mcpStatus.collectAsState()
    val accessScope by host.mcpAccessScope.collectAsState()
    val relayState by host.mcpRelayState.collectAsState()
    val publicUrlStored by host.mcpPublicEndpointUrl.collectAsState()
    val relayUrlStored by host.mcpRelayUrl.collectAsState()
    val port by host.mcpPort.collectAsState()
    val token by host.mcpBearerToken.collectAsState()
    val relayToken by host.mcpRelayToken.collectAsState()
    val permissions by host.mcpPermissions.collectAsState()
    val pending by host.mcpPendingApprovals.collectAsState()
    val auditLog by host.mcpAuditLog.collectAsState()
    val killEngaged by host.mcpKillSwitchEngaged.collectAsState()
    val approvalTimeoutMs by host.mcpApprovalTimeoutMs.collectAsState()
    val appFunctionsSync by host.appFunctionsSyncState.collectAsState()

    var showToken by remember { mutableStateOf(false) }
    var showRotateTokenConfirm by remember { mutableStateOf(false) }
    var showClearAuditConfirm by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf<String?>(null) }
    var presetNotice by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf<McpToolCategory?>(null) }
    var publicUrlInput by remember(publicUrlStored) { mutableStateOf(publicUrlStored) }
    var relayUrlInput by remember(relayUrlStored) { mutableStateOf(relayUrlStored) }

    LaunchedEffect(Unit) {
        host.ensureMcpTokensLoadedAsync()
    }
    LaunchedEffect(publicUrlStored) {
        if (publicUrlInput != publicUrlStored) publicUrlInput = publicUrlStored
    }
    LaunchedEffect(relayUrlStored) {
        if (relayUrlInput != relayUrlStored) relayUrlInput = relayUrlStored
    }
    // Text-only status confirmations without a manual close button: when Android accessibility
    // returns Long.MAX_VALUE (WCAG 2.2 G198), AccessibleAutoDismissEffect skips auto-dismiss and
    // the notice clears on the next user action or when leaving McpControlCenterScreen.
    AccessibleAutoDismissEffect(
        key = copiedNotice,
        baseTimeoutMs = 4_000L,
        containsText = true,
        containsControls = false,
        onDismiss = { copiedNotice = null },
    )
    AccessibleAutoDismissEffect(
        key = presetNotice,
        baseTimeoutMs = 4_000L,
        containsText = true,
        containsControls = false,
        onDismiss = { presetNotice = null },
    )

    val isRunning = status is McpRuntimeStatus.Running || status is McpRuntimeStatus.Starting
    val running = status as? McpRuntimeStatus.Running
    val primaryDisplayUrl = when (accessScope) {
        McpAccessScope.INTERNET_RELAY -> relayUrlStored.ifBlank { "wss://your-relay.example.com/mcp-relay" }

        McpAccessScope.REMOTE_PUBLIC -> running?.publicEndpointUrl?.takeIf { it.isNotBlank() }
            ?: publicUrlStored.ifBlank { "https://your-tunnel.example.com/mcp" }

        McpAccessScope.LAN -> running?.endpointUrl ?: "https://<wifi-ip>:$port/mcp"

        McpAccessScope.LOOPBACK -> running?.endpointUrl ?: "http://127.0.0.1:$port/mcp"
    }

    fun copyText(
        label: String,
        text: String,
        isSensitive: Boolean = false,
    ) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(SensitiveClipboard.newPlainText(label, text, isSensitive = isSensitive))
        copiedNotice = context.getString(R.string.settings_mcp_control_center_copied_notice, label)
    }

    ResponsiveLazyColumn(
        modifier = modifier.fillMaxSize(),
        listModifier = Modifier.testTag("mcp_control_center_list"),
        contentPadding = PaddingValues(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // ---- Emergency Kill Switch Banner / Panic Control ----
        item {
            McpKillSwitchCard(
                killEngaged = killEngaged,
                onResetKillSwitch = { host.resetMcpKillSwitch() },
                onTriggerKillSwitch = { host.triggerMcpKillSwitch("Control Center") },
            )
        }

        // ---- Live Pending Approvals (if any) ----
        if (pending.isNotEmpty()) {
            item {
                McpApprovalOverlayCard(
                    pending = pending.first(),
                    queueCount = pending.size,
                    onDecision = { id, choice -> host.resolveMcpApproval(id, choice) },
                    onKillSwitch = { host.triggerMcpKillSwitch("Approval Card") },
                    onExtend = { id -> host.extendMcpApproval(id) },
                )
            }
        }

        // ---- Curated On-Device Quick Routines ----
        item {
            QuickRoutinesMcpCard(host = host)
        }

        // ---- On-Device AI Agents (Android 17 Platform AppFunctions) ----
        item {
            AppFunctionsControlCard(
                syncState = appFunctionsSync,
                killEngaged = killEngaged,
                onToggleEnabled = { host.setAppFunctionsEnabled(it) },
            )
        }

        // ---- Opt-In External Routine Intent Bridge (API 29-35) ----
        item {
            ExternalRoutineIntentSection(host = host, onCopyToken = { label, value -> copyText(label, value, isSensitive = true) })
        }

        // ---- Server Endpoint, Internet Access & Security Card ----
        item {
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Filled.SmartToy, contentDescription = null, tint = cs.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_mcp_control_center_mcp_server_internet_bridge),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val statusSummary =
                                when (val st = status) {
                                    is McpRuntimeStatus.Running -> {
                                        if (st.scope == McpAccessScope.INTERNET_RELAY) {
                                            stringResource(
                                                R.string.settings_mcp_control_center_status_running_relay,
                                                stringResource(st.scope.labelRes()),
                                                McpBridgeService.localizedRelayStatusText(context, relayState),
                                            )
                                        } else {
                                            stringResource(
                                                R.string.settings_mcp_control_center_status_running,
                                                stringResource(st.scope.labelRes()),
                                            )
                                        }
                                    }

                                    McpRuntimeStatus.Starting -> {
                                        stringResource(R.string.settings_mcp_control_center_status_starting)
                                    }

                                    is McpRuntimeStatus.Failed -> {
                                        stringResource(R.string.settings_mcp_control_center_status_failed, st.message)
                                    }

                                    McpRuntimeStatus.Stopped -> {
                                        stringResource(R.string.settings_mcp_control_center_status_stopped)
                                    }
                                }
                            Text(
                                text = statusSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (status is McpRuntimeStatus.Failed) cs.error else cs.onSurfaceVariant,
                            )
                        }
                    }

                    ThemedSwitchRow(
                        title = stringResource(R.string.shell_mcp_enable_server),
                        summary = stringResource(R.string.shell_mcp_enable_server_summary),
                        checked = isRunning,
                        onCheckedChange = { host.setMcpServerEnabled(it) },
                        modifier = Modifier.testTag("mcp_enable_switch"),
                    )

                    Text(
                        text = stringResource(R.string.settings_mcp_control_center_network_access_scope),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (scopeMode in McpAccessScope.entries) {
                            val icon =
                                when (scopeMode) {
                                    McpAccessScope.LOOPBACK -> Icons.Filled.Shield
                                    McpAccessScope.LAN -> Icons.Filled.Wifi
                                    McpAccessScope.REMOTE_PUBLIC -> Icons.Filled.Public
                                    McpAccessScope.INTERNET_RELAY -> Icons.Filled.Cloud
                                }
                            ThemedChip(
                                selected = accessScope == scopeMode,
                                onClick = { host.setMcpAccessScope(scopeMode) },
                                leadingIcon = {
                                    Icon(
                                        icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                label = { Text(stringResource(scopeMode.labelRes())) },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_scope_${scopeMode.name.lowercase()}"),
                            )
                        }
                    }
                    Text(
                        text = stringResource(accessScope.summaryRes()),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )

                    if (accessScope == McpAccessScope.LAN ||
                        accessScope == McpAccessScope.REMOTE_PUBLIC ||
                        accessScope == McpAccessScope.INTERNET_RELAY
                    ) {
                        ThemedSurface(
                            role = ThemedSurfaceRole.CARD,
                            containerColor = cs.opaqueContainerColors(ContainerTone.TERTIARY).container,
                            contentColor = cs.opaqueContainerColors(ContainerTone.TERTIARY).content,
                            shape = look.cardShape,
                            useDefaultBorder = false,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text =
                                stringResource(
                                    R.string.settings_mcp_control_center_internet_security_active_tls_https,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.opaqueContainerColors(ContainerTone.TERTIARY).content,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    if (accessScope == McpAccessScope.REMOTE_PUBLIC) {
                        val validation = McpRelayProtocol.validatePublicEndpointUrl(publicUrlInput)
                        val isError = publicUrlInput.isNotBlank() && validation is McpUrlValidation.Invalid
                        ThemedTextField(
                            value = publicUrlInput,
                            onValueChange = { publicUrlInput = it },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.settings_mcp_control_center_public_https_url_tunnel_reverse,
                                    ),
                                )
                            },
                            placeholder = {
                                Text(
                                    stringResource(
                                        R.string.settings_mcp_control_center_https_linkpoint_mcp_example_com,
                                    ),
                                )
                            },
                            singleLine = true,
                            isError = isError,
                            errorMessage = (validation as? McpUrlValidation.Invalid)
                                ?.let { McpBridgeService.localizedUrlValidationReason(context, it) }
                                ?.takeIf { isError },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            supportingText = {
                                Text(
                                    when {
                                        publicUrlInput.isBlank() -> {
                                            stringResource(R.string.shell_mcp_public_url_hint, port)
                                        }

                                        validation is McpUrlValidation.Invalid -> {
                                            McpBridgeService.localizedUrlValidationReason(context, validation)
                                        }

                                        validation is McpUrlValidation.Valid -> {
                                            stringResource(R.string.shell_mcp_allowlisted_host_active, validation.normalizedUrl)
                                        }

                                        else -> {
                                            ""
                                        }
                                    },
                                )
                            },
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .testTag("mcp_public_url_input"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemedButton(
                                onClick = {
                                    host.setMcpPublicEndpointUrl(publicUrlInput)
                                    copiedNotice = context.getString(R.string.settings_mcp_control_center_public_https_endpoint_updated_notice)
                                },
                                enabled = validation is McpUrlValidation.Valid,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_apply_public_url_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.settings_mcp_control_center_apply_public_url))
                            }
                        }
                    }

                    if (accessScope == McpAccessScope.INTERNET_RELAY) {
                        val validation = McpRelayProtocol.validateRelayUrl(relayUrlInput)
                        val isError = relayUrlInput.isNotBlank() && validation is McpUrlValidation.Invalid
                        ThemedTextField(
                            value = relayUrlInput,
                            onValueChange = { relayUrlInput = it },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.settings_mcp_control_center_encrypted_relay_websocket_url_wss,
                                    ),
                                )
                            },
                            placeholder = {
                                Text(
                                    stringResource(R.string.settings_mcp_control_center_wss_relay_example_com_mcp),
                                )
                            },
                            singleLine = true,
                            isError = isError,
                            errorMessage = (validation as? McpUrlValidation.Invalid)
                                ?.let { McpBridgeService.localizedUrlValidationReason(context, it) }
                                ?.takeIf { isError },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            supportingText = {
                                Text(
                                    when {
                                        relayUrlInput.isBlank() -> {
                                            stringResource(R.string.shell_mcp_relay_url_hint)
                                        }

                                        validation is McpUrlValidation.Invalid -> {
                                            McpBridgeService.localizedUrlValidationReason(context, validation)
                                        }

                                        else -> {
                                            stringResource(
                                                R.string.shell_mcp_relay_status_format,
                                                McpBridgeService.localizedRelayStatusText(context, relayState),
                                            )
                                        }
                                    },
                                )
                            },
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .testTag("mcp_relay_url_input"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemedButton(
                                onClick = {
                                    host.setMcpRelayUrl(relayUrlInput)
                                    copiedNotice = context.getString(R.string.settings_mcp_control_center_wss_relay_url_updated_notice)
                                },
                                enabled = validation is McpUrlValidation.Valid,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_apply_relay_url_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.settings_mcp_control_center_apply_relay_url))
                            }
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

                    Text(
                        text = stringResource(
                            if (accessScope == McpAccessScope.INTERNET_RELAY) {
                                R.string.shell_mcp_relay_endpoint_url
                            } else {
                                R.string.shell_mcp_endpoint_url
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    McpCodeBlockSurface {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = primaryDisplayUrl,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                            if (running != null && running.localLoopbackUrl != primaryDisplayUrl) {
                                Text(
                                    text =
                                    stringResource(
                                        R.string.settings_mcp_control_center_local_loopback,
                                        running.localLoopbackUrl,
                                    ),
                                    style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    val tlsFingerprint = running?.tlsCertFingerprintSha256
                    if (!tlsFingerprint.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.settings_mcp_control_center_tls_cert_fingerprint),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        McpCodeBlockSurface {
                            Text(
                                text = tlsFingerprint,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                modifier =
                                Modifier
                                    .padding(10.dp)
                                    .testTag("mcp_tls_fingerprint_text"),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemedButton(
                                onClick = { copyText(context.getString(R.string.settings_mcp_control_center_clipboard_label_tls_fingerprint), tlsFingerprint) },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_copy_tls_fingerprint_button"),
                            ) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_mcp_control_center_copy_tls_fingerprint))
                            }
                        }
                    }

                    Text(
                        stringResource(R.string.settings_mcp_control_center_bearer_token_android_keystore),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    McpCodeBlockSurface {
                        Text(
                            text = if (showToken) token else "••••••••••••••••••••••••••••••••",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(10.dp),
                        )
                    }

                    if (accessScope == McpAccessScope.INTERNET_RELAY) {
                        Text(
                            text = stringResource(R.string.settings_mcp_control_center_relay_registration_token),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        McpCodeBlockSurface {
                            Text(
                                text = if (showToken) relayToken else "••••••••••••••••••••••••••••••••",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.settings_mcp_control_center_relay_token_separation_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                        ThemedFlowActionRow {
                            ThemedButton(
                                onClick = { copyText(context.getString(R.string.settings_mcp_control_center_relay_registration_token), relayToken, isSensitive = true) },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_copy_relay_token_button"),
                            ) {
                                Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_mcp_control_center_copy_relay_token))
                            }
                            ThemedButton(
                                onClick = {
                                    host.rotateMcpRelayToken()
                                    copiedNotice = context.getString(R.string.settings_mcp_control_center_relay_token_rotated_notice)
                                },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_rotate_relay_token_button"),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_mcp_control_center_rotate_relay_token))
                            }
                        }
                    }

                    var showMcpQrSheet by remember { mutableStateOf(false) }
                    var includeMcpQrSecrets by remember { mutableStateOf(false) }

                    fun buildClientConfigSnippet(): String = buildMcpClientConfigSnippet(accessScope, primaryDisplayUrl, token, relayToken, tlsFingerprint)

                    McpCopyConnectionBlockButton(
                        accessScope = accessScope,
                        relayUrlStored = relayUrlStored,
                        primaryDisplayUrl = primaryDisplayUrl,
                        token = token,
                        relayToken = relayToken,
                        tlsFingerprint = tlsFingerprint,
                        serverRunning = running != null,
                        onCopy = { label, text, sensitive -> copyText(label, text, isSensitive = sensitive) },
                    )

                    ThemedFlowActionRow {
                        ThemedButton(
                            onClick = {
                                includeMcpQrSecrets = false
                                showMcpQrSheet = true
                            },
                            modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("mcp_show_qr_button"),
                            variant = ThemedButtonVariant.TONAL,
                        ) {
                            Icon(Icons.Filled.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.qr_action_show))
                        }
                        ThemedButton(
                            onClick = { copyText(context.getString(R.string.settings_mcp_control_center_clipboard_label_mcp_url), primaryDisplayUrl) },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("mcp_copy_url_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_mcp_control_center_copy_url))
                        }
                        ThemedButton(
                            onClick = { copyText(context.getString(R.string.settings_mcp_control_center_clipboard_label_bearer_token), token, isSensitive = true) },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("mcp_copy_token_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_mcp_control_center_copy_token))
                        }
                        ThemedButton(
                            onClick = { copyText(context.getString(R.string.settings_mcp_control_center_clipboard_label_client_json), buildClientConfigSnippet(), isSensitive = true) },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("mcp_copy_snippet_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.settings_mcp_control_center_copy_client_config))
                        }
                    }

                    if (showMcpQrSheet) {
                        val mcpTransport =
                            if (accessScope == McpAccessScope.INTERNET_RELAY) {
                                McpTransport.WEBSOCKET_RELAY
                            } else {
                                McpTransport.STREAMABLE_HTTP
                            }
                        val mcpQrPayload =
                            remember(
                                primaryDisplayUrl,
                                mcpTransport,
                                tlsFingerprint,
                                token,
                                relayToken,
                                includeMcpQrSecrets,
                            ) {
                                PairingPayloadCodec.encodeMcp(
                                    endpointUrl = primaryDisplayUrl,
                                    transport = mcpTransport,
                                    tlsFingerprintSha256 = tlsFingerprint,
                                    bearerToken = token,
                                    relayToken = if (accessScope == McpAccessScope.INTERNET_RELAY) relayToken else null,
                                    includeSecrets = includeMcpQrSecrets,
                                )
                            }
                        val mcpSummaryRows =
                            buildList {
                                add(QrSummaryRow(stringResource(R.string.qr_summary_endpoint), primaryDisplayUrl))
                                if (!tlsFingerprint.isNullOrBlank()) {
                                    add(QrSummaryRow(stringResource(R.string.qr_summary_tls), "SHA256: $tlsFingerprint"))
                                }
                            }
                        QrPairingSheet(
                            title = stringResource(R.string.qr_sheet_title_mcp),
                            qrPayload = mcpQrPayload,
                            summaryRows = mcpSummaryRows,
                            isSensitive = includeMcpQrSecrets,
                            copyActionLabel = stringResource(R.string.qr_copy_client_config),
                            onCopyClick = { copyText(context.getString(R.string.settings_mcp_control_center_clipboard_label_client_json), buildClientConfigSnippet(), isSensitive = true) },
                            onDismiss = {
                                includeMcpQrSecrets = false
                                showMcpQrSheet = false
                            },
                            showSecretsToggle = true,
                            includeSecretsChecked = includeMcpQrSecrets,
                            onIncludeSecretsChange = { includeMcpQrSecrets = it },
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemedButton(
                            onClick = { showToken = !showToken },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("mcp_reveal_token_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(
                                if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(if (showToken) R.string.shell_mcp_hide_token else R.string.shell_mcp_reveal_token))
                        }
                        ThemedButton(
                            onClick = { showRotateTokenConfirm = true },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("mcp_rotate_token_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_mcp_control_center_rotate_token))
                        }
                    }

                    copiedNotice?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            modifier =
                            Modifier
                                .linkpointPoliteStatus(msg)
                                .testTag("mcp_server_copied_notice"),
                        )
                    }
                }
            }
        }

        // ---- Approval Prompt Timeout Presets (WCAG 2.2 SC 2.2.1 G180) ----
        item {
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Text(
                        text = stringResource(R.string.settings_mcp_control_center_approval_timeout_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_mcp_control_center_approval_timeout_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                    ) {
                        for (presetMs in McpPolicyController.APPROVAL_TIMEOUT_PRESETS_MS) {
                            val seconds = presetMs / 1000L
                            ThemedChip(
                                selected = approvalTimeoutMs == presetMs,
                                onClick = { host.setMcpApprovalTimeoutMs(presetMs) },
                                label = { Text("${seconds}s") },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_approval_timeout_${seconds}s"),
                            )
                        }
                    }
                }
            }
        }

        // ---- Quick Permission Governance Presets ----
        item {
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Text(
                        text = stringResource(R.string.settings_mcp_control_center_quick_permission_profiles),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_mcp_control_center_switch_quickly_between_locked_down),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    ThemedFlowActionRow {
                        for (profile in McpPermissionProfile.entries) {
                            ThemedButton(
                                onClick = {
                                    host.applyMcpPermissionProfile(profile)
                                    presetNotice =
                                        context.getString(
                                            R.string.settings_mcp_control_center_applied_preset,
                                            context.getString(profile.labelRes()),
                                        )
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("mcp_profile_${profile.name.lowercase()}"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(profile.labelRes()))
                            }
                        }
                    }
                    presetNotice?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            modifier =
                            Modifier
                                .linkpointPoliteStatus(msg)
                                .testTag("mcp_preset_confirmation_notice"),
                        )
                    }
                }
            }
        }

        // ---- Per-Tool Permission Matrix ----
        item {
            ThemedSectionTitle(pluralStringResource(R.plurals.shell_mcp_per_tool_permissions, McpCatalog.TOOLS.size, McpCatalog.TOOLS.size))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                ThemedChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text(stringResource(R.string.settings_controller_mapping_dia_all)) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                )
                for (cat in McpToolCategory.entries) {
                    ThemedChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(stringResource(cat.labelRes())) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    )
                }
            }
        }

        val filteredTools =
            if (selectedCategory == null) {
                McpCatalog.TOOLS
            } else {
                McpCatalog.TOOLS.filter { it.category == selectedCategory }
            }
        items(filteredTools, key = { it.name }) { tool ->
            val currentPerm = permissions[tool.name] ?: tool.defaultPermission
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = tool.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = stringResource(tool.category.labelRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary,
                        )
                    }
                    Text(
                        text = tool.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (perm in McpToolPermission.entries) {
                            val disabledAllow = tool.requireConfirmationFloor && perm == McpToolPermission.ALLOW
                            ThemedEntityFilterChip(
                                label = stringResource(perm.labelRes()),
                                entityName = tool.title,
                                selected = currentPerm == perm,
                                enabled = !disabledAllow,
                                onClick = { host.setMcpToolPermission(tool.name, perm) },
                                modifier = Modifier.testTag("mcp_perm_${tool.name}_${perm.name.lowercase()}"),
                            )
                        }
                    }
                    if (tool.requireConfirmationFloor) {
                        Text(
                            text =
                            stringResource(
                                R.string.settings_mcp_control_center_safety_floor_world_building_tools,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.tertiary,
                        )
                    }
                }
            }
        }

        // ---- Live Audit Trail ----
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedSectionTitle(stringResource(R.string.shell_mcp_live_audit_trail, auditLog.size))
                if (auditLog.isNotEmpty()) {
                    ThemedButton(
                        onClick = { showClearAuditConfirm = true },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("mcp_clear_audit_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.settings_cache_settings_clear))
                    }
                }
            }
        }

        if (auditLog.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.settings_mcp_control_center_no_agent_tool_calls_recorded),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else {
            items(auditLog.take(30), key = { it.id }) { entry ->
                val toneColor =
                    when (entry.decision) {
                        McpAuditDecision.KILLED,
                        McpAuditDecision.DENIED_BY_USER,
                        McpAuditDecision.DENIED_BY_POLICY,
                        -> cs.error

                        McpAuditDecision.TIMED_OUT, McpAuditDecision.ERROR -> cs.tertiary

                        else -> cs.primary
                    }
                ThemedSurface(
                    role = ThemedSurfaceRole.CARD,
                    containerColor = cs.surfaceContainerLowest,
                    shape = look.cardShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val auditTime = LocaleFormatters.formatLocalizedTime(entry.timestampMs)
                            Text(
                                text = "$auditTime · ${entry.action}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(entry.decision.labelRes()),
                                style = MaterialTheme.typography.labelSmall,
                                color = toneColor,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = "${entry.clientName} — ${entry.summary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }

    if (showRotateTokenConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_mcp_confirm_rotate_token_title),
            message = stringResource(R.string.settings_mcp_confirm_rotate_token_message),
            confirmLabel = stringResource(R.string.settings_mcp_control_center_rotate_token),
            onConfirm = {
                showRotateTokenConfirm = false
                host.rotateMcpBearerToken()
                copiedNotice = context.getString(R.string.settings_mcp_control_center_bearer_token_rotated_notice)
            },
            onDismiss = { showRotateTokenConfirm = false },
            confirmTestTag = "mcp_rotate_token_confirm",
        )
    }

    if (showClearAuditConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_mcp_confirm_clear_audit_title),
            message =
            pluralStringResource(
                R.plurals.settings_mcp_confirm_clear_audit_message,
                auditLog.size,
                auditLog.size,
            ),
            confirmLabel = stringResource(R.string.settings_cache_settings_clear),
            onConfirm = {
                showClearAuditConfirm = false
                host.clearMcpAuditLog()
            },
            onDismiss = { showClearAuditConfirm = false },
            confirmTestTag = "mcp_clear_audit_confirm",
        )
    }
}

@Composable
private fun QuickRoutinesMcpCard(host: ViewerHost) {
    val cs = MaterialTheme.colorScheme
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mcp_quick_routines_card"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.quick_routines_section_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.quick_routines_mcp_card_summary),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            QuickRoutinesSection(
                host = host,
                showSectionTitle = false,
            )
        }
    }
}

@Composable
private fun AppFunctionsControlCard(
    syncState: app.linkpoint.viewer.appfunctions.AppFunctionsSyncSnapshot,
    killEngaged: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mcp_app_functions_card"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(look.densityTokens.listSpacing),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(look.densityTokens.listSpacing),
            ) {
                Icon(Icons.Filled.SmartToy, contentDescription = null, tint = cs.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_mcp_appfunctions_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val syncSummary = when {
                        killEngaged -> pluralStringResource(
                            R.plurals.settings_mcp_appfunctions_kill_switch_summary,
                            syncState.totalFunctionCount,
                            syncState.totalFunctionCount,
                        )

                        syncState.masterEnabled -> pluralStringResource(
                            R.plurals.settings_mcp_appfunctions_enabled_summary,
                            syncState.totalFunctionCount,
                            syncState.enabledFunctionCount,
                            syncState.totalFunctionCount,
                        )

                        else -> pluralStringResource(
                            R.plurals.settings_mcp_appfunctions_disabled_summary,
                            syncState.totalFunctionCount,
                            syncState.totalFunctionCount,
                        )
                    }
                    Text(
                        text = syncSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (killEngaged) cs.error else cs.onSurfaceVariant,
                    )
                }
                ThemedSurface(
                    role = ThemedSurfaceRole.BADGE,
                    containerColor = if (syncState.enabledFunctionCount > 0) {
                        cs.primaryContainer
                    } else {
                        cs.surfaceVariant
                    },
                    shape = look.cardShape,
                    useDefaultBorder = false,
                ) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.settings_mcp_appfunctions_synced_badge,
                            syncState.totalFunctionCount,
                            syncState.enabledFunctionCount,
                            syncState.totalFunctionCount,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (syncState.enabledFunctionCount > 0) {
                            cs.onPrimaryContainer
                        } else {
                            cs.onSurfaceVariant
                        },
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("mcp_app_functions_synced_count"),
                    )
                }
            }

            ThemedSwitchRow(
                title = stringResource(R.string.settings_mcp_appfunctions_master_switch_title),
                summary = stringResource(R.string.settings_mcp_appfunctions_master_switch_summary),
                checked = syncState.masterEnabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("mcp_app_functions_switch"),
            )

            if (!syncState.isPlatformSupported) {
                Text(
                    text = stringResource(R.string.settings_mcp_appfunctions_requires_api36),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ExternalRoutineIntentSection(
    host: ViewerHost,
    onCopyToken: (label: String, token: String) -> Unit,
) {
    val context = LocalContext.current
    val enabled by host.externalRoutineIntentEnabled.collectAsState()
    val triggerToken by host.externalRoutineTriggerToken.collectAsState()
    ExternalRoutineIntentCard(
        enabled = enabled,
        triggerToken = triggerToken,
        onToggleEnabled = { host.setExternalRoutineIntentEnabled(it) },
        onCopyToken = {
            if (triggerToken.isNotEmpty()) {
                onCopyToken(context.getString(R.string.external_routine_intent_token_label), triggerToken)
            }
        },
        onRotateToken = { host.rotateExternalRoutineTriggerToken() },
    )
}

@Composable
private fun ExternalRoutineIntentCard(
    enabled: Boolean,
    triggerToken: String,
    onToggleEnabled: (Boolean) -> Unit,
    onCopyToken: () -> Unit,
    onRotateToken: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mcp_external_routine_intent_card"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Text(
                text = stringResource(R.string.external_routine_intent_card_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.external_routine_intent_card_summary),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            ThemedSwitchRow(
                title = stringResource(R.string.external_routine_intent_toggle_label),
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("mcp_external_routine_intent_switch"),
            )
            if (enabled) {
                Text(
                    text = stringResource(R.string.external_routine_intent_token_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                val maskedToken = if (triggerToken.length >= 8) {
                    "${triggerToken.take(4)}••••••••${triggerToken.takeLast(4)}"
                } else {
                    "••••••••"
                }
                Text(
                    text = maskedToken,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("mcp_external_routine_intent_token"),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = onCopyToken,
                        enabled = triggerToken.isNotEmpty(),
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier.testTag("mcp_external_routine_intent_copy"),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.external_routine_intent_copy_token))
                    }
                    ThemedButton(
                        onClick = onRotateToken,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.testTag("mcp_external_routine_intent_rotate"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.external_routine_intent_rotate_token))
                    }
                }
            }
        }
    }
}

private fun buildMcpClientConfigSnippet(
    accessScope: McpAccessScope,
    primaryDisplayUrl: String,
    token: String,
    relayToken: String,
    tlsFingerprint: String?,
): String = if (accessScope == McpAccessScope.INTERNET_RELAY) {
    """
        {
          "mcpServers": {
            "linkpoint": {
              "type": "websocket-relay",
              "relayUrl": "$primaryDisplayUrl",
              "headers": {
                "Authorization": "Bearer $relayToken"
              },
              "envelope": {
                "bearerToken": "$token"
              }
            }
          }
        }
    """.trimIndent()
} else {
    val tlsLine =
        tlsFingerprint
            ?.let { fp ->
                ",\n          \"tlsFingerprintSha256\": \"$fp\""
            }.orEmpty()
    """
        {
          "mcpServers": {
            "linkpoint": {
              "type": "streamable-http",
              "url": "$primaryDisplayUrl"$tlsLine,
              "headers": {
                "Authorization": "Bearer $token"
              }
            }
          }
        }
    """.trimIndent()
}

@Composable
private fun McpCopyConnectionBlockButton(
    accessScope: McpAccessScope,
    relayUrlStored: String,
    primaryDisplayUrl: String,
    token: String,
    relayToken: String,
    tlsFingerprint: String?,
    serverRunning: Boolean,
    onCopy: (String, String, Boolean) -> Unit,
) {
    val connectionBlockLabel =
        stringResource(R.string.settings_mcp_control_center_clipboard_label_connection_block)
    ThemedButton(
        onClick = {
            // Internet first (Joe, Dec 18, 2026): when a relay URL is
            // configured the block carries the relay's client address -
            // reachable from anywhere, phone dials out, no PC/bridge -
            // even before the relay scope is selected, with the scope
            // step named as the NOT READY reason until it is.
            val relayConfigured = relayUrlStored.isNotBlank() &&
                !McpConnectionBlock.isPlaceholderEndpoint(relayUrlStored)
            onCopy(
                connectionBlockLabel,
                McpConnectionBlock.build(
                    transport = if (relayConfigured) {
                        McpConnectionBlock.TRANSPORT_RELAY
                    } else {
                        McpConnectionBlock.TRANSPORT_HTTP
                    },
                    endpointUrl = if (relayConfigured) {
                        McpConnectionBlock.clientRelayEndpoint(relayUrlStored)
                    } else {
                        primaryDisplayUrl
                    },
                    bearerToken = token,
                    relayToken = if (relayConfigured) relayToken else null,
                    tlsFingerprintSha256 = tlsFingerprint,
                    serverRunning = serverRunning &&
                        (!relayConfigured || accessScope == McpAccessScope.INTERNET_RELAY),
                    extraProblem = if (
                        relayConfigured && accessScope != McpAccessScope.INTERNET_RELAY
                    ) {
                        "select the Internet WSS Relay scope in Linkpoint so " +
                            "the phone connects out to this relay address"
                    } else {
                        null
                    },
                ),
                true,
            )
        },
        modifier =
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("mcp_copy_connection_block_button"),
        variant = ThemedButtonVariant.TONAL,
    ) {
        Icon(
            Icons.Filled.ContentCopy,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(
                R.string.settings_mcp_control_center_copy_connection_block,
            ),
        )
    }
}

@Composable
private fun McpKillSwitchCard(
    killEngaged: Boolean,
    onResetKillSwitch: () -> Unit,
    onTriggerKillSwitch: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val errorColors = cs.opaqueContainerColors(ContainerTone.ERROR)
    ThemedCard(
        containerColor = if (killEngaged) errorColors.container else null,
        contentColor = if (killEngaged) errorColors.content else null,
        border = if (killEngaged) BorderStroke(width = 2.dp, color = cs.error) else null,
        accentBarColor = if (killEngaged) cs.error else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Icon(
                    imageVector = if (killEngaged) Icons.Filled.Dangerous else Icons.Filled.Shield,
                    contentDescription = stringResource(
                        if (killEngaged) R.string.shell_mcp_kill_switch_engaged_cd else R.string.shell_mcp_safety_active_cd,
                    ),
                    tint = if (killEngaged) errorColors.content else cs.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            if (killEngaged) {
                                R.string.shell_mcp_emergency_kill_switch_engaged
                            } else {
                                R.string.shell_mcp_agent_safety_kill_switch
                            },
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (killEngaged) cs.onErrorContainer else cs.onSurface,
                    )
                    Text(
                        text = stringResource(
                            if (killEngaged) {
                                R.string.shell_mcp_kill_switch_halted_desc
                            } else {
                                R.string.shell_mcp_kill_switch_ready_desc
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (killEngaged) cs.onErrorContainer else cs.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (killEngaged) {
                    ThemedButton(
                        onClick = onResetKillSwitch,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("mcp_rearm_kill_switch_button"),
                    ) {
                        Text(stringResource(R.string.settings_mcp_control_center_re_arm_mcp_server))
                    }
                } else {
                    ThemedButton(
                        onClick = onTriggerKillSwitch,
                        colors =
                        ButtonDefaults.buttonColors(
                            containerColor = cs.error,
                            contentColor = cs.onError,
                        ),
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("mcp_kill_switch_button"),
                    ) {
                        Icon(Icons.Filled.Dangerous, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_mcp_control_center_emergency_kill_switch))
                    }
                }
            }
        }
    }
}

@Composable
private fun McpCodeBlockSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    ThemedSurface(
        role = ThemedSurfaceRole.TILE,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = LocalLinkpointLook.current.inputShape,
        useDefaultBorder = false,
        modifier = modifier.fillMaxWidth(),
        content = content,
    )
}
