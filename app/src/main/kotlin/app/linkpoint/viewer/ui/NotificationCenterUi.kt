package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PhoneMissed
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ExperiencePermissionDecision
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.LoadUrlValidationResult
import app.linkpoint.core.model.LoadUrlValidator
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationOfferSubtype
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LinkpointUiAudio
import app.linkpoint.viewer.ui.components.PredictiveBackDefaults
import app.linkpoint.viewer.ui.components.PredictiveBackDrawerContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.material.icons.outlined.Person as OutlinedPerson

/** Filter tabs for [NotificationCenterDrawer], matching the approved Stitch layout. */
enum class NotificationFilterTab(val label: String) {
    ALL("All"),
    ACTIONABLE("Actionable"),
    LINKS("Links"),
    ALERTS("Alerts"),
}

/**
 * Badged Notification Center bell button used in [HeaderActionIcons] (all shells) and
 * in [WorldScreen] Zen mode. Uses `MaterialTheme.colorScheme` tokens exclusively.
 */
@Composable
fun NotificationBellButton(
    host: ViewerHost,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tonalFloating: Boolean = false,
    testTagName: String = "topbar_notifications_button",
) {
    val unreadCount by host.session.unreadNotificationCount.collectAsState()
    val doNotDisturb by host.session.doNotDisturb.collectAsState()
    val permissions by host.session.scriptPermissions.collectAsState()
    val hasCaution = permissions.any { it.requiresCaution }
    val cs = MaterialTheme.colorScheme

    val badgeLabel = when {
        unreadCount <= 0 -> null
        unreadCount > 99 -> "99+"
        else -> unreadCount.toString()
    }
    val accessibilityDesc = buildString {
        append("Notifications")
        if (unreadCount > 0) append(", $unreadCount unread")
        if (hasCaution) append(", security warning pending")
        if (doNotDisturb) append(", Do Not Disturb enabled")
    }

    val iconContent: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = if (doNotDisturb) Icons.Filled.NotificationsOff else Icons.Filled.Notifications,
                contentDescription = null,
                tint = when {
                    hasCaution -> cs.error
                    unreadCount > 0 -> cs.primary
                    else -> cs.onSurfaceVariant
                },
            )
            if (badgeLabel != null) {
                Surface(
                    shape = LocalLinkpointLook.current.badgeShape,
                    color = if (hasCaution) cs.error else cs.primaryContainer,
                    contentColor = if (hasCaution) cs.onError else cs.onPrimaryContainer,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(start = 14.dp, bottom = 14.dp)
                        .testTag("${testTagName}_badge"),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }

    if (tonalFloating) {
        ThemedFilledTonalIconButton(
            onClick = onClick,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = if (hasCaution) cs.errorContainer.copy(alpha = 0.9f) else cs.surface.copy(alpha = 0.78f),
                contentColor = if (hasCaution) cs.onErrorContainer else cs.onSurface,
            ),
            modifier = modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = accessibilityDesc }
                .testTag(testTagName),
            content = iconContent,
        )
    } else {
        ThemedIconButton(
            onClick = onClick,
            modifier = modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = accessibilityDesc }
                .testTag(testTagName),
            content = iconContent,
        )
    }
}

/**
 * Critical security modal shown when an in-world script requests `PERMISSION_DEBIT` (`0x0002`)
 * or elevated transfer (`0x80000`). Defaults visual emphasis to `Deny` with error-container styling
 * and logs the user's decision into nearby chat via `ViewerSession.answerScriptPermission`.
 */
@Composable
fun ScriptCautionModal(
    prompt: ScriptPermissionPrompt,
    onDeny: () -> Unit,
    onGrant: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val objectLabel = prompt.objectName.ifBlank { "Scripted Object" }
    val ownerLabel = prompt.objectOwner.ifBlank { "Unknown" }
    val permsLabel = prompt.permissionLabels.joinToString(", ")
    val title = if (prompt.isDebitRequest) {
        "L$ Debit Permission Warning"
    } else {
        "Elevated Script Permission Warning"
    }
    val warningBody = if (prompt.isDebitRequest) {
        "Granting Debit L$ lets this script take L$ from your account. Deny unless you trust the owner."
    } else {
        "This script requests elevated permissions ($permsLabel). Deny unless you trust the owner."
    }

    val ownerSubtitle = stringResource(R.string.shell_notification_center_owner, objectLabel, ownerLabel)
    val look = LocalLinkpointLook.current

    ThemedDialog(
        title = title,
        subtitle = ownerSubtitle,
        accentColor = cs.error,
        onDismissRequest = onDeny,
        equalWidthButtons = true,
        maxWidth = 440.dp,
        modifier = Modifier.testTag("script_caution_modal"),
        dismissButton = {
            ThemedButton(
                onClick = onGrant,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = "Grant $permsLabel to $objectLabel (Owner: $ownerLabel)"
                    }
                    .testTag("script_caution_grant"),
            ) {
                Text(stringResource(R.string.shell_notification_center_grant))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = onDeny,
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = cs.onError,
                ),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = "Deny $permsLabel for $objectLabel (Owner: $ownerLabel)"
                    }
                    .testTag("script_caution_deny"),
            ) {
                Text(stringResource(R.string.shell_notification_center_deny), fontWeight = FontWeight.Bold)
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = look.badgeShape,
                color = cs.errorContainer.copy(alpha = 0.25f),
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.GppMaybe,
                        contentDescription = null,
                        tint = cs.error,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (permsLabel.isNotBlank()) {
                    Text(
                        text = permsLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.error,
                        modifier = Modifier.linkpointHeading(),
                    )
                }
                Text(
                    text = warningBody,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                    modifier = Modifier.linkpointAssertiveAlert(
                        announcement = "$title from $objectLabel, owner $ownerLabel. $warningBody",
                    ),
                )
            }
        }

        Surface(
            shape = look.cardShape,
            color = cs.surfaceContainerLowest,
            contentColor = cs.onSurface,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.shell_notification_center_requested, permsLabel),
                style = MaterialTheme.typography.labelMedium,
                color = cs.error,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * Pure, JVM-testable accessibility helpers for [AlertToastHost] live-region politeness.
 * Reserves `LiveRegionMode.Assertive` for critical/error alerts so routine toasts announce
 * politely without interrupting active TalkBack speech.
 */
object AlertToastAccessibility {
    fun isCriticalOrErrorAlert(record: NotificationRecord): Boolean = record.requiresCaution || record.modal || RegionRestartAlertDetector.isRegionRestartAlert(record)

    fun Modifier.alertToastLiveRegion(record: NotificationRecord): Modifier = if (isCriticalOrErrorAlert(record)) {
        linkpointAssertiveAlert()
    } else {
        linkpointPoliteStatus()
    }
}

/**
 * Floating overlay host for live non-modal simulator alerts (`AlertMessage`, `AgentAlertMessage`
 * with `modal = false`, `MeanCollisionAlert`, and `ImDialog.FROM_TASK_AS_ALERT`).
 *
 * Mounted on the root `Box` so toasts float cleanly over the 3D `WorldScreen` without shifting or
 * resizing the viewport. Capped at 2 simultaneous cards and auto-dismissed after 6 seconds.
 */
@Composable
fun AlertToastHost(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val toasts by host.activeAlertToasts.collectAsState()
    val privacyShield by host.privacyShieldState.collectAsState()
    if (toasts.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    val redactedTitle = stringResource(R.string.privacy_shield_redacted_notification_title)
    val redactedBody = stringResource(R.string.privacy_shield_redacted_notification_body)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .safeTopBarPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .widthIn(max = 460.dp)
            .testTag("alert_toast_host"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        toasts.forEach { item ->
            val isGroupNotice = item.kind == NotificationKind.GROUP_NOTICE
            val isFriendPresence = item.kind == NotificationKind.FRIEND_PRESENCE
            val isFriendOnline = isFriendPresence && item.referenceId != NotificationRecord.FRIEND_PRESENCE_OFFLINE
            val friendUuid = if (isFriendPresence && !privacyShield.isActive) {
                item.senderId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            } else {
                null
            }
            val toastClickLabel = when {
                privacyShield.isActive -> stringResource(R.string.shell_notification_center_dismiss)
                isGroupNotice -> stringResource(R.string.shell_notification_center_notifications)
                isFriendPresence && friendUuid != null -> stringResource(R.string.friend_presence_open_profile)
                else -> stringResource(R.string.shell_notification_center_dismiss)
            }
            val toastIcon = when {
                isGroupNotice -> Icons.Filled.Campaign
                isFriendPresence -> if (isFriendOnline) Icons.Filled.Person else Icons.Outlined.OutlinedPerson
                else -> Icons.Filled.Notifications
            }
            val toastIconTint = when {
                isFriendPresence && !isFriendOnline -> cs.onSurfaceVariant
                else -> cs.primary
            }
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainer.copy(alpha = 0.95f),
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, cs.outlineVariant),
                tonalElevation = 6.dp,
                modifier = with(AlertToastAccessibility) {
                    Modifier
                        .fillMaxWidth()
                        .alertToastLiveRegion(item)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = toastClickLabel,
                            onClick = {
                                when {
                                    privacyShield.isActive -> host.dismissAlertToast(item.id)

                                    isGroupNotice -> {
                                        host.dismissAlertToast(item.id, markRead = false)
                                        host.openNotificationDrawer()
                                    }

                                    isFriendPresence -> {
                                        host.dismissAlertToast(item.id, markRead = false)
                                        if (friendUuid != null) {
                                            host.openProfile(
                                                friendUuid,
                                                item.senderName?.takeIf { it.isNotBlank() } ?: item.title,
                                            )
                                        }
                                    }

                                    else -> host.dismissAlertToast(item.id)
                                }
                            },
                        )
                        .testTag("alert_toast_card_${item.id}")
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 10.dp, end = 6.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = toastIcon,
                        contentDescription = null,
                        tint = toastIconTint,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(20.dp),
                    )
                    val displayTitle = if (privacyShield.isActive) redactedTitle else item.title
                    val displaySubtitle = if (privacyShield.isActive) "" else item.subtitle
                    val displayBody = if (privacyShield.isActive) redactedBody else item.body
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (displaySubtitle.isNotBlank()) {
                            Text(
                                text = displaySubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (displayBody.isNotBlank()) {
                            Text(
                                text = displayBody,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    ThemedIconButton(
                        onClick = { host.dismissAlertToast(item.id) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("alert_toast_dismiss_${item.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.login_disconnect_dismiss_cd),
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Dedicated blocking modal dialog for urgent simulator alerts (`AgentAlertMessage` with
 * `modal = true` and `ImDialog.MESSAGE_BOX`). Requires tapping `OK` to dismiss so residents
 * never miss region restart warnings or estate notices.
 */
@Composable
fun SimulatorAlertModalDialog(
    host: ViewerHost,
) {
    val active by host.activeModalAlert.collectAsState()
    val item = active ?: return
    val cs = MaterialTheme.colorScheme

    val subtitleText = if (item.subtitle.isNotBlank()) {
        stringResource(R.string.shell_notification_center_from, item.subtitle)
    } else {
        null
    }

    ThemedDialog(
        title = item.title,
        subtitle = subtitleText,
        accentColor = cs.primary,
        onDismissRequest = {},
        showCloseButton = false,
        maxWidth = 440.dp,
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
        modifier = Modifier.testTag("simulator_alert_modal_dialog"),
        confirmButton = {
            ThemedButton(
                onClick = { host.acknowledgeModalAlert(item.id) },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("simulator_alert_modal_ok"),
            ) {
                Text(stringResource(R.string.shell_notification_center_ok))
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Surface(
                shape = LocalLinkpointLook.current.badgeShape,
                color = cs.primaryContainer.copy(alpha = 0.18f),
                border = BorderStroke(1.dp, cs.primaryContainer.copy(alpha = 0.35f)),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Notifications,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (item.body.isNotBlank()) {
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("simulator_alert_modal_body"),
                )
            }
        }
    }
}

/**
 * Confirmation modal for `LoadURL` (`Low 194`) and `IM_GOTO_URL` (`28`) links.
 * Displays sender details, full destination host, and full URL, and permits launching
 * only validated `https` or `http` URLs.
 */
@Composable
fun LoadUrlCautionModal(
    host: ViewerHost,
) {
    val record by host.pendingWebLinkModal.collectAsState()
    val item = record ?: return
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val validation = remember(item.url) { LoadUrlValidator.validate(item.url) }
    var launchError by remember(item.id, item.url) { mutableStateOf<String?>(null) }
    var linkCopied by remember(item.id, item.url) { mutableStateOf(false) }

    val fromSubtitle = if (item.subtitle.isNotBlank()) {
        stringResource(R.string.shell_notification_center_from, item.subtitle)
    } else {
        null
    }

    ThemedDialog(
        title = stringResource(R.string.shell_notification_center_open_external_web_link),
        subtitle = fromSubtitle,
        accentColor = cs.primary,
        onDismissRequest = { host.dismissWebLinkCaution(markRead = true) },
        equalWidthButtons = true,
        maxWidth = 440.dp,
        modifier = Modifier.testTag("load_url_caution_modal"),
        dismissButton = {
            ThemedButton(
                onClick = { host.dismissWebLinkCaution(markRead = true) },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("load_url_cancel"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                enabled = validation is LoadUrlValidationResult.Valid,
                onClick = {
                    val valid = validation as? LoadUrlValidationResult.Valid ?: return@ThemedButton
                    launchError = null
                    linkCopied = false
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, valid.url.toUri()).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }.onSuccess {
                        host.session.markWebLinkOpened(item.id)
                        host.dismissWebLinkCaution(markRead = false)
                    }.onFailure { err ->
                        launchError = when (err) {
                            is ActivityNotFoundException -> "No browser app is available to open this link."

                            else -> err.message?.takeIf { it.isNotBlank() }
                                ?: "Could not open link in an external browser."
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("load_url_open"),
            ) {
                Text(stringResource(R.string.shell_notification_center_open_link))
            }
        },
    ) {
        if (item.body.isNotBlank()) {
            Text(
                text = item.body,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
        }

        when (validation) {
            is LoadUrlValidationResult.Valid -> {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_notification_center_destination_host, validation.host),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary,
                            modifier = Modifier.testTag("load_url_host"),
                        )
                        Text(
                            text = validation.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("load_url_full"),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.shell_notification_center_this_link_will_open_in),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }

            is LoadUrlValidationResult.Rejected -> {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.errorContainer,
                    contentColor = cs.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.shell_notification_center_blocked_unsafe_link, validation.reason),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(12.dp)
                            .testTag("load_url_rejected_reason"),
                    )
                }
            }
        }

        launchError?.let { errMsg ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.errorContainer,
                contentColor = cs.onErrorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("load_url_launch_error"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = errMsg,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val validUrl = (validation as? LoadUrlValidationResult.Valid)?.url ?: item.url
                    ThemedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Web Link", validUrl))
                            linkCopied = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("load_url_copy_link"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (linkCopied) "Link Copied" else "Copy Link")
                    }
                }
            }
        }
    }
}

/**
 * Persistent slide-over Notification Center drawer matching the approved Stitch layout.
 * Includes `Do Not Disturb`, category filter chips (`All`, `Actionable`, `Links`, `Alerts`),
 * interactive cards for debit warnings, web links, offers, script dialogs, and simulator alerts,
 * plus dismissed/archived history and `Clear Read`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotificationCenterDrawer(
    host: ViewerHost,
    onDismiss: () -> Unit,
    onOpenNotificationSettings: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val performUiAudio = rememberUiAudioPerformer()
    val notifications by host.session.notifications.collectAsState()
    val unreadCount by host.session.unreadNotificationCount.collectAsState()
    val doNotDisturb by host.session.doNotDisturb.collectAsState()
    val livePermissions by host.session.scriptPermissions.collectAsState()
    val liveExperiencePermissions by host.session.experiencePermissions.collectAsState()
    val liveOffers by host.session.offers.collectAsState()
    val liveDialogs by host.session.dialogs.collectAsState()
    val liveGroupNotices by host.session.groupNotices.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeNoticesSubView = subViewSelections[app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_NOTICES]
    var selectedFilter by rememberSaveable { mutableStateOf(NotificationFilterTab.ALL) }

    androidx.compose.runtime.LaunchedEffect(activeNoticesSubView) {
        when (activeNoticesSubView) {
            "im" -> selectedFilter = NotificationFilterTab.ACTIONABLE
            "system" -> selectedFilter = NotificationFilterTab.ALERTS
        }
    }

    val filtered = remember(notifications, selectedFilter) {
        when (selectedFilter) {
            NotificationFilterTab.ALL -> notifications
            NotificationFilterTab.ACTIONABLE -> notifications.filter { it.category == NotificationCategory.ACTIONABLE }
            NotificationFilterTab.LINKS -> notifications.filter { it.category == NotificationCategory.LINKS }
            NotificationFilterTab.ALERTS -> notifications.filter { it.category == NotificationCategory.ALERTS }
        }
    }

    val drawerTitle = stringResource(R.string.shell_notification_center_notifications)
    val reducedMotion = rememberReducedMotionEnabled()
    var backProgress by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val scrimAlpha = PredictiveBackDefaults.computeDrawerTransform(
        progress = backProgress,
        widthPx = 0f,
        baseScrimAlpha = 0.55f,
        reducedMotion = reducedMotion,
    ).scrimAlpha
    AccessibleModalOverlayHost(
        paneTitle = drawerTitle,
        onDismiss = onDismiss,
        scrimColor = cs.scrim.copy(alpha = scrimAlpha),
        overlayTestTag = "notification_center_overlay",
        scrimTestTag = "notification_center_scrim",
    ) { headerFocusRequester, dismissOverlay ->
        // Slide-over drawer panel
        PredictiveBackDrawerContainer(
            onDismiss = dismissOverlay,
            onProgressChanged = { backProgress = it },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(0.88f)
                .widthIn(max = 420.dp),
        ) {
            Surface(
                shape = LocalLinkpointLayout.current.startDockedDrawerShape(),
                color = cs.surfaceContainer,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, cs.outlineVariant),
                tonalElevation = 8.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .safeAreaChromePadding()
                    .accessibleOverlayPane(drawerTitle)
                    .testTag("notification_center_drawer"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = drawerTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            modifier = Modifier
                                .linkpointFocusableHeader(headerFocusRequester)
                                .linkpointHeading(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (onOpenNotificationSettings != null) {
                                ThemedIconButton(
                                    onClick = onOpenNotificationSettings,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("notification_drawer_settings"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Settings,
                                        contentDescription = stringResource(R.string.settings_notification_drawer_settings_cd),
                                    )
                                }
                            }
                            ThemedIconButton(
                                onClick = dismissOverlay,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("notification_drawer_close"),
                                playInteractionSound = false,
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Close notifications")
                            }
                        }
                    }

                    // Utility action row: Mark All Read & Clear Read
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        ThemedButton(
                            onClick = { host.session.markAllNotificationsRead() },
                            enabled = unreadCount > 0,
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = cs.primaryContainer.copy(alpha = 0.18f),
                                contentColor = cs.primary,
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (unreadCount > 0) cs.primary.copy(alpha = 0.4f) else cs.outlineVariant,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("notification_mark_all_read"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(
                                text = stringResource(R.string.shell_notification_center_mark_all_read),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        ThemedButton(
                            onClick = { host.session.clearReadNotifications() },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("notification_clear_read"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Text(
                                text = stringResource(R.string.shell_notification_center_clear_read),
                                color = cs.onSurfaceVariant,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    // Compact Do Not Disturb row
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .toggleable(
                                value = doNotDisturb,
                                role = Role.Switch,
                                onValueChange = { next ->
                                    host.session.setDoNotDisturb(next)
                                    LinkpointUiAudio.performToggle(performUiAudio, next)
                                },
                            )
                            .testTag("notification_dnd_row"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DoNotDisturbOn,
                                    contentDescription = null,
                                    tint = if (doNotDisturb) cs.primary else cs.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.shell_notification_center_do_not_disturb),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurface,
                                )
                            }
                            ThemedSwitch(
                                checked = doNotDisturb,
                                onCheckedChange = null,
                                modifier = Modifier.testTag("notification_dnd_switch"),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Horizontal filter chips
                    val filterTabShape = LocalLinkpointLook.current.badgeShape
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NotificationFilterTab.entries.forEach { tab ->
                            val active = tab == selectedFilter
                            Surface(
                                shape = filterTabShape,
                                color = if (active) cs.primaryContainer.copy(alpha = 0.4f) else cs.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (active) cs.primary else cs.outlineVariant,
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(filterTabShape)
                                    .clickable(role = Role.Tab) {
                                        if (selectedFilter != tab) {
                                            selectedFilter = tab
                                            performUiAudio(UiInteractionSound.SELECTION_TICK)
                                        }
                                    }
                                    .testTag("notification_filter_${tab.name.lowercase()}"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (active) cs.primary else cs.onSurfaceVariant,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    // Notification cards list
                    if (filtered.isEmpty()) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.shell_notification_center_no_notifications_in, selectedFilter.label),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.testTag("notification_empty_state"),
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(filtered, key = { it.id }) { item ->
                                NotificationCard(
                                    host = host,
                                    item = item,
                                    livePermissions = livePermissions,
                                    liveExperiencePermissions = liveExperiencePermissions,
                                    liveOffers = liveOffers,
                                    liveDialogs = liveDialogs,
                                    liveGroupNotices = liveGroupNotices,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotificationCard(
    host: ViewerHost,
    item: NotificationRecord,
    livePermissions: List<ScriptPermissionPrompt>,
    liveExperiencePermissions: List<ExperiencePermissionPrompt>,
    liveOffers: List<PendingOffer>,
    liveDialogs: List<app.linkpoint.core.model.ScriptDialog>,
    liveGroupNotices: List<GroupNotice>,
) {
    val cs = MaterialTheme.colorScheme
    val isCautionCard = item.kind == NotificationKind.SCRIPT_PERMISSION && item.requiresCaution
    val cardBg = when {
        isCautionCard && item.isActive -> cs.errorContainer.copy(alpha = 0.45f)
        !item.isActive -> cs.surfaceContainerLow
        else -> cs.surfaceContainerHigh
    }
    val cardBorderWidth = if (item.isActive) 1.dp else 0.5.dp
    val cardBorder = when {
        isCautionCard && item.isActive -> cs.error
        item.status == NotificationStatus.UNREAD -> cs.primary.copy(alpha = 0.4f)
        else -> cs.outlineVariant
    }

    val livePermission = remember(item.referenceId, livePermissions) {
        if (item.kind == NotificationKind.SCRIPT_PERMISSION && item.referenceId != null) {
            livePermissions.firstOrNull { host.session.scriptPermissionRefId(it) == item.referenceId }
        } else {
            null
        }
    }
    val liveExperiencePermission = remember(item.referenceId, liveExperiencePermissions) {
        if (item.kind == NotificationKind.EXPERIENCE_PERMISSION && item.referenceId != null) {
            liveExperiencePermissions.firstOrNull { host.session.experiencePermissionRefId(it) == item.referenceId }
        } else {
            null
        }
    }
    val liveOffer = remember(item.referenceId, liveOffers) {
        if (item.kind == NotificationKind.OFFER && item.referenceId != null) {
            liveOffers.firstOrNull { it.id.toString() == item.referenceId }
        } else {
            null
        }
    }
    val liveDialog = remember(item.referenceId, liveDialogs) {
        if (item.kind == NotificationKind.SCRIPT_DIALOG && item.referenceId != null) {
            liveDialogs.firstOrNull { host.session.scriptDialogRefId(it) == item.referenceId }
        } else {
            null
        }
    }
    val liveGroupNotice = remember(item.referenceId, liveGroupNotices) {
        if (item.kind == NotificationKind.GROUP_NOTICE && item.referenceId != null) {
            liveGroupNotices.firstOrNull { it.id.toString() == item.referenceId }
        } else {
            null
        }
    }

    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    var reconnectingNotice by remember { mutableStateOf<String?>(null) }
    var experienceSubmitting by remember(item.id) { mutableStateOf(false) }
    var experienceActionError by remember(item.id) { mutableStateOf<String?>(null) }
    val cardScope = rememberCoroutineScope()
    LaunchedEffect(isConnected) {
        if (isConnected) reconnectingNotice = null
    }
    val onDisconnected: (String) -> Unit = { reconnectingNotice = it }

    val isUnread = item.status == NotificationStatus.UNREAD
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cardBg,
        border = BorderStroke(cardBorderWidth, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .then(
                if (isUnread) {
                    Modifier.clickable(role = Role.Button) { host.session.markNotificationRead(item.id) }
                } else {
                    Modifier
                },
            )
            .testTag("notification_card_${item.kind.name.lowercase()}"),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val icon = when (item.kind) {
                NotificationKind.SCRIPT_PERMISSION -> if (item.requiresCaution) Icons.Filled.GppMaybe else Icons.Filled.Security
                NotificationKind.EXPERIENCE_PERMISSION -> Icons.Filled.Security
                NotificationKind.WEB_LINK -> Icons.Filled.Link
                NotificationKind.OFFER -> offerNotificationIcon(liveOffer, item.offerSubtype)
                NotificationKind.SCRIPT_DIALOG -> Icons.Filled.Menu
                NotificationKind.SIMULATOR_ALERT -> Icons.Filled.Warning
                NotificationKind.MISSED_VOICE_CALL -> Icons.AutoMirrored.Filled.PhoneMissed
                NotificationKind.GROUP_NOTICE -> Icons.Filled.Campaign
                NotificationKind.FRIEND_PRESENCE -> Icons.Filled.Person
            }
            val iconTint = when {
                isCautionCard -> cs.error
                item.kind == NotificationKind.MISSED_VOICE_CALL -> cs.error
                item.kind == NotificationKind.SIMULATOR_ALERT -> cs.tertiary
                else -> cs.primary
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp).padding(top = 2.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isCautionCard && item.isActive) cs.onErrorContainer else cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    item.resolutionSummary?.let { summary ->
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = cs.surfaceContainerLowest,
                            contentColor = cs.onSurfaceVariant,
                        ) {
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                if (item.subtitle.isNotBlank()) {
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isCautionCard && item.isActive) cs.error else cs.onSurfaceVariant,
                    )
                }

                if (item.body.isNotBlank()) {
                    if (item.kind == NotificationKind.GROUP_NOTICE) {
                        LinkifiedMessageText(
                            messageId = item.id,
                            rawText = item.body,
                            onLinkClick = { uri ->
                                host.handleViewerUri(uri, sourceLabel = item.title.ifBlank { "Group Notice" })
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (!item.isActive) cs.onSurfaceVariant else cs.onSurface,
                            resolveAgentName = { host.session.knownName(it) },
                            resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
                        )
                    } else {
                        Text(
                            text = item.body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = when {
                                isCautionCard && item.isActive -> cs.onErrorContainer
                                !item.isActive -> cs.onSurfaceVariant
                                else -> cs.onSurface
                            },
                        )
                    }
                }

                val showGroupAttachmentBox = item.kind == NotificationKind.GROUP_NOTICE &&
                    (liveGroupNotice?.hasAttachment == true || item.hasAttachment)
                val showGroupAttachmentActions = item.isActive &&
                    liveGroupNotice != null &&
                    liveGroupNotice.hasAttachment &&
                    liveGroupNotice.attachmentState == NoticeAttachmentState.AVAILABLE
                if (showGroupAttachmentBox) {
                    val attachmentTitle = liveGroupNotice?.attachmentName
                        ?: item.attachmentName
                        ?: liveGroupNotice?.attachmentTypeLabel
                        ?: item.attachmentTypeLabel
                        ?: "Attachment"
                    val attachmentType = liveGroupNotice?.attachmentTypeLabel
                        ?: item.attachmentTypeLabel
                        ?: "Item"
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainerHighest,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AttachFile,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "$attachmentTitle ($attachmentType)",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (showGroupAttachmentActions) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ThemedButton(
                                        onClick = {
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.acceptGroupNoticeAttachment(liveGroupNotice)
                                            }
                                        },
                                        enabled = isConnected,
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("notif_group_notice_save_${item.id}"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.social_info_save_attachment),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    ThemedButton(
                                        onClick = {
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.declineGroupNoticeAttachment(liveGroupNotice)
                                            }
                                        },
                                        enabled = isConnected,
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("notif_group_notice_decline_${item.id}"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.shell_notification_center_decline),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val itemUrl = item.url
                if (item.kind == NotificationKind.WEB_LINK && !itemUrl.isNullOrBlank()) {
                    val itemHost = item.host
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainerLowest,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            if (!itemHost.isNullOrBlank()) {
                                Text(
                                    text = itemHost,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                )
                            }
                            Text(
                                text = itemUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Interactive card actions when active
                if (item.isActive) {
                    if (!isConnected && (
                            item.kind == NotificationKind.SCRIPT_PERMISSION ||
                                item.kind == NotificationKind.EXPERIENCE_PERMISSION ||
                                item.kind == NotificationKind.OFFER ||
                                (item.kind == NotificationKind.SIMULATOR_ALERT && RegionRestartAlertDetector.isRegionRestartAlert(item))
                            )
                    ) {
                        SimulatorReconnectingBanner(testTag = "notif_reconnecting_banner_${item.id}")
                    } else if (!experienceActionError.isNullOrBlank() && item.kind == NotificationKind.EXPERIENCE_PERMISSION) {
                        Text(
                            text = experienceActionError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier.testTag("notif_experience_error_${item.id}"),
                        )
                    } else if (!reconnectingNotice.isNullOrBlank() && item.kind != NotificationKind.SCRIPT_DIALOG) {
                        Text(
                            text = reconnectingNotice.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                        )
                    }
                    when (item.kind) {
                        NotificationKind.SCRIPT_PERMISSION -> if (livePermission != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (isCautionCard) {
                                    ThemedButton(
                                        onClick = {
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.answerScriptPermission(livePermission, grant = true)
                                            }
                                        },
                                        enabled = isConnected,
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.shell_notification_center_grant))
                                    }
                                    ThemedButton(
                                        onClick = {
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.answerScriptPermission(livePermission, grant = false)
                                            }
                                        },
                                        enabled = isConnected,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = cs.error,
                                            contentColor = cs.onError,
                                        ),
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.shell_notification_center_deny), fontWeight = FontWeight.Bold)
                                    }
                                } else {
                                    ThemedButton(
                                        onClick = {
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.answerScriptPermission(livePermission, grant = false)
                                            }
                                        },
                                        enabled = isConnected,
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.shell_notification_center_deny))
                                    }
                                    ThemedButton(
                                        onClick = {
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.answerScriptPermission(livePermission, grant = true)
                                            }
                                        },
                                        enabled = isConnected,
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.shell_notification_center_grant))
                                    }
                                }
                            }
                        } else {
                            DismissActionRow { host.session.dismissNotification(item.id) }
                        }

                        NotificationKind.EXPERIENCE_PERMISSION -> if (liveExperiencePermission != null) {
                            fun submitCardExperienceDecision(decision: ExperiencePermissionDecision) {
                                if (experienceSubmitting) return
                                if (decision != ExperiencePermissionDecision.IGNORE && !isConnected) {
                                    experienceActionError = disconnectedMsg
                                    onDisconnected(disconnectedMsg)
                                    return
                                }
                                experienceSubmitting = true
                                experienceActionError = null
                                val _ = cardScope.launch {
                                    try {
                                        val result = host.session.answerExperiencePermission(liveExperiencePermission, decision)
                                        val err = result.exceptionOrNull()
                                        if (err != null) {
                                            experienceActionError = err.message?.takeIf { it.isNotBlank() } ?: disconnectedMsg
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } finally {
                                        experienceSubmitting = false
                                    }
                                }
                            }
                            val allowDescription = stringResource(
                                R.string.system_dialog_experience_allow_cd,
                                liveExperiencePermission.displayTitle,
                                liveExperiencePermission.displayOwner,
                            )
                            val ignoreDescription = stringResource(
                                R.string.system_dialog_experience_ignore_cd,
                                liveExperiencePermission.displayTitle,
                                liveExperiencePermission.displayOwner,
                            )
                            val blockDescription = stringResource(
                                R.string.system_dialog_experience_block_cd,
                                liveExperiencePermission.displayTitle,
                                liveExperiencePermission.displayOwner,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedButton(
                                    onClick = { submitCardExperienceDecision(ExperiencePermissionDecision.ALLOW) },
                                    enabled = isConnected && !experienceSubmitting,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .semantics {
                                            contentDescription = allowDescription
                                        }
                                        .testTag("notif_experience_allow_${item.id}"),
                                ) {
                                    Text(stringResource(R.string.system_dialog_experience_allow))
                                }
                                ThemedButton(
                                    onClick = { submitCardExperienceDecision(ExperiencePermissionDecision.IGNORE) },
                                    enabled = !experienceSubmitting,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .semantics {
                                            contentDescription = ignoreDescription
                                        }
                                        .testTag("notif_experience_ignore_${item.id}"),
                                ) {
                                    Text(stringResource(R.string.system_dialog_experience_ignore))
                                }
                                ThemedButton(
                                    onClick = { submitCardExperienceDecision(ExperiencePermissionDecision.BLOCK) },
                                    enabled = isConnected && !experienceSubmitting,
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .semantics {
                                            contentDescription = blockDescription
                                        }
                                        .testTag("notif_experience_block_${item.id}"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.system_dialog_experience_block),
                                        color = cs.error,
                                    )
                                }
                            }
                        } else {
                            DismissActionRow { host.session.dismissNotification(item.id) }
                        }

                        NotificationKind.WEB_LINK -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedButton(
                                    onClick = {
                                        host.session.markNotificationRead(item.id)
                                        host.openWebLinkCaution(item)
                                    },
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                ) {
                                    Text(stringResource(R.string.shell_notification_center_open_link))
                                }
                                ThemedButton(
                                    onClick = { host.session.dismissNotification(item.id) },
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(stringResource(R.string.shell_notification_center_dismiss))
                                }
                            }
                        }

                        NotificationKind.OFFER -> if (liveOffer != null) {
                            val blockableId = if (liveOffer is PendingOffer.GroupInvitation) {
                                null
                            } else {
                                liveOffer.fromAgentId?.takeIf { it != UUID(0, 0) && it != host.session.selfId }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ThemedButton(
                                    onClick = {
                                        if (runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.acceptOffer(liveOffer)
                                            } && liveOffer is PendingOffer.ConferenceInvitation
                                        ) {
                                            host.conferenceTarget.value = liveOffer.sessionId to liveOffer.sessionName
                                            host.closeNotificationDrawer()
                                        }
                                    },
                                    enabled = isConnected,
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                ) {
                                    Text(stringResource(R.string.shell_notification_center_accept), maxLines = 1)
                                }
                                ThemedButton(
                                    onClick = {
                                        val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                            host.session.declineOffer(liveOffer)
                                        }
                                    },
                                    enabled = isConnected,
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(stringResource(R.string.shell_notification_center_decline), maxLines = 1)
                                }
                                if (blockableId != null) {
                                    ThemedButton(
                                        onClick = {
                                            val blockType = offerBlockMuteType(liveOffer)
                                            val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                host.session.muteEntity(
                                                    blockableId,
                                                    liveOffer.fromName.ifBlank { if (blockType == MuteType.GROUP) "Group" else "Resident" },
                                                    muteType = blockType,
                                                )
                                                host.session.declineOffer(liveOffer)
                                            }
                                        },
                                        enabled = isConnected,
                                        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.shell_more_block), maxLines = 1)
                                    }
                                }
                            }
                        } else {
                            DismissActionRow { host.session.dismissNotification(item.id) }
                        }

                        NotificationKind.SCRIPT_DIALOG -> if (liveDialog != null) {
                            ScriptDialogInteractionContent(
                                dialog = liveDialog,
                                worldInput = host.worldInput,
                                isConnected = isConnected,
                                reconnectingNotice = reconnectingNotice,
                                onSelectButton = { wireIndex ->
                                    val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                        val _ = host.session.answerDialog(liveDialog, wireIndex)
                                    }
                                },
                                onSubmitText = { text ->
                                    var sent = false
                                    val _ = runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                        sent = host.session.answerDialogText(liveDialog, text)
                                    }
                                    sent
                                },
                                secondaryTextBoxAction = if (liveDialog.isTextBox) {
                                    {
                                        ThemedButton(
                                            onClick = { host.session.dismissDialog(liveDialog) },
                                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                            variant = ThemedButtonVariant.OUTLINED,
                                        ) {
                                            Text(stringResource(R.string.shell_notification_center_dismiss))
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                            if (!liveDialog.isTextBox) {
                                DismissActionRow { host.session.dismissDialog(liveDialog) }
                            }
                        } else {
                            DismissActionRow { host.session.dismissNotification(item.id) }
                        }

                        NotificationKind.SIMULATOR_ALERT -> {
                            if (RegionRestartAlertDetector.isRegionRestartAlert(item)) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ThemedButton(
                                        onClick = {
                                            if (runConnectedSessionAction(host.session, disconnectedMsg, onDisconnected) {
                                                    host.session.teleportHome()
                                                }
                                            ) {
                                                host.session.dismissNotification(item.id)
                                            }
                                        },
                                        enabled = isConnected,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("notif_region_restart_teleport_home"),
                                    ) {
                                        Text(stringResource(R.string.region_restart_teleport_home))
                                    }
                                    ThemedButton(
                                        onClick = { host.session.dismissNotification(item.id) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("notif_region_restart_stay"),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.region_restart_stay))
                                    }
                                    ThemedButton(
                                        onClick = { host.session.dismissNotification(item.id) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("notif_region_restart_dismiss"),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.region_restart_dismiss))
                                    }
                                }
                            } else {
                                DismissActionRow { host.session.dismissNotification(item.id) }
                            }
                        }

                        NotificationKind.MISSED_VOICE_CALL -> {
                            val sessionUuid = item.voiceSessionId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                            val callerUuid = item.senderId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                            if (sessionUuid != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ThemedButton(
                                        onClick = {
                                            host.callBackMissedVoiceCall(
                                                sessionId = sessionUuid,
                                                label = item.title,
                                                isGroupCall = item.voiceIsGroupCall,
                                                targetAgentId = callerUuid,
                                                notificationId = item.id,
                                            )
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("notif_missed_call_callback"),
                                    ) {
                                        Text(stringResource(R.string.shell_notification_center_call_back))
                                    }
                                    ThemedButton(
                                        onClick = { host.session.dismissNotification(item.id) },
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.shell_notification_center_dismiss))
                                    }
                                }
                            } else {
                                DismissActionRow { host.session.dismissNotification(item.id) }
                            }
                        }

                        NotificationKind.GROUP_NOTICE -> {
                            if (!showGroupAttachmentActions) {
                                DismissActionRow { host.session.dismissNotification(item.id) }
                            }
                        }

                        NotificationKind.FRIEND_PRESENCE -> {
                            DismissActionRow { host.session.dismissNotification(item.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DismissActionRow(onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        ThemedButton(
            onClick = onDismiss,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Text(stringResource(R.string.shell_notification_center_dismiss))
        }
    }
}

internal fun offerNotificationIcon(
    liveOffer: PendingOffer?,
    offerSubtype: NotificationOfferSubtype?,
): ImageVector = when {
    liveOffer is PendingOffer.Friend || (liveOffer == null && offerSubtype == NotificationOfferSubtype.FRIEND) ->
        Icons.Filled.PersonAdd

    liveOffer is PendingOffer.InventoryOffer || (liveOffer == null && offerSubtype == NotificationOfferSubtype.INVENTORY) ->
        Icons.Filled.Inventory2

    liveOffer is PendingOffer.GroupInvitation ||
        liveOffer is PendingOffer.ConferenceInvitation ||
        (
            liveOffer == null &&
                (
                    offerSubtype == NotificationOfferSubtype.GROUP_INVITATION ||
                        offerSubtype == NotificationOfferSubtype.CONFERENCE_INVITATION
                    )
            ) ->
        Icons.Filled.Groups

    else -> Icons.Filled.FlightTakeoff
}
