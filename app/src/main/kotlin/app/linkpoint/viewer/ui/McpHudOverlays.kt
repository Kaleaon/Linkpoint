package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dangerous
import androidx.compose.material.icons.filled.MoreTime
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpRelayProtocol
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.NonModalPanelFocusEffect
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedHudSurface
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.delay

/**
 * Pure, JVM-testable announcement formatting helpers for MCP HUD overlays and approval cards
 * (WCAG 2.2 SC 4.1.3).
 */
data class McpHudAnnouncementLabels(
    val approvalRequest: String =
        "Agent action request: %1\$s wants to run %2\$s (%3\$s). Expires in %4\$d seconds.",
    val expiryWarning: String = "%1\$d seconds remaining to approve or deny %2\$s.",
    val approvalExtended: String = "Extended timer for %1\$s. %2\$d seconds remaining.",
    val killSwitchAlert: String = "MCP emergency kill switch engaged. All agent actions halted.",
    val pendingNone: String = "No pending MCP approvals.",
    val pendingOne: String = "1 pending MCP approval.",
    val pendingMany: String = "%1\$d pending MCP approvals.",
)

private fun String.mcpHudFormat(vararg args: Any): String = LocaleFormatters.format(this, *args)

object McpHudAnnouncementDefaults {
    const val EXPIRY_WARNING_THRESHOLD_SEC: Long = 20L

    fun formatApprovalRequestAnnouncement(
        pending: McpPendingApproval,
        initialRemainingSec: Long,
        labels: McpHudAnnouncementLabels = McpHudAnnouncementLabels(),
    ): String {
        val sec = initialRemainingSec.coerceAtLeast(0L)
        return labels.approvalRequest.mcpHudFormat(
            pending.clientName,
            pending.toolTitle,
            pending.category.label,
            sec,
        )
    }

    fun formatExpiryWarningAnnouncement(
        toolTitle: String,
        remainingSec: Long,
        labels: McpHudAnnouncementLabels = McpHudAnnouncementLabels(),
    ): String {
        val sec = remainingSec.coerceAtLeast(1L)
        return labels.expiryWarning.mcpHudFormat(sec, toolTitle)
    }

    fun formatApprovalExtendedAnnouncement(
        toolTitle: String,
        newRemainingSec: Long,
        labels: McpHudAnnouncementLabels = McpHudAnnouncementLabels(),
    ): String {
        val sec = newRemainingSec.coerceAtLeast(1L)
        return labels.approvalExtended.mcpHudFormat(toolTitle, sec)
    }

    fun formatKillSwitchAlert(
        labels: McpHudAnnouncementLabels = McpHudAnnouncementLabels(),
    ): String = labels.killSwitchAlert

    fun formatPendingCountStatus(
        pendingCount: Int,
        labels: McpHudAnnouncementLabels = McpHudAnnouncementLabels(),
    ): String = when (pendingCount) {
        0 -> labels.pendingNone
        1 -> labels.pendingOne
        else -> labels.pendingMany.mcpHudFormat(pendingCount)
    }
}

@Composable
private fun rememberMcpHudAnnouncementLabels(): McpHudAnnouncementLabels = McpHudAnnouncementLabels(
    approvalRequest = stringResource(R.string.settings_mcp_hud_announce_approval_request),
    expiryWarning = stringResource(R.string.settings_mcp_hud_announce_expiry_warning),
    approvalExtended = stringResource(R.string.settings_mcp_hud_announce_approval_extended),
    killSwitchAlert = stringResource(R.string.settings_mcp_hud_announce_kill_switch),
    pendingNone = stringResource(R.string.settings_mcp_hud_announce_pending_none),
    pendingOne = stringResource(R.string.settings_mcp_hud_announce_pending_one),
    pendingMany = stringResource(R.string.settings_mcp_hud_announce_pending_many),
)

/**
 * Pure state machine that emits at most one assertive expiry warning per deadline window when
 * the countdown crosses [McpHudAnnouncementDefaults.EXPIRY_WARNING_THRESHOLD_SEC] (20s per WCAG
 * 2.2 SC 2.2.1 SCR16), resetting when [onDeadlineChanged] observes an extended deadline and
 * preventing 500 ms countdown tick speech spam.
 */
class McpApprovalExpiryTracker {
    private var warned: Boolean = false
    private var lastExpiresAtMs: Long? = null

    fun reset() {
        warned = false
    }

    /**
     * Records the current deadline and resets the warning latch whenever [expiresAtMs] increases
     * (e.g. after the user taps Extend). Returns `true` if the deadline was extended.
     */
    fun onDeadlineChanged(expiresAtMs: Long): Boolean {
        val previous = lastExpiresAtMs
        lastExpiresAtMs = expiresAtMs
        if (previous != null && expiresAtMs > previous) {
            warned = false
            return true
        }
        return false
    }

    fun onTick(
        remainingSec: Long,
        toolTitle: String,
        labels: McpHudAnnouncementLabels = McpHudAnnouncementLabels(),
    ): String? {
        if (warned || remainingSec <= 0L || remainingSec > McpHudAnnouncementDefaults.EXPIRY_WARNING_THRESHOLD_SEC) {
            return null
        }
        warned = true
        return McpHudAnnouncementDefaults.formatExpiryWarningAnnouncement(toolTitle, remainingSec, labels)
    }
}

/**
 * Compact persistent HUD chip displayed whenever the Local MCP Server is running, offering
 * an always-reachable one-tap **Kill Switch** directly over the 3D viewport.
 */
@Composable
fun McpHudKillSwitchChip(
    killSwitchEngaged: Boolean,
    pendingCount: Int,
    onKillSwitch: () -> Unit,
    onOpenCenter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val labels = rememberMcpHudAnnouncementLabels()
    var killSwitchAlert by remember { mutableStateOf("") }
    var pendingStatus by remember { mutableStateOf("") }
    var prevPendingCount by remember { mutableIntStateOf(pendingCount) }

    LaunchedEffect(killSwitchEngaged, labels) {
        killSwitchAlert = if (killSwitchEngaged) {
            McpHudAnnouncementDefaults.formatKillSwitchAlert(labels)
        } else {
            ""
        }
    }

    LaunchedEffect(pendingCount, killSwitchEngaged, labels) {
        if (!killSwitchEngaged && (pendingCount != prevPendingCount || pendingCount > 0)) {
            pendingStatus = McpHudAnnouncementDefaults.formatPendingCountStatus(pendingCount, labels)
        }
        prevPendingCount = pendingCount
    }

    val haltedLabel = stringResource(R.string.settings_mcp_hud_chip_halted)
    val label = when {
        killSwitchEngaged -> haltedLabel
        pendingCount > 0 -> stringResource(R.string.settings_mcp_hud_chip_kill_count, pendingCount)
        else -> stringResource(R.string.settings_mcp_hud_chip_kill)
    }
    val contentDesc = if (killSwitchEngaged) {
        haltedLabel
    } else {
        stringResource(R.string.settings_mcp_hud_chip_kill_description)
    }
    Box(modifier = modifier) {
        if (killSwitchAlert.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointAssertiveAlert(killSwitchAlert)
                    .testTag("mcp_kill_switch_live_alert"),
            )
        }
        if (pendingStatus.isNotBlank() && !killSwitchEngaged) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(pendingStatus)
                    .testTag("mcp_pending_count_live_status"),
            )
        }
        ThemedHudChip(
            label = label,
            icon = Icons.Filled.Dangerous,
            active = !killSwitchEngaged,
            stateDescription = if (killSwitchEngaged) {
                stringResource(R.string.shell_mcp_state_halted)
            } else {
                stringResource(R.string.my_environments_active_badge)
            },
            accent = cs.error,
            onClick = if (killSwitchEngaged) onOpenCenter else onKillSwitch,
            modifier = Modifier
                .widthIn(min = 48.dp)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = contentDesc }
                .testTag("world_mcp_kill_switch_chip"),
        )
    }
}

/**
 * Non-blocking **Agent Action Approval Card** sliding into the 3D HUD when an external MCP client
 * invokes an `ASK`-guarded tool, with a live fail-safe countdown timer and Kill Switch button.
 */
@Composable
fun McpApprovalOverlayCard(
    pending: McpPendingApproval,
    queueCount: Int,
    onDecision: (requestId: String, choice: McpApprovalChoice) -> Unit,
    onKillSwitch: () -> Unit,
    modifier: Modifier = Modifier,
    onExtend: (requestId: String) -> Unit = {},
    restoreFocusRequester: FocusRequester? = null,
) {
    val cs = MaterialTheme.colorScheme
    val cardTitle = stringResource(R.string.settings_mcp_hud_agent_action_request)
    val headerFocusRequester = remember { FocusRequester() }
    val initialRemainingSec = remember(pending.id) {
        ((pending.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
    }
    var remainingSec by remember(pending.id) {
        mutableLongStateOf(initialRemainingSec)
    }
    val labels = rememberMcpHudAnnouncementLabels()
    val requestAnnouncement = remember(pending.id, labels) {
        McpHudAnnouncementDefaults.formatApprovalRequestAnnouncement(pending, initialRemainingSec, labels)
    }
    val expiryTracker = remember(pending.id) { McpApprovalExpiryTracker() }
    var expiryWarning by remember(pending.id) { mutableStateOf("") }
    var extensionStatus by remember(pending.id) { mutableStateOf("") }

    NonModalPanelFocusEffect(
        panelFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = pending.id,
    )

    LaunchedEffect(pending.id, pending.expiresAtMs, labels) {
        val updatedRemaining = ((pending.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        remainingSec = updatedRemaining
        if (expiryTracker.onDeadlineChanged(pending.expiresAtMs)) {
            expiryWarning = ""
            extensionStatus = McpHudAnnouncementDefaults.formatApprovalExtendedAnnouncement(
                toolTitle = pending.toolTitle,
                newRemainingSec = updatedRemaining,
                labels = labels,
            )
        }
        expiryTracker.onTick(remainingSec, pending.toolTitle, labels)?.let { expiryWarning = it }
        while (remainingSec > 0L) {
            delay(500L)
            remainingSec = ((pending.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            expiryTracker.onTick(remainingSec, pending.toolTitle, labels)?.let { expiryWarning = it }
        }
    }

    val isWarningPhase = remainingSec <= McpHudAnnouncementDefaults.EXPIRY_WARNING_THRESHOLD_SEC

    ThemedHudSurface(
        modifier = modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .semantics { paneTitle = cardTitle }
            .testTag("mcp_approval_card"),
        accentColor = if (isWarningPhase) cs.error else cs.primary,
        borderOverride = BorderStroke(1.5.dp, if (isWarningPhase) cs.error else cs.primary),
        showTopStrip = true,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointAssertiveAlert(requestAnnouncement)
                    .testTag("mcp_approval_live_alert"),
            )
            if (expiryWarning.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .linkpointAssertiveAlert(expiryWarning)
                        .testTag("mcp_approval_expiry_warning"),
                )
            }
            if (extensionStatus.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .linkpointPoliteStatus(extensionStatus)
                        .testTag("mcp_approval_extension_status"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Filled.SmartToy, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                    Text(
                        text = cardTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.linkpointFocusableHeader(headerFocusRequester),
                    )
                }
                Text(
                    text = if (queueCount > 1) {
                        pluralStringResource(R.plurals.shell_mcp_hud_queued_countdown, queueCount - 1, remainingSec, queueCount - 1)
                    } else {
                        "${remainingSec}s"
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = if (isWarningPhase) cs.error else cs.tertiary,
                )
            }

            Text(
                text = stringResource(R.string.settings_mcp_hud_wants_to_run, pending.clientName, pending.toolTitle, pending.category.label),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            if (McpRelayProtocol.isUntrustedRelayClientName(pending.clientName)) {
                Text(
                    text = stringResource(R.string.settings_mcp_hud_untrusted_relay_identity),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.error,
                )
            }
            Surface(
                color = cs.surfaceContainerLowest,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${pending.toolName}: ${pending.argumentsSummary}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = { onDecision(pending.id, McpApprovalChoice.APPROVE_ONCE) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mcp_approve_once_button"),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.settings_mcp_hud_approve))
                }
                ThemedButton(
                    onClick = { onDecision(pending.id, McpApprovalChoice.DENY) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mcp_deny_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.settings_mcp_hud_deny))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = { onExtend(pending.id) },
                    enabled = pending.canExtend,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("mcp_extend_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.MoreTime, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.settings_mcp_hud_extend))
                }
                ThemedButton(
                    onClick = onKillSwitch,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    border = BorderStroke(1.dp, cs.error),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mcp_approval_kill_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.settings_mcp_hud_kill_switch))
                }
            }

            if (pending.canApproveForSession) {
                ThemedButton(
                    onClick = { onDecision(pending.id, McpApprovalChoice.APPROVE_FOR_SESSION) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mcp_approve_session_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.settings_mcp_hud_allow_for_session))
                }
            }
        }
    }
}
