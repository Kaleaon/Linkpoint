package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.Friend
import app.linkpoint.core.scene.MiniMapMarkColor
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.ResolvedContactSetInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioToggleable
import java.util.Locale
import java.util.UUID

/**
 * Pure-JVM contrast-safe color resolver for a [ContactSet] ARGB swatch on [surface].
 *
 * Sanitizes [colorArgb] via [ContactSets.sanitizeColorArgb] and adjusts lightness via
 * [ColorContrast.ensureMinContrast] so the hue stays recognizable while meeting [minRatio]
 * (defaults to WCAG AA 4.5:1 for text labels; pass [ColorContrast.WCAG_AA_CHROME] for
 * non-text graphical markers such as radar diamonds).
 */
internal fun contrastSafeContactColor(
    colorArgb: Long,
    surface: Color,
    minRatio: Double = ColorContrast.WCAG_AA_TEXT,
): Color = ColorContrast.ensureMinContrast(
    fg = Color(ContactSets.sanitizeColorArgb(colorArgb)),
    bg = surface,
    minRatio = minRatio,
)

/**
 * Composable memoized wrapper around [contrastSafeContactColor] for Contact Set sender labels
 * and markers across light, dark, and custom Linkpoint palettes.
 */
@Composable
internal fun rememberContrastSafeContactColor(
    colorArgb: Long,
    surface: Color,
    minRatio: Double = ColorContrast.WCAG_AA_TEXT,
): Color = remember(colorArgb, surface, minRatio) {
    contrastSafeContactColor(colorArgb = colorArgb, surface = surface, minRatio = minRatio)
}

/**
 * Compact color-coded badge pill for a [ContactSet].
 * Uses high-contrast `onSurface` text with a solid swatch dot and tinted border so legibility
 * is preserved across light and dark themes.
 */
@Composable
internal fun ContactSetBadge(
    set: ContactSet,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val swatch = Color(set.colorArgb)
    Surface(
        modifier = modifier,
        shape = LocalLinkpointLook.current.badgeShape,
        color = swatch.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, swatch.copy(alpha = 0.60f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(swatch),
            )
            Text(
                text = set.name,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Horizontal Contact Sets filter bar shown in [FriendsScreen].
 */
@Composable
internal fun ContactSetFilterBar(
    sets: List<ContactSet>,
    selectedSetId: String?,
    friends: List<Friend>,
    onSelectSet: (String?) -> Unit,
    onOpenManager: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val friendKeys = remember(friends) {
        friends.mapNotNull { ContactSets.normalizeUuid(it.id) }.toHashSet()
    }
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("contact_sets_filter_bar"),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "all") {
            ThemedHudChip(
                label = stringResource(R.string.social_contact_sets_all),
                checked = selectedSetId == null,
                onClick = { onSelectSet(null) },
                modifier = Modifier.testTag("contact_sets_filter_all"),
            )
        }
        items(sets, key = { it.id }) { set ->
            val memberCount = remember(set.memberIds, friendKeys) {
                if (friendKeys.isEmpty()) set.memberIds.size else set.memberIds.count { it in friendKeys }
            }
            val selected = selectedSetId == set.id
            val swatch = Color(set.colorArgb)
            Surface(
                shape = LocalLinkpointLook.current.badgeShape,
                color = if (selected) swatch.copy(alpha = 0.24f) else cs.surfaceContainerHigh,
                border = BorderStroke(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) swatch else cs.outlineVariant,
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(LocalLinkpointLook.current.badgeShape)
                    .semantics { this.selected = selected }
                    .audioClickable(
                        role = Role.Button,
                        sound = UiInteractionSound.SELECTION_TICK,
                    ) {
                        onSelectSet(if (selected) null else set.id)
                    }
                    .testTag("contact_sets_filter_${set.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(swatch),
                    )
                    Text(
                        text = "${set.name} ($memberCount)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!set.notifyPresence) {
                        Icon(
                            imageVector = Icons.Filled.NotificationsOff,
                            contentDescription = stringResource(R.string.social_contact_sets_alerts_muted),
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
        item(key = "manage") {
            ThemedHudChip(
                label = stringResource(R.string.social_contact_sets_manage),
                icon = Icons.Filled.Tune,
                onClick = onOpenManager,
                modifier = Modifier.testTag("contact_sets_manage_button"),
            )
        }
    }
}

/**
 * Set-level batch action bar for one-tap Conference and confirmed Teleport Set actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContactSetBatchActionBar(
    set: ContactSet,
    onlineRecipients: List<Friend>,
    isConnected: Boolean,
    feedback: AsyncActionFeedback,
    onDismissFeedback: () -> Unit,
    onStartConference: () -> Unit,
    onRequestBatchTeleport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val swatch = Color(set.colorArgb)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("contact_set_batch_bar"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LinkpointInlineStatusBanner(
            feedback = feedback,
            onDismiss = onDismissFeedback,
            testTag = "contact_set_batch_feedback_banner",
        )
        ThemedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, swatch.copy(alpha = 0.55f)),
            containerColor = swatch.copy(alpha = 0.08f),
            contentPadding = PaddingValues(0.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(swatch),
                    )
                    Text(
                        text = set.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.social_contact_sets_online_count,
                            onlineRecipients.size,
                            onlineRecipients.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.social_contact_sets_conference),
                        icon = Icons.Filled.Groups,
                        active = true,
                        enabled = isConnected && onlineRecipients.size >= 2,
                        onClick = onStartConference,
                        modifier = Modifier.testTag("contact_set_batch_conference_btn"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.social_contact_sets_teleport_set),
                        icon = Icons.Filled.Place,
                        enabled = isConnected && onlineRecipients.isNotEmpty(),
                        onClick = onRequestBatchTeleport,
                        modifier = Modifier.testTag("contact_set_batch_teleport_btn"),
                    )
                }
            }
        }
    }
}

/**
 * Confirmation prompt before sending rate-limited batch teleport offers to online Contact Set members.
 */
@Composable
internal fun BatchTeleportConfirmDialog(
    setName: String,
    recipients: List<Friend>,
    resolveDisplayName: (Friend) -> String,
    onConfirm: (message: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var message by remember(setName) { mutableStateOf("Join me") }
    val previewNames = remember(recipients) {
        val shown = recipients.take(5).map { resolveDisplayName(it) }
        val extra = recipients.size - shown.size
        if (extra > 0) "${shown.joinToString(", ")} +$extra" else shown.joinToString(", ")
    }
    ThemedDialog(
        title = stringResource(R.string.social_contact_sets_teleport_confirm_title, setName),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                onClick = { onConfirm(message) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("contact_set_batch_tp_confirm_btn"),
            ) {
                Text(stringResource(R.string.social_contact_sets_teleport_send))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.social_info_cancel))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = pluralStringResource(
                    R.plurals.social_contact_sets_teleport_confirm_body,
                    recipients.size,
                    recipients.size,
                    setName,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (previewNames.isNotBlank()) {
                Text(
                    text = previewNames,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ThemedTextField(
                value = message,
                onValueChange = { message = it.take(120) },
                label = { Text(stringResource(R.string.social_contact_sets_teleport_message_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("contact_set_batch_tp_message_input"),
            )
        }
    }
}

internal enum class TeleportMessageMode(val defaultMessage: String) {
    OFFER("Join me"),
    REQUEST("Could you send me a teleport?"),
}

internal data class PendingTeleportPrompt(
    val targetId: UUID,
    val recipientName: String,
    val mode: TeleportMessageMode,
    val isFriend: Boolean = false,
)

internal const val MAX_TELEPORT_MESSAGE_UTF8_BYTES = 254

/**
 * Truncates [text] so its UTF-8 encoding does not exceed [maxBytes] without splitting
 * multi-byte code points or surrogate pairs.
 */
internal fun truncateTeleportMessageUtf8(
    text: String,
    maxBytes: Int = MAX_TELEPORT_MESSAGE_UTF8_BYTES,
): String {
    if (maxBytes <= 0 || text.isEmpty()) return ""
    var bytes = 0
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        val cpBytes = when {
            cp <= 0x7F -> 1
            cp <= 0x7FF -> 2
            cp <= 0xFFFF -> 3
            else -> 4
        }
        if (bytes + cpBytes > maxBytes) break
        bytes += cpBytes
        index += Character.charCount(cp)
    }
    return if (index == text.length) text else text.substring(0, index)
}

/**
 * Shared prompt dialog for single-target teleport offers and requests, allowing the resident
 * to customize the outgoing message (truncated to 254 UTF-8 bytes) and optionally adjust
 * incoming friend teleport policies inline.
 */
@Composable
internal fun TeleportMessageDialog(
    recipientName: String,
    mode: TeleportMessageMode,
    onConfirm: (message: String) -> Unit,
    onDismiss: () -> Unit,
    isFriend: Boolean = false,
    autoAcceptFriendTp: Boolean? = null,
    onAutoAcceptFriendTpChange: ((Boolean) -> Unit)? = null,
    busyExemptFriendsFromTpDecline: Boolean? = null,
    onBusyExemptFriendsFromTpDeclineChange: ((Boolean) -> Unit)? = null,
) {
    var message by remember(recipientName, mode) { mutableStateOf(mode.defaultMessage) }
    val cs = MaterialTheme.colorScheme
    val fallbackRecipient = stringResource(R.string.social_people_resident_fallback)
    val resolvedRecipient = recipientName.ifBlank { fallbackRecipient }
    val titleRes = when (mode) {
        TeleportMessageMode.OFFER -> R.string.social_teleport_offer_dialog_title
        TeleportMessageMode.REQUEST -> R.string.social_teleport_request_dialog_title
    }
    val helperRes = when (mode) {
        TeleportMessageMode.OFFER -> R.string.social_teleport_dialog_offer_helper
        TeleportMessageMode.REQUEST -> R.string.social_teleport_dialog_request_helper
    }
    val confirmLabelRes = when (mode) {
        TeleportMessageMode.OFFER -> R.string.social_teleport_dialog_send_offer
        TeleportMessageMode.REQUEST -> R.string.social_teleport_dialog_send_request
    }
    val recipientLine = if (isFriend) {
        stringResource(R.string.social_teleport_dialog_recipient_friend, resolvedRecipient)
    } else {
        stringResource(R.string.social_teleport_dialog_recipient, resolvedRecipient)
    }
    val showFriendPolicyCard = autoAcceptFriendTp != null &&
        onAutoAcceptFriendTpChange != null &&
        busyExemptFriendsFromTpDecline != null &&
        onBusyExemptFriendsFromTpDeclineChange != null

    ThemedDialog(
        title = stringResource(titleRes),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("teleport_message_dialog"),
        confirmButton = {
            ThemedButton(
                onClick = {
                    val resolved = truncateTeleportMessageUtf8(message.trim())
                        .ifBlank { mode.defaultMessage }
                    onConfirm(resolved)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("teleport_message_confirm_btn"),
            ) {
                Text(stringResource(confirmLabelRes))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("teleport_message_cancel_btn"),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.social_info_cancel))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = recipientLine,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("teleport_message_recipient"),
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemedTextField(
                    value = message,
                    onValueChange = { message = truncateTeleportMessageUtf8(it) },
                    label = { Text(stringResource(R.string.social_contact_sets_teleport_message_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("teleport_message_input"),
                )
                Text(
                    text = stringResource(helperRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("teleport_message_helper"),
                )
            }
            if (showFriendPolicyCard) {
                ThemedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("teleport_message_friend_policy_card"),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.social_teleport_dialog_friend_policy_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurface,
                        )
                        ThemedSwitchRow(
                            title = stringResource(R.string.social_presence_auto_accept_friend_tp_title),
                            summary = stringResource(R.string.social_presence_auto_accept_friend_tp_summary),
                            checked = autoAcceptFriendTp,
                            onCheckedChange = onAutoAcceptFriendTpChange,
                            modifier = Modifier.testTag("teleport_dialog_auto_accept_friend_tp_switch"),
                        )
                        ThemedSwitchRow(
                            title = stringResource(R.string.social_presence_busy_exempt_friends_tp_title),
                            summary = stringResource(R.string.social_presence_busy_exempt_friends_tp_summary),
                            checked = busyExemptFriendsFromTpDecline,
                            onCheckedChange = onBusyExemptFriendsFromTpDeclineChange,
                            modifier = Modifier.testTag("teleport_dialog_busy_exempt_friends_tp_switch"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HostTeleportMessageDialog(
    host: ViewerHost,
    prompt: PendingTeleportPrompt,
    onConfirm: (message: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val presence by host.session.presenceConfig.collectAsState()
    TeleportMessageDialog(
        recipientName = prompt.recipientName,
        mode = prompt.mode,
        isFriend = prompt.isFriend,
        autoAcceptFriendTp = presence.autoAcceptFriendTp,
        onAutoAcceptFriendTpChange = { enabled ->
            host.updateFriendTeleportPolicy(autoAcceptFriendTp = enabled)
        },
        busyExemptFriendsFromTpDecline = presence.busyExemptFriendsFromTpDecline,
        onBusyExemptFriendsFromTpDeclineChange = { enabled ->
            host.updateFriendTeleportPolicy(busyExemptFriendsFromTpDecline = enabled)
        },
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun HostTeleportPromptDispatcher(
    host: ViewerHost,
    prompt: PendingTeleportPrompt?,
    onDismiss: () -> Unit,
) {
    prompt?.let { active ->
        HostTeleportMessageDialog(
            host = host,
            prompt = active,
            onConfirm = { msg ->
                onDismiss()
                val _ = runConnectedSessionAction(host.session) {
                    when (active.mode) {
                        TeleportMessageMode.OFFER -> host.session.offerTeleport(active.targetId, msg)
                        TeleportMessageMode.REQUEST -> host.session.requestTeleport(active.targetId, msg)
                    }
                }
            },
            onDismiss = onDismiss,
        )
    }
}

private sealed interface ContactSetManagerMode {
    data object ListSets : ContactSetManagerMode
    data class EditSet(val existing: ContactSet?) : ContactSetManagerMode
    data class EditMembers(val set: ContactSet) : ContactSetManagerMode
}

/**
 * Bottom sheet to create, rename, recolor, configure alerts/sorting, manage members, and delete Contact Sets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContactSetsManagerSheet(
    sets: List<ContactSet>,
    friends: List<Friend>,
    onCreateSet: (name: String, colorArgb: Long, notifyPresence: Boolean, sortByOnline: Boolean) -> Unit,
    onUpdateSet: (setId: String, name: String, colorArgb: Long, notifyPresence: Boolean, sortByOnline: Boolean) -> Unit,
    onDeleteSet: (setId: String) -> Unit,
    onSetMembers: (setId: String, memberIds: Collection<UUID>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        paneTitleText = stringResource(R.string.social_contact_sets_title),
        sheetState = sheetState,
    ) {
        ContactSetsManagerContent(
            sets = sets,
            friends = friends,
            onCreateSet = onCreateSet,
            onUpdateSet = onUpdateSet,
            onDeleteSet = onDeleteSet,
            onSetMembers = onSetMembers,
            onClose = onDismiss,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContactSetsManagerContent(
    sets: List<ContactSet>,
    friends: List<Friend>,
    onCreateSet: (name: String, colorArgb: Long, notifyPresence: Boolean, sortByOnline: Boolean) -> Unit,
    onUpdateSet: (setId: String, name: String, colorArgb: Long, notifyPresence: Boolean, sortByOnline: Boolean) -> Unit,
    onDeleteSet: (setId: String) -> Unit,
    onSetMembers: (setId: String, memberIds: Collection<UUID>) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var mode by remember { mutableStateOf<ContactSetManagerMode>(ContactSetManagerMode.ListSets) }
    var confirmDelete by remember { mutableStateOf<ContactSet?>(null) }

    confirmDelete?.let { target ->
        ThemedDialog(
            title = stringResource(R.string.social_contact_sets_delete),
            onDismissRequest = { confirmDelete = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        onDeleteSet(target.id)
                        confirmDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cs.error),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("contact_set_delete_confirm_btn"),
                ) {
                    Text(stringResource(R.string.social_contact_sets_delete))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmDelete = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.social_info_cancel))
                }
            },
        ) {
            Text(stringResource(R.string.social_contact_sets_delete_confirm, target.name))
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("contact_sets_manager_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (val currentMode = mode) {
            ContactSetManagerMode.ListSets -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.social_contact_sets_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    ThemedButton(
                        onClick = { mode = ContactSetManagerMode.EditSet(existing = null) },
                        enabled = sets.size < ContactSets.MAX_SETS,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("contact_sets_create_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.social_contact_sets_new))
                    }
                }
                HorizontalDivider(color = cs.outlineVariant)
                if (sets.isEmpty()) {
                    Text(
                        text = stringResource(R.string.social_contact_sets_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(sets, key = { it.id }) { set ->
                            val swatch = Color(set.colorArgb)
                            ThemedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("contact_set_manager_row_${set.id}"),
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                SafeListItem(
                                    leadingContent = {
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(swatch),
                                        )
                                    },
                                    headlineContent = {
                                        Text(
                                            text = set.name,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        val memberText = pluralStringResource(
                                            R.plurals.social_contact_sets_member_count,
                                            set.memberIds.size,
                                            set.memberIds.size,
                                        )
                                        val alertText = if (set.notifyPresence) {
                                            stringResource(R.string.social_contact_sets_notify_presence)
                                        } else {
                                            stringResource(R.string.social_contact_sets_alerts_muted)
                                        }
                                        Text(
                                            text = "$memberText · $alertText",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            ThemedIconButton(
                                                onClick = { mode = ContactSetManagerMode.EditMembers(set) },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("contact_set_members_btn_${set.id}"),
                                            ) {
                                                Icon(
                                                    Icons.Filled.People,
                                                    contentDescription = stringResource(R.string.social_contact_sets_members),
                                                )
                                            }
                                            ThemedIconButton(
                                                onClick = { mode = ContactSetManagerMode.EditSet(set) },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("contact_set_edit_btn_${set.id}"),
                                            ) {
                                                Icon(
                                                    Icons.Filled.Edit,
                                                    contentDescription = stringResource(R.string.social_contact_sets_edit),
                                                )
                                            }
                                            ThemedIconButton(
                                                onClick = { confirmDelete = set },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("contact_set_delete_btn_${set.id}"),
                                            ) {
                                                Icon(
                                                    Icons.Filled.Delete,
                                                    contentDescription = stringResource(R.string.social_contact_sets_delete),
                                                    tint = cs.error,
                                                )
                                            }
                                        }
                                    },
                                    containerColor = Color.Transparent,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    ThemedButton(
                        onClick = onClose,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.system_dialog_close))
                    }
                }
            }

            is ContactSetManagerMode.EditSet -> {
                val existing = currentMode.existing
                var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
                var selectedColor by remember(existing?.id) {
                    mutableLongStateOf(existing?.colorArgb ?: ContactSets.DEFAULT_COLOR_ARGB)
                }
                var notifyPresence by remember(existing?.id) {
                    mutableStateOf(existing?.notifyPresence ?: true)
                }
                var sortByOnline by remember(existing?.id) {
                    mutableStateOf(existing?.sortByOnline ?: true)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedIconButton(
                            onClick = { mode = ContactSetManagerMode.ListSets },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.chat_action_back_cd),
                            )
                        }
                        Text(
                            text = stringResource(
                                if (existing == null) R.string.social_contact_sets_new else R.string.social_contact_sets_edit,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    ThemedTextField(
                        value = name,
                        onValueChange = { name = it.take(ContactSets.MAX_SET_NAME_LENGTH) },
                        label = { Text(stringResource(R.string.social_contact_sets_name_label)) },
                        placeholder = { Text(stringResource(R.string.social_contact_sets_name_placeholder)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("contact_set_name_input"),
                    )
                    Text(
                        text = stringResource(R.string.social_contact_sets_color_label),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ContactSets.PALETTE_COLORS.forEachIndexed { idx, argb ->
                            val isPicked = selectedColor == argb
                            val swatchCd = stringResource(R.string.social_contact_set_color_swatch_cd, idx + 1)
                            val swatchColor = Color(argb)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .audioClickable(
                                        role = Role.Button,
                                        sound = UiInteractionSound.SELECTION_TICK,
                                    ) { selectedColor = argb }
                                    .semantics {
                                        this.selected = isPicked
                                        contentDescription = swatchCd
                                    }
                                    .testTag("contact_set_color_$idx"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(swatchColor)
                                        .then(
                                            if (isPicked) {
                                                Modifier.border(2.5.dp, cs.onSurface, CircleShape)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isPicked) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = contactSetSwatchCheckTint(swatchColor, cs.onPrimary, cs.onSurface),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ThemedSwitchRow(
                        title = stringResource(R.string.social_contact_sets_notify_presence),
                        summary = stringResource(R.string.social_contact_sets_notify_presence_sub),
                        checked = notifyPresence,
                        onCheckedChange = { notifyPresence = it },
                        modifier = Modifier.testTag("contact_set_notify_switch"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.social_contact_sets_sort_online),
                        checked = sortByOnline,
                        onCheckedChange = { sortByOnline = it },
                        modifier = Modifier.testTag("contact_set_sort_online_switch"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        ThemedButton(
                            onClick = { mode = ContactSetManagerMode.ListSets },
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text(stringResource(R.string.social_info_cancel))
                        }
                        ThemedButton(
                            enabled = ContactSets.sanitizeSetName(name).isNotEmpty(),
                            onClick = {
                                if (existing == null) {
                                    onCreateSet(name, selectedColor, notifyPresence, sortByOnline)
                                } else {
                                    onUpdateSet(existing.id, name, selectedColor, notifyPresence, sortByOnline)
                                }
                                mode = ContactSetManagerMode.ListSets
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("contact_set_save_button"),
                        ) {
                            Text(stringResource(R.string.social_contact_sets_save))
                        }
                    }
                }
            }

            is ContactSetManagerMode.EditMembers -> {
                val targetSet = sets.firstOrNull { it.id == currentMode.set.id } ?: currentMode.set
                var selectedIds by remember(targetSet.id) {
                    mutableStateOf(
                        targetSet.memberIds.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }.toSet(),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedIconButton(
                        onClick = { mode = ContactSetManagerMode.ListSets },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.chat_action_back_cd),
                        )
                    }
                    Text(
                        text = "${targetSet.name} · ${stringResource(R.string.social_contact_sets_members)}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(color = cs.outlineVariant)
                if (friends.isEmpty()) {
                    Text(
                        text = stringResource(R.string.social_contact_sets_members_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
                    val defaultLocale = Locale.getDefault()
                    val sortedFriends = remember(friends, activeLocaleTags, defaultLocale) {
                        friends.sortedWith(
                            compareBy<Friend, String?>(LocaleFormatters.nullableBlankLastComparator(locale = defaultLocale)) { it.name }
                                .thenBy { it.id },
                        )
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(sortedFriends, key = { it.id }) { friend ->
                            val isMember = friend.id in selectedIds
                            SafeListItem(
                                leadingContent = {
                                    Icon(
                                        imageVector = if (isMember) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isMember) Color(targetSet.colorArgb) else cs.onSurfaceVariant,
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        text = friend.name ?: "—",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { selected = isMember }
                                    .audioToggleable(
                                        value = isMember,
                                        role = Role.Checkbox,
                                    ) { next ->
                                        selectedIds = if (next) selectedIds + friend.id else selectedIds - friend.id
                                    }
                                    .testTag("contact_set_member_toggle_${friend.id}"),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    ThemedButton(
                        onClick = { mode = ContactSetManagerMode.ListSets },
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.social_info_cancel))
                    }
                    ThemedButton(
                        onClick = {
                            onSetMembers(targetSet.id, selectedIds)
                            mode = ContactSetManagerMode.ListSets
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("contact_set_members_save_button"),
                    ) {
                        Text(stringResource(R.string.social_contact_sets_save))
                    }
                }
            }
        }
    }
}

/**
 * Friend detail section for assigning a private alias and toggling multi-set Contact Set memberships.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FriendAliasAndSetsSection(
    friend: Friend,
    resolved: ResolvedContactSetInfo,
    allSets: List<ContactSet>,
    onSaveAlias: (String?) -> Unit,
    onToggleSetMembership: (setId: String, isMember: Boolean) -> Unit,
    onOpenSetsManager: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var aliasDraft by remember(friend.id, resolved.alias) { mutableStateOf(resolved.alias.orEmpty()) }
    val memberSetIds = remember(resolved.sets) { resolved.sets.map { it.id }.toHashSet() }
    val aliasChanged = ContactSets.sanitizeAlias(aliasDraft) != resolved.alias.orEmpty()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(color = cs.outlineVariant)
        ThemedSectionTitle(title = stringResource(R.string.social_contact_sets_alias_section))
        if (resolved.hasAlias && !friend.name.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.social_contact_sets_alias_resident_name, friend.name ?: "—"),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }
        ThemedTextField(
            value = aliasDraft,
            onValueChange = { aliasDraft = it.take(ContactSets.MAX_ALIAS_LENGTH) },
            label = { Text(stringResource(R.string.social_contact_sets_alias_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("friend_alias_input"),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                enabled = aliasChanged,
                onClick = { onSaveAlias(aliasDraft) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("friend_alias_save_button"),
            ) {
                Text(stringResource(R.string.social_contact_sets_save))
            }
            if (resolved.hasAlias) {
                ThemedButton(
                    onClick = {
                        aliasDraft = ""
                        onSaveAlias(null)
                    },
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("friend_alias_clear_button"),
                ) {
                    Text(stringResource(R.string.social_contact_sets_clear))
                }
            }
        }

        HorizontalDivider(color = cs.outlineVariant)
        ThemedSectionTitle(title = stringResource(R.string.social_contact_sets_title))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (set in allSets) {
                val isMember = set.id in memberSetIds
                ThemedHudChip(
                    label = set.name,
                    accent = Color(set.colorArgb),
                    checked = isMember,
                    onClick = { onToggleSetMembership(set.id, !isMember) },
                    modifier = Modifier.testTag("friend_set_chip_${set.id}"),
                )
            }
            ThemedHudChip(
                label = stringResource(R.string.social_contact_sets_manage),
                icon = Icons.Filled.Tune,
                onClick = onOpenSetsManager,
                modifier = Modifier.testTag("friend_detail_manage_sets_button"),
            )
        }
    }
}

/**
 * Computes a WCAG AA contrast-verified checkmark tint for a selected Contact Set swatch
 * using semantic theme foreground tokens.
 */
internal fun contactSetSwatchCheckTint(
    swatchColor: Color,
    preferred: Color,
    alternate: Color,
): Color = ColorContrast.bestOnColor(
    container = swatchColor,
    preferred = preferred,
    alternate = alternate,
    minRatio = ColorContrast.WCAG_AA_TEXT,
)

@StringRes
internal fun MiniMapMarkColor.labelRes(): Int = when (this) {
    MiniMapMarkColor.RED -> R.string.world_minimap_mark_color_red
    MiniMapMarkColor.GREEN -> R.string.world_minimap_mark_color_green
    MiniMapMarkColor.BLUE -> R.string.world_minimap_mark_color_blue
    MiniMapMarkColor.PURPLE -> R.string.world_minimap_mark_color_purple
    MiniMapMarkColor.YELLOW -> R.string.world_minimap_mark_color_yellow
}

private fun MiniMapMarkColor.testTagSuffix(): String = when (this) {
    MiniMapMarkColor.RED -> "red"
    MiniMapMarkColor.GREEN -> "green"
    MiniMapMarkColor.BLUE -> "blue"
    MiniMapMarkColor.PURPLE -> "purple"
    MiniMapMarkColor.YELLOW -> "yellow"
}

/**
 * Inline reflowing Mark color swatch strip (five 48dp circular swatches with contrast-safe
 * checkmark state plus a Clear chip) shared by Mini-Map callout and Radar action bar.
 */
@Composable
internal fun AvatarMarkColorPickerStrip(
    selectedColor: MiniMapMarkColor?,
    onSelectColor: (MiniMapMarkColor) -> Unit,
    onClearColor: () -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val stripSurface = cs.surfaceContainerLowest
    ThemedSurface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${testTagPrefix}_picker_strip"),
        role = ThemedSurfaceRole.TILE,
        containerColor = stripSurface.copy(alpha = 0.90f),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
    ) {
        ThemedFlowActionRow(
            horizontalSpacing = 2.dp,
            verticalSpacing = 2.dp,
        ) {
            for (preset in MiniMapMarkColor.entries) {
                val isSelected = selectedColor == preset
                val swatchLabel = stringResource(preset.labelRes())
                val swatchColor = rememberContrastSafeContactColor(
                    colorArgb = preset.argb,
                    surface = stripSurface,
                    minRatio = ColorContrast.WCAG_AA_CHROME,
                )
                val checkTint = remember(swatchColor, cs.onPrimary, cs.onSurface) {
                    contactSetSwatchCheckTint(swatchColor, cs.onPrimary, cs.onSurface)
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .audioClickable(
                            role = Role.Button,
                            sound = UiInteractionSound.SELECTION_TICK,
                        ) { onSelectColor(preset) }
                        .semantics {
                            this.selected = isSelected
                            contentDescription = swatchLabel
                        }
                        .testTag("${testTagPrefix}_swatch_${preset.testTagSuffix()}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) cs.onSurface else cs.outlineVariant.copy(alpha = 0.45f),
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = checkTint,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
            val clearLabel = stringResource(R.string.world_minimap_mark_clear)
            ThemedHudChip(
                label = clearLabel,
                onClick = onClearColor,
                enabled = selectedColor != null,
                accent = cs.secondary,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("${testTagPrefix}_clear_button"),
            )
        }
    }
}
