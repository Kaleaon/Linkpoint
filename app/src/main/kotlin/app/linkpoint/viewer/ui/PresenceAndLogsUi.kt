package app.linkpoint.viewer.ui

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.ChatHistoryHydrator
import app.linkpoint.viewer.data.ChatLogNavigationTarget
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.ChatLogWindow
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.security.BiometricAuthResult
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.security.GateDecision
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

private val chatLogTimeFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

/** Returns the Material icon representing [PresenceStatus]. */
internal fun PresenceStatus.icon(): ImageVector = when (this) {
    PresenceStatus.ONLINE -> Icons.Filled.CheckCircle
    PresenceStatus.AWAY -> Icons.Filled.Schedule
    PresenceStatus.BUSY -> Icons.Filled.DoNotDisturbOn
}

/**
 * Compact, theme-faithful Presence indicator pill (Online / Away / Busy) for Chat and Top Bar.
 */
@Composable
fun PresenceStatusChip(
    host: ViewerHost,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val presence by host.session.presenceConfig.collectAsState()
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val shape = MaterialTheme.shapes.small
    val (container, content, border) = when (presence.status) {
        PresenceStatus.ONLINE -> Triple(
            cs.primaryContainer,
            cs.onPrimaryContainer,
            cs.primary,
        )

        PresenceStatus.AWAY -> Triple(
            cs.tertiaryContainer,
            cs.onTertiaryContainer,
            cs.tertiary,
        )

        PresenceStatus.BUSY -> Triple(
            cs.errorContainer,
            cs.onErrorContainer,
            cs.error,
        )
    }

    Surface(
        shape = shape,
        color = container,
        border = BorderStroke(layout.borderWidth, border),
        modifier =
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .clickable(
                role = Role.Button,
                onClickLabel = "Presence status ${presence.status.label}. Tap to change.",
                onClick = onClick,
            ).testTag("presence_status_chip"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = presence.status.icon(),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = presence.status.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = content,
                maxLines = 1,
            )
        }
    }
}

/**
 * Inline Presence & Auto-Response dialog (Online / Away / Busy, custom Away & Busy auto-reply
 * messages, and Busy teleport auto-decline).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresenceSettingsDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
) {
    val presence by host.session.presenceConfig.collectAsState()
    val cs = MaterialTheme.colorScheme
    var awayDraft by remember(presence.awayMessage) { mutableStateOf(presence.awayMessage) }
    var busyDraft by remember(presence.busyMessage) { mutableStateOf(presence.busyMessage) }
    var autoDeclineTp by remember(presence.busyAutoDeclineTp) { mutableStateOf(presence.busyAutoDeclineTp) }
    var autoDeclineInventory by remember(presence.busyAutoDeclineInventory) {
        mutableStateOf(presence.busyAutoDeclineInventory)
    }
    var autoAwayTimeoutSeconds by remember(presence.autoAwayTimeoutSeconds) {
        mutableStateOf(presence.normalizedAutoAwayTimeoutSeconds())
    }
    var autoAwayOnBackground by remember(presence.autoAwayOnBackground) {
        mutableStateOf(presence.autoAwayOnBackground)
    }
    var autoResponseEnabled by remember(presence.autoResponseEnabled) {
        mutableStateOf(presence.autoResponseEnabled)
    }
    var autoResponseDraft by remember(presence.autoResponseMessage) {
        mutableStateOf(presence.autoResponseMessage)
    }
    var autoResponseNonFriendsEnabled by remember(presence.autoResponseNonFriendsEnabled) {
        mutableStateOf(presence.autoResponseNonFriendsEnabled)
    }
    var autoResponseNonFriendsDraft by remember(presence.autoResponseNonFriendsMessage) {
        mutableStateOf(presence.autoResponseNonFriendsMessage)
    }
    var autoResponseMutedEnabled by remember(presence.autoResponseMutedEnabled) {
        mutableStateOf(presence.autoResponseMutedEnabled)
    }
    var autoResponseMutedDraft by remember(presence.autoResponseMutedMessage) {
        mutableStateOf(presence.autoResponseMutedMessage)
    }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    ThemedDialog(
        title = stringResource(R.string.social_presence_and_logs_presence_auto_response),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("presence_settings_dialog"),
        scrollableBody = false,
        confirmButton = {
            ThemedButton(
                onClick = {
                    host.updatePresenceSettings(
                        awayMessage = awayDraft,
                        busyMessage = busyDraft,
                        busyAutoDeclineTp = autoDeclineTp,
                        busyAutoDeclineInventory = autoDeclineInventory,
                        autoAwayTimeoutSeconds = autoAwayTimeoutSeconds,
                        autoAwayOnBackground = autoAwayOnBackground,
                        autoResponseEnabled = autoResponseEnabled,
                        autoResponseMessage = autoResponseDraft,
                        autoResponseNonFriendsEnabled = autoResponseNonFriendsEnabled,
                        autoResponseNonFriendsMessage = autoResponseNonFriendsDraft,
                        autoResponseMutedEnabled = autoResponseMutedEnabled,
                        autoResponseMutedMessage = autoResponseMutedDraft,
                    )
                    onDismiss()
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("presence_settings_save"),
            ) {
                Text(stringResource(R.string.social_info_save))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.social_info_close))
            }
        },
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedSectionTitle("Current Status")
            FlowRow(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PresenceStatus.entries.forEach { st ->
                    ThemedHudChip(
                        label = st.label,
                        icon = st.icon(),
                        selected = presence.status == st,
                        role = Role.RadioButton,
                        onClick = { host.setPresenceStatus(st) },
                        modifier = Modifier.testTag("presence_select_${st.name.lowercase()}"),
                    )
                }
            }
            Text(
                text = stringResource(R.string.social_presence_and_logs_away_and_busy_trigger_simulator),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            ThemedTextField(
                value = awayDraft,
                onValueChange = { awayDraft = it },
                label = { Text(stringResource(R.string.social_presence_and_logs_away_auto_reply)) },
                maxLines = 3,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("presence_away_message_input"),
            )
            ThemedTextField(
                value = busyDraft,
                onValueChange = { busyDraft = it },
                label = { Text(stringResource(R.string.social_presence_and_logs_busy_auto_reply)) },
                maxLines = 3,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("presence_busy_message_input"),
            )
            ThemedSwitchRow(
                title = "Auto-decline teleports when Busy",
                summary = "Automatically refuses incoming teleport offers while Busy",
                checked = autoDeclineTp,
                onCheckedChange = { autoDeclineTp = it },
                modifier = Modifier.testTag("presence_busy_decline_tp_switch"),
            )
            ThemedSwitchRow(
                title = "Auto-decline inventory offers when Busy",
                summary = "Automatically refuses live inventory offers while Busy",
                checked = autoDeclineInventory,
                onCheckedChange = { autoDeclineInventory = it },
                modifier = Modifier.testTag("presence_busy_decline_inventory_switch"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle("Auto-Away on Inactivity")
            FlowRow(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PresenceConfig.AUTO_AWAY_TIMEOUT_PRESETS_SECONDS.forEach { seconds ->
                    val label = if (seconds == 0) "Off" else "${seconds / 60}m"
                    ThemedHudChip(
                        label = label,
                        icon = Icons.Filled.Schedule,
                        selected = autoAwayTimeoutSeconds == seconds,
                        role = Role.RadioButton,
                        onClick = { autoAwayTimeoutSeconds = seconds },
                        modifier = Modifier.testTag("presence_auto_away_${seconds}s"),
                    )
                }
            }
            ThemedSwitchRow(
                title = "Auto-away when app is backgrounded",
                summary = "Immediately mark Away when switching apps and restore Online on return",
                checked = autoAwayOnBackground,
                onCheckedChange = { autoAwayOnBackground = it },
                modifier = Modifier.testTag("presence_auto_away_background_switch"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle("Granular IM Auto-Response")
            ThemedSwitchRow(
                title = "Standalone Auto-Response",
                summary = "Reply automatically to live IMs while staying Online",
                checked = autoResponseEnabled,
                onCheckedChange = { autoResponseEnabled = it },
                modifier = Modifier.testTag("presence_auto_response_switch"),
            )
            if (autoResponseEnabled) {
                ThemedTextField(
                    value = autoResponseDraft,
                    onValueChange = { autoResponseDraft = it },
                    label = { Text("Standalone auto-reply") },
                    maxLines = 3,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("presence_auto_response_message_input"),
                )
            }
            ThemedSwitchRow(
                title = "Auto-Response to Non-Friends",
                summary = "Reply automatically to live IMs from residents not on your friends list",
                checked = autoResponseNonFriendsEnabled,
                onCheckedChange = { autoResponseNonFriendsEnabled = it },
                modifier = Modifier.testTag("presence_auto_response_non_friends_switch"),
            )
            if (autoResponseNonFriendsEnabled) {
                ThemedTextField(
                    value = autoResponseNonFriendsDraft,
                    onValueChange = { autoResponseNonFriendsDraft = it },
                    label = { Text("Non-friend auto-reply") },
                    maxLines = 3,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("presence_auto_response_non_friends_message_input"),
                )
            }
            ThemedSwitchRow(
                title = "Auto-Response to Muted Residents",
                summary = "Send an auto-reply to live IMs from muted residents while keeping messages hidden",
                checked = autoResponseMutedEnabled,
                onCheckedChange = { autoResponseMutedEnabled = it },
                modifier = Modifier.testTag("presence_auto_response_muted_switch"),
            )
            if (autoResponseMutedEnabled) {
                ThemedTextField(
                    value = autoResponseMutedDraft,
                    onValueChange = { autoResponseMutedDraft = it },
                    label = { Text("Muted resident auto-reply") },
                    maxLines = 3,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("presence_auto_response_muted_message_input"),
                )
            }
        }
    }
}

/**
 * Searchable, per-account app-private Chat & IM log history sheet with channel filters,
 * SAF plain-text export (`CreateDocument`), and Android Share sheet support.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatLogHistorySheet(
    host: ViewerHost,
    onDismiss: () -> Unit,
    onOpenLocal: (() -> Unit)? = null,
    onOpenIm: ((peerId: UUID, peerName: String) -> Unit)? = null,
    onOpenGroup: ((groupId: UUID, groupName: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val logsEnabled by host.chatLogsEnabled.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val friends by host.session.friends.collectAsState()
    val groups by host.session.groups.collectAsState()
    val selfId = host.session.selfId
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val initialDisplayLimit = remember(host.deviceTier) { host.defaultChatLogDisplayWindow() }
    var displayLimit by remember { mutableStateOf(initialDisplayLimit) }
    var window by remember {
        mutableStateOf(
            ChatLogWindow(
                records = emptyList(),
                totalStoredCount = 0,
                totalMatchingCount = 0,
                channels = listOf(ChatLogStore.CHANNEL_ALL to "All"),
                hasMore = false,
            ),
        )
    }
    var loading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf("") }
    var selectedChannel by remember { mutableStateOf(ChatLogStore.CHANNEL_ALL) }
    var filtered by remember { mutableStateOf<List<ChatLogRecord>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var reloadRevision by remember { mutableStateOf(0) }

    val channels = window.channels
    val selectedChannelLabel =
        remember(channels, selectedChannel) {
            if (selectedChannel == ChatLogStore.CHANNEL_ALL) {
                "All Channels"
            } else {
                channels.firstOrNull { it.first == selectedChannel }?.second ?: selectedChannel
            }
        }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isEmpty()) {
            debouncedQuery = ""
        } else {
            delay(180L)
            debouncedQuery = searchQuery
        }
    }

    LaunchedEffect(debouncedQuery, selectedChannel, displayLimit, reloadRevision) {
        loading = true
        val loaded =
            host.loadChatLogWindow(
                query = debouncedQuery,
                channelKey = selectedChannel,
                limit = displayLimit,
            )
        val refined =
            withContext(Dispatchers.Default) {
                ChatLogStore.filter(loaded.records, debouncedQuery, selectedChannel)
            }
        window = loaded
        filtered = refined
        loading = false
    }

    val exportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        SafDocumentWriter.writeStream(
                            context = context,
                            uri = uri,
                            openErrorMessage = "Unable to open destination file.",
                        ) { out ->
                            host.exportChatLogsToStream(
                                output = out,
                                query = debouncedQuery,
                                channelKey = selectedChannel,
                                channelLabel = selectedChannelLabel,
                            )
                        }
                    }
                statusMessage =
                    result.fold(
                        onSuccess = { exportedCount -> "Saved $exportedCount log lines." },
                        onFailure = { "Export failed: ${it.message ?: "unknown error"}" },
                    )
            }
        }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = stringResource(R.string.social_presence_and_logs_chat_im_logs),
        modifier = Modifier.testTag("chat_log_history_sheet"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 620.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.History, contentDescription = null, tint = cs.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.social_presence_and_logs_chat_im_logs),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text =
                        stringResource(
                            R.string.social_presence_and_logs_stored_lines,
                            host.activeAccountLabel(),
                            window.totalStoredCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedIconButton(
                    onClick = {
                        val safeName =
                            host
                                .activeAccountLabel()
                                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                .ifBlank { "linkpoint" }
                        exportLauncher.launch("linkpoint_chat_$safeName.txt")
                    },
                    enabled = window.totalMatchingCount > 0,
                    modifier =
                    Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_logs_save_button"),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = "Save logs as text file")
                }
                ThemedIconButton(
                    onClick = {
                        scope.launch {
                            val safeName =
                                host
                                    .activeAccountLabel()
                                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                    .ifBlank { "linkpoint" }
                            val shareResult =
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val sharedDir = File(context.cacheDir, "shared").apply {
                                            val _ = mkdirs()
                                        }
                                        val shareFile = File(sharedDir, "linkpoint_chat_$safeName.txt")
                                        val exportedCount =
                                            FileOutputStream(shareFile).use { out ->
                                                host.exportChatLogsToStream(
                                                    output = out,
                                                    query = debouncedQuery,
                                                    channelKey = selectedChannel,
                                                    channelLabel = selectedChannelLabel,
                                                )
                                            }
                                        val uri =
                                            FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.files",
                                                shareFile,
                                            )
                                        uri to exportedCount
                                    }
                                }
                            shareResult.fold(
                                onSuccess = { (uri, _) ->
                                    val chooser =
                                        buildChatLogShareIntent(
                                            context = context,
                                            uri = uri,
                                            subject = "Linkpoint Chat Log — ${host.activeAccountLabel()}",
                                        )
                                    val _ =
                                        runCatching {
                                            context.startActivity(chooser)
                                        }.onFailure { error ->
                                            if (error is CancellationException) throw error
                                            statusMessage = "Share unavailable on this device."
                                        }
                                },
                                onFailure = {
                                    statusMessage = "Share failed: ${it.message ?: "unknown error"}"
                                },
                            )
                        }
                    },
                    enabled = window.totalMatchingCount > 0,
                    modifier =
                    Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_logs_share_button"),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share chat logs")
                }
                ThemedIconButton(
                    onClick = { confirmClear = true },
                    enabled = window.totalStoredCount > 0,
                    modifier =
                    Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_logs_clear_button"),
                ) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Clear chat logs", tint = cs.error)
                }
            }

            ThemedSwitchRow(
                title = "Record Local Chat, IMs & Group Chat",
                summary = "Saved privately on this device per resident account",
                checked = logsEnabled,
                onCheckedChange = { host.setChatLogsEnabled(it) },
                modifier = Modifier.testTag("chat_logs_enable_switch"),
            )

            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(stringResource(R.string.social_presence_and_logs_search_transcripts)) },
                placeholder = { Text(stringResource(R.string.social_presence_and_logs_filter_by_resident_channel_or)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        ThemedIconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear log search")
                        }
                    }
                },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("chat_logs_search_input"),
            )

            if (channels.size > 1) {
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((key, label) in channels) {
                        val chipLabel = if (key == ChatLogStore.CHANNEL_ALL) "All (${window.totalStoredCount})" else label
                        ThemedHudChip(
                            label = chipLabel,
                            selected = selectedChannel == key,
                            role = Role.Tab,
                            onClick = {
                                selectedChannel = key
                                displayLimit = initialDisplayLimit
                            },
                            modifier = Modifier.testTag("chat_logs_filter_$key"),
                        )
                    }
                }
            }

            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            when {
                loading -> {
                    Box(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        LinkpointLoadingState(
                            layout = LinkpointLoadingLayout.Block,
                            label = "Loading chat logs…",
                        )
                    }
                }

                filtered.isEmpty() -> {
                    Box(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text =
                            if (window.totalStoredCount == 0) {
                                "No saved chat transcripts yet for this account."
                            } else {
                                "No log entries match your current filter."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(
                            items = filtered,
                            key = { "${it.timestampMs}_${it.channelKey}_${it.senderName}_${it.message.hashCode()}" },
                        ) { entry ->
                            val navTarget =
                                remember(entry, selfId, knownNames, friends, groups) {
                                    ChatHistoryHydrator.resolveNavigationTarget(
                                        record = entry,
                                        selfId = selfId,
                                        knownNames = knownNames,
                                        friends = friends,
                                        groups = groups,
                                    )
                                }
                            val canNavigate =
                                when (navTarget) {
                                    is ChatLogNavigationTarget.Local -> onOpenLocal != null
                                    is ChatLogNavigationTarget.Im -> onOpenIm != null
                                    is ChatLogNavigationTarget.Group -> onOpenGroup != null
                                    null -> false
                                }
                            val openLabel = stringResource(R.string.social_presence_and_logs_open_conversation)
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = cs.surfaceContainerHigh.copy(alpha = 0.65f),
                                border = BorderStroke(layout.borderWidth, cs.outlineVariant.copy(alpha = 0.45f)),
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable(
                                        enabled = canNavigate,
                                        role = Role.Button,
                                        onClickLabel = openLabel,
                                        onClick = {
                                            when (val target = navTarget) {
                                                is ChatLogNavigationTarget.Local -> onOpenLocal?.invoke()
                                                is ChatLogNavigationTarget.Im -> onOpenIm?.invoke(target.peerId, target.peerName)
                                                is ChatLogNavigationTarget.Group -> onOpenGroup?.invoke(target.groupId, target.groupName)
                                                null -> Unit
                                            }
                                        },
                                    )
                                    .testTag("chat_log_card_${entry.channelKey}"),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        val authorshipPrefix = if (entry.outgoing) "You" else "Incoming"
                                        Text(
                                            text = "$authorshipPrefix · ${entry.senderName}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (entry.outgoing) cs.primary else cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier =
                                            Modifier
                                                .weight(1f)
                                                .semantics(
                                                    properties =
                                                    AccessibleControlsDefaults.buildStatusSemantics(
                                                        label = entry.senderName,
                                                        state = if (entry.outgoing) "Outgoing" else "Incoming",
                                                    ),
                                                ),
                                        )
                                        val entryTime =
                                            Instant.ofEpochMilli(entry.timestampMs)
                                                .atZone(ZoneId.systemDefault())
                                                .format(chatLogTimeFmt.withLocale(Locale.getDefault()))
                                        Text(
                                            text = "${entry.channelLabel} · $entryTime",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Text(
                                        text = entry.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurface,
                                    )
                                }
                            }
                        }
                        if (window.hasMore) {
                            item(key = "chat_logs_load_more") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    ThemedButton(
                                        onClick = { displayLimit += initialDisplayLimit },
                                        variant = ThemedButtonVariant.TEXT,
                                        modifier = Modifier.testTag("chat_logs_load_more_button"),
                                    ) {
                                        Text("Load older entries (${window.totalMatchingCount - filtered.size} more)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        ThemedDialog(
            title = stringResource(R.string.social_presence_and_logs_clear_chat_logs),
            onDismissRequest = { confirmClear = false },
            confirmButton = {
                ThemedButton(
                    colors =
                    ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    onClick = {
                        confirmClear = false
                        scope.launch {
                            host.clearChatLogs()
                            displayLimit = initialDisplayLimit
                            window =
                                ChatLogWindow(
                                    records = emptyList(),
                                    totalStoredCount = 0,
                                    totalMatchingCount = 0,
                                    channels = listOf(ChatLogStore.CHANNEL_ALL to "All"),
                                    hasMore = false,
                                )
                            filtered = emptyList()
                            reloadRevision++
                            statusMessage = "Cleared saved logs."
                        }
                    },
                ) { Text(stringResource(R.string.social_presence_and_logs_clear)) }
            },
            dismissButton = {
                ThemedButton(onClick = {
                    confirmClear = false
                }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.social_info_cancel)) }
            },
        ) {
            Text(
                stringResource(
                    R.string.social_presence_and_logs_delete_all_stored_local_chat,
                    host.activeAccountLabel(),
                ),
            )
        }
    }
}

/**
 * Multi-Account Alt Switcher + quick Presence status picker, accessible from the Top Bar
 * across all 8 Linkpoint layout packs so residents can change status or swap alts without
 * digging into Settings or More.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AltAccountSwitcherDialog(
    host: ViewerHost,
    onOpenPresenceSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accounts by host.savedAccounts.collectAsState()
    val customGrids by host.customGrids.collectAsState()
    val presence by host.session.presenceConfig.collectAsState()
    val biometricUnlockEnabled by host.biometricSavedAccountUnlockEnabled.collectAsState()
    val context = LocalContext.current
    val activeGrid = host.prefs.gridKey
    val activeName = host.activeAccountLabel()
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    var pendingRemoveProfile by remember { mutableStateOf<Pair<SavedAccountProfile, String>?>(null) }
    var biometricSwitchError by remember { mutableStateOf<String?>(null) }

    ThemedDialog(
        title = stringResource(R.string.social_presence_and_logs_presence_switch_alt),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("alt_account_switcher_dialog"),
        scrollableBody = false,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.social_info_close))
            }
        },
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ThemedSectionTitle("Presence Status")
                ThemedButton(
                    onClick = {
                        onDismiss()
                        onOpenPresenceSettings()
                    },
                    modifier = Modifier.testTag("alt_dialog_edit_autoreply"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.social_presence_and_logs_auto_reply))
                }
            }
            FlowRow(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PresenceStatus.entries.forEach { st ->
                    ThemedHudChip(
                        label = st.label,
                        icon = st.icon(),
                        selected = presence.status == st,
                        role = Role.RadioButton,
                        onClick = { host.setPresenceStatus(st) },
                        modifier = Modifier.testTag("alt_dialog_presence_${st.name.lowercase()}"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle("Saved Accounts")

            biometricSwitchError?.let { errText ->
                Text(
                    text = errText,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("alt_switch_biometric_error"),
                )
            }

            if (accounts.isEmpty()) {
                Text(
                    text = stringResource(R.string.social_presence_and_logs_sign_in_with_remember_checked),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = accounts,
                        key = { "${it.gridKey}|${it.residentName.lowercase()}" },
                    ) { profile ->
                        val isActive =
                            profile.gridKey.equals(activeGrid, ignoreCase = true) &&
                                profile.residentName.equals(activeName, ignoreCase = true)
                        val gridLabel = Grid.byKey(profile.gridKey, customGrids).label
                        val hasSavedPwd =
                            host.prefs
                                .hasSavedPassword(
                                    profile.gridKey,
                                    profile.residentName,
                                )
                        SavedAccountRow(
                            profile = profile,
                            gridLabel = gridLabel,
                            isActive = isActive,
                            hasSavedPassword = hasSavedPwd,
                            cardShape = MaterialTheme.shapes.medium,
                            borderWidth = layout.borderWidth,
                            onSwitch = {
                                biometricSwitchError = null
                                val decision = BiometricGatePolicy.evaluateSavedAccountGate(
                                    enabled = biometricUnlockEnabled,
                                    hasSavedCredential = hasSavedPwd,
                                    capability = BiometricGate.capability(context),
                                )
                                when (decision) {
                                    GateDecision.AllowDirectly,
                                    is GateDecision.FallbackUnavailable,
                                    -> {
                                        onDismiss()
                                        host.switchToSavedAccount(profile)
                                    }

                                    GateDecision.RequirePrompt -> {
                                        BiometricGate.authenticate(
                                            context = context,
                                            title = context.getString(R.string.social_alt_switch_biometric_title),
                                            subtitle = context.getString(
                                                R.string.social_alt_switch_biometric_subtitle,
                                                profile.residentName,
                                            ),
                                        ) { authResult ->
                                            when (authResult) {
                                                BiometricAuthResult.Succeeded,
                                                is BiometricAuthResult.NotAvailable,
                                                -> {
                                                    onDismiss()
                                                    host.switchToSavedAccount(profile)
                                                }

                                                BiometricAuthResult.Cancelled -> {
                                                    biometricSwitchError = context.getString(
                                                        R.string.social_alt_switch_biometric_cancelled,
                                                    )
                                                }

                                                is BiometricAuthResult.Failed -> {
                                                    biometricSwitchError = context.getString(
                                                        R.string.social_alt_switch_biometric_failed,
                                                        authResult.message,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                            onRemove = { pendingRemoveProfile = profile to gridLabel },
                        )
                    }
                }
            }
        }
    }

    pendingRemoveProfile?.let { (profile, gridLabel) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.social_confirm_remove_account_title),
            message =
            stringResource(
                R.string.social_confirm_remove_account_message,
                profile.residentName,
                gridLabel,
            ),
            confirmLabel = stringResource(R.string.social_confirm_remove_account_action),
            onConfirm = {
                pendingRemoveProfile = null
                host.removeSavedAccount(profile)
            },
            onDismiss = { pendingRemoveProfile = null },
            confirmTestTag = "alt_remove_confirm",
        )
    }
}

@Composable
private fun SavedAccountRow(
    profile: SavedAccountProfile,
    gridLabel: String,
    isActive: Boolean,
    hasSavedPassword: Boolean,
    cardShape: androidx.compose.ui.graphics.Shape,
    borderWidth: androidx.compose.ui.unit.Dp,
    onSwitch: () -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = cardShape,
        color = if (isActive) cs.primaryContainer.copy(alpha = 0.45f) else cs.surfaceContainerHigh.copy(alpha = 0.7f),
        border = BorderStroke(borderWidth, if (isActive) cs.primary else cs.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = profile.residentName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (isActive) "$gridLabel · Active" else gridLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isActive) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (hasSavedPassword) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = "Saved password",
                            tint = cs.primary,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
            if (!isActive) {
                ThemedEntityActionButton(
                    actionLabel = stringResource(R.string.social_presence_and_logs_switch),
                    entityName = profile.residentName,
                    style = EntityActionButtonStyle.TONAL,
                    icon = Icons.Filled.SwapHoriz,
                    onClick = onSwitch,
                    modifier = Modifier.testTag("alt_switch_${profile.gridKey}_${profile.residentName}"),
                )
            }
            ThemedIconButton(
                onClick = onRemove,
                modifier =
                Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("alt_remove_${profile.gridKey}_${profile.residentName}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Remove ${profile.residentName}",
                    tint = cs.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun buildChatLogShareIntent(
    context: Context,
    uri: Uri,
    subject: String,
    chooserTitle: CharSequence = "Share chat logs",
    addNewTaskFlag: Boolean = context !is Activity,
): Intent {
    val shareIntent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, chooserTitle, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    return Intent.createChooser(shareIntent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (addNewTaskFlag) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
