package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ExperiencePermissionDecision
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDockedSheetSurface
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointHeading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Pure detector identifying region restart / simulator shutdown estate alerts from
 * [NotificationKind.SIMULATOR_ALERT] records so evacuation actions (`TELEPORT HOME`, `STAY`,
 * `DISMISS`) can be surfaced immediately.
 */
object RegionRestartAlertDetector {
    private val RESTART_PATTERNS = listOf(
        "region restart",
        "region is restarting",
        "region will restart",
        "simulator is restarting",
        "simulator will restart",
        "will restart in",
        "restarting in",
        "restart for maintenance",
        "shutting down",
        "shut down in",
        "going down for",
        "rolling restart",
    )

    fun isRegionRestartAlert(record: NotificationRecord): Boolean {
        if (record.kind != NotificationKind.SIMULATOR_ALERT) return false
        return isRegionRestartMessage(record.title, record.body)
    }

    fun isRegionRestartMessage(title: String, body: String): Boolean {
        val combined = "${title.lowercase(Locale.ROOT)} ${body.lowercase(Locale.ROOT)}"
        return RESTART_PATTERNS.any { combined.contains(it) }
    }
}

/**
 * Unified representation of all six Second Life system moments managed by [SystemDialogSheetHost],
 * ordered by deterministic [priority] (lower value = higher urgency).
 */
sealed class SystemDialogMoment(val priority: Int) {
    /** Priority 0: High-risk `PERMISSION_DEBIT` / elevated script permission (bypasses DND). */
    data class CautionScriptPermission(val prompt: ScriptPermissionPrompt) : SystemDialogMoment(0)

    /** Priority 1: Region restart / estate evacuation alert (bypasses DND). */
    data class RegionRestartAlert(val record: NotificationRecord) : SystemDialogMoment(1)

    /** Priority 2: Incoming teleport lure or teleport request. */
    data class TeleportOffer(val offer: PendingOffer) : SystemDialogMoment(2)

    /** Priority 3: Confirmed L$ payment prompt (`PayPriceReply` + two-step `MoneyTransferRequest`). */
    data class PaymentPrompt(val target: PaymentTarget) : SystemDialogMoment(3)

    /** Priority 4: Inventory offer, friendship offer, or group invitation. */
    data class InventoryOrSocialOffer(val offer: PendingOffer) : SystemDialogMoment(4)

    /** Priority 5: Standard script runtime permission (`llRequestPermissions`). */
    data class ScriptPermission(val prompt: ScriptPermissionPrompt) : SystemDialogMoment(5)

    /** Priority 5: Second Life Experience permission request (`ExperiencePermissionRequest`). */
    data class ExperiencePermission(val prompt: ExperiencePermissionPrompt) : SystemDialogMoment(5)

    /** Priority 6: General simulator / estate alert (`NotificationKind.SIMULATOR_ALERT`). */
    data class SimulatorAlert(val record: NotificationRecord) : SystemDialogMoment(6)

    /** Priority 7: Scripted object dialog (`llDialog` / `llTextBox`). */
    data class ScriptDialogPrompt(val dialog: ScriptDialog) : SystemDialogMoment(7)
}

/**
 * Pure deterministic queue builder for [SystemDialogSheetHost].
 * Prioritizes:
 * 1. Caution script permissions (`requiresCaution`) — always surfaced even under DND/zen.
 * 2. Region restart alerts (`NotificationKind.SIMULATOR_ALERT` matching restart detector) — always surfaced.
 * 3. Teleport lures & teleport requests.
 * 4. L$ payment prompts.
 * 5. Inventory & social offers.
 * 6. Standard script permissions.
 * 7. General simulator alerts.
 * 8. `llDialog` / `llTextBox` prompts.
 */
object SystemDialogQueueBuilder {
    fun buildQueue(
        scriptPermissions: List<ScriptPermissionPrompt>,
        notifications: List<NotificationRecord>,
        offers: List<PendingOffer>,
        paymentTarget: PaymentTarget?,
        dialogs: List<ScriptDialog>,
        doNotDisturb: Boolean,
        isZen: Boolean = false,
        experiencePermissions: List<ExperiencePermissionPrompt> = emptyList(),
    ): List<SystemDialogMoment> {
        val moments = mutableListOf<SystemDialogMoment>()

        // 0. Caution script permissions always bypass DND and Zen mode for account safety.
        scriptPermissions.filter { it.requiresCaution }.forEach {
            moments += SystemDialogMoment.CautionScriptPermission(it)
        }

        // 1. Region restart alerts always bypass DND so residents can evacuate before shutdown.
        val unreadAlerts = notifications.filter {
            it.kind == NotificationKind.SIMULATOR_ALERT && it.status == NotificationStatus.UNREAD
        }
        val (restartAlerts, generalAlerts) = unreadAlerts.partition {
            RegionRestartAlertDetector.isRegionRestartAlert(it)
        }
        restartAlerts.forEach { moments += SystemDialogMoment.RegionRestartAlert(it) }

        // 3. User-initiated payment target always surfaces regardless of DND.
        if (paymentTarget != null) {
            moments += SystemDialogMoment.PaymentPrompt(paymentTarget)
        }

        if (!doNotDisturb && !isZen) {
            // 2. Teleport lures & teleport requests
            val (teleportOffers, otherOffers) = offers.partition {
                it is PendingOffer.Lure || it is PendingOffer.TeleportRequest
            }
            teleportOffers.forEach { moments += SystemDialogMoment.TeleportOffer(it) }

            // 4. Inventory offers, group invitations, friend requests
            otherOffers.forEach { moments += SystemDialogMoment.InventoryOrSocialOffer(it) }

            // 5. Standard (non-caution) script permissions & Experience permission prompts
            scriptPermissions.filterNot { it.requiresCaution }.forEach {
                moments += SystemDialogMoment.ScriptPermission(it)
            }
            experiencePermissions.forEach {
                moments += SystemDialogMoment.ExperiencePermission(it)
            }

            // 6. General simulator alerts
            generalAlerts.forEach { moments += SystemDialogMoment.SimulatorAlert(it) }

            // 7. Script dialogs (llDialog / llTextBox)
            dialogs.forEach { moments += SystemDialogMoment.ScriptDialogPrompt(it) }
        } else {
            // Worn HUD dialogs bypass DND and Zen mode so residents can still operate AO/outfit/pose HUDs.
            dialogs.filter { it.isFromWornHud }.forEach {
                moments += SystemDialogMoment.ScriptDialogPrompt(it)
            }
        }

        return moments.sortedBy { it.priority }
    }
}

/**
 * Compact, non-blocking floating chip overlay for Auto-Pilot status so active walking/following
 * never compresses the 3D Filament viewport height.
 */
@Composable
fun AutoPilotFloatingChip(
    autoPilot: AutoPilotState,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (autoPilot is AutoPilotState.Idle) return
    val cs = MaterialTheme.colorScheme
    val label = when (autoPilot) {
        is AutoPilotState.Following ->
            "Following ${autoPilot.targetName} · ${LocaleFormatters.formatMeters(autoPilot.distanceMeters)}"

        is AutoPilotState.WalkingTo ->
            "Walking to ${autoPilot.label} · ${LocaleFormatters.formatMeters(autoPilot.distanceMeters)}"

        AutoPilotState.Idle -> ""
    }
    Surface(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .widthIn(max = 420.dp)
            .testTag("autopilot_status_banner"),
        shape = CircleShape,
        color = cs.secondaryContainer.copy(alpha = 0.94f),
        contentColor = cs.onSecondaryContainer,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.55f)),
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.DirectionsWalk,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            ThemedButton(
                onClick = onStop,
                variant = ThemedButtonVariant.TONAL,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("autopilot_stop_button"),
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.social_people_stop))
            }
        }
    }
}

/**
 * Single bottom-aligned overlay host consolidating all six Second Life system moments without
 * shifting or shrinking the 3D Filament viewport.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SystemDialogSheetHost(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    isZen: Boolean = false,
    renderPaymentModal: @Composable (PaymentTarget) -> Unit = { target ->
        LindenPaymentModal(
            host = host,
            target = target,
            onDismiss = host::dismissPaymentModal,
        )
    },
) {
    val session = host.session
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    var reconnectingNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isConnected) {
        if (isConnected) reconnectingNotice = null
    }
    val onDisconnected: (String) -> Unit = { reconnectingNotice = it }
    val scriptPermissions by session.scriptPermissions.collectAsState()
    val experiencePermissions by session.experiencePermissions.collectAsState()
    val notifications by session.notifications.collectAsState()
    val offers by session.offers.collectAsState()
    val dialogs by session.dialogs.collectAsState()
    val doNotDisturb by session.doNotDisturb.collectAsState()
    val paymentTarget by host.paymentTarget.collectAsState()

    val queue = remember(
        scriptPermissions,
        experiencePermissions,
        notifications,
        offers,
        paymentTarget,
        dialogs,
        doNotDisturb,
        isZen,
    ) {
        SystemDialogQueueBuilder.buildQueue(
            scriptPermissions = scriptPermissions,
            notifications = notifications,
            offers = offers,
            paymentTarget = paymentTarget,
            dialogs = dialogs,
            doNotDisturb = doNotDisturb,
            isZen = isZen,
            experiencePermissions = experiencePermissions,
        )
    }

    val active = queue.firstOrNull() ?: return
    val queueSize = queue.size

    when (active) {
        is SystemDialogMoment.CautionScriptPermission -> {
            ScriptCautionModal(
                prompt = active.prompt,
                onDeny = {
                    val _ = runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                        session.answerScriptPermission(active.prompt, grant = false)
                    }
                },
                onGrant = {
                    val _ = runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                        session.answerScriptPermission(active.prompt, grant = true)
                    }
                },
            )
        }

        is SystemDialogMoment.PaymentPrompt -> {
            renderPaymentModal(active.target)
        }

        is SystemDialogMoment.RegionRestartAlert -> {
            RegionRestartSheetContent(
                record = active.record,
                queueSize = queueSize,
                onTeleportHome = {
                    if (runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                            session.teleportHome()
                        }
                    ) {
                        session.dismissNotification(active.record.id)
                    }
                },
                onStay = { session.dismissNotification(active.record.id) },
                onDismiss = { session.dismissNotification(active.record.id) },
                modifier = modifier,
            )
        }

        is SystemDialogMoment.TeleportOffer -> {
            OfferSheetContent(
                host = host,
                offer = active.offer,
                queueSize = queueSize,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                reconnectingNotice = reconnectingNotice,
                onDisconnected = onDisconnected,
                modifier = modifier,
            )
        }

        is SystemDialogMoment.InventoryOrSocialOffer -> {
            OfferSheetContent(
                host = host,
                offer = active.offer,
                queueSize = queueSize,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                reconnectingNotice = reconnectingNotice,
                onDisconnected = onDisconnected,
                modifier = modifier,
            )
        }

        is SystemDialogMoment.ScriptPermission -> {
            ScriptPermissionSheetContent(
                host = host,
                prompt = active.prompt,
                queueSize = queueSize,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                reconnectingNotice = reconnectingNotice,
                onDisconnected = onDisconnected,
                modifier = modifier,
            )
        }

        is SystemDialogMoment.ExperiencePermission -> {
            ExperiencePermissionSheetContent(
                host = host,
                prompt = active.prompt,
                queueSize = queueSize,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                reconnectingNotice = reconnectingNotice,
                onDisconnected = onDisconnected,
                modifier = modifier,
            )
        }

        is SystemDialogMoment.SimulatorAlert -> {
            SimulatorAlertSheetContent(
                record = active.record,
                queueSize = queueSize,
                onDismiss = { session.dismissNotification(active.record.id) },
                modifier = modifier,
            )
        }

        is SystemDialogMoment.ScriptDialogPrompt -> {
            ScriptDialogSheetContent(
                host = host,
                dialog = active.dialog,
                queueSize = queueSize,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                reconnectingNotice = reconnectingNotice,
                onDisconnected = onDisconnected,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun SystemDialogSheetContainer(
    categoryLabel: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    queueSize: Int,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    sheetTestTag: String = "system_dialog_sheet",
    isUrgent: Boolean = false,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val density = LocalDensity.current
    val windowHeightDp = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val maxSheetHeight = if (windowHeightDp > 0.dp) {
        (windowHeightDp * 0.65f).coerceAtLeast(240.dp)
    } else {
        480.dp
    }
    val accent = if (isUrgent) cs.primary else cs.secondary

    ThemedDockedSheetSurface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .imePadding()
            .testTag("system_dialog_sheet_host"),
        accentColor = accent,
        paneTitleText = categoryLabel,
        showDragHandle = true,
        applyNavigationBarsPadding = false,
        applyImePadding = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .testTag(sheetTestTag),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = categoryLabel.uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.linkpointHeading(),
                    )
                    if (queueSize > 1) {
                        Surface(
                            shape = look.badgeShape,
                            color = cs.surfaceContainerHighest,
                            contentColor = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("system_dialog_queue_badge"),
                        ) {
                            Text(
                                text = stringResource(R.string.system_dialog_queue_counter, queueSize),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                ThemedButton(
                    onClick = onClose,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("system_dialog_close"),
                ) {
                    Text(
                        text = stringResource(R.string.system_dialog_close),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegionRestartSheetContent(
    record: NotificationRecord,
    queueSize: Int,
    onTeleportHome: () -> Unit,
    onStay: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val headline = record.title.ifBlank { "Region restart warning" }
    SystemDialogSheetContainer(
        categoryLabel = "ESTATE MESSAGE",
        icon = Icons.Filled.Warning,
        queueSize = queueSize,
        onClose = onDismiss,
        modifier = modifier,
        sheetTestTag = "region_restart_sheet",
        isUrgent = true,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = headline,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = cs.onSurface,
                modifier = Modifier.linkpointHeading(),
            )
            Text(
                text = record.body,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.linkpointAssertiveAlert(
                    announcement = "Estate message: $headline. ${record.body}",
                ),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = onTeleportHome,
                shape = CircleShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("region_restart_teleport_home"),
            ) {
                Text(stringResource(R.string.region_restart_teleport_home), fontWeight = FontWeight.Bold)
            }
            ThemedButton(
                onClick = onStay,
                variant = ThemedButtonVariant.OUTLINED,
                shape = CircleShape,
                border = BorderStroke(1.dp, cs.primary),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("region_restart_stay"),
            ) {
                Text(stringResource(R.string.region_restart_stay), color = cs.primary, fontWeight = FontWeight.SemiBold)
            }
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.OUTLINED,
                shape = CircleShape,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("region_restart_dismiss"),
            ) {
                Text(stringResource(R.string.region_restart_dismiss), color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SimulatorAlertSheetContent(
    record: NotificationRecord,
    queueSize: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    SystemDialogSheetContainer(
        categoryLabel = if (record.senderIsObject) "OBJECT ALERT" else "SIMULATOR ALERT",
        icon = Icons.Filled.NotificationsActive,
        queueSize = queueSize,
        onClose = onDismiss,
        modifier = modifier,
        sheetTestTag = "simulator_alert_sheet",
        isUrgent = record.modal,
    ) {
        if (record.subtitle.isNotBlank()) {
            Text(
                text = record.subtitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.linkpointHeading(),
            )
        }
        Text(
            text = record.body,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("simulator_alert_dismiss"),
            ) {
                Text(stringResource(R.string.shell_notification_center_dismiss))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfferSheetContent(
    host: ViewerHost,
    offer: PendingOffer,
    queueSize: Int,
    isConnected: Boolean,
    disconnectedMsg: String,
    reconnectingNotice: String?,
    onDisconnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val hideNames = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canShowNames()
    }
    val lureBlockedByRlva = remember(rlvaEnabled, rlvaRestrictions, offer) {
        rlvaEnabled && offer is PendingOffer.Lure &&
            !host.session.rlva.canAcceptTeleportLure(offer.fromAgentId)
    }
    val blockableSenderId = if (offer is PendingOffer.GroupInvitation) {
        null
    } else {
        offer.fromAgentId?.takeIf { it != UUID(0, 0) && it != host.session.selfId }
    }

    val (categoryLabel, icon) = when (offer) {
        is PendingOffer.Lure -> "TELEPORT LURE" to Icons.Filled.Place

        is PendingOffer.TeleportRequest -> "TELEPORT REQUEST" to Icons.Filled.Place

        is PendingOffer.Friend -> "FRIENDSHIP OFFER" to Icons.Filled.Groups

        is PendingOffer.InventoryOffer ->
            (if (offer.isTaskOffer) "OBJECT INVENTORY OFFER" else "INVENTORY OFFER") to Icons.Filled.Inventory2

        is PendingOffer.GroupInvitation -> "GROUP INVITATION" to Icons.Filled.Groups

        is PendingOffer.ConferenceInvitation -> "CONFERENCE INVITATION" to Icons.Filled.Groups
    }

    val displaySender = if (hideNames && offer !is PendingOffer.InventoryOffer) {
        "A resident"
    } else {
        offer.fromName.ifBlank { "—" }
    }

    SystemDialogSheetContainer(
        categoryLabel = categoryLabel,
        icon = icon,
        queueSize = queueSize,
        onClose = {
            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                host.session.declineOffer(offer)
            }
        },
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        sheetTestTag = "pending_offers_banner",
        isUrgent = offer is PendingOffer.Lure || offer is PendingOffer.TeleportRequest,
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "offer_reconnecting_banner")
        } else if (!reconnectingNotice.isNullOrBlank()) {
            Text(
                text = reconnectingNotice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        when (offer) {
            is PendingOffer.InventoryOffer -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = offer.text.ifBlank { offer.assetTypeLabel },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1f)
                            .linkpointHeading(),
                    )
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        Text(
                            text = offer.assetTypeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = if (offer.isTaskOffer) {
                        stringResource(R.string.system_dialog_offer_from_task, displaySender)
                    } else {
                        stringResource(R.string.system_dialog_offer_from, displaySender)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is PendingOffer.GroupInvitation -> {
                Text(
                    text = offer.groupName.ifBlank { "—" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.linkpointHeading(),
                )
                Text(
                    text = stringResource(R.string.system_dialog_group_invited_by, displaySender),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val paid = offer.membershipFee > 0
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (paid) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = if (paid) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.testTag("group_invite_fee_badge"),
                ) {
                    Text(
                        text = if (paid) {
                            "Enrollment fee: L$${offer.membershipFee} (charged upon joining)"
                        } else {
                            "Enrollment fee: L$0 (Free to join)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                if (offer.text.isNotBlank()) {
                    Text(
                        text = offer.text,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            is PendingOffer.ConferenceInvitation -> {
                Text(
                    text = offer.sessionName.ifBlank { "Conference" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.system_dialog_group_invited_by, displaySender),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (offer.text.isNotBlank()) {
                    Text(
                        text = offer.text,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            is PendingOffer.Lure, is PendingOffer.Friend, is PendingOffer.TeleportRequest -> {
                val what = when (offer) {
                    is PendingOffer.Lure -> "offered a teleport"
                    is PendingOffer.TeleportRequest -> "requested a teleport"
                    else -> "sent a friend request"
                }
                Text(
                    text = stringResource(R.string.system_dialog_offer_sender_action, displaySender, what),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.linkpointHeading(),
                )
                if (offer.text.isNotBlank()) {
                    Text(
                        text = offer.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (lureBlockedByRlva) {
                    Text(
                        text = stringResource(R.string.system_dialog_lure_rlva_blocked),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        val acceptLabel = when (offer) {
            is PendingOffer.GroupInvitation ->
                if (offer.membershipFee > 0) "Pay L$${offer.membershipFee} & Join" else "Join Group"

            is PendingOffer.ConferenceInvitation -> "Join"

            is PendingOffer.TeleportRequest -> "Send Teleport"

            is PendingOffer.Lure -> "Teleport"

            else -> "Accept"
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = {
                    if (runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                            host.session.acceptOffer(offer)
                        } && offer is PendingOffer.ConferenceInvitation
                    ) {
                        host.conferenceTarget.value = offer.sessionId to offer.sessionName
                    }
                },
                enabled = isConnected && !lureBlockedByRlva,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offer_accept_button"),
            ) {
                Text(acceptLabel)
            }
            ThemedButton(
                onClick = {
                    val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                        host.session.declineOffer(offer)
                    }
                },
                enabled = isConnected,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offer_decline_button"),
            ) {
                Text(stringResource(R.string.system_dialog_offer_decline))
            }
            if (blockableSenderId != null) {
                ThemedButton(
                    onClick = {
                        val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                            host.session.declineOffer(offer)
                            host.session.muteEntity(
                                blockableSenderId,
                                offer.fromName,
                                isObject = (offer as? PendingOffer.InventoryOffer)?.isTaskOffer == true,
                            )
                        }
                    },
                    enabled = isConnected,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offer_block_button"),
                ) {
                    Text(stringResource(R.string.system_dialog_offer_block), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun ScriptPermissionSheetContent(
    host: ViewerHost,
    prompt: ScriptPermissionPrompt,
    queueSize: Int,
    isConnected: Boolean,
    disconnectedMsg: String,
    reconnectingNotice: String?,
    onDisconnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val objectLabel = prompt.objectName.ifBlank { "Scripted Object" }
    val ownerLabel = prompt.objectOwner.ifBlank { "Unknown" }
    val permsLabel = prompt.permissionLabels.joinToString(", ")

    SystemDialogSheetContainer(
        categoryLabel = "SCRIPT PERMISSION",
        icon = Icons.Filled.Security,
        queueSize = queueSize,
        onClose = {
            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                host.session.answerScriptPermission(prompt, grant = false)
            }
        },
        modifier = modifier,
        sheetTestTag = "script_permission_banner",
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "script_permission_reconnecting_banner")
        } else if (!reconnectingNotice.isNullOrBlank()) {
            Text(
                text = reconnectingNotice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            text = objectLabel,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.linkpointHeading(),
        )
        Text(
            text = stringResource(R.string.system_dialog_script_owner, ownerLabel),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.social_social_and_rlva_requests, permsLabel),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.linkpointAssertiveAlert(
                announcement = "Script permission request from $objectLabel, owner $ownerLabel. Requests: $permsLabel",
            ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            ThemedButton(
                onClick = {
                    val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                        host.session.answerScriptPermission(prompt, grant = false)
                    }
                },
                enabled = isConnected,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = "Deny $permsLabel for $objectLabel (Owner: $ownerLabel)"
                    }
                    .testTag("script_permission_deny"),
            ) {
                Text(stringResource(R.string.social_social_and_rlva_deny))
            }
            ThemedButton(
                onClick = {
                    val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                        host.session.answerScriptPermission(prompt, grant = true)
                    }
                },
                enabled = isConnected,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = "Grant $permsLabel to $objectLabel (Owner: $ownerLabel)"
                    }
                    .testTag("script_permission_grant"),
            ) {
                Text(stringResource(R.string.social_social_and_rlva_grant))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExperiencePermissionSheetContent(
    host: ViewerHost,
    prompt: ExperiencePermissionPrompt,
    queueSize: Int,
    isConnected: Boolean,
    disconnectedMsg: String,
    reconnectingNotice: String?,
    onDisconnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    var isSubmitting by remember(prompt.experienceId) { mutableStateOf(false) }
    var actionError by remember(prompt.experienceId) { mutableStateOf<String?>(null) }

    val titleLabel = prompt.displayTitle
    val ownerLabel = prompt.displayOwner
    val objectLabel = prompt.displayObjectName
    val explanationLabel = stringResource(R.string.system_dialog_experience_permission_explanation)
    val summaryText = prompt.displayDescription
    val inlineError = actionError ?: reconnectingNotice

    fun submitDecision(decision: ExperiencePermissionDecision) {
        if (isSubmitting) return
        if (decision != ExperiencePermissionDecision.IGNORE && !isConnected) {
            actionError = disconnectedMsg
            onDisconnected(disconnectedMsg)
            return
        }
        isSubmitting = true
        actionError = null
        val _ = coroutineScope.launch {
            try {
                val result = host.session.answerExperiencePermission(prompt, decision)
                val err = result.exceptionOrNull()
                if (err != null) {
                    actionError = err.message?.takeIf { it.isNotBlank() } ?: disconnectedMsg
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                isSubmitting = false
            }
        }
    }

    SystemDialogSheetContainer(
        categoryLabel = "EXPERIENCE PERMISSION",
        icon = Icons.Filled.Security,
        queueSize = queueSize,
        onClose = { submitDecision(ExperiencePermissionDecision.IGNORE) },
        modifier = modifier,
        sheetTestTag = "experience_permission_banner",
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "experience_permission_reconnecting_banner")
        } else if (!inlineError.isNullOrBlank()) {
            Text(
                text = inlineError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("experience_permission_error"),
            )
        }
        Text(
            text = titleLabel,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.linkpointHeading(),
        )
        Text(
            text = stringResource(R.string.system_dialog_script_owner, ownerLabel),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (objectLabel.isNotBlank() && objectLabel != titleLabel) {
            Text(
                text = stringResource(R.string.system_dialog_experience_object_label, objectLabel),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (prompt.summary == null) {
            Text(
                text = stringResource(R.string.system_dialog_experience_id_label, prompt.experienceId.toString()),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (summaryText.isNotBlank()) {
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val announcementText = stringResource(
            R.string.system_dialog_experience_permission_announcement,
            titleLabel,
            ownerLabel,
            explanationLabel,
        )
        val blockContentDescription = stringResource(
            R.string.system_dialog_experience_block_cd,
            titleLabel,
            ownerLabel,
        )
        val ignoreContentDescription = stringResource(
            R.string.system_dialog_experience_ignore_cd,
            titleLabel,
            ownerLabel,
        )
        val allowContentDescription = stringResource(
            R.string.system_dialog_experience_allow_cd,
            titleLabel,
            ownerLabel,
        )
        Text(
            text = explanationLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.linkpointAssertiveAlert(
                announcement = announcementText,
            ),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = { submitDecision(ExperiencePermissionDecision.BLOCK) },
                enabled = isConnected && !isSubmitting,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = blockContentDescription
                    }
                    .testTag("experience_permission_block"),
            ) {
                Text(
                    text = stringResource(R.string.system_dialog_experience_block),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            ThemedButton(
                onClick = { submitDecision(ExperiencePermissionDecision.IGNORE) },
                enabled = !isSubmitting,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = ignoreContentDescription
                    }
                    .testTag("experience_permission_ignore"),
            ) {
                Text(stringResource(R.string.system_dialog_experience_ignore))
            }
            ThemedButton(
                onClick = { submitDecision(ExperiencePermissionDecision.ALLOW) },
                enabled = isConnected && !isSubmitting,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = allowContentDescription
                    }
                    .testTag("experience_permission_allow"),
            ) {
                Text(stringResource(R.string.system_dialog_experience_allow))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptDialogSheetContent(
    host: ViewerHost,
    dialog: ScriptDialog,
    queueSize: Int,
    isConnected: Boolean,
    disconnectedMsg: String,
    reconnectingNotice: String?,
    onDisconnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val mutedIds by session.mutedIds.collectAsState()
    val muteList by session.muteList.collectAsState()

    val objectMuted = dialog.objectId in mutedIds ||
        muteList.any { it.type == MuteType.BY_NAME && it.name.equals(dialog.objectName, ignoreCase = true) }
    val ownerId = dialog.ownerId?.takeIf { it != UUID(0, 0) && it != session.selfId }
    val ownerMuted = ownerId != null && ownerId in mutedIds

    SystemDialogSheetContainer(
        categoryLabel = if (dialog.isTextBox) "SCRIPT TEXT BOX" else "SCRIPT DIALOG",
        icon = Icons.Filled.Terminal,
        queueSize = queueSize,
        onClose = { session.dismissDialog(dialog) },
        modifier = modifier,
        sheetTestTag = "script_dialog_card",
    ) {
        Text(
            text = dialog.objectName.ifBlank { "Object" },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.linkpointHeading(),
        )
        if (dialog.ownerName.isNotBlank()) {
            Text(
                text = stringResource(R.string.shell_root_by, dialog.ownerName),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (dialog.message.isNotBlank()) {
            Text(
                text = dialog.message,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        ScriptDialogInteractionContent(
            dialog = dialog,
            worldInput = host.worldInput,
            isConnected = isConnected,
            reconnectingNotice = reconnectingNotice,
            onSelectButton = { wireIndex ->
                val _ = runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                    val _ = session.answerDialog(dialog, wireIndex)
                }
            },
            onSubmitText = { text ->
                var sent = false
                val _ = runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                    sent = session.answerDialogText(dialog, text)
                }
                sent
            },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ThemedButton(
                onClick = {
                    val _ = runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                        if (objectMuted) {
                            session.unmuteEntity(dialog.objectId, dialog.objectName)
                        } else {
                            session.muteEntity(dialog.objectId, dialog.objectName.ifBlank { "Object" }, isObject = true)
                        }
                    }
                },
                enabled = isConnected,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("script_dialog_block_object"),
            ) {
                Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (objectMuted) "Unblock object" else "Block object")
            }
            if (ownerId != null) {
                ThemedButton(
                    onClick = {
                        val _ = runConnectedSessionAction(session, disconnectedMsg, onDisconnected) {
                            if (ownerMuted) {
                                session.unmuteEntity(ownerId, dialog.ownerName)
                            } else {
                                session.muteEntity(ownerId, dialog.ownerName.ifBlank { "Resident" }, isObject = false)
                            }
                        }
                    },
                    enabled = isConnected,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("script_dialog_block_owner"),
                ) {
                    Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (ownerMuted) "Unblock owner" else "Block owner")
                }
            }
            ThemedButton(
                onClick = { session.dismissDialog(dialog) },
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("script_dialog_ignore"),
            ) {
                Text(stringResource(R.string.shell_root_ignore))
            }
        }
    }
}
